# Inventario funcional de Bolus AI Legacy

## Snapshot y límites

- Repositorio: `https://github.com/DanielGTdiabetes/bolus_ai`
- Rama resuelta: `main`
- SHA fijado: `3182dac25f7ecc60a5da4d6ec61d08b60f7f3834`
- Commit: `2026-08-30T09:46:57+02:00 — Refresh Render frontend artifacts`
- Fecha de auditoría: 2026-08-30
- Clasificación: comportamiento/superficie **observada**, no regla clínica aprobada

La inspección se hizo en una copia temporal detached con el push de `origin`
configurado como `DISABLED`. No se ejecutaron aplicaciones, migraciones, tests,
webhooks, clientes, escrituras ni tratamientos de Legacy.

## Método y cobertura

Se enumeraron archivos con `rg --files`, routers con `include_router` y
decoradores HTTP, páginas frontend, componentes declarados en el manifest
Android y suites de tests. Resultado reproducible del SHA fijado:

| Superficie | Conteo observado |
|---|---:|
| Decoradores de ruta backend | 123 |
| Archivos API con rutas | 30 |
| Servicios backend (sin `__init__.py`) | 53 |
| Páginas frontend JSX | 22 |
| Fuentes Kotlin Android | 55 |
| Tests backend | 96 |
| Tests Android | 19 |
| Tests frontend | 15 |

Los conteos impiden confundir una lista manual corta con cobertura completa, pero
no prueban que cada ruta esté activa, accesible o utilizada. La siguiente pasada
debe seguir callers, flags, jobs y navegación para cada capacidad.

## Matriz de capacidades

`Estado Next` distingue inventario de implementación. Ninguna fila está marcada
como migrada, aprobada o segura de retirar en este lote.

| ID | Capacidad observable | Evidencia primaria en Legacy | Dependencias/efectos que deben auditarse | Dirección Next | Estado Next |
|---|---|---|---|---|---|
| LF-001 | Sesión, login, refresh, logout, perfil y contraseña | `backend/app/api/auth.py`; páginas `LoginPage`, `ProfilePage`, `ChangePasswordPage` | tokens, usuario local/remoto, expiración y recuperación | definir identidad local y acceso opcional a servicios | inventariada; decisión pendiente |
| LF-002 | Perfil/configuración clínica e importación | `api/settings.py`, `models/settings.py`, `services/settings_service.py`, `SettingsPage.jsx` | precedencia, defaults, unidades, horarios, secretos y versiones | perfil local versionado, sin defaults | inventariada; auditoría clínica P0 |
| LF-003 | Glucosa actual, historial y estado de fuentes | `api/glucose.py`, `glucose_source_service.py`, `glucose_ingest_service.py` | origen, frescura, timestamps, selección y caché | dominio local con estados explícitos | inventariada; auditoría P0 |
| LF-004 | Dexcom Share/cloud y prueba de conexión | `api/routes/dexcom.py`, `dexcom_client.py` | credenciales, red, zona temporal y fallos | integración opcional, fuera del camino crítico | inventariada; paridad pendiente |
| LF-005 | Recepción local Dexcom G7 y cola Android | `GlucoseReceiver.kt`, `GlucoseReading.kt`, `GlucoseQueueRepository.kt`, manifest | permiso, package/origen, duplicados, reinicio y caducidad | migrar conocimiento al adaptador Android local | inventariada; hito P0 |
| LF-006 | Cálculo de bolo backend | `api/bolus.py`, `bolus_calc_service.py`, `bolus_engine.py`, DTOs/modelos | CR, ISF, target, IOB, fibra, Warsaw, ejercicio, límites y redondeo | reimplementar solo reglas aprobadas en motor común | inventariada; no aprobada |
| LF-007 | Cálculo offline Android Companion | `BolusCalculator.kt`, `BolusProfile.kt`, `BolusProfileRepository.kt` | fallbacks de slot/perfil y divergencia frente a backend | sustituir por el motor común tras paridad | inventariada; fallbacks bloqueados |
| LF-008 | Calculadora manual/emergencia frontend | `ManualCalculatorPage.jsx`, `manualBolusCore.js`, `onlineBolusPayload.js` | tercera ruta de fórmula, datos manuales y comportamiento offline | conservar necesidad funcional sin duplicar fórmula | inventariada; divergencia pendiente |
| LF-009 | IOB/COB y curvas de acción | `api/bolus.py::get_iob`, `services/iob.py`, `services/math/curves.py` | fuentes, historial suficiente, DIA, deduplicación y caché | motor común; desconocido nunca equivale a cero | inventariada; auditoría clínica P0 |
| LF-010 | Tratamientos, confirmación y eventos de bolo | `api/bolus.py`, `api/events.py`, `api/injection.py`, `treatment_logger.py` | escritura Nightscout/local, identidad, idempotencia y doble escritor | eventos locales durables y autoridad única | inventariada; escritura Next bloqueada |
| LF-011 | Importación nutricional MFP/Health Connect/Auto Export | `api/integrations.py`, `imported_meal_service.py`, Android `health/`, `MyFitnessPalAssistantService.kt`, Hermes | autenticación, identidad, revisiones, permisos y reintentos | borrador local revisable; servicio opcional. MyFitnessPal por sesión en el móvil (ADR 0032): `shared/mfp-import` interpreta el diario, con identidad, revisión y lectura estable; en Android, enlace apagado por defecto con sesión en `WebView` limitada a MyFitnessPal, lectura a petición e importación comida a comida al borrador. Disparo y aviso (ADR 0035, Legacy `e48c4ab`): con su interruptor encendido, `MfpExitWatchService` detecta la salida de la app de MyFitnessPal, Next lee el día actual, guarda cada comida en su borrador y lanza una notificación local que abre ese borrador | cubierto (2026-11-29): contrato auditado (Legacy `e48c4ab`), módulo común y enlace Android con pruebas sintéticas en JVM y en el Pixel, y validado el 2026-11-28 con la sesión real (inicio de sesión, lectura, importación, Hermes leyendo después). La fibra llega desde que el propietario añadió su columna al diario; sin columna, Legacy envía `0` y Next la deja sin dato. Disparo al salir y aviso de revisión implementados con pruebas JVM (`MfpExitTrackerTest`, `ReadMfpOnExitTest`, `MfpLinkSwitchTest`) y de dispositivo (`MfpLinkDeviceTest`, `OK (214 tests)`), y validados el 2026-11-29 en el Pixel con el servicio activado y la sesión real (docs/validation/mfp-read-on-exit-2026-11-29.md). Cierre del 2026-11-29 (docs/validation/mfp-phase8-closure-2026-11-29.md): la fibra ausente deja de ser decisión pendiente (propietario: «la fibra ya la leíamos de MyFitnessPal»; sin columna queda sin dato y Bolo la pide); página real saneada como fixture con `MfpRealStructureTest` y `MfpWebSessionDeviceTest`; la versión `/es/` usa el punto como separador de miles y no se lee (`mfp.page.columns_not_recognized`); en el Pixel, teclado y cortina no disparan lectura, Hermes importa en `bolus_ai` a la vez que Next lee y una lectura fallida avisa; el servicio activado pero sin enlazar se muestra como `mfp.exit.watch_not_running`. Sin probar: sesión rechazada real y convivencia con Hermes durante días. Corrección de alimentos (ADR 0043, Legacy `e48c4ab`, botones `im_edit`/`im_food`/`im_qty`/`im_carbs`/`im_del`/`im_add`): la comida importada guarda sus alimentos y en su formulario se corrigen, quitan o añaden; los cuatro totales son su suma exacta. Pruebas JVM (`MealFoodsTest`, `ImportMfpMealTest`); pruebas de dispositivo (`MealFormDeviceTest`, `SqliteMealRepositoryDeviceTest`) en verde en el Pixel el 2026-12-04. **Cubierta** |
| LF-012 | Sesiones de comida larga y carbohidratos añadidos | `api/meal_sessions.py`, `meal_session_service.py`, `mealSessionFlow.js` | enlace a tratamientos, revisión, cierre/cancelación | preservar caso de uso mediante eventos locales | inventariada; semántica pendiente |
| LF-013 | Escáner/estimación visual de comida | `api/vision.py`, `services/vision.py`, `ScanPage.jsx`, `CameraCapture.jsx` | proveedor remoto, imagen, privacidad y revisión humana | importación opcional nunca autoritativa | inventariada; proveedor pendiente |
| LF-014 | Base de alimentos y favoritos | `api/user_data.py`, `FoodDatabasePage.jsx`, `FavoritesPage.jsx`, `foodData.json` | identidad, edición, unidades y datos embebidos | preservar localmente tras normalización | cubierta el 2026-12-04 ([ADR 0044](../adr/0044-legacy-dishes-and-food-catalog.md), Legacy `e48c4ab`): los 23 platos de `favorite_foods` se trajeron una sola vez a Mis platos (sin función de importación en la app, por decisión del propietario; md5 comprobado contra SQL) y Base de alimentos trae el catálogo `foodData.json` con gramos → HC, raciones y plato a los hidratos de Bolo (`FoodCatalogTest`, `FoodCatalogDeviceTest`). No se porta la estrella que guardaba un alimento con grasa y proteína `0` |
| LF-015 | Pronóstico y simulación de glucosa | `api/forecast.py` (`/current`, `/simulate`), `forecast_engine.py`, `forecast_params_resolver.py`, `math/curves.py::CarbCurves`, `math/basal.py`, `ForecastPage.jsx`, `MainGlucoseChart.jsx`, `useBolusSimulator.js`, bot `simulate_whatif`; auditado en `e48c4ab8` ([informe](legacy-forecast-2026-11-28-e48c4ab8.md)) | simulador propio por pasos con bolos, hidratos, basal y tendencia; no recibe IOB ni COB; reloj del sistema y zona `Europe/Madrid` por defecto; decenas de literales sin procedencia; variantes divergentes entre `/current`, `/simulate`, bot y frontend; ML y patrón nocturno opcionales; banda p10–p90 solo con modelos entrenados | curva solo informativa en la gráfica de Inicio, calculada en el motor único y sin entrar en ninguna dosis (Legacy tampoco la usa para dosis). Antes hacen falta registro de hidratos con hora, regla de COB, IOB y COB en Inicio y las decisiones del propietario del informe (§14) | auditada el 2026-11-28 con 101 vectores observados del motor de Legacy ([vectores](vectors/legacy-forecast-vectors.json)); medida contra historia real el 2026-12-03 y sustituida por una gráfica nueva ([plan](../FORECAST_CHART_PLAN.md)). Fase 1 hecha el 2026-12-04 ([ADR 0040](../adr/0040-forecast-chart-activity-lane.md)): insulina e hidratos que quedan y marcas de eventos en Inicio y Predicción, con `ActivityLaneTest`, `ActivitySummaryTest` y `GlucoseChartBlockTest`. Faltan la banda de lo que suele pasar, el banco de medida y el sustituto de `/whatif` (fases 2 a 5). Cubierta en parte |
| LF-016 | Basal, sueño, check-ins, consejo y evaluación | `api/basal.py`, `basal_engine.py`, `basal_context_service.py`, `basal_repo.py`, `models/basal.py`, `BasalPage.jsx`; auditado en `e48c4ab8` ([ADR 0046](../adr/0046-basal-log-and-24h-chart.md), [ADR 0049](../adr/0049-basal-wake-check-in-and-change-impact.md)) | historial, escritura, reglas, jobs y recomendaciones; `upsert_basal_dose` es un `INSERT` (varias dosis por día); borrado por día y purga de 90 días | capacidad separada del primer flujo de bolo | parcial (2026-12-04, ADR 0046): registro local de basal (`shared/basal-log`, `basal-doses.db` v1) con dosis, fecha y hora, nota, varias por día, corrección enlazada y anulación en la pantalla Basal, última basal e historial por días con totales (`BasalLogTest`, `BasalScreenTest`, `SqliteBasalLogDeviceTest`, `BasalDeviceTest`). Desde el ADR 0049: glucosa al levantarse (check-in desde la lectura Dexcom local o manual, `basal-doses.db` v2), noches de 00:00 a 06:00 calculadas del registro Dexcom local e «Impacto cambios» de 7 y 14 días con la regla de Legacy (vectores capturados, `BasalChangeEvaluationTest`), salvo el día del cambio, que es el primer día de la dosis nueva por decisión del propietario. La basal no entra en IOB, predicción ni bolo. Sin hacer: aviso de BG matinal elevada del check-in, consejo («Estado basal»), calculadora de retraso, basal activa e historial de 14 días con despertar y noche; zona de inyección (LF-020), agujas (LF-021), bot y recordatorio (LF-026) y envío a Dexcom (LF-031) |
| LF-017 | ISF dinámico, análisis y autosens | `api/isf.py`, `api/autosens.py`, `dynamic_isf_service.py`, `autosens_*` | aprendizaje, límites, ventana y aplicación al cálculo | solo tras evidencia y aprobación explícita | inventariada; clínica bloqueada |
| LF-018 | Patrones, aprendizaje, sugerencias y evaluaciones | `api/analysis.py`, `api/learning.py`, `api/suggestions.py`, servicios homónimos | datos históricos, explicabilidad, aceptación/rechazo y efectos | modo análisis no autoritativo inicialmente | inventariada; alcance pendiente |
| LF-019 | Entrenamiento/inferencia ML y estado de modelo | `api/ml.py`, `ml_*service.py`, `ml_training_pipeline.py` | datasets, versión, drift, fallback y reproducibilidad | servicio auxiliar, no camino crítico | inventariada; criterios pendientes |
| LF-020 | Rotación y mapa de zonas de inyección | `api/injection.py`, `injection_sites.py`, `rotation_service.py`, `BodyMapPage.jsx` | historial, mutaciones y endpoint legacy | preservar UX si se valida; separar de dosis | inventariada; uso pendiente |
| LF-021 | Insumos y notificaciones | `api/user_data.py`, `api/notifications.py`, `SuppliesPage.jsx`, `NotificationsPage.jsx` | inventario, permisos push y reglas de alerta | función local no clínica priorizable después | inventariada; paridad pendiente |
| LF-022 | Báscula Bluetooth Prozis | Android `scale/`, `bleScale.js`, `ScalePage.jsx` | Bluetooth, parseo, unidades y asociación a comida | adaptador opcional de plataforma | inventariada; hardware pendiente |
| LF-023 | Nightscout: glucosa, tratamientos, secretos y config | `api/nightscout*.py`, `nightscout_client.py`, `NightscoutSettingsPage.jsx` | secretos, lecturas/escrituras, conflictos y compatibilidad | destino/fuente opcional tras outbox | inventariada; escritura bloqueada |
| LF-024 | HA, monitor de estabilidad, rescue sync y backup NAS/Render | `stability_monitor.py`, `rescue_sync.py`, `deploy/`, `scripts/migration/` | doble instancia, replay, migraciones y recuperación | congelar solo tras operación local y rollback probados | inventariada; no retirar |
| LF-025 | Importación/exportación de datos | `api/data.py`, `export_service.py`, `import_service.py` | formato, versiones, secretos, datos personales y conflictos | contrato local versionado y saneado | inventariada; contrato pendiente |
| LF-026 | Telegram, agente y notificaciones proactivas | `backend/app/bot/`, `api/agent.py`, `api/bot_*` | LLM, webhooks, líderes, secretos y posibles acciones | interfaz opcional; sin autoridad clínica inicial. Decisión del propietario (2026-12-04): los avisos llegan como notificaciones locales del móvil, sin Telegram | casos de uso auditados en `e48c4ab` y elegidos por el propietario el 2026-12-04 ([detalle](#casos-de-uso-del-bot-lf-026)); parcial: avisos de glucosa cubiertos (ADR 0053); el resto sin implementar salvo lo ya cubierto |
| LF-027 | Companion: snapshot, episodios, portal y diagnóstico | `api/companion.py`, Android `portal/`, `diagnostics/`, `data/` | preferencias, logs, servidor y privacidad | absorber UX útil en Android local | inventariada; selección pendiente |
| LF-028 | Modo enfermo | `api/events.py`, `sickModePolicy.js`, UI/configuración | multiplicadores/reglas y duración | no implementar sin decisión clínica | inventariada; clínica bloqueada |
| LF-029 | Historial y gráficos | `HistoryPage.jsx`, `MainGlucoseChart.jsx`, `BasalGlucoseChart.jsx` | retención, fuentes, timezone y tratamientos | lectura local auditable | parcial: Inicio dibuja las lecturas reales de Dexcom de las últimas 3 h (ADR 0023, 2026-11-28; `GlucoseChartPresentationTest`, `GlucoseChartDeviceTest`). Desde el 2026-12-03 ([ADR 0036](../adr/0036-home-summary-and-dose-history.md), Legacy `e48c4ab`, `HistoryPage.jsx`): Historial lista el registro local de dosis por días con totales de insulina por día y de los últimos 7 días, dosis anuladas marcadas y el registro del cálculo desplegable; Inicio muestra IOB, último bolo y actividad reciente (`ActivitySummaryTest`, `ActivityDeviceTest`). Desde el [ADR 0037](../adr/0037-meal-log-and-candidate-cob.md), comidas con hidratos, fibra, grasa, proteína y nombre por registro, y sus totales por día y del periodo (`SqliteMealLogDeviceTest`). Las marcas de dosis y comidas en la gráfica de Inicio y Predicción existen desde el [ADR 0040](../adr/0040-forecast-chart-activity-lane.md) (`GlucoseChartBlockTest`). Desde el 2026-12-04 ([ADR 0045](../adr/0045-history-edit-period-and-dish.md), Legacy `e48c4ab`): editar una dosis o comida (cantidades, nombre, nota, fecha y hora) como corrección enlazada que conserva el original, anular desde Historial, periodo a medida y «Guardar en Mis platos» (`HistoryEditingTest`, `ActivityDeviceTest`, migraciones v1 → v2 en `SqliteDoseLedgerDeviceTest` y `SqliteMealLogDeviceTest`). Desde el 2026-12-04 ([ADR 0046](../adr/0046-basal-log-and-24h-chart.md), Legacy `e48c4ab`, `BasalGlucoseChart.jsx`): la gráfica basal dibuja las lecturas reales de Dexcom de las últimas 24 h en la pantalla Basal, con antigüedad o causa si faltan (`GlucoseChartPresentationTest`, `BasalScreenTest`, `BasalDeviceTest`). No se copian las líneas fijas de 70 y 160 mg/dL ni la «basal estimada» en U/h: literales sin procedencia, pendientes de decisión del propietario (ADR 0046, D1 y D2). **Cubierta**, salvo esas dos decisiones |
| LF-030 | Salud operativa, jobs, cambios y estado | `api/health.py`, `api/db.py`, `api/changes.py`, `StatusPage.jsx` | despliegue, DB, scheduler y disponibilidad remota | diagnóstico local + estado específico por integración | inventariada; diseño pendiente |
| LF-031 | Eventos en el historial de Dexcom: bolos, insulina basal, hidratos, ejercicio y notas | `android-companion/.../dexcom/DexcomEventWriter.kt` (broadcast explícito a `com.dexcom.g7`, receptor `com.bolusai.EventInjectorReceiver`, acciones `com.bolusai.ADD_INSULIN_EVENT`, `ADD_MEAL_EVENT`, `ADD_EXERCISE_EVENT`, `ADD_NOTE_EVENT`), `DexcomEventSyncRepository.kt`, `network/DexcomBolusEventClient.kt` (`/api/integrations/mobile/bolus-events`), visto en `e48c4ab8` | exige una glucosa a menos de 15 min del evento; deduplicación propia; depende del backend para obtener los eventos; un segundo emisor duplicaría entradas en Dexcom | Next deberá emitir esos eventos desde su registro local, sin backend, y solo tras un relevo explícito con Legacy: nunca dos emisores a la vez (AGENTS.md §7) | inventariada el 2026-11-28 por indicación del propietario; sin implementar. Next no emite ningún broadcast |

## Cobertura Next registrada por entrega

Estado de lo implementado en Next frente a cada `LF-*`. «Parcial» significa que
el caso de uso completo aún no está cubierto. Ninguna fila declara aprobación
clínica ni uso terapéutico.

| ID | Fuente Legacy y SHA | Caso de uso cubierto | Alternativa Next | Estado | Prueba |
|---|---|---|---|---|---|
| LF-005 | `android-companion/.../dexcom/GlucoseReceiver.kt` y manifest en `f5417721` (ADR 0023) | recibir la glucosa local de la Dexcom G7 instalada y mostrarla | receptor por permiso, registro v2 y presentación en Inicio y Bolo ([ADR 0023](../adr/0023-dexcom-existing-transport-trust.md)) | parcial: recepción real pendiente de P1 a P6 en el Pixel e I-3 | pruebas JVM y de dispositivo del ADR 0023; [validación](../validation/dexcom-permission-reception-and-test-calculation-2026-10-12.md) |
| LF-006 | `backend/app/services/bolus_engine.py::_calculate_core` en `bcac891` | cálculo con comida, corrección, límite de corrección, IOB, redondeo, bolo máximo y parada | motor candidato único y cálculo de prueba en Bolo ([ADR 0024](../adr/0024-candidate-engine-test-calculation.md)) | parcial: reglas candidatas con fibra y Warsaw ([ADR 0029](../adr/0029-fiber-and-warsaw-candidate-rules.md)) e IOB manual o calculado (ADR 0028). Reducción por ejercicio ([ADR 0031](../adr/0031-exercise-reduction-candidate-rule.md)). Techo de IOB y aviso de apilamiento ([ADR 0033](../adr/0033-iob-ceiling-and-stacking-warning.md)). Entrega dual y plan de la segunda dosis ([ADR 0038](../adr/0038-dual-delivery-and-second-dose-plan.md), `CandidateDualDeliveryTest`, `DualSplitTest`, `DualDeliveryTest`). Sin autosens propio ni Techne. Los 325 cálculos reales guardados en Legacy coinciden en la repetición en sombra ([validación](../validation/shadow-replay-real-data-2026-11-28.md)) | `CandidateEngineTest` con 12 vectores, `CandidateNutritionTest` con 23 y `CandidateExerciseTest` con 23 vectores de Legacy; `TestCalculationTest`; `NutritionCalculationTest` |
| LF-002 | `backend/app/models/settings.py::UserSettings` (`round_step_u`, `max_bolus_u`, `max_correction_u`) en `bcac891` | guardar paso de redondeo, bolo máximo y corrección máxima una sola vez y usarlos en cada cálculo | límites de perfil en el esquema de contenido 2, versionados y confirmables, sin defaults ([ADR 0025](../adr/0025-profile-calculation-limits.md)) | parcial: cubiertos estos tres campos y, desde el [ADR 0027](../adr/0027-profile-insulin-action.md), DIA, curva y pico de `IOBConfig` en el esquema de contenido 3, sin defaults. Desde el [ADR 0029](../adr/0029-fiber-and-warsaw-candidate-rules.md), fibra y Warsaw en el esquema 4 (factor `0` en lugar de interruptor). Desde el [ADR 0038](../adr/0038-dual-delivery-and-second-dose-plan.md), ajustes de bolo dual en el esquema 6. Desde el [ADR 0048](../adr/0048-warsaw-strategy-in-settings.md), la estrategia Warsaw (`BolusRequestV2.strategy`, que ningún cliente de Legacy envía) en el esquema 7, elegida en Ajustes sin default. Faltan importación y el resto de `UserSettings` | `ProfileLimitsTest`, `ProfileInsulinActionTest`, `TestCalculationTest`, `ClinicalProfileSchemaTextTest`; A1–A3 superadas en el Pixel, A4 no comprobada por falta de perfil real v3 (decisión del propietario) ([evidencia](../validation/profile-insulin-action-2026-10-12.md)) |
| LF-009 | `backend/app/services/iob.py::compute_iob_from_sources` y `backend/app/services/math/curves.py` en `bcac891` | calcular el IOB desde las dosis recientes con DIA, curva, pico y bolo extendido | IOB candidato en el motor único desde un historial explícito con cobertura verificada ([ADR 0026](../adr/0026-candidate-iob-from-dose-history.md)) | parcial: motor y, con el ADR 0027, DIA/curva/pico en el perfil. Desde el [ADR 0028](../adr/0028-local-dose-ledger-and-calculated-iob.md), historial local de dosis e IOB calculado en Bolo. Desde el [ADR 0033](../adr/0033-iob-ceiling-and-stacking-warning.md), techo de IOB y aviso de apilamiento con el último bolo del registro local. Desde el [ADR 0036](../adr/0036-home-summary-and-dose-history.md), ese IOB se muestra en Inicio, con su causa cuando no hay valor. Desde el [ADR 0037](../adr/0037-meal-log-and-candidate-cob.md), COB candidato (lineal de 4 h de Legacy `e48c4ab`, 10 vectores, `CandidateCobTest`) desde el registro local de comidas, visible en Inicio. Bolo extendido: **no aplica** por decisión del propietario del 2026-12-04 («Sí, plumas»): con plumas no se puede poner un bolo extendido, y en Legacy `e48c4ab` ningún flujo de web ni botón del bot registra una dosis con duración; el bolo dual son dos dosis normales (ADR 0038). El motor conserva el reparto del extendido con sus vectores (ADR 0026) y el registro local sigue declarando extendido máximo `0` ([fuentes](../LEGACY_SOURCE_MAP.md), §18) | `CandidateIobTest` con 19 vectores de Legacy; `TestCalculationTest`; `DoseHistoryCalculationTest`; `ActivitySummaryTest`; `SqliteDoseLedgerDeviceTest` 8/8 en el Pixel ([validación](../validation/local-dose-ledger-2026-11-28.md)) |
| LF-010 | `backend/app/api/bolus.py`, `treatment_logger.py` en `bcac891` (no auditado en detalle en esta entrega) | guardar el bolo aceptado para que cuente en el IOB siguiente | registro local de dosis append-only alimentado desde Bolo ([ADR 0028](../adr/0028-local-dose-ledger-and-calculated-iob.md)) | parcial: solo unidades e instante de bolos normales, como anotación local de prueba. Desde el [ADR 0036](../adr/0036-home-summary-and-dose-history.md), historial consultable por días en Historial y último bolo en Inicio. Desde el [ADR 0037](../adr/0037-meal-log-and-candidate-cob.md), la comida del cálculo se anota con su dosis en el registro local de comidas. Faltan edición de hora, Nightscout y sincronización | `DoseLedgerTest`; `DoseHistoryCalculationTest`; `ActivitySummaryTest`; `ActivityDeviceTest`; `SqliteDoseLedgerDeviceTest` 8/8 en el Pixel ([validación](../validation/local-dose-ledger-2026-11-28.md)) |

## Casos de uso del bot (LF-026)

Auditoría de solo lectura de `bot/`, `jobs.py` y `services/companion_service.py`
en Legacy `main` `e48c4ab896751091f323379b17c6211aff793487` (2026-12-04): 13
comandos, 16 herramientas expuestas al LLM (3 inalcanzables), foto, voz, un
manejador de botones y los avisos programados con APScheduler. El propietario
marcó el 2026-12-04 lo que usa; el canal elegido para los avisos es la
notificación local del móvil.

| Caso de uso en Legacy | Evidencia | Decisión del propietario | Estado en Next |
|---|---|---|---|
| Avisos de glucosa (riesgo de hipo, recuperación, alta mantenida, subida o bajada rápida, alta tras comer, sin datos del sensor) | `jobs.py` `guardian_check` cada 5 min; `companion_service.py` | conservar | cubierto el 2026-12-04 ([ADR 0053](../adr/0053-glucose-alerts-as-local-notices.md)): motor con 32 vectores de Legacy, notificación local con sus tres botones y ajustes en Compañero |
| Recordatorio de basal diaria con registro desde el aviso | `jobs.py` `basal_reminder` cada 45 min; `proactive.py`; apagado por defecto | conservar | anotar la basal existe (ADR 0046); aviso sin implementar |
| Aviso de suministros bajos y gestión del stock | `jobs.py` `supplies_check` a las 09:00; herramientas `check_supplies_stock`, `update_supply_quantity` | conservar | sin implementar (LF-021) |
| Sugerencias de ISF (Autosens) | `api/bolus.py`; botones `autosens_*`; apagado por defecto | conservar | sin implementar (LF-017, regla clínica sin aprobar) |
| Calcular y aceptar un bolo desde el chat (`/bolo`, `/corrige`, texto libre, tarjeta de comida detectada) | `service.py` `_handle_snapshot_callback`, `on_new_meal_received` | conservar | cálculo en Bolo y aviso de la comida importada (ADR 0035); equivalencia del flujo completo por comprobar |
| Estimar hidratos desde una foto del plato | `service.py` `handle_photo` (Gemini Vision) | conservar | sin implementar (LF-013) |
| Modos temporales: deporte, enfermo, alcohol | herramienta `set_temp_mode` | conservar | reducción por ejercicio en Bolo (ADR 0031); modos sin implementar (LF-028) |
| Estado (glucosa, IOB, COB) y estadísticas (tiempo en rango, media) | `/status`, `/stats` | conservar | glucosa, IOB y COB en Inicio; estadísticas sin implementar |
| Rotación del punto de inyección | herramientas `get_last_injection_site`; rotación al aceptar | conservar | sin implementar (LF-020) |
| Resumen matutino de la noche | `/morning`; roto en Legacy (el envío quedó tras un `return`) y nunca programado | conservar | sin implementar; se construye sin copiar el defecto |
| Segunda dosis del bolo dual | `jobs.py` `active_plans_check` | ya cubierto | aviso local (ADR 0038) |
| Revisar la comida importada de MyFitnessPal | botones `im_*` | ya cubierto | aviso y formulario (ADR 0035 y 0043) |
| Renombrar o corregir el tratamiento; guardar como plato | `rename_txn`, `edit_dose`, `save_fav_txn` | ya cubierto | Historial y Mis platos (ADR 0045) |
| Registrar la basal | herramienta `register_basal`, botones `basal_*` | ya cubierto | registro local (ADR 0046) |
| Conversar con el asistente por voz o texto libre | `handle_voice`, router LLM | no marcado | no se porta mientras no lo pida |
| Simulación «what-if» | `/whatif`, `simulate_whatif` | no marcado | la predicción y su sustituto de `/whatif` siguen en LF-015 |
| Seguimiento del combo, aviso previo a comida, alerta de tendencia, feedback tras comida | `combo_followup` (apagado), `premeal_nudge`, `trend_alert`, `post_meal_feedback` (no programados o sin llamadores) | no marcados | no se portan |
| Diagnóstico del bot (`/ping`, `/capabilities`, `/tools`, `/jobs`, `/run`, `/btn`, aviso de NAS caído) | `service.py`, `stability_monitor.py` | no aplican sin servidor | no se portan |

## Cobertura que aún falta demostrar

La matriz evita omisiones por categoría, pero no permite afirmar todavía que no
queda ninguna función pendiente. Para cerrar esa afirmación hacen falta, por cada
`LF-*`:

1. caller/ruta/UI/job realmente ejecutado en el SHA;
2. inputs, outputs, efectos laterales, permisos y estados de error;
3. tests existentes y huecos;
4. decisión aprobada: migrar, corregir, bloquear o retirar;
5. requisito/contrato Next y prueba o motivo de retirada;
6. propietario, retención y rollback cuando se retire algo.

Hasta entonces, “inventariada” no significa “implementada” y “candidata a
retirada” no significa “obsoleta”.

## Comandos de evidencia

```powershell
$legacyUrl = "https://github.com/DanielGTdiabetes/bolus_ai.git"
$legacySha = (git ls-remote $legacyUrl refs/heads/main).Split()[0]
git -C $auditRepo checkout --detach $legacySha
git -C $auditRepo remote set-url --push origin DISABLED
rg --files $auditRepo
rg -n "include_router|APIRouter\(" "$auditRepo/backend/app"
rg -n "@(?:router|app)\.(?:get|post|put|patch|delete|websocket)\(" "$auditRepo/backend/app/api"
rg -n "<activity|<service|<receiver|<provider|uses-permission" "$auditRepo/android-companion/src/main/AndroidManifest.xml"
```
