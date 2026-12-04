# ADR 0045: editar registros, periodo a medida y «Guardar en Mis platos» en Historial

- Estado: **aceptado e implementado el 2026-12-04** (pruebas JVM y de
  dispositivo; véase «Pruebas»)
- Fecha: 2026-12-04
- Fase y criterio de aceptación: fase 7 y cobertura funcional de LF-029
  (Historial de `bolus_ai`)
- Responsables de decisión: Claude para lo técnico (delegación del propietario
  de 2026-11-28; cobertura funcional exigida el 2026-10-12)
- Evidencia clínica requerida: ninguna. No hay regla, límite ni valor por
  defecto nuevos: el IOB y el COB siguen siendo los candidatos del motor único
  y solo cambia de qué dosis y comidas se alimentan
- Amplía: ADR 0028 (registro local de dosis), ADR 0036 (Historial) y ADR 0037
  (registro local de comidas)

## Contexto

El Historial de `bolus_ai` permite, además de listar: editar un registro
(insulina, hidratos, grasa, proteína, fibra, nombre o nota, fecha y hora),
borrarlo, elegir un periodo con «Desde» y «Hasta» y guardar una comida como
favorito. En Next el Historial solo leía; una dosis o comida equivocada se
anulaba en Bolo y se anotaba otra, siempre con la hora de «ahora».

## Auditoría de Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487` (el mismo SHA
del ADR 0036; `main` no ha cambiado), `frontend/src/pages/HistoryPage.jsx`:

- `EditHistoryModal` envía `insulin`, `carbs`, `fat`, `protein`, `fiber`,
  `notes` (el nombre) y `created_at` con `updateTreatment`, que **sobrescribe**
  el tratamiento; los campos vacíos se mandan como `0`.
- «Eliminar registro» pide confirmación y borra el tratamiento.
- «Buscar fecha» carga los tratamientos desde `from_date` y hasta `to_date`.
- «Guardar como favorito» (⭐, solo con hidratos) pide un nombre y crea un plato
  con hidratos, grasa, proteína, fibra y notas.
- Las marcas de tratamientos en la gráfica ya estaban cubiertas por el ADR 0040.

## Decisión

1. **Editar es corregir, no sobrescribir** (AGENTS.md §6). Una dosis o comida
   se corrige con un evento nuevo que nombra la que sustituye
   (`replacesEventId`). La sustituida queda guardada, sale de los totales, del
   IOB, del COB, de la gráfica y del último bolo, y no se puede anular ni
   corregir otra vez; la corrección sí. Una corrección de dosis conserva el
   origen y el registro de cálculo de la original; una de comida, la dosis con
   la que se anotó.
2. **Hora declarada.** Cada evento sigue guardando el instante en que se
   anota (reloj inyectado); la corrección declara además cuándo se puso o se
   comió (`occurredAtEpochMs`). Esa hora no puede ser posterior al instante
   en que se anota ni anterior al inicio del registro (códigos
   `*.occurred_after_note` y `*.occurred_before_tracking_start`): el registro
   nunca afirma cubrir lo que no cubre. Todo consumidor usa `takenAtEpochMs`
   (la declarada o, si no hay, la de anotación). Una hora local que el cambio
   de hora salta o repite se rechaza (`history.edit.time_ambiguous`), nunca se
   adivina.
3. **Nota libre** en dosis y comidas: una línea de texto, sin saltos de línea,
   de 500 caracteres como máximo (cota técnica de almacenamiento).
4. **Formulario como el resto de Next** (ADR 0034): «Editar» abre los campos
   del registro; «Guardar» guarda una sola vez, sin confirmación aparte; si
   nada cambió no se guarda nada. Un valor guardado que el campo sigue
   mostrando se conserva exacto (por ejemplo `1,125` U o los segundos de la
   hora). A diferencia de Legacy, un nutriente en blanco queda desconocido, no
   `0` (las excepciones del ADR 0039 son solo del formulario de Bolo); los
   hidratos son obligatorios y `0` es un dato.
5. **Anular registro** desde el mismo formulario, con confirmación explícita
   como en Bolo y en Legacy. Es la anulación de siempre: la fila se conserva.
6. **Periodo a medida.** «Últimos 7 días» conserva el comportamiento del ADR
   0036. «Elegir fechas» pide «Desde» y «Hasta» (dd/mm/aaaa, con calendario) y
   lista y suma solo esos días locales. Si el registro empezó dentro del
   periodo, el total lo dice; si empezó después, no hay total (no se muestra
   `0`). Lo mismo vale para la cabecera de cada día: un día anterior al inicio
   del registro de dosis (que aparece porque tiene comidas) dice «dosis sin
   registrar ese día», y el día en que empezó suma «desde las HH:mm».
7. **«Guardar en Mis platos».** Desde el formulario de una comida abre un
   plato nuevo de Mis platos con nombre, hidratos, grasa, proteína, fibra y
   nota, como gramos totales; lo vacío queda vacío. Se revisa y se guarda con
   su propio «Guardar» (ADR 0034); hasta entonces no hay plato.
8. **Almacenamiento.** `insulin-doses.db` y `meal-log.db` pasan a v2 solo
   añadiendo tres columnas (`occurred_ms`, `note`, `replaces`), un índice único
   (una sustitución por registro) y un disparador (la sustituida tiene que ser
   una dosis o comida guardada). Un archivo v1 se actualiza en su sitio sin
   reescribir filas; los disparadores de solo-añadir siguen intactos. La
   comprobación de esquema compara con el que el propio SQLite del dispositivo
   genera desde las mismas sentencias.
9. **Datos y autoridad.** Nada se sincroniza ni se envía; las anotaciones
   siguen siendo locales y sin autoridad de tratamiento.

## Lo que no cubre

Gráfica basal (LF-029 la lista aparte; depende del registro de basal). La
edición de un registro desde Bolo sigue siendo anular y anotar.

## iOS

Reglas y eventos en los módulos comunes `insulin-history` y `meal-log`, sin API
de plataforma; los almacenes, el formulario y los selectores de fecha son de
plataforma.

## Pruebas

- Módulos comunes: `DoseLedgerTest` y `MealLogTest` (corrección, auditoría,
  hora declarada, nota, plegado inconsistente).
- App, JVM: `HistoryEditingTest` (formulario, valores exactos, códigos,
  cambio de hora, IOB y COB desde la corrección, periodo, plato),
  `GlucoseChartBlockTest` (marca en la hora corregida) y `ActivitySummaryTest`.
- Dispositivo: `SqliteDoseLedgerDeviceTest` y `SqliteMealLogDeviceTest`
  (actualización v1 → v2 sin reescribir filas, persistencia, rechazos del
  archivo) y `ActivityDeviceTest` (corregir una dosis en Historial y ver el IOB
  de Inicio, periodo, comida a Mis platos).

## Reversión

Revertir el commit no basta para los archivos ya actualizados: la versión
anterior de la app rechaza un archivo v2 como esquema no admitido (sin tocarlo)
y deja el IOB y el COB sin dato. Para volver atrás hay que reinstalar esta
versión o restaurar una copia v1 de los dos archivos.
