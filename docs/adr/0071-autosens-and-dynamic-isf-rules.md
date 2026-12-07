# ADR 0071: Autosens e ISF dinámico como reglas candidatas del motor

- Estado: **aceptado e implementado en el motor el 2026-12-05** (pruebas del
  motor y vectores de Legacy; véase «Pruebas»). Sin pantalla ni uso en la app:
  eso es el ADR 0074
- Fecha: 2026-12-05
- Modificado por: [ADR 0097](0097-walsh-curve-published-exponential-model.md), la curva `walsh` es
  el modelo exponencial publicado (oref0 y Loop), no la fórmula de Legacy
- Fase y criterio de aceptación: la parte de motor de LF-017 (Autosens,
  ISF dinámico por TDD y sugerencias de ISF de Autosens)
- Responsables de decisión: el propietario, que pide conservar todas las
  capacidades de `bolus_ai` (AGENTS.md §1, cobertura funcional). Claude, lo
  técnico
- Evidencia clínica requerida: ninguna nueva. Son las reglas observadas en
  Legacy, con sus literales tal como están allí; validación pendiente y sin
  autoridad de tratamiento (`usableForTreatment = false`)
- Relacionados: ADR 0024 y 0026 (motor candidato), ADR 0027 (acción de la
  insulina), ADR 0055 (registro recién empezado), ADR 0059 (Comprobar ISF).
  Siguientes: ADR 0072 (campos del perfil, esquema 8), ADR 0073 (sugerencias
  de ISF) y ADR 0074 (integración en la app)

## Contexto

En `bolus_ai`, con Autosens activado, cada bolo multiplica dos factores: el
del ISF dinámico por TDD (insulina total diaria reciente frente a la habitual)
y el Autosens local (desviaciones de la glucosa en 8 y 24 horas frente a lo
que explican la insulina y los hidratos). El producto, acotado, divide el
ratio de hidratos y el ISF del cálculo. Además, tras cada bolo un «asesor»
vuelve a ejecutar el Autosens local y, si se sale del ruido, guarda una
sugerencia de ISF. Next no tenía ninguna de estas reglas.

## Auditoría de Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487` (resuelto con
`git ls-remote` el 2026-12-05), copia con el push deshabilitado. El núcleo del
bolo se audita en `bcac891d85e6fb3e84398c118061e6aeae3f73f1`, el SHA al que
está fijado `CandidateRuleSet`; `bolus_engine.py` es idéntico en los dos.

1. **Curvas.** `services/math/curves.py`: `InsulinCurves.get_activity`
   (exponencial para `walsh`, bilineal para `bilinear` y para cualquier otro
   modelo, incluido `linear`; tablas interpoladas de `fiasp` y `novorapid`) y
   `CarbCurves.variable_absorption` (pico de 60 min).
2. **Autosens local.** `services/autosens_service.py::calculate_autosens`:
   24 h de lecturas y 15 min más; tratamientos 8 h antes; mínimo de 12
   lecturas; hipo (< 70) en las últimas 12 h → `recent_hypos`; pares de
   lecturas separados 200–400 s; desviación = cambio real − esperado por la
   actividad de la insulina (ISF de la franja) y de los hidratos (ISF/ICR y
   `absorption.lunch`); exclusión de 600 min tras notas con alcohol, sick o
   enfermedad; basal por palabras; mínimo de 10 desviaciones; medianas de 8 y
   24 h; ratio `1 + 0.05 · mediana` acotada por `autosens.min_ratio` y
   `max_ratio`; motivos «Resistencia detectada», «Sensibilidad detectada»,
   «Datos insuficientes», «Guardrails activos».
3. **ISF dinámico.** `services/dynamic_isf_service.py::calculate_dynamic_ratio`:
   bolos de 7 días por `days_ago`; basal de `_get_real_basal_doses` o, sin
   ella, la suma del horario o el 45 % del TDD típico; reciente = último día;
   ponderado 0,6 · reciente + 0,4 · media semanal; base = TDD típico o la media;
   salvaguardas «sin historial» y «base demasiado baja» (< 5 U); diferencia
   acotada a ±30 % y ratio acotado por los mismos límites.
4. **Híbrido.** `services/autosens_hybrid.py::combine_hybrid_autosens`
   (`BLOCKING_AUTOSENS_FLAGS = {"recent_hypos"}`; `local_error` neutraliza; el
   producto se acota) y el bloque de
   `services/bolus_calc_service.py::calculate_bolus_stateless_service`
   (líneas ~307-377) que añade `[TDD: Recent=…U, Base=…U, Basal src=…]` y, con
   cualquier excepción, deja `Error (usando 1.0)`.
5. **Núcleo del bolo.** `services/bolus_engine.py::_calculate_core`
   (líneas 148-167): `cr = inp.cr / ratio`, `isf = inp.isf / ratio`; la línea
   «🔍 Autosens: Ajustando ratios…» y las notas «(Base …)» solo si
   `abs(ratio − 1) > 0.01`; después, si `cr <= 0.1` usa 10,0 g/U y si
   `isf <= 5` usa 30,0 mg/dL/U.
6. **Asesor.** `api/bolus.py::check_autosens_advisor` (anidada en el endpoint
   del bolo, lanzada con `asyncio.create_task`): Autosens LOCAL (no el
   híbrido); nada si `0.95 <= ratio <= 1.05`; ISF de la franja actual con
   `getattr(us.cf, slot, 30.0)`; nuevo = `round(isf / ratio, 1)`; nada si el
   cambio es < 0,5; si no, `ParameterSuggestion` `isf` con dirección,
   `Autosens: {motivo} (Ratio x.xx)` y aviso de Telegram si hay chat.
7. **Ajustes.** `models/settings.py::AutosensConfig`: `enabled = False`,
   `min_ratio = 0.7`, `max_ratio = 1.2`, `recent_hypo_hours = 12`,
   `min_cgm_points = 12`, `min_deviation_points = 10`. Absorción
   `absorption.lunch`.
8. **Hechos de la auditoría que no son reglas:**
   - `bot/proactive.py::check_isf_suggestions` (línea 1314) no tiene ningún
     llamador en el backend ni en los trabajos programados;
   - `GET /api/autosens/runs` (`api/autosens.py:70`) no tiene llamador en el
     frontend; solo se usa `/api/autosens/calculate`;
   - `frontend/src/components/bolus/ResultView.jsx:57` busca una línea
     «Autosens (Consejo)» que el backend nunca escribe;
   - el pronóstico calcula su propio Autosens LOCAL
     (`api/forecast.py` ~583-609) y divide ICR e ISF por él, sin el factor
     TDD ni el bloqueo por hipo del híbrido.

## Decisión

### 1. Paquete `org.bolusai.engine.autosens`

Reglas candidatas puras y deterministas en el motor único, cada una con su
objeto de reglas (literales de Legacy, SHA, `VALIDATION = "pending"`), huella
SHA-256 de las entradas y `usableForTreatment = false`:

| Regla | Entrada | Identificador |
| --- | --- | --- |
| Autosens local | `LocalAutosens.calculate(LocalAutosensRequest)` | `legacy-autosens-local-candidate-v1` |
| ISF dinámico por TDD | `DynamicIsf.calculate(DynamicIsfRequest)` | `legacy-dynamic-isf-tdd-candidate-v1` |
| Híbrido | `HybridAutosens.combine(HybridAutosensRequest)` | `legacy-autosens-hybrid-candidate-v1` |
| Asesor | `AutosensAdvisor.evaluate(LocalAutosensResult, Input<Double>)` | `legacy-autosens-advisor-candidate-v1` |

Las curvas de actividad (`InsulinCurves.activity`) y de absorción
(`CarbCurves.variableAbsorption`) se añaden a `iob`, junto a las de IOB.

### 2. Entrada del bolo

`CandidateRequest.sensitivityAdjustment: SensitivityAdjustment`:

- `Off` (por defecto): Autosens apagado. Resultado, hechos, avisos y huella
  son exactamente los de antes; ningún vector anterior cambia.
- `Applied(ratio, reason, reference)`: divide ratio de hidratos e ISF como
  Legacy; añade `autosens.ratio_applied`, los hechos `autosens_ratio`,
  `carb_ratio_base_g_per_u` y `sensitivity_base_mg_dl_per_u`, quita
  `autosens` de `notApplied` y una línea `autosens=` al códec.
  `shownAsAdjustment` dice si Legacy escribiría su línea de explicación.
  `HybridAutosensResult.toSensitivityAdjustment()` la construye.

Ni la versión del motor ni el identificador del conjunto del bolo cambian:
con `Off` el cálculo es idéntico y con `Applied` la huella lo distingue.
`ShadowReplay` no cambia: sus trazas guardan ya los ratios aplicados.

### 3. Sin valores de relleno

Cada entrada es un `Input`; las ausentes y las inválidas son causas estables y
nunca se sustituyen:

| Falta o no vale | Legacy | Next |
| --- | --- | --- |
| Límites de ratio | 0,7 y 1,2 | entrada explícita; inválidos → `autosens.ratio_bounds.invalid` |
| Absorción | `absorption.lunch` (180) | entrada explícita; ≤ 0 → `autosens.absorption.not_positive` |
| ISF o ICR de la franja | valor de la franja | tramo sin valor → `autosens.sensitivity.not_configured` / `autosens.carb_ratio.not_configured`; ≤ 0 → `*.not_positive` (Legacy, con ICR ≤ 0, no suma hidratos) |
| Acción de la insulina | DIA, curva y pico del perfil | sin confirmar → `profile.unconfirmed`; DIA ≤ 0, pico ≤ 0, pico ≥ fin o incompatible con Walsh → `iob.action.*` (Legacy pasa a bilineal) |
| ISF actual del asesor | 30,0 | causa del perfil o `autosens.advisor.isf_not_positive` |
| Tratamiento, bolo o basal inválido | se suma | `autosens.treatments.invalid_amount`, `dynamic_isf.*.invalid` |
| CR o ISF ajustados en el límite inválido | 10,0 g/U y 30,0 mg/dL/U | bloquea: `autosens.carb_ratio_adjusted.invalid_for_candidate`, `autosens.sensitivity_adjusted.invalid_for_candidate` |
| Componente TDD o límites no disponibles en el híbrido | excepción → 1,0 | estado `autosens.hybrid.error`, ratio 1,0, causas |

**Decisión del propietario (ADR 0072):** el formulario del perfil propone los
valores en uso de `bolus_ai` (0,7 y 1,2 para los límites; 180 min para la
absorción) como punto de partida. El motor los sigue recibiendo como entradas
explícitas, sin valor por defecto.

### 4. Estados del híbrido

`HybridAutosensState`: `autosens.hybrid.adjusted`, `neutral_ratio`,
`blocked_guardrail` (hipo reciente), `blocked_local_unavailable` (Legacy
`local_error`: ratio 1,0 y sus causas en el motivo) y `error`.
`appliesNonNeutralRatio` solo es cierto en `adjusted`.

### 5. Asesor

`AutosensAdvice.Suggestion` (dirección, ISF actual y sugerido, ratio y el
texto de Legacy), `NoSuggestion` (`autosens.advisor.within_noise` o
`autosens.advisor.change_too_small`) o `Unavailable`. Solo evalúa: guardar,
mostrar, avisar o aceptar es del ADR 0073.

### 6. Diferencias con Legacy

1. Next valida todas las entradas antes de calcular; Legacy falla (o no) a
   mitad. Un tramo sin valor solo bloquea si un par de lecturas cae en él.
2. Fallbacks de Legacy convertidos en bloqueos (punto 3).
3. Legacy cuenta los días del TDD como periodos de 24 h hacia atrás desde
   ahora, pero las dosis basales reales por fecha de calendario
   (`date.today()` local frente a `now_utc.date()`). Next recibe la basal ya
   resuelta por `days_ago` (`realBasalByDaysAgo`); la asignación queda para el
   ADR 0074.
4. La curva `linear` de Legacy es lineal para el IOB pero bilineal para la
   actividad (su `else`). Se porta así, y por eso exige pico.
5. Con un Autosens local en «Datos insuficientes» (ratio 1,0, sin bandera de
   bloqueo) el factor TDD se aplica solo. Se porta así.
6. `clamp_applied` puede ser cierto con el ratio final 1,0. Se porta así.
7. 1,01 se muestra como ajuste: `1.01 − 1.0` es 0,010000000000000009 en
   binario. Se porta así.

## Fuera de alcance

- Campos del perfil (activar Autosens, límites, absorción, TDD típico,
  horario basal): ADR 0072, esquema 8.
- Guardar, mostrar y aceptar sugerencias de ISF: ADR 0073.
- Leer registros, construir las peticiones, aplicar el ajuste en Bolo y
  mostrarlo, y el Autosens propio del pronóstico: ADR 0074.
- Filtro de compresión de Legacy (apagado por defecto).
- `/api/autosens/runs` y «Autosens (Consejo)»: sin uso en Legacy.

## Estrategia iOS

Todo está en `commonMain` sin reloj, zona ni plataforma: el llamador pasa el
instante, el minuto local de cada lectura y los registros ya leídos. iOS
reutilizará las mismas reglas y vectores; leer registros es de plataforma.

## Pruebas

- **Vectores de Legacy** (capturados ejecutando el código real de Legacy en
  local con dobles en memoria, reloj fijo y zona UTC; reproducidos por
  `verify_legacy_vectors.py` en `verify.ps1`):
  - `capture_activity_curve_vectors.py`: 391 de actividad (17 acciones ×
    23 instantes) y 96 de absorción;
  - `capture_autosens_vectors.py`: 65 de Autosens local;
  - `capture_dynamic_isf_vectors.py`: 30 de ISF dinámico (dosis diádicas para
    que la suma sea exacta en cualquier versión de Python);
  - `capture_hybrid_autosens_vectors.py`: 15 de `combine_hybrid_autosens` y
    11 del bloque del bolo (sufijo `[TDD: …]` y `except`);
  - `capture_autosens_advisor_vectors.py`: 16 del asesor (función anidada
    extraída con `ast`);
  - `capture_autosens_bolus_vectors.py`: 13 de `_calculate_core` con ratio
    (en `bcac891`).
- **Motor** (commonTest): `LocalAutosensTest` (7), `DynamicIsfTest` (4),
  `HybridAutosensTest` (4), `AutosensAdvisorTest` (3) y
  `CandidateAutosensTest` (4): vectores iguales a Legacy, causas de cada
  entrada ausente o inválida, estados, huellas y `Off` idéntico a antes.
- `verify.ps1` comprueba que las tres reglas con resultado mantienen
  `usableForTreatment = false` y validación pendiente.

## Riesgos

- Un ratio aplicado cambia dosis. Mitigación: nada lo aplica todavía; el
  ADR 0074 decidirá cómo y Legacy sigue siendo la autoridad.
- Los literales (0,05, 200–400 s, 0,95–1,05, 0,6/0,4, 45 %, 30 %, 5 U…) son de
  Legacy sin procedencia clínica: candidatas, validación pendiente.
- El TDD depende de un registro de basal completo; con la asignación por días
  de Legacy (diferencia 3) la comparación en paralelo puede diferir cerca de
  medianoche.
