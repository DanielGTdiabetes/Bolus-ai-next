package org.bolusai.next.alerts

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import org.bolusai.engine.alerts.AlertEpisode
import org.bolusai.engine.alerts.AlertKind
import org.bolusai.engine.alerts.AlertStatus
import org.bolusai.next.ui.GlucoseAlertText

/**
 * The switch «Aviso a pantalla completa» (ADR 0098). Born off; a value that is absent is off. It lives in a private
 * preferences file of this phone, outside `glucose-alerts.db` and outside the local backup, so a restored phone starts
 * with it off and the user turns it on again.
 */
internal interface FullScreenAlertSwitch {
    val enabled: Boolean
    val insistent: Boolean get() = false
    fun save(enabled: Boolean, insistent: Boolean): Boolean = set(enabled)

    /** Returns false when the choice could not be stored; the switch then keeps its earlier value. */
    fun set(enabled: Boolean): Boolean
}

/** The switch of the installed app, in its private preferences. */
internal class StoredFullScreenAlertSwitch(context: Context) : FullScreenAlertSwitch {
    private val preferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override val enabled: Boolean get() = preferences.getBoolean(KEY, false)

    @SuppressLint("UseKtx") // The KTX form drops the result of commit(); a switch that was not stored must say so.
    override fun set(enabled: Boolean): Boolean = preferences.edit().putBoolean(KEY, enabled).commit()

    override val insistent: Boolean get() = preferences.getBoolean("insistent", false)

    @SuppressLint("UseKtx")
    override fun save(enabled: Boolean, insistent: Boolean): Boolean =
        preferences.edit().putBoolean(KEY, enabled).putBoolean("insistent", insistent).commit()

    companion object {
        const val FILE = "glucose-alert-full-screen"
        const val KEY = "enabled"
    }
}

/** A switch that forgets: what instrumentation gets, so no test reads or changes the switch of the installed app. */
internal class VolatileFullScreenAlertSwitch(@Volatile private var value: Boolean = false) : FullScreenAlertSwitch {
    override val enabled: Boolean get() = value

    override fun set(enabled: Boolean): Boolean {
        value = enabled
        return true
    }
}

/**
 * The full-screen notice of the risk of hypoglycaemia (ADR 0098). It changes how the notice the alerts already decided
 * to show looks, never when it is shown: the episode, its thresholds, quiet hours, snooze, repeats and buttons are the
 * engine's and the use case's, unchanged.
 */
internal object HypoFullScreen {
    /**
     * Its own channel: the vibration and the sound of a channel cannot be changed by the app once it exists, so the
     * notice of every other episode keeps [GlucoseAlerts.CHANNEL] as it was.
     */
    const val ALARM = "hypo-insistent"
    fun channelId(insistent: Boolean) = if (insistent) ALARM else CHANNEL

    const val CHANNEL = "glucose-alerts-full-screen"

    /**
     * The vibration of the channel: half a second on, a quarter off, twice. A presentation constant of the notice, not a
     * clinical parameter; the system plays it once per notice, as with any channel.
     */
    val VIBRATION = longArrayOf(0L, 500L, 250L, 500L)

    /** Only the risk of hypoglycaemia, and only with the switch on. Every other episode keeps its usual notice. */
    fun wanted(episode: AlertEpisode, switchOn: Boolean): Boolean = switchOn && episode.kind == AlertKind.HYPO_RISK

    /**
     * Whether [read] still has [id] pending (open or notified, the episodes that keep a notice) with the alerts on; null
     * when the store cannot say, and then the full screen stays: an unreadable store never hides this notice.
     */
    fun pending(read: GlucoseAlertRead, id: String): Boolean? {
        val data = (read as? GlucoseAlertRead.Available)?.data ?: return null
        if (data.preferences?.enabled != true) return false
        val status = data.episodes.firstOrNull { it.id == id }?.status ?: return false
        return status == AlertStatus.OPEN || status == AlertStatus.NOTIFIED
    }

    /** Creates the channel if needed: high importance, vibration, no sound, shown in full on the lock screen. */
    fun channel(manager: NotificationManager, insistent: Boolean = false): NotificationChannel {
        if (insistent) {
            manager.getNotificationChannel(ALARM)?.let { return it }
            val alarm = NotificationChannel(ALARM, "Hipoglucemia · alarma insistente",
                NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Tono repetido y vibración larga durante el aviso de hipoglucemia"
                val audio = android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_ALARM)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                setSound(android.net.Uri.Builder().scheme("android.resource").authority("org.bolusai.next")
                    .appendPath("raw").appendPath("hypo_chime").build(), audio)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 850, 200, 850, 200, 1200, 800)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(alarm)
            return manager.getNotificationChannel(ALARM) ?: alarm
        }
        manager.getNotificationChannel(CHANNEL)?.let { return it }
        val channel = NotificationChannel(CHANNEL, GlucoseAlertText.FULL_SCREEN_CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH).apply {
            description = GlucoseAlertText.FULL_SCREEN_CHANNEL_ABOUT
            setSound(null, null)
            enableVibration(true)
            vibrationPattern = VIBRATION
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
        return manager.getNotificationChannel(CHANNEL) ?: channel
    }

    /**
     * What Ajustes → Avisos says about the system while the switch is chosen. [fullScreenAllowed]: Android 14 and later
     * let the user withdraw the full-screen permission; without it the notice is a heads-up notification only.
     * [bypassesDnd]: whether the channel may pass «No molestar» and the bedtime mode; null when it is not known.
     */
    data class Access(val fullScreenAllowed: Boolean, val bypassesDnd: Boolean?)

    /** Reads [Access]; creates the channel so its settings can be opened, except during instrumentation. */
    fun access(context: Context, insistent: Boolean = false): Access {
        val manager = context.getSystemService(NotificationManager::class.java)
        val allowed = Build.VERSION.SDK_INT < 34 || manager.canUseFullScreenIntent()
        val channel = if (GlucoseAlertStorageGuard.active) manager.getNotificationChannel(channelId(insistent)) else channel(manager, insistent)
        return Access(allowed, channel?.canBypassDnd())
    }
}
