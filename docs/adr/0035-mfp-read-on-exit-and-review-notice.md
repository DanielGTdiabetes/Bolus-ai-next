# ADR 0035: leer MyFitnessPal al salir de su app y avisar para revisar

- Estado: **aceptado, implementado y validado en el Pixel el 2026-11-29**
  (pruebas JVM y de dispositivo, y recorrido real con el propietario:
  detección de la salida, lectura en segundo plano, borrador y aviso;
  [validación](../validation/mfp-read-on-exit-2026-11-29.md)). Las
  comprobaciones que quedaban se hicieron ese mismo día; véase «Cierre»
- Fecha: 2026-11-29
- Fase y criterio de aceptación: fase 8, último criterio («el recorrido
  MyFitnessPal observado en Legacy tiene equivalente probado en Next,
  conservando sus casos de uso aunque cambie el canal de acceso»)
- Responsables de decisión: Claude para lo técnico (delegación del propietario
  de 2026-11-28); el propietario decide cuándo enciende la función
- Evidencia clínica requerida: ninguna. Solo se escriben borradores de comida,
  que el usuario revisa antes de usarlos; nada se calcula ni se selecciona
- Amplía: ADR 0032. Su condición «solo a petición» sigue siendo el
  comportamiento por defecto; esta función es un segundo interruptor, apagado

## Contexto

Tras el ADR 0032, Next lee el diario de MyFitnessPal e importa una comida, pero
solo cuando el usuario abre Next y pulsa. En `bolus_ai` no hace falta: se sale
de la app de MyFitnessPal y llega un mensaje para revisar la comida. Esas dos
piezas (el disparo automático y el aviso) eran lo que el ADR 0032, el
inventario (LF-011) y el plan dejaban «sin equivalente».

## Auditoría de Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`.

- **Detección de la salida** (`android-companion/.../worker/NutritionActiveSyncService.kt`,
  `watchMyFitnessPalExit`; `.../usage/ForegroundAppWatcher.kt`): un servicio en
  primer plano con notificación permanente consulta cada 2 s los eventos de uso
  del sistema (permiso `PACKAGE_USAGE_STATS`, «Acceso de uso») y mira qué
  paquete pasó al frente. Hay salida cuando `com.myfitnesspal.android` estaba
  delante y pasa otro. Entonces: dos comprobaciones separadas 2 s de que sigue
  cerrada, 2 s de espera para que termine de escribir, y la llamada a Hermes.
  Una salida a menos de 30 s de la anterior se ignora.
- **Qué día se lee** (`scripts/hermes/sync_to_bolus.py`, `dates_to_sync`): el día
  actual (`HERMES_MFP_BOLUS_DAYS_BACK`, por defecto 0).
- **Aviso** (`backend/app/bot/service.py`): `bolus_ai` envía por Telegram la
  comida importada con botones, entre ellos «Actualizar MFP» (vuelve a pedir la
  lectura) y «Descartar».
- `MyFitnessPalAssistantService.kt` es otra cosa: un servicio de accesibilidad
  que escribe una búsqueda en la app de MyFitnessPal. No detecta salidas y no
  forma parte de este recorrido. Next no escribe en ninguna app.

## Decisión

### 1. Interruptor propio, apagado por defecto

«Leer al salir de MyFitnessPal» es un segundo interruptor dentro del bloque
MyFitnessPal (Ajustes del móvil). Nace apagado, solo existe con el enlace
encendido y apagar el enlace lo apaga. Apagado, todo queda como en el ADR 0032:
Next solo lee con su botón.

Motivo de que no venga encendido: mientras `bolus_ai` siga en marcha, Hermes
lee el diario en ese mismo momento, así que encenderlo supone dos lecturas
seguidas de la misma cuenta (de dos a tres cargas de página cada una). La
condición del propietario del ADR 0032 era no crear conflicto con `bolus_ai`;
la pantalla lo dice y él decide cuándo encenderlo. No se ha observado ningún
límite de MyFitnessPal con ese volumen, pero tampoco se ha probado.

### 2. Detección: servicio de accesibilidad mínimo

`MfpExitWatchService` es un servicio de accesibilidad que:

- pide solo cambios de estado de ventana (`typeWindowStateChanged`);
- declara `canRetrieveWindowContent="false"`: recibe el paquete y la clase de
  la ventana, y no puede leer el contenido de ninguna pantalla;
- no actúa sobre ninguna app (sin gestos, sin acciones, sin escritura);
- solo lo puede enlazar el sistema (`BIND_ACCESSIBILITY_SERVICE`) y solo
  funciona si el usuario lo activa en los ajustes de accesibilidad. Next no lo
  activa ni puede activarlo;
- en cada evento consulta los interruptores: con cualquiera apagado no hace
  nada y olvida lo que hubiera visto.

Un cambio de ventana no es siempre otra app: el teclado, la cortina de
notificaciones y los diálogos también lo producen. Solo cuenta el evento cuya
clase es una actividad del paquete (`PackageManager.getActivityInfo`); así,
abrir el teclado dentro de MyFitnessPal no es una salida.

La regla (`MfpExitTracker`, pura) es la observada en Legacy: MyFitnessPal
estuvo delante, pasó delante una actividad de otro paquete, MyFitnessPal no
volvió en 6 s (4 s de confirmación más 2 s de espera) y ninguna otra salida
inició una lectura en los 30 s anteriores. Son tiempos técnicos del transporte,
copiados como candidatos; no son valores clínicos.

**Por qué no el mecanismo de Legacy.** «Acceso de uso» exige un proceso vivo
que consulte cada 2 s, es decir, un servicio en primer plano con notificación
permanente, sujeto a los límites de tiempo y de arranque de Android 15 y
posteriores. El servicio de accesibilidad lo mantiene enlazado el sistema,
recibe el evento sin sondear, sobrevive al reinicio y no necesita notificación
fija. El coste es que «accesibilidad» es un permiso de nombre alarmante; por
eso se declara sin acceso al contenido y `verify.ps1` impide ampliarlo.

### 3. Lectura e importación: las mismas que las de los botones

Al confirmarse la salida, el servicio crea la sesión de siempre
(`MfpWebSession`, sin vista en pantalla), lee el diario **del día actual del
móvil** con la lectura estable del módulo común (dos cargas iguales, tres como
máximo) e importa cada comida estable con `ImportMfpMeal`. Por tanto:

- una comida ya importada en esa misma revisión no escribe nada ni avisa;
- una comida nueva crea su borrador `mfp:<fecha>:<comida>`; una cambiada
  sustituye el contenido de ese borrador (ADR 0034, «Comidas»). Esto incluye
  lo que el usuario hubiera editado a mano en él, igual que con el botón;
- un nutriente desconocido queda sin dato, nunca `0`;
- una comida que seguía cambiando no se importa;
- un fallo no reutiliza ninguna lectura anterior.

Nada se calcula, nada se selecciona para Bolo y nada sale hacia Legacy, Hermes
o Telegram. El límite de red es el del ADR 0032: la misma clase de sesión, los
mismos hosts y la misma configuración de seguridad de red.

### 4. Aviso local

Por cada comida guardada, una notificación del sistema con su nombre y sus
cuatro macros («sin dato» si falta alguno). Tocarla abre Next en Comidas con el
formulario de ese borrador. Si la comida vuelve a cambiar, su aviso se
sustituye. Una lectura fallida o incompleta avisa con su causa y abre el bloque
MyFitnessPal; una lectura correcta retira ese aviso.

Abrir el borrador es solo navegación: no guarda, no selecciona y no lee de
MyFitnessPal, lo envíe quien lo envíe. Un formulario con cambios sin guardar no
se sustituye.

El aviso necesita `POST_NOTIFICATIONS`. Sin ese permiso las comidas se guardan
igual y la pantalla lo dice. Además, la pantalla muestra siempre el resultado
de la última lectura al salir (hora y texto, sin valores nutricionales), el
estado del servicio y el de los avisos, con un botón para cada ajuste.

### 5. Equivalencias con Legacy

| Legacy | Next |
| --- | --- |
| Companion detecta la salida (uso + sondeo) | `MfpExitWatchService` (evento) |
| Trigger en el mini PC, Hermes lee con cookies | La misma app lee con su sesión |
| `POST /api/integrations/nutrition` | Borrador local `mfp:<fecha>:<comida>` |
| Mensaje de Telegram para revisar | Notificación que abre el borrador |
| Botón «Actualizar MFP» | «Leer el diario de ese día» (ADR 0032) |
| Botón «Descartar» | El borrador no se usa hasta elegirlo en Bolo |

El aviso de Telegram llega a cualquier dispositivo con Telegram; el de Next
llega al móvil (y a lo que refleje sus notificaciones). Legacy ofrece calcular
desde el mensaje; en Next se abre el borrador y desde ahí se usa en Bolo.

## Lo que no hace

- No lee con MyFitnessPal abierta ni de forma periódica.
- No lee al apagar la pantalla con MyFitnessPal delante: no pasa otra app al
  frente. Legacy tampoco.
- No reintenta sola una comida que seguía cambiando; lo dice el aviso. Legacy
  programa un segundo intento a los 15 s según la respuesta de Hermes.
- No añade ninguna regla para la fibra: se importa la que trae el diario y, si
  la columna faltara, queda sin dato y Bolo la pide (ADR 0032, «Fibra»). Desde
  el 2026-11-29 no es una decisión pendiente.

## iOS

iOS no permite a una app saber cuál otra está delante. La alternativa sería una
automatización de Atajos («al cerrar MyFitnessPal, abrir Next con un enlace»)
que dispare la misma lectura, y `UNUserNotificationCenter` para el aviso. Sin
verificar.

## Qué lo mantiene

`scripts/verify.ps1` exige: los únicos permisos Android son `INTERNET`,
`POST_NOTIFICATIONS` y `QUERY_ALL_PACKAGES`; el único servicio es este, con su
permiso de enlace y su configuración exacta (solo cambios de ventana, sin
contenido), sin otra copia en ninguna variante; el interruptor nace apagado y
no sobrevive al enlace; el servicio lo consulta en cada evento y antes de cada
lectura; y el código de esta función no usa el motor, el perfil ni las dosis,
no selecciona comidas, no emite broadcasts y no lee ni actúa sobre ventanas.

Pruebas JVM: `MfpExitTrackerTest` (regla y tiempos), `ReadMfpOnExitTest`
(lectura, importación, reimportación, fallos, textos del aviso) y
`MfpLinkSwitchTest`. Pruebas de dispositivo añadidas a `MfpLinkDeviceTest`
(bloque de la pantalla, aviso que abre el borrador, borrador inexistente y
aviso de fallo).

## Validación en el Pixel (2026-11-29)

Pixel 10 Pro Fold, Android 17, con el propietario
([validación](../validation/mfp-read-on-exit-2026-11-29.md)):

- el sistema enlaza el servicio con `capabilities=0` y solo
  `TYPE_WINDOW_STATE_CHANGED`;
- al salir de MyFitnessPal al inicio, Next leyó el diario unos 12 s después,
  sin abrirse y con la sesión sin vista en pantalla;
- sin cambios: «ninguna comida nueva ni cambiada» y ningún aviso;
- con un alimento añadido: una comida guardada en su borrador y un aviso, que
  al tocarlo abrió Next;
- moverse entre pantallas de MyFitnessPal (inicio, diario, buscador) durante
  16 s no inició ninguna lectura; la única fue la de la salida.

## Cierre (2026-11-29)

Con el propietario, en el Pixel
([validación](../validation/mfp-phase8-closure-2026-11-29.md)):

- **Teclado y cortina.** Dentro de MyFitnessPal, el teclado abierto 10 s y la
  cortina de notificaciones abierta 13 s (más que los 6 s de confirmación) no
  iniciaron ninguna lectura; la única fue la de la salida.
- **Hermes a la vez.** En tres salidas de esa mañana Hermes leyó el diario en
  los mismos segundos que Next, siempre con 200 y `failures=0`; en la que
  llevaba un alimento nuevo importó la comida en `bolus_ai` (`posted=1`)
  mientras Next guardaba su borrador. Log de Hermes leído en solo lectura con
  permiso del propietario.
- **Lectura fallida.** Sin red (Wi-Fi apagado, Bluetooth encendido, la sesión
  intacta), una salida dejó «no se leyó el diario
  (mfp.read.transport_failed)» y su aviso; la siguiente lectura correcta lo
  retiró. Una sesión rechazada real no se probó: exigiría cerrar la sesión.
- La página real saneada del ADR 0032 quedó hecha ese día, y la fibra ausente
  dejó de ser una decisión pendiente (ADR 0032, «Fibra»).

### Servicio activado que el sistema no tiene en marcha

Encontrado al hacer esas pruebas: tras la instrumentación de la entrega
anterior, que detiene la app, Android mantenía el servicio activado en los
ajustes pero lo listaba como caído y sin enlazar. «Leer al salir» no funcionó
durante media hora y la pantalla decía «activado». El sistema lo volvió a
enlazar cuando el propietario lo apagó y encendió.

Activado no es en marcha. `MfpExitWatchService.connected` es verdadero entre
`onServiceConnected` y `onDestroy` (un proceso nuevo empieza en falso) y la
pantalla tiene un tercer estado, `mfp.exit.watch_not_running`: dice que ahora
no se lee nada al salir y ofrece los ajustes de accesibilidad. Next sigue sin
poder activarlo ni reactivarlo. No se ha comprobado si el sistema lo reenlaza
solo tras una muerte normal del proceso; si no lo hace, ahora se ve.

**Las pruebas lo dejan como lo encontraron.** Con permiso del propietario
(2026-11-29, para su móvil), `scripts/RestoreExitWatchService.ps1` hace por
`adb` el mismo apagado y encendido en el ajuste de accesibilidad, y
`verify.ps1 -DeviceTests` lo llama al terminar. Solo actúa si el usuario ya
tenía el servicio activado y Android lo lista como caído; nunca activa un
servicio que el usuario no haya activado y no toca los demás. Si después sigue
sin estar en marcha, avisa. Comprobado en el Pixel: tras una ejecución
completa el servicio quedó enlazado. Es una herramienta de desarrollo; la app
sigue sin poder reactivarlo.

En el uso normal no hace falta: cambiar el estado de un componente reinicia el
proceso y el sistema volvió a enlazar el servicio solo (observado ese día). Lo
que lo deja caído es que la instalación y la instrumentación detienen la app.
