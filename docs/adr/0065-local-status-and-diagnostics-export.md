# ADR 0065: Estado local y exportación del diagnóstico

- Estado: aceptado (2026-12-05)
- Cubre: LF-030 y la parte útil de LF-027 (`docs/audit/legacy-functional-inventory.md`)
- Legacy auditado: `bolus_ai` `e48c4ab896751091f323379b17c6211aff793487` (auditoría del 2026-12-05; no se repite aquí)

## Contexto

La pantalla «Estado» (`Destination.STATUS`) eran dos textos fijos. En Legacy, «Estado del sistema»
(`StatusPage.jsx`, `api/health.py`, `api/db.py`, `api/changes.py`) y el diagnóstico de Companion muestran casi
solo cosas de servidor: uptime, base de datos remota, jobs del scheduler, host y despliegue. Nada de eso existe en
Next. Decisión del 2026-12-05 tras esa auditoría: se conserva la intención (saber de un vistazo si todo funciona y,
si no, por qué) y no el origen.

AGENTS.md §4.1 exige que toda degradación sea visible y específica, sin esconder errores de origen, permisos, reloj,
parseo o persistencia bajo «sin conexión»; §3 exige la causa real y la antigüedad de cada dato.

## Decisión

### 1. Modelo común `shared/local-status`

Módulo KMP sin dependencias (`org.bolusai.status`), reutilizable por iOS:

- `StatusItem`: id estable, sección, título, nivel (`ok`, `off`, `absent`, `warning`, `error`), resumen con la causa
  real, código estable (obligatorio salvo en `ok` y `off`), líneas con instantes y su antigüedad, y hechos técnicos
  para la exportación. No hay nivel de «política pendiente»: la pantalla no muestra avisos de política.
- `StatusProvider` y `ReadLocalStatus`: la pantalla es la lista de proveedores. Añadir un elemento es una clase (o
  una función) y su prueba. Un proveedor que lanza una excepción se convierte en un único elemento de error
  `status.provider_failed`; los demás siguen.
- Reglas puras por elemento: `DexcomStatus`, `MfpStatus`, `NoticeStatus` (avisos y sistema), `StoreStatus`,
  `AppStatus`. `StatusTimes` da cada instante con su antigüedad («hace 5 min») y marca como problema de reloj un
  instante posterior a la hora del móvil (tolerancia técnica de 60 s, no clínica).
- Reloj inyectado: `ReadLocalStatus` recibe el reloj; la hora local la pone la plataforma (`LocalClockText`).

### 2. Qué muestra «Estado»

| Sección | Elemento | Estados y códigos |
|---|---|---|
| Fuentes | Dexcom | última emisión recibida y antigüedad; `status.dexcom.no_broadcasts`, `permission_missing`, `no_valid_reading` (con rechazos por código), `received_in_future`, o el código del registro ilegible |
| Fuentes | MyFitnessPal · enlace | desactivado; última lectura correcta y último error (código y hora); `status.mfp.never_read`, `last_read_failed` |
| Fuentes | MyFitnessPal · lectura al salir | desactivada; `status.mfp.watch_not_enabled`; `mfp.exit.watch_not_running` (el mismo código del ADR 0035) |
| Avisos | Permisos y sistema | notificaciones, restricción en segundo plano (API 28+), grupo de uso restringido (API 30+), optimización de batería; todos los avisos usan alarmas inexactas, así que el permiso de alarmas exactas no aplica |
| Avisos | Alertas de glucosa, recordatorio de basal, resumen de la noche, segunda dosis, suministros, comida importada | activado o no y por qué (hora declarada en basal y resumen de la noche); canal bloqueado; última ejecución y último fallo (registro técnico); próxima alarma cuando se conoce (alertas: última + 5 min; basal: `BasalReminder.step`; resumen de la noche: `MorningSummaryDelivery.step`; segunda dosis: hora del plan) o el suceso que la dispara |
| Almacenes | cada base local (14, con `morning-summary.db` del ADR 0061) | versión y tamaño; `status.store.absent`, `older_schema`, `empty_schema`, `newer_schema`, `corrupt`, `cannot_open`, `open_failed` |
| Almacenes | Límites de Estadísticas (preferencia privada `glucose-stats` del ADR 0060, sin base de datos) | si el rango y el umbral de muy alta están declarados o no, nunca sus valores; ilegible: `stats.range.unreadable`. La coherencia del conjunto la muestra «Estadísticas», único archivo que puede usar el módulo Dexcom para comprobarla (`verify.ps1`) |
| Aplicación | versión y registro técnico | `versionName (versionCode)`, API de Android; entradas del registro y su antigüedad |

Debajo, «Exportar diagnóstico», «Borrar registro técnico» y el enlace a Diagnóstico.

### 3. Solo lectura

Cada almacén se mira con `SQLiteDatabase.OPEN_READONLY` y `PRAGMA user_version`, sin crear el archivo si no
existe. Para saber si un aviso está activado se usa la clase del propio almacén solo si ese archivo existe y está en su
versión: así la pantalla nunca crea, migra, repara ni reescribe. Si no, el aviso queda «desconocido» con el código del
almacén. Durante la instrumentación `LocalStatusGuard` impide mirar cualquier archivo de la app y abrir
`diagnostic-log.db`; el runner lo activa y `verify.ps1` lo comprueba.

### 4. Registro técnico (`diagnostic-log.db` v1)

Hasta ahora las ejecuciones en segundo plano no dejaban rastro. Se añade un registro técnico propio: instante,
origen, resultado (`ok`, `failed`, `skipped`) y código estable. Validado en el módulo común: origen y código solo
admiten `[a-z0-9_.:-]`, hasta 80 caracteres, así que ningún texto libre, valor, nombre, cookie ni sesión puede
entrar. Se conservan los 200 últimos de cada origen (límite técnico, no clínico). Escriben en él, sin poder fallar
ni frenar el trabajo: la evaluación de alertas, el receptor del recordatorio de basal, el de la segunda dosis, el
aviso de suministros (código con el artículo, nunca la cantidad), el receptor del resumen de la noche
(`morning_summary.notified`, `not_due`, `run_failed`), la lectura manual de MyFitnessPal y la lectura al salir.

### 5. Exportar el diagnóstico

JSON (`bolus-next-diagnostic-v1`) con el informe de «Estado» y el registro técnico, guardado con el selector de
documentos del sistema (`ACTION_CREATE_DOCUMENT`): sin permisos de almacenamiento y sin enviarlo a ningún sitio.

Criterio de mínimos: estados, códigos, contadores y marcas de tiempo. No lleva valores de glucosa, dosis, comidas ni
sus nutrientes, ni la cantidad de suministros, ni el texto de la última lectura de MyFitnessPal (que puede nombrar
comidas), ni cookies, sesión, claves o huellas. Lleva la hora de la próxima segunda dosis y las horas declaradas del
recordatorio de basal y del resumen de la noche, que son horarios, no dosis (decisión del propietario, 2026-12-05). De
Estadísticas solo lleva si cada límite está declarado. Como barrera final, `DiagnosticSanitizer` retira direcciones,
asignaciones del tipo `cookie=`/`token:`, `Bearer`, correos y cadenas opacas largas con dígitos; un evento cuyo código
no es un token estable se exporta como `invalid_token`. Las pruebas plantan un secreto sintético en título, resumen,
líneas, hechos y eventos y comprueban que no sale.

### 6. Borrar el registro técnico

Pide confirmación (no se puede deshacer), vacía solo la tabla de `diagnostic-log.db` y anota
`technical_log.cleared`. `LocalStores.clearable` es exactamente ese archivo; dosis, comidas, basal, lecturas,
perfil y cálculos no son alcanzables. Probado en JVM (catálogo y caso de uso) y en dispositivo (otra base sintética
queda idéntica byte a byte).

### 7. iOS

El modelo, las reglas, el saneado y la exportación son comunes. iOS aportará sus proveedores de plataforma:
`UNUserNotificationCenter.getNotificationSettings` por notificaciones, Background App Refresh por segundo plano, Low
Power Mode en lugar de optimización de batería, y `UIDocumentPickerViewController` para guardar la exportación. No
hay grupo de uso restringido ni servicio de accesibilidad en iOS: esos elementos no se listarán allí. Pendiente
hasta que iOS sea plataforma soportada (ADR 0004).

## Elementos que se añadirán con otras ramas

No se muestran ni se anuncian hasta que existan; cada uno será un proveedor y su prueba:

- copia de seguridad: última copia correcta, último error, destino;
- foto del plato: permiso de cámara y último análisis;
- Nightscout: conexión, última sincronización y último error.

Estadísticas (ADR 0060) y el resumen de la noche (ADR 0061) ya están incluidos. Estadísticas
no tiene trabajo en segundo plano ni base de datos: no aporta origen al registro técnico. Sus almacenes se añaden a `LocalStores` y sus trabajos escriben en el registro técnico con su propio origen.

## Consecuencias

- «Estado» sustituye sus dos textos fijos por el estado real; Diagnóstico conserva el detalle técnico.
- `verify.ps1` admite `status/DexcomStatusSource.kt` y su prueba como lectores del resumen Dexcom, comprueba que el
  módulo común no depende de nada, que el paquete `status` no envía nada ni escribe fuera del documento elegido y que
  el runner activa la barrera.
- Pruebas de dispositivo escritas y no ejecutadas: `LocalStatusDeviceTest`, `status/LocalStatusStorageDeviceTest`,
  añadidas a `-e class` de `verify.ps1`; se ejecutarán cuando el Pixel vuelva a estar disponible.
