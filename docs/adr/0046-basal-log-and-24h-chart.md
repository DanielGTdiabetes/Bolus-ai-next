# ADR 0046: registro local de basal y gráfica de 24 h

- Estado: **aceptado e implementado el 2026-12-04** (pruebas de módulo, JVM y
  de dispositivo; véase «Pruebas»)
- Fecha: 2026-12-04
- Fase y criterio de aceptación: cobertura funcional de LF-029 (gráfica basal)
  y de la parte de registro de LF-016 (Basal) de `bolus_ai`
- Responsables de decisión: Claude para lo técnico (delegación del propietario
  de 2026-11-28; cobertura funcional exigida el 2026-10-12). Las líneas de la
  gráfica y la «basal estimada» quedan para el propietario (véase «Decisiones
  pendientes»)
- Evidencia clínica requerida: ninguna. No hay regla, límite ni valor por
  defecto nuevos. La basal no entra en el IOB, el COB, la predicción ni el
  cálculo del bolo
- Sigue el patrón de: ADR 0028 (registro local de dosis), ADR 0045
  (corrección enlazada) y ADR 0023/0040 (gráfica de lecturas Dexcom)

## Contexto

La pantalla «Asistente basal» de `bolus_ai` anota la dosis de insulina lenta,
muestra 24 h de glucosa con la «basal estimada», un consejo, una evaluación de
cambios y un historial de 14 días con despertar y noche. En Next
`Destination.BASAL` era un aviso desactivado. Era lo único que faltaba de LF-029.

## Auditoría de Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487` (resuelto con
`git ls-remote` el 2026-12-04; mismo SHA que los ADR 0036 a 0045). Copia
temporal con el push deshabilitado; nada se ejecutó.

`frontend/src/components/charts/BasalGlucoseChart.jsx`:

- pide `getGlucoseEntries(288)` («Last 24h (approx)») y `getLatestBasal()`;
- dibuja un área de glucosa con eje 40–300 mg/dL y dos `ReferenceLine` fijas
  en 70 (roja) y 160 (naranja), comentadas como «Target Range Area (70-160) -
  Visual Guide»;
- calcula `rate = dose_u / 24` «assuming flat profile … simplification for
  visualization» (con `dose_u || 0`) y escribe «Basal Estimada: X U/día
  (~X/24 U/h)»;
- sin lecturas no dibuja nada (`return null`).

`backend/app/api/basal.py`, `backend/app/models/basal.py`,
`backend/app/services/basal_repo.py`:

- `basal_dose`: `id`, `user_id`, `dose_u`, `effective_from` (fecha),
  `created_at` (instante); `basal_type`, `effective_hours` y `note` existen en el
  modelo y no se rellenan.
- `POST /basal/dose` y su alias `/entry`: `dose_u` (o `dose_units`) obligatorio
  y `> 0`; `effective_from` por defecto `date.today()`; `created_at` opcional.
- **`upsert_basal_dose` no hace upsert**: es un `INSERT` simple sin
  `ON CONFLICT`. Dos dosis con la misma fecha conviven; la línea de tiempo las
  suma por día (`basal_engine.get_timeline_service`, `d_map[...] += dose_u`).
  Corrige lo que se suponía antes de la auditoría.
- `GET /basal/latest`: la última por `effective_from DESC, created_at DESC`;
  sin dosis devuelve todo `null`, pero con dosis convierte un `dose_u` nulo en
  `0.0`.
- `GET /basal/history?days=30`: dosis desde hace N días por fecha ascendente.
- `GET /basal/active`: «IOB basal» lineal de 24 h a partir de `created_at`.
- `DELETE /basal/history/{fecha}`: borra el check-in, el resumen nocturno y
  **todas** las dosis de ese día.
- `delete_old_data(90)` (job): borra todo lo de basal de más de 90 días.
- Tests (`test_basal.py`, `test_basal_entry.py`): alias `dose_units`, `> 0`,
  latest vacío, historial con `days`; todos con el repositorio simulado.

`frontend/src/pages/BasalPage.jsx` además:

- formulario con dosis (paso 0,5), fecha y hora iniciadas en «ahora», zona de
  inyección (LF-020) y descuento de una aguja del stock (LF-021);
- «Solo guardar», «Al levantarme» (dosis + check-in de glucosa por Nightscout
  o manual) y «Analizar noche (00h-06h)»;
- «Calculadora de retraso»: dosis habitual × (24 − retraso)/24, redondeo a
  0,5, aviso por encima de 12 h;
- «Estado basal» (`/basal/advice`, 3 días), «Impacto cambios»
  (`/basal/evaluate-change`, 7 o 14 días) e «Historial (14 días)» con basal,
  glucosa al despertar, noche con hipo y borrado por día.

Otros usos: el bot registra basal (`bot/tools.py`, `bot/service.py`), recuerda
la dosis (`bot/proactive.py`, `test_basal_reminder.py`), la predicción la usa
(`math/basal.py`, LF-015) y `integrations.py::_dexcom_event_from_basal` la
envía a Dexcom como `LONG_ACTING` (LF-031).

## Decisión

1. **Módulo común `shared/basal-log`** (`org.bolusai.basal`), sin
   dependencias, gemelo de `shared/insulin-history`: eventos append-only
   `Dose` (unidades en decimal canónico, instante de la inyección, día
   `YYYY-MM-DD`, nota, `replacesEventId`) y `Void`, clave de idempotencia por
   intención, reloj inyectado y estado plegado (`doses`, `voided`, `replaced`,
   `latest`). Un reintento igual es `Replayed`; otro contenido con la misma
   clave, `event_id_conflict`. Sin valores por defecto: sin dosis, unidades
   `0`, día inexistente u hora posterior al momento de anotar, se rechaza con
   código estable.
2. **Varias dosis por día**, como Legacy. Se guarda el día además del instante
   porque Legacy los tiene separados y así el día elegido no cambia si cambia
   la zona; la app los saca de la misma fecha y hora escritas en la zona del
   móvil. «Última basal» se ordena como `get_latest_basal_dose`.
3. **Editar es corregir y borrar es anular** (AGENTS.md §6, ADR 0045). No se
   portan el borrado por día ni la purga de 90 días: borrarían historial.
4. **Adaptador SQLite** `basal/SqliteBasalLog` (`basal-doses.db` v1):
   comprobaciones que repiten las reglas estructurales, índices únicos de
   anulación y corrección, disparadores que impiden `UPDATE`/`DELETE` y validan
   el destino, `synchronous=FULL`, una transacción exclusiva por evento y
   comparación del esquema con una referencia creada en memoria. Un fichero
   ajeno, de otra versión o con una fila incoherente se informa
   (`unsupported_schema`, `corrupt_row`) y no se toca. Barrera
   `BasalStorageGuard` activada por el runner de instrumentación;
   `UnavailableBasalLog` hace que una prueba sin registro inyectado vea un
   registro desconocido, nunca vacío.
5. **Pantalla Basal** como formulario (ADR 0034): «Anotar basal» con dosis,
   fecha y hora (iniciadas en ahora, como Legacy) y nota, un único «Guardar»;
   tarjeta de glucosa actual con su antigüedad o causa; gráfica de 24 h; «Última
   basal» con día y hora; historial por días, del más reciente, con total
   exacto del día y marcas «corregida» y «anulada»; «Editar» abre el formulario
   de la dosis con «Guardar», «Cancelar» y «Anular registro» (con
   confirmación).
6. **Gráfica de 24 h.** Es la misma composición de lecturas reales de Inicio
   (`PresentGlucoseChart`, `GlucoseChartBlock`) con la ventana como parámetro y
   `BASAL_WINDOW_MS = 24 h` (constante técnica, trazada a las 288 lecturas de
   Legacy). Mismas exclusiones, huecos y causas; etiquetas cada 3 h en punto
   (`MAX_TIME_TICKS = 8`, constante técnica). El registro Dexcom es append-only
   y no poda (ADR 0020), así que conserva las 24 h. Sin marcas de dosis o
   comidas, como la gráfica de Legacy. Mientras Basal sigue abierta, la lectura
   y la gráfica se releen con el mismo intervalo que Inicio, salvo cuando un
   campo del formulario tiene el foco: ese ciclo se salta para no quitar el
   teclado y el siguiente lo recupera.
7. **Lo que no se copia**: ni las líneas de 70 y 160 mg/dL ni la «basal
   estimada» en U/h. Son literales de Legacy sin procedencia clínica; el perfil
   de Next solo tiene un objetivo único, no un rango. Se muestra la última
   dosis tal como se anotó. Tampoco el `dose_u || 0` de Legacy: sin dosis se
   dice «Sin basal anotada».
8. **Aislamiento.** Ningún módulo común ni caso de uso de cálculo
   (`application/`) lee el registro; `verify.ps1` lo comprueba junto con el
   append-only, la ausencia de red y la barrera del runner. Nada se sincroniza
   ni se envía a Dexcom (LF-031 sigue sin emitir) ni a `bolus_ai`, que conserva
   la autoridad. *Actualización 2026-12-05 (ADR 0074 §1):* la única
   excepción es `application/AutosensInputs.kt`, que con Autosens activado
   suma la basal anotada al TDD del ISF dinámico, como `bolus_ai`; la fórmula
   del bolo solo recibe el ratio resultante y `verify.ps1` exime ese archivo y
   ningún otro.

## Fuera de alcance (LF-016 pendiente)

Check-in al levantarse, escaneo nocturno, «Estado basal» (consejo),
«Impacto cambios» (evaluación), calculadora de retraso y «basal activa»: son
reglas clínicas sin aprobar. Zona de inyección (LF-020), descuento de agujas
(LF-021), registro y recordatorio por el bot (LF-026) y envío a Dexcom
(LF-031) son capacidades aparte.

El check-in al levantarse, las noches e «Impacto cambios» se añadieron después
en el [ADR 0049](0049-basal-wake-check-in-and-change-impact.md), por decisión
del propietario del 2026-12-04.

## Decisiones pendientes del propietario

Una sola pregunta agrupada:

- **D1.** ¿Se dibujan en la gráfica de basal las líneas de 70 y 160 mg/dL de
  `bolus_ai`, otras, o ninguna?
- **D2.** ¿Se muestra la «basal estimada» (dosis/24 U/h, perfil plano) o basta
  la última dosis tal como se anotó?

Hasta su respuesta: sin líneas y sin U/h.

## Pruebas

- Módulo: `BasalLogTest` (12): alta, reintento, conflicto, varias por día,
  orden de la última, rechazos con código, calendario, corrección, anulación,
  plegado incoherente.
- Presentación común: `GlucoseChartPresentationTest` (ventana de 24 h, mismas
  exclusiones, ventana no positiva).
- JVM: `BasalScreenTest` (formulario sin unidades, día local, hora ambigua,
  corrección sin cambios, historial y totales, registro desconocido,
  paginación, sin tasa, gráfica de 24 h sin líneas); `HistoryEditingTest` y
  `GlucoseChartBlockTest` siguen en verde.
- Dispositivo: `SqliteBasalLogDeviceTest` (reapertura, reintento, corrección,
  disparadores, hora futura, fichero ajeno, versión posterior, fila corrupta,
  barrera) y `BasalDeviceTest` (anotar, corregir, anular con confirmación,
  gráfica de 24 h entre formulario e historial, relectura salvo al escribir, registro desconocido en
  instrumentación). Añadidas a `-e class` de `scripts/verify.ps1`.
- Migraciones: es la primera versión del fichero; se prueban la creación, el
  rechazo de un fichero ajeno y el de una versión posterior.
