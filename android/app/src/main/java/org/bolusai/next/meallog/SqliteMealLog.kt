package org.bolusai.next.meallog

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.meallog.MealAppendOutcome
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealLog
import org.bolusai.meallog.MealLogCodes
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealLogRules
import org.bolusai.meallog.MealLogState
import org.bolusai.meallog.MealMode
import java.io.Closeable

/** A meal log the activity can close with its view model. */
internal interface ClosableMealLog : MealLog, Closeable

/**
 * Barrier for instrumentation, like the dose, profile and Dexcom guards. Once activated by the test runner no code in
 * the process may open the app's own `meal-log.db`. Production never activates it; it can only be switched on.
 */
internal object MealLogStorageGuard {
    const val REAL_DATABASE_DENIED = "meal_log_storage.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteMealLog.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** Log used when no synthetic log was injected during instrumentation: unknown history, never empty. */
internal object UnavailableMealLog : ClosableMealLog {
    override fun read(): MealLogRead = MealLogRead.Failed(MealLogCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun append(event: MealEvent): MealAppendOutcome =
        MealAppendOutcome.Rejected(MealLogCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun close() = Unit
}

/**
 * Schema of `meal-log.db`. v1 (ADR 0037) is frozen: SQLite keeps it in `sqlite_master.sql`. v2 (ADR 0045) only adds
 * columns, an index and a trigger to it, so a v1 file is upgraded in place without rewriting any row and a new file is
 * created through the same statements. v3 (ADR 0079) and v4 (ADR 0113) add one column each the same way.
 */
internal object MealLogSchema {
    const val VERSION = 4

    val V1: List<String> = listOf(
        """
        CREATE TABLE meal_events (
            seq INTEGER PRIMARY KEY,
            event_id TEXT NOT NULL UNIQUE CHECK (length(event_id) > 0),
            kind TEXT NOT NULL CHECK (kind IN ('tracking_started', 'meal', 'void')),
            at_ms INTEGER NOT NULL,
            writer TEXT NOT NULL CHECK (length(writer) > 0),
            carbs TEXT,
            fiber TEXT,
            fat TEXT,
            protein TEXT,
            name TEXT CHECK (name IS NULL OR length(name) > 0),
            dose_event_id TEXT CHECK (dose_event_id IS NULL OR length(dose_event_id) > 0),
            void_of TEXT REFERENCES meal_events(event_id),
            status TEXT NOT NULL CHECK (status = 'local_note_not_treatment_authority'),
            CHECK ((kind = 'meal') = (carbs IS NOT NULL)),
            CHECK (kind = 'meal' OR (fiber IS NULL AND fat IS NULL AND protein IS NULL AND name IS NULL
                AND dose_event_id IS NULL)),
            CHECK ((kind = 'void') = (void_of IS NOT NULL))
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX meal_events_single_tracking ON meal_events (kind) WHERE kind = 'tracking_started'",
        "CREATE UNIQUE INDEX meal_events_single_void ON meal_events (void_of) WHERE void_of IS NOT NULL",
        "CREATE TRIGGER meal_events_immutable_update BEFORE UPDATE ON meal_events " +
            "BEGIN SELECT RAISE(ABORT, 'meal_log.append_only'); END",
        "CREATE TRIGGER meal_events_immutable_delete BEFORE DELETE ON meal_events " +
            "BEGIN SELECT RAISE(ABORT, 'meal_log.append_only'); END",
        "CREATE TRIGGER meal_events_void_target BEFORE INSERT ON meal_events WHEN NEW.void_of IS NOT NULL " +
            "AND NOT EXISTS (SELECT 1 FROM meal_events m WHERE m.event_id = NEW.void_of AND m.kind = 'meal') " +
            "BEGIN SELECT RAISE(ABORT, 'meal_log.invalid_void_target'); END",
    )

    /**
     * v1 to v2 (ADR 0045): when the meal was eaten if stated, a note and the meal a correction replaces. Only a meal
     * row may carry them; a stated instant is never after the row's own instant; a meal is replaced at most once and
     * only by a correction that names a stored meal.
     */
    val V2: List<String> = listOf(
        "ALTER TABLE meal_events ADD COLUMN occurred_ms INTEGER " +
            "CHECK (occurred_ms IS NULL OR (kind = 'meal' AND occurred_ms <= at_ms))",
        "ALTER TABLE meal_events ADD COLUMN note TEXT CHECK (note IS NULL OR (kind = 'meal' AND length(note) > 0))",
        "ALTER TABLE meal_events ADD COLUMN replaces TEXT REFERENCES meal_events(event_id) " +
            "CHECK (replaces IS NULL OR (kind = 'meal' AND replaces != event_id))",
        "CREATE UNIQUE INDEX meal_events_single_replacement ON meal_events (replaces) WHERE replaces IS NOT NULL",
        "CREATE TRIGGER meal_events_replace_target BEFORE INSERT ON meal_events WHEN NEW.replaces IS NOT NULL " +
            "AND NOT EXISTS (SELECT 1 FROM meal_events e WHERE e.event_id = NEW.replaces AND e.kind = 'meal') " +
            "BEGIN SELECT RAISE(ABORT, 'meal_log.invalid_replace_target'); END",
    )

    /**
     * v2 to v3 (ADR 0079): the temporary modes on when the meal was noted. Only a meal row may carry them, with the
     * known codes.
     */
    val V3: List<String> = listOf(
        "ALTER TABLE meal_events ADD COLUMN modes TEXT CHECK (modes IS NULL OR (kind = 'meal' AND " +
            "modes IN ('sick', 'alcohol', 'sick,alcohol')))",
    )

    /**
     * v3 to v4 (ADR 0113): whether the meal was the rescue of a low glucose. Every row already stored is not one. Only a
     * meal noted without a dose may be marked.
     */
    val V4: List<String> = listOf(
        "ALTER TABLE meal_events ADD COLUMN rescue INTEGER NOT NULL DEFAULT 0 CHECK (rescue IN (0, 1) AND " +
            "(rescue = 0 OR (kind = 'meal' AND dose_event_id IS NULL)))",
    )

    /** Every statement that builds the current version on an empty file. */
    val CURRENT: List<String> get() = V1 + V2 + V3 + V4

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
    private val expectedV1: Map<String, String?> by lazy { reference(V1) }
    private val expectedV2: Map<String, String?> by lazy { reference(V1 + V2) }
    private val expectedV3: Map<String, String?> by lazy { reference(V1 + V2 + V3) }

    private fun objects(db: SQLiteDatabase): Map<String, String?> {
        val actual = HashMap<String, String?>()
        db.rawQuery("SELECT name, sql FROM sqlite_master", null).use {
            while (it.moveToNext()) actual[it.getString(0)] = if (it.isNull(1)) null else it.getString(1)
        }
        return actual.filterKeys { it != "android_metadata" && !it.startsWith("sqlite_autoindex_") }
    }

    /** True when the file holds exactly the objects of the current version with identical SQL. */
    fun matches(db: SQLiteDatabase): Boolean = objects(db) == expected

    /** True when the file holds exactly the v1 objects: the only file the upgrade to v2 touches. */
    fun matchesV1(db: SQLiteDatabase): Boolean = objects(db) == expectedV1

    /** True when the file holds exactly the v2 objects (ADR 0079). */
    fun matchesV2(db: SQLiteDatabase): Boolean = objects(db) == expectedV2

    /** True when the file holds exactly the v3 objects (ADR 0113). */
    fun matchesV3(db: SQLiteDatabase): Boolean = objects(db) == expectedV3
}

/**
 * Device adapter of the meal log (ADR 0037). Append-only by triggers, `synchronous=FULL`, one exclusive transaction
 * per append. It never deletes, rewrites or repairs: a file that is not exactly the current version (or a v1 file it
 * upgrades in place, ADR 0045) or holds an inconsistent row is reported as failed and left untouched.
 */
internal class SqliteMealLog(context: Context, name: String? = DATABASE_NAME) : ClosableMealLog {
    private class UnsupportedSchema : RuntimeException()

    init { MealLogStorageGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, MealLogSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("meal_log.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
            db.setForeignKeyConstraintsEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            MealLogSchema.CURRENT.forEach(db::execSQL)
        }

        /**
         * ADR 0045, ADR 0079 and ADR 0113: an earlier file gains the columns of every later version, inside the open
         * transaction, only when it is exactly that version; any other file is left untouched.
         */
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (newVersion != 4) throw UnsupportedSchema()
            when {
                oldVersion == 1 && MealLogSchema.matchesV1(db) -> MealLogSchema.V2 + MealLogSchema.V3 + MealLogSchema.V4
                oldVersion == 2 && MealLogSchema.matchesV2(db) -> MealLogSchema.V3 + MealLogSchema.V4
                oldVersion == 3 && MealLogSchema.matchesV3(db) -> MealLogSchema.V4
                else -> throw UnsupportedSchema()
            }.forEach(db::execSQL)
        }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!MealLogSchema.matches(db)) throw UnsupportedSchema() }
    }

    /** ADR 0131: the last good read with its last `seq` and number of rows, as in the dose ledger: rows never change. */
    @Volatile private var last: Pair<Pair<Long, Long>, MealLogRead.Available>? = null

    override fun read(): MealLogRead = try {
        val db = helper.readableDatabase
        val mark = db.rawQuery("SELECT COALESCE(MAX(seq), 0), COUNT(*) FROM meal_events", null)
            .use { it.moveToFirst(); it.getLong(0) to it.getLong(1) }
        last?.takeIf { it.first == mark }?.second
            ?: events(db)?.let(MealLogState::fold)?.let { MealLogRead.Available(it) }?.also { last = mark to it }
            ?: MealLogRead.Failed(MealLogCodes.CORRUPT_ROW)
    } catch (_: UnsupportedSchema) {
        MealLogRead.Failed(MealLogCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        MealLogRead.Failed(MealLogCodes.READ_FAILED)
    }

    override fun append(event: MealEvent): MealAppendOutcome = try {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val events = events(db)
            val state = events?.let(MealLogState::fold)
            if (events == null || state == null) {
                MealAppendOutcome.Rejected(MealLogCodes.CORRUPT_ROW)
            } else {
                val outcome = MealLogRules.check(state, events.firstOrNull { it.eventId == event.eventId }, event)
                if (outcome == MealAppendOutcome.Appended) {
                    db.insertOrThrow("meal_events", null, row(event))
                    db.setTransactionSuccessful()
                }
                outcome
            }
        } finally {
            db.endTransaction()
        }
    } catch (_: UnsupportedSchema) {
        MealAppendOutcome.Rejected(MealLogCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        MealAppendOutcome.Rejected(MealLogCodes.WRITE_FAILED)
    }

    override fun close() = helper.close()

    /** Every event in append order, or null when a row cannot be decoded strictly. */
    private fun events(db: SQLiteDatabase): List<MealEvent>? {
        val events = mutableListOf<MealEvent>()
        db.rawQuery("SELECT event_id, kind, at_ms, writer, carbs, fiber, fat, protein, name, dose_event_id, void_of, status, " +
            "occurred_ms, note, replaces, modes, rescue FROM meal_events ORDER BY seq", null).use {
            while (it.moveToNext()) events += decode(it) ?: return null
        }
        return events
    }

    private fun decode(c: Cursor): MealEvent? {
        if (c.getString(11) != MealLogCodes.STATUS) return null
        fun text(index: Int): String? = if (c.isNull(index)) null else c.getString(index)
        val id = c.getString(0)
        val at = c.getLong(2)
        val writer = c.getString(3)
        return when (c.getString(1)) {
            "tracking_started" -> MealEvent.TrackingStarted(id, at, writer)
            "meal" -> MealEvent.Meal(id, at, writer, c.getString(4), text(5), text(6), text(7), text(8), text(9),
                if (c.isNull(12)) null else c.getLong(12), text(13), text(14), MealMode.decode(text(15)) ?: return null,
                when (c.getInt(16)) { 0 -> false; 1 -> true; else -> return null })
            "void" -> MealEvent.Void(id, at, writer, c.getString(10))
            else -> null
        }
    }

    private fun row(event: MealEvent) = ContentValues().apply {
        put("event_id", event.eventId)
        put("at_ms", event.atEpochMs)
        put("writer", event.writer)
        put("status", MealLogCodes.STATUS)
        when (event) {
            is MealEvent.TrackingStarted -> put("kind", "tracking_started")
            is MealEvent.Meal -> {
                put("kind", "meal")
                put("carbs", event.carbsText)
                event.fiberText?.let { put("fiber", it) }
                event.fatText?.let { put("fat", it) }
                event.proteinText?.let { put("protein", it) }
                event.name?.let { put("name", it) }
                event.doseEventId?.let { put("dose_event_id", it) }
                event.occurredAtEpochMs?.let { put("occurred_ms", it) }
                event.note?.let { put("note", it) }
                event.replacesEventId?.let { put("replaces", it) }
                MealMode.encode(event.modes)?.let { put("modes", it) }
                if (event.rescue) put("rescue", 1)
            }
            is MealEvent.Void -> {
                put("kind", "void")
                put("void_of", event.mealEventId)
            }
        }
    }

    companion object {
        const val DATABASE_NAME = "meal-log.db"
    }
}
