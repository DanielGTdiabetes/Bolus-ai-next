package org.bolusai.next.doses

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.bolusai.engine.candidate.DualSplitRules
import org.bolusai.insulin.DualPlan
import org.bolusai.insulin.DualPlanRead
import org.bolusai.next.MainActivity
import org.bolusai.next.R
import org.bolusai.next.status.TechnicalLog
import org.bolusai.next.ui.DualText
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.DiagnosticSources

/**
 * The local reminder of the second dose of a dual plan (ADR 0038), in place of the message Legacy sends through
 * Telegram. One alarm for the pending plan, inexact and without any extra permission; when it fires the plan is read
 * again and the notice is shown only if that same plan is still pending. Nothing leaves the phone and nothing is
 * noted: the notice only opens Inicio. An alarm is lost when the phone restarts; opening Next sets it again.
 */
internal object DualReminder {
    const val CHANNEL = "dual-second-dose"
    const val EXTRA_PLAN = "org.bolusai.next.extra.DUAL_PLAN"
    private const val NOTICE_TAG = "dual-second-dose"

    private fun pending(context: Context, planId: String?): PendingIntent = PendingIntent.getBroadcast(context, 0,
        Intent(context, DualReminderReceiver::class.java).putExtra(EXTRA_PLAN, planId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** Sets the alarm of [plan], replacing any other; null, or instrumentation, cancels it and clears the notice. */
    fun sync(context: Context, plan: DualPlan?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        if (plan == null || DualPlanStorageGuard.active) {
            alarms.cancel(pending(context, null))
            context.getSystemService(NotificationManager::class.java).cancel(NOTICE_TAG, 0)
            return
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, plan.dueAtEpochMs, pending(context, plan.opened.eventId))
    }

    fun notify(context: Context, plan: DualPlan) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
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
            .setAutoCancel(true)
            .build())
    }

    const val ACTION_OPEN_HOME = "org.bolusai.next.action.OPEN_SECOND_DOSE"
}

/** Receives only the app's own alarm: not exported and without an intent filter. */
class DualReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (DualPlanStorageGuard.active) return
        val planId = intent.getStringExtra(DualReminder.EXTRA_PLAN) ?: return
        val plan = try {
            SqliteDualPlans(context).use { store ->
                (store.read() as? DualPlanRead.Available)?.state
                    ?.pending(System.currentTimeMillis(), DualSplitRules.LEGACY_PLAN_EXPIRY_MS)
            }
        } catch (_: RuntimeException) {
            TechnicalLog.record(context, DiagnosticSources.DUAL_REMINDER, DiagnosticOutcome.FAILED, "dual_reminder.read_failed")
            return
        }
        // Given, cancelled, expired or replaced since the alarm was set: nothing is said. ADR 0065: Estado shows the run.
        if (plan != null && plan.opened.eventId == planId) {
            DualReminder.notify(context, plan)
            TechnicalLog.record(context, DiagnosticSources.DUAL_REMINDER, DiagnosticOutcome.OK, "dual_reminder.notified")
        } else TechnicalLog.record(context, DiagnosticSources.DUAL_REMINDER, DiagnosticOutcome.SKIPPED, "dual_reminder.plan_closed")
    }
}
