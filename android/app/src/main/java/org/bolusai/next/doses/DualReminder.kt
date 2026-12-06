package org.bolusai.next.doses

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import org.bolusai.engine.candidate.DualSplitRules
import org.bolusai.insulin.DualPlan
import org.bolusai.insulin.DualReminderDecision
import org.bolusai.insulin.DualReminderRules
import org.bolusai.next.MainActivity
import org.bolusai.next.R
import org.bolusai.next.status.TechnicalLog
import org.bolusai.next.ui.DualText
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.DiagnosticSources
import java.util.concurrent.Executors

/**
 * Which plan was already reminded (ADR 0091). Not clinical: it holds one plan id, never an amount or an instant.
 * [read] is null when no plan was reminded; [write] answers whether the id was kept.
 */
internal interface DualReminderRecord {
    fun read(): String?
    fun write(planId: String): Boolean
}

/** Production record: one private preferences file of the app, left out of the local backup (ADR 0070). */
internal class PreferencesDualReminderRecord(context: Context) : DualReminderRecord {
    private val preferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun read(): String? = preferences.getString(KEY, null)

    /** Written synchronously, then read back: kept only when the file holds the id now. */
    override fun write(planId: String): Boolean {
        preferences.edit(commit = true) { putString(KEY, planId) }
        return preferences.getString(KEY, null) == planId
    }

    companion object {
        const val FILE = "dual-reminder"
        const val KEY = "notified_plan"
    }
}

/**
 * The local reminder of the second dose of a dual plan (ADR 0038, ADR 0091), in place of the message Legacy sends
 * through Telegram. A check reads the record and decides with [DualReminderRules]: it sets one inexact alarm, without
 * any extra permission, at the due instant of the pending plan; once the plan falls due it shows the notice once and
 * records the plan as reminded. The check runs when the alarm fires, with every reading the Dexcom receiver takes in and
 * whenever Next is opened, so an alarm the system deferred or lost (a restart, a stopped app) is made up for by the next
 * reading. Nothing leaves the phone and nothing is noted: the notice only opens Inicio.
 */
internal object DualReminder {
    const val CHANNEL = "dual-second-dose"
    const val ACTION_OPEN_HOME = "org.bolusai.next.action.OPEN_SECOND_DOSE"
    private const val NOTICE_TAG = "dual-second-dose"

    const val NOTIFIED = "dual_reminder.notified"
    const val RECORD_FAILED = "dual_reminder.record_failed"
    const val NOTICES_OFF = "dual_reminder.notices_off"
    const val RUN_FAILED = "dual_reminder.run_failed"

    private val worker = Executors.newSingleThreadExecutor()

    /** Process-local test seam for the record of the reminded plan; production uses the preferences file. */
    @Volatile var recordFactory: ((Context) -> DualReminderRecord)? = null

    private fun record(context: Context): DualReminderRecord = recordFactory?.invoke(context) ?: PreferencesDualReminderRecord(context)

    private fun alarm(context: Context): PendingIntent = PendingIntent.getBroadcast(context, 0,
        Intent(context, DualReminderReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** One check off the caller's thread. Never during instrumentation; never throws. */
    fun check(context: Context, done: (() -> Unit)? = null) {
        if (DualPlanStorageGuard.active) { done?.invoke(); return }
        val app = context.applicationContext
        worker.execute {
            val now = System.currentTimeMillis()
            try {
                run(app, now)
            } catch (_: RuntimeException) {
                // Nothing is claimed; the next reading or opening of Next checks again.
                note(app, DiagnosticOutcome.FAILED, RUN_FAILED, now)
            } finally {
                done?.invoke()
            }
        }
    }

    private fun run(app: Context, now: Long) {
        val read = MainActivity.dualPlanStore(app).use { it.read() }
        val record = record(app)
        val alarms = app.getSystemService(AlarmManager::class.java)
        when (val decision = DualReminderRules.decide(read, now, DualSplitRules.LEGACY_PLAN_EXPIRY_MS, record.read())) {
            // An unreadable record is not «no plan»: the alarm and any notice stay as they are.
            is DualReminderDecision.Unknown -> note(app, DiagnosticOutcome.FAILED, decision.code, now)
            DualReminderDecision.Clear -> {
                alarms.cancel(alarm(app))
                clear(app)
            }
            is DualReminderDecision.Wait -> {
                // A plan that is not due has no notice; one of a plan replaced by this one goes.
                clear(app)
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, decision.plan.dueAtEpochMs, alarm(app))
            }
            is DualReminderDecision.Notify -> {
                alarms.cancel(alarm(app))
                // Recorded before it is shown, so later checks never show it again. If the id cannot be kept the
                // notice is shown all the same, silently on repeats, and the log says why.
                if (!record.write(decision.plan.opened.eventId)) note(app, DiagnosticOutcome.FAILED, RECORD_FAILED, now)
                if (notify(app, decision.plan)) note(app, DiagnosticOutcome.OK, NOTIFIED, now)
                else note(app, DiagnosticOutcome.SKIPPED, NOTICES_OFF, now)
            }
            // Already reminded: the notice stays as the user left it.
            is DualReminderDecision.AlreadyNotified -> alarms.cancel(alarm(app))
        }
    }

    private fun clear(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTICE_TAG, 0)
    }

    private fun note(context: Context, outcome: DiagnosticOutcome, code: String, now: Long) {
        TechnicalLog.record(context, DiagnosticSources.DUAL_REMINDER, outcome, code, now)
    }

    /** Shows the notice of [plan]; false when Android has the notices of Next turned off. */
    private fun notify(context: Context, plan: DualPlan): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return false
        manager.createNotificationChannel(NotificationChannel(CHANNEL, DualText.CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH)
            .apply { description = DualText.CHANNEL_ABOUT })
        val open = Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val text = DualText.reminderText(plan.opened.laterUnitsText)
        manager.notify(NOTICE_TAG, 0, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(DualText.REMINDER_TITLE)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build())
        return true
    }
}

/** Receives only the app's own alarm: not exported and without an intent filter. */
class DualReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (DualPlanStorageGuard.active) return
        val pending = goAsync()
        DualReminder.check(context) { pending.finish() }
    }
}
