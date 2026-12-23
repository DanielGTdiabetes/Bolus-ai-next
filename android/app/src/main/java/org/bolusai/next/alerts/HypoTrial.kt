package org.bolusai.next.alerts

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import org.bolusai.next.R

/** Local presentation only. Never creates a glucose reading, episode or clinical action. */
internal object HypoTrial {
    const val ACTION = "org.bolusai.next.alerts.TRIAL"
    const val STOP = "$ACTION.STOP"
    const val END = "$ACTION.END"
    const val BODY = "Prueba de hipoglucemia. Este aviso no indica una bajada real."
    const val TIMEOUT = 20000L
    private const val ID = 751930
    private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    private var armed = false
    private val main by lazy { Handler(Looper.getMainLooper()) }

    fun eligible(enabled: Boolean, full: Boolean, saved: Boolean, selected: Boolean, busy: Boolean) =
        enabled && full && saved == selected && !busy

    @Synchronized fun cancel(app: Context) {
        armed = false
        main.removeCallbacksAndMessages(null)
        app.getSystemService(NotificationManager::class.java).cancel(ACTION, ID)
        HypoAlertActivity.closeTrial()
    }

    private fun ready(app: Context, loud: Boolean): Boolean {
        val manager = app.getSystemService(NotificationManager::class.java)
        val switch = GlucoseAlerts.fullScreenSwitch(app)
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(HypoFullScreen.channelId(loud))?.importance != NotificationManager.IMPORTANCE_NONE &&
            eligible(GlucoseAlerts.service(app).enabled(), switch.enabled, switch.insistent, loud,
                manager.activeNotifications.any { it.id == AndroidAlertNotices.NOTICE_ID || it.tag == ACTION })
    }

    @Synchronized fun arm(app: Context, loud: Boolean) {
        if (GlucoseAlertStorageGuard.active) return
        if (armed) {
            armed = false
            main.removeCallbacksAndMessages(null)
            Toast.makeText(app, "Prueba cancelada", Toast.LENGTH_SHORT).show()
            return
        }
        if (!runCatching { ready(app, loud) }.getOrDefault(false)) {
            Toast.makeText(app, "Revisa los permisos, guarda los avisos activos y comprueba que no haya otra alerta.",
                Toast.LENGTH_LONG).show()
            return
        }
        armed = true
        Toast.makeText(app, "Bloquea el móvil. Prueba en 10 segundos. Vuelve a pulsar para cancelar.",
            Toast.LENGTH_LONG).show()
        val at = SystemClock.elapsedRealtime()
        main.postDelayed({
            runCatching { post(app, loud, at) }.onFailure {
                Toast.makeText(app, "No se pudo mostrar la prueba", Toast.LENGTH_LONG).show()
            }
        }, 10000)
    }

    @Synchronized private fun post(app: Context, loud: Boolean, at: Long) {
        if (!armed) return
        armed = false
        if (SystemClock.elapsedRealtime() - at > 20000 || !ready(app, loud)) return
        val manager = app.getSystemService(NotificationManager::class.java)
        val channel = HypoFullScreen.channel(manager, loud)
        val intent = Intent(app, HypoAlertActivity::class.java).setAction(ACTION)
            .putExtra(END, SystemClock.elapsedRealtime() + TIMEOUT)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        val screen = PendingIntent.getActivity(app, ID, intent, FLAGS)
        val stop = PendingIntent.getBroadcast(app, ID,
            Intent(app, GlucoseAlertReceiver::class.java).setAction(STOP), FLAGS)
        val notice = Notification.Builder(app, channel.id).setSmallIcon(R.drawable.ic_notice)
            .setContentTitle("SIMULACIÓN · Hipoglucemia").setContentText(BODY)
            .setCategory(Notification.CATEGORY_ALARM).setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(screen).setFullScreenIntent(screen, true).setOngoing(loud)
            .addAction(Notification.Action.Builder(null, "Entendido", stop).build())
            .setTimeoutAfter(TIMEOUT).build()
        if (loud) notice.flags = notice.flags or Notification.FLAG_INSISTENT
        manager.notify(ACTION, ID, notice)
    }
}
