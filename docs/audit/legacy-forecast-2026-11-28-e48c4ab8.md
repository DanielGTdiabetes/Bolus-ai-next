# Legacy: pronóstico y simulación de glucosa (LF-015)

Fecha: 2026-11-28. Consulta exclusivamente de lectura.
Legacy fijado: `DanielGTdiabetes/bolus_ai@e48c4ab896751091f323379b17c6211aff793487`
(`main` resuelto con `git ls-remote` antes de leer; commit del 2026-11-03,
«Merge pull request #219 … migrate-gemini-saved-settings»).

Se leyó el commit en una copia temporal fuera de este repositorio, con un solo
commit descargado y el push de `origin` en `DISABLED`. No se ejecutó ninguna
aplicación, ruta, migración, test ni cliente de Legacy, ni se tocó NAS o Render.
Lo único ejecutado fueron funciones puras del motor con datos sintéticos para
capturar vectores (§12). No se leyeron datos personales.

Todo lo que sigue es **comportamiento observado**, no regla aprobada. Este
documento no implementa nada en Next y no aprueba ningún número.

## 1. Resumen

- El pronóstico de Legacy es un simulador «físico» propio: parte de la glucosa
  actual y suma, cada 5 minutos durante 5 horas, lo que bajan los bolos, lo que
  suben los hidratos, la deriva de la basal y una corrección por la tendencia
  reciente. No es un algoritmo publicado (Loop, OpenAPS): es una colección de
  reglas y ajustes añadidos a mano a lo largo del tiempo.
- **No usa los números de IOB ni de COB.** Trabaja con la lista de bolos y
  comidas de las últimas horas y aplica sus propias curvas. El IOB y el COB solo
  entran en el modelo de aprendizaje automático y en el patrón nocturno.
- **No influye en ninguna dosis.** Ni el cálculo del bolo ni el de la basal lo
  consultan. Se enseña al usuario (Inicio, pantalla Predicción, resultado del
  bolo antes de confirmar y el comando `/whatif` del bot).
- Contiene decenas de literales clínicos sin procedencia (§9) y varias variantes
  que no coinciden entre sí (§10). Con datos sintéticos razonables produce
  curvas que un usuario no esperaría: una comida de 45 g con su bolo exacto
  (4,5 U, ratio 10, sensibilidad 50) predice un mínimo de 47 mg/dL (§12).
- La única incertidumbre real que muestra es una banda p10–p90 que solo existe
  si hay modelos de aprendizaje entrenados; sin ellos solo hay una etiqueta
  «Confianza Alta/Media/Baja» que casi siempre dice «Alta» (§8).
- A Next le faltan las entradas para cualquier pronóstico: registro de hidratos
  con hora, registro de basal, regla de COB y un motor aprobado (§13).

## 2. Piezas y recorrido

Rutas relativas a la raíz de `bolus_ai`.

| Ruta | Símbolo | Qué hace |
|---|---|---|
| `backend/app/api/__init__.py` | `include_router(forecast_router, prefix="/forecast")` | publica `GET /api/forecast/current` y `POST /api/forecast/simulate` |
| `backend/app/api/forecast.py` | `get_current_forecast` | pronóstico «ambiente»: reúne glucosa, tratamientos, basal y ajustes del servidor, llama al motor y añade ML y patrón nocturno |
| `backend/app/api/forecast.py` | `simulate_forecast` | simulación con una propuesta del cliente (bolo y comida a punto de confirmarse); completa con historial del servidor y calcula además la línea «sin acción» |
| `backend/app/models/forecast.py` | `ForecastSimulateRequest`, `SimulationParams`, `ForecastEvent*`, `ForecastResponse` | contrato de entrada y salida, con valores por defecto clínicos |
| `backend/app/services/forecast_engine.py` | `ForecastEngine.calculate_forecast` | el simulador |
| `backend/app/services/forecast_engine.py` | `_calculate_momentum`, `_decide_absorption_profile`, `_compute_anti_panic_scale`, `_get_reference_rate_at` | tendencia, perfil de absorción, amortiguación «anti-pánico», referencia basal |
| `backend/app/services/forecast_params_resolver.py` | `resolve_warsaw_params` | rellena umbral y factor Warsaw si no vienen |
| `backend/app/services/math/curves.py` | `InsulinCurves.get_activity`, `InterpolatedCurves.get_activity`, `CarbCurves.*` | actividad de la insulina y absorción de hidratos |
| `backend/app/services/math/basal.py` | `BasalModels.get_activity` | actividad de la insulina basal inyectada |
| `backend/app/services/iob.py` | `compute_iob_from_sources`, `compute_cob_from_sources`, `compute_cob`, `compute_cob_linear`, `_carbcurves_remaining` | IOB y COB que `/current` pasa al ML y al patrón nocturno |
| `backend/app/services/ml_inference_service.py` | `MLInferenceService.predict` | corrección residual con CatBoost y banda p10–p90 |
| `backend/app/services/night_pattern.py` | `apply_night_pattern_adjustment`, `evaluate_pattern_application`, `trend_slope_from_series` | desplazamiento de toda la curva por patrón nocturno |
| `backend/app/services/meal_learning_service.py` | `fetch_cluster_for_event`, `should_use_learned_curve` | curvas de absorción «aprendidas» (no auditado en detalle) |
| `frontend/src/pages/ForecastPage.jsx` | `ForecastPage` | pantalla «Predicción Detallada»: gráfica y cuatro cifras, se refresca cada 60 s |
| `frontend/src/pages/HomePage.jsx` | carga de `prediction` | gráfica de Inicio con la predicción; al tocarla abre `#/forecast` |
| `frontend/src/components/charts/MainGlucoseChart.jsx` | `MainGlucoseChart` | dibuja historial, predicción, línea «sin acción», banda y leyenda |
| `frontend/src/hooks/useBolusSimulator.js`, `frontend/src/pages/bolusSimulationUtils.js`, `frontend/src/components/bolus/ResultView.jsx` | `useBolusSimulator`, `buildForecastPayload`, `buildHistoryFromSnapshot` | «Pronóstico Metabólico» junto al resultado del bolo |
| `backend/app/bot/tools.py`, `backend/app/bot/service.py`, `backend/app/bot/capabilities/registry.py` | `simulate_whatif`, `tool_wrapper_whatif` | comando `/whatif <hidratos>` y herramienta del agente |
| `backend/app/services/ml_training_pipeline.py` | uso de `ForecastEngine.calculate_forecast` | el pronóstico físico es la línea base que el ML aprende a corregir |
| `backend/app/services/companion_service.py` | `predicted_20m` | avisos del Compañero: extrapolación lineal propia a 20 min, no usa el motor |

## 3. El motor: `ForecastEngine.calculate_forecast`

### 3.1 Entradas

| Entrada | Unidad | Observación |
|---|---|---|
| `start_bg` | mg/dL | punto de partida; el motor no comprueba su antigüedad |
| `units` | `mgdl` o `mmol` | **no se lee nunca**: un valor en mmol/L se simularía como mg/dL |
| `horizon_minutes`, `step_minutes` | min | defectos 300 y 5; `/current` fuerza 300 |
| `params.isf` | mg/dL por U | un solo valor para toda la simulación |
| `params.icr` | g por U | cada comida puede traer el suyo (`icr`) |
| `params.dia_minutes`, `insulin_peak_minutes`, `insulin_model` | min, min, nombre | defectos 360, 75 y `linear` |
| `params.insulin_sensitivity_multiplier` | factor | multiplica el efecto de la insulina; `None` equivale a 1 |
| `params.carb_absorption_minutes` | min | defecto 180; solo escala la curva |
| `params.basal_daily_units`, `basal_schedule`, `simulation_start_hour`, `basal_drift_handling` | U/día, U/h por hora, hora, modo | referencia basal |
| `params.warsaw_factor_simple`, `warsaw_trigger`, `use_fiber_deduction`, `fiber_factor`, `fiber_threshold`, `target_bg` | factor, kcal, booleano, factor, g, mg/dL | ajustes nutricionales y objetivo |
| `params.insulin_onset_minutes` | min | **el motor no lo lee**; lo usan las rutas para desplazar bolos futuros |
| `events.boluses[]` | `time_offset_min` (min, negativo = pasado), `units` (U), `duration_minutes` | bolo extendido si la duración supera 10 min |
| `events.carbs[]` | `time_offset_min`, `grams`, `fiber_g`, `fat_g`, `protein_g`, `absorption_minutes`, `absorption_peak_min`, `absorption_tail_min`, `absorption_shape`, `icr`, `carb_profile` | macros ausentes valen `0.0` por defecto del modelo |
| `events.basal_injections[]` | `time_offset_min`, `units`, `type`, `duration_minutes` | tipo por defecto `glargine`; duración ausente → 1440 |
| `momentum`, `recent_bg_series[]` | `minutes_ago` (min), `value` (mg/dL) | tendencia reciente |

Reloj: el motor trabaja en minutos relativos a «ahora» y no lee el reloj, salvo
en `_get_reference_rate_at`, que usa la **hora UTC del sistema** si hay
`basal_schedule` y falta `simulation_start_hour`.

### 3.2 Cálculo

1. **Tendencia (`_calculate_momentum`).** Regresión lineal sobre los últimos
   `lookback_points` puntos. Devuelve 0 con aviso si hay menos de 3 puntos,
   menos que `lookback_points`, un hueco de más de 15 min entre puntos
   consecutivos o denominador cero. Recorta la pendiente a ±1,5 mg/dL/min.
2. **Pendiente del modelo en t = 0.** Suma la actividad de bolos, hidratos y
   basal en el instante inicial. Aquí los hidratos con macros usan
   `CarbCurves.get_biexponential_params` y, sin macros, la forma indicada
   (`triangle` por defecto, `linear` o `biexponential`).
3. **Desviación.** `tendencia − pendiente del modelo`, recortada a ±3,5. Si hay
   más de 1,5 U de bolos en los últimos 20 min o futuros, una desviación
   positiva mayor de 0,5 se multiplica por 0,2 y la constante de tiempo pasa de
   30 a 15 min. La desviación se integra como `pendiente · τ · (1 − e^(−t/τ))`.
4. **Bucle por pasos**, evaluando en el punto medio de cada paso:
   - *Insulina:* `actividad(t) · unidades · isf · dt · multiplicador`, con el
     bolo extendido troceado cada 5 min (misma regla que el IOB del ADR 0026).
   - *Hidratos:* para cada comida decide un perfil (`_decide_absorption_profile`:
     manual, o `slow` si grasa+proteína > 60 g, fibra > 10 g o fibra ≥ hidratos;
     si no, `med`), descuenta fibra si está activado y supera el umbral, suma
     «eCarbs» de Warsaw si las kcal de grasa y proteína superan el umbral, y
     aplica la **auto-armonización**: si los bolos a ±90 min de la comida cubren
     más del 110 % de los gramos efectivos y hay más de 10 kcal de grasa y
     proteína, sube los gramos hasta lo que «implica» el bolo (con tope de
     `gramos + 3 · kcal/10`) y pasa un perfil `slow` a `med`; si se excede el
     tope, añade un aviso. La velocidad sale de
     `CarbCurves.get_dynamic_carb_params` (perfil y grasa) escalada por
     `absorption_minutes / 180`, y la subida es `gramos · isf / icr`.
   - *Basal:* `−(actividad basal − referencia) · isf · dt`, o cero en modo
     `neutral`. El modo `alert_only` existe en el modelo pero el motor lo trata
     como `standard`.
   - *Amortiguación «anti-pánico» (`_compute_anti_panic_scale`):* si existe
     alguna comida de 2 g o más con un bolo a ±90 min, el efecto acumulado de
     **toda** la insulina se multiplica por un factor que sube de 0,35 a 1
     durante los primeros 45, 90 o 120 min de la simulación según el perfil;
     para bolos sin comida de los últimos 90 min, de 0,75 a 1 en 60 min. El
     factor se libera si la desviación es muy negativa (−1 a −2,5; −0,5 a −2 sin
     comida) o si la predicción baja de 90 a 80 mg/dL.
   - *Resultado:* `glucosa inicial + desviación + insulina + hidratos + basal`,
     recortado a 20–600 mg/dL y redondeado a 1 decimal.
5. **Resumen:** glucosa ahora, a 30 min, 2 h y 4 h (si caen en la rejilla),
   mínimo, máximo, minuto del mínimo y valor final.

### 3.3 Salidas

`series` (minuto, mg/dL), `components` (impacto acumulado de insulina, hidratos,
basal y desviación), `summary`, `quality`, `warnings` (texto libre en español,
sin códigos estables), perfil de absorción usado con su «confianza» y motivos, y
`meta` con el rastro de la amortiguación en el minuto 30.

## 4. Curvas

**Insulina (`InsulinCurves.get_activity`).** Fracción de la dosis que actúa por
minuto. `fiasp` y `novorapid` usan tablas de 0 a 300 min estiradas a la DIA;
`walsh`/`exponential` la forma exponencial; `bilinear`/`triangle` un triángulo.
Son las mismas curvas del IOB ya auditadas (ADR 0026), con una diferencia: para
un nombre desconocido —incluido `linear`, que es el valor por defecto de
`SimulationParams`— la actividad es **triangular**, mientras que el IOB es
**lineal**. Con la curva `linear`, pronóstico e IOB no describen la misma
insulina.

**Hidratos (`CarbCurves`).** Suma de dos curvas `t/tmax² · e^(−t/tmax)`
(rápida y lenta) con pesos `f` y `1 − f`. Parámetros fijos por perfil:
`fast` (0,9; 25; 60), `med` (0,7; 45; 90), `slow` (0,3; 40; 120). La grasa,
hasta 50 g, desplaza los picos 0,4 y 0,6 min por gramo y resta 0,003 a `f` por
gramo, con suelo del 60 %. Las colas son infinitas: a las 5 h queda parte sin
absorber.

**Basal (`BasalModels.get_activity`).** Reparto plano de las unidades sobre la
duración para glargina, degludec, detemir y cualquier otro tipo; triángulo con
pico al 40 % para NPH. Los propios comentarios dicen que es una simplificación
para evitar caídas falsas.

## 5. Orquestación en el servidor

### 5.1 `GET /api/forecast/current`

- **Usuario:** autenticación opcional; sin sesión usa el usuario `admin`.
- **Glucosa inicial, por orden:** el parámetro `start_bg` del cliente (sin
  antigüedad ni comprobación); el resolutor central si es «usable para dosis»;
  la última lectura de Nightscout si no supera `max_age_minutes` (defecto 10);
  la última de Dexcom Share **sin comprobar antigüedad**. Si no hay ninguna, el
  modelo de petición exige un número: por lectura del código la ruta termina en
  error, no en una curva inventada (no se ejecutó).
- **Serie reciente:** Nightscout, 45 min atrás y 20 min hacia delante «por
  desfase de reloj»; las lecturas futuras se colocan en el minuto 0.
- **Tratamientos:** base local, últimas 12 h (el comentario dice 6), con una
  deduplicación heurística por cercanía (2 min, o 1 h y 2 h «por zona horaria»,
  colisiones de hidratos a 20 min, comida y bolo a 60 min con ±10 g).
- **Reloj y zona:** `datetime.now(timezone.utc)` se llama muchas veces, sin
  reloj inyectado. `created_at` sin zona se toma como UTC. Los desfases se
  truncan a minutos enteros con `int()`. La hora local sale de
  `settings.timezone` (defecto `Europe/Madrid`); si falla, `(hora UTC + 1) % 24`.
- **Parámetros:** ratio, sensibilidad y absorción de la franja actual
  (desayuno, comida o cena según las horas de inicio del perfil; fuera de ellas,
  cena; «comida» si no se sabe). DIA, curva y pico de `iob`, con la DIA elevada
  a 5,5 h si la curva es `fiasp` y la DIA es menor de 5 h. Objetivo
  `targets.mid` o 110.
- **Ajustes por notas de texto:** un tratamiento con «basal», «tresiba»,
  «lantus», «toujeo» o «levemir» en la nota se trata como basal (24 h, 12 h
  para levemir, 2500 min para tresiba); «alcohol» da 480 min de absorción,
  «dual» o «combo» 360, «split» 300; la nota `split: X now + Y delayed Zm`
  añade un segundo bolo.
- **Otros:** comidas sin hidratos pero con grasa o proteína se convierten en
  hidratos equivalentes Warsaw (180, 240 o 300 min); modo enfermo divide ratio y
  sensibilidad entre 1,3; multiplicador de sensibilidad = sensibilidad de la
  franja / sensibilidad de «comida», entre 0,4 y 1,2; referencia basal «híbrida»
  (actividad actual × 1440, salvo que sea menor del 5 % de la última dosis);
  deriva basal neutralizada si glucosa ≤ objetivo + 40, tendencia ≤ 0,2, menos
  de 0,5 U en 5 h, menos de 5 g en 3 h y basal > 1 U; la tendencia se desactiva
  si hay un bolo dual pendiente.
- **Después del motor:** ML (§6), línea sin el bolo futuro y patrón nocturno.

### 5.2 `POST /api/forecast/simulate`

El cliente envía glucosa, parámetros y la propuesta (bolo y comida en el minuto
0). El servidor añade historial de 6 h si la petición no trae bolos pasados,
basal de 48 h, tendencia desde Nightscout, referencia basal (suma del horario
del bot, o `tdd_u · 0,5`, o suma de inyecciones de 24 h), retraso de inicio de
la insulina (5, 10 o 15 min según el nombre) solo a bolos con desfase positivo,
el multiplicador de sensibilidad y Warsaw. Calcula también la línea «sin
acción» quitando los eventos de los últimos 5 min. Si no hay ningún bolo ni
comida, marca calidad `low` con «Sin eventos históricos; pronóstico incompleto
por falta de IOB/COB».

### 5.3 COB e IOB

El motor no recibe IOB ni COB. `/current` los calcula aparte solo para el ML y
el patrón nocturno:

- **COB (`compute_cob_from_sources`):** hidratos de las últimas 6 h de la base
  local, deduplicados, con caída **lineal en 4 h fijas** (`compute_cob_linear`).
  La variable de entorno `COB_MODEL=carbcurves` cambia a una curva por macros
  (`_carbcurves_remaining`). Es una regla distinta de la absorción que usa el
  pronóstico: el COB que se muestra y la curva dibujada no salen del mismo
  modelo. Sin entradas, el estado es `ok` y el valor es nulo.
- **IOB:** `compute_iob_from_sources`, ya auditado (ADR 0026).

## 6. Aprendizaje automático y patrón nocturno

- **ML (`MLInferenceService.predict`).** Si hay modelos CatBoost cargados
  (entrenamiento desactivado por defecto), predice un residuo sobre la línea
  física en varios horizontes (por defecto 30, 60, 120, 240 y 360 min) para los
  cuantiles 10, 50 y 90, interpola cada 5 min, recorta el residuo a ±100 mg/dL
  y el resultado a 20–400. Devuelve `ml_series`, `p10_series`, `p90_series` y
  un `confidence_score` fijo de 0,8 o 0,5 marcado en el código como provisional.
  La tendencia que recibe es siempre `Flat`. Los modelos se entrenan con datos
  del usuario y no están en el repositorio: no se pueden auditar ni reproducir
  desde el SHA.
- **Patrón nocturno.** Apagado por defecto. Entre las 00:00 y las 03:45 locales
  (zona fijada al importar el módulo), sin comida ni bolo recientes, con IOB
  ≤ 0,3 U y COB ≤ 1 g conocidos y tendencia ≤ 0,4, desplaza **toda la curva**
  la mediana histórica de esa franja por 0,30 o 0,20, con tope de ±25 mg/dL.
- **Curvas aprendidas.** Si el aprendizaje de absorción está activo, una comida
  «estándar» puede recibir duración, pico, cola y forma de un clúster. El motor
  solo usa pico, cola y forma en la pendiente inicial (paso 2); en el bucle
  principal solo cuenta la duración, como escala.

## 7. Dónde se usa

| Lugar | Qué se ve o hace |
|---|---|
| Inicio (`HomePage`) | gráfica con 2 h de historial y la predicción; error «Sin pronóstico (fuente caída)» o «Glucosa no disponible»; etiqueta «IA Híbrida Activa» o «Modo Aprendizaje…» |
| Predicción (`ForecastPage`) | «Simulación a 5 Horas»: gráfica, mínimo, máximo, final y tiempo al mínimo; rojo si mínimo < 70, ámbar si máximo > 180 |
| Resultado del bolo (`ResultView`) | «Pronóstico Metabólico» con la dosis propuesta: curva, mínimo (rojo < 70), máximo, minuto del mínimo, perfil de absorción y su «confianza» |
| Telegram | `/whatif <hidratos>` y herramienta `simulate_whatif` del agente: «BG ahora X → Y en horizonte. Min / Max» |
| Avisos | el Compañero enlaza a `#/forecast`, pero sus avisos salen de `glucosa + pendiente · 20`, no del motor. La alerta `forecast_warning` del frontend se lee pero ningún código la activa en este SHA |
| Entrenamiento ML | el pronóstico físico es la línea base de `ml_training_pipeline.py` |
| **Dosis** | **ninguna.** `bolus_calc_service.py`, `bolus_engine.py` y `basal_engine.py` no lo referencian. `api/bolus.py` solo guarda un `prediction_snapshot` del rastro para aprendizaje (no auditado). El usuario sí ve la curva antes de confirmar el bolo |

## 8. Qué se muestra como incertidumbre

- **Banda p10–p90** («Rango Probable»), solo si el ML devolvió cuantiles. Sin
  modelos no hay banda.
- **«Confianza Alta/Media/Baja»**: es `quality` y, si falta, la confianza del
  perfil de absorción. `quality` empieza en `high` y solo baja a `medium` por
  problemas de la tendencia o desviación recortada, y a `low` en `/simulate`
  sin eventos. No refleja la antigüedad de la glucosa, un historial incompleto
  ni que la curva haya tocado el recorte: en los vectores, una curva que cae al
  suelo de 20 mg/dL sigue con calidad `high`.
- La línea se rotula «Predicción IA» aunque sea solo el modelo físico.
- Insignia «Informativo» y nota «* No utilizar para decisiones médicas
  directas.» bajo la gráfica.
- `warnings` en texto libre. `confidence_score` no se muestra.
- La gráfica ancla el minuto 0 de la predicción en la **hora de la última
  lectura dibujada**, no en la hora del cálculo: con una lectura antigua la
  curva queda desplazada.

## 9. Literales y fallbacks clínicos encontrados (no se portan)

Ninguno tiene procedencia documentada. Se listan para que no entren en Next por
semejanza (AGENTS.md §2 y §3).

| Dónde | Literal o fallback |
|---|---|
| `SimulationParams` | DIA 360 min; absorción 180 min; pico 75 min; curva `linear`; basal 0 U; fibra: umbral 5 g, factor 0; objetivo 100 mg/dL; validador Warsaw `None` o ≤ 0 → 0,1 |
| `ForecastSimulateRequest`, `MomentumConfig` | horizonte 300 min; paso 5 min; tendencia activada con 3 puntos |
| `ForecastEventCarbs`, `ForecastBasalInjection` | fibra, grasa y proteína ausentes = 0; tipo de basal `glargine`; duración ausente = 1440 min |
| `_calculate_momentum` | mínimo 3 puntos; hueco máximo 15 min; pendiente máxima ±1,5 mg/dL/min |
| Desviación | recorte ±3,5; bolos > 1,5 U en 20 min; umbral 0,5; factor 0,2; constantes de tiempo 30 y 15 min |
| Warsaw en el motor | umbral 50 kcal si falta; factor 0,1 si falta o ≤ 0; 9 y 4 kcal/g; 10 g por 100 kcal |
| `resolve_warsaw_params` | umbral 50 kcal; factor 1,0 «nunca 0,1» |
| Auto-armonización | ventana ±90 min; tolerancia 110 %; más de 10 kcal; tope `gramos + 3 · kcal/10`; `slow` → `med` |
| `_decide_absorption_profile` | grasa+proteína > 60 g y > 20 g; fibra > 10 g, > 5 g y ≥ hidratos; perfil `med` sin información |
| `CarbCurves` | parámetros de `fast`, `med`, `slow`; grasa hasta 50 g, 0,4 y 0,6 min/g, 0,003 por g, suelo 60 %; base 180 min; `get_biexponential_params` (0,7; 40; 90; fibra ≥ 5 g; proteína × 0,5; límites 0,2–0,9 y 60–240) |
| `_compute_anti_panic_scale` | comida ≥ 2 g; bolo a ±90 min; tiempos 15/45, 30/90 y 45/120 min; escalas 0,35 → 0,6 → 1 y 0,75 → 1 en 60 min; pendientes −1 a −2,5 y −0,5 a −2; glucosa 90 a 80 mg/dL; aviso si escala < 0,85 en el minuto 30 |
| Recortes | 20–600 mg/dL en el motor; 20–400 y residuo ±100 en ML |
| `BasalModels` | reparto plano; NPH con pico al 40 % |
| `get_current_forecast` | usuario `admin`; región Dexcom `ous`; ventanas 45 + 20 min, 12 h y 48 h; franja «comida» por defecto y cena fuera de horario; `(UTC + 1) % 24`; notas: 1440, 720 y 2500 min, alcohol 480, dual 360, split 300; Warsaw 180/240/300 min con cortes en 20 y 40 g; duración efectiva de basal 24 h; DIA 5,5 h para Fiasp; modo enfermo 1,3; multiplicador 0,4–1,2; referencia basal 5 % y 26 h, fallback 15 U; objetivo 110; deriva neutra +40, 0,2, 0,5 U/5 h, 5 g/3 h, 1 U; autosens 1,0 |
| `simulate_forecast` | franjas fijas 5–11, 11–17, 17–23 h; historial 6 h; deduplicación 2 min, 5 min, 15 min, ±10 g; colisión con la propuesta 90 min, 5 g o 15 %; inicio de insulina 10 min, 5 (Fiasp, Lyumjev) y 15 (NovoRapid, Humalog, Apidra…); referencia basal `tdd_u · 0,5`; objetivo 100 |
| `compute_cob*` | duración fija 4 h; historial 6 h; modelo por variable de entorno |
| `NightPatternConfig`, `MLConfig` | 18 días, cubos de 15 min, pesos 0,30 y 0,20, tope 25, IOB 0,3 U, pendiente 0,4; recorte ±100; `confidence_score` 0,8/0,5 |
| `simulate_whatif` (bot) | ratio y sensibilidad de «comida» a cualquier hora; absorción 180 y 120 min; curva `fiasp`; horizonte 180 min |
| Frontend | glucosa 120 o el objetivo si falta; pico 55/75; curva `linear`; absorción 180; duración del extendido 120 min; multiplicador ratio franja / ratio comida entre 0,35 y 1,0, con ratio 10 si falta; `basal_daily_units: 0` forzado; umbrales visuales 70 y 180 |

## 10. Divergencias entre variantes

| Aspecto | Variantes observadas |
|---|---|
| Insulina de la curva `linear` | actividad triangular en el pronóstico; IOB lineal en `iob.py` |
| DIA | `SimulationParams` 360 min; `IOBConfig` 4 h; `/current` sube Fiasp a 5,5 h solo para simular, el IOB mostrado sigue con la DIA del perfil |
| Absorción de hidratos | bucle principal con `get_dynamic_carb_params`; pendiente inicial con `get_biexponential_params` o triángulo; COB lineal 4 h o `carbcurves`; bot 180 min fijos |
| Warsaw | motor: factor ausente → 0,1; resolutor: → 1,0; `/current` para comidas sin hidratos: `kcal/10 · factor`, con factor dual a partir del umbral. Esa comida equivalente conserva su grasa y proteína, así que el motor puede volver a sumarles Warsaw |
| Franja horaria | `/current` usa las horas de inicio del perfil; `/simulate` usa 5–11, 11–17, 17–23 fijas; el bot siempre «comida» |
| Multiplicador de sensibilidad | servidor: cociente de sensibilidades, 0,4–1,2; frontend: cociente de ratios, 0,35–1,0. En ambos casos se aplica **además** de la sensibilidad propia de la franja |
| Referencia basal | `/current`: actividad actual o última dosis; `/simulate`: horario del bot, `tdd · 0,5` o suma de inyecciones; frontend: fuerza 0 |
| Historial y deduplicación | `/current` 12 h con ventanas de 20 y 60 min; `/simulate` 6 h con 5 y 15 min; bot 6 h, solo hidratos |
| Bolos pasados | `/current` y `/simulate` los incluyen; el bot **no pasa ningún bolo**: simula hidratos sin la insulina activa |
| Curva del bot | lee `iob.insulin_model`, campo que no existe (el perfil guarda `curve`): siempre `fiasp` |
| Glucosa inicial | `/current` valida antigüedad según la fuente, salvo `start_bg` del cliente y Dexcom Share; el frontend del bolo usa el objetivo o 120 si falta |
| Inicio de la insulina | el comentario dice «bolos actuales o propuestos»; el código solo desplaza desfases mayores que 0, así que el bolo propuesto en el minuto 0 no se desplaza |
| Recorte | motor 20–600; ML 20–400 |
| Tendencia | `/current` 5 puntos; modelo y bot 3 puntos; el bot pasa un único punto, que siempre da «Datos insuficientes» y calidad `medium` |

## 11. Defectos e incógnitas observados

Se anotan como evidencia; no se corrigen en Legacy ni se resuelven aquí.

1. **Autosens sin efecto en `/current`:** se calcula y se aplica a ratio y
   sensibilidad, pero ambos se vuelven a leer del perfil antes de construir la
   petición.
2. **La amortiguación «anti-pánico» no mira cuándo fue la comida:** basta
   cualquier comida de las últimas horas con su bolo para amortiguar la insulina
   al principio de cada simulación.
3. **`units = mmol` no se convierte.**
4. **`alert_only`** se acepta y se comporta como `standard`.
5. **`dur` sin definir** en `/current` cuando un tratamiento se clasifica como
   basal: la rama del bolo dividido usa un valor de otra iteración o falla.
6. **La curva aprendida** solo afecta a la pendiente inicial.
7. **`initial_cob`**, que pasa el bot, no existe en el modelo.
8. **Sin estados ni códigos:** los motivos son frases; no hay forma estable de
   distinguir «falta historial» de «tendencia no disponible».
9. **Fallos silenciosos:** casi cada bloque de `/current` captura cualquier
   excepción y sigue (ajustes, Nightscout, Dexcom, basal, autosens, IOB/COB,
   ML), de modo que una fuente caída produce una curva sin esa parte y sin
   aviso.
10. **Incógnita:** qué contiene `prediction_snapshot` y si el aprendizaje de
    comidas llega a modificar algo más que la presentación.

## 12. Vectores capturados

`scripts/legacy-vectors/capture_forecast_vectors.py` carga `curves.py`,
`basal.py` y `forecast_engine.py` del SHA fijado y ejecuta el motor con entradas
sintéticas. Sustituye `app.models.forecast` (pydantic) por registros inertes, de
modo que ningún valor por defecto ni validador de Legacy participa: cada vector
lleva escritas todas las entradas que el motor lee.

Salida: [`vectors/legacy-forecast-vectors.json`](vectors/legacy-forecast-vectors.json),
con el SHA dentro:

| Bloque | Casos | Función de Legacy |
|---|---:|---|
| `forecast` | 39 | `ForecastEngine.calculate_forecast` completo: serie, componentes, resumen, calidad, avisos, perfil |
| `momentum` | 11 | `_calculate_momentum` |
| `absorption_profile` | 11 | `_decide_absorption_profile` |
| `anti_panic_scale` | 31 | `_compute_anti_panic_scale` |
| `carb_curve_params` | 9 | `CarbCurves.get_dynamic_carb_params` |

`scripts/legacy-vectors/verify_legacy_vectors.py`, que ejecuta
`scripts/verify.ps1`, descarga ese commit, repite la captura y compara byte a
byte.

Lo que los vectores muestran (glucosa en mg/dL; sensibilidad 50, ratio 10, DIA
240 min y curva `walsh` salvo que se indique):

| Caso | Entrada | Mínimo | Máximo | Final |
|---|---|---:|---:|---:|
| `meal_with_bolus_now` | 110; 45 g y 4,5 U ahora; 5 h | 47 | 110 | 98 |
| `meal_without_bolus` | 110; 30 g; 3 h | 110 | 232 | 232 |
| `meal_high_fat_protein_warsaw` | 115; 40 g, 30 g grasa, 35 g proteína, 5 U; 5 h | 20 (recorte) | 115 | 80 |
| `bolus_alone_now_walsh` | 180; 2 U; 3 h | 82 | 180 | 82 |
| `large_bolus_hits_floor` | 90; 15 U hace 2 h | 20 (recorte) | 90 | 20 |
| `momentum_rising_no_events` | 120 subiendo 1 mg/dL/min; 2 h | 120 | 150 | 150 |
| `basal_below_reference_drifts_up` | 120; 12 U de basal frente a 24 de referencia; 3 h | 120 | 195 | 195 |

Todos esos casos, incluidos los que tocan el recorte, salen con calidad `high`.

**Lo que no se pudo capturar y por qué:**

- `get_current_forecast` y `simulate_forecast`: mezclan base de datos, red,
  reloj del sistema y ajustes del usuario; no son funciones puras.
- ML: los modelos no están en el repositorio.
- Patrón nocturno y curvas aprendidas: dependen de datos históricos reales.
- No hay vector de paridad con Next porque Next no tiene motor de pronóstico.

## 13. Qué le falta a Next para una curva de predicción

| Necesidad | Estado en Next |
|---|---|
| Glucosa actual con hora de medida y vigencia | existe (ADR 0023); 10 min de vigencia |
| Serie reciente de lecturas reales | existe en el registro local de Dexcom |
| Sensibilidad, ratio y objetivo por franja | existen en el perfil confirmado |
| DIA, curva y pico | existen en el perfil (ADR 0027) |
| Historial de bolos con cobertura verificada | existe solo para bolos normales anotados en Next (ADR 0028); sin bolo extendido |
| IOB en Inicio | no; Inicio muestra «Desconocido» |
| Historial de hidratos con hora, grasa, proteína y fibra | **no existe** como registro consultable (LF-010 parcial) |
| Regla de COB | **no existe**; la de Legacy es lineal a 4 h fijas y no coincide con su propio pronóstico |
| Curva de absorción de hidratos y sus parámetros | **no existe**; los de Legacy son literales sin procedencia |
| Registro de insulina basal y referencia basal | **no existe** |
| Motor de pronóstico en `shared/bolus-engine` | **no existe** |
| Estados de bloqueo de la curva | por definir |

## 14. Decisiones pendientes del propietario

Ninguna está tomada. Hasta entonces Next no dibuja predicción.

1. **Qué modelo se acepta.** (a) Reproducir entero el simulador de Legacy como
   candidato de prueba; (b) solo un núcleo —insulina con las curvas que Next ya
   tiene e hidratos con una curva de absorción— sin los ajustes heurísticos;
   (c) no tener predicción.
2. **Qué ajustes de Legacy se conservan, uno a uno:** tendencia reciente;
   amortiguación «anti-pánico»; auto-armonización con el bolo; Warsaw y fibra
   dentro del pronóstico; deriva de la basal; multiplicador de sensibilidad por
   franja; modo enfermo; reglas por palabras en las notas (alcohol, dual,
   split); patrón nocturno; aprendizaje automático.
3. **Absorción de hidratos:** qué curva y con qué números (los perfiles rápido,
   medio y lento de Legacy no tienen procedencia) y si el usuario elige el
   perfil por comida.
4. **Regla de COB para Inicio:** lineal a 4 h como Legacy, la misma curva que el
   pronóstico, u otra.
5. **Entradas que faltan:** aprobar que Next guarde las comidas con su hora
   (hidratos, grasa, proteína, fibra) y, si se quiere deriva basal, las
   inyecciones de basal; y mostrar IOB y COB en Inicio.
6. **Incertidumbre:** sin modelos entrenados no hay banda. Decidir qué se
   enseña: nada además de la curva, una etiqueta con criterios definidos, o no
   dibujar hasta tener una medida real del error.
7. **Cuándo no se dibuja:** glucosa caducada o ausente, historial de bolos o de
   comidas incompleto, perfil sin confirmar. Legacy dibuja en casi todos esos
   casos.
8. **Recorte:** qué hacer cuando la curva sale del intervalo (Legacy la aplana
   en 20 y 600 sin avisar).
9. **Horizonte y paso:** Legacy usa 5 h cada 5 min.
10. **Uso:** confirmar que la curva es solo informativa y nunca entra en una
    dosis, y dónde aparece: solo Inicio, también junto al cálculo del bolo
    («con este bolo» frente a «sin hacer nada»), y si sustituye a `/whatif`.

## 15. Tests de Legacy sobre el pronóstico

Presentes en el SHA, no ejecutados: `backend/tests/test_forecast_anti_panic.py`
(11), `test_forecast_anti_panic_pr2.py` (1), `test_forecast_ml.py` (3),
`test_forecast_ml_fallback.py` (5), `test_forecast_onset.py` (5),
`test_forecast_simulate_basal.py` (2), `test_carb_profile_forecast.py` (1),
`tests/test_forecast_night_pattern_context.py` (1) y
`tests/test_forecast_verify.py` (4). Documentación de apoyo sin contrastar:
`docs/forecast_engine.md`, `docs/NIGHT_PATTERN_PREDICTION.md`,
`AUDIT_BASAL_FORECAST.md`, `docs/AUDIT_BASAL_FORECAST_IMPLEMENTATION.md`.

## 16. Comandos

```powershell
$legacyUrl = "https://github.com/DanielGTdiabetes/bolus_ai.git"
$legacyMain = (git ls-remote $legacyUrl refs/heads/main).Split()[0]   # e48c4ab896751091f323379b17c6211aff793487
git init; git remote add origin $legacyUrl; git remote set-url --push origin DISABLED
git fetch --depth 1 origin $legacyMain; git checkout --detach FETCH_HEAD
python -I scripts/legacy-vectors/capture_forecast_vectors.py <copia> $legacyMain
python -I scripts/legacy-vectors/verify_legacy_vectors.py
```
