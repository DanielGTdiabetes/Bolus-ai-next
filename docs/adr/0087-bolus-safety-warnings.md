# ADR 0087: Avisos de seguridad en Bolo — bajada rápida y guía de hipoglucemia

- Estado: **aceptado e implementado el 2026-12-06**, salvo la decisión 5
  («Parado», abajo)
- Fecha: 2026-12-06
- Fase y criterio de aceptación: «Entrega B» de las decisiones del propietario
  del 2026-12-06 (avisos de seguridad en Bolo)
- Responsables de decisión: el propietario fijó las cifras y sus fuentes
  (decisiones 4, 5 y 6 del 2026-12-06); Claude lo técnico (delegación de
  2026-11-28)
- Evidencia clínica requerida: ninguna regla de dosis. Son avisos con reglas
  candidatas (`BolusSafetyRules.VALIDATION = "pending"`,
  `usableForTreatment = false`)
- Legacy: no interviene. `bolus_ai` no tiene estos avisos en su calculadora; la
  pendiente reutilizada es la de los avisos de glucosa (ADR 0053), ya portada
  con su SHA `e48c4ab896751091f323379b17c6211aff793487`
- Amplía: ADR 0053 (avisos de glucosa), ADR 0084 (repintado de Bolo)

## Contexto

Bolo calcula y se para por debajo de 70 mg/dL (parada observada en Legacy,
LC-007), pero no decía nada si la glucosa caía deprisa ni qué hacer cuando se
paraba. El propietario pidió el 2026-12-06 tres avisos con cifras de fuentes
publicadas y sin tocar la dosis.

## Decisiones del propietario (2026-12-06)

4. **Glucosa bajando rápido.** Aviso con «una flecha o más»: una bajada de
   2 mg/dL por minuto o más. Fuente: la flecha simple de bajada de la guía de
   usuario del Dexcom G7 (de 2 a 3 mg/dL por minuto, de 60 a 90 mg/dL en
   30 minutos). Solo aviso: no cambia la dosis.
5. **Hipoglucemia prevista tras la dosis propuesta.** Aviso si el pronóstico
   baja de 70 mg/dL en los próximos 30 minutos, más destacado si baja de
   54 mg/dL. Fuentes: niveles 1 y 2 del consenso, ADA Standards of Care 2026
   §6, tabla 6.4; SEEN 2020. Solo aviso.
6. **Guía de hipoglucemia** cuando Bolo se para por glucosa baja: regla del 15
   (ADA 2026 §6; SEEN 2020), «toma 15 g de hidratos rápidos y vuelve a medir en
   15 minutos; si sigues por debajo de 70, repite»; por debajo de 54, pedir
   ayuda o glucagón si no se puede tragar. Solo texto.

## Decisión técnica

### 1. Motor único

`engine.safety.BolusSafety` (reglas `bolus-safety-warnings-v1`). Cada cifra es
una constante con nombre de `BolusSafetyRules`, con su decisión y su fuente:
`RAPID_FALL_AT_OR_ABOVE_MGDL_PER_MIN = 2.0`, `HYPO_LEVEL_1_BELOW_MGDL = 70`,
`HYPO_LEVEL_2_BELOW_MGDL = 54`, `HYPO_TREATMENT_CARBS_GRAMS = 15` y
`HYPO_RECHECK_MINUTES = 15`. Ningún valor nuevo.

- **Bajada rápida.** La pendiente es la de los avisos de glucosa, sin
  duplicarla: `CandidateGlucoseAlerts.slopeWindow` y `CandidateGlucoseAlerts.slope`
  se extraen de su evaluación (de la primera a la última lectura de los
  30 minutos anteriores a la última, si distan al menos 5 minutos). Los avisos
  de glucosa siguen exactamente igual: sin pendiente usan el `0` de Legacy y su
  umbral de 1,5 no cambia. Bolo avisa con pendiente ≤ −2,0 mg/dL por minuto.
  La flecha del productor no entra en la regla ni en la dosis.
- **Tres estados explícitos** (`RapidFallCheck`): `Falling`
  (`bolus_safety.rapid_fall.warning`), `Clear`
  (`bolus_safety.rapid_fall.clear`) y `NotCalculable(causa)`. Sin pendiente
  nunca hay «sin aviso»: fuente ilegible (su causa), sin lecturas
  (`no_readings`), lectura posterior a ahora (`future_reading`), dos lecturas
  con la misma hora (`duplicate_reading`), última lectura más antigua que la
  vigencia que declara la plataforma (`latest_expired`; en Android, los
  10 minutos aprobados para Dexcom, `DexcomReadingValidity.MAX_AGE_MS`),
  lecturas solo antes de la ventana (`gap`) o insuficientes
  (`too_few_readings`). El motor no declara una vigencia propia.
- **Guía de hipoglucemia** (`HypoGuide`): aparece cuando el resultado lleva la
  parada existente (`glucose.below_legacy_hypo_stop`); nivel 2
  (`bolus_safety.hypo_guide.level_2`) si la glucosa que usó es menor de 54
  mg/dL, nivel 1 si no.
- **La dosis no cambia.** `BolusSafety` lee la petición y el resultado y no los
  toca; los códigos viajan aparte, no en `CandidateResult.warnings`, ni en la
  huella, ni en la auditoría. La versión del motor no cambia
  (`0.12.0-candidate`). Las pruebas comprueban que el resultado es idéntico con
  bajada, sin bajada y sin poder comprobarla.

### 2. Android

- `BolusSafetyInputs` lee las lecturas de la última hora como las leen los
  avisos de glucosa (`GlucoseAlertInputs.glucose`) y pasa la vigencia aprobada
  de Dexcom. Un registro que no se puede leer es una causa, nunca una lista
  vacía.
- `TestCalculationScreen` evalúa los avisos en cada repintado con el reloj
  inyectado; el tic de Bolo (ADR 0084) repinta y por tanto los recalcula.
- Bajo el total, en la tarjeta del resultado: la guía (nivel 2 en 18 pt,
  nivel 1 en 16 pt, en negrita y color de error) y una línea de bajada rápida:
  - «Glucosa bajando rápido: 2,4 mg/dL por minuto» (negrita, color de error);
  - «Sin bajada rápida de la glucosa» (discreta);
  - «Bajada rápida sin comprobar: …» con su causa en palabras.
- El método (ventana, pendiente con signo, umbral, códigos y reglas) va a los
  detalles plegados, con una línea que dice que la hipoglucemia prevista tras
  la dosis no se calcula. Ningún texto nombra `bolus_ai`, Legacy ni Hermes; sin
  avisos de política ni botones desactivados (AGENTS §3, 2026-11-28 y
  2026-12-03).

Textos de la guía:

- Nivel 1: «Glucosa baja: toma 15 g de hidratos rápidos y vuelve a medir en
  15 minutos. Si sigues por debajo de 70 mg/dL, repite.»
- Nivel 2: «Glucosa muy baja, menos de 54 mg/dL: pide ayuda. Si no puedes
  tragar, necesitas glucagón.» seguido del texto del nivel 1.

## Parado: hipoglucemia prevista tras la dosis (decisión 5)

No se implementa porque el motor no tiene una forma de proyectar la glucosa
con la dosis propuesta sin una fórmula nueva:

- La línea de tendencia (ADR 0076, `glucose-trend-v1`), el único pronóstico de
  glucosa que se dibuja, no cuenta dosis ni comidas; su ADR dice que «no sirve
  para simular un bolo», que no anuncia hipoglucemias y que «un aviso de
  hipoglucemia necesita otro modelo».
- «Con este bolo» y «¿Y si…?» (ADR 0068) añaden la dosis al carril de insulina
  e hidratos que quedan por actuar, pero no lo convierten en glucosa: la
  simulación de glucosa de Legacy se descartó con el visto bueno del
  propietario (decisión 8 del plan).
- Las fórmulas candidatas (ADR 0063) sí admitirían una dosis añadida, pero se
  miden y no se dibujan: fallan más que «se queda igual» y ninguna cumple el
  criterio de la decisión 7. Usarlas para avisar sería dar por buena una
  fórmula descartada.

Decisión del propietario (2026-12-06), preguntado si dejarlo apagado o usar la
previsión de Legacy sumando la dosis propuesta: «Déjalo apagado». El aviso no
se implementa; la tarjeta no dice nada de ello y los detalles plegados dicen
que no se calcula, nunca «sin riesgo». Retomarlo exigiría una nueva decisión
suya sobre qué modelo, medido con qué criterio, puede anunciarlo.

## Alternativa iOS

Todo el cálculo está en `shared/bolus-engine` (común). Un cliente iOS pasa sus
lecturas guardadas y la vigencia de su fuente, y escribe los textos; no hay API
exclusiva de Android.

## Pruebas

- Motor, `BolusSafetyWarningsTest` (19): bajada justo por debajo (1,97), en
  (2,0) y por encima de 2 mg/dL por minuto; subida y glucosa estable; la
  pendiente es la de los avisos de glucosa; fuente ilegible, sin lecturas, una
  sola, demasiado juntas, hueco, caducada (10 min sí, 11 no), futura y
  duplicada dan «no calculable»; regresión: ningún caso sin datos da «sin
  aviso»; guía en 70 (no), 69 y 54 (nivel 1), 53 y 40 (nivel 2), sin glucosa
  (no); la dosis, su huella y sus avisos son idénticos con cualquier aviso.
  `CandidateGlucoseAlertsTest` sigue verde tras extraer la pendiente.
- Android JVM, `BolusSafetyScreenTest` (6): textos de los tres estados y de
  cada causa, guía con la parada en 70 y el nivel 2 bajo 54, la dosis no
  cambia, detalles plegados sin nombres del proyecto y recálculo con cada tic
  (`BolusRefresh` con reloj inyectado).
- Dispositivo, `TestCalculationDeviceTest#theSafetyWarningsSitNextToTheResultAndFollowTheTick`:
  con glucosa 50 y lecturas sintéticas, guía de nivel 2 y aviso de bajada bajo
  el total; el tic cambia la línea a «sin bajada» y a «sin comprobar» y el total
  sigue en 0. **Compila; no se ha ejecutado en el teléfono en esta entrega.**
- `scripts/verify.ps1` exige en `BolusSafetyWarnings.kt` las marcas de
  resultado no terapéutico y permite a `BolusSafetyInputs` leer la gráfica.

## Reversión

Revertir los commits. No hay datos guardados, esquema ni migración; los avisos
de glucosa quedan igual.
