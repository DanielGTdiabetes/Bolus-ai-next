# ADR 0048: la estrategia Warsaw pasa de Bolo a Ajustes

- Estado: **aceptado e implementado el 2026-12-04** (pruebas JVM y de
  dispositivo; véase «Pruebas»)
- Fecha: 2026-12-04
- Fase y criterio de aceptación: fases 3 y 7; cobertura de LF-002 (ajustes de
  cálculo) y LC-008 (Warsaw)
- Responsables de decisión: el propietario pidió el 2026-12-04 llevar la
  estrategia a Ajustes (petición aceptada junto al ADR 0047); Claude lo técnico
  y lo que ocurre con los ajustes guardados antes, sin rellenar nada
- Evidencia clínica requerida: ninguna regla nueva. La regla Warsaw sigue siendo
  la candidata del ADR 0029, con validación pendiente
- Amplía: ADR 0029 (la estrategia deja de ser una opción de cada cálculo),
  ADR 0027 (mismo modelo que la curva de insulina) y ADR 0034 (ajustes como
  formulario y copias antiguas)

## Contexto

En el ADR 0029 la estrategia Warsaw («automática» o «normal», `strategy` de
`BolusRequestV2` en Legacy) era una opción de cada cálculo: Bolo la mostraba en
la fila «Hidratos» con «Automática» marcada de inicio, el valor por defecto de
la petición en Legacy. El propietario pidió el 2026-12-04 que Bolo muestre solo
el cálculo (ADR 0047) y que esa elección viva en Ajustes → Cálculo con el resto
de reglas nutricionales. En Ajustes todo es una declaración del perfil, sin
valores por defecto (AGENTS.md §3, ADR 0034).

### Auditoría de Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`.

- `backend/app/models/bolus_v2.py`: `strategy: Literal["auto", "normal"] =
  "auto"` es un campo de la petición, no un ajuste del usuario.
  `backend/app/dtos/math_models.py` lo copia y `bolus_engine.py` usa el factor
  dual solo si `total_kcal >= warsaw_trigger and strategy != "normal"`.
- Ningún cliente lo envía: `frontend/src/lib/onlineBolusPayload.js` no tiene el
  campo y todas las construcciones de `BolusRequestV2` del bot
  (`bot/service.py`, `bot/tools.py`, `bot/bolus_snapshot.py`), de
  `api/vision.py` y de `services/bolus_split.py` lo omiten. En la práctica
  bolus_ai calcula siempre en «auto»; «normal» solo se alcanza llamando a la API
  a mano. El `strategy` de `useBolusCalculator.js` es el plan de bolo dual, otra
  cosa.

## Decisión

1. **Esquema de contenido 7 del perfil.** Añade un único campo,
   `warsaw_strategy`, con los códigos de Legacy `auto` y `normal`
   (`WarsawStrategyCode`). Es un ajuste del perfil como la curva de insulina: o
   declarado, o «sin elegir». No añade límites numéricos. El texto canónico
   lleva una línea `warsaw_strategy=` tras `insulin_curve=` solo en el esquema
   7; los textos y huellas de los esquemas 1 a 6 no cambian.
2. **Sin valor por defecto.** Unos ajustes nuevos empiezan «sin elegir» y la
   pantalla no preselecciona nada. Que Legacy use `auto` por omisión es
   evidencia de lo que hace bolus_ai, no una declaración del usuario.
3. **Ajustes guardados antes (esquemas 1 a 6).** No tienen el campo y lo
   conservan desconocido para siempre: la migración no rellena nada, como con
   los límites, la acción de la insulina y el bolo dual. Al elegir una opción,
   el editor pasa al esquema 7 con lo demás intacto; al volver a «sin elegir»
   en esa misma edición regresa al esquema de partida y no crea versión.
   Ajustes muestra el aviso «Los ajustes guardados no tienen estrategia
   Warsaw…» hasta que se guarda una elección, y la ayuda dice que bolus_ai
   calcula siempre en automática para que la comparación en paralelo sea
   directa.
4. **Qué se bloquea.** Una estrategia desconocida (`profile.warsaw_strategy.
   not_in_schema` o `.not_configured`) bloquea solo el paso de comida que la
   necesita: con grasa y proteína por encima de 50 kcal y algún factor Warsaw
   distinto de 0. Una comida sin grasa ni proteína, de 50 kcal o menos, o con
   Warsaw desactivado no la lee y se calcula igual. Bolo da la causa: «Elige la
   estrategia Warsaw en Ajustes → Cálculo». Nunca se lee como `auto`.
5. **Motor.** `CandidateRequest.warsawStrategy` pasa a ser
   `Input<WarsawStrategy>`, sin valor por defecto en la API. Lo lee solo donde
   decide entre los dos factores. El códec de la petición pasa a
   `candidate-request/v7`: la línea `warsaw_strategy` puede llevar la causa de
   su ausencia (`~causa`), y la huella de entradas sigue cubriendo la
   estrategia. Motor `0.10.0-candidate`; el conjunto de reglas no cambia. La
   réplica en sombra (ADR 0030) sigue probando `auto` y `normal` explícitos.
6. **Caso de uso.** `TestCalculation.request` toma la estrategia de la última
   versión del perfil (`TestCalculation.warsawStrategy`), no del formulario. El
   formulario de Bolo deja de tenerla y la fila «Grasa y proteína (Warsaw)»
   desaparece.
7. **Almacenamiento: `clinical-profile.db` v6.** Tabla nueva
   `profile_warsaw_strategy` (una fila por versión de esquema 7; `NULL` es
   «sin elegir») con los mismos disparadores que la curva: nunca se actualiza,
   solo se inserta para la última versión y solo se borra por debajo de la
   marca de retención (ADR 0034). Las versiones anteriores no tienen fila; una
   fila de una versión anterior al esquema 7, una fila huérfana, un código
   desconocido o una versión 7 sin fila son corrupción y la lectura falla
   cerrada. La migración v1–v5 → v6 se hace en una transacción: verifica la
   definición congelada, añade lo que falte (v2 a v5) y la tabla nueva, vuelve
   a probar las versiones y aplica la retención del ADR 0034; si falla, el
   archivo queda como estaba. Las definiciones de v1 a v5 no se tocan.
8. `verify.ps1` comprueba que el perfil y el motor nombran las mismas
   estrategias en el mismo orden, como ya hacía con las curvas.

## Alternativas descartadas

- **Rellenar `auto` en la migración o preseleccionarlo.** Es lo que hace
  bolus_ai, pero convertiría un valor por defecto de la petición en una
  declaración del usuario que nunca hizo (AGENTS.md §3). El coste de no
  hacerlo es una elección en Ajustes, una sola vez, con aviso y causa visibles.
- **Guardarla como límite numérico (`0`/`1`) en `profile_limits`.** Evitaba la
  migración, pero mezclaba un código de texto con decimales y obligaba a
  inventar una codificación; la curva ya marcó el camino para un ajuste de
  opciones.
- **Dejar `auto` como valor por defecto en la API del motor.** Cualquier
  llamada nueva calcularía con una estrategia no declarada sin decirlo.

## Consecuencias

- Tras instalar esta versión, mientras no se elija la estrategia en Ajustes,
  una comida con grasa y proteína que active Warsaw queda bloqueada en Bolo con
  su causa; el resto de cálculos no cambia. Elegir «Automática» reproduce el
  comportamiento anterior de Next y el de bolus_ai.
- Cada cálculo registrado guarda la estrategia en su texto de petición y en la
  huella; las versiones del perfil la guardan en su huella de contenido.
- Ningún cambio de autoridad: `usableForTreatment` sigue en `false` y Next no
  escribe en Dexcom ni Nightscout.

## Pruebas

- `ProfileWarsawStrategyTest` (común): códigos, esquema 7, sin default,
  esquemas 1–6 desconocidos, paso de esquema al elegir y vuelta al limpiar,
  texto canónico y decodificación estricta, huella, guardado y arrastre.
- `CandidateNutritionTest`: estrategia desconocida bloquea solo la comida que
  la necesita; la huella distingue `auto`, `normal` y desconocida.
- `NutritionCalculationTest`, `DualDeliveryTest`: estrategia tomada del perfil,
  causas `not_in_schema` y `not_configured`, texto de la causa en Bolo.
- `ClinicalProfileSchemaTextTest`: texto congelado de v6 (SHA-256 de las
  adiciones) sin tocar v1–v5.
- Dispositivo: `ClinicalProfileWarsawStrategyDeviceTest` (migración desde v5,
  migración fallida que deja v5, persistencia y arrastre, disparadores,
  filas manipuladas), `ClinicalProfileRetentionDeviceTest` (migración desde
  v1, v2, v3, v4 y v5 a v6, con su reversión), `ClinicalProfileDeviceTest`
  (elección en Ajustes sin preselección, recreación y guardado) y
  `TestCalculationDeviceTest` (Bolo ya no tiene la fila Warsaw). El resto de
  pruebas de dispositivo del perfil pasan a esperar v6.
