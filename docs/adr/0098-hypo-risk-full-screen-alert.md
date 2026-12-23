# ADR 0098: aviso de riesgo de hipoglucemia a pantalla completa

- Estado: **aceptado e implementado el 2026-12-07** (pruebas JVM; la prueba de
  dispositivo compila, sin ejecutar en el Pixel)
- Fecha: 2026-12-07
- Fase: 7. Uso en paralelo
- Responsables de decisión: el propietario decidió la capacidad, el disparador y
  la vibración; Claude, lo técnico. Citas literales del propietario:
  - «¿Se puede crear un aviso de alarma más llamativo que se vea con el móvil
    bloqueado o incluso en modo descanso? Ya no digo de sonido, sino que
    parpadee o marque una advertencia, que advierta cuando estemos muy cerca de
    los 70 y se tienda a ir hacia abajo».
  - «que se pueda activar o desactivar».
  - A las preguntas: disparador = **el mismo episodio «Riesgo de
    hipoglucemia»** que ya existe; **con vibración, sin sonido**.
- Amplía: **ADR 0053** (cómo se ve el aviso de un episodio) y **ADR 0091** (los
  botones del aviso). No modifica el motor de los avisos.
- Evidencia clínica requerida: ninguna. No hay cifras nuevas: el episodio es el
  de siempre (glucosa ≤ 75 mg/dL o predicción < 70 mg/dL a 20 minutos, ADR 0053,
  regla candidata), con su modo, descanso, aplazamiento y repeticiones.

## Contexto

El aviso de «Riesgo de hipoglucemia» del ADR 0053 es una notificación normal de
importancia alta: con el móvil bloqueado se ve en la pantalla de bloqueo solo si
el usuario la enciende, y con el modo descanso del Pixel puede no verse. El
propietario pide algo que llame la atención sin sonar.

Android ofrece para eso la «intención a pantalla completa» de una notificación
(`setFullScreenIntent`): con la pantalla apagada o bloqueada abre una actividad
que enciende la pantalla y se muestra sobre el bloqueo; con el móvil en uso sale
como notificación emergente. Desde Android 14 el usuario puede retirar ese
permiso (`USE_FULL_SCREEN_INTENT`) y la app lo consulta con
`NotificationManager.canUseFullScreenIntent()`. No molestar y el modo descanso
pueden suprimir el aviso salvo que su canal tenga permiso para saltárselos, cosa
que solo cambia el usuario; una app no puede activarlo por sí misma.

## Decisión

1. **Interruptor** «Aviso a pantalla completa» en Ajustes → Avisos, dentro del
   formulario de los avisos y de su único «Guardar» (ADR 0034). Nace apagado; si
   no hay valor guardado, apagado. Se guarda en unas preferencias privadas de
   este móvil (`glucose-alert-full-screen`), fuera de `glucose-alerts.db` (sin
   migrar su esquema) y **fuera de la copia local** (`BackupRegistry.excluded`):
   depende de lo que permite el sistema de cada móvil, así que un móvil
   restaurado empieza con él apagado. «Guardar» valida antes los avisos; si no
   son válidos no se guarda nada, tampoco el interruptor. Si los avisos se
   guardan y el interruptor no, el formulario lo dice
   (`glucose_alerts.form.full_screen_not_saved`).
2. **Solo el episodio de riesgo de hipoglucemia** (`AlertKind.HYPO_RISK`) y solo
   cuando el caso de uso ya ha decidido mostrar su aviso (`AlertNotices.show`):
   el interruptor cambia cómo se ve ese aviso, nunca cuándo sale. Modo, horas de
   descanso, aplazamiento, repeticiones y botones son los del ADR 0053 y 0091.
   Con los avisos desactivados no hay aviso y tampoco pantalla completa. Con el
   interruptor apagado, o para cualquier otro episodio, el aviso es exactamente
   el de antes (mismo canal, categoría y contenido).
3. **Notificación**: canal propio `glucose-alerts-full-screen` (la vibración y el
   sonido de un canal no se pueden cambiar una vez creado, así que el canal de
   los demás avisos no se toca), de importancia alta, con vibración (medio
   segundo, un cuarto de pausa, medio segundo: constante de presentación) y
   **sin sonido**, visible entera en la pantalla de bloqueo, categoría `ALARM`
   y `setFullScreenIntent(..., true)`. Mismo título, texto y tres botones.
4. **Pantalla completa** (`HypoAlertActivity`, no exportada, sin filtros, su
   propia tarea y fuera de recientes): se muestra sobre el bloqueo y enciende la
   pantalla (`setShowWhenLocked`/`setTurnScreenOn`; en Android 8.0, las banderas
   de ventana equivalentes) y la mantiene encendida mientras está abierta. Fondo
   que parpadea entre dos rojos; con las animaciones del sistema desactivadas,
   rojo fijo. Título y texto del aviso, la última glucosa **con su antigüedad**
   y su flecha tal como la compone el widget (`GlucoseWidgetBlock`, la tarjeta
   «Glucosa actual» de Inicio; se redibuja cada minuto), o la causa si no hay
   lectura actual, y los botones «Entendido», «30 min» y «Descartar», que siguen
   el camino de los botones del aviso (`GlucoseAlerts.withdraw` y
   `GlucoseAlerts.act`). Se cierra al pulsar un botón, cuando el aviso se retira
   (`withdraw`/`keepOnly`: episodio resuelto, aplazado o avisos apagados) y,
   al volver a primer plano, si el episodio ya no está pendiente (abierto o
   avisado) o los avisos están apagados. Si el registro de avisos no se puede
   leer, la pantalla se queda: un fallo de lectura nunca oculta este aviso.
5. **Permisos y modo descanso**: se declara `USE_FULL_SCREEN_INTENT`. Con el
   interruptor elegido, Ajustes → Avisos dice:
   - en Android 14 o posterior, si `canUseFullScreenIntent()` es falso, que
     Android no deja abrir la pantalla completa y que el aviso sale solo como
     notificación, con «Permitir la pantalla completa»
     (`Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT`);
   - si el canal no puede saltarse No molestar (`canBypassDnd()` falso), que con
     No molestar o el modo descanso Android puede no enseñarla, con «Ajustes de
     este aviso» (`Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS`).
   Next no pide acceso a la política de No molestar ni cambia nada del sistema.
   La pantalla se vuelve a pintar al volver de los ajustes del sistema.
6. **Pruebas sin efectos**: durante la instrumentación
   (`GlucoseAlertStorageGuard`) no se muestra ningún aviso, no se crea el canal y
   el interruptor es uno en memoria que olvida.

## Límites declarados

- Sin sonido, por decisión del propietario. La vibración la reproduce el sistema
  una vez por aviso, como cualquier canal; cada repetición del ADR 0053 vuelve
  a publicar el aviso con el mismo canal.
- Con el móvil en uso, Android enseña la notificación emergente, no la pantalla
  completa: es el comportamiento del sistema.
- Que el aviso se vea con No molestar o el modo descanso depende de su
  configuración en el móvil (canal con permiso para saltárselo, o Next entre las
  apps que pueden interrumpir); Next solo puede decirlo y abrir esos ajustes.
  En algunos sistemas esa autorización es por app y no se refleja en el canal;
  entonces el aviso del formulario puede seguir viéndose aunque ya pase.
- Android 14 o posterior puede retirar el permiso de pantalla completa; el aviso
  sigue saliendo como notificación emergente.

## Consecuencias

- El motor de avisos, sus umbrales, vectores y huellas no cambian; tampoco
  `glucose-alerts.db` ni su esquema.
- Un permiso nuevo en el manifiesto (`verify.ps1` lo admite con este ADR) y una
  actividad no exportada.
- Pruebas: `HypoFullScreenTest` (JVM: solo el riesgo de hipoglucemia con el
  interruptor encendido pide pantalla completa; apagado o ausente, el aviso de
  siempre; el mismo episodio con y sin interruptor; formulario; cuándo se queda
  la pantalla), `BackupRegistryCoverageTest` y `HypoFullScreenDeviceTest`
  (dispositivo: interruptor apagado por defecto y guardado con «Guardar»;
  pantalla, botones y cierre), añadida a la lista de `verify.ps1`.
- No concede autoridad de tratamiento ni aprueba reglas clínicas.

## Ajustes de los canales de Android · 2026-12-22

En Ajustes → Avisos se puede consultar el sonido configurado, la vibración,
la importancia y la excepción de No molestar por canal. Cada botón abre
la página del sistema para el canal correspondiente. El canal de pantalla
completa se muestra al activar esa opción. Se advierte si su importancia
es inferior a alta. La configuración no demuestra que el aviso se haya
oído ni que haya aparecido sobre el bloqueo. Se conservan las preferencias
de Android, el comportamiento inicial y los disparadores. AlertChannelsTest
comprueba la presentación de las opciones leídas.
## Alarma insistente y prueba local · 2026-12-23

El propietario pidió un tono agudo configurable, vibración prolongada,
repetición hasta responder y prueba con bloqueo. Se conserva «Aviso normal»
y se añade «Alarma insistente» bajo el mismo interruptor de pantalla completa.
La selección es local y se guarda con el formulario. Solo cambia la presentación
de HYPO_RISK. Se mantienen los disparadores, los descansos, los estados y las
acciones del motor. El cambio no afecta a las gráficas.

El canal independiente hypo-insistent solicita importancia alta y uso de alarma.
El WAV original alterna 1280 y 1680 Hz. El canal permite cambiar el sonido en
Android. La vibración alterna tres pulsos de 850, 850 y 1200 ms con pausas.
FLAG_INSISTENT solicita repetición mientras la notificación está activa. El
sistema puede interrumpirla, por ejemplo al abrir el panel de notificaciones.
Responder, aplazar o retirar el aviso termina la señal. La app no modifica
el volumen ni la política de No molestar. La excepción se configura por canal.

«Probar en 10 segundos» usa únicamente una notificación local de simulación
con su propio identificador, acción de cierre y caducidad de 20 segundos.
Una segunda pulsación durante la espera cancela. Requiere los avisos y la
pantalla completa guardados y comprueba la ausencia de otras notificaciones
de glucosa al programar y al publicar. Un aviso real retira la prueba.
No se crean lecturas, tratamientos, episodios ni respuestas clínicas.

Comprobaciones con AlertChannelsTest y scripts/verify.ps1. En un Pixel
bloqueado se observó el paso de reposo a pantalla completa, tono agudo
repetido, vibración y cierre por «Entendido». Se verificó aparte la excepción
por canal. Quedan fuera de esta prueba No molestar activo, la detección de
una bajada real y la ejecución prolongada en reposo.
