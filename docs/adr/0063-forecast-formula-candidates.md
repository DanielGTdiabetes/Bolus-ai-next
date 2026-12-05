# ADR 0063: «Glucosa futura» — fórmulas candidatas, medidas y no dibujadas

- Estado: **aceptado e implementado el 2026-12-05**
- Fecha: 2026-12-05
- Fase y criterio de aceptación: fase 4 de
  [`FORECAST_CHART_PLAN.md`](../FORECAST_CHART_PLAN.md); cobertura parcial de
  LF-015
- Responsables de decisión: el propietario pidió la fase el 2026-12-05 («sigue
  con la fase 4»); el criterio para dibujar una fórmula (decisión 7 del plan)
  es suyo y lo fijó el 2026-12-05, después de esta entrega. Claude lo técnico (delegación de
  2026-11-28)
- Evidencia clínica requerida: ninguna regla de dosis. Los candidatos son
  reglas observadas con validación pendiente
  (`FormulaCandidateRules.VALIDATION = "pending"`, `usableForTreatment = false`)
- Legacy: `main` `e48c4ab896751091f323379b17c6211aff793487`, solo lectura. No
  se leyó la base de datos de producción para este cambio

## Contexto

La medición del 2026-12-03
([revisión](../audit/legacy-forecast-review-2026-12-03-e48c4ab8.md), §7) mostró
que el núcleo de la fórmula de `bolus_ai` falla más que suponer que la glucosa
se queda igual. El plan decidió no dibujar ninguna fórmula hasta que una lo
supere, y medirlas dentro de Next con sus propios registros. El ADR 0057 dejó
el banco de medida con dos candidatos: «se queda igual» y la mediana de la
banda.

## Decisión

### 1. Candidatos

`engine.forecast.FormulaCandidates` (reglas `forecast-formula-candidates-v1`)
construye, a partir de los ajustes y de los dos registros locales:

- **fórmula completa** con la curva de insulina de los ajustes:
  `glucosa del ancla − sensibilidad × insulina que actúa hasta el horizonte +
  sensibilidad / ratio × hidratos absorbidos hasta el horizonte`;
- **solo insulina** con esa misma curva, para ver qué parte del error pone
  cada término;
- la **fórmula completa con cada una de las otras curvas** (`walsh`,
  `bilinear`, `fiasp`, `novorapid`, `linear`), sobre los mismos casos.

La insulina que actúa y los hidratos absorbidos son diferencias del IOB y del
COB candidatos del motor único (ADR 0026 y 0037) entre el ancla y el horizonte,
con el supuesto del carril (ADR 0040): cuentan solo las dosis y comidas
anotadas hasta el ancla, que es lo que un pronóstico hecho en ese momento
podía saber. No hay fórmula ni literal clínico nuevo.

No se portan de Legacy la deriva basal, la tendencia, la amortiguación
«anti-pánico», los perfiles de absorción ni el tratamiento de grasa y proteína
(§6 del plan). La variante «bolo neutro» de la revisión no se construye: el
registro de Next no enlaza una dosis con su comida, y repartir los hidratos
«que cubre el bolo» exigiría inventar ese enlace.

### 2. Nada se inventa

- Sensibilidad y ratio: el tramo de los ajustes que corresponde al minuto local
  del ancla, con las mismas condiciones que el cálculo del bolo (versión
  confirmada, tramos que cubren el día, valor configurado y mayor que cero).
- La fórmula solo está trazada en mg/dL: con los ajustes en mmol/L no dice
  nada (`formula.glucose_unit.not_traced`); no convierte.
- Una curva que necesita el pico y los ajustes no lo tienen no se mide y dice
  la causa. Sin acción de la insulina no hay ningún candidato. Un registro sin
  leer o sin empezar deja sin medir lo que lo necesita, nunca `0`.
- Un ancla para la que el candidato no puede decir nada cuenta como «sin
  predecir» y no entra en el error.

**Límite conocido.** Next solo conserva la versión actual de los ajustes
(ADR 0034): todos los días pasados se miden con la sensibilidad, el ratio y la
acción de la insulina de ahora. La tarjeta lo dice. Cambiar un ajuste cambia
la medida de todo el periodo.

### 3. Banco de medida

`GlucoseOutcomes.bench` añade a cada fila el recuento de hipos: cuántas anunció
el candidato (menos de 70 mg/dL), cuántas de esas no ocurrieron, cuántas
ocurrieron y cuántas no anunció. El corte de 70 es el de la medición de la
revisión (§7.3), para poder comparar; es un corte de medida, no un umbral de
tratamiento ni una alerta. Cada caso se pregunta una sola vez al candidato.

### 4. Android

Diagnóstico → «Banco de medida de la glucosa futura» lista cada candidato con
su error a 30, 60 y 120 min, junto a «se queda igual» en los mismos casos, por
contexto, y sus hipos. La medida se hace fuera del hilo principal, una vez por
lectura, por estado de los registros y por ajustes; mientras tanto la tarjeta
dice «midiendo». **Ninguna pantalla dibuja una fórmula** ni ofrece una acción a
partir de ella.

## Lo que no cambia

Motor de dosis, bloqueos, persistencia y versión del motor
(`0.11.0-candidate`). Nada se guarda ni se envía. `bolus_ai` no se toca.

## Decisión 7 del propietario (2026-12-05)

Con qué cifras una fórmula pasa a dibujarse: error medio menor que «se queda
igual» a 30, 60 y 120 min en los tres contextos y menos de un 5 % de hipos
anunciadas que no ocurren, sobre al menos 60 días de registros de Next. El
propietario lo fijó el 2026-12-05 al ver la primera lectura del banco:
«Sí, probaremos de momento así y en un futuro veremos si encontramos una mejor forma».

- Es un criterio de presentación y es revisable por él. No aprueba ninguna
  fórmula ni regla clínica y no cambia el motor ni las reglas
  `forecast-formula-candidates-v1`, que siguen como candidatas.
- Primera lectura (2026-12-05, Diagnóstico del teléfono, dos días de registros
  de Next): ninguna candidata mejora a «se queda igual» en el conjunto a
  ningún plazo y ninguna de las hipos que anunciaron ocurrió. No se dibuja
  ninguna. Las cifras no se guardan en el repositorio.
- El banco se vuelve a leer cuando los registros de Next cubran 60 días (hacia
  febrero de 2027). Dibujar una fórmula que pase exigiría su propio ADR.

### Revisión del criterio (2026-12-05)

El mismo día el propietario preguntó si hay un cálculo fiable para la curva y
aceptó revisar el criterio (decisión 9 del plan): el historial de `bolus_ai`
vale como base de medida, sin esperar a 60 días de Next, y una línea se dibuja
solo hasta el plazo en el que gane. Preguntado «¿Lanzo esa medición contra el
NAS con esos dos cambios en el criterio?», respondió: «Sí, lánzala».

La [medición](../audit/legacy-forecast-candidates-2026-12-05-e48c4ab8.md)
descarta la fórmula corregida con lo observado y encuentra que un modelo
ajustado con sus lecturas (nivel de ahora y cambio reciente) gana a «se queda
igual» en los tres plazos y los tres contextos. Ese modelo no es ninguno de
los candidatos de este ADR; se dibuja desde ese día con el
[ADR 0076](0076-glucose-trend-line.md). Las reglas
`forecast-formula-candidates-v1` no cambian.

## Alternativa iOS

Todo el cálculo está en el motor compartido. iOS solo necesita resolver el
minuto local de un instante en la zona de los ajustes, como Android.

## Pruebas

- Motor: `FormulaCandidatesTest` (8) y dos casos nuevos en
  `GlucoseOutcomesTest`, con registros sintéticos de resultado conocido; uno
  comprueba que recortar el historial a las dosis que aún actúan no cambia
  ningún valor frente al IOB candidato.
- Android JVM: `ForecastBandBlockTest` (dos casos nuevos).
- Dispositivo: `ForecastBandDeviceTest#diagnosticoShowsTheBenchAndTheSeed`.

## Reversión

Revertir el commit: el banco vuelve a medir solo «se queda igual» y la mediana
de la banda. No hay datos guardados que migrar.
