# Validación de la lectura al salir de MyFitnessPal — 2026-11-29

ADR 0035. Fase 8. Legacy auditado en solo lectura,
`e48c4ab896751091f323379b17c6211aff793487`; no se modificó ni recibió nada.

## Qué se ejecutó

`.\scripts\verify.ps1` (sin `-DeviceTests`) en Windows, sobre la rama
`claude/mfp-read-on-exit`: compilación, pruebas JVM de todos los módulos, lint
de la app y del fixture, APK de depuración y de pruebas, comprobaciones de
arquitectura (incluidas las nuevas del servicio, los permisos y los
interruptores) y reproducción de los vectores de Legacy. Resultado en verde.

Pruebas JVM nuevas: `MfpExitTrackerTest` (7), `ReadMfpOnExitTest` (7) y
`MfpLinkSwitchTest` (4).

## Qué demuestra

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
- El manifiesto fusionado pide solo `INTERNET`, `POST_NOTIFICATIONS` y
  `QUERY_ALL_PACKAGES`, y declara un único servicio con la configuración
  exacta: solo cambios de ventana y sin acceso al contenido.

## Qué no demuestra

**Nada de esta entrega se ha ejecutado en un teléfono.** No había ningún
dispositivo conectado.

- Las pruebas de dispositivo añadidas a `MfpLinkDeviceTest` (bloque de la
  pantalla, aviso que abre el borrador, borrador inexistente, aviso de fallo)
  compilan y no se han ejecutado.
- No consta que en Android 17 el servicio reciba los cambios de ventana como
  describe el ADR, que una sesión sin vista en pantalla cargue el diario, ni
  que la notificación se muestre y abra el borrador.

## Pasos pendientes en el Pixel, con el propietario

1. `.\scripts\verify.ps1 -DeviceTests` con el procedimiento habitual.
2. Instalar la versión de la rama. En Menú → Ajustes del móvil → MyFitnessPal,
   con el enlace encendido y la sesión iniciada, encender «Leer al salir de
   MyFitnessPal».
3. Pulsar «Abrir los ajustes de accesibilidad» y activar «Bolus AI Next:
   salida de MyFitnessPal». Pulsar «Permitir los avisos».
4. Abrir la app de MyFitnessPal, añadir o cambiar un alimento y salir al
   inicio. A los pocos segundos debe llegar el aviso de esa comida; tocarlo
   debe abrir su borrador en Comidas.
5. Dentro de MyFitnessPal, abrir el teclado y la cortina de notificaciones sin
   salir: no debe leerse nada («Última lectura al salir» no cambia).
6. Salir de MyFitnessPal sin cambiar nada: «ninguna comida nueva ni cambiada»
   y ningún aviso.
7. Comprobar que Hermes sigue leyendo y que `bolus_ai` sigue importando.
8. Apagar el interruptor y comprobar que salir de MyFitnessPal ya no lee.
