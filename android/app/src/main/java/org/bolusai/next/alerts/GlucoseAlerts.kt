package org.bolusai.next.alerts

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.engine.alerts.AlertAction
import org.bolusai.engine.alerts.AlertAgainReason
import org.bolusai.engine.alerts.AlertEpisode
import org.bolusai.engine.alerts.AlertGlucose
import org.bolusai.engine.alerts.AlertInput
import org.bolusai.engine.alerts.AlertIob
import org.bolusai.engine.alerts.AlertKind
import org.bolusai.engine.alerts.AlertMeal
import org.bolusai.engine.alerts.AlertMeals
import org.bolusai.engine.alerts.AlertReading
import org.bolusai.engine.alerts.CandidateGlucoseAlertRules
import org.bolusai.meallog.MealLogRead
import org.bolusai.next.MainActivity
import org.bolusai.next.R
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.exercise.ExerciseLowAlert
import org.bolusai.next.glucose.dexcom.readDexcomScreen
import org.bolusai.next.profile.AndroidTimeZoneRules
import org.bolusai.next.rescue.RescueActivity
import org.bolusai.next.rescue.RescueText
import org.bolusai.next.ui.GlucoseAlertText
import org.bolusai.profile.ProfileGateState
import org.bolusai.next.status.TechnicalLog
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.DiagnosticSources
import java.math.BigDecimal
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Pure conversion of what the phone already reads into the input of the alerts (ADR 0053). Nothing is filled in: a
 * source that cannot be read stays unavailable with its cause, an IOB that is blocked stays unknown, never `0 U`, and
 * meals that cannot be read stay unknown, never "no meal".
 */
internal object GlucoseAlertInputs {
    const val MEAL_CARBS_UNREADABLE = "glucose_alerts.meal_carbs_unreadable"
    const val READ_FAILED = "glucose_alerts.input_read_failed"

    /** The stored readings of the window, as Inicio's chart reads them: no value is predicted or filled. */
    fun glucose(chart: GlucoseChartPresentation): AlertGlucose = when (chart) {
        is GlucoseChartPresentation.Unavailable -> AlertGlucose.Unavailable(chart.cause.code)
        is GlucoseChartPresentation.Series ->
            AlertGlucose.Readings(chart.points.map { AlertReading(it.measuredAtEpochMs, it.valueMgDl) })
    }

    /**
     * Every meal in force with its stated carbohydrates; one that cannot be read makes the whole list unknown. ADR 0113:
     * the rescue of a low glucose is left out, so the rise it is meant to cause never asks for a review after a meal.
     */
    fun meals(read: MealLogRead): AlertMeals = when (read) {
        is MealLogRead.Failed -> AlertMeals.Unknown(read.code)
        is MealLogRead.Available -> try {
            AlertMeals.Known(read.state.meals.filterNot { it.rescue }.map { meal ->
                val grams = meal.carbsText.toBigDecimalOrNull()?.takeIf { it.signum() >= 0 }
                    ?: return AlertMeals.Unknown(MEAL_CARBS_UNREADABLE)
                AlertMeal(meal.eventId, meal.takenAtEpochMs, grams.toDouble())
            })
        } catch (_: IllegalArgumentException) {
            AlertMeals.Unknown(MEAL_CARBS_UNREADABLE)
        }
    }

    private fun String.toBigDecimalOrNull(): BigDecimal? = try { BigDecimal(this) } catch (_: NumberFormatException) { null }

    /**
     * Reads the phone's own stores at [nowEpochMs]: the Dexcom log of the last hour, the IOB from the settings and the
     * dose ledger as Bolo computes it, and the meal log. Any failure stays a failure of that input only.
     */
    fun read(context: Context, nowEpochMs: Long): AlertInput {
        val glucose = try {
            glucose(readDexcomScreen(context, nowEpochMs, windowMs = CandidateGlucoseAlertRules.WINDOW_MS).chart)
        } catch (_: RuntimeException) {
            AlertGlucose.Unavailable(READ_FAILED)
        }
        val iob = try {
            val profile = MainActivity.profileRepository(context).use { ProfileGateState.of(it.readRecord(), AndroidTimeZoneRules) }
            val doses = MainActivity.doseLedger(context).use { it.read() }
            TestCalculation.alertIob(TestCalculation.iob(nowEpochMs, profile, doses))
        } catch (_: RuntimeException) {
            AlertIob.Unknown(READ_FAILED)
        }
        val meals = try {
            meals(MainActivity.mealLogStore(context).use { it.read() })
        } catch (_: RuntimeException) {
            AlertMeals.Unknown(READ_FAILED)
        }
        // ADR 0115: null, today's rules, with the switch off, without recent exercise or with an unreadable log.
        val raisedLow = ExerciseLowAlert.raisedLowMgDl(ExerciseLowAlert.read(context, nowEpochMs))
        return AlertInput(nowEpochMs, glucose, iob, meals, raisedLow)
    }
}

/**
 * The phone's notices of the alerts (ADR 0053), in place of bolus_ai's Telegram message: the same title, text and three
 * buttons. One notice per episode, tagged with its id. Nothing leaves the phone. During instrumentation nothing is shown.
 */
internal class AndroidAlertNotices(
    private val context: Context,
    /** ADR 0098: the switch «Aviso a pantalla completa», read when a notice is shown. */
    private val fullScreen: () -> Boolean = { false },
) : AlertNotices {
    private val manager = context.getSystemService(NotificationManager::class.java)

    override fun show(episode: AlertEpisode, iob: AlertIob) = show(episode, GlucoseAlertText.message(episode, iob))

    /** ADR 0114: the same notice, normal or full screen, with why it is back before its text. */
    override fun showAgain(episode: AlertEpisode, iob: AlertIob, reason: AlertAgainReason) =
        show(episode, GlucoseAlertText.again(reason) + " " + GlucoseAlertText.message(episode, iob))

    override fun showSilently(episode: AlertEpisode, iob: AlertIob) =
        show(episode, GlucoseAlertText.message(episode, iob), silent = true)

    private fun show(episode: AlertEpisode, text: String, silent: Boolean = false) {
        if (GlucoseAlertStorageGuard.active || !manager.areNotificationsEnabled()) return
        // ADR 0098: only the risk of hypoglycaemia with the switch on changes how the notice looks; with it off or for
        // any other episode the notice is the one of ADR 0053, on the same channel, unchanged.
        val full = HypoFullScreen.wanted(episode, try { fullScreen() } catch (_: RuntimeException) { false })
        val loud = full && runCatching { GlucoseAlerts.fullScreenSwitch(context).insistent }.getOrDefault(false)
        // A real notice takes precedence even if Android cannot withdraw the simulation.
        runCatching { HypoTrial.cancel(context) }
        if (full) {
            HypoFullScreen.channel(manager, loud)
        } else {
            manager.createNotificationChannel(NotificationChannel(GlucoseAlerts.CHANNEL, GlucoseAlertText.CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH).apply { description = GlucoseAlertText.CHANNEL_ABOUT })
        }
        val open = Intent(context, MainActivity::class.java).setAction(GlucoseAlerts.ACTION_OPEN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val title = GlucoseAlertText.noticeTitle(episode)
        val builder = Notification.Builder(context, if (full) HypoFullScreen.channelId(loud) else GlucoseAlerts.CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(if (full) Notification.CATEGORY_ALARM else Notification.CATEGORY_STATUS)
            .setContentIntent(PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
        // ADR 0122: Android mutes a member of a group whose alerts belong to its summary; the channel stays the user's.
        if (silent) builder.setGroup(SILENT_GROUP).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
        if (full) {
            if (loud) builder.setAutoCancel(false).setOngoing(true)
                .setContentIntent(HypoAlertActivity.pendingIntent(context, episode.id, title, text))
            builder.setVisibility(Notification.VISIBILITY_PUBLIC)
                .setFullScreenIntent(HypoAlertActivity.pendingIntent(context, episode.id, title, text), true)
        }
        // ADR 0113: Android shows three buttons at most. A risk of hypoglycaemia offers «He tomado hidratos» in the place of
        // «Descartar», which stays in the full screen and in Compañero.
        val rescue = episode.kind == AlertKind.HYPO_RISK
        if (rescue) builder.addAction(Notification.Action.Builder(null, RescueText.TITLE,
            RescueActivity.pendingIntent(context, episode.id)).build())
        for (action in GlucoseAlertText.noticeActions(rescue)) {
            builder.addAction(Notification.Action.Builder(null, GlucoseAlertText.action(action),
                GlucoseAlerts.actionIntent(context, episode.id, action)).build())
        }
        manager.notify(episode.id, NOTICE_ID, builder.build().apply { if (loud) flags = flags or Notification.FLAG_INSISTENT })
    }

    override fun keepOnly(keep: Set<String>) {
        if (GlucoseAlertStorageGuard.active) return
        manager.activeNotifications.filter { it.id == NOTICE_ID && it.notification.channelId in CHANNELS && it.tag !in keep }
            .forEach { manager.cancel(it.tag, it.id) }
        HypoAlertActivity.closeUnless(keep)
    }

    override fun withdraw(episodeId: String) {
        if (GlucoseAlertStorageGuard.active) return
        manager.cancel(episodeId, NOTICE_ID)
        HypoAlertActivity.close(episodeId)
    }

    companion object {
        const val NOTICE_ID = 49
        const val SILENT_GROUP = "glucose-alerts-silent"
        private val CHANNELS = setOf(GlucoseAlerts.CHANNEL, HypoFullScreen.CHANNEL, HypoFullScreen.ALARM)
    }
}

/**
 * Composition of the alerts on Android (ADR 0053). An evaluation runs after every reading the Dexcom receiver takes in
 * and when its alarm fires, on one worker thread, so a failure never reaches the receiver. The alarm is inexact and
 * needs no extra permission; it is set again after every evaluation while the alerts are on, so stale data, repeats and
 * the end of a snooze are seen when readings stop. It is lost when the phone restarts; opening Next sets it again.
 */
internal object GlucoseAlerts {
    const val CHANNEL = "glucose-alerts"
    const val ACTION_OPEN = "org.bolusai.next.action.OPEN_GLUCOSE_ALERTS"
    const val ACTION_CHECK = "org.bolusai.next.action.CHECK_GLUCOSE_ALERTS"
    const val ACTION_ACT = "org.bolusai.next.action.ACT_ON_GLUCOSE_ALERT"
    const val EXTRA_EPISODE = "org.bolusai.next.extra.ALERT_EPISODE"
    const val EXTRA_ACTION = "org.bolusai.next.extra.ALERT_ACTION"

    /**
     * Legacy evaluates every 5 minutes (`backend/app/jobs.py`, the `CronTrigger` of `guardian_check`, every fifth
     * minute). Next also evaluates on every reading; this only spaces the alarm when none arrives. Technical, not a
     * clinical limit.
     */
    const val CHECK_INTERVAL_MS = 300_000L

    /** ADR 0122: one for the process, because Compañero answers outside [worker]. */
    private val turn = AlertTurn()

    private val worker = Executors.newSingleThreadExecutor()

    /** Process-local test seam for the store of Compañero; production uses the app database. */
    @Volatile var storeFactory: ((Context) -> GlucoseAlertStore)? = null

    fun store(context: Context): GlucoseAlertStore = storeFactory?.invoke(context)
        ?: if (GlucoseAlertStorageGuard.active) UnavailableGlucoseAlertStore else SqliteGlucoseAlertStore(context)

    /** Process-local test seam for the switch «Aviso a pantalla completa» (ADR 0098). */
    @Volatile var fullScreenSwitchFactory: ((Context) -> FullScreenAlertSwitch)? = null

    /**
     * The switch of ADR 0098. During instrumentation a missing synthetic switch gives one that is off and forgets, so
     * no test reads or changes the switch of the installed app.
     */
    fun fullScreenSwitch(context: Context): FullScreenAlertSwitch = fullScreenSwitchFactory?.invoke(context)
        ?: if (GlucoseAlertStorageGuard.active) VolatileFullScreenAlertSwitch() else StoredFullScreenAlertSwitch(context)

    fun service(context: Context): GlucoseAlertService {
        val app = context.applicationContext
        return GlucoseAlertService({ store(app) }, { now -> GlucoseAlertInputs.read(app, now) },
            AndroidAlertNotices(app) { fullScreenSwitch(app).enabled }, ZoneId::systemDefault, turn) { UUID.randomUUID().toString() }
    }

    /** One evaluation off the caller's thread, then the alarm. Never during instrumentation; never throws. */
    fun check(context: Context, done: (() -> Unit)? = null) {
        if (GlucoseAlertStorageGuard.active) { done?.invoke(); return }
        val app = context.applicationContext
        worker.execute {
            try {
                val service = service(app)
                service.evaluate(System::currentTimeMillis)
                val enabled = service.enabled()
                schedule(app, enabled)
                // ADR 0065: «Estado» shows when the alerts last ran.
                if (enabled) TechnicalLog.record(app, DiagnosticSources.GLUCOSE_ALERTS, DiagnosticOutcome.OK, "glucose_alerts.evaluated")
            } catch (_: RuntimeException) {
                // The alerts stay as they were; Compañero shows the store's state when opened.
                TechnicalLog.record(app, DiagnosticSources.GLUCOSE_ALERTS, DiagnosticOutcome.FAILED, "glucose_alerts.run_failed")
            } finally {
                done?.invoke()
            }
        }
    }

    /**
     * A button of a notice, off the caller's thread. Never during instrumentation; never throws. The receiver has
     * already taken the notice away ([withdraw]); if the store cannot keep the answer, the technical log says so and
     * the answer waits in memory for the next change that is stored (ADR 0122).
     */
    fun act(context: Context, episodeId: String, action: AlertAction, done: () -> Unit) {
        if (GlucoseAlertStorageGuard.active) { done(); return }
        val app = context.applicationContext
        worker.execute {
            try {
                val read = service(app).act(episodeId, action, System.currentTimeMillis())
                if (read is GlucoseAlertRead.Failed) {
                    TechnicalLog.record(app, DiagnosticSources.GLUCOSE_ALERTS, DiagnosticOutcome.FAILED, read.code)
                }
            } catch (_: RuntimeException) {
                TechnicalLog.record(app, DiagnosticSources.GLUCOSE_ALERTS, DiagnosticOutcome.FAILED, ACT_FAILED)
            } finally {
                done()
            }
        }
    }

    /**
     * ADR 0113: a rescue was noted. A risk of hypoglycaemia still pending is answered as «Entendido», which starts the 15
     * minutes of ADR 0114; one already answered or postponed stays as the person left it.
     */
    fun rescued(context: Context) {
        if (GlucoseAlertStorageGuard.active) return
        val app = context.applicationContext
        worker.execute {
            try {
                val read = service(app).rescued(System.currentTimeMillis())
                if (read is GlucoseAlertRead.Failed) {
                    TechnicalLog.record(app, DiagnosticSources.GLUCOSE_ALERTS, DiagnosticOutcome.FAILED, read.code)
                }
            } catch (_: RuntimeException) {
                TechnicalLog.record(app, DiagnosticSources.GLUCOSE_ALERTS, DiagnosticOutcome.FAILED, ACT_FAILED)
            }
        }
    }

    /** ADR 0091: takes the notice of [episodeId] away at once, on the receiver's thread, before the store is touched. */
    fun withdraw(context: Context, episodeId: String) {
        if (GlucoseAlertStorageGuard.active) return
        context.getSystemService(NotificationManager::class.java).cancel(episodeId, AndroidAlertNotices.NOTICE_ID)
        HypoAlertActivity.close(episodeId)
    }

    const val ACT_FAILED = "glucose_alerts.act_failed"

    private fun checkIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(context, 0,
        Intent(context, GlucoseAlertReceiver::class.java).setAction(ACTION_CHECK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun actionIntent(context: Context, episodeId: String, action: AlertAction): PendingIntent =
        PendingIntent.getBroadcast(context, (episodeId + action.code).hashCode(),
            Intent(context, GlucoseAlertReceiver::class.java).setAction(ACTION_ACT)
                .putExtra(EXTRA_EPISODE, episodeId).putExtra(EXTRA_ACTION, action.code),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** Sets the next check while the alerts are on and cancels it otherwise. Never during instrumentation. */
    fun schedule(context: Context, enabled: Boolean) {
        if (GlucoseAlertStorageGuard.active) return
        val alarms = context.getSystemService(AlarmManager::class.java)
        if (!enabled) {
            alarms.cancel(checkIntent(context))
            return
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + CHECK_INTERVAL_MS,
            checkIntent(context))
    }
}

/** Receives only the app's own alarm and notice buttons: not exported and without an intent filter. */
class GlucoseAlertReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (GlucoseAlertStorageGuard.active) return
        when (intent.action) {
            HypoTrial.STOP -> HypoTrial.cancel(context)
            GlucoseAlerts.ACTION_CHECK -> {
                val pending = goAsync()
                GlucoseAlerts.check(context) { pending.finish() }
            }
            GlucoseAlerts.ACTION_ACT -> {
                val id = intent.getStringExtra(GlucoseAlerts.EXTRA_EPISODE) ?: return
                val action = AlertAction.entries.firstOrNull { it.code == intent.getStringExtra(GlucoseAlerts.EXTRA_ACTION) }
                    ?: return
                // ADR 0091: the button visibly answers at once; the answer is stored afterwards on the worker.
                GlucoseAlerts.withdraw(context, id)
                val pending = goAsync()
                GlucoseAlerts.act(context, id, action) { pending.finish() }
            }
        }
    }
}
