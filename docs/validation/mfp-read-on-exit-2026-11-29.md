# Validación de la lectura al salir de MyFitnessPal — 2026-11-29

ADR 0035. Fase 8. Legacy auditado en solo lectura,
`e48c4ab896751091f323379b17c6211aff793487`; no se modificó ni recibió nada.

## Qué se ejecutó

`.\scripts\verify.ps1 -DeviceTests` sobre la rama `claude/mfp-read-on-exit`,
en el Pixel 10 Pro Fold (Android 17, build `CP3A.261005.005`), único
dispositivo en `adb devices`, con el propietario presente.

Resultado: Gradle `BUILD SUCCESSFUL`, lint, comprobaciones de arquitectura
(incluidas las nuevas del servicio, los permisos y los interruptores), vectores
de Legacy reproducidos e instrumentación **`OK (214 tests)`**.

Una primera ejecución dio 212 de 214: `AndroidDexcomSenderEvidenceTest` y
`DexcomG7ReceiverDeviceTest` fijaban la lista de permisos sin
`POST_NOTIFICATIONS`. Se actualizaron y la ejecución completa se repitió.

Pruebas nuevas. JVM: `MfpExitTrackerTest` (7), `ReadMfpOnExitTest` (7) y
`MfpLinkSwitchTest` (4). Dispositivo: cuatro en `MfpLinkDeviceTest`.

El receptor Dexcom de Next estuvo en su estado por defecto durante las dos
ejecuciones y se volvió a habilitar después de cada una.

## Qué demuestran las pruebas

- La regla de salida: sin MyFitnessPal delante antes no hay salida; la salida
  se confirma solo tras 6 s; volver a MyFitnessPal la cancela; una salida a
  menos de 30 s de la anterior se ignora; con el interruptor apagado se olvida
  lo visto.
- La lectura al salir lee el día del móvil, guarda cada comida estable en su
  borrador, no escribe ni avisa si la revisión ya estaba importada, sustituye
  el borrador si la comida cambió, no importa nada si la lectura falla y
  comunica lo que no se guardó o seguía cambiando.
- Un nutriente desconocido aparece en el aviso como «sin dato», nunca como
  número.
- Los dos interruptores nacen apagados y la lectura al salir no sobrevive al
  apagado del enlace.
- En el teléfono: el bloque no existe con el enlace apagado, nace apagado,
  muestra el estado del servicio, de los avisos y de la última lectura, y
  encender algo no conecta a nada. Un aviso de comida abre su borrador sin
  guardar, seleccionar ni leer nada; un borrador inexistente deja la lista; un
  aviso de fallo abre el bloque MyFitnessPal.
- El manifiesto pide solo `INTERNET`, `POST_NOTIFICATIONS` y
  `QUERY_ALL_PACKAGES`, y declara un único servicio con la configuración
  exacta: solo cambios de ventana y sin acceso al contenido.

## Recorrido real con el propietario

Con la sesión real de MyFitnessPal ya iniciada en Next. El propietario encendió
el interruptor, activó el servicio en los ajustes de accesibilidad y permitió
los avisos. Lo observado, leído por `adb` en solo lectura (ajustes del sistema,
eventos de uso y las preferencias propias de Next; ningún valor nutricional):

- El sistema enlaza el servicio con `capabilities=0` y
  `eventTypes=TYPE_WINDOW_STATE_CHANGED`.
- **Sin cambios.** MyFitnessPal al frente a las 10:11:54, inicio a las
  10:11:56. Next anotó a las 10:12:08, sin abrirse: «ninguna comida nueva ni
  cambiada». Ningún aviso.
- **Con un alimento añadido.** El propietario recorrió MyFitnessPal (inicio,
  diario, buscador) de 10:18:17 a 10:18:33 y salió al inicio a las 10:18:35.
  Durante esos 16 s no se inició ninguna lectura. Next anotó a las 10:18:48:
  «1 comida guardada en su borrador (snacks)». El aviso llegó y al tocarlo se
  abrió Next (10:19:02).

Queda demostrado en Android 17: el servicio recibe la salida, una sesión sin
vista en pantalla carga el diario con el proceso en segundo plano, y la
notificación se muestra y abre la app.

Una incidencia sin explicar: tras el primer intento el interruptor «Leer al
salir» apareció apagado, habiendo estado encendido. No se repitió, no hubo
ningún fallo en el registro y lo apagan dos acciones del usuario (su propio
botón y apagar el enlace). Se deja anotado.

## Qué no demuestra

- No se comprobó de forma aislada que abrir el teclado o la cortina de
  notificaciones dentro de MyFitnessPal no dispare una lectura. Las pruebas JVM
  cubren la regla; la clasificación de esos eventos por Android no se observó.
- No se comprobó que Hermes siguiera importando en `bolus_ai` mientras Next
  leía a la vez.
- No se probó una lectura fallida real (sesión caducada) con su aviso.
