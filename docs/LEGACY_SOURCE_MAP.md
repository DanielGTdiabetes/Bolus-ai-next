# Mapa de fuentes de Bolus AI Legacy

## 1. Finalidad y alcance

Este documento dirige la auditoría de solo lectura de Bolus AI Legacy para que
Bolus AI Next aproveche la información real disponible en GitHub sin modificar
producción ni copiar supuestos históricos.

Repositorio primario:

```text
https://github.com/DanielGTdiabetes/bolus_ai
```

Snapshot inspeccionado al crear este mapa:

```text
rama: main
commit: 3182dac25f7ecc60a5da4d6ec61d08b60f7f3834
fecha del commit: 2026-08-30T09:46:57+02:00
asunto: Refresh Render frontend artifacts
```

El SHA anterior es evidencia reproducible de este inventario, no una referencia
que deba quedarse congelada para siempre. Al iniciar cada lote de auditoría se
consulta `main` en GitHub y se registra el nuevo SHA. No mezclar archivos de dos
SHAs en un mismo vector o conclusión.

Lotes posteriores registrados:

| Fecha | SHA fijado | Alcance | Resultado |
|---|---|---|---|
| 2026-09-04 | `f5417721d8019a9831126f4d843edfc4de87653d` | cálculo, perfil, IOB y glucosa/Dexcom G7 local | [`audit/legacy-clinical.md`](audit/legacy-clinical.md); observado, sin reglas aprobadas ni vectores |
| 2026-09-06 | `f5417721d8019a9831126f4d843edfc4de87653d` | revalidación para el límite Android de glucosa local | [`adr/0003-android-local-glucose-boundary.md`](adr/0003-android-local-glucose-boundary.md) y [`contracts/android-local-glucose-boundary-v1.md`](contracts/android-local-glucose-boundary-v1.md); sin fuentes nuevas, sin portar contratos ni literales |
| 2026-09-06 | `f5417721d8019a9831126f4d843edfc4de87653d` | contraste del receiver histórico con fuentes oficiales Dexcom/Android y metadatos no clínicos del dispositivo | [`validation/dexcom-g7-android-local-reception-2026-09-06.md`](validation/dexcom-g7-android-local-reception-2026-09-06.md); SHA remoto revalidado, sin fuentes Legacy nuevas, sin copiar receiver, payloads ni literales |
| 2026-10-12 | `bcac891d85e6fb3e84398c118061e6aeae3f73f1` | núcleo `backend/app/services/bolus_engine.py::_calculate_core` como conjunto candidato de prueba; sin cambios respecto de `f5417721` en `bolus_engine.py`, `bolus_calc_service.py`, `manualBolusCore.js` ni `android-companion/.../bolus/` | [`adr/0024-candidate-engine-test-calculation.md`](adr/0024-candidate-engine-test-calculation.md); 12 vectores capturados con `scripts/legacy-vectors/capture_candidate_vectors.py` en una copia local separada y sin escrituras. Paridad observada, no aprobación clínica |
| 2026-10-12 | `bcac891d85e6fb3e84398c118061e6aeae3f73f1` | `backend/app/models/settings.py::UserSettings` (`round_step_u`, `max_bolus_u`, `max_correction_u`: campos únicos de perfil, no franjas, con defaults `0.5`/`10`/`5`); `backend/app/services/bolus_calc_service.py` (sustituye el perfil por defaults si `max_bolus_u <= 0`, `max_correction_u < 0` o `round_step_u < 0`); `backend/app/services/bolus_engine.py::_round_step` (con paso `<= 0` devuelve el valor sin redondear) | [`adr/0025-profile-calculation-limits.md`](adr/0025-profile-calculation-limits.md): los límites pasan al perfil versionado sin defaults ni sustituciones; Next bloquea paso `<= 0`. Lectura en clon parcial separado con push deshabilitado |
| 2026-10-12 | `bcac891d85e6fb3e84398c118061e6aeae3f73f1` | `backend/app/services/iob.py::compute_iob_from_sources` (suma por dosis, bolo extendido `> 10` min en trozos de 5 min, trozos pendientes enteros, `max(total, 0)`), `::_load_iob_sources` (ventana `DIA + 1 h`, estados `unavailable`/`stale`/`partial`), `::_merge_unique_boluses`; `backend/app/services/math/curves.py::InsulinCurves`/`InterpolatedCurves` (Walsh, bilineal, tablas Fiasp y NovoRapid estiradas a la DIA, lineal por defecto, fallback Walsh a lineal si `tau <= 0`); `backend/app/models/settings.py::IOBConfig` (defaults 4 h, Walsh, 75 min; pico 10-300). Sin cambios respecto de `f5417721` en esos tres ficheros | [`adr/0026-candidate-iob-from-dose-history.md`](adr/0026-candidate-iob-from-dose-history.md); 19 vectores capturados con `scripts/legacy-vectors/capture_iob_vectors.py` en una copia local separada, con stubs inertes y sin escrituras. Paridad observada, no aprobación clínica |
| 2026-10-12 | `bcac891d85e6fb3e84398c118061e6aeae3f73f1` | `backend/app/models/settings.py::IOBConfig` (`dia_hours: float`, defecto 4, `> 0`; `curve` en `walsh`/`bilinear`/`fiasp`/`novorapid`/`linear`, defecto `walsh`; `peak_minutes: int`, defecto 75, entre 10 y 300): campos únicos, no franjas | [`adr/0027-profile-insulin-action.md`](adr/0027-profile-insulin-action.md): DIA, curva y pico pasan al esquema de contenido 3 sin defaults ni rangos; el pico se guarda en minutos enteros como en Legacy |
| 2026-11-28 | `bcac891d85e6fb3e84398c118061e6aeae3f73f1` (reglas fijadas; `main` remoto ese día: `e48c4ab896751091f323379b17c6211aff793487`, diferencia sin auditar) | `backend/app/services/iob.py::compute_iob_from_sources` devuelve `final_iob` sin redondear; no hay `round` sobre el total en el fichero | [`adr/0028-local-dose-ledger-and-calculated-iob.md`](adr/0028-local-dose-ledger-and-calculated-iob.md): el IOB calculado entra en el cálculo del bolo con su `double` exacto, sin redondeo |
| 2026-11-28 | `bcac891d85e6fb3e84398c118061e6aeae3f73f1` (la comparación con `main` `e48c4ab896751091f323379b17c6211aff793487` no toca `bolus_engine.py`, `iob.py`, `curves.py` ni `dtos/math_models.py`) | `backend/app/services/bolus_engine.py::_calculate_core` (fibra: sin descuento si `fiber_g >= carbs_g`, si no `max(0, carbs_g - fiber_g * fiber_factor)` por encima del umbral; Warsaw: `fat_g * 9 + protein_g * 4`, solo `> 50` kcal, `fpu * 10 * factor`, factor dual desde `warsaw_trigger` salvo estrategia `normal`; partes redondeadas aparte); `backend/app/models/settings.py::CalculatorConfig`, `WarsawConfig`; `backend/app/models/bolus_v2.py::BolusRequestV2.strategy` | [`adr/0029-fiber-and-warsaw-candidate-rules.md`](adr/0029-fiber-and-warsaw-candidate-rules.md): reglas candidatas con 23 vectores; sin defaults; factor `0` equivale al interruptor apagado |
| 2026-11-28 | `bcac891d85e6fb3e84398c118061e6aeae3f73f1` | `backend/app/core/constants.py::EXERCISE_REDUCTION_TABLE`; `backend/app/services/bolus_engine.py::calculate_exercise_reduction` y su uso en `_calculate_core` (`min(red, 0.9)`, tras IOB y techo de IOB, antes del redondeo, en parte inmediata y extendida); `backend/app/models/bolus_v2.py::ExerciseParams`; `backend/app/models/enums.py::ExerciseIntensity` | [`adr/0031-exercise-reduction-candidate-rule.md`](adr/0031-exercise-reduction-candidate-rule.md): regla candidata con 23 vectores; sin el recurso de leer una intensidad desconocida como moderada |
| 2026-11-28 | `bcac891d85e6fb3e84398c118061e6aeae3f73f1` | `backend/app/services/bolus_engine.py::_calculate_core`, pasos 4b (aviso de apilamiento con `min_bolus_interval_min` y `last_bolus_minutes`, sin cambio de dosis) y 4c (techo `max_iob_u`: recorta primero la parte inmediata y deja a la extendida el resto, tras el IOB y antes del ejercicio); `backend/app/models/settings.py::UserSettings` (`max_iob_u` por defecto `None` = sin límite, `min_bolus_interval_min` por defecto `0`); `backend/app/services/bolus_calc_service.py` (`last_bolus_minutes` = minutos enteros desde la dosis más reciente de los datos de IOB). Idénticos en `main` `e48c4ab` | techo de IOB y aviso de apilamiento candidatos, sin defaults ([ADR 0033](adr/0033-iob-ceiling-and-stacking-warning.md)) |
| 2026-11-28 | `e48c4ab896751091f323379b17c6211aff793487` | `backend/app/models/treatment.py::Treatment.calculation_trace`; `backend/app/services/bolus_trace.py::build_bolus_trace`; `frontend/src/lib/bolusTrace.js::buildClientBolusTrace`; `backend/app/services/bolus_engine.py::calculate_bolus_v2` (redondeos de `UsedParams` y de la respuesta); `backend/app/models/settings.py::compute_hash`; `backend/app/api/nightscout.py::get_treatments_server` y `backend/app/api/integrations.py::mobile_bolus_events` (no devuelven el rastro); `android-companion/.../dexcom/DexcomEventWriter.kt` | [`adr/0030-shadow-replay-of-legacy-calculations.md`](adr/0030-shadow-replay-of-legacy-calculations.md): el rastro del cálculo existe solo en la base de datos; forma, redondeos y carencias del rastro; Legacy escribe eventos en Dexcom (LF-031) |
| 2026-11-28 | `e48c4ab896751091f323379b17c6211aff793487` | pronóstico y simulación de glucosa (LF-015): `backend/app/api/forecast.py`, `backend/app/services/forecast_engine.py`, `forecast_params_resolver.py`, `math/curves.py::CarbCurves` e `InsulinCurves.get_activity`, `math/basal.py`, COB de `iob.py`, ML, patrón nocturno, `ForecastPage.jsx`, gráfica, simulador del bolo y `/whatif` del bot | [`audit/legacy-forecast-2026-11-28-e48c4ab8.md`](audit/legacy-forecast-2026-11-28-e48c4ab8.md) y §9 de este mapa; 101 vectores del motor capturados con `scripts/legacy-vectors/capture_forecast_vectors.py` en [`audit/vectors/legacy-forecast-vectors.json`](audit/vectors/legacy-forecast-vectors.json), sin consumidor en Next. Observado, sin reglas aprobadas: el pronóstico no entra en ninguna dosis de Legacy y Next no lo implementa |
| 2026-12-06 | `e48c4ab896751091f323379b17c6211aff793487` | modos temporales (LF-028 y `set_temp_mode`): `frontend/src/lib/sickModePolicy.js:10-17` (enfermo y deporte no cambian dosis), `backend/app/services/bolus_engine.py:353-357` (alcohol solo desactiva Techne), `frontend/src/hooks/useBolusCalculator.js:178-181` (dual a 240 min con alcohol) y `:295`, `backend/app/services/autosens_service.py:268,279-281`, `isf_analysis_service.py:251-255`, `learning_service.py:220-227` (exclusión por notas «alcohol»/«sick») | [`adr/0079-sick-and-alcohol-modes.md`](adr/0079-sick-and-alcohol-modes.md): no hay reglas de dosis que portar; las de Next vienen de guías publicadas por decisión del propietario. Se reutiliza la exclusión ya portada (ADR 0059 y 0071); el 240 min no se porta por falta de procedencia |
| 2026-12-06 | `e48c4ab896751091f323379b17c6211aff793487` | `backend/app/services/bolus_engine.py:32-35` (`_round_step`: `round(value / step) * step`, al paso más cercano) y `:363-373` (`final_total = inp.max_bolus_u` cuando el total lo supera, sin volver al paso) | [`adr/0085-max-bolus-on-the-step.md`](adr/0085-max-bolus-on-the-step.md): el redondeo al más cercano se conserva; el recorte al máximo es divergencia declarada (Next baja al múltiplo del paso). Ningún vector capturado en `bcac891` llega a ella |
| 2026-12-06 | `e48c4ab896751091f323379b17c6211aff793487` | «Redondeo Inteligente (Techne)» y flecha de tendencia: `backend/app/services/bolus_engine.py:74-136` (`_smart_round`; guarda `bg < 100` solo al subir en `:114`, tolerancia `max_change + 0.001` en `:128`, igualdad `0.001` en `:132`), `:353-359` (solo con `techne_enabled`, sin `alcohol_mode` y con `bg_trend`; solo la parte de ahora), `:465-466` y `:494-495` (ajustes `techne`); `backend/app/models/settings.py:163-166` (`TechneRoundingConfig`: apagado, `max_step_change = 0.5`, `safety_iob_threshold = 1.5` que nadie lee) y `:314`; `frontend/src/pages/SettingsPage.jsx:685` y `:994-1020` (valores de partida y tarjeta); `backend/app/services/bolus_calc_service.py:227, 247, 269, 291, 497` (tendencia de la lectura elegida; también con lectura caducada); `backend/app/api/integrations.py:626-659` (`DEXCOM_TO_NIGHTSCOUT_TREND`, `_nightscout_direction`); `backend/app/services/glucose_source_service.py:35-46` (`TREND_ARROWS`); `backend/app/models/enums.py::Trend` | [`adr/0090-trend-arrow-on-screen-and-directed-rounding.md`](adr/0090-trend-arrow-on-screen-and-directed-rounding.md): regla candidata `legacy-techne-rounding-candidate-v1` con 39 + 23 vectores (`scripts/legacy-vectors/capture_trend_rounding_vectors.py`); diferencias declaradas: glucosa en mg/dL obligatoria, igualdad por pasos enteros; no se porta `safety_iob_threshold` |
| 2026-09-06 | `f5417721d8019a9831126f4d843edfc4de87653d` | revalidación del receiver histórico frente al productor Dexcom G7 modificado autorizado por el propietario | [`contracts/modified-dexcom-g7-broadcast-observed-v1.md`](contracts/modified-dexcom-g7-broadcast-observed-v1.md); se confirmó forma de consumo y debilidad de autenticación, sin copiar receiver, rangos ni fallbacks |

Entre el snapshot inicial y el lote de 2026-09-04 solo cambiaron tres archivos
de DB/autenticación; los archivos clínicos auditados no cambiaron. Cada informe
mantiene aun así su propio SHA fijado.

## 2. Regla de uso

La información del repositorio Legacy se clasifica así:

1. **observada:** el código o test demuestra que Legacy hace algo;
2. **documentada:** un documento lo describe, pendiente de verificar contra el
   camino ejecutado;
3. **aprobada:** el propietario ha confirmado que debe conservarse y existe un
   vector/requisito trazable;
4. **defecto o incógnita:** no debe migrarse hasta resolverla.

Solo la categoría **aprobada** puede convertirse en regla del motor de Next. Un
test Legacy puede confirmar el comportamiento observado, pero no convierte un
fallback o literal en parámetro clínico válido.

No ejecutar aplicaciones, scripts de despliegue, migraciones, jobs, webhooks,
clientes de Nightscout/Telegram/NAS/Render ni tests que necesiten credenciales o
produzcan efectos externos. Para extraer vectores, aislar funciones puras o usar
fixtures saneados en un entorno sin secretos y sin red de escritura.

## 3. Hallazgos de orientación del snapshot

Estos hallazgos sirven para priorizar la auditoría; no son todavía decisiones de
implementación:

- Legacy tiene al menos dos implementaciones de cálculo: el backend Python y el
  cálculo offline del Android Companion.
- Ambas rutas contienen fallbacks/literales clínicos históricos. Next no debe
  copiar esos defaults ni asumir que representan el perfil actual.
- El backend ya separa parte del núcleo matemático, pero la adaptación y el
  servicio siguen resolviendo configuración, fuentes, estados y fallbacks. Deben
  auditarse juntos.
- IOB ya modela estados de fuente, caché y deduplicación. Es material valioso para
  descubrir casos, pero Next debe bloquear si no puede demostrar integridad del
  historial requerido.
- Android ya recibe el broadcast local de Dexcom G7 y dispone de cola/diagnóstico
  y tests asociados. Es la fuente inicial para el hito offline, sujeta a auditoría
  de permisos, origen, timestamp, persistencia y frescura.
- Nutrición ya usa conceptos de identidad, fingerprint, reconciliación, revisión,
  shadow matching y outbox. Son candidatos para contratos de Next, no código para
  copiar sin revisar.
- La documentación Legacy contiene arquitectura y planes históricos que pueden
  estar desfasados respecto del código; comprobar siempre el camino ejecutable.

Riesgo principal observado: copiar el Android Companion como “motor local”
perpetuaría un segundo motor y sus fallbacks. Next debe usarlo como fuente de
requisitos, contratos y pruebas, y construir una única implementación compartida.

La pasada de inventario funcional de este snapshot localizó 123 decoradores de
ruta en 30 archivos API, 53 archivos de servicio backend, 22 páginas frontend,
55 fuentes Kotlin Android, 96 tests backend, 19 tests Android y 15 tests frontend.
Son superficies observadas, no garantía de uso en producción ni aprobación
clínica. La cobertura y su clasificación están en
[`audit/legacy-functional-inventory.md`](audit/legacy-functional-inventory.md).
La primera trazabilidad clínica P0 y las divergencias entre backend, frontend y
Android están en [`audit/legacy-clinical.md`](audit/legacy-clinical.md).

## 4. Inventario dirigido

Las rutas son relativas a la raíz de `DanielGTdiabetes/bolus_ai`.

### Trazabilidad exacta del lote clínico de 2026-09-04

Estas son las fuentes efectivamente usadas por
[`audit/legacy-clinical.md`](audit/legacy-clinical.md). Cada afirmación queda
anclada al mismo SHA; no se debe resolver una de estas rutas contra otro commit
sin abrir un lote de auditoría nuevo.

| Ruta exacta | Símbolo o contrato | SHA | Afirmación sustentada |
|---|---|---|---|
| `frontend/src/pages/BolusPage.jsx` | `BolusPage` | `f5417721d8019a9831126f4d843edfc4de87653d` | la página online consume el hook de cálculo |
| `frontend/src/hooks/useBolusCalculator.js` | `useBolusCalculator` | `f5417721d8019a9831126f4d843edfc4de87653d` | reúne contexto de comida y construye el request online |
| `frontend/src/lib/onlineBolusPayload.js` | `buildOnlineBolusPayload` | `f5417721d8019a9831126f4d843edfc4de87653d` | excluye del request la configuración de dosis que debe resolver el servidor |
| `frontend/src/lib/api.ts` | `calculateBolusWithOptionalSplit`; `calculateBolus` | `f5417721d8019a9831126f4d843edfc4de87653d` | el helper invocado por el hook llama al cálculo base, que envía el payload a `POST /api/bolus/calc` y propaga errores estructurados |
| `backend/app/api/bolus.py` | `calculate_bolus_stateless`; `POST /calc` | `f5417721d8019a9831126f4d843edfc4de87653d` | expone el caller HTTP del caso de uso de cálculo |
| `backend/app/services/bolus_calc_service.py` | `calculate_bolus_stateless_service` | `f5417721d8019a9831126f4d843edfc4de87653d` | resuelve perfil, glucosa, IOB/COB y autosens antes del motor |
| `backend/app/services/bolus_engine.py` | `resolve_target`; `calculate_bolus_v2`; `_calculate_core` | `f5417721d8019a9831126f4d843edfc4de87653d` | adapta inputs, ejecuta las fórmulas backend y construye el desglose |
| `backend/app/dtos/math_models.py` | `CalculationInput`; `CalculationResult` | `f5417721d8019a9831126f4d843edfc4de87653d` | define el contrato interno y sus defaults históricos |
| `backend/app/models/bolus_v2.py` | `BolusRequestV2`; `GlucoseUsed`; `UsedParams`; `BolusResponseV2` | `f5417721d8019a9831126f4d843edfc4de87653d` | define validación HTTP, estados transportados y respuesta de cálculo |
| `frontend/src/pages/ManualCalculatorPage.jsx` | `ManualCalculatorPage` | `f5417721d8019a9831126f4d843edfc4de87653d` | invoca la calculadora manual web separada |
| `frontend/src/lib/manualBolusCore.js` | `calculateManualBolus` | `f5417721d8019a9831126f4d843edfc4de87653d` | implementa la tercera fórmula observada y exige inputs manuales |
| `android-companion/src/main/java/org/bolusai/companion/MainActivity.kt` | `BolusScreen` | `f5417721d8019a9831126f4d843edfc4de87653d` | bloquea si el perfil no parece sincronizado y convierte campos vacíos a cero |
| `android-companion/src/main/java/org/bolusai/companion/bolus/BolusProfileRepository.kt` | `BolusProfileRepository.current`; `save` | `f5417721d8019a9831126f4d843edfc4de87653d` | carga y persiste el perfil descargado que consume la pantalla offline |
| `android-companion/src/main/java/org/bolusai/companion/bolus/BolusProfile.kt` | `BolusProfile`; `slot`; `isSynced` | `f5417721d8019a9831126f4d843edfc4de87653d` | define perfil, defaults, fallback de slot y guard de sincronización |
| `android-companion/src/main/java/org/bolusai/companion/bolus/BolusCalculator.kt` | `BolusCalculator.calculate` | `f5417721d8019a9831126f4d843edfc4de87653d` | implementa la fórmula offline Android divergente |
| `backend/app/models/settings.py` | `UserSettings`; `migrate`; `compute_hash`; `IOBConfig`; `GlucoseSourceSettings` | `f5417721d8019a9831126f4d843edfc4de87653d` | define defaults, migraciones, hash parcial y políticas observadas |
| `backend/app/services/store.py` | `DataStore.load_settings` | `f5417721d8019a9831126f4d843edfc4de87653d` | crea settings por defecto cuando falta el archivo local |
| `backend/app/services/iob.py` | `_load_iob_sources`; `_merge_unique_boluses`; `compute_iob_from_sources`; `compute_iob`; `compute_cob_from_sources` | `f5417721d8019a9831126f4d843edfc4de87653d` | carga fuentes, deduplica, clasifica estados y calcula IOB; reúne y deduplica eventos de hidratos, clasifica el estado y calcula COB |
| `backend/app/services/math/curves.py` | `InsulinCurves.get_iob` | `f5417721d8019a9831126f4d843edfc4de87653d` | selecciona la curva usada por el cálculo de IOB |
| `android-companion/src/main/AndroidManifest.xml` | receiver `.dexcom.GlucoseReceiver`; permiso `com.dexcom.cgm.EXTERNAL_PERMISSION` | `f5417721d8019a9831126f4d843edfc4de87653d` | declara el receiver exportado y sus permisos/filtros observados |
| `android-companion/src/main/java/org/bolusai/companion/dexcom/GlucoseReceiver.kt` | `GlucoseReceiver.onReceive` | `f5417721d8019a9831126f4d843edfc4de87653d` | filtra action y extras, encola lecturas y programa sync |
| `android-companion/src/main/java/org/bolusai/companion/dexcom/GlucoseReading.kt` | `GlucoseReading`; `isValid`; `dedupeKey` | `f5417721d8019a9831126f4d843edfc4de87653d` | define el contrato local, validación mínima e identidad de lectura |
| `android-companion/src/main/java/org/bolusai/companion/dexcom/GlucoseQueueRepository.kt` | `GlucoseQueueRepository`; `GlucoseQueueCodec` | `f5417721d8019a9831126f4d843edfc4de87653d` | persiste, ordena, limita y deduplica la cola/última lectura |
| `backend/app/services/glucose_ingest_service.py` | `validate_ingest`; `ingest_glucose_reading`; `build_reading_uid` | `f5417721d8019a9831126f4d843edfc4de87653d` | normaliza identidad, tiempo, rango, estado y elegibilidad de dosis |
| `backend/app/services/glucose_source_service.py` | `_choose_candidate`; `resolve_current_glucose` | `f5417721d8019a9831126f4d843edfc4de87653d` | aplica precedencia/fallback, frescura y conflicto entre fuentes |

Pruebas citadas por el mismo informe:

| Ruta exacta | Símbolo o contrato | SHA | Afirmación sustentada |
|---|---|---|---|
| `backend/tests/test_bolus_v2.py` | tests `test_*` del motor V2 | `f5417721d8019a9831126f4d843edfc4de87653d` | preserva IOB sobre corrección, hipo, Warsaw, límites y redondeo backend |
| `backend/tests/test_target_resolution.py` | tests de `resolve_target` | `f5417721d8019a9831126f4d843edfc4de87653d` | preserva objetivos por slot y fallbacks |
| `backend/tests/test_bolus_request_validation.py` | tests del request V2 | `f5417721d8019a9831126f4d843edfc4de87653d` | preserva rangos y rechazo de valores no finitos |
| `backend/tests/test_iob.py` | tests de curvas, fuentes e identidad | `f5417721d8019a9831126f4d843edfc4de87653d` | diferencia fuente fallida de cero conocido y prueba deduplicación |
| `backend/tests/test_glucose_sources.py` | tests de ingesta/selección | `f5417721d8019a9831126f4d843edfc4de87653d` | prueba idempotencia, conflicto, backfill y fallback de glucosa |
| `backend/tests/test_mobile_glucose_entry.py` | tests del contrato móvil | `f5417721d8019a9831126f4d843edfc4de87653d` | prueba persistencia e identidad de lecturas móviles |
| `backend/tests/test_bolus_glucose_validation.py` | tests del límite caso de uso/motor | `f5417721d8019a9831126f4d843edfc4de87653d` | impide que glucosa automática no utilizable vuelva al motor |
| `frontend/tests/manualBolusCore.test.js` | tests de `calculateManualBolus` | `f5417721d8019a9831126f4d843edfc4de87653d` | preserva la variante manual web y sus bloqueos |
| `android-companion/src/test/java/org/bolusai/companion/bolus/BolusCalculatorTest.kt` | tests de `BolusCalculator` | `f5417721d8019a9831126f4d843edfc4de87653d` | preserva la variante offline Android y el guard del perfil |
| `android-companion/src/test/java/org/bolusai/companion/dexcom/GlucoseQueueCodecTest.kt` | tests de `GlucoseQueueCodec` | `f5417721d8019a9831126f4d843edfc4de87653d` | prueba codec/deduplicación de cola |
| `android-companion/src/test/java/org/bolusai/companion/worker/GlucoseQueueDrainerTest.kt` | tests de drenado | `f5417721d8019a9831126f4d843edfc4de87653d` | prueba el drenado de la cola hacia sync |
| `android-companion/src/test/java/org/bolusai/companion/worker/GlucoseSyncResultPolicyTest.kt` | tests de política de resultado | `f5417721d8019a9831126f4d843edfc4de87653d` | prueba clasificación de resultados de sync |
| `android-companion/src/test/java/org/bolusai/companion/worker/GlucoseSyncWakePolicyTest.kt` | tests de política de wake | `f5417721d8019a9831126f4d843edfc4de87653d` | prueba cuándo reactivar el sync |

### 4.1 Cálculo y orquestación

| Prioridad | Fuente Legacy | Qué extraer/verificar |
|---|---|---|
| P0 | `backend/app/services/bolus_engine.py` | núcleo `_calculate_core`, adaptación `calculate_bolus_v2`, target, CR/ISF, corrección, IOB aplicado, fibra, Warsaw, ejercicio, redondeo, límites y bloqueos |
| P0 | `backend/app/services/bolus_calc_service.py` | reunión de settings, glucosa, IOB/COB, autosens y errores antes de invocar el motor |
| P0 | `backend/app/api/bolus.py` | endpoints/caminos realmente usados, snapshots, confirmación y efectos laterales |
| P0 | `backend/app/dtos/math_models.py` | contrato matemático actual y campos implícitos/obligatorios |
| P0 | `backend/app/models/bolus_v2.py` | requests/responses, desglose, glucose used y used params |
| P0 | `backend/app/models/settings.py` | procedencia/esquema de perfil y defaults históricos que no deben portarse |
| P0 | `android-companion/src/main/java/org/bolusai/companion/bolus/BolusCalculator.kt` | alcance y divergencias del cálculo offline Android |
| P0 | `android-companion/src/main/java/org/bolusai/companion/bolus/BolusProfile.kt` | schema, slots y fallbacks locales que Next debe reemplazar por validación estricta |
| P1 | `frontend/src/lib/manualBolusCore.js` | posibles decisiones o transformaciones adicionales en UI |
| P1 | `frontend/src/lib/onlineBolusPayload.js` | adaptación de inputs desde frontend al backend |
| P1 | `frontend/src/lib/bolusTrace.js` | trazabilidad y comparación de cálculos |
| P1 | `backend/app/services/bolus_trace.py` | persistencia/representación del trace |

Pruebas iniciales a inventariar, sin limitar la búsqueda:

```text
backend/tests/test_bolus_calc.py
backend/tests/test_bolus_calc_carb_profile.py
backend/tests/test_bolus_v2.py
backend/tests/test_target_resolution.py
backend/tests/test_bolus_trace.py
android-companion/src/test/java/org/bolusai/companion/bolus/BolusCalculatorTest.kt
frontend/tests/manualBolusCore.test.js
frontend/tests/onlineBolusPayload.test.js
frontend/tests/bolusTrace.test.js
```

`backend/tests/test_bolus_confirm.py` no existe en el SHA fijado; la ausencia es
un hueco de cobertura, no una ruta aproximada.

No asumir que la lista es exhaustiva. Confirmarla con búsquedas por símbolo,
imports y llamadas desde API/UI en el SHA fijado.

### 4.2 IOB, insulina y tratamientos

| Prioridad | Fuente Legacy | Qué extraer/verificar |
|---|---|---|
| P0 | `backend/app/services/iob.py` | `InsulinActionProfile`, curva, `compute_iob`, carga/mezcla de fuentes, identidades, deduplicación, caché, estados y breakdown |
| P0 | `backend/app/services/math/curves.py` | curvas adicionales y parámetros usados |
| P0 | `backend/app/services/treatment_logger.py` | identidad/idempotencia de tratamientos y frontera de escritura |
| P0 | `backend/app/models/treatment.py` | modelo persistido, timestamps, source e IDs |
| P0 | `backend/app/api/injection.py` y `backend/app/api/events.py` | rutas de registro/confirmación y efectos laterales |
| P1 | `backend/app/services/async_injection_manager.py` | asincronía, reintentos y estado de entrega |
| P1 | `android-companion/src/main/java/org/bolusai/companion/network/DexcomBolusEventClient.kt` | eventos de bolo procedentes de Dexcom y ledger local |
| P1 | `android-companion/src/main/java/org/bolusai/companion/dexcom/DexcomEventSyncRepository.kt` | deduplicación/estado de sincronización |

Pruebas relevantes con ruta exacta:

```text
backend/tests/test_iob.py
tests/test_iob_confirm.py
backend/tests/test_treatment_logger_idempotency.py
backend/tests/test_mobile_bolus_events.py
android-companion/src/test/java/org/bolusai/companion/dexcom/DexcomEventSyncLedgerTest.kt
android-companion/src/test/java/org/bolusai/companion/network/DexcomBolusEventClientTest.kt
```

La auditoría debe responder:

- qué fuentes forman el historial requerido;
- cómo se detectan huecos, errores, datos antiguos y duplicados;
- qué curva/DIA y perfil se aplican a cada evento;
- cuándo el resultado es `ok`, `stale`, `unavailable` o parcial;
- dónde un error/ausencia termina actualmente convertido en cero o caché;
- qué conducta será paridad aprobada y qué conducta cambiará a fail-closed.

### 4.3 Glucosa y Dexcom G7 local

| Prioridad | Fuente Legacy | Qué extraer/verificar |
|---|---|---|
| P0 | `android-companion/src/main/java/org/bolusai/companion/dexcom/GlucoseReceiver.kt` | contrato del broadcast G7, validación de sensor/package y extracción de lecturas |
| P0 | `android-companion/src/main/java/org/bolusai/companion/dexcom/GlucoseReading.kt` | validaciones, unidades, identidad y timestamps |
| P0 | `android-companion/src/main/java/org/bolusai/companion/dexcom/GlucoseQueueRepository.kt` | persistencia/deduplicación de cola y comportamiento tras reinicio |
| P0 | `android-companion/src/main/AndroidManifest.xml` | receiver, permisos, exportación y filtros |
| P0 | `backend/app/services/glucose_ingest_service.py` | UID, normalización, validación temporal e idempotencia de ingesta |
| P0 | `backend/app/services/glucose_source_service.py` | selección de fuentes, frescura, precedencias y fallbacks |
| P1 | `android-companion/src/main/java/org/bolusai/companion/worker/GlucoseSyncWorker.kt` | drenado, retry y dependencia de servidor que Next debe sacar del camino crítico |
| P1 | `backend/app/services/glucose_sync_service.py` | sincronización y conflictos |

Documentación de apoyo:

```text
docs/GLUCOSE_SOURCES_AND_WATCH_UPSTREAM.md
docs/ANDROID_COMPANION_OFFLINE_BOLUS.md
docs/COMPANION_LOCAL_RELEASE.md
docs/android/ANDROID_UNIFIED_CLIENT_ROADMAP.md
docs/android/BOLUS_AI_COMPANION_TECHNICAL_STUDY.md
```

Pruebas iniciales presentes en el SHA:

```text
backend/tests/test_glucose_sources.py
backend/tests/test_mobile_glucose_entry.py
backend/tests/test_bolus_glucose_validation.py
android-companion/src/test/java/org/bolusai/companion/dexcom/GlucoseQueueCodecTest.kt
android-companion/src/test/java/org/bolusai/companion/worker/GlucoseQueueDrainerTest.kt
android-companion/src/test/java/org/bolusai/companion/worker/GlucoseSyncResultPolicyTest.kt
android-companion/src/test/java/org/bolusai/companion/worker/GlucoseSyncWakePolicyTest.kt
android-companion/src/test/java/org/bolusai/companion/network/GlucoseIngestClientTest.kt
```

El primer hito de Next debe reutilizar el conocimiento del contrato local, no el
envío al backend: recibir -> validar -> persistir local -> mostrar, todo en modo
avión.

### 4.4 MyFitnessPal y nutrición

| Prioridad | Fuente Legacy | Qué extraer/verificar |
|---|---|---|
| P0 | `docs/HERMES_MYFITNESSPAL_BOLUS_SYNC.md` | flujo real Hermes/MFP, detección de revisiones, secretos y fallos conocidos |
| P0 | `scripts/hermes/mfp_sync_trigger.py` | disparo y semántica observable, sin ejecutarlo contra servicios reales |
| P0 | `scripts/hermes/sync_to_bolus.py` | contrato enviado, identidad/reintentos y errores |
| P0 | `android-companion/src/main/java/org/bolusai/companion/accessibility/MyFitnessPalAssistantService.kt` | interacción Android, permisos y riesgos de accesibilidad |
| P0 | `android-companion/src/main/java/org/bolusai/companion/health/NutritionRecordReader.kt` | fuente Health Connect/Auto Export y ventanas de lectura |
| P0 | `android-companion/src/main/java/org/bolusai/companion/worker/NutritionSyncRunner.kt` | cola, cambios/revisiones y reintentos |
| P0 | `backend/app/services/imported_meal_service.py` | normalización, fingerprints, reconciliación, edición/descarte y conflictos |
| P0 | `backend/app/services/nutrition_shadow_matcher.py` | clasificación shadow de identidades/revisiones |
| P0 | `backend/app/services/nutrition_notification_outbox.py` | outbox, claim, retry y entrega |
| P0 | `backend/app/models/imported_meal.py` | estados e identidad persistida |
| P1 | `backend/alembic/versions/clin001_nutrition_event_identities.py`, `backend/alembic/versions/b5d9e3f7a1c2_add_imported_meal_reconciliation.py`, `backend/alembic/versions/c6e0f4a8b2d3_remember_rejected_import_revision.py`, `backend/alembic/versions/9e2f4a6b8c1d_add_nutrition_notification_outbox.py` | evolución de identidad, reconciliación, revisiones rechazadas y outbox |

Pruebas iniciales:

```text
backend/tests/test_imported_meal_reconciliation.py
backend/tests/test_imported_meal_telegram_review.py
backend/tests/test_integrations_nutrition.py
backend/tests/test_nutrition_notification_outbox.py
scripts/hermes/tests/test_mfp_sync_trigger.py
scripts/hermes/tests/test_sync_to_bolus.py
android-companion/src/test/java/org/bolusai/companion/queue/MealQueueRepositoryTest.kt
android-companion/src/test/java/org/bolusai/companion/network/NutritionIngestClientTest.kt
android-companion/src/test/java/org/bolusai/companion/health/NutritionReadWindowTest.kt
android-companion/src/test/java/org/bolusai/companion/health/NutritionRecordSnapshotTest.kt
```

Antes de adoptar una vía de acceso MyFitnessPal en Next, confirmar que sigue
siendo autorizada y viable. Si no lo es, conservar importación manual/Health
Connect como capacidades independientes; no automatizar credenciales ni usar un
scraper no aprobado por defecto.

### 4.5 Persistencia, sincronización y modo sombra

| Prioridad | Fuente Legacy | Qué extraer/verificar |
|---|---|---|
| P0 | `android-companion/src/main/java/org/bolusai/companion/queue/BolusCompanionDatabase.kt`, `android-companion/src/main/java/org/bolusai/companion/queue/MealQueueItem.kt`, `android-companion/src/main/java/org/bolusai/companion/queue/MealQueueDao.kt`, `android-companion/src/main/java/org/bolusai/companion/queue/MealQueueRepository.kt` y `android-companion/src/main/java/org/bolusai/companion/queue/MealQueueStatus.kt` | esquema Room, estados de cola y “never lose a meal” |
| P0 | `backend/app/services/nutrition_notification_outbox.py` | patrón outbox existente y sus limitaciones |
| P0 | `backend/app/services/rescue_sync.py` | recuperación/replay y riesgos de duplicado |
| P0 | `backend/app/services/treatment_logger.py` | claves idempotentes en efectos clínicos |
| P0 | `backend/app/services/nutrition_shadow_matcher.py` | experiencia previa de matching en sombra |
| P1 | `docs/HA_BACKUP_STRATEGY.md` y `docs/ISSUES_SYNC_NS.md` | fallos conocidos de backup/sync y recuperación |
| P1 | migraciones Alembic de glucosa, companion, nutrición y tratamientos | evolución real del esquema y compatibilidad |

Extraer invariantes y casos de prueba; no trasladar el modelo servidor como base
local sin evaluar transacciones, privacidad, retención y migraciones Android/iOS.

### 4.6 Arquitectura, seguridad y experiencia

Consultar como índice, verificando cada afirmación contra código y tests:

```text
docs/ARCHITECTURE_MAP.md
docs/ANALISIS_SEGURIDAD_CALCULO.md
docs/MATRIZ_RIESGOS.md
docs/AUDITORIA_T1D.md
docs/audits/TEST_BASELINE_2026.md
docs/TEST_JOURNEYS.md
PROJECT_ANALYSIS.md
AGENTS.md
```

El `AGENTS.md` de Legacy explica cómo se trabajaba en ese repositorio; no se
hereda como instrucción para Next. Solo puede aportar contexto histórico.

## 5. Proceso reproducible de consulta

Resolver el estado de GitHub:

```powershell
$legacyUrl = "https://github.com/DanielGTdiabetes/bolus_ai.git"
$legacySha = (git ls-remote $legacyUrl refs/heads/main).Split()[0]
if (-not $legacySha) { throw "No se pudo consultar bolus_ai/main" }
Write-Output $legacySha
```

Crear una copia separada y sin destino de push. No clonar dentro de Bolus AI Next
ni usar la copia de producción como directorio de pruebas:

```powershell
$auditRoot = Join-Path ([System.IO.Path]::GetTempPath()) "bolus-ai-legacy-audit"
$auditRepo = Join-Path $auditRoot $legacySha.Substring(0, 12)
New-Item -ItemType Directory -Force -Path $auditRoot | Out-Null
if (-not (Test-Path $auditRepo)) {
    git clone --no-tags $legacyUrl $auditRepo
    git -C $auditRepo remote set-url --push origin DISABLED
}
git -C $auditRepo checkout --detach $legacySha
git -C $auditRepo status --short
```

Reglas para esa copia:

- no añadir credenciales ni archivos `.env`;
- no ejecutar comandos de deploy/migración/escritura;
- no hacer push (el push URL queda deshabilitado);
- no editarla para “corregir” Legacy;
- guardar en Next solo mapas, contratos, ADRs y fixtures saneados con procedencia;
- al terminar, registrar SHA y comandos de inspección en el informe.

## 6. Salida obligatoria de la auditoría

Para cada área (cálculo, IOB, glucosa, perfil, nutrición, persistencia y sync), la
auditoría en `docs/audit/legacy-clinical.md` debe contener:

```text
Legacy SHA
ruta y símbolo/contrato
callers y camino ejecutable
inputs, unidades y validaciones
outputs, desglose y efectos laterales
defaults/fallbacks encontrados
estados de error/ausencia/caducidad
identidad, deduplicación y timestamps
tests existentes y huecos
clasificación: observado | documentado | aprobado | defecto/incógnita
vector saneado asociado (si está aprobado)
decisión para Next: migrar | corregir explícitamente | bloquear | descartar
```

El criterio de salida no es “hemos leído los archivos”, sino poder trazar cada
regla aprobada desde GitHub hasta un requisito y un vector que el motor único de
Next reproduce sin defaults clínicos.

## 7. Fuentes de interfaz — lote 2026-09-12

SHA remoto fijado para **todas** las filas:
`f5417721d8019a9831126f4d843edfc4de87653d`.
Revalidado al retomar el cierre el 2026-09-13, sin cambio del SHA.
Informe: [interfaz Legacy y traslado Android](audit/legacy-ui-2026-09-12.md).
Se leyó el contenido con `git show SHA:ruta`, incluso cuando el checkout temporal
no contenía el archivo. Sin ejecutar frontend, Companion ni servicios Legacy.

| Ruta exacta | Símbolo / contrato | Afirmación sustentada |
|---|---|---|
| `frontend/src/main.js` | `registerView` | Registro de rutas de producto y cuenta. |
| `frontend/src/components/layout/BottomNav.jsx` | `BottomNav`, `items` | Cinco destinos principales y alias activos. |
| `frontend/src/pages/MenuPage.jsx` | `sections`, `AndroidTools`, `MenuPage` | Cuatro grupos de Más y enlaces condicionales al puente Android. |
| `frontend/src/pages/HomePage.jsx` | `GlucoseHero`, `MetricsGrid`, `QuickActions`, `HomePage` | Glucosa → Predicción, IOB/COB/último bolo, accesos y actividad → Historial; contiene fallbacks no portados. |
| `frontend/src/pages/BolusPage.jsx` | `BolusPage`, modal Cargar importación | Entradas comida/macros/glucosa/IOB, cálculo y confirmación; no autoriza sus fallbacks. |
| `frontend/src/pages/ScanPage.jsx` | `CameraSection`, `PlateBuilder`, uso de `ScaleControl` | Cámara/Galería, báscula y Mi plato; no hay sección propia de pluma pese al texto del menú. |
| `frontend/src/pages/NotificationsPage.jsx` | página, Avisos y Alertas | Destino Compañero y acciones de avisos. |
| `frontend/src/pages/ProfilePage.jsx` | página, cuenta y Modo Enfermedad | Mi perfil no equivale al editor completo de parámetros clínicos. |
| `frontend/src/pages/SettingsPage.jsx` | página, `CalcParamsPanel` | Diez secciones de Ajustes; parámetros clínicos bajo Cálculo; defaults observados no portados. |
| `frontend/src/pages/HistoryPage.jsx` | `HistoryPage`, Editar Registro | Historial de tratamientos con consulta/edición y favoritos. |
| `frontend/src/pages/FavoritesPage.jsx` | página, Nueva Comida | Biblioteca personal y editor de macros. |
| `frontend/src/pages/FoodDatabasePage.jsx` | página y navegación a bolo | Catálogo de alimentos y selección para cálculo. |
| `android-companion/src/main/java/org/bolusai/companion/MainActivity.kt` | `CompanionScreen`, `primaryScreens`, `expandedScreens`, `BolusCompanionApp` | Arranca WEB; barra nativa móvil distinta de la web y distribución ampliada distinta. |
| `android-companion/src/main/java/org/bolusai/companion/MainActivity.kt` | `HomeScreen`, `BolusScreen`, `MealsScreen`, `SettingsScreen`, `DiagnosticsScreen`, `ScaleScreen` | Centro móvil, cálculo offline histórico, cola de comidas, ajustes, diagnóstico y báscula nativa. |
| `android-companion/src/main/java/org/bolusai/companion/portal/InAppPortal.kt` | `InAppPortal`, `AndroidCompanionInterface` | WebView remota y puente de herramientas Android; Next reemplaza navegación sin cargar ese portal. |

Los nombres de las pantallas secundarias Predicción, Basal, Aprendizaje,
Sugerencias, Mapa corporal, Suministros, Estado del sistema, Emergencia y
Nightscout se sustentan en `MenuPage.sections` y `main.js.registerView`; no se
atribuye a este lote una auditoría clínica de sus implementaciones.

## 8. Fuentes de platos y entrada manual — lote 2026-09-13

SHA remoto fijado y revalidado:
`f5417721d8019a9831126f4d843edfc4de87653d`.
Informe: [platos y entrada de comida Legacy](audit/legacy-meal-entry-2026-09-13.md).

| Ruta exacta | Símbolo / contrato | Afirmación sustentada |
|---|---|---|
| `frontend/src/pages/FavoritesPage.jsx` | `FavoritesPage`, `handleAdd`, `handleUpdate`, `handleLoad` | Campos nombre/HC/grasa/proteína/fibra/notas, CRUD y carga parcial a Bolo; contiene fallbacks a cero. |
| `frontend/src/lib/api.ts` | `getFavorites`, `saveFavorite`, `updateFavorite`, `deleteFavorite` | Persistencia remota Legacy de favoritos. |
| `backend/app/api/user_data.py` | `FavoriteCreate`, `FavoriteRead`, `FavoriteUpdate` y endpoints | Contrato servidor del favorito; no es un borrador versionado. |
| `backend/app/models/user_data.py` | `FavoriteFood` | Identidad/columnas Legacy y ausencia de revisiones de borrador. |
| `frontend/src/pages/FoodDatabasePage.jsx` | `FoodDatabasePage`, `toggleFavorite`, `handleAddToCart`, `handleCheckout` | Catálogo/carrito efímero, base de 100 g y paso a Bolo; catálogo y heurísticas no se copian. |
| `frontend/src/pages/BolusPage.jsx` | `BolusPage`, entrada manual y `Nueva comida` | Campos de comida y limpieza en memoria; fallbacks, clamps y cálculo no aprobados. |
| `frontend/src/components/bolus/FoodSmartAutocomplete.jsx` | `FoodSmartAutocomplete` | Selección de favoritos y propagación de macros con conversión ausente→cero. |
| `android-companion/src/main/java/org/bolusai/companion/MainActivity.kt` | `HomeScreen`, `manualNutritionRecord`, `MealsScreen` | Entrada manual que asigna instante y envía/encola; no equivale a biblioteca de borradores. |
| `android-companion/src/main/java/org/bolusai/companion/queue/MealQueueRepository.kt` | `enqueueDetected`, estados de envío | Cola de integración Legacy, descartada como almacén de borradores Next. |

## 9. Fuentes del pronóstico de glucosa — lote 2026-11-28

SHA remoto fijado para **todas** las filas:
`e48c4ab896751091f323379b17c6211aff793487`.
Informe: [pronóstico y simulación de glucosa](audit/legacy-forecast-2026-11-28-e48c4ab8.md).
Lectura en una copia temporal de un solo commit con push `DISABLED`; sin ejecutar
rutas, servicios ni tests de Legacy. Solo se ejecutaron funciones puras del motor
con datos sintéticos para capturar vectores.

| Ruta exacta | Símbolo / contrato | Afirmación sustentada |
|---|---|---|
| `backend/app/api/__init__.py` | `include_router(forecast_router, prefix="/forecast")` | Publica `GET /api/forecast/current` y `POST /api/forecast/simulate`. |
| `backend/app/api/forecast.py` | `get_current_forecast` | Reúne glucosa, tratamientos de 12 h, basal de 48 h y ajustes con el reloj del sistema; usuario `admin` sin sesión; reglas por texto de las notas; ML y patrón nocturno después del motor. Autosens se calcula y se descarta. |
| `backend/app/api/forecast.py` | `simulate_forecast` | Simula la propuesta del cliente, completa historial de 6 h, calcula la línea «sin acción» y marca calidad `low` sin eventos. Franjas horarias fijas distintas de `/current`. |
| `backend/app/models/forecast.py` | `ForecastSimulateRequest`, `SimulationParams`, `ForecastEventBolus`, `ForecastEventCarbs`, `ForecastBasalInjection`, `ForecastResponse`, `ForecastSummary` | Contrato y defaults clínicos (DIA 360, absorción 180, pico 75, curva `linear`, objetivo 100). `units` no se lee; `insulin_onset_minutes` no llega al motor. |
| `backend/app/services/forecast_engine.py` | `ForecastEngine.calculate_forecast` | Simulador por pasos: insulina, hidratos, basal y desviación de tendencia; recorte 20–600 mg/dL; no recibe IOB ni COB. |
| `backend/app/services/forecast_engine.py` | `_calculate_momentum` | Regresión de los últimos puntos, hueco máximo 15 min, pendiente ±1,5. |
| `backend/app/services/forecast_engine.py` | `_decide_absorption_profile` | Perfil `fast`/`med`/`slow` por selección manual o umbrales de grasa, proteína y fibra. |
| `backend/app/services/forecast_engine.py` | `_compute_anti_panic_scale` | Amortigua la insulina acumulada (0,35 → 1 con comida; 0,75 → 1 sin ella) con liberación por pendiente y por glucosa prevista. |
| `backend/app/services/forecast_engine.py` | `_get_reference_rate_at` | Referencia basal por horario o media diaria; usa la hora UTC del sistema si falta la hora de inicio. |
| `backend/app/services/forecast_params_resolver.py` | `resolve_warsaw_params` | Umbral 50 kcal y factor 1,0 cuando faltan; discrepa del 0,1 del motor y del modelo. |
| `backend/app/services/math/curves.py` | `InsulinCurves.get_activity`; `InterpolatedCurves.get_activity` | Actividad por minuto; un nombre desconocido cae al triángulo, mientras `get_iob` cae a lineal. |
| `backend/app/services/math/curves.py` | `CarbCurves.biexponential_absorption`, `hovorka_shape`, `get_profile_params`, `get_dynamic_carb_params`, `get_biexponential_params`, `variable_absorption`, `linear_absorption` | Curvas de absorción y sus parámetros literales; dos funciones de parámetros distintas en uso. |
| `backend/app/services/math/basal.py` | `BasalModels.get_activity` | Basal plana para todos los tipos salvo NPH triangular. |
| `backend/app/services/iob.py` | `compute_cob_from_sources`; `compute_cob`; `compute_cob_linear`; `_carbcurves_remaining` | COB lineal a 4 h fijas sobre 6 h de historial, o curva por macros con `COB_MODEL=carbcurves`; en el pronóstico solo alimenta ML y patrón nocturno. |
| `backend/app/services/ml_inference_service.py` | `MLInferenceService.load_models`; `predict` | Residuo CatBoost por horizonte y cuantil, recorte ±100 y 20–400, banda p10–p90 y `confidence_score` provisional. Los modelos no están en el repositorio. |
| `backend/app/core/settings.py` | `MLConfig`; `NightPatternConfig` | Recorte ML, entrenamiento apagado por defecto y parámetros del patrón nocturno. |
| `backend/app/services/night_pattern.py` | `evaluate_pattern_application`; `apply_night_pattern_adjustment`; `trend_slope_from_series`; `sustained_rise_detected` | Desplaza toda la serie con tope ±25 mg/dL bajo condiciones de noche estable. |
| `backend/app/services/ml_training_pipeline.py` | llamada a `ForecastEngine.calculate_forecast` | El pronóstico físico es la línea base del entrenamiento. |
| `backend/app/services/companion_service.py` | `predicted_20m` | Los avisos del Compañero usan una extrapolación lineal propia, no el motor. |
| `backend/app/bot/tools.py` | `simulate_whatif` | `/whatif`: hidratos sin bolos pasados, ratio y sensibilidad de «comida», curva siempre `fiasp`. |
| `backend/app/bot/service.py`; `backend/app/bot/capabilities/registry.py` | `tool_wrapper_whatif`; `ToolDef simulate_whatif` | Exposición del simulador en Telegram y al agente. |
| `backend/app/services/bolus_calc_service.py`; `backend/app/services/bolus_engine.py`; `backend/app/services/basal_engine.py` | ausencia de referencias a `forecast` | El pronóstico no influye en ninguna dosis. |
| `frontend/src/pages/ForecastPage.jsx` | `ForecastPage`, `loadForecast`, `StatTile` | Pantalla de predicción a 5 h, refresco cada 60 s, umbrales visuales 70 y 180. |
| `frontend/src/pages/HomePage.jsx` | carga de `prediction` y `forecastError` | Predicción en Inicio y sus mensajes de error. |
| `frontend/src/components/charts/MainGlucoseChart.jsx` | `MainGlucoseChart` | Banda p10–p90, «Confianza», rótulo «Predicción IA», nota informativa; ancla el minuto 0 en la última lectura dibujada. |
| `frontend/src/hooks/useBolusSimulator.js` | `useBolusSimulator.runSimulation` | Simulación junto al resultado del bolo; glucosa 120 u objetivo si falta. |
| `frontend/src/pages/bolusSimulationUtils.js` | `buildForecastPayload`; `buildHistoryFromSnapshot`; `shouldDegradeSimulation` | Petición del cliente: multiplicador por ratios, basal forzada a 0, degradación si IOB o COB no están disponibles. |
| `frontend/src/components/bolus/ResultView.jsx` | bloque «Pronóstico Metabólico» | Qué ve el usuario antes de confirmar el bolo. |
| `frontend/src/pages/NotificationsPage.jsx`; `frontend/src/components/layout/Header.jsx` | lectura de `forecast_warning` | La alerta de pronóstico se lee, pero ningún código la activa en este SHA. |

Filas añadidas por la
[revisión crítica del 2026-12-03](audit/legacy-forecast-review-2026-12-03-e48c4ab8.md),
con `main` resuelto de nuevo en el mismo SHA:

| Ruta exacta | Símbolo / contrato | Afirmación sustentada |
|---|---|---|
| `backend/app/api/forecast.py` | `split_note_regex` en `get_current_forecast` y en `simulate_forecast`; parámetro `future_insulin_u` | La segunda parte de un bolo dividido se añade desde el texto de la nota, sin caducidad ni comprobación, y otra vez desde `future_insulin_u`; la línea de comparación solo quita la última. |
| `frontend/src/hooks/useBolusCalculator.js` | `treatment.notes += " (Split: … now + … delayed …m)"` | La app escribe la nota que el pronóstico interpreta como segundo bolo. |
| `frontend/src/pages/HomePage.jsx` | `DualBolusPanel.handleAdminister`; envío de `future_insulin_u` | La parte 2 se guarda como tratamiento nuevo («Bolo Dividido (Parte 2)») y, mientras el plan está activo, Inicio la envía además como insulina futura. |
| `backend/app/services/iob.py` | lectura de `notes` solo para «basal» y «lenta» | El IOB mostrado no cuenta la dosis que el pronóstico saca de la nota. |
| `frontend/src/pages/ForecastPage.jsx` | `loadForecast`, rama `bgData.sgv` | La pantalla Predicción envía como `start_bg` una lectura aunque no sea válida para dosis. |
| `backend/app/bot/tools.py` | `simulate_whatif`, `ForecastEvents(boluses=[])` | `/whatif` simula sin ningún bolo anterior. |
| `backend/app/services/math/curves.py` | `CarbCurves.hovorka_shape`, `get_profile_params` | Curva de absorción sin final: fracción absorbida por perfil y ajuste (tabla del §3.2 de la revisión). |

Los casos sintéticos de la revisión salen de
`scripts/legacy-vectors/forecast_review_cases.py` (solo funciones puras del
motor; no se ejecutó ninguna ruta).

Tests presentes y no ejecutados: `backend/tests/test_forecast_anti_panic.py`,
`test_forecast_anti_panic_pr2.py`, `test_forecast_ml.py`,
`test_forecast_ml_fallback.py`, `test_forecast_onset.py`,
`test_forecast_simulate_basal.py`, `test_carb_profile_forecast.py`,
`tests/test_forecast_night_pattern_context.py` y `tests/test_forecast_verify.py`.

## 10. Fuentes del disparo y del aviso de MyFitnessPal — lote 2026-11-29

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0035](adr/0035-mfp-read-on-exit-and-review-notice.md).

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `android-companion/src/main/java/org/bolusai/companion/worker/NutritionActiveSyncService.kt` | `watchMyFitnessPalExit`, `confirmMyFitnessPalClosed`, constantes `USAGE_WATCH_INTERVAL_MS` (2 s), `MYFITNESSPAL_EXIT_CONFIRMATION_CHECKS` (2) × `..._INTERVAL_MS` (2 s), `MYFITNESSPAL_WRITE_DELAY_MS` (2 s), `MYFITNESSPAL_EXIT_COOLDOWN_MS` (30 s), `MYFITNESSPAL_FOLLOW_UP_DELAY_MS` (15 s), `MYFITNESSPAL_PACKAGE` | la salida se detecta sondeando, se confirma 4 s, se esperan 2 s y se ignora a menos de 30 s de la anterior; el paquete es `com.myfitnesspal.android` |
| `android-companion/src/main/java/org/bolusai/companion/usage/ForegroundAppWatcher.kt` | `ForegroundEventInterpreter.observedExitSince`, `UsageStatsManager.queryEvents` | hay salida cuando MyFitnessPal estuvo delante y después pasa otro paquete; se usa «Acceso de uso» |
| `android-companion/src/main/AndroidManifest.xml` | `PACKAGE_USAGE_STATS` | permiso que usa Legacy para la detección |
| `android-companion/src/main/java/org/bolusai/companion/accessibility/MyFitnessPalAssistantService.kt` | `fillSearchField`, `startSearch` | ese servicio de accesibilidad escribe búsquedas en MyFitnessPal; no detecta salidas (Next no lo copia) |
| `scripts/hermes/sync_to_bolus.py` | `dates_to_sync`, `HERMES_MFP_BOLUS_DAYS_BACK` | se lee el día actual por defecto |
| `backend/app/bot/service.py` | botones `im_refresh` («Actualizar MFP») e `im_discard` («Descartar») | el aviso de revisión llega por Telegram con esas acciones |

## 11. Fuentes del historial — lote 2026-12-03

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0036](adr/0036-home-summary-and-dose-history.md).

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `frontend/src/pages/HistoryPage.jsx` | `HistoryPage`, `fetchTreatments`, estado `stats` | el Historial lee los tratamientos del backend y suma insulina, hidratos, proteína, grasa y fibra del periodo |
| `frontend/src/pages/HistoryPage.jsx` | `rangeMode` (`7days`, `custom`), `dateFrom`, `dateTo` | el periodo es de 7 días o a medida |
| `frontend/src/pages/HistoryPage.jsx` | `updateTreatment`, `deleteTreatment`, `addFavorite`, diálogo «Editar Registro» | un registro se puede editar, borrar y guardar como favorito |

## 12. Fuentes del COB — lote 2026-12-03

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0037](adr/0037-meal-log-and-candidate-cob.md).

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/services/iob.py` | `compute_cob_linear` | cada entrada conserva `gramos × (1 − minutos/240)`; `0` desde la duración; hora futura cuenta entera; total no negativo |
| `backend/app/services/iob.py` | `compute_cob_from_sources`, `COB_MODEL` (por defecto `linear`), `duration_hours=4.0` | modelo y duración en uso; fuentes (eventos locales, entradas extra, `treatments` de 6 h); orden por hora; fusión de duplicados; sin entradas no hay total |
| `backend/app/services/iob.py` | `_carbcurves_remaining`, `compute_cob` | variante `carbcurves`, no activa por defecto; portada detrás de un interruptor por el [ADR 0095](adr/0095-carb-absorption-curve-by-meal.md) (§42) |
| `backend/app/api/bolus.py` | `get_iob`, `cob_total = round(total_cob, 0)` | el COB se entrega en gramos enteros y no entra en el cálculo del bolo |
| `frontend/src/pages/HomePage.jsx` | `iobData.cob_total ?? 0`, tesela «COB» | Inicio muestra el COB en gramos enteros |

## 13. Fuentes del bolo dual — lote 2026-12-03

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0038](adr/0038-dual-delivery-and-second-dose-plan.md).

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/services/bolus_engine.py` | `_calculate_core`: `dual_bolus_enabled`, `upfront_u`, `later_u`, `duration_min` | el reparto se decide tras reglas y límites, no cambia el total, 240 min para la parte de Warsaw, recorte del bolo máximo |
| `backend/app/services/bolus_split.py` | `create_plan` (modo `dual`), `round_to_step`, `recalc_second` | reparto por porcentaje redondeado al paso; «recalcular» es un cálculo nuevo que no incluye lo planificado |
| `backend/app/models/bolus_split.py`; `backend/app/models/settings.py` | `DualSplit`, `DualBolusConfig` | campos, valores por defecto y límites (10–90 %, 15–360 min) |
| `backend/app/api/bolus.py` | `/plan`, `/active-plans`, `/recalc-second`, `ActivePlan` | plan activo del servidor y su esquema |
| `frontend/src/lib/api.ts`; `frontend/src/hooks/useBolusCalculator.js` | cálculo con plan dual | la web usa el plan por porcentaje con hidratos y total mayores que cero, y el reparto del motor en otro caso; registra solo la dosis inmediata |
| `frontend/src/modules/core/store.js`; `frontend/src/lib/dualPlan.js` | `getDualPlan`, `getDualPlanTiming`, `buildPersistentDualPlan` | un plan local, caducidad de 6 h, cuenta atrás |
| `frontend/src/pages/HomePage.jsx`; `frontend/src/pages/BolusPage.jsx` | panel de la segunda dosis; auto-activación | poner, cancelar y recalcular; grasa ≥ 15 g o proteína ≥ 20 g |
| `backend/app/bot/proactive.py`; `backend/app/bot/service.py` | `check_active_plans`, `accept_manual`, `accept_dual` | aviso «Es hora de la segunda dosis» y sus botones |
| `backend/app/services/iob.py` | tratamiento con `duration` | la parte pendiente no cuenta en el IOB hasta registrarse |

## 14. Fuentes de la corrección de alimentos importados — lote 2026-12-04

SHA `e48c4ab896751091f323379b17c6211aff793487`. Sustenta el [ADR 0043](adr/0043-edit-foods-of-an-imported-meal.md).

| Ruta | Símbolo / contrato | Afirmación |
|---|---|---|
| `backend/app/bot/service.py` | callbacks `im_edit`, `im_food`, `im_qty`, `im_carbs`, `im_add`, `im_del`, `im_del_yes`; paso de texto `imported_meal_edit` | desde la tarjeta de Telegram se listan los alimentos y se corrige cantidad o HC (0–500 g), se elimina con confirmación o se añade (nombre y HC) |
| `backend/app/services/imported_meal_service.py` | `edit_food`, `add_food`, `delete_food`, `_apply_manual_foods` | el total de HC es la suma de los alimentos; grasa, proteína y fibra de la comida no se recalculan; un alimento añadido lleva `0` en ellas; sin alimentos, `missing_food_items`; `manual_override` deja pendiente una lectura posterior distinta |

## 15. Fuentes de platos y base de alimentos — lote 2026-12-04

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0044](adr/0044-legacy-dishes-and-food-catalog.md).

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/models/user_data.py` | `FavoriteFood` | columnas e identidad uuid de un plato guardado; cantidades del plato entero |
| `frontend/src/lib/foodData.json` | `version`, `source`, `foods[].category/name/ch_per_100g/ig/measure` | catálogo copiado sin cambios (335 alimentos) |
| `frontend/src/pages/FoodDatabasePage.jsx` | búsqueda, `handleAddToCart`, `handleCheckout`, `raciones_calculadas`, `getGIRating`, `toggleFavorite` | búsqueda, redondeo a décimas, total a los hidratos de Bolo, raciones, etiqueta del índice; la estrella con cantidades `0` no se porta |
| Base de datos del NAS (solo lectura) | `favorite_foods` | 23 platos del usuario de la app, traídos una sola vez; md5 canónico del ADR 0044 reproducido en SQL |

## 16. Fuentes de la basal — lote 2026-12-04

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0046](adr/0046-basal-log-and-24h-chart.md).

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `frontend/src/components/charts/BasalGlucoseChart.jsx` | `getGlucoseEntries(288)`, `ReferenceLine` 70 y 160, `rate = dose / 24` | 24 h de glucosa; líneas fijas y «basal estimada» sin procedencia clínica, no copiadas |
| `backend/app/models/basal.py` | `BasalEntry` (`basal_dose`): `dose_u`, `effective_from`, `created_at` | una dosis tiene unidades, día e instante |
| `backend/app/services/basal_repo.py` | `upsert_basal_dose` (`INSERT` sin `ON CONFLICT`), `get_latest_basal_dose` (orden `effective_from DESC, created_at DESC`), `get_dose_history`, `delete_old_data(90)` | varias dosis por día; orden de la última; purga no portada |
| `backend/app/api/basal.py` | `BasalDoseCreate` (`dose_u > 0`, alias `dose_units`), `/dose`, `/entry`, `/latest`, `/history`, `/active`, `DELETE /history/{date}` | validación de la dosis; borrado por día no portado; basal activa sin regla aprobada |
| `backend/app/services/basal_engine.py` | `get_timeline_service` (`d_map[...] += dose_u`) | el historial suma las dosis de un día |
| `frontend/src/pages/BasalPage.jsx` | `BasalEntrySection`, `calculateLateDose`, `BasalAdviceSection`, `BasalImpactSection`, `BasalTimelineSection` | formulario con fecha y hora de ahora; resto de la pantalla fuera de alcance (clínica sin aprobar) |
| `backend/tests/test_basal.py`, `test_basal_entry.py` | `log_dose`, alias, validación, latest vacío, historial | contrato de alta y lectura |
| `backend/app/bot/tools.py`, `bot/proactive.py`, `api/integrations.py::_dexcom_event_from_basal` | registro por el bot, recordatorio, evento `LONG_ACTING` a Dexcom | usos remotos pendientes (LF-026); el evento a Dexcom (LF-031), cubierto por el [ADR 0092](adr/0092-external-writes-nightscout-and-dexcom.md) |

## 17. Fuentes de la estrategia Warsaw — lote 2026-12-04

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0048](adr/0048-warsaw-strategy-in-settings.md).

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/models/bolus_v2.py` | `BolusRequestV2.strategy: Literal["auto", "normal"] = "auto"` | la estrategia es un campo de la petición con `auto` por omisión, no un ajuste |
| `backend/app/services/bolus_engine.py` | `_calculate_core`: `total_kcal >= warsaw_trigger and inp.strategy != "normal"` | `normal` nunca usa el factor dual |
| `frontend/src/lib/onlineBolusPayload.js`; `backend/app/bot/service.py`, `bot/tools.py`, `bot/bolus_snapshot.py`, `api/vision.py`, `services/bolus_split.py` | construcción de la petición y de `BolusRequestV2(...)` | ningún cliente envía `strategy`: bolus_ai calcula siempre en `auto` |

## 18. Fuentes del bolo extendido — lote 2026-12-04

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan que
el bolo extendido no aplica a Next (decisión del propietario del 2026-12-04:
usa plumas; inventario, LF-009).

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/services/bolus_engine.py` | `_calculate_core`, cálculo de `duration_min` | solo hay duración cuando queda parte «después» (`final_later > 0`), es decir, con reparto dual |
| `frontend/src/lib/onlineBolusPayload.js`, `lib/api.ts`, `lib/dualPlan.js` | registro de la dosis y del plan | la web nunca envía `duration` al registrar: la duración solo mueve la cuenta atrás del plan |
| `backend/app/bot/service.py` | `_handle_snapshot_callback`, «Duration Extraction» | con parte «después» registra duración `0`; sin ella, el motor ya da `duration_min = 0` |
| `backend/app/bot/tools.py` | `AddTreatmentRequest.duration`, `add_treatment` | único camino con duración: que el LLM del bot la pase a la herramienta |
| `backend/app/api/bolus.py` | `BolusAcceptRequest.duration` («extended bolus») | la API la admite; ningún cliente de Legacy la rellena |
| `backend/app/services/iob.py` | `compute_iob_from_sources` (troceo si `duration > 10`) | el IOB sabe repartir un extendido, pensado para bombas o tratamientos importados |

## 19. Fuentes de «Impacto cambios» y del check-in de basal — lote 2026-12-04

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0049](adr/0049-basal-wake-check-in-and-change-impact.md); los vectores los
reproduce `scripts/legacy-vectors/capture_basal_change_vectors.py`.

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/services/basal_engine.py` | `evaluate_change_service`: totales por `effective_from`, `abs(t - current_total) > 0.5`, `change_date = dates[0]`, ventanas `[cambio − días, cambio)` y `[cambio, cambio + días)`, `n < 4`, `> 130`, `< 80`, `night_hypos >= 2`, `delta = 0.15`, media `>= 10` | regla candidata y sus literales; el día del cambio es el último con dosis (defecto corregido en Next por decisión del propietario) |
| `backend/app/services/basal_engine.py` | `scan_night_service`: 00:00–06:00, `get_sgv_range(count=288)`, `if e.sgv`, `x < 70`, `no_data`/`no_sgv` | resumen nocturno |
| `backend/app/services/nightscout_client.py` | `get_sgv_range`: `find[date][$gte]` y `$lte` | ambos extremos de la noche incluidos |
| `backend/app/jobs.py`, `core/settings.py` | `run_auto_night_scan` a las 07:00, `autoscan_write_enabled = False` | el escaneo automático no escribe por defecto; Next calcula las noches al evaluar |
| `backend/app/api/basal.py`, `services/basal_repo.py` | `/checkin` (Nightscout o manual, fecha de la lectura), `upsert_daily_checkin` (`ON CONFLICT (user_id, checkin_date) DO UPDATE`), aviso `TARGET = 110`, `THRESHOLD = 20` | un check-in por día, el último cuenta; el aviso queda sin portar |
| `frontend/src/pages/BasalPage.jsx` | `handleCheckinWake` (guarda dosis y check-in), `BasalImpactSection` (7 y 14 días; todo lo que no es mejora o empeoramiento se rotula «INSUFICIENTE») | botones y presentación |
| `backend/app/models/basal.py` | `BasalCheckin`, `BasalNightSummary`, `BasalChangeEvaluation` | campos; la evaluación guardada no tiene lector |
| `backend/app/api/basal.py` | `create_checkin`: `get_latest_sgv()` sin usar `created_at` para elegir la lectura | el check-in toma siempre la última lectura; Next toma la de la hora indicada (ADR 0104, divergencia declarada) |

## 20. Fuentes de los avisos de glucosa — lote 2026-12-04

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan las
reglas candidatas de `CandidateGlucoseAlerts` y sus vectores
(`capture_glucose_alert_vectors.py`; ADR 0053).

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/jobs.py` | `guardian_check`, `CronTrigger` cada 5 min | la evaluación se repite cada 5 minutos |
| `backend/app/bot/service.py` | `run_glucose_monitor_job` | el trabajo llama a `companion_check` |
| `backend/app/bot/proactive.py` | `companion_check` | evalúa, envía un solo episodio por ciclo (`due[0]`), icono por gravedad y botones Entendido, 30 min y Descartar |
| `backend/app/services/companion_service.py` | `evaluate_companion_state` | ventana de 60 min, pendiente de 30 min, predicción a 20 min, umbrales, títulos y textos de cada situación |
| `backend/app/services/companion_service.py` | `_sustained_high_guidance` | consejo de alta mantenida según IOB ≥ 0,5 U y su destino |
| `backend/app/services/companion_service.py` | `_upsert_episode`, `_resolve_absent`, `list_active_episodes` | reapertura, resolución, caducidad, fin del aplazamiento y orden |
| `backend/app/services/companion_service.py` | `episodes_due_for_notification`, `_inside_quiet_hours` | modo, descanso y repeticiones |
| `backend/app/services/companion_service.py` | `act_on_episode`, `get_or_create_preferences` | efecto de los botones (aplazamiento de 30 min) y preferencias por defecto de Legacy (Next no las copia) |

## 21. Fuentes de rotación, recordatorio de basal y suministros — lote 2026-12-04

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan los
[ADR 0050](adr/0050-injection-site-rotation.md),
[ADR 0051](adr/0051-basal-reminder.md) y [ADR 0052](adr/0052-supplies-stock.md);
los vectores de rotación los reproduce
`scripts/legacy-vectors/capture_injection_rotation_vectors.py`.

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/services/injection_sites.py` | `ZONES`, `_calc_next`, `_get_site_from_id` | zonas, puntos, etiquetas y rotación; desconocido propone el primer punto |
| `backend/app/services/async_injection_manager.py`, `api/injection.py` | `injection_states`, `/state`, `/manual`, `/rotate` | un último punto por tipo, sin historial; marca manual del último |
| `frontend/src/components/injection/InjectionSiteSelector.jsx` | `AbdomenImageVisual`, `LegsImageVisual`, colores de último, sugerido y elegido | imágenes, recorte cuadrado y presentación de los puntos |
| `frontend/public/body_abdomen.png`, `body_legs.png` | 682×1024 | imágenes copiadas sin cambios a `res/drawable-nodpi` |
| `frontend/src/hooks/useBolusCalculator.js`, `pages/BasalPage.jsx`, `pages/BodyMapPage.jsx` | guardado del punto si la dosis es mayor que cero; resta de una aguja | punto y aguja con cada dosis; corrección del último |
| `backend/app/bot/service.py`, `bot/tools.py` | rotación al aceptar un bolo y al confirmar una basal | uso del bot cubierto por el punto anotado con la dosis |
| `backend/app/jobs.py`, `bot/proactive.py`, `bot/router.py` | `basal_reminder` (cada 45 min), `BasalReminderConfig`, botones `basal_yes/later/no`, `SILENCE_WINDOWS_MINUTES["basal"] = 180` | recordatorio, posponer 15 min, omitir hoy y repetición cada 3 h; «smart timing» sin portar |
| `backend/app/models/user_data.py`, `api/user_data.py`, `pages/SuppliesPage.jsx`, `NotificationsPage.jsx` | `SupplyItem`, `/user/supplies`, umbrales de página y de notificaciones | inventario por artículo; los umbrales literales no se portan |
| `backend/app/bot/proactive.py` | `check_supplies_status` a las 09:00, silencio de 0,9 días, «Quedan pocas agujas» | aviso de stock bajo como mucho una vez al día |

## 22. Fuentes de «Estado basal», historial, aviso matinal y retraso — lote 2026-12-04

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0054](adr/0054-basal-status-timeline-and-late-dose.md); los vectores los
reproduce `scripts/legacy-vectors/capture_basal_status_vectors.py`.

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/services/basal_engine.py` | `get_timeline_service`: `start_date = today − days`, filas `range(days)`, `d_map[...] += dose_u`, `data_quality` con `len(checkins)`, `len(nights)`, `len(d_map)` | filas del historial; los contadores miran un día más y los días futuros (defecto corregido en Next) |
| `backend/app/services/basal_engine.py` | `get_advice_service`: `n_checks >= 3 and n_nights >= 2`, `>= 1 and >= 1`, `night_hypos >= 2`, `== 1`, `n_checks >= 2`, `avg_wake > 130`, `< 80`, `"Basal OK"`, `round(..., 0)` | regla candidata de «Estado basal»; sin datos dice «Basal OK» (defecto corregido en Next) |
| `backend/app/services/basal_engine.py` | `calculate_late_basal`: `hours_late <= 2.0`, `0.05 * (hours_late - 2.0)`, `min(..., 0.5)`, `round()` | calculadora de retraso del bot, portada |
| `backend/app/bot/service.py` | rama `basal_yes`: `diff = now − hora del recordatorio de hoy`, `if diff > 0`, `hours_late > 1.0` | el retraso se cuenta desde la hora del mismo día; antes de ella vale 0 (Next no calcula) |
| `backend/app/api/basal.py` | `create_checkin`: `list_checkins(days=7)`, `history[:3]`, `TARGET = 110`, `THRESHOLD = 20`, `consecutive_high >= 3`, `signal` | aviso de glucosa matinal elevada; no exige días seguidos ni recientes (defecto corregido en Next) |
| `backend/app/services/basal_repo.py` | `list_checkins`: `ORDER BY checkin_date DESC LIMIT :limit`, sin filtro de fechas; rama en memoria `_mem_checkins` | qué registros ve el aviso; la captura usa la rama en memoria |
| `backend/app/api/basal.py` | `get_active_basal`: `duration = 24.0`, `remaining_pct = max(0, 1 − elapsed_h / duration)`, `dose_u or 0.0` | «Basal activa» lineal de 24 h; no portada |
| `frontend/src/lib/api.ts`, `AUDIT_REPORT_V2.md`, `backend/app/api/ml_features.py`, `services/ml_training_pipeline.py` | `getBasalActive` sin llamadas; la misma cuenta repetida para ML | la «Basal activa» no tiene uso en la interfaz |
| `frontend/src/pages/BasalPage.jsx` | `calculateLateDose`: `diff <= 0.5`, `diff > 12`, `usualDose * ((24 − diff) / 24)`, `Math.round(x * 2) / 2`, iniciales `22:00` y `16`; `applyCalc` | segunda regla de retraso, distinta de la del bot, no portada; «Usar esta dosis» rellena el formulario |
| `frontend/src/pages/BasalPage.jsx` | `BasalAdviceSection` (`getBasalAdvice(3)`, `includes("alza")`), `BasalTimelineSection` (`getBasalTimeline(14)`, columnas Fecha, Basal, Despertar, Noche), `handleCheckinWake` (descarta la respuesta) | 3 y 14 días; presentación; la web no muestra el aviso matinal |

## 23. Fuentes de la siembra de la banda «Glucosa futura» — lote 2026-12-05

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0057](adr/0057-forecast-band-what-usually-happens.md). La lectura fue de la
base de datos de producción (contenedor `bolus_db` del NAS), con la transacción
forzada a solo lectura; solo salieron agregados y ninguno está en el
repositorio.

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| tabla `glucose_readings` | `measured_at` (con zona), `glucose_mgdl`, `validation_status` | lecturas de los casos sembrados: las aceptadas, una por tramo de cinco minutos |
| tabla `treatments` | `created_at` (sin zona, leído como UTC igual que en la medición del 2026-12-03), `insulin`, `carbs` | eventos que fijan el contexto de cada caso: tratamientos con insulina o hidratos mayores que cero |
| `docs/audit/legacy-forecast-review-2026-12-03-e48c4ab8.md` §7.1 y `scripts/shadow/forecast_backtest.sql` | contexto por último evento (15 min, 3 h), `percentile_cont` | contextos y percentiles de la banda; observado, no regla clínica |

## 24. Fuentes de las estadísticas de glucosa (`/stats`) — lote 2026-12-05

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0060](adr/0060-glucose-statistics.md); los vectores los reproduce
`scripts/legacy-vectors/capture_glucose_stats_vectors.py`.

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/bot/service.py` | `tool_wrapper_stats`, `CommandHandler("stats", ...)` | `/stats` sin argumento son 24 h; un argumento no entero vuelve a 24 h; `0` y negativos se aceptan |
| `backend/app/bot/tools.py` | `get_nightscout_stats`: `start = now − range_hours`, `count = range_hours * 12 + 60`, `v < 70`, `v > 250`, `70 <= v <= 180`, `round(tir, 1)`, `round(avg, 0)`, `quality = "empty"` | fórmulas, redondeo y vacío; límites literales sin procedencia (no portados) |
| `backend/app/bot/tools.py` | `NightscoutStats` (`avg_bg`, `tir_pct`, `lows`, `highs`, `min_bg_val`, `max_bg_val`, `sample_size`, `quality`) | cifras que devuelve la herramienta |
| `backend/app/bot/service.py` | `_exec_tool`, rama `get_nightscout_stats`: `Avg: {avg_bg} \| TIR: {tir_pct}%` | la respuesta del bot solo muestra media y tiempo en rango; vacío, `None` |
| `backend/app/bot/capabilities/registry.py`, `bot/tools.py` (declaración de la herramienta), `bot/llm/prompt.py` | descripción «TIR, promedio, alertas», ventana «24/168», `range_hours=9` para la noche | periodos de 24 h y 7 días; la noche es el resumen matutino |
| `backend/app/services/nightscout_client.py` | `get_sgv_range`: `find[date][$gte]`, `$lte`, `count` | ventana inclusiva y límite de entradas (lo más antiguo se pierde si hay más) |

## 25. Fuentes del resumen matutino de la noche (`/morning`) — lote 2026-12-05

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487` (resuelto con
`git ls-remote` el 2026-12-05). Sustentan el
[ADR 0061](adr/0061-morning-summary.md). No hay vectores: el recuento nunca se
ejecuta en Legacy. Los umbrales 70/2 y 250/4 son literales observados de
Legacy: Next no los usa por defecto; los eventos de hipo e hiper se calculan
solo con los pares que declare el usuario.

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/bot/proactive.py` | `morning_summary` (líneas 795–862): `conf_hypo_mgdl = 70`, `conf_hyper_mgdl = 250`, `conf_hyper_min = 20`, `range_hours = 8`, `get_sgv_range(now − 8 h, now)`, `min_bg`, `max_bg`, `last_bg`; la función acaba en `hypo_events = 0` | literales y ventana de Legacy; la función termina sin enviar nada (defecto) |
| `backend/app/bot/proactive.py` | final de `post_meal_feedback` (líneas 959–1043): `min_readings_low = 2`, `max(1, int(conf_hyper_min / 5))`, `v < conf_hypo_mgdl`, `v > conf_hyper_mgdl`, `in_hypo`/`in_hyper`, textos «Hipo detectada (…) a las HH:MM», «Hiper persistente (> 250) a las HH:MM», «Noche tranquila», `router.handle_event("morning_summary")`, `_send` | recuento de eventos y envío, pegados tras el último `store.save_events` de otra función: usan `values_chrono`, que allí no existe |
| `backend/app/bot/llm/router.py` | `handle_event`, rama `morning_summary`: «Resumen Matutino (8h)», «Glucosa actual», «Rango: min - max», «Hipos: N \| Hipers: N», `highlights[:3]`, «... y N más.»; modo `alerts` | forma del mensaje y tope de 3 eventos |
| `backend/app/bot/service.py` | `morning_command` (`/morning`, `/morning alerts`), `CommandHandler("morning", …)` | el caso de uso es a petición; dos modos |
| `backend/app/jobs.py` | `_run_morning` definido (líneas 469–472) y nunca pasado a `schedule_task` | el resumen nunca se programó |
| `backend/app/bot/capabilities/registry.py`, `bot/proactive_rules.py` | `JobDef(id="morning_summary")`, `"morning_summary": 1200` | ejecución manual por `/run` y silencio de 20 h; sin efecto en Next (un aviso al día) |

### Selector de franja del cálculo — 2026-12-05 (`e48c4ab896751091f323379b17c6211aff793487`)

Sustenta el [ADR 0066](adr/0066-bolus-meal-time.md). Lectura en el clon local de solo lectura, sin escrituras.

| Ruta | Símbolo / contrato | Qué afirma |
| --- | --- | --- |
| `frontend/src/pages/BolusPage.jsx` | estado `slot` (líneas 34–40) y `<select value={slot}>` (línea 712) | la franja se preselecciona por la hora (cortes en 6, 12, 16 y 19 h, literales no copiados) y la persona puede cambiarla; se bloquea con una sesión de comida abierta |
| `frontend/src/hooks/useBolusCalculator.js` | `mealSlot: slot` | la franja elegida viaja en la petición de cálculo |
| `backend/app/models/bolus_v2.py` | `meal_slot: Literal["breakfast", "lunch", "dinner", "snack"] = "lunch"` | campo de la petición; el defecto `lunch` no se copia |
| `backend/app/services/bolus_calc_service.py` | `slot_profile = getattr(payload.settings, payload.meal_slot)` | ratio y objetivo salen de la franja declarada, no del reloj del servidor |

## 26. Fuentes de la estimación de hidratos desde una foto — lote 2026-12-05

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0062](adr/0062-meal-photo-estimate-providers.md).

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/services/vision.py` | `PROMPT_SYSTEM`, líneas 27-33 (marcador fiducial: pluma roja estilo NovoPen Echo Plus, «exactly 16.5 cm (165 mm)», entera y en el mismo plano, baja confianza, no suponer peso) | instrucción de la pluma copiada literalmente en `EstimatePrompt.PEN_REFERENCE`; 16,5 cm es literal de Legacy |
| `backend/app/services/vision.py` | `PROMPT_SYSTEM`, líneas 20-25, 35-36 y esquema (`carbs_range_g`, `fat_score`, `slow_absorption_score`, `needs_user_input`); «Be conservative» (línea 53) | lo que Next no copia (Warsaw, densidad de dulces, intervalos) y la frase que sí |
| `backend/app/services/vision.py` | `_build_user_prompt`, línea 259 («a fully visible 16.5 cm red insulin pen») | texto de usuario del prompt común |
| `backend/app/services/vision.py` | `_safe_json_load`, `_parse_estimation_data`, `_estimate_with_openai` (`json_object`, `temperature 0`, `gpt-4o`) | lectura tolerante y referencia normalizada en Legacy; Next es estricto |
| `backend/app/models/vision.py` | `FoodItemEstimate.fat_g/protein_g/fiber_g = 0.0`; `VisionEstimateResponse.reference_type` `scale\|insulin_pen\|plate\|none` | ausente es cero en Legacy (divergencia); los cuatro tipos de referencia |
| `backend/app/api/vision.py` | `estimate_from_image`: 501 sin clave, 413, 415 (jpeg/png/webp), `calculate_bolus_v2` | la web calcula el bolo con la estimación; Next no |
| `backend/app/bot/ai.py`, `backend/app/bot/service.py` | `analyze_image` (dos esquemas en una petición, Gemini, 25 s); `handle_photo` (línea 1785: `alimentos`, `total_carbs` por defecto 0, texto crudo, «Calcular para Xg») | el bot ignora la pluma y ofrece calcular (divergencias bot/web) |
| `frontend/src/pages/ScanPage.jsx` | líneas 100-118, `visionReference = reference_type` | la web enseña la referencia junto al plato |
| historia de `backend/app/services/vision.py` | `aa506a7` (2026-08-07), `e8da41a`, `7c11f29` (2026-11-03) | origen de la pluma y del objeto `reference`; dulces; paso a Gemini |

## 27. Fuentes de las fórmulas candidatas de «Glucosa futura» — lote 2026-12-05

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0063](adr/0063-forecast-formula-candidates.md). No se leyó la base de
datos de producción.

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/services/forecast_engine.py` | `ForecastEngine.calculate_forecast`, términos de insulina e hidratos | núcleo de los candidatos: glucosa menos sensibilidad por insulina que actúa, más sensibilidad entre ratio por hidratos absorbidos; observado, no aprobado. El resto del simulador no se porta |
| `docs/audit/legacy-forecast-review-2026-12-03-e48c4ab8.md` §7.2 y §7.3 | «núcleo lineal 4 h», corte de 70 mg/dL | qué se mide y el corte de las hipos anunciadas del banco; corte de medida, no regla clínica |

## 28. Fuentes de «Comprobar ISF» — lote 2026-12-05

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0059](adr/0059-isf-check.md); los vectores los reproduce
`scripts/legacy-vectors/capture_isf_check_vectors.py`.

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `frontend/src/pages/MenuPage.jsx`, `frontend/src/components/settings/IsfAnalyzer.jsx` | entrada «Comprobar ISF» → `#/settings`; selector 7, 14 y 30 días; tarjetas por franja; «Últimos análisis» | entrada, ventanas ofrecidas y presentación |
| `backend/app/api/isf.py` | `GET /isf/analysis` (`days` de 7 a 90, 14 por defecto), lectura de las 5 últimas `isf_runs` | contrato y límite del historial |
| `backend/app/services/isf_analysis_service.py` | `IsfAnalysisService.run_analysis`: `cutoff_time = now - 4h`, `insulin < 0.5`, `carbs > 0`, palabras de `context_interference`, solape (`insulin > 0.1`, hidratos 3 h antes), `iob_curr > 0.5`, `window_minutes=10`, `bg_start < 120`, `CGM_GAP_MINUTES = 25`, `MAX_SLOPE_MGDL_PER_MIN = 5`, `sgv < 70`, `isf_obs > 200`, franjas 00–06/06–12/12–18/18–24, `count >= 5`, `0.15`, `0.30`, pasos `1.05`/`1.10`/`0.95`/`0.90`, `RECENT_HYPO_HOURS = 12`, confianza `>= 10` | regla candidata y sus literales |
| `backend/app/services/isf_analysis_service.py` | rellenos del perfil: DIA 4, curva `walsh`, pico 75, ISF 30, zona `Europe/Madrid`; ISF de la cena para 00–06 | valores de relleno que Next no porta |
| `backend/app/models/isf.py`, `backend/app/models/isf_run.py` | `IsfAnalysisResponse`, `IsfBucketStat`, `IsfEvent`; tabla `isf_runs` (días, eventos limpios, recomendación, diferencia) | campos del resultado y de cada ejecución guardada |
| `backend/tests/test_isf_analysis_service.py` | casos del servicio | evidencia de lo que existe, no aprobación |
| `backend/app/bot/proactive.py` (`isf_check` diario), `backend/app/services/suggestion_engine.py` | `generate_isf_suggestions`, botones de aceptar | otra capacidad (sugerencias de ISF), no portada |

## 29. Fuentes de la cobertura de la comida y de la cantidad puesta — lote 2026-12-05

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0064](adr/0064-meal-coverage-and-entered-dose.md); los vectores los
reproduce `scripts/legacy-vectors/capture_meal_coverage_vectors.py`.

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/services/meal_coverage_service.py` | `calculate_incremental_nutrition`, `normalize_nutrition`, `NUTRIENTS` | nuevos = `max(0, actual − cubierto)` y reducción por hidratos, grasa, proteína y fibra, a décimas `HALF_UP`; nunca negativos |
| `backend/app/services/meal_coverage_service.py` | `covered_after_confirmation`: `tolerance = max(0.001, round_step_u / 2)`, comida antes que corrección, `Decimal(str(fraction))` | cuánto avanza la cobertura una dosis completa o menor; la corrección no cubre comida |
| `backend/app/services/meal_coverage_service.py` | `reserve_confirmation`, `finalize_confirmation`, `release_confirmation` | reserva de 10 minutos entre clientes; en Next, comprobación al confirmar |
| `backend/app/models/meal_coverage.py` | una fila por comida con lo cubierto | una identidad y una cobertura por comida; Next la deriva del registro de dosis |
| `backend/app/bot/service.py` | callbacks `edit_dose\|<u>\|<id>` y `accept_manual\|<u>\|<id>` | «✏️ Cantidad»: la cantidad tecleada solo se rechaza si es negativa; sin máximo |

## 30. Fuentes de la espera previa al comer — lote 2026-12-05

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0069](adr/0069-pre-bolus-wait-notice.md); los vectores los reproduce
`scripts/legacy-vectors/capture_pre_bolus_vectors.py`.

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/bot/service.py` | `on_new_meal_received`, bloque de `wait_message`: `bg_age > 20`, `bg_val < 90`, tendencias `DoubleDown`/`SingleDown`/`FortyFiveDown`/`down`/`falling`, `rec_u <= 0` | orden y casos del aviso del bot; literales sin procedencia (no portados) |
| `backend/app/bot/service.py` | `_resolve_bolus_delivery` | dosis inmediata: total, o la parte de ahora de un bolo dividido |
| `backend/app/models/settings.py` | `InsulinSettings.pre_bolus_min = 15` | minutos de espera del usuario; el default no se porta |
| `backend/app/api/integrations.py` | `_nightscout_direction`, `DEXCOM_TO_NIGHTSCOUT_TREND` | normalización de la tendencia del G7 que recibe el bot |
| `frontend/src/components/bolus/PreBolusTimer.jsx`, `ResultView.jsx` | `pre_bolus_min > 0` → «Espera {min} min» | variante web incondicional (no portada) |
| `frontend/src/pages/SettingsPage.jsx` | 5 min para Fiasp, 15 para el resto al elegir insulina | sugerencias de la web; no portadas |

## 31. Fuentes de la báscula Prozis — lote 2026-12-05

SHA de `bolus_ai/main` resuelto antes de leer: `e48c4ab896751091f323379b17c6211aff793487`. Sustenta el ADR 0075.

| Ruta | Símbolo o contrato | Afirmación que sustenta |
|---|---|---|
| `android-companion/src/main/java/org/bolusai/companion/scale/ProzisScaleManager.kt` | `connect`, `markReady`, `handlePayload`, constantes | Búsqueda por nombre `PROZIS`, 15 s, servicio Nordic UART, órdenes `st` y `gwc`, tara al conectar, peso estable (más de 5 pesos en 1 s, 3 g). |
| `android-companion/src/main/java/org/bolusai/companion/scale/ScalePayloadParser.kt` | `parse` | Dos últimos bytes, entero con signo big-endian, 0 a 2000 g, mínimo 4 bytes. |
| `android-companion/src/test/java/org/bolusai/companion/scale/ScalePayloadParserTest.kt` | tres casos | Vectores de `ProzisScaleTest`; uno capturado de la báscula real. |
| `frontend/src/lib/bleScale.js` | `connectScale`, `handleNotifications` | Mismo protocolo en la web; lee el segundo byte como batería (no portado). |
| `frontend/src/components/scale/ScaleSection.jsx` | `handleUseWeight`, botones | «Conectar», «Tarar», «Usar Peso» (gramos a hidratos de Bolo; apagado sin conexión o con 0). |
| `frontend/src/pages/ScalePage.jsx`, `ScanPage.jsx` | `ScalePage`, `CameraSection` | Pantalla propia y báscula dentro de Escanear; el peso neto va con la foto (`plate_weight_grams`). |
| `backend/app/services/vision.py` | `_build_user_prompt` (269-285), `estimate_meal_from_image` (146-147) | Frases del peso en la petición y referencia «báscula» con confianza alta. |
| `backend/app/services/vision.py` | `_build_user_prompt` (287-288, `image_description`); `PROMPT_SYSTEM` línea 25 (densidad de proteína) | comentario de la foto con «Use this to identify the item accurately.» y línea de proteína del prompt v3 (ADR 0094, `e48c4ab8`) |

## 32. Fuentes de Autosens y del ISF dinámico — lote 2026-12-05

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`; el núcleo del
bolo en `bcac891d85e6fb3e84398c118061e6aeae3f73f1` (`bolus_engine.py` idéntico).
Sustentan el [ADR 0071](adr/0071-autosens-and-dynamic-isf-rules.md); los
vectores los reproducen `capture_activity_curve_vectors.py`,
`capture_autosens_vectors.py`, `capture_dynamic_isf_vectors.py`,
`capture_hybrid_autosens_vectors.py`, `capture_autosens_advisor_vectors.py` y
`capture_autosens_bolus_vectors.py`.

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/services/math/curves.py` | `InsulinCurves.get_activity` (walsh exponencial, `else` bilineal, tablas `fiasp`/`novorapid`), `CarbCurves.variable_absorption` (pico 60) | curvas de actividad y de absorción; `linear` es bilineal en la actividad |
| `backend/app/services/autosens_service.py` | `AutosensService.calculate_autosens`: ventanas 24 h + 15 min y 8 h, pares 200–400 s, `recent_hypos`, exclusión 600 min (alcohol, sick, enfermedad), medianas 8/24 h, `1 + 0.05 · mediana`, motivos | regla del Autosens local y sus literales |
| `backend/app/services/dynamic_isf_service.py` | `calculate_dynamic_ratio`, `_get_real_basal_doses`: 7 días, basal real/horario/45 % del TDD, 0,6/0,4, base < 5 U, ±30 % | regla del ISF dinámico; días por 24 h frente a basal por fecha |
| `backend/app/services/autosens_hybrid.py` | `combine_hybrid_autosens`, `BLOCKING_AUTOSENS_FLAGS = {"recent_hypos"}`, `ValueError` con límites inválidos | combinación, bloqueo por hipo y `local_error` |
| `backend/app/services/bolus_calc_service.py` | bloque Autosens de `calculate_bolus_stateless_service` (~307-377): sufijo `[TDD: Recent=…U, Base=…U, Basal src=…]`, `except` → `Error (usando 1.0)` | motivo y error del híbrido en el bolo |
| `backend/app/services/bolus_engine.py` | `_calculate_core` 148-167: `cr / ratio`, `isf / ratio`, línea y «(Base …)» si `abs(ratio − 1) > 0.01`, rellenos 10,0 g/U y 30,0 mg/dL/U | aplicación en el bolo; los rellenos no se portan |
| `backend/app/api/bolus.py` | `check_autosens_advisor` (anidada, `asyncio.create_task`): Autosens local, ruido 0,95–1,05, `getattr(us.cf, slot, 30.0)`, `round(isf / ratio, 1)`, cambio < 0,5, `ParameterSuggestion` | asesor; el relleno 30,0 no se porta |
| `backend/app/models/settings.py` | `AutosensConfig` (`enabled = False`, 0,7, 1,2, 12, 12, 10), `absorption` (`MealDuration`) | ajustes y valores que propone el ADR 0072 |
| `backend/app/bot/proactive.py` | `check_isf_suggestions` (línea 1314) sin llamador | hecho de auditoría: código muerto |
| `backend/app/api/autosens.py`, `frontend/src/lib/api.ts` | `GET /autosens/runs` sin llamador; solo `/autosens/calculate` | hecho de auditoría |
| `frontend/src/components/bolus/ResultView.jsx` | línea 57 busca «Autosens (Consejo)», que el backend no escribe | hecho de auditoría |
| `backend/app/api/forecast.py` | ~583-609: Autosens local propio que divide ICR e ISF | el pronóstico no usa el híbrido (ADR 0074) |

## 33. Fuentes del disparo del asesor y de la integración en el bolo — lote 2026-12-05

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0074](adr/0074-autosens-in-the-app.md), «Auditoría de Legacy» 1, 4 y 5.

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/api/bolus.py` | `save_treatment` (`POST /api/bolus/treatments`), `check_autosens_advisor` anidada (líneas 181, 291), `match_key = autosens_{slot}_{utcnow().date()}` sin uso (341), `asyncio.create_task` (393) | el asesor corre al guardar un tratamiento, no al calcular; sale con Autosens desactivado |
| `frontend/src/hooks/useBolusCalculator.js` | línea 339: guardar el bolo calculado llama a `save_treatment` | primer disparo del asesor |
| `frontend/src/pages/HomePage.jsx` | línea 496: segunda parte de un bolo dividido | segundo disparo del asesor |
| `backend/app/services/bolus_calc_service.py` | `should_run_autosens` (línea 310), `enable_autosens` de la petición (~200) | Autosens solo con `autosens.enabled`; el forzado por petición sin uso real |
| `frontend/src/pages/BolusPage.jsx` | `onApplyAutosens` (1019-1022) | único emisor de `enable_autosens`, alcanzable solo desde la sugerencia muerta de `ResultView.jsx` |
| `backend/app/services/dynamic_isf_service.py` | `_get_real_basal_doses`: última fila por `effective_from`, días por `date.today()` | basal real del TDD; Next la lee del registro de basal (excepción al ADR 0046) |

## 34. Fuentes de la presentación y la consulta de Autosens — lote 2026-12-05

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0074](adr/0074-autosens-in-the-app.md), «Auditoría de Legacy» 2 y 3.

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/services/bolus_engine.py` | línea 154: «Autosens: Ajustando ratios por X.XXx (motivo)» y «(Base …)» si `abs(ratio − 1) > 0.01` | línea del bolo; Next la muestra siempre, con la causa si es ×1 |
| `frontend/src/components/bolus/ResultView.jsx` | línea 350: muestra las líneas de `explain` que contienen «Autosens» | presentación del ajuste bajo el resultado |
| `frontend/src/pages/SettingsPage.jsx` | ~1165-1182: «Consultar Estado Actual (Live)», «Ratio Actual: X.XXx», solo con Autosens activado | consulta manual; Next la sustituye por la tarjeta de Análisis |
| `frontend/src/pages/StatusPage.jsx` | ~73-90: tarjeta «Autosens (Sensibilidad)» | consulta en el estado; Next no añade línea a «Estado» |
| `backend/app/api/autosens.py` | `GET /autosens/calculate` (línea 32): Autosens **local**, no el híbrido | Next muestra híbrido, local y TDD |

## 35. Fuentes de los ajustes de Autosens y de las sugerencias de ISF — lote 2026-12-05

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan el
[ADR 0072](adr/0072-profile-schema-9-autosens-settings.md) y el
[ADR 0073](adr/0073-isf-suggestions.md); los vectores de las sugerencias los
reproduce `scripts/legacy-vectors/capture_isf_suggestion_vectors.py`.

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/models/settings.py` | `UserSettings.tdd_u` (`Optional[float]`, `ge=1.0`, sin valor) | `tdd_typical` del esquema 9; nunca se propone un valor |
| `backend/app/models/settings.py` | `MealDuration.lunch = 180`, leído como `settings.absorption.lunch` en `autosens_service.py` | `carb_absorption`; 180 min es valor de partida del formulario, en uso y confirmado por el propietario |
| `backend/app/services/autosens_hybrid.py` | `min_ratio <= 0 or max_ratio <= 0 or min_ratio > max_ratio` es inválido | regla de coherencia al guardar en Ajustes → Cálculo |
| `backend/app/services/dynamic_isf_service.py` | `baseline_tdd = settings.tdd_u`; ausente o `<= 0`, `week_tdd_avg` | significado de la dosis diaria en blanco |
| `frontend/src/pages/SettingsPage.jsx` | ~680-735 (`defaults.autosens`: 0,7 y 1,2) y ~1125-1185 (casilla, ratios y texto de los límites) | tarjeta «Autosens» de Ajustes y sus valores de partida |
| `backend/app/services/suggestion_engine.py` | `generate_isf_suggestions`: `strong_drop`/`weak_drop` con confianza `high`, cambio trivial `< 1.0` antes de mirar la pendiente, textos y evidencia | `IsfSuggestions.propose` y sus 21 vectores |
| `backend/app/services/suggestion_engine.py` | `generate_isf_suggestions` lee `item.bucket_name`; el campo de `IsfBucketStat` es `bucket` y el `AttributeError` se captura dentro | en este SHA `bolus_ai` no guarda ninguna sugerencia de ISF del análisis; Next implementa la regla prevista (discrepancia conocida) |
| `backend/app/services/suggestion_engine.py` | `generate_suggestions_service`, llamado por `api/suggestions.py` (`/suggestions/generate`), `bot/tools.py` y `bot/proactive.py` | la generación es a demanda |
| `backend/app/models/suggestion.py` | índice `uq_pending_suggestion`: una pendiente por usuario, franja y parámetro | una sola sugerencia pendiente por tramo |
| `backend/app/bot/service.py` | `send_autosens_alert`: texto, «✅ Aceptar (valor)» y «❌ Descartar» | aviso local con las dos acciones |
| `backend/app/bot/service.py` | `autosens_confirm\|…` escribe `cf[slot]` y marca aceptada; `autosens_cancel\|…` marca rechazada sin `resolved_at` | aceptar escribe el ISF del tramo en los ajustes locales; descartar no escribe |
| `backend/app/bot/proactive.py` | `check_isf_suggestions` (línea 1314) no tiene ningún llamador | Next no añade tarea diaria |

## 36. Fuentes de la medición de candidatos de «Glucosa futura» — lote 2026-12-05

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan la
[medición del 2026-12-05](audit/legacy-forecast-candidates-2026-12-05-e48c4ab8.md).
La lectura fue de la base de datos de producción (contenedor `bolus_db` del
NAS), con la transacción forzada a solo lectura; solo salieron agregados y
ninguno de los momentos ni de los coeficientes está en el repositorio.

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| tabla `glucose_readings` | `measured_at` (con zona), `glucose_mgdl`, `validation_status` | puntos de la medición: lecturas aceptadas, una por tramo de cinco minutos |
| tabla `treatments` | `created_at` (sin zona, leído como UTC), `insulin`, `carbs`; `event_type` solo para comprobar que no hay dosis de basal en la tabla | eventos conocidos en cada punto y contexto del punto |
| tabla `ml_training_data_v2` | `feature_time` (sin zona, UTC), `active_params` (`isf`, `icr`, `dia_hours`) | sensibilidad y ratio de cada momento para la fórmula corregida (desde el 2026-11-14); duración de la insulina de los últimos ajustes, usada dentro de la base sin sacarla |
| `backend/app/services/math/curves.py` | tabla de actividad «Fiasp» (0–300 min) | reparto en el tiempo de la insulina, estirado a la duración de los ajustes como en `scripts/shadow/forecast_backtest.sql`; observado, no aprobado |
| `docs/audit/legacy-forecast-review-2026-12-03-e48c4ab8.md` §7.1 y §7.3 | contextos por último evento, hidratos lineales a 4 h, corte de 70 mg/dL | mismos contextos, misma absorción y mismo corte de medida que la medición anterior |

## 37. Fuente del formulario de basal en blanco — lote 2026-12-06

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustenta el
[ADR 0077](adr/0077-site-by-total-basal-prefill-press-feedback.md).

| Fuente | Símbolo o contrato | Afirmación que sustenta |
|---|---|---|
| `frontend/src/pages/BasalPage.jsx` | `BasalEntrySection`: `const [dose, setDose] = useState('')`, `setDose('')` tras guardar, `setDose(String(calcResult.u))` desde el cálculo de dosis tardía | en `bolus_ai` la dosis de basal empieza en blanco y solo la rellena el cálculo de dosis tardía; Next la rellena con la última dosis del registro por decisión del propietario |

## 38. Fuente del bolo dual automático por grasa y proteína — lote 2026-12-06

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustenta el
[ADR 0089](adr/0089-auto-dual-by-fat-and-protein-thresholds.md).

| Fuente | Símbolo o contrato | Afirmación que sustenta |
|---|---|---|
| `frontend/src/pages/BolusPage.jsx` | efecto de las líneas 252–275, `hasMacroTrigger` (línea 261): `(macroHints.fat \|\| 0) >= 15 \|\| (macroHints.protein \|\| 0) >= 20`, `autoDualApplied` | la web marca el dual una vez con grasa ≥ 15 g o proteína ≥ 20 g, salvo en solo corrección o sin hidratos, y respeta que la persona lo desmarque; Next toma 15 y 20 solo como propuesta del formulario, no como valor del código; no se portan los disparos por la pista de aprendizaje ni por el escáner |

## 39. Valores poco plausibles e IOB manual — lote 2026-12-06

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487` (resuelto con
`git ls-remote` el 2026-12-06). Sustenta el
[ADR 0088](adr/0088-implausible-values-confirmation-and-fallback-iob.md).

| Fuente | Símbolo o contrato | Afirmación que sustenta |
|---|---|---|
| `backend/app/bot/llm/prompt.py:83-86` | regla 10 del prompt del bot: «Si el cálculo sugiere >12U en un solo bolo, advierte: "Esta dosis es alta. ¿Confirmas los carbohidratos?"»; «>20U» y glucosa <50 / >350 mg/dL tienen otros avisos | la cifra de 12 U (estrictamente por encima) con la que Next pregunta por la dosis; los demás avisos no forman parte de la decisión |
| `backend/app/services/bolus_calc_service.py:399-455` | `IOB_UNAVAILABLE_CONFIRM_REQUIRED`, `IOB_STALE_CONFIRM_REQUIRED`; `manual_iob_u` solo con `iob_info.status` `unavailable` o `stale`, marcado `IOB_MANUAL_OVERRIDE`; sin él, `IOB_UNCERTAIN` («no asumir 0.0») | el IOB escrito solo como respaldo del calculado, marcado, y nunca 0 supuesto |

## 40. Escritura externa en Nightscout y en Dexcom — lote 2026-12-06

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487` (clon local
separado, sin ejecutar nada ni escribir en Legacy). Sustenta el
[ADR 0092](adr/0092-external-writes-nightscout-and-dexcom.md) (LF-023, LF-031).

| Fuente | Símbolo o contrato | Afirmación que sustenta |
|---|---|---|
| `android-companion/src/main/java/org/bolusai/companion/dexcom/DexcomEventWriter.kt` | intent explícito `setClassName("com.dexcom.g7", "com.bolusai.EventInjectorReceiver")`; acciones `com.bolusai.ADD_INSULIN_EVENT`, `ADD_MEAL_EVENT`; extras `insulinType` (String), `insulinUnits` (Double), `carbs` (Int), `timestamp` (Long), `glucose` (Double, 1–400); `queryBroadcastReceivers(…, MATCH_DEFAULT_ONLY)`; glucosa a 15 min o menos; 48 h | el contrato de las anotaciones en Dexcom; Next deduplica por anotación, no por gramos en 45 min |
| `android-companion/src/main/AndroidManifest.xml` | `<queries>` con `com.dexcom.g7` | la visibilidad del receptor; Next ya la tiene con `QUERY_ALL_PACKAGES` |
| `backend/app/api/integrations.py::_dexcom_event_from_basal`, `::mobile_bolus_events` | evento `LONG_ACTING` de cada dosis de basal | la basal también se anota en Dexcom; nunca va a Nightscout |
| `backend/app/services/nightscout_client.py` | `upload_treatments` (lista, `enteredBy` por defecto `BolusAI`), `delete_treatment`, `update_treatment`, `upload_sgv` (`device` «Dexcom G7 via Bolus AI», comprobación previa del intervalo), `get_status`; cabecera `API-SECRET` con SHA-1 | el contrato de Nightscout; Next corrige borrando y reenviando y firma `BolusAI-Next` |
| `backend/app/services/treatment_logger.py::log_treatment`, `backend/app/api/nightscout.py` (`update_treatment`, `delete_treatment`) | `Meal Bolus` / `Correction Bolus`, nota de la segunda parte del dual, borrado por `_id` | forma de cada tratamiento y del borrado |
| `backend/app/api/integrations.py` (subida de la glucosa del compañero, línea 1000), `backend/app/services/glucose_sync_service.py` | `upload_sgv` con la dirección de la flecha | la glucosa de Dexcom va a `/api/v1/entries`; Next omite la dirección desconocida |

## 41. Fuentes de la medición de la respuesta a las comidas — lote 2026-12-07

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Sustentan la
[medición del 2026-12-07](audit/legacy-meal-response-2026-12-07-e48c4ab8.md),
que aplica el [ADR 0093](adr/0093-meal-path-on-the-trend-line.md).
La lectura fue de la base de datos de producción (contenedor `bolus_db` del
NAS, arrancado solo y vuelto a parar con autorización del propietario), con la
transacción forzada a solo lectura; solo salieron agregados.

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| tabla `treatments` | `created_at` (sin zona, leído como UTC), `insulin`, `carbs`, `fat`, `protein`, `event_type` | comidas, su aislamiento y su grasa y proteína |
| `treatments.calculation_trace` | `applied_ratios.cr_g_per_u`, `.effective_isf_mgdl_per_u`, `.target_mgdl`; `context.iob` | ratio, sensibilidad, objetivo e IOB que Legacy usó en cada cálculo; usados dentro de la base, sin sacarlos |
| tabla `glucose_readings` | `measured_at` (con zona), `glucose_mgdl`, `validation_status` | glucosa en la comida y 4 h después: lecturas aceptadas, una por tramo de cinco minutos |

## 42. Fuentes de la curva de absorción del COB — lote 2026-12-07

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487` (resuelto con
`git ls-remote` el 2026-12-07). Sustentan el
[ADR 0095](adr/0095-carb-absorption-curve-by-meal.md) y los vectores de
`capture_cob_curve_vectors.py`.

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/services/iob.py` | `_carbcurves_remaining` | gramos que quedan: integración por pasos de 5 min hasta `max(120, min(360, 3·t_max_l))`, normalizada por el área total; fibra, grasa y proteína ausentes valen `0` |
| `backend/app/services/iob.py` | `compute_cob_from_sources`, `COB_MODEL`, `missing_macros`, `COB_DEFAULT_DURATION_USED` | con `carbcurves`, si alguna comida no trae ninguno de los tres nutrientes, todo el COB pasa al lineal de 4 h |
| `backend/app/services/math/curves.py` | `CarbCurves.get_biexponential_params`, `biexponential_absorption`, `hovorka_shape` | base `f` 0,7, picos 40 y 90 min; fibra desde 5 g resta `fibra/hidratos`; `grasa + 0,5·proteína` por encima de 10 resta `u/100` y suma `1,5·u` min; límites 0,2–0,9 y 60–240 min |
| `backend/app/services/forecast_engine.py` | `_decide_absorption_profile` con `CarbCurves.get_dynamic_carb_params` | variante del pronóstico (perfiles rápido, medio y lento; cola sin final), distinta de la anterior; no portada |

## 43. Curva Walsh de Legacy frente al modelo publicado — lote 2026-12-07

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487` (resuelto con
`git ls-remote` el 2026-12-07; `curves.py` igual que en `bcac891`). Sustenta la
divergencia declarada del
[ADR 0097](adr/0097-walsh-curve-published-exponential-model.md).

| Fuente | Símbolo o contrato | Afirmación que sustenta |
| --- | --- | --- |
| `backend/app/services/math/curves.py` | `InsulinCurves._walsh_tau`, `_walsh_F`, `exponential_iob` | la insulina restante de `walsh` es `(F(D) − F(t))/(F(D) − F(0))` con `F(t) = τ·e^(−t/τ)·(τ/D − 1 + t/D)`, la integral de `(1 − t/D)·e^(−t/τ)`: sin el factor `t` del modelo publicado |
| `backend/app/services/math/curves.py` | `InsulinCurves.exponential_activity` | la actividad es `(1 − t/D)·e^(−t/τ)` normalizada, máxima en `t = 0`; el pico solo entra en `τ` |
