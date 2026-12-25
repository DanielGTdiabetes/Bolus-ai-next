package org.bolusai.next.basal

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalReminderRules
import org.bolusai.basal.BasalReminderStatus
import org.bolusai.basal.BasalReminderStep
import org.bolusai.basal.BasalReminderTime
import org.bolusai.next.MainActivity
import org.bolusai.next.R
import org.bolusai.next.status.TechnicalLog
import org.bolusai.next.ui.ReminderText
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.DiagnosticSources
import java.io.Closeable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** What the reminder store answers: the declared time (null = no reminder) or why it cannot be read. */
internal sealed interface ReminderRead {
    data class Available(val time: BasalReminderTime?) : ReminderRead
    data class Failed(val code: String) : ReminderRead
}

/**
 * The settings and the day status of the basal reminder (ADR 0051). Not clinical: an hour of the day and what the user
 * did with the notice, Legacy's `basal_daily_status`. Only the current values are kept, as every setting (ADR 0034).
 */
internal interface BasalReminderStore : Closeable {
    fun read(): ReminderRead

    /** Stores [time], or no reminder at all; returns null when stored, else a stable code. */
    fun save(time: BasalReminderTime?): String?
    fun status(day: String): BasalReminderStatus?
    fun setStatus(day: String, status: BasalReminderStatus): String?
}

internal object BasalReminderCodes {
    const val READ_FAILED = "basal_reminder.read_failed"
    const val WRITE_FAILED = "basal_reminder.write_failed"
    const val UNSUPPORTED_SCHEMA = "basal_reminder.unsupported_schema"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "basal_reminder.unavailable_in_instrumentation"
}

/**
 * Barrier for instrumentation. Once activated no code in the process may open the app's own `basal-reminder.db`, set a
 * real alarm or post a real notice. Production never activates it.
 */
internal object BasalReminderGuard {
    const val REAL_DATABASE_DENIED = "basal_reminder.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteBasalReminderStore.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** Store used when no synthetic one was injected during instrumentation: unknown, never «no reminder». */
internal object UnavailableBasalReminderStore : BasalReminderStore {
    override fun read(): ReminderRead = ReminderRead.Failed(BasalReminderCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun save(time: BasalReminderTime?) = BasalReminderCodes.UNAVAILABLE_IN_INSTRUMENTATION
    override fun status(day: String): BasalReminderStatus? = null
    override fun setStatus(day: String, status: BasalReminderStatus) = BasalReminderCodes.UNAVAILABLE_IN_INSTRUMENTATION
    override fun close() = Unit
}

internal object BasalReminderSchema {
    const val VERSION = 1

    val V1: List<String> = listOf(
        "CREATE TABLE reminder_settings (id INTEGER PRIMARY KEY CHECK (id = 1), " +
            "minute_of_day INTEGER CHECK (minute_of_day IS NULL OR minute_of_day BETWEEN 0 AND 1439))",
        "CREATE TABLE reminder_days (day TEXT PRIMARY KEY CHECK (length(day) = 10), " +
            "status TEXT NOT NULL CHECK (status IN ('asked', 'snoozed', 'dismissed')), at_ms INTEGER, " +
            "CHECK ((status = 'dismissed') = (at_ms IS NULL)))",
    )

    private val expected: Map<String, String?> by lazy {
        val db = SQLiteDatabase.create(null)
        try {
            V1.forEach(db::execSQL)
            objects(db)
        } finally {
            db.close()
        }
    }

    private fun objects(db: SQLiteDatabase): Map<String, String?> {
        val actual = HashMap<String, String?>()
        db.rawQuery("SELECT name, sql FROM sqlite_master", null).use {
            while (it.moveToNext()) actual[it.getString(0)] = if (it.isNull(1)) null else it.getString(1)
        }
        return actual.filterKeys { it != "android_metadata" && !it.startsWith("sqlite_autoindex_") }
    }

    fun matches(db: SQLiteDatabase): Boolean = objects(db) == expected
}

/** Device store of the reminder (`basal-reminder.db` v1). A foreign or later file is reported and left untouched. */
internal class SqliteBasalReminderStore(context: Context, name: String? = DATABASE_NAME) : BasalReminderStore {
    private class UnsupportedSchema : RuntimeException()

    init { BasalReminderGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, BasalReminderSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("basal_reminder.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            BasalReminderSchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!BasalReminderSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): ReminderRead = try {
        helper.readableDatabase.rawQuery("SELECT minute_of_day FROM reminder_settings WHERE id = 1", null).use {
            ReminderRead.Available(if (it.moveToFirst() && !it.isNull(0)) BasalReminderTime(it.getInt(0)) else null)
        }
    } catch (_: UnsupportedSchema) {
        ReminderRead.Failed(BasalReminderCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        ReminderRead.Failed(BasalReminderCodes.READ_FAILED)
    }

    override fun save(time: BasalReminderTime?): String? = write {
        insertWithOnConflict("reminder_settings", null, ContentValues().apply {
            put("id", 1)
            if (time == null) putNull("minute_of_day") else put("minute_of_day", time.minuteOfDay)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun status(day: String): BasalReminderStatus? = try {
        helper.readableDatabase.rawQuery("SELECT status, at_ms FROM reminder_days WHERE day = ?", arrayOf(day)).use {
            if (!it.moveToFirst()) null else when (it.getString(0)) {
                "asked" -> BasalReminderStatus.Asked(it.getLong(1))
                "snoozed" -> BasalReminderStatus.Snoozed(it.getLong(1))
                "dismissed" -> BasalReminderStatus.Dismissed
                else -> null
            }
        }
    } catch (_: RuntimeException) {
        null
    }

    override fun setStatus(day: String, status: BasalReminderStatus): String? = write {
        insertWithOnConflict("reminder_days", null, ContentValues().apply {
            put("day", day)
            when (status) {
                is BasalReminderStatus.Asked -> { put("status", "asked"); put("at_ms", status.atMs) }
                is BasalReminderStatus.Snoozed -> { put("status", "snoozed"); put("at_ms", status.untilMs) }
                BasalReminderStatus.Dismissed -> { put("status", "dismissed"); putNull("at_ms") }
            }
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun write(block: SQLiteDatabase.() -> Long): String? = try {
        if (helper.writableDatabase.block() < 0) BasalReminderCodes.WRITE_FAILED else null
    } catch (_: UnsupportedSchema) {
        BasalReminderCodes.UNSUPPORTED_SCHEMA
    } catch (_: RuntimeException) {
        BasalReminderCodes.WRITE_FAILED
    }

    override fun close() = helper.close()

    companion object {
        const val DATABASE_NAME = "basal-reminder.db"
    }
}

/** The instants of the declared time for the local day of [nowMs], in [zone]. */
internal data class ReminderWindow(val day: String, val dueMs: Long, val dayEndMs: Long, val dueTomorrowMs: Long) {
    companion object {
        fun of(nowMs: Long, zone: ZoneId, time: BasalReminderTime): ReminderWindow {
            val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            // The wall-clock time of that day, so a change of summer time keeps it at the declared hour.
            fun due(day: LocalDate) = day.atTime(time.minuteOfDay / 60, time.minuteOfDay % 60).atZone(zone).toInstant()
                .toEpochMilli()
            return ReminderWindow(today.toString(), due(today), today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
                due(today.plusDays(1)))
        }
    }
}

/**
 * The local basal reminder (ADR 0051), in place of bolus_ai's Telegram message. One inexact alarm without any extra
 * permission; when it fires the settings, the basal log and today's status are read again, and the notice is shown only
 * if today's basal is still not noted. The notice opens Basal; «15 min» and «Omitir hoy» are Legacy's buttons. An
 * alarm is lost when the phone restarts; opening Next sets it again. Nothing leaves the phone and nothing is noted.
 */
internal object BasalReminder {
    const val CHANNEL = "basal-reminder"
    const val ACTION_OPEN_BASAL = "org.bolusai.next.action.OPEN_BASAL"
    const val EXTRA_ACTION = "org.bolusai.next.extra.REMINDER_ACTION"
    const val FIRE = "fire"
    const val SNOOZE = "snooze"
    const val DISMISS = "dismiss"
    private const val NOTICE_TAG = "basal-reminder"

    private fun pending(context: Context, action: String): PendingIntent = PendingIntent.getBroadcast(context,
        action.hashCode(), Intent(context, BasalReminderReceiver::class.java).putExtra(EXTRA_ACTION, action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** The step at [now], from what is stored; null without a time or when something cannot be read. */
    fun step(now: Long, zone: ZoneId, store: BasalReminderStore, basal: BasalLogRead): Pair<ReminderWindow, BasalReminderStep>? {
        val time = (store.read() as? ReminderRead.Available)?.time ?: return null
        val state = (basal as? BasalLogRead.Available)?.state
        val window = ReminderWindow.of(now, zone, time)
        // An unreadable log is not «not taken»: it never triggers a notice, only waits for tomorrow.
        val taken = state == null || BasalReminderRules.takenOn(state, window.day)
        return window to BasalReminderRules.step(now, window.dueMs, window.dayEndMs, window.dueTomorrowMs, taken,
            store.status(window.day))
    }

    /** Sets the next alarm from what is stored, or cancels it; instrumentation never reaches the real alarm. */
    fun sync(context: Context, now: Long, store: BasalReminderStore, basal: BasalLogRead) {
        if (BasalReminderGuard.active) return
        val alarms = context.getSystemService(AlarmManager::class.java)
        val step = step(now, ZoneId.systemDefault(), store, basal)
        if (step == null) {
            alarms.cancel(pending(context, FIRE))
            clear(context)
            return
        }
        // A basal noted or dismissed today takes the notice away.
        if (step.second.nextAlarmMs >= step.first.dayEndMs) clear(context)
        // Only the receiver shows the notice: when one is due now, the alarm fires at once.
        val at = if (step.second.notifyNow) now else step.second.nextAlarmMs
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(context, FIRE))
    }

    fun clear(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTICE_TAG, 0)
    }

    fun notify(context: Context, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, ReminderText.CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH).apply { description = ReminderText.CHANNEL_ABOUT })
        val open = Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_BASAL)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        manager.notify(NOTICE_TAG, 0, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(ReminderText.TITLE)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null, ReminderText.SNOOZE, pending(context, SNOOZE)).build())
            .addAction(Notification.Action.Builder(null, ReminderText.DISMISS, pending(context, DISMISS)).build())
            .setAutoCancel(true)
            .build())
    }
}

/** Receives only the app's own alarm and the buttons of its notice: not exported and without an intent filter. */
class BasalReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (BasalReminderGuard.active) return
        val action = intent.getStringExtra(BasalReminder.EXTRA_ACTION) ?: return
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        // ADR 0091: a button pressed takes the notice away at once, before anything is read or stored.
        if (action == BasalReminder.SNOOZE || action == BasalReminder.DISMISS) BasalReminder.clear(context)
        try {
            SqliteBasalReminderStore(context).use { store ->
                SqliteBasalLog(context).use { log ->
                    val basal = log.read()
                    val step = BasalReminder.step(now, zone, store, basal)
                    // Without a time or a readable record the answer cannot be kept: the log says so.
                    if (step == null && action != BasalReminder.FIRE) note(context, DiagnosticOutcome.FAILED, ACTION_NOT_STORED, now)
                    if (step != null) {
                        val day = step.first.day
                        fun kept(failed: String?) { failed?.let { note(context, DiagnosticOutcome.FAILED, it, now) } }
                        when (action) {
                            BasalReminder.SNOOZE -> kept(store.setStatus(day, BasalReminderStatus.Snoozed(now + BasalReminderRules.SNOOZE_MS)))
                            BasalReminder.DISMISS -> kept(store.setStatus(day, BasalReminderStatus.Dismissed))
                            BasalReminder.FIRE -> if (step.second.notifyNow) {
                                // ADR 0124: with a trip saved the text says its plan; when it rings does not change.
                                BasalReminder.notify(context, BasalTrips.reminderText(context, now, basal))
                                store.setStatus(day, BasalReminderStatus.Asked(now))
                                note(context, DiagnosticOutcome.OK, "basal_reminder.notified", now)
                            } else note(context, DiagnosticOutcome.SKIPPED, "basal_reminder.not_due", now)
                        }
                    }
                    BasalReminder.sync(context, now, store, basal)
                }
            }
        } catch (_: RuntimeException) {
            // A store that cannot be opened says nothing; opening Next shows why in Basal. ADR 0065: Estado shows it ran.
            note(context, DiagnosticOutcome.FAILED, "basal_reminder.run_failed", now)
        }
    }

    private fun note(context: Context, outcome: DiagnosticOutcome, code: String, now: Long) {
        TechnicalLog.record(context, DiagnosticSources.BASAL_REMINDER, outcome, code, now)
    }

    private companion object {
        const val ACTION_NOT_STORED = "basal_reminder.action_not_stored"
    }
}
