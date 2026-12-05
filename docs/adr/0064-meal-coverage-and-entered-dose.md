# ADR 0064: cobertura de la comida importada y cantidad puesta antes de anotar

- Estado: **aceptado e implementado el 2026-12-05**
- Fecha: 2026-12-05
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario (las dos decisiones de 2026-12-05
  de abajo); Claude lo técnico
- Evidencia clínica requerida: la regla es la de `bolus_ai`, capturada con
  vectores; queda **candidata de prueba** (`VALIDATION = "pending"`,
  `usableForTreatment = false`). No concede autoridad de tratamiento

## Decisiones del propietario (2026-12-05)

1. **«Ya cubiertos / nuevos».** Para cada comida importada de MyFitnessPal
   (borrador `mfp:<fecha>:<comida>`) se guarda lo que ya cubren las dosis
   anotadas. Si la comida cambia, el aviso, el formulario de la comida y Bolo
   dicen «Total / Ya cubiertos / Nuevos» y Bolo calcula solo la diferencia. Si
   la comida baja, no hay insulina negativa y se avisa. No se porta la tarjeta
   de «comida larga / buffet» ni la detección de huérfanos de la web: hay una
   identidad y una cobertura.
2. **Cantidad editable antes de anotar** (el «✏️ Cantidad» del bot). En Bolo se
   puede cambiar las unidades puestas antes de anotar la dosis. Se guardan las
   dos: la calculada y la puesta. El IOB siguiente usa la puesta.

**LF-012** (sesiones de comida larga) queda cubierta por este mecanismo en lugar
de la tarjeta de sesión: el caso de uso, añadir hidratos a una comida ya
dosificada, se resuelve con la misma comida importada, que cambia, y su
cobertura.

## Fuente en Legacy

`DanielGTdiabetes/bolus_ai@e48c4ab896751091f323379b17c6211aff793487`, solo
lectura:

- `backend/app/services/meal_coverage_service.py`:
  `calculate_incremental_nutrition` (nuevos = `max(0, actual − cubierto)`,
  reducción = `max(0, cubierto − actual)`, por hidratos, grasa, proteína y
  fibra, a décimas `HALF_UP`) y `covered_after_confirmation` (la parte de comida
  de la dosis se asigna primero; la corrección nunca cubre comida; tolerancia
  `max(0.001, paso/2)`; una dosis menor avanza la cobertura en proporción,
  `Decimal(str(fracción))`); `reserve_confirmation`, `finalize_confirmation`,
  `release_confirmation` (reserva de 10 minutos entre clientes).
- `backend/app/models/meal_coverage.py`: una fila de cobertura por comida.
- `backend/app/bot/service.py`: `edit_dose|<u>|<id>` y `accept_manual|<u>|<id>`
  (la cantidad tecleada solo se rechaza si es negativa; no hay máximo).

Vectores: `scripts/legacy-vectors/capture_meal_coverage_vectors.py` ejecuta las
funciones de Legacy y genera `MealCoverageLegacyVectors.kt` (incrementos,
asignaciones con empates y casos de coma flotante, y secuencias: sube, baja,
igual, cambia dos veces, dosis parcial, parcial con corrección y vuelve a
subir). `verify_legacy_vectors.py` los reproduce byte a byte.

## Decisión técnica

### 1. Dónde vive la regla

Una sola implementación en el motor, `shared/bolus-engine`, paquete
`org.bolusai.engine.coverage` (`CandidateMealCoverage`, reglas
`legacy-meal-coverage-candidate-v1`): pura, determinista, en `commonMain` para
Android e iOS. Los gramos se llevan en décimas enteras y el avance proporcional
multiplica en decimal exacto los dígitos más cortos del `Double`, como
`Decimal(str(x))` de Python, de modo que los vectores coinciden al gramo. Android
no repite ninguna fórmula: `application/MealCoverage.kt` solo traduce la comida
y el registro.

### 2. La cobertura se deriva del registro de dosis

No hay una tabla de cobertura aparte. Cada dosis anotada para una comida
importada guarda en el registro (base de datos v3) un enlace: id y revisión de
la comida y un texto canónico `meal-coverage-v1` con la comida de entonces, lo
cubierto antes, los gramos que dosificó, la dosis recomendada ahora (el total, o
la primera parte de un dual), la corrección positiva tras el IOB y el paso de
redondeo de la versión del perfil usada. La cobertura es el plegado, en el orden
en que se anotaron, de las dosis **en vigor** enlazadas a la comida, con las
unidades puestas de cada una. Así:

- una dosis **anulada** en Historial deja de cubrir y sus gramos vuelven a ser
  nuevos;
- una dosis **corregida** cubre con sus unidades corregidas y en el lugar de la
  original.

Es una diferencia deliberada con Legacy, donde borrar un tratamiento no revierte
la cobertura.

### 3. Lo desconocido no es cero

La cobertura es desconocida, con su causa, si el registro está sin leer
(`meal_coverage.history.read_pending`), ilegible
(`meal_coverage.history.unreadable`), una dosis enlazada no se puede leer
(`meal_coverage.record.unreadable`) o apunta a una revisión más nueva que la
guardada (`meal_coverage.link.ahead_of_meal`). Entonces Bolo no calcula la comida
y lo dice; nunca presenta la diferencia como fiable. Un nutriente sin anotar
sigue desconocido también en los nuevos. Un registro sin empezar no tiene dosis
(no se pueden anotar sin empezarlo): su cobertura es cero conocido.

### 4. Bolo, la comida y el aviso

- Bolo dosifica, para una comida importada elegida, los gramos nuevos de los
  cuatro nutrientes. En la tarjeta de hidratos muestra «Total / Ya cubiertos /
  Nuevos» en cuanto una dosis cubre parte; si la comida bajó, avisa de que no se
  calcula insulina negativa, y si no hay hidratos nuevos lo dice.
- El formulario de la comida muestra las mismas líneas.
- El aviso de la comida leída al salir de MyFitnessPal (ADR 0035) añade «Ya
  cubiertos X g HC · nuevos Y g HC». La lectura y el aviso siguen sin tocar motor
  ni registro: `MealCoverageNotice` lee los borradores y el registro **en solo
  lectura** después de guardar y les pasa las líneas ya escritas; `verify.ps1`
  comprueba que ese archivo no escribe.
- Los gramos de la comida se redondean a décimas, como Legacy los normaliza.

### 5. Comprobación al anotar

La reserva de 10 minutos de Legacy sirve a un servidor con varios clientes. En un
solo dispositivo, al confirmar se vuelven a leer la comida elegida y el registro:
si la comida o sus dosis ya no son las del cálculo, no se anota, se descarta el
resultado y se pide recalcular (`meal_coverage.changed_since_calculation`). Si el
cálculo no permite construir el enlace (falta la corrección tras el IOB o el
paso), tampoco se anota (`meal_coverage.link.unavailable`). Aun en una carrera,
la cobertura se deriva de lo anotado y no se descuadra.

### 6. Cantidad puesta

- Bolo muestra «Calculadas: X U» y el campo «Cantidad puesta (U)» con esa cifra;
  el botón dice la cantidad tecleada. Se acepta un número válido no negativo
  (`DecimalInputs`); vacío, no numérico o negativo no se anota y se dice por qué.
- **0 U no se anota** (`dose.given.zero`): el registro no admite dosis de cero.
  Legacy guarda un tratamiento de 0 U que no cubre nada; en Next no anotar tiene
  el mismo efecto sobre la cobertura y el IOB.
- La dosis guarda `units` = la puesta (la que usa el IOB) y
  `calculated_units` = la calculada, en el mismo registro; el cálculo registrado
  no se reescribe. Una corrección en Historial conserva la calculada y el enlace.
- Una cantidad menor que la calculada avanza la cobertura en proporción, como en
  Legacy; una igual o mayor, o menor por menos de medio paso, la completa.
- **Máximo:** no se aplica el bolo máximo del perfil (ADR 0025) a la cantidad
  puesta, igual que `accept_manual` de Legacy. Lo que se anota es lo que la
  persona dice que se puso, no una recomendación. Queda como pregunta al
  propietario.
- Historial muestra «calculadas X U» junto a una dosis puesta con otra cantidad.

### 7. Bolo dual (ADR 0038)

El campo edita la **primera** dosis; el plan guarda la ahora, la después y el
total calculados y no cambia. La segunda dosis, en Inicio, tiene también el
campo, con la planificada como calculada; no se enlaza a la comida (Legacy no
toca la cobertura con la segunda parte). La cobertura usa como recomendada la
primera parte calculada.

### 8. Migración

`dose-ledger.db` v3 añade `calculated_units`, `meal_id`, `meal_revision` y
`meal_coverage`, con restricciones: solo en filas de dosis, y los tres de la
comida juntos o ninguno. v1 pasa a v2 + v3 y v2 a v3 en su sitio, solo si el
esquema coincide exactamente; las filas anteriores quedan sin calculada ni
enlace. Pruebas de dispositivo escritas para v1 → v3, v2 → v3 y versión más
nueva.

## Diferencias con Legacy

| Tema | Legacy | Next |
|---|---|---|
| Anular o corregir una dosis | no revierte la cobertura | se deriva de las dosis en vigor: se deshace o se reasigna |
| Reserva entre clientes | 10 minutos | comprobación al confirmar en el dispositivo |
| 0 U | guarda un tratamiento sin efecto | no se anota |
| Sesión de comida larga, huérfanos | tarjeta y detección en la web | no se portan; una identidad y una cobertura |
| Corrección tras el IOB | de la respuesta, a centésimas | de los pasos del motor, redondeada a centésimas |

## Preguntas abiertas para el propietario

1. ¿Se aplica el bolo máximo del perfil a la cantidad puesta? Opciones: (a) no,
   como ahora y como Legacy; (b) avisar sin bloquear; (c) bloquear por encima.
2. ¿Una cantidad puesta de 0 U debe quedar anotada (como en Legacy) en vez de
   no anotarse? Exigiría admitir dosis de cero en el registro.

## Pruebas

- Motor (JVM): vectores de Legacy (incrementos, asignaciones, secuencias),
  dosis anulada y corregida, desconocido nunca cero, códec del enlace.
- Registro: calculada y enlace validados; migración v3 (dispositivo, escrita).
- App (JVM): sube, baja, igual, cambia dos veces, parcial, anulada, corregida,
  causas, aviso, cantidad puesta y textos; Bolo de extremo a extremo con el motor.
- Dispositivo (escritas, sin ejecutar): campo de cantidad en Bolo y en la segunda
  dosis, «calculadas» en Historial.
