# ADR 0070: copia de seguridad local y restauración

- Estado: **aceptado e implementado el 2026-12-05** (pruebas JVM en verde; la prueba
  de dispositivo está escrita y pendiente de ejecutar en el Pixel)
- Fecha: 2026-12-05
- Fase: 7. Uso en paralelo con `bolus_ai`; cobertura de LF-025
- Responsables de decisión: el propietario (encargo de LF-025 con las decisiones
  fijadas que se recogen abajo); Claude lo técnico
- Evidencia clínica requerida: ninguna. La copia traslada hechos ya guardados sin
  reinterpretarlos; no cambia el motor, los bloqueos fail-closed, los códigos
  estables ni lo que cada almacén persiste

## Contexto

Next guarda todo en el teléfono (AGENTS.md §4.1): perfil y ajustes de cálculo,
dosis, comidas, basal, zonas, suministros, alertas, lecturas de Dexcom y el
histórico de la predicción. Sin copia, cambiar o reinstalar el teléfono pierde
ese historial. LF-025 del inventario funcional pide un contrato local versionado
y saneado.

La auditoría de Legacy del 2026-12-05 (`bolus_ai` `main`
`e48c4ab896751091f323379b17c6211aff793487`) concluyó que su exportación apunta a
tablas que no existen, no incluye tratamientos, glucosa ni comidas, y que el
bloque de ajustes que exporta puede llevar secretos. Por eso su formato **no se
copia**; esta decisión no amplía esa auditoría.

## Decisión

### 1. Un archivo JSON propio, legible y comprobable

Se elige JSON UTF-8 porque se lee con cualquier editor, no necesita bibliotecas
en Android ni en iOS y permite comprobar el contenido sin ejecutar nada. SQLite
como formato de copia se descartó: copiaría también el estado interno de la
página y obligaría a confiar en un archivo binario ajeno antes de validarlo.

```text
{"format":"bolus-ai-next-local-backup","formatVersion":1,"app":"<versión>",
 "createdAtEpochMs":<ms>,"createdAtUtc":"<ISO-8601 Z>","stores":[
{"id":"<almacén>","kind":"sqlite|preferences","schemaVersion":<n>,
 "objects":[{"type","name","table","sql"}...],
 "tables":[{"name","columns":["rowid",...],"rows":[
[valor,...]
...]}],"rowCount":<n>,"sha256":"<hex>"}
...],"storeCount":<n>}
```

- Valores: `null`, entero, texto, `{"real":"<literal>"}` y `{"blob":"<base64>"}`.
  Los números reales viajan como literal de texto para no depender del redondeo
  del lector.
- Cada almacén lleva su versión de esquema (`PRAGMA user_version`), el número de
  filas y un SHA-256 de su sección en forma canónica (desde `{"id"` hasta el
  cierre de `tables`). Los espacios en blanco fuera de las cadenas no cuentan.
- Las preferencias son una tabla `entries` con `[clave, tipo, valor]`; solo las
  claves declaradas en el registro y con su tipo.
- Lector estricto en streaming: archivo cortado, JSON mal formado, datos tras el
  final, almacén duplicado o desconocido, estructura no válida, recuento o hash
  que no coincide y versión de formato o de esquema posterior se rechazan con un
  código estable (`backup.*`, `BackupCodes`).

### 2. Qué entra y qué no

| Almacén | Archivo | Entra |
|---|---|---|
| `clinical-profile` | `clinical-profile.db` | sí: perfiles, confirmaciones, límites, retención |
| `insulin-doses` | `insulin-doses.db` | sí: dosis, anulaciones, correcciones y cada cálculo registrado con su copia de ajustes |
| `dual-plans` | `dual-plans.db` | sí |
| `meal-log` | `meal-log.db` | sí |
| `meal-drafts` | `meal-drafts.db` | sí: Mis platos, Comidas y la elegida para Bolo |
| `basal-doses` | `basal-doses.db` | sí |
| `basal-reminder` | `basal-reminder.db` | sí |
| `injection-sites` | `injection-sites.db` | sí |
| `supplies` | `supplies.db` | sí |
| `glucose-alerts` | `glucose-alerts.db` | sí |
| `forecast-seed` | `forecast-seed.db` | sí |
| `meal-path-seed` | `meal-path-seed.db` | sí: siembra del recorrido de las comidas (ADR 0093; añadida el 2026-12-07) |
| `dexcom-observations` | `dexcom-observations.db` | sí: lecturas recibidas, bloques y conflictos |
| `morning-summary` | `morning-summary.db` | sí: hora y reglas de eventos de «Resumen de la noche» (ADR 0061) y días mostrados |
| `appearance` | preferencias `appearance` | sí: el tema |
| `glucose-stats` | preferencias `glucose-stats` | sí: límites de «Estadísticas» declarados por el usuario (ADR 0060) |
| `isf-check` | preferencias `isf-check` | sí: «Últimos análisis» de «Comprobar ISF» (ADR 0059) |
| `isf-suggestions` | `isf-suggestions.db` | sí: sugerencias de ISF y su respuesta (ADR 0073; añadida el 2026-12-05, ADR 0074 §7) |

Fuera de la copia, con su motivo (`BackupRegistry.excluded`):

- `mfp-link` (preferencias): interruptor del enlace con MyFitnessPal y el texto de
  la última lectura. La sesión no se exporta, así que el enlace nace apagado y la
  pantalla avisa de que **hay que volver a enlazar MyFitnessPal**.
- Cookies y almacenamiento de la sesión web de MyFitnessPal (`app_webview`, lo
  gestiona el sistema): es una credencial y la copia no lo lee nunca. No figura en
  `BackupRegistry.excluded` porque el código de la app no nombra esos archivos y
  ningún archivo de `main` fuera de la sesión puede mencionar el componente web
  (ADR 0032, `verify.ps1`).
- `forecast-seed.txt`: archivo de entrada de la semilla, que se borra al
  importarse en `forecast-seed.db` (que sí entra).
- `meal-path-seed.txt` (ADR 0093): archivo de entrada de la siembra del
  recorrido, que se borra al importarse en `meal-path-seed.db` (que sí entra).
- `local-backup` (preferencias): fecha de la última copia y nota tras restaurar.
- `dual-reminder` (preferencias, ADR 0091): identificador del último bolo dual
  cuyo aviso de segunda dosis se mostró. Un plan dura como mucho 6 horas: tras
  restaurar, un plan pendiente se avisaría a lo sumo una vez más.
- Estado del sistema: receptor de Dexcom habilitado, permisos, alarmas
  programadas, servicio de accesibilidad. Se reconstruyen en el teléfono nuevo.
- No hay claves de API ni Keystore en Next; si apareciera alguna, quedaría fuera.

### 3. Registro de participantes

`BackupRegistry` enumera cada base de datos (id, archivo, versión de esquema más
nueva conocida y cómo la abre el código del propio almacén), cada archivo de
preferencias con sus claves y tipos, y las exclusiones con su motivo. Añadir un
almacén es una línea y su caso en la prueba de ida y vuelta.
`BackupRegistryCoverageTest` falla si el código declara un `*.db` (o un
`SQLiteOpenHelper` sin nombre declarado), unas preferencias (por nombre literal o
constante sin resolver), un archivo privado, DataStore, Room o Keystore que no
estén ni registrados ni excluidos; una prueba con fuentes sintéticas demuestra
que lo detecta. La exportación falla si unas preferencias contienen una clave no
declarada.

También quedan fuera, con su motivo en `excluded`: `diagnostic-log.db`, el
registro técnico de «Estado» (ADR 0065), que describe esta instalación y no
datos del usuario; y los ajustes de la foto del plato (`meal-photo`, ADR 0062),
cuyas claves de API están cifradas con una clave del Keystore de este teléfono
y no se pueden leer en otro: proveedor, modelo y clave se escriben de nuevo.

### 4. Exportación

Cada base se copia entera dentro de una transacción de lectura (una imagen
coherente del archivo): todos los objetos de `sqlite_master` con su SQL exacto y
en orden de creación (sin `android_metadata` ni índices automáticos; cualquier
otro objeto interno de SQLite, como `sqlite_sequence`, hace fallar la copia en
lugar de perderse) y todas las filas con su `rowid`. Así se conservan
identificadores, orden, enlaces entre eventos y el texto guardado de cada
cálculo, sin reinterpretar nada. El archivo lo elige el usuario con el selector
del sistema (Storage Access Framework, `CreateDocument`); la app no pide permisos
de almacenamiento ni sube nada.

### 5. Restauración: solo sobre una instalación vacía, todo o nada

1. Se valida el archivo entero (formato, versiones, hashes, recuentos,
   estructura de cada almacén) antes de escribir nada.
2. Si cualquier almacén del teléfono tiene datos, se rechaza con
   `backup.restore.not_empty` y los almacenes afectados, sin tocar nada. Un
   almacén está vacío si su archivo no existe o solo contiene lo que el propio
   almacén escribe al crearse (por ejemplo, la marca inicial de retención del
   perfil), comparado con un archivo que el almacén crea desde cero. No se mezcla
   ni hay «última escritura gana».
3. Segunda lectura: cada almacén se reconstruye en un archivo provisional
   (tablas, filas con su `rowid`, `PRAGMA foreign_key_check`, después índices,
   disparadores y vistas, y la versión de esquema; todo en una transacción). Los
   disparadores de solo-añadir u orden se crean tras los datos, porque juzgarían
   filas que ya se aceptaron una vez.
4. El código del propio almacén abre el archivo provisional: aplica sus
   migraciones si la copia es de una versión anterior, verifica su esquema y lee
   todo. Después se compara la forma del esquema (columnas de cada tabla y SQL
   exacto de índices, disparadores y vistas) con un archivo creado por el almacén
   desde cero. Una copia con un esquema manipulado no se coloca nunca.
5. Si el archivo cambió entre ambas lecturas, se rechaza.
6. Intercambio: se escribe un diario (`backup-restore.journal`), cada original
   vacío se aparta con sus archivos `-journal`, `-wal` y `-shm`, cada provisional
   toma su nombre, se comprueba que nada se escribió en los apartados durante el
   intercambio (`backup.restore.written_during_restore`) y se escriben las
   preferencias. Cualquier fallo devuelve cada archivo a su sitio. Si el proceso
   muere a mitad, `recover()` al arrancar la actividad (antes de abrir ningún
   almacén) deshace o termina el intercambio según el diario.
7. Tras restaurar, Next se reinicia en un proceso nuevo, porque las pantallas
   tienen abiertos los almacenes anteriores. En el primer arranque se programan de
   nuevo los recordatorios de segunda dosis; el de la basal y las alertas de
   glucosa y el aviso del resumen de la noche se programan en `onResume`, como tras
  reiniciar el teléfono.

Ajustes → Datos muestra la fecha de la última copia hecha y, antes de restaurar,
el resumen de la copia elegida (fecha, versión de Next y filas de cada almacén),
los almacenes con datos si los hay y el aviso de MyFitnessPal.

### 6. Código común y plataforma

`shared/local-backup` (Kotlin Multiplatform: JVM e iOS) contiene el formato,
SHA-256, el lector y escritor en streaming, la validación, la copia genérica de
SQLite sobre un puerto `SqlConnection` y el orden de restauración
(`LocalBackup`). Android aporta el controlador de SQLite, los archivos, el
intercambio con diario y la pantalla.

**Alternativa iOS**: el mismo módulo con un `SqlConnection` sobre SQLite del
sistema, `UIDocumentPickerViewController` para elegir el archivo (equivalente a
SAF, sin permisos amplios) y el mismo intercambio por renombrado en el
contenedor de la app, que también es atómico en APFS. Las preferencias serían
`UserDefaults` con el mismo registro de claves y tipos. Pendiente hasta que
exista el cliente iOS.

### 7. Decisiones del coordinador y decisiones pendientes

Decididas (2026-12-05, no clínicas): tras restaurar Next se reinicia solo; el
enlace con MyFitnessPal queda fuera y se vuelve a enlazar a mano; no hay
recordatorio de hacer copia.

**Pendientes del propietario**, que se mantienen como están mientras tanto:

1. Vacío estricto: un teléfono con cualquier dato (incluidas lecturas de Dexcom o
   un tema elegido) no admite restaurar. Alternativas: tratar como datos solo los
   almacenes clínicos, o añadir «Borrar datos de este teléfono» antes de restaurar.
2. Sin cifrar: la copia es JSON legible con historial clínico. Alternativa:
   cifrarla con una contraseña elegida al exportar.

## Riesgos y límites conocidos

- La copia no está cifrada: contiene historial clínico personal. El usuario
  decide dónde la guarda (decisión pendiente 2 del apartado 7).
- Mientras se exporta, un almacén que escribe espera al final de la lectura
  (transacción de lectura; en Android anterior a 15, no exclusiva). Una espera
  larga podría hacer fallar esa escritura por tiempo de bloqueo; es improbable
  con los tamaños actuales.
- La comprobación de vacío es estricta: un teléfono en el que ya se recibieron
  lecturas de Dexcom o se eligió un tema no admite restaurar. Es la decisión
  fijada (nada de mezclar), pendiente de confirmar (apartado 7); la causa se
  muestra con los almacenes afectados.
- Entre el intercambio y el reinicio, una escritura de una pantalla abierta iría
  al archivo apartado y se perdería; en una instalación vacía no hay nada que
  escribir y el reinicio es inmediato.
- El receptor de Dexcom no pasa por `MainActivity`; si muriera el proceso a mitad
  del intercambio y llegara una lectura antes de abrir Next, el diario se
  resolvería en la siguiente apertura de la app.

## Pruebas

- `shared/local-backup` (JVM): vectores FIPS de SHA-256, ida y vuelta, cada corte
  del archivo, contenido y hash alterados, espacios, versiones posteriores,
  almacén desconocido o duplicado, esquema anterior, teléfono con datos, fallo a
  mitad, fallo del intercambio y archivo que cambia entre lecturas.
- Android (JVM, SQLite real con `sqlite-jdbc` solo en pruebas y los esquemas
  reales con filas sintéticas): ida y vuelta de cada almacén con ids, orden y
  versiones; almacenes recién creados cuentan como vacíos; archivo cortado;
  hash alterado; versión posterior; versión anterior migrada (libro de dosis v1 a
  v2); teléfono con datos; tema ya elegido; almacén que rechaza el archivo;
  fallos en distintos puntos del intercambio; preferencias que no se escriben;
  proceso muerto a mitad y recuperación; cobertura del registro.
- Dispositivo (`LocalBackupDeviceTest`, escrita y no ejecutada): con el código
  Android de los almacenes sobre archivos sintéticos con prefijo, ida y vuelta,
  migración del libro de dosis por el propio libro, teléfono con datos y la
  barrera de instrumentación.
- `meal-drafts.db` define su esquema dentro de su `onCreate`, así que no entra en
  la prueba JVM; en el dispositivo solo se comprueba que su archivo recién creado
  cuenta como vacío. Su ida y vuelta con datos queda sin probar.

## Enmienda 2026-12-25: el móvil nuevo que ya ha abierto Next

Abrir Next anota en `missed-bolus.db` desde cuándo vigila el recordatorio de
comida sin dosis (`reminder_start`). Esa fila contaba como dato del móvil, así
que un móvil nuevo podía rechazar cualquier copia con «ya tiene datos». El
almacén pasa a `selfWritten`, como `phone-zones.db` (ADR 0123): sus filas no
impiden restaurar y las de la copia las sustituyen. Sus otras filas son de
comidas anotadas, y un móvil con comidas lo sigue rechazando `meal-log.db`.
