# ADR 0091: aviso fiable de la segunda dosis, sin «Recalcular» y botones de los avisos que responden

- Estado: **aceptado e implementado el 2026-12-06** (pruebas JVM; las de
  dispositivo se han ajustado y compilan, sin ejecutar en el Pixel)
- Fecha: 2026-12-06
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario informó de los tres fallos; el
  responsable técnico del proyecto decidió el alcance dentro de sus palabras;
  Claude lo técnico. Citas literales del propietario:
  - «creo que no hay notificación cuando cumple el tiempo de la segunda parte de
    un bolo de dos partes» (sin probarlo del todo).
  - «En las notificaciones cuando pulso entendido se queda igual, aunque
    aparezcan como entendido se queda el botón aún de entendido y de cancelar».
  - «En la administración de la segunda parte del bolo, sale un botón de
    recalcular bolo, no tiene sentido … no es correcto que vuelva a calcular un
    bolo como si lo hiciera de inicio, tal vez debería recalcular con los valores
    actuales … y aún así no estoy seguro que sea la forma correcta, si no
    eliminamos el botón».
- Modifica: **ADR 0038**, punto 6 (sin «Recalcular en Bolo»), punto 7 (cuándo se
  comprueba el aviso y una vez por plan) y «Diferencias con Legacy»; **ADR
  0053** (los botones de un aviso de glucosa lo quitan al momento; la tarjeta de
  Compañero ofrece solo los botones que siguen teniendo sentido); **ADR 0051**
  (los botones del recordatorio de basal quitan el aviso antes de guardar).
- Evidencia clínica requerida: ninguna regla clínica cambia. No cambian
  umbrales, episodios, reparto del dual, caducidad del plan ni el motor.

## 1. «Recalcular en Bolo» se quita

**Causa.** `SecondDoseScreen` (`ui/DualBlock.kt`) ponía «Recalcular en Bolo»
(`DualText.RECALCULATE`) y `MainActivity.renderSecondDose` lo llevaba a
`open(Destination.BOLUS)`: un cálculo nuevo desde cero, que no sabe que la
primera parte pertenece a este bolo. Es lo que describe el propietario. El texto
del aviso decía además «… ponerla, cancelarla o recalcular».

**Decisión.** Se quita el botón y la palabra del aviso. No se construye un
«recalcular con los valores actuales»: no hay ninguna regla aprobada para volver
a calcular la segunda parte y no se puede inventar (AGENTS.md §3). La tarjeta
conserva la cantidad editable (ADR 0064), «Poner X U ahora» y «Cancelar la
segunda dosis». Quien quiera otro cálculo tiene Bolo en la barra de navegación,
como cualquier otro cálculo.

## 2. Aviso de la segunda dosis fiable

**Causas posibles encontradas** (sin el teléfono no se puede saber cuál ocurrió):

- La alarma solo se ponía desde la actividad (`MainActivity.loadDualPlans` →
  `DualReminder.sync`), y `onResume` solo la reponía con Inicio o Historial a la
  vista. Nada más la reponía.
- Es una alarma inexacta (`setAndAllowWhileIdle`): Android puede retrasarla en
  reposo o según el grupo de uso de la app, y se pierde al reiniciar el teléfono
  o al forzar la detención de Next. Sin otra comprobación, el aviso llegaba tarde
  o no llegaba.
- El receptor anotaba «notified» en el registro técnico aunque Android tuviera
  las notificaciones de Next desactivadas, de modo que Estado no podía mostrar
  por qué no se veía.

**Decisión.**

1. Una regla pura y compartida, `DualReminderRules.decide`
   (`shared/insulin-history`), decide en cada comprobación: registro ilegible →
   no se toca nada; sin plan pendiente → sin alarma ni aviso; pendiente y no
   vencido → alarma a su hora; vencido y no avisado → avisar; vencido y ya
   avisado → nada. La caducidad de 6 h es la del ADR 0038.
2. `DualReminder.check` aplica esa decisión en su propio hilo y se llama al
   saltar la alarma, **con cada lectura que recibe el receptor de Dexcom** (junto
   a las alertas y al recordatorio de comida sin dosis) y **al abrir Next** desde
   cualquier pantalla. Una alarma retrasada o perdida se recupera, como mucho,
   con la siguiente lectura.
3. **Un solo aviso por plan.** Antes de mostrarlo se guarda el identificador del
   plan (preferencias privadas `dual-reminder`, solo ese identificador). Si no se
   puede guardar, el aviso se muestra igualmente, se anota el fallo
   (`dual_reminder.record_failed`) y las repeticiones no suenan
   (`setOnlyAlertOnce`). Un plan nuevo tiene otro identificador y se avisa.
4. Sin permisos nuevos, sin alarmas exactas y sin receptor de arranque. El aviso
   sigue siendo solo texto que abre Inicio.
5. Con las notificaciones desactivadas se anota `dual_reminder.notices_off` en
   lugar de «notified».

## 3. Los botones de los avisos responden a la vista

**Causas.**

- **Tarjeta de Compañero** (`ui/GlucoseAlertBlock.kt`, `GlucoseAlertScreen.state`):
  cada episodio activo mostraba siempre los tres botones. «Entendido» deja el
  episodio en `MONITORING`, que sigue activo y cuyo estado se escribe
  «entendido»: la tarjeta decía «entendido» y seguía ofreciendo «✅ Entendido» y
  «Descartar». Es exactamente lo que describe el propietario.
- **Notificación de glucosa** (`alerts/GlucoseAlerts.kt`): el receptor pasaba el
  botón a un hilo (`GlucoseAlerts.act` → `GlucoseAlertService.act` →
  `keepOnly`); solo si el almacén guardaba la respuesta se quitaba el aviso. Un
  fallo del almacén se tragaba sin anotar nada y el aviso quedaba intacto, y
  mientras el hilo estaba ocupado con una evaluación el aviso seguía a la vista.
  `setAutoCancel` no actúa al pulsar un botón, solo al tocar el aviso.
- **Recordatorio de basal** (`basal/BasalReminder.kt`): «15 min» y «Omitir hoy»
  quitaban el aviso solo después de leer y guardar; si el almacén fallaba, el
  aviso quedaba y el resultado de guardar no se comprobaba.
- **Sugerencia de ISF** (`suggestions/IsfSuggestionNotices.kt`): ya sustituye el
  aviso por uno sin botones con el resultado, también si falla. No cambia.

**Decisión.**

1. Al pulsar un botón de un aviso de glucosa, el receptor quita la notificación
   **en el acto**, antes de tocar el almacén; `GlucoseAlertService.act` también
   la retira (lo que cubre los botones de Compañero). Si el almacén no guarda la
   respuesta, el registro técnico lo anota (`glucose_alerts.act_failed` o el
   código del almacén) y el episodio queda como estaba guardado.
2. La tarjeta de Compañero ofrece solo los botones que siguen teniendo sentido
   (`GlucoseAlertText.actions`): pendiente o avisado, los tres; pospuesto,
   «Entendido» y «Descartar»; entendido, ninguno (se sigue vigilando y la tarjeta
   lo dice). Solo cambia lo que se muestra: cada acción pasa por la misma regla
   del motor.
3. El recordatorio de basal quita el aviso al pulsar «15 min» u «Omitir hoy»,
   antes de leer nada, y anota en el registro técnico la respuesta que no se
   pudo guardar (`basal_reminder.action_not_stored` o el código del almacén). Un
   fallo al guardar deja el estado «preguntado» de ese día, así que el siguiente
   aviso llega a las 3 horas (regla del ADR 0051), no al momento.

## Observado y no cambiado

- **Un episodio entendido puede volver a avisar si se resuelve y reaparece.**
  `CandidateGlucoseAlerts.resolveAbsent` (`shared/bolus-engine/.../alerts/CandidateGlucoseAlerts.kt`,
  líneas 479-486) resuelve un episodio activo, también uno `MONITORING`, en
  cuanto una evaluación no observa su condición; si la siguiente la observa de
  nuevo, `upsert` (líneas 311-319) lo reabre como `OPEN` con
  `lastNotifiedAtEpochMs = null` y `isDue` (517-518) lo avisa en esa misma
  evaluación. Una glucosa que oscila alrededor de un umbral puede, por tanto,
  avisar otra vez poco después de «Entendido». Es la regla de episodios de
  Legacy (`_resolve_absent`) portada en el ADR 0053; no se cambia aquí y queda
  señalado al responsable para que lo decida el propietario.
- Las notificaciones de la segunda dosis no tienen botones (ADR 0038); no hay
  nada que responder en ellas.

## iOS

La decisión del aviso está en `shared/insulin-history` (`DualReminderRules`) y
la lista de botones de un episodio es una función pura sin Android
(`GlucoseAlertText.actions`, movible al módulo compartido). iOS guarda el
identificador avisado, programa su notificación local y retira la de un botón
pulsado con sus propias API.

## Pruebas

- Módulo: `DualReminderRulesTest` (registro ilegible, sin plan, caducado,
  espera, aviso una vez, aviso tardío, plan cerrado, plan nuevo tras otro).
- App, JVM: `GlucoseAlertServiceTest.aButtonTakesItsNoticeAwayAlsoWhenTheStoreFails`,
  `GlucoseAlertServiceTest.anAnsweredEpisodeOffersNoButtonItAlreadyAnswered`,
  `DualDeliveryTest` (texto del aviso sin «recalcular»),
  `BackupRegistryCoverageTest` (`dual-reminder` fuera de la copia, ADR 0070).
- Dispositivo (ajustadas, no ejecutadas): `ActivityDeviceTest.inicioShowsThePendingSecondDoseOfADualPlan`
  (sin `dual:recalculate`) y `GlucoseAlertDeviceTest` (pospuesto sin «30 min»).
- Sin el teléfono no se ha comprobado: que el aviso llegue con una lectura real
  tras una alarma retrasada o perdida, ni que la notificación desaparezca al
  pulsar sus botones en el Pixel.

## Reversión

Revertir los commits. El archivo de preferencias `dual-reminder` solo guarda un
identificador de plan y una versión anterior lo ignora.
