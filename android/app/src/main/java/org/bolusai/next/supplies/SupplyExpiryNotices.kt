package org.bolusai.next.supplies

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.bolusai.next.MainActivity
import org.bolusai.next.R
import org.bolusai.next.status.TechnicalLog
import org.bolusai.next.suggestions.IsfSuggestionNotices
import org.bolusai.next.ui.SupplyExpiryText
import org.bolusai.next.ui.SupplyText
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.DiagnosticSources
import org.bolusai.supplies.ExpiryDeclaration
import org.bolusai.supplies.ExpiryItem
import org.bolusai.supplies.ExpiryRules
import org.bolusai.supplies.ExpiryState
import org.bolusai.supplies.SupplyAppendOutcome
import org.bolusai.supplies.SupplyClock
import org.bolusai.supplies.SupplyLog
import org.bolusai.supplies.SupplyRead
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

/** The rules of [ExpiryRules] at one instant and in the zone of the phone. Pure: testable on the JVM. */
internal data class SupplyExpirySchedule(val today: String, val notifyNow: List<ExpiryItem>, val nextAlarmMs: Long?) {
    companion object {
        /**
         * The hour is the one of the wall clock of each day, so summer time does not move it; an hour the day skips is
         * the next one it has. After a trip the alarm still set for the old zone looks here again with the new day.
         */
        fun of(nowMs: Long, zone: ZoneId, state: ExpiryState): SupplyExpirySchedule {
            fun hourOf(day: LocalDate) = day.atTime(ExpiryRules.NOTICE_HOUR, 0).atZone(zone).toInstant().toEpochMilli()
            val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            val step = ExpiryRules.step(state, today.toString(), hourReached = nowMs >= hourOf(today))
            return SupplyExpirySchedule(today.toString(), step.notifyNow, step.nextDay?.let { hourOf(LocalDate.parse(it)) })
        }
    }
}

/** One run of the notices, without Android: what was given, what failed and when to look again. */
internal data class SupplyExpiryRun(val state: ExpiryState, val today: String, val given: List<ExpiryItem>,
                                    val waiting: List<ExpiryItem>, val failure: String?, val nextAlarmMs: Long?)

internal object SupplyExpiryDelivery {
    /**
     * Gives the notices due at [nowMs]. Each one is recorded before [show], so it is never given twice in a day; with
     * the notifications off ([allowed] false) nothing is recorded, and it is given if they are allowed that same day.
     */
    fun run(nowMs: Long, zone: ZoneId, log: SupplyLog, allowed: Boolean, show: (ExpiryItem, ExpiryDeclaration) -> Unit):
        SupplyExpiryRun? {
        val state = (log.read() as? SupplyRead.Available)?.state?.expiry ?: return null
        val plan = SupplyExpirySchedule.of(nowMs, zone, state)
        if (!allowed) return SupplyExpiryRun(state, plan.today, emptyList(), plan.notifyNow, null, plan.nextAlarmMs)
        val given = mutableListOf<ExpiryItem>()
        var failure: String? = null
        for (item in plan.notifyNow) {
            when (val outcome = log.expiryNoticed(item, plan.today)) {
                SupplyAppendOutcome.Appended -> { show(item, state.of(item)); given += item }
                // Another run gave it a moment before.
                SupplyAppendOutcome.Replayed -> Unit
                is SupplyAppendOutcome.Rejected -> failure = outcome.code
            }
        }
        return SupplyExpiryRun(state, plan.today, given, emptyList(), failure, plan.nextAlarmMs)
    }
}

/**
 * The local notices of what expires in Suministros (ADR 0118). One evaluation runs on its own worker when Next is
 * opened, after each «Guardar» of Suministros and when its alarm fires. The alarm is inexact and needs no extra
 * permission; it is lost when the phone restarts and opening Next sets it again. The notice names the item and its
 * dates and opens Suministros: it never says whether to keep using it, and nothing here reaches Bolo or leaves the
 * phone. Instrumentation never runs it.
 */
internal object SupplyExpiryNotices {
    const val CHANNEL = "supplies-expiry"
    const val ACTION_CHECK = "org.bolusai.next.action.CHECK_SUPPLY_EXPIRY"
    private const val TAG_PREFIX = "supplies-expiry:"
    private const val NOTICE_ID = 118

    private val worker = Executors.newSingleThreadExecutor()

    /** One evaluation off the caller's thread, then the alarm. Never during instrumentation; never throws. */
    fun check(context: Context, done: (() -> Unit)? = null) {
        if (SupplyStorageGuard.active) { done?.invoke(); return }
        val app = context.applicationContext
        worker.execute {
            val now = System.currentTimeMillis()
            try {
                run(app, now)
            } catch (_: RuntimeException) {
                // Nothing is claimed; the next run tries again and Suministros shows the days left.
                note(app, DiagnosticOutcome.FAILED, "supplies_expiry.run_failed", now)
            } finally {
                done?.invoke()
            }
        }
    }

    private fun run(app: Context, now: Long) {
        // Without the file nothing was ever noted; looking does not create it.
        if (!app.getDatabasePath(SqliteSupplyStore.DATABASE_NAME).exists()) return
        val manager = app.getSystemService(NotificationManager::class.java)
        MainActivity.supplyStore(app).use { store ->
            val log = SupplyLog(store, SupplyClock { now }, IsfSuggestionNotices.writer(app))
            val run = SupplyExpiryDelivery.run(now, ZoneId.systemDefault(), log, manager.areNotificationsEnabled()) { item, declared ->
                notify(app, manager, item, declared)
            } ?: return note(app, DiagnosticOutcome.FAILED,
                (log.read() as? SupplyRead.Failed)?.code ?: "supplies_expiry.read_failed", now)
            keepOnly(manager, run)
            schedule(app, run.nextAlarmMs)
            when {
                run.failure != null -> note(app, DiagnosticOutcome.FAILED, run.failure, now)
                run.given.isNotEmpty() -> note(app, DiagnosticOutcome.OK, "supplies_expiry.notified", now)
                run.waiting.isNotEmpty() -> note(app, DiagnosticOutcome.SKIPPED, "supplies_expiry.notifications_off", now)
            }
        }
    }

    private fun note(context: Context, outcome: DiagnosticOutcome, code: String, now: Long) {
        TechnicalLog.record(context, DiagnosticSources.SUPPLIES_EXPIRY, outcome, code, now)
    }

    private fun schedule(context: Context, at: Long?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val check = PendingIntent.getBroadcast(context, 0,
            Intent(context, SupplyExpiryReceiver::class.java).setAction(ACTION_CHECK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if (at == null) alarms.cancel(check) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, check)
    }

    /** The day is part of the tag, so a notice of an insulin already replaced is told from the one of the new. */
    private fun tag(item: ExpiryItem, declared: ExpiryDeclaration) = "$TAG_PREFIX${item.key}:${declared.dueDay}"

    /** Withdraws the notices on screen that no longer say what is noted. */
    private fun keepOnly(manager: NotificationManager, run: SupplyExpiryRun) {
        val standing = ExpiryItem.entries.filter { ExpiryRules.stands(run.state, it, run.today) }.map { tag(it, run.state.of(it)) }
        manager.activeNotifications.filter { it.tag?.startsWith(TAG_PREFIX) == true && it.tag !in standing }
            .forEach { manager.cancel(it.tag, it.id) }
    }

    private fun notify(context: Context, manager: NotificationManager, item: ExpiryItem, declared: ExpiryDeclaration) {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, SupplyExpiryText.CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT).apply { description = SupplyExpiryText.CHANNEL_ABOUT })
        val open = Intent(context, MainActivity::class.java).setAction(SupplyNotifier.ACTION_OPEN_SUPPLIES)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val text = SupplyExpiryText.notice(item, declared)
        manager.notify(tag(item, declared), NOTICE_ID, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(SupplyText.NOTICE_TITLE)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(PendingIntent.getActivity(context, 1, open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build())
    }
}

/** Receives only the app's own alarm: not exported and without an intent filter. */
class SupplyExpiryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (SupplyStorageGuard.active || intent.action != SupplyExpiryNotices.ACTION_CHECK) return
        val pending = goAsync()
        SupplyExpiryNotices.check(context) { pending.finish() }
    }
}
