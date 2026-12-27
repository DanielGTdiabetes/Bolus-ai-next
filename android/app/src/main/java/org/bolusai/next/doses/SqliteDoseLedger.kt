package org.bolusai.next.doses

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.insulin.AppendOutcome
import org.bolusai.insulin.CalculationRecord
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseLedger
import org.bolusai.insulin.DoseLedgerCodes
import org.bolusai.insulin.DoseLedgerRules
import org.bolusai.insulin.DoseMode
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.LedgerState
import org.bolusai.insulin.MealLink
import org.bolusai.insulin.RapidInsulin
import java.io.Closeable

/** A dose ledger the activity can close with its view model. */
internal interface ClosableDoseLedger : DoseLedger, Closeable

/**
 * Barrier for instrumentation, like the profile and Dexcom guards. Once activated by the test runner no code in the
 * process may open the app's own `insulin-doses.db`. Production never activates it; it can only be switched on.
 */
internal object DoseStorageGuard {
    const val REAL_DATABASE_DENIED = "dose_storage.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteDoseLedger.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** Ledger used when no synthetic ledger was injected during instrumentation: unknown history, never empty. */
internal object UnavailableDoseLedger : ClosableDoseLedger {
    override fun read(): LedgerRead = LedgerRead.Failed(DoseLedgerCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun calculation(eventId: String): CalculationRecord? = null
    override fun append(event: DoseEvent): AppendOutcome =
        AppendOutcome.Rejected(DoseLedgerCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun close() = Unit
}

/**
 * Schema of `insulin-doses.db`. v1 (ADR 0028) is frozen: SQLite keeps it in `sqlite_master.sql`. v2 (ADR 0045) only adds
 * columns, an index and a trigger to it, and v3 (ADR 0064), v4 (ADR 0079) and v5 (ADR 0129) only add columns, so an older
 * file is upgraded in place without rewriting any row and a new file is created through the same statements.
 */
internal object DoseLedgerSchema {
    const val VERSION = 5

    val V1: List<String> = listOf(
        """
        CREATE TABLE dose_events (
            seq INTEGER PRIMARY KEY,
            event_id TEXT NOT NULL UNIQUE CHECK (length(event_id) > 0),
            kind TEXT NOT NULL CHECK (kind IN ('tracking_started', 'dose', 'void')),
            at_ms INTEGER NOT NULL,
            writer TEXT NOT NULL CHECK (length(writer) > 0),
            units TEXT,
            origin TEXT CHECK (origin IS NULL OR origin IN ('test_calculation', 'user_note')),
            calculation_sha256 TEXT CHECK (calculation_sha256 IS NULL OR length(calculation_sha256) = 64),
            calculation_request TEXT CHECK (calculation_request IS NULL OR length(calculation_request) > 0),
            calculation_result TEXT CHECK (calculation_result IS NULL OR length(calculation_result) > 0),
            void_of TEXT REFERENCES dose_events(event_id),
            status TEXT NOT NULL CHECK (status = 'local_note_not_treatment_authority'),
            CHECK ((kind = 'dose') = (units IS NOT NULL AND origin IS NOT NULL)),
            CHECK (kind = 'dose' OR (units IS NULL AND origin IS NULL AND calculation_sha256 IS NULL)),
            CHECK ((calculation_sha256 IS NULL) = (calculation_request IS NULL) AND
                (calculation_sha256 IS NULL) = (calculation_result IS NULL)),
            CHECK ((origin = 'test_calculation') = (calculation_sha256 IS NOT NULL) OR origin IS NULL),
            CHECK ((kind = 'void') = (void_of IS NOT NULL))
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX dose_events_single_tracking ON dose_events (kind) WHERE kind = 'tracking_started'",
        "CREATE UNIQUE INDEX dose_events_single_void ON dose_events (void_of) WHERE void_of IS NOT NULL",
        "CREATE TRIGGER dose_events_immutable_update BEFORE UPDATE ON dose_events " +
            "BEGIN SELECT RAISE(ABORT, 'dose_ledger.append_only'); END",
        "CREATE TRIGGER dose_events_immutable_delete BEFORE DELETE ON dose_events " +
            "BEGIN SELECT RAISE(ABORT, 'dose_ledger.append_only'); END",
        "CREATE TRIGGER dose_events_void_target BEFORE INSERT ON dose_events WHEN NEW.void_of IS NOT NULL " +
            "AND NOT EXISTS (SELECT 1 FROM dose_events d WHERE d.event_id = NEW.void_of AND d.kind = 'dose') " +
            "BEGIN SELECT RAISE(ABORT, 'dose_ledger.invalid_void_target'); END",
    )

    /**
     * v1 to v2 (ADR 0045): when the dose was given if stated, a note and the dose a correction replaces. Only a dose
     * row may carry them; a stated instant is never after the row's own instant; a dose is replaced at most once and
     * only by a correction that names a stored dose.
     */
    val V2: List<String> = listOf(
        "ALTER TABLE dose_events ADD COLUMN occurred_ms INTEGER " +
            "CHECK (occurred_ms IS NULL OR (kind = 'dose' AND occurred_ms <= at_ms))",
        "ALTER TABLE dose_events ADD COLUMN note TEXT CHECK (note IS NULL OR (kind = 'dose' AND length(note) > 0))",
        "ALTER TABLE dose_events ADD COLUMN replaces TEXT REFERENCES dose_events(event_id) " +
            "CHECK (replaces IS NULL OR (kind = 'dose' AND replaces != event_id))",
        "CREATE UNIQUE INDEX dose_events_single_replacement ON dose_events (replaces) WHERE replaces IS NOT NULL",
        "CREATE TRIGGER dose_events_replace_target BEFORE INSERT ON dose_events WHEN NEW.replaces IS NOT NULL " +
            "AND NOT EXISTS (SELECT 1 FROM dose_events e WHERE e.event_id = NEW.replaces AND e.kind = 'dose') " +
            "BEGIN SELECT RAISE(ABORT, 'dose_ledger.invalid_replace_target'); END",
    )

    /**
     * v2 to v3 (ADR 0064): the units the calculation proposed, apart from the units given, and the imported meal the
     * dose was calculated for. Only a dose row may carry them, and the three columns of the meal go together.
     */
    val V3: List<String> = listOf(
        "ALTER TABLE dose_events ADD COLUMN calculated_units TEXT " +
            "CHECK (calculated_units IS NULL OR (kind = 'dose' AND length(calculated_units) > 0))",
        "ALTER TABLE dose_events ADD COLUMN meal_id TEXT CHECK (meal_id IS NULL OR (kind = 'dose' AND length(meal_id) > 0))",
        "ALTER TABLE dose_events ADD COLUMN meal_revision INTEGER CHECK ((meal_revision IS NULL) = (meal_id IS NULL) AND " +
            "(meal_revision IS NULL OR meal_revision > 0))",
        "ALTER TABLE dose_events ADD COLUMN meal_coverage TEXT CHECK ((meal_coverage IS NULL) = (meal_id IS NULL) AND " +
            "(meal_coverage IS NULL OR length(meal_coverage) > 0))",
    )

    /**
     * v3 to v4 (ADR 0079): the temporary modes on when the dose was noted and the sick-day supplement of its
     * calculation. Only a dose row may carry them; a supplement only on a dose of a calculation in sick mode.
     */
    val V4: List<String> = listOf(
        "ALTER TABLE dose_events ADD COLUMN modes TEXT CHECK (modes IS NULL OR (kind = 'dose' AND " +
            "modes IN ('sick', 'alcohol', 'sick,alcohol')))",
        "ALTER TABLE dose_events ADD COLUMN sick_supplement TEXT CHECK (sick_supplement IS NULL OR " +
            "(kind = 'dose' AND length(sick_supplement) > 0 AND origin = 'test_calculation' AND modes LIKE 'sick%'))",
    )

    /** v4 to v5 (ADR 0129): the rapid insulin stated for the dose; the rows before it say none. */
    val V5: List<String> = listOf(
        "ALTER TABLE dose_events ADD COLUMN insulin TEXT CHECK (insulin IS NULL OR (kind = 'dose' AND " +
            "insulin IN ('fiasp', 'novorapid')))",
    )

    private val VERSIONS: List<List<String>> get() = listOf(V1, V2, V3, V4, V5)

    /** Every statement that builds the current version on an empty file. */
    val CURRENT: List<String> get() = VERSIONS.flatten()

    /** What a file of exactly [version] lacks to be the current one. */
    fun after(version: Int): List<String> = VERSIONS.drop(version).flatten()

    /**
     * The objects and SQL text a version must hold, as this device's SQLite writes them: built once in a private
     * in-memory database from its statements, since `ALTER TABLE` rewrites the stored text of the table.
     */
    private fun reference(statements: List<String>): Map<String, String?> {
        val db = SQLiteDatabase.create(null)
        try {
            statements.forEach(db::execSQL)
            return objects(db)
        } finally {
            db.close()
        }
    }

    private val expected: Map<String, String?> by lazy { reference(CURRENT) }

    private fun objects(db: SQLiteDatabase): Map<String, String?> {
        val actual = HashMap<String, String?>()
        db.rawQuery("SELECT name, sql FROM sqlite_master", null).use {
            while (it.moveToNext()) actual[it.getString(0)] = if (it.isNull(1)) null else it.getString(1)
        }
        return actual.filterKeys { it != "android_metadata" && !it.startsWith("sqlite_autoindex_") }
    }

    /** True when the file holds exactly the objects of the current version with identical SQL. */
    fun matches(db: SQLiteDatabase): Boolean = objects(db) == expected

    /** True when the file holds exactly the objects of the older [version]: the only files an upgrade touches. */
    fun matches(db: SQLiteDatabase, version: Int): Boolean =
        version in 1 until VERSION && objects(db) == reference(VERSIONS.take(version).flatten())
}

/**
 * Device adapter of the dose ledger (ADR 0028). Append-only by triggers, `synchronous=FULL`, one exclusive
 * transaction per append. It never deletes, rewrites or repairs: a file that is not exactly the current version (or an
 * older one it upgrades in place, ADR 0045, ADR 0064, ADR 0079 and ADR 0129) or holds an inconsistent row is reported as failed and left untouched.
 */
internal class SqliteDoseLedger(context: Context, name: String? = DATABASE_NAME) : ClosableDoseLedger {
    private class UnsupportedSchema : RuntimeException()

    init { DoseStorageGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, DoseLedgerSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("dose_ledger.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
            db.setForeignKeyConstraintsEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            DoseLedgerSchema.CURRENT.forEach(db::execSQL)
        }

        /**
         * ADR 0045, ADR 0064, ADR 0079 and ADR 0129: each older version gains the columns of the versions after it, inside the
         * open transaction, only when the file is exactly that version; any other file is left untouched.
         */
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (newVersion != DoseLedgerSchema.VERSION || !DoseLedgerSchema.matches(db, oldVersion)) throw UnsupportedSchema()
            DoseLedgerSchema.after(oldVersion).forEach(db::execSQL)
        }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!DoseLedgerSchema.matches(db)) throw UnsupportedSchema() }
    }

    /**
     * ADR 0131: the last good read with its last `seq` and number of rows. The triggers of the file refuse every change and
     * deletion of a row, so the same two figures mean the same events; anything else is read again in full.
     */
    @Volatile private var last: Pair<Pair<Long, Long>, LedgerRead.Available>? = null

    override fun read(): LedgerRead = try {
        val db = helper.readableDatabase
        val mark = db.rawQuery("SELECT COALESCE(MAX(seq), 0), COUNT(*) FROM dose_events", null)
            .use { it.moveToFirst(); it.getLong(0) to it.getLong(1) }
        last?.takeIf { it.first == mark }?.second
            ?: state(db)?.let { LedgerRead.Available(it) }?.also { last = mark to it }
            ?: LedgerRead.Failed(DoseLedgerCodes.CORRUPT_ROW)
    } catch (_: UnsupportedSchema) {
        LedgerRead.Failed(DoseLedgerCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        LedgerRead.Failed(DoseLedgerCodes.READ_FAILED)
    }

    override fun calculation(eventId: String): CalculationRecord? = try {
        helper.readableDatabase.rawQuery("SELECT calculation_sha256, calculation_request, calculation_result FROM dose_events " +
            "WHERE event_id = ? AND calculation_sha256 IS NOT NULL", arrayOf(eventId)).use {
            if (it.moveToFirst()) CalculationRecord(it.getString(0), it.getString(1), it.getString(2)) else null
        }
    } catch (_: RuntimeException) {
        null
    }

    /** ADR 0131: what [read] does not look at. True when every stored text is within its bound; a copy is refused otherwise. */
    fun textsWithinBounds(): Boolean = try {
        helper.readableDatabase.rawQuery("SELECT 1 FROM dose_events WHERE length(calculation_request) > ? OR " +
            "length(calculation_result) > ? LIMIT 1", Array(2) { CalculationRecord.MAX_TEXT_LENGTH.toString() })
            .use { !it.moveToFirst() }
    } catch (_: RuntimeException) {
        false
    }

    /** [event] with the texts of the dose it corrects, when it was read without them and is of the same calculation. */
    private fun whole(event: DoseEvent, events: List<DoseEvent>): DoseEvent {
        val record = (event as? DoseEvent.Dose)?.calculation?.takeUnless { it.hasTexts } ?: return event
        val corrected = events.firstOrNull { it.eventId == event.replacesEventId } as? DoseEvent.Dose
        return corrected?.calculation?.takeIf { it.inputSha256 == record.inputSha256 }?.let { event.copy(calculation = it) } ?: event
    }

    override fun append(event: DoseEvent): AppendOutcome = try {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val events = events(db, setOfNotNull(event.eventId, (event as? DoseEvent.Dose)?.replacesEventId))
            val state = events?.let(LedgerState::fold)
            if (events == null || state == null) {
                AppendOutcome.Rejected(DoseLedgerCodes.CORRUPT_ROW)
            } else {
                val whole = whole(event, events)
                val outcome = DoseLedgerRules.check(state, events.firstOrNull { it.eventId == event.eventId }, whole)
                if (outcome == AppendOutcome.Appended) {
                    db.insertOrThrow("dose_events", null, row(whole))
                    db.setTransactionSuccessful()
                }
                outcome
            }
        } finally {
            db.endTransaction()
        }
    } catch (_: UnsupportedSchema) {
        AppendOutcome.Rejected(DoseLedgerCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        AppendOutcome.Rejected(DoseLedgerCodes.WRITE_FAILED)
    }

    override fun close() = helper.close()

    private fun state(db: SQLiteDatabase): LedgerState? = events(db)?.let(LedgerState::fold)

    /**
     * Every event in append order, or null when a row cannot be decoded strictly. ADR 0131: the texts of a calculation,
     * most of the file, are read only for the doses in [whole]; the others keep the fingerprint alone.
     */
    private fun events(db: SQLiteDatabase, whole: Set<String> = emptySet()): List<DoseEvent>? {
        fun text(column: String) = if (whole.isEmpty()) "NULL"
            else "CASE WHEN event_id IN (${whole.joinToString(",") { "?" }}) THEN $column END"
        val events = mutableListOf<DoseEvent>()
        db.rawQuery("SELECT event_id, kind, at_ms, writer, units, origin, calculation_sha256, void_of, status, " +
            "${text("calculation_request")}, ${text("calculation_result")}, occurred_ms, note, replaces, calculated_units, meal_id, meal_revision, " +
            "meal_coverage, modes, sick_supplement, insulin FROM dose_events ORDER BY seq", (whole.toList() + whole).toTypedArray()).use {
            while (it.moveToNext()) events += decode(it) ?: return null
        }
        return events
    }

    private fun decode(c: Cursor): DoseEvent? {
        if (c.getString(8) != DoseLedgerCodes.STATUS) return null
        val id = c.getString(0)
        val at = c.getLong(2)
        val writer = c.getString(3)
        return when (c.getString(1)) {
            "tracking_started" -> DoseEvent.TrackingStarted(id, at, writer)
            "dose" -> DoseEvent.Dose(id, at, writer, c.getString(4), DoseOrigin.fromCode(c.getString(5)) ?: return null,
                when {
                    c.isNull(6) -> null
                    c.isNull(9) || c.isNull(10) -> CalculationRecord.unread(c.getString(6))
                    else -> CalculationRecord(c.getString(6), c.getString(9), c.getString(10))
                },
                if (c.isNull(11)) null else c.getLong(11), if (c.isNull(12)) null else c.getString(12),
                if (c.isNull(13)) null else c.getString(13), if (c.isNull(14)) null else c.getString(14),
                if (c.isNull(15)) null else MealLink(c.getString(15), c.getLong(16), c.getString(17)),
                DoseMode.decode(if (c.isNull(18)) null else c.getString(18)) ?: return null,
                if (c.isNull(19)) null else c.getString(19),
                if (c.isNull(20)) null else RapidInsulin.fromCode(c.getString(20)) ?: return null)
            "void" -> DoseEvent.Void(id, at, writer, c.getString(7))
            else -> null
        }
    }

    private fun row(event: DoseEvent) = ContentValues().apply {
        put("event_id", event.eventId)
        put("at_ms", event.atEpochMs)
        put("writer", event.writer)
        put("status", DoseLedgerCodes.STATUS)
        when (event) {
            is DoseEvent.TrackingStarted -> put("kind", "tracking_started")
            is DoseEvent.Dose -> {
                put("kind", "dose")
                put("units", event.unitsText)
                put("origin", event.origin.code)
                event.calculation?.let {
                    put("calculation_sha256", it.inputSha256)
                    put("calculation_request", it.requestText)
                    put("calculation_result", it.resultText)
                }
                event.occurredAtEpochMs?.let { put("occurred_ms", it) }
                event.note?.let { put("note", it) }
                event.replacesEventId?.let { put("replaces", it) }
                event.calculatedUnitsText?.let { put("calculated_units", it) }
                event.meal?.let {
                    put("meal_id", it.mealId)
                    put("meal_revision", it.mealRevision)
                    put("meal_coverage", it.coverageText)
                }
                DoseMode.encode(event.modes)?.let { put("modes", it) }
                event.sickSupplementUnitsText?.let { put("sick_supplement", it) }
                event.insulin?.let { put("insulin", it.code) }
            }
            is DoseEvent.Void -> {
                put("kind", "void")
                put("void_of", event.doseEventId)
            }
        }
    }

    companion object {
        const val DATABASE_NAME = "insulin-doses.db"
    }
}
