# ADR 0088: confirmación de valores poco plausibles e IOB escrito solo como respaldo

- Estado: **aceptado e implementado el 2026-12-06** (pruebas JVM; prueba de
  dispositivo nueva y dos adaptadas, compiladas y sin ejecutar en el Pixel)
- Fecha: 2026-12-06
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario, las dos reglas («Glucosa y dosis»
  y «Solo como respaldo», 2026-12-06); Claude, lo técnico
- Evidencia clínica requerida: ninguna nueva. Las reglas siguen siendo
  candidatas (`usableForTreatment = false`) y Next sigue sin autoridad de
  tratamiento
- Fuente de Legacy: `main` `e48c4ab896751091f323379b17c6211aff793487`, solo
  lectura (`docs/LEGACY_SOURCE_MAP.md` §39)
- Modifica: ADR 0024 (formulario de Bolo), ADR 0028 (origen del IOB), ADR 0039
  (preselección de las fuentes: el IOB ya no se elige) y ADR 0082 («Observado y
  no cambiado»: «El IOB escrito a mano»)

## Contexto

Dos puntos de la «Entrega C» (entradas de Bolo):

1. Bolo aceptaba sin preguntar cualquier glucosa escrita y cualquier total. Un
   dedo que escribe 35 en lugar de 350, o 1250 g en lugar de 125, llega al
   cálculo y, si la dosis se anota, a la nota local.
2. El IOB se podía escribir a mano aunque el registro de dosis lo calculara
   (selector «A mano» / «Del registro», con «A mano» por defecto). El ADR 0082 lo
   dejó anotado: el IOB escrito ya no sobrevivía a la dosis, pero seguía
   pudiendo sustituir al del registro.

## Decisión

### 1. Valores poco plausibles — «Glucosa y dosis»

Decisión del propietario (2026-12-06). Bolo **pregunta, no bloquea**:

- **Glucosa escrita fuera de 40–400 mg/dL**: el intervalo que mide el sensor
  Dexcom G7 según su guía de usuario. Al calcular, en lugar del resultado sale
  «¿Es correcta la glucosa?» con el número escrito: «Has escrito 35 mg/dL. El
  sensor mide de 40 a 400 mg/dL. ¿Es correcto?». 40 y 400 no preguntan; 39 y
  401 sí; los decimales se comparan tal como se escriben.
- **Total por encima de 12 U**: la cifra a partir de la cual `bolus_ai` pregunta
  «¿Confirmas los carbohidratos?» (`backend/app/bot/llm/prompt.py:83-86`).
  El resultado se ve, y donde se anota la dosis sale «¿Es correcta esta dosis?»
  con la dosis y las entradas principales: «La dosis calculada es de 12,5 U,
  más de 12 U. Hidratos: 125 g · Glucosa: 190 mg/dL. ¿Es correcto?». 12,0 U no
  pregunta; 12,5 U sí.

Cada pregunta tiene dos salidas, sin banners de «bloqueado» ni botones
desactivados (uso en paralelo, 2026-12-03):

- **«Sí, es correcto»**: el resultado es exactamente el del motor; debajo del
  total queda la línea de lo confirmado con su código.
- **«Corregir»**: se descarta el resultado, se conserva lo escrito y se abre la
  tarjeta que revisar (la glucosa; para la dosis, los hidratos, que es lo que
  pregunta `bolus_ai`).

Primero la glucosa (antes de enseñar el resultado) y después la dosis (antes de
poder anotarla). Lo que **no** pregunta:

- la glucosa de Dexcom (ya viene del sensor);
- una glucosa escrita caducada, ilegible o en blanco: el cálculo no la usa, y
  la que no es un número sigue bloqueando como antes (ADR 0082);
- un total bloqueado, que no se puede anotar.

**Validez de la respuesta.** Una confirmación vale para ese resultado y esos
valores exactos (glucosa escrita con su instante; dosis con la huella de
entradas y el instante del cálculo). Cualquier cambio del formulario, un
resultado descartado o un resultado nuevo —también el que Bolo recalcula solo
con `invalidateIfChanged` en su tic de 30 s (ADR 0084)— vuelve a preguntar.
Seguridad antes que comodidad: un recálculo pregunta otra vez aunque el valor
no haya cambiado.

**El tic no molesta.** La pregunta no es un diálogo de la plataforma: es una
tarjeta que se dibuja desde el estado del modelo en cada repintado. El tic la
vuelve a pintar igual, sin cerrarla ni contestarla; solo cambia si el
resultado deja de estar vigente, y entonces la pregunta es la del resultado
nuevo. Un botón de una pregunta que ya no está pendiente no hace nada.

**Dónde vive la regla.** `EntryChecks` (capa de aplicación, Kotlin puro y
probado en JVM): umbrales, decisión de preguntar, preguntas y bloque de
auditoría. Es una validación de entradas y del total devuelto, no una fórmula
de dosis: no entra en el motor único ni cambia la petición, el total ni la
huella. El modelo de Bolo guarda las respuestas; la vista solo dibuja.

### 2. IOB escrito — «Solo como respaldo»

Decisión del propietario (2026-12-06), como `bolus_ai`, que solo acepta un IOB
manual cuando el suyo no está disponible
(`backend/app/services/bolus_calc_service.py:399-455`):

- **El registro calcula el IOB** → Bolo lo usa y no hay campo ni selector para
  sobrescribirlo. La tarjeta dice «Del registro · 1 U» y «Se calcula con las
  dosis anotadas; no se escribe a mano». Lo que se haya escrito antes se
  ignora: la petición es la del registro, byte a byte.
- **El registro no lo puede calcular** (sin leer, ilegible, sin empezar,
  incoherente —dosis con hora posterior, identidad duplicada…—, acción de la
  insulina ausente o inválida, ajustes sin confirmar) → la tarjeta se abre con
  la causa real («El registro no puede calcular el IOB: El registro de dosis
  está sin empezar») y el campo «IOB (U)» como respaldo:
  - en blanco: sigue desconocido y bloquea con la causa del registro, nunca 0
    (la petición es la de antes con el registro bloqueado);
  - un número, también 0: declaración explícita de la persona; entra como el
    IOB manual de antes (`iob.manual_entry_unverified` en el motor) y queda
    marcado con `iob.typed_fallback`, su valor y las causas del registro;
  - un texto que no es número: `iob.manual.invalid`, bloquea.
- **Registro recién empezado** (ADR 0055): calcula con lo anotado, no es «no
  calculable» y no ofrece respaldo.
- El IOB escrito sigue sin sobrevivir a la anotación de la dosis (ADR 0082).

El IOB ya no se elige: desaparecen `IobChoice`, el selector «A mano» / «Del
registro» y su preselección (ADR 0039). La decisión es `FallbackIob`, en
`TestCalculation.kt` (capa de aplicación; es el único caso de uso que puede
llamar al IOB candidato, ADR 0026 y 0028, comprobado por `verify.ps1`): calcula el IOB del registro con el motor único y, solo si queda
bloqueado, usa lo escrito.

### 3. Códigos estables, resultado y auditoría

| Código | Qué dice | Dónde |
|---|---|---|
| `entry.glucose.outside_sensor_range.confirmed` | glucosa escrita fuera de 40–400 mg/dL confirmada: valor, unidad, intervalo e instante de escritura | línea bajo el total y auditoría |
| `entry.dose.above_threshold.confirmed` | total por encima de 12 U confirmado: total, umbral, hidratos y glucosa | línea bajo el total y auditoría |
| `iob.typed_fallback` | IOB escrito como respaldo: valor y causas del registro | línea bajo el total y auditoría |

El registro de auditoría de una dosis anotada añade al final el bloque
`entry.rule_set=next-entry-checks/v1`, `entry.validation=…` y una línea
`entry.declared=` por cada código, con el códec
`bolus-ai-next/calculation-audit-result/v6`. **Sin nada confirmado ni escrito
el registro es el v3, v4 o v5 de antes, byte a byte**, y en ningún caso cambian
la petición ni la huella de entradas. `CalculationAudit` comprueba que cada
confirmación es una pregunta de ese mismo cálculo y que el IOB escrito es el de
la petición (`calculation_audit.entry_does_not_match_calculation`). No se anota
una dosis con una pregunta pendiente.

### 4. Con los avisos de seguridad (ADR 0087) y el dual automático (ADR 0089)

- Con una glucosa escrita pendiente de respuesta, Bolo no enseña el total, pero
  sí, bajo la pregunta, la guía de hipoglucemia y la comprobación de bajada
  rápida del resultado guardado: una glucosa baja real no se queda sin su guía
  mientras se contesta, y nada de ello cambia la dosis. Al confirmar, el
  resultado aparece con los mismos avisos. Con «Corregir» no queda resultado
  ni guía para ese valor; la bajada rápida, que no depende de lo escrito, se
  sigue diciendo con el siguiente resultado.
- La pregunta por la dosis va donde se anota la dosis, bajo los avisos.
- Responder nunca toca la entrega: la elección de simple o dual de la persona
  sobrevive a «Corregir» y a «Sí, es correcto», y sin elección Bolo sigue
  preseleccionando como antes.

## Pendiente (no se inventa)

- **Hidratos**: sin cifra del propietario; no se pregunta por ellos.
- **IOB escrito**: sin cifra del propietario; no se pregunta por un IOB alto.
- **Perfil en mmol/L**: el intervalo 40–400 está en mg/dL y no se convierte;
  con un perfil en otra unidad la glucosa escrita no pregunta. Bolo escribe la
  glucosa en mg/dL, así que hoy el caso no se da sin otro cambio.
- **«Dosis muy alta» de `bolus_ai` por encima de 20 U** y los avisos de
  hipo/hiperglucemia severa del mismo `prompt.py`: no forman parte de esta
  decisión.

## Alternativa iOS

`EntryChecks` y `FallbackIob` son Kotlin sin Android: reglas y umbrales pasan a
iOS con el mismo módulo del caso de uso (o, si se mueve a `shared/`, como
código común), con las mismas pruebas. La pregunta es una tarjeta del propio
formulario con dos botones, sin API exclusiva de Android.

## Pruebas

- `EntryChecksTest`: glucosa escrita 39, 40, 400, 401, 39,9 y 400,1; no
  numérica (bloquea, no pregunta); Dexcom, caducada y perfil en mmol/L no
  preguntan; total 12,0 y 12,5 U; orden glucosa→dosis; registro sin
  confirmación igual byte a byte y bloque `entry.*` al final con él; una
  confirmación de otro cálculo se rechaza; «Sí, es correcto» y «Corregir» con
  su efecto; otra glucosa, un recálculo o un resultado no vigente vuelven a
  preguntar; un repintado no cierra la pregunta.
- `FallbackIobTest`: registro que calcula → sin campo y lo escrito ignorado;
  registro recién empezado → sin respaldo; cada causa (sin leer, ilegible, sin
  empezar, sin acción de la insulina, sin confirmar, dosis futura) → campo con
  su causa y, en blanco, bloqueo con esa causa; 0 escrito → marcado en
  resultado y auditoría; texto no numérico; el IOB escrito se va con la dosis.
- Adaptadas: `DoseHistoryCalculationTest` (lo escrito no sustituye al
  registro; el aviso de apilamiento se prueba sin acción de la insulina para
  seguir con IOB 0), `TestCalculationTest`, `BolusLayoutTest`,
  `DualDeliveryTest` (la causa real del IOB en blanco) y
  `AutosensIntegrationTest` (la dosis de 4 U pasa a hace 5 h para que el IOB
  del registro siga siendo 0; la dosis diaria es la misma).
- Dispositivo (compiladas, sin ejecutar): nueva
  `TestCalculationDeviceTest.implausibleValuesAreAskedAboutAndTheIobIsTypedOnlyAsAFallback`;
  adaptadas `ActivityDeviceTest.boloTakesTheAmountGivenBeforeNotingTheDose` y
  `AutosensDeviceTest` (ya no pulsan «A mano»: el IOB es el del registro).
- Con los ADR 0087 y 0089: `BolusSafetyScreenTest.aLowGlucoseBeingAskedAboutKeepsItsWarningsBeforeAndAfterTheAnswer`,
  `EntryChecksTest.theAnswersLeaveTheDeliveryChoiceAlone` y, en dispositivo
  (compilada, sin ejecutar),
  `TestCalculationDeviceTest.aLowGlucoseBeingAskedAboutKeepsItsSafetyWarnings`.
