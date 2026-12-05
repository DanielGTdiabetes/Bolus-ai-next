package org.bolusai.next.morning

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
import org.bolusai.basal.BasalChangeRules
import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalReminderTime
import org.bolusai.basal.MorningEventRule
import org.bolusai.basal.MorningNight
import org.bolusai.basal.MorningReading
import org.bolusai.basal.MorningSummaries
import org.bolusai.basal.MorningSummarySchedule
import org.bolusai.basal.MorningSummaryStep
import org.bolusai.basal.MorningThresholds
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.PresentGlucoseChart
import org.bolusai.next.MainActivity
import org.bolusai.next.R
import org.bolusai.next.basal.ReminderWindow
import org.bolusai.next.glucose.dexcom.readDexcomScreen
import org.bolusai.next.status.TechnicalLog
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.DiagnosticSources
import org.bolusai.next.ui.MorningSummaryText
import java.io.Closeable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.Executors

/**
 * What the store of the morning summary answers: the declared time (null = no notice) and the declared rules of the
 * events (none by default), or why they cannot be read.
 */
internal sealed interface MorningSummaryRead {
    data class Available(val time: BasalReminderTime?, val thresholds: MorningThresholds = MorningThresholds.NONE) :
        MorningSummaryRead
    data class Failed(val code: String) : MorningSummaryRead
}

/**
 * The settings and the days shown of the morning summary (ADR 0061): an hour of the day, the rules of the events the
 * user declared and the days whose notice was already shown. Only the current settings are kept, as every setting
 * (ADR 0034).
 */
internal interface MorningSummaryStore : Closeable {
    fun read(): MorningSummaryRead

    /** Stores [time] (null: no notice) and [thresholds]; returns null when stored, else a stable code. */
    fun save(time: BasalReminderTime?, thresholds: MorningThresholds): String?

    /** Whether the notice of [day] was shown; null when it cannot be read. */
    fun shownOn(day: String): Boolean?
    fun markShown(day: String, atMs: Long): String?
}

internal object MorningSummaryCodes {
    const val READ_FAILED = "morning_summary.read_failed"
    const val WRITE_FAILED = "morning_summary.write_failed"
    const val UNSUPPORTED_SCHEMA = "morning_summary.unsupported_schema"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "morning_summary.unavailable_in_instrumentation"
    const val TIME_BEFORE_NIGHT_END = "morning_summary.time_before_night_end"
    const val READINGS_READ_FAILED = "morning_summary.readings_read_failed"
}

/**
 * Barrier for instrumentation. Once activated no code in the process may open the app's own `morning-summary.db`, set
 * a real alarm or post a real notice. Production never activates it.
 */
internal object MorningSummaryGuard {
    const val REAL_DATABASE_DENIED = "morning_summary.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteMorningSummaryStore.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** Store used when no synthetic one was injected during instrumentation: unknown, never «no notice». */
internal object UnavailableMorningSummaryStore : MorningSummaryStore {
    override fun read(): MorningSummaryRead = MorningSummaryRead.Failed(MorningSummaryCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun save(time: BasalReminderTime?, thresholds: MorningThresholds) =
        MorningSummaryCodes.UNAVAILABLE_IN_INSTRUMENTATION
    override fun shownOn(day: String): Boolean? = null
    override fun markShown(day: String, atMs: Long) = MorningSummaryCodes.UNAVAILABLE_IN_INSTRUMENTATION
    override fun close() = Unit
}

internal object MorningSummarySchema {
    const val VERSION = 1

    val V1: List<String> = listOf(
        "CREATE TABLE summary_settings (id INTEGER PRIMARY KEY CHECK (id = 1), " +
            "minute_of_day INTEGER CHECK (minute_of_day IS NULL OR minute_of_day BETWEEN " +
            "${MorningSummarySchedule.EARLIEST_MINUTE_OF_DAY} AND 1439), " +
            // ADR 0061: the rules of the events, declared by the user in pairs; only whole numbers above zero.
            "hypo_mg_dl INTEGER CHECK (hypo_mg_dl IS NULL OR hypo_mg_dl > 0), " +
            "hypo_readings INTEGER CHECK (hypo_readings IS NULL OR hypo_readings > 0), " +
            "hyper_mg_dl INTEGER CHECK (hyper_mg_dl IS NULL OR hyper_mg_dl > 0), " +
            "hyper_readings INTEGER CHECK (hyper_readings IS NULL OR hyper_readings > 0), " +
            "CHECK ((hypo_mg_dl IS NULL) = (hypo_readings IS NULL)), " +
            "CHECK ((hyper_mg_dl IS NULL) = (hyper_readings IS NULL)))",
        "CREATE TABLE summary_days (day TEXT PRIMARY KEY CHECK (length(day) = 10), shown_at_ms INTEGER NOT NULL)",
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

/** Device store of the summary (`morning-summary.db` v1). A foreign or later file is reported and left untouched. */
internal class SqliteMorningSummaryStore(context: Context, name: String? = DATABASE_NAME) : MorningSummaryStore {
    private class UnsupportedSchema : RuntimeException()

    init { MorningSummaryGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, MorningSummarySchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("morning_summary.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            MorningSummarySchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!MorningSummarySchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): MorningSummaryRead = try {
        helper.readableDatabase.rawQuery("SELECT minute_of_day, hypo_mg_dl, hypo_readings, hyper_mg_dl, hyper_readings " +
            "FROM summary_settings WHERE id = 1", null).use {
            if (!it.moveToFirst()) MorningSummaryRead.Available(null)
            else {
                fun rule(mgDl: Int, readings: Int) =
                    if (it.isNull(mgDl) || it.isNull(readings)) null else MorningEventRule(it.getInt(mgDl), it.getInt(readings))
                MorningSummaryRead.Available(if (it.isNull(0)) null else BasalReminderTime(it.getInt(0)),
                    MorningThresholds(rule(1, 2), rule(3, 4)))
            }
        }
    } catch (_: UnsupportedSchema) {
        MorningSummaryRead.Failed(MorningSummaryCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        MorningSummaryRead.Failed(MorningSummaryCodes.READ_FAILED)
    }

    override fun save(time: BasalReminderTime?, thresholds: MorningThresholds): String? {
        if (time != null && !MorningSummarySchedule.accepts(time)) return MorningSummaryCodes.TIME_BEFORE_NIGHT_END
        return write {
            insertWithOnConflict("summary_settings", null, ContentValues().apply {
                put("id", 1)
                if (time == null) putNull("minute_of_day") else put("minute_of_day", time.minuteOfDay)
                fun put(prefix: String, rule: MorningEventRule?) {
                    if (rule == null) { putNull("${prefix}_mg_dl"); putNull("${prefix}_readings") }
                    else { put("${prefix}_mg_dl", rule.mgDl); put("${prefix}_readings", rule.readings) }
                }
                put("hypo", thresholds.hypo)
                put("hyper", thresholds.hyper)
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    override fun shownOn(day: String): Boolean? = try {
        helper.readableDatabase.rawQuery("SELECT 1 FROM summary_days WHERE day = ?", arrayOf(day)).use { it.moveToFirst() }
    } catch (_: RuntimeException) {
        null
    }

    override fun markShown(day: String, atMs: Long): String? = write {
        insertWithOnConflict("summary_days", null, ContentValues().apply {
            put("day", day)
            put("shown_at_ms", atMs)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun write(block: SQLiteDatabase.() -> Long): String? = try {
        if (helper.writableDatabase.block() < 0) MorningSummaryCodes.WRITE_FAILED else null
    } catch (_: UnsupportedSchema) {
        MorningSummaryCodes.UNSUPPORTED_SCHEMA
    } catch (_: RuntimeException) {
        MorningSummaryCodes.WRITE_FAILED
    }

    override fun close() = helper.close()

    companion object {
        const val DATABASE_NAME = "morning-summary.db"
    }
}

/** The instants of the night of [date]: 00:00 to 06:00 of that day in the zone of the phone (ADR 0049). */
internal data class MorningNightWindow(val date: String, val fromEpochMs: Long, val toEpochMs: Long) {
    companion object {
        fun of(date: LocalDate, zone: ZoneId): MorningNightWindow = MorningNightWindow(date.toString(),
            date.atTime(LocalTime.of(BasalChangeRules.NIGHT_FROM_HOUR, 0)).atZone(zone).toInstant().toEpochMilli(),
            date.atTime(LocalTime.of(BasalChangeRules.NIGHT_TO_HOUR, 0)).atZone(zone).toInstant().toEpochMilli())

        /** The latest night that has ended at [nowMs]: today's from 06:00, yesterday's before. */
        fun lastEnded(nowMs: Long, zone: ZoneId): MorningNightWindow {
            val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            val night = of(today, zone)
            return if (night.toEpochMs <= nowMs) night else of(today.minusDays(1), zone)
        }
    }
}

/** The glucose on waking of the day of the night, as noted in Basal (ADR 0049). */
internal sealed interface MorningWake {
    data class Noted(val checkIn: BasalEvent.CheckIn) : MorningWake
    data object NotNoted : MorningWake

    /** The basal log cannot be read: unknown, not «not noted». */
    data class Unknown(val code: String) : MorningWake
}

/** Everything the summary shows, computed at [atEpochMs]. [latest] is the latest reading up to then, with its time. */
internal data class MorningSummaryView(
    val night: MorningNight,
    val wake: MorningWake,
    val latest: GlucoseChartPoint?,
    val atEpochMs: Long,
)

/**
 * Builds the summary of the last ended night from the local Dexcom readings as Inicio's chart presents them (no value
 * is filled or predicted) and the waking glucose of the basal log. [readings] gives the presented readings of a window
 * that ends at its first argument and spans its second.
 */
internal object MorningSummaryReader {
    fun view(nowEpochMs: Long, zone: ZoneId, readings: (Long, Long) -> GlucoseChartPresentation, basal: BasalLogRead?,
             thresholds: MorningThresholds): MorningSummaryView {
        val window = MorningNightWindow.lastEnded(nowEpochMs, zone)
        val chart = try {
            readings(nowEpochMs, nowEpochMs - window.fromEpochMs)
        } catch (_: RuntimeException) {
            null
        }
        val points = (chart as? GlucoseChartPresentation.Series)?.points
        val cause = when (chart) {
            null -> MorningSummaryCodes.READINGS_READ_FAILED
            is GlucoseChartPresentation.Unavailable -> chart.detail ?: chart.cause.code
            is GlucoseChartPresentation.Series -> null
        }
        val night = MorningSummaries.summarize(window.date, window.fromEpochMs, window.toEpochMs, nowEpochMs,
            points?.map { MorningReading(it.measuredAtEpochMs, it.valueMgDl) }, cause, PresentGlucoseChart.GAP_THRESHOLD_MS,
            thresholds)
        val wake = when (basal) {
            null -> MorningWake.Unknown("basal_log.read_pending")
            is BasalLogRead.Failed -> MorningWake.Unknown(basal.code)
            is BasalLogRead.Available -> basal.state.wakeByDate[window.date]?.let { MorningWake.Noted(it) } ?: MorningWake.NotNoted
        }
        return MorningSummaryView(night, wake, points?.filter { it.measuredAtEpochMs <= nowEpochMs }
            ?.maxByOrNull { it.measuredAtEpochMs }, nowEpochMs)
    }
}

/** When the notice is due and what the alarm does, without Android: testable on the JVM. */
internal object MorningSummaryDelivery {
    /** The step at [now], from what is stored; null without a time or when the setting cannot be read. */
    fun step(now: Long, zone: ZoneId, store: MorningSummaryStore): Pair<ReminderWindow, MorningSummaryStep>? =
        step(now, zone, store, store.read() as? MorningSummaryRead.Available)

    private fun step(now: Long, zone: ZoneId, store: MorningSummaryStore, read: MorningSummaryRead.Available?):
        Pair<ReminderWindow, MorningSummaryStep>? {
        val time = read?.time ?: return null
        if (!MorningSummarySchedule.accepts(time)) return null
        val window = ReminderWindow.of(now, zone, time)
        return window to MorningSummarySchedule.step(now, window.dueMs, window.dueTomorrowMs, store.shownOn(window.day))
    }

    /**
     * The alarm at [now]: when the notice is due it is built with the declared rules and handed to [show], and the day
     * is marked shown whether or not the phone lets it be seen, so it is never repeated that day. Returns the instant
     * of the next alarm, or null when there is no notice to schedule.
     */
    fun fire(now: Long, zone: ZoneId, store: MorningSummaryStore, view: (MorningThresholds) -> MorningSummaryView,
             show: (MorningSummaryView) -> Unit): Long? {
        val read = store.read() as? MorningSummaryRead.Available
        val (window, step) = step(now, zone, store, read) ?: return null
        if (step.notifyNow) {
            show(view(read!!.thresholds))
            store.markShown(window.day, now)
        }
        return step.nextAlarmMs
    }
}

/**
 * The local morning summary (ADR 0061), in place of bolus_ai's `/morning` Telegram message, which never ran. One
 * inexact alarm without any extra permission at the time the user declared; when it fires the setting and the day are
 * read again and the summary is built from what is stored then. The notice opens «Resumen de la noche» and offers no
 * action. An alarm is lost when the phone restarts; opening Next sets it again and shows the notice of the day if it
 * is due and was not shown. Nothing leaves the phone.
 */
internal object MorningSummaryNotices {
    const val CHANNEL = "morning-summary"
    const val ACTION_OPEN = "org.bolusai.next.action.OPEN_MORNING_SUMMARY"
    const val ACTION_FIRE = "org.bolusai.next.action.MORNING_SUMMARY_ALARM"
    private const val NOTICE_TAG = "morning-summary"
    private val worker = Executors.newSingleThreadExecutor()

    private fun alarm(context: Context): PendingIntent = PendingIntent.getBroadcast(context, 0,
        Intent(context, MorningSummaryReceiver::class.java).setAction(ACTION_FIRE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** Sets the next alarm from what is stored, or cancels it; instrumentation never reaches the real alarm. */
    fun sync(context: Context, now: Long, store: MorningSummaryStore) {
        if (MorningSummaryGuard.active) return
        val alarms = context.getSystemService(AlarmManager::class.java)
        val step = MorningSummaryDelivery.step(now, ZoneId.systemDefault(), store)?.second
        if (step == null) {
            alarms.cancel(alarm(context))
            return
        }
        // Only the receiver shows the notice: when one is due now, the alarm fires at once.
        set(context, if (step.notifyNow) now else step.nextAlarmMs)
    }

    fun set(context: Context, atMs: Long) {
        if (MorningSummaryGuard.active) return
        context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, alarm(context))
    }

    fun notify(context: Context, view: MorningSummaryView, zone: ZoneId) {
        if (MorningSummaryGuard.active) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, MorningSummaryText.CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT).apply { description = MorningSummaryText.CHANNEL_ABOUT })
        val open = Intent(context, MainActivity::class.java).setAction(ACTION_OPEN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val (short, long) = MorningSummaryText.notice(view, zone)
        manager.notify(NOTICE_TAG, 0, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(MorningSummaryText.TITLE)
            .setContentText(short)
            .setStyle(Notification.BigTextStyle().bigText(long))
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build())
    }

    /** The work of the alarm, off the caller's thread. Never during instrumentation; never throws. */
    fun fire(context: Context, done: () -> Unit) {
        if (MorningSummaryGuard.active) { done(); return }
        val app = context.applicationContext
        worker.execute {
            val now = System.currentTimeMillis()
            try {
                val zone = ZoneId.systemDefault()
                var shown = false
                MainActivity.morningStore(app).use { store ->
                    val next = MorningSummaryDelivery.fire(now, zone, store, { thresholds ->
                        MorningSummaryReader.view(now, zone, { at, window -> readDexcomScreen(app, at, windowMs = window).chart },
                            MainActivity.basalLog(app).use { it.read() }, thresholds)
                    }) { notify(app, it, zone); shown = true }
                    // The next alarm comes from this step, so a day that could not be marked is not shown again at once.
                    if (next == null) sync(app, now, store) else set(app, next)
                }
                // ADR 0065: «Estado» shows the last run; the record never throws, so the notice is not affected.
                note(app, if (shown) DiagnosticOutcome.OK else DiagnosticOutcome.SKIPPED,
                    if (shown) "morning_summary.notified" else "morning_summary.not_due", now)
            } catch (_: RuntimeException) {
                // A store that cannot be opened says nothing; «Resumen de la noche» shows why when opened.
                note(app, DiagnosticOutcome.FAILED, "morning_summary.run_failed", now)
            } finally {
                done()
            }
        }
    }

    private fun note(context: Context, outcome: DiagnosticOutcome, code: String, now: Long) {
        TechnicalLog.record(context, DiagnosticSources.MORNING_SUMMARY, outcome, code, now)
    }
}

/** Receives only the app's own alarm: not exported and without an intent filter. */
class MorningSummaryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (MorningSummaryGuard.active || intent.action != MorningSummaryNotices.ACTION_FIRE) return
        val pending = goAsync()
        MorningSummaryNotices.fire(context) { pending.finish() }
    }
}
