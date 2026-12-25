package org.bolusai.next.basal

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.basal.AssessBasalStatus
import org.bolusai.basal.BasalAdjustment
import org.bolusai.basal.BasalNoticeOutcome
import org.bolusai.basal.BasalNoticeOutcomes
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalStatus
import org.bolusai.basal.BasalStatusFinding
import org.bolusai.basal.BasalStatusNoticeRules
import org.bolusai.basal.BasalStatusRules
import org.bolusai.basal.BasalTimelines
import org.bolusai.basal.BasalWakeSignal
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.next.MainActivity
import org.bolusai.next.R
import org.bolusai.next.glucose.dexcom.readDexcomScreen
import org.bolusai.next.morning.MorningNightWindow
import org.bolusai.next.profile.AndroidTimeZoneRules
import org.bolusai.next.status.TechnicalLog
import org.bolusai.next.ui.BasalImpactReader
import org.bolusai.next.ui.BasalStatusText
import org.bolusai.next.zone.PhoneZoneRead
import org.bolusai.next.zone.PhoneZones
import org.bolusai.profile.BasalAdjustmentProfile
import org.bolusai.profile.ProfileGateState
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.DiagnosticSources
import java.io.Closeable
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

/**
 * Barrier for instrumentation (ADR 0096). Once activated no code in the process may open the app's own
 * `basal-status-notice.db`, run the evaluation or show its notice. Production never activates it.
 */
internal object BasalStatusNoticeGuard {
    const val REAL_DATABASE_DENIED = "basal_status_notice.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteBasalStatusNoticeStore.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/**
 * What the store answers: the finding of the episode already said (null = none) and the kind of the suggestion already
 * said (`lower`, `raise`, null = none; ADR 0096 part 2), or why it cannot be read.
 */
internal sealed interface BasalStatusNoticeRead {
    data class Available(val open: BasalStatusFinding?, val openKind: String? = null) : BasalStatusNoticeRead
    data class Failed(val code: String) : BasalStatusNoticeRead
}

internal object BasalStatusNoticeCodes {
    const val READ_FAILED = "basal_status_notice.read_failed"
    const val WRITE_FAILED = "basal_status_notice.write_failed"
    const val UNSUPPORTED_SCHEMA = "basal_status_notice.unsupported_schema"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "basal_status_notice.unavailable_in_instrumentation"
    const val NIGHTS_UNREADABLE = "basal_status_notice.nights_unreadable"
    const val NOTIFIED = "basal_status_notice.notified"
    const val RUN_FAILED = "basal_status_notice.run_failed"
}

/**
 * The notice's own record (ADR 0096): only the finding of the episode already said. Not clinical: no glucose, date or
 * dose. Not part of the local backup: a restored phone may say an open episode once more.
 */
internal interface BasalStatusNoticeStore : Closeable {
    fun read(): BasalStatusNoticeRead

    /** Stores [open] (null: no episode); null when stored, else a stable code. */
    fun save(open: BasalStatusFinding?, atEpochMs: Long): String?

    /** Stores the kind of the suggestion said ([kind] null: none); null when stored, else a stable code. */
    fun saveKind(kind: String?, atEpochMs: Long): String?
}

/** Store used when no synthetic one was injected during instrumentation: unknown, never «no episode». */
internal object UnavailableBasalStatusNoticeStore : BasalStatusNoticeStore {
    override fun read(): BasalStatusNoticeRead =
        BasalStatusNoticeRead.Failed(BasalStatusNoticeCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun save(open: BasalStatusFinding?, atEpochMs: Long) = BasalStatusNoticeCodes.UNAVAILABLE_IN_INSTRUMENTATION
    override fun saveKind(kind: String?, atEpochMs: Long) = BasalStatusNoticeCodes.UNAVAILABLE_IN_INSTRUMENTATION
    override fun close() = Unit
}

/**
 * Schema text of `basal-status-notice.db` (ADR 0096), frozen: SQLite keeps it in `sqlite_master.sql`. v1 holds the
 * finding of the episode; v2 adds the kind of the suggestion said, so a v1 file is migrated forward in place.
 */
internal object BasalStatusNoticeSchema {
    const val VERSION = 2

    /** The kinds of suggestion a notice can have said. */
    val KINDS: List<String> = listOf("lower", "raise")

    val V1: List<String> = listOf(
        "CREATE TABLE notice_episode (id INTEGER PRIMARY KEY CHECK (id = 1), open_finding TEXT CHECK (open_finding IS NULL " +
            "OR open_finding IN (${BasalStatusNoticeRules.CODES.joinToString(", ") { "'$it'" }})), " +
            "at_ms INTEGER NOT NULL CHECK (at_ms >= 0))",
    )

    /** What v2 adds to a v1 file. */
    val V2_ADDED: List<String> = listOf(
        "CREATE TABLE notice_suggestion (id INTEGER PRIMARY KEY CHECK (id = 1), open_kind TEXT CHECK (open_kind IS NULL " +
            "OR open_kind IN (${KINDS.joinToString(", ") { "'$it'" }})), at_ms INTEGER NOT NULL CHECK (at_ms >= 0))",
    )

    private val expected: Map<String, String?> by lazy { objectsOf(V1 + V2_ADDED) }
    private val expectedV1: Map<String, String?> by lazy { objectsOf(V1) }

    private fun objectsOf(statements: List<String>): Map<String, String?> {
        val db = SQLiteDatabase.create(null)
        try {
            statements.forEach(db::execSQL)
            return objects(db)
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

    /** A file of v1 exactly, the only one migrated forward. */
    fun matchesV1(db: SQLiteDatabase): Boolean = objects(db) == expectedV1
}

/** Device store of the notice. A foreign or later file is reported and left untouched. */
internal class SqliteBasalStatusNoticeStore(context: Context, name: String? = DATABASE_NAME) : BasalStatusNoticeStore {
    private class UnsupportedSchema : RuntimeException()

    init { BasalStatusNoticeGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, BasalStatusNoticeSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("basal_status_notice.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            (BasalStatusNoticeSchema.V1 + BasalStatusNoticeSchema.V2_ADDED).forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Inside the open transaction: a throw rolls back, so a foreign file is left untouched.
            if (oldVersion != 1 || newVersion != 2 || !BasalStatusNoticeSchema.matchesV1(db)) throw UnsupportedSchema()
            BasalStatusNoticeSchema.V2_ADDED.forEach(db::execSQL)
        }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!BasalStatusNoticeSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): BasalStatusNoticeRead = try {
        val db = helper.readableDatabase
        val open = db.rawQuery("SELECT open_finding FROM notice_episode WHERE id = 1", null).use {
            if (!it.moveToFirst() || it.isNull(0)) null
            else BasalStatusNoticeRules.fromCode(it.getString(0)) ?: throw UnsupportedSchema()
        }
        val kind = db.rawQuery("SELECT open_kind FROM notice_suggestion WHERE id = 1", null).use {
            if (!it.moveToFirst() || it.isNull(0)) null
            else it.getString(0).takeIf { k -> k in BasalStatusNoticeSchema.KINDS } ?: throw UnsupportedSchema()
        }
        BasalStatusNoticeRead.Available(open, kind)
    } catch (_: UnsupportedSchema) {
        BasalStatusNoticeRead.Failed(BasalStatusNoticeCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        BasalStatusNoticeRead.Failed(BasalStatusNoticeCodes.READ_FAILED)
    }

    override fun save(open: BasalStatusFinding?, atEpochMs: Long): String? = try {
        val row = ContentValues().apply {
            put("id", 1)
            val code = open?.let(BasalStatusNoticeRules::code)
            if (code == null) putNull("open_finding") else put("open_finding", code)
            put("at_ms", atEpochMs)
        }
        if (helper.writableDatabase.insertWithOnConflict("notice_episode", null, row, SQLiteDatabase.CONFLICT_REPLACE) < 0)
            BasalStatusNoticeCodes.WRITE_FAILED else null
    } catch (_: UnsupportedSchema) {
        BasalStatusNoticeCodes.UNSUPPORTED_SCHEMA
    } catch (_: RuntimeException) {
        BasalStatusNoticeCodes.WRITE_FAILED
    }

    override fun saveKind(kind: String?, atEpochMs: Long): String? = try {
        val row = ContentValues().apply {
            put("id", 1)
            if (kind == null) putNull("open_kind") else put("open_kind", kind)
            put("at_ms", atEpochMs)
        }
        if (helper.writableDatabase.insertWithOnConflict("notice_suggestion", null, row, SQLiteDatabase.CONFLICT_REPLACE) < 0)
            BasalStatusNoticeCodes.WRITE_FAILED else null
    } catch (_: UnsupportedSchema) {
        BasalStatusNoticeCodes.UNSUPPORTED_SCHEMA
    } catch (_: RuntimeException) {
        BasalStatusNoticeCodes.WRITE_FAILED
    }

    override fun close() = helper.close()

    companion object {
        const val DATABASE_NAME = "basal-status-notice.db"
    }
}

/** «Estado basal» as the notice evaluates it, or why it cannot. */
internal sealed interface BasalStatusNoticeInput {
    data class Known(val day: String, val status: BasalStatus, val signal: Boolean) : BasalStatusNoticeInput
    data class Unknown(val code: String) : BasalStatusNoticeInput
}

/**
 * Builds «Estado basal» for the notice, without Android. The day evaluated is the one of the last ended night (00:00 to
 * 06:00, ADR 0049): before 06:00 it is yesterday, so nothing changes during the night and a notice never comes out of
 * the window moving at midnight. From 06:00 it is the same status Basal shows.
 */
internal object BasalStatusNoticeReader {
    /** The first instant whose readings the nights of the [BasalStatusRules.STATUS_DAYS] days need. */
    fun windowStart(nowEpochMs: Long, zone: ZoneId): Long {
        val day = LocalDate.parse(MorningNightWindow.lastEnded(nowEpochMs, zone).date)
        return day.minusDays(BasalStatusRules.STATUS_DAYS - 1L).atStartOfDay(zone).toInstant().toEpochMilli()
    }

    /** [zones] is the record of the zones of the phone, already with the one of now (ADR 0123). */
    fun input(nowEpochMs: Long, zone: ZoneId, basal: BasalLogRead, chart: GlucoseChartPresentation,
              zones: PhoneZoneRead): BasalStatusNoticeInput {
        val state = when (basal) {
            is BasalLogRead.Failed -> return BasalStatusNoticeInput.Unknown(basal.code)
            is BasalLogRead.Available -> basal.state
        }
        val points = when (chart) {
            is GlucoseChartPresentation.Unavailable -> return BasalStatusNoticeInput.Unknown(BasalStatusNoticeCodes.NIGHTS_UNREADABLE)
            is GlucoseChartPresentation.Series -> chart.points
        }
        val known = when (zones) {
            is PhoneZoneRead.Failed -> return BasalStatusNoticeInput.Unknown(zones.code)
            is PhoneZoneRead.Available -> zones
        }
        val day = MorningNightWindow.lastEnded(nowEpochMs, zone).date
        val first = LocalDate.parse(day).minusDays(BasalStatusRules.STATUS_DAYS - 1L).toString()
        val nights = BasalImpactReader.nights(first, day, points, nowEpochMs, zone)
        val status = AssessBasalStatus.assess(BasalTimelines.build(day, BasalStatusRules.STATUS_DAYS, state, nights),
            NightZones.uncounted(nights, zone, known))
        val signal = BasalWakeSignal.raised(state.wakeByDate.mapValues { it.value.mgDlText.toDouble() }, day)
        return BasalStatusNoticeInput.Known(day, status, signal)
    }
}

/** Pure text of the notice, testable without Android. Spanish; it names the finding and its evidence, never a dose. */
internal object BasalStatusNoticeText {
    const val TITLE = "Revisa tu basal"
    const val CHANNEL_NAME = "Estado de la basal"
    val CHANNEL_ABOUT = "Aviso cuando «Estado basal» encuentra hipoglucemias nocturnas o la glucosa al levantarte alta o " +
        "baja en los últimos ${BasalStatusRules.STATUS_DAYS} días."
    const val STATUS = "una vez por hallazgo de «Estado basal», desde las 06:00"
    const val NEXT_RUN = "al anotar la glucosa al levantarte, con cada lectura de Dexcom y al abrir Next"

    private fun mgDl(value: Double): String =
        BigDecimal.valueOf(value).setScale(0, RoundingMode.HALF_EVEN).toPlainString()

    /**
     * ADR 0096 part 2: the notice of [outcome]. The suggestion, when there is one, leads; the finding follows for
     * context. Never a dose to inject: the suggestion is a figure for the person to decide.
     */
    fun notice(outcome: BasalNoticeOutcome): Pair<String, String> {
        val status = outcome.status?.let { notice(it, outcome.signal) }
        val suggestion = outcome.suggestion?.let { BasalAdjustmentText.lines(it) }
        val short = suggestion?.first() ?: status!!.first
        val long = listOfNotNull(suggestion?.joinToString(". ")?.plus(if (suggestion.last().endsWith(".")) "" else "."),
            status?.second).joinToString(" ")
        return short to long
    }

    /** The short line and the full text of [status]; [signal] adds the notice of three high waking values. */
    fun notice(status: BasalStatus.Assessed, signal: Boolean): Pair<String, String> {
        val days = BasalStatusRules.STATUS_DAYS
        val short = when (status.finding) {
            BasalStatusFinding.SEVERAL_NIGHT_HYPOS -> "Hipoglucemias nocturnas en ${status.nightHypos} noches de los últimos $days días."
            BasalStatusFinding.ONE_NIGHT_HYPO -> "Una noche con hipoglucemia en los últimos $days días."
            BasalStatusFinding.WAKE_MEAN_HIGH -> "Glucosa al levantarte alta: media de ${mgDl(status.meanWakeMgDl!!)} mg/dL " +
                "(por encima de ${mgDl(BasalStatusRules.WAKE_MEAN_HIGH_ABOVE_MG_DL)})."
            BasalStatusFinding.WAKE_MEAN_LOW -> "Glucosa al levantarte baja: media de ${mgDl(status.meanWakeMgDl!!)} mg/dL " +
                "(por debajo de ${mgDl(BasalStatusRules.WAKE_MEAN_LOW_BELOW_MG_DL)})."
            BasalStatusFinding.OK -> error("Basal OK is never notified")
        }
        val evidence = "${status.checkIns} ${if (status.checkIns == 1) "despertar" else "despertares"} y " +
            "${status.nights} ${if (status.nights == 1) "noche" else "noches"} de Dexcom en los últimos $days días."
        return short to listOfNotNull(short, evidence, BasalStatusText.SIGNAL.takeIf { signal }).joinToString(" ")
    }
}

/**
 * The notice of «Estado basal» on Android (ADR 0096). One evaluation runs on its own worker when Next is opened, after
 * a waking glucose is noted and after every reading the Dexcom receiver takes in; the episodes are
 * [BasalNoticeOutcomes]. No alarm: the status only changes with a reading (a night that ends) or a noted waking
 * glucose. Each episode is recorded before the notice is shown, so a finding or a suggestion is said at most once.
 * With «Sugerir ajuste de la basal» ticked (part 2) the notice leads with the suggested figure; it is only text.
 * Nothing leaves the phone, nothing is noted in the logs and no dose is filled in: the notice only opens Basal.
 */
internal object BasalStatusNotices {
    const val CHANNEL = "basal-status"
    private const val NOTICE_TAG = "basal-status"
    private const val NOTICE_ID = 96

    private val worker = Executors.newSingleThreadExecutor()

    /** Process-local test seam for the notice's record; production uses the app database. */
    @Volatile var storeFactory: ((Context) -> BasalStatusNoticeStore)? = null

    fun store(context: Context): BasalStatusNoticeStore = storeFactory?.invoke(context)
        ?: if (BasalStatusNoticeGuard.active) UnavailableBasalStatusNoticeStore else SqliteBasalStatusNoticeStore(context)

    /** One evaluation off the caller's thread. Never during instrumentation; never throws. */
    fun check(context: Context, done: (() -> Unit)? = null) {
        if (BasalStatusNoticeGuard.active) { done?.invoke(); return }
        val app = context.applicationContext
        worker.execute {
            val now = System.currentTimeMillis()
            try {
                run(app, now)
            } catch (_: RuntimeException) {
                note(app, DiagnosticOutcome.FAILED, BasalStatusNoticeCodes.RUN_FAILED, now)
            } finally {
                done?.invoke()
            }
        }
    }

    private fun run(app: Context, now: Long) {
        val zone = ZoneId.systemDefault()
        // ADR 0123: before anything can end this pass, so a change of zone is noted even when nothing is evaluated.
        val zones = PhoneZones.observe(app, now, zone.id)
        store(app).use { store ->
            val read = store.read()
            if (read is BasalStatusNoticeRead.Failed) return note(app, DiagnosticOutcome.FAILED, read.code, now)
            read as BasalStatusNoticeRead.Available
            val basal = MainActivity.basalLog(app).use { it.read() }
            val from = minOf(BasalStatusNoticeReader.windowStart(now, zone), BasalAdjustmentInputs.windowStart(now, zone))
            val chart = readDexcomScreen(app, now, windowMs = maxOf(1L, now - from)).chart
            val input = BasalStatusNoticeReader.input(now, zone, basal, chart, zones)
            // Unknown: neither episode is opened nor closed, and nothing is said.
            if (input is BasalStatusNoticeInput.Unknown) return note(app, DiagnosticOutcome.SKIPPED, input.code, now)
            input as BasalStatusNoticeInput.Known
            val suggestion = suggestion(app, now, zone, basal, chart, zones)
            val outcome = BasalNoticeOutcomes.decide(input.status, input.signal, read.open, suggestion, read.openKind)
            // Recorded before it is shown: a failure after this point never shows it a second time.
            val failed = listOfNotNull(
                if (outcome.open != read.open) store.save(outcome.open, now) else null,
                if (outcome.openKind != read.openKind) store.saveKind(outcome.openKind, now) else null,
            ).firstOrNull()
            when {
                failed != null -> note(app, DiagnosticOutcome.FAILED, failed, now)
                outcome.notify -> {
                    notify(app, outcome)
                    note(app, DiagnosticOutcome.OK, BasalStatusNoticeCodes.NOTIFIED, now)
                }
            }
        }
    }

    /**
     * ADR 0096 part 2: the suggestion when «Sugerir ajuste de la basal» is ticked; null when it is not, so an episode
     * said closes. A profile that cannot be read is an unknown suggestion: the episode said is kept, nothing is said.
     */
    private fun suggestion(app: Context, now: Long, zone: ZoneId, basal: BasalLogRead,
                           chart: GlucoseChartPresentation, zones: PhoneZoneRead): BasalAdjustment? {
        val profile = try {
            MainActivity.profileRepository(app).use { ProfileGateState.of(it.readRecord(), AndroidTimeZoneRules) }
        } catch (_: RuntimeException) {
            null
        }
        return when (val settings = BasalAdjustmentInputs.settings(profile)) {
            BasalAdjustmentProfile.Off -> null
            is BasalAdjustmentProfile.Unavailable -> BasalAdjustment.Unknown(settings.cause)
            BasalAdjustmentProfile.On -> BasalAdjustmentInputs.suggest(now, zone, basal, chart, zones)
        }
    }

    private fun note(context: Context, outcome: DiagnosticOutcome, code: String, now: Long) {
        TechnicalLog.record(context, DiagnosticSources.BASAL_STATUS_NOTICE, outcome, code, now)
    }

    private fun notify(context: Context, outcome: BasalNoticeOutcome) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, BasalStatusNoticeText.CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT).apply { description = BasalStatusNoticeText.CHANNEL_ABOUT })
        val open = Intent(context, MainActivity::class.java).setAction(BasalReminder.ACTION_OPEN_BASAL)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val (short, long) = BasalStatusNoticeText.notice(outcome)
        manager.notify(NOTICE_TAG, NOTICE_ID, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(BasalStatusNoticeText.TITLE)
            .setContentText(short)
            .setStyle(Notification.BigTextStyle().bigText(long))
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(PendingIntent.getActivity(context, NOTICE_ID, open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build())
    }
}
