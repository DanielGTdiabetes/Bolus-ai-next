package org.bolusai.next.exercise

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.exercise.ExerciseAppendOutcome
import org.bolusai.exercise.ExerciseEvent
import org.bolusai.exercise.ExerciseIntensity
import org.bolusai.exercise.ExerciseLog
import org.bolusai.exercise.ExerciseLogCodes
import org.bolusai.exercise.ExerciseLogRead
import org.bolusai.exercise.ExerciseLogRules
import org.bolusai.exercise.ExerciseLogState
import java.io.Closeable
import java.util.UUID

/** An exercise log the activity can close with its view model. */
internal interface ClosableExerciseLog : ExerciseLog, Closeable

/**
 * Barrier for instrumentation, like the guards of the other logs. Once activated by the test runner no code in the
 * process may open the app's own `exercise-log.db` nor its switch. Production never activates it.
 */
internal object ExerciseStorageGuard {
    const val REAL_DATABASE_DENIED = "exercise_log_storage.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteExerciseLog.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** Log used when no synthetic log was injected during instrumentation: unknown, never empty. */
internal object UnavailableExerciseLog : ClosableExerciseLog {
    override fun read(): ExerciseLogRead = ExerciseLogRead.Failed(ExerciseLogCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun append(event: ExerciseEvent): ExerciseAppendOutcome =
        ExerciseAppendOutcome.Rejected(ExerciseLogCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun close() = Unit
}

/** Where the app opens its exercise log (ADR 0115), with the process-local test seams. */
internal object ExerciseLogs {
    @Volatile var factory: ((Context) -> ClosableExerciseLog)? = null
    @Volatile var eventIds: () -> String = { UUID.randomUUID().toString() }

    /** During instrumentation a missing synthetic log gives an unavailable one: the app's own file is never opened. */
    fun open(context: Context): ClosableExerciseLog = factory?.invoke(context)
        ?: if (ExerciseStorageGuard.active) UnavailableExerciseLog else SqliteExerciseLog(context)
}

/** Schema of `exercise-log.db` (ADR 0115). v1 is frozen: SQLite keeps it in `sqlite_master.sql`. */
internal object ExerciseLogSchema {
    const val VERSION = 1

    val V1: List<String> = listOf(
        """
        CREATE TABLE exercise_events (
            seq INTEGER PRIMARY KEY,
            event_id TEXT NOT NULL UNIQUE CHECK (length(event_id) > 0),
            kind TEXT NOT NULL CHECK (kind IN ('session', 'void')),
            at_ms INTEGER NOT NULL,
            writer TEXT NOT NULL CHECK (length(writer) > 0),
            started_ms INTEGER CHECK (started_ms IS NULL OR started_ms <= at_ms),
            minutes INTEGER CHECK (minutes IS NULL OR minutes > 0),
            intensity TEXT CHECK (intensity IS NULL OR intensity IN ('low', 'moderate', 'high')),
            note TEXT CHECK (note IS NULL OR length(note) > 0),
            replaces TEXT REFERENCES exercise_events(event_id),
            void_of TEXT REFERENCES exercise_events(event_id),
            status TEXT NOT NULL CHECK (status = 'local_note_not_treatment_authority'),
            CHECK ((kind = 'session') = (started_ms IS NOT NULL)),
            CHECK ((kind = 'session') = (intensity IS NOT NULL)),
            CHECK (kind = 'session' OR (minutes IS NULL AND note IS NULL AND replaces IS NULL)),
            CHECK ((kind = 'void') = (void_of IS NOT NULL)),
            CHECK (replaces IS NULL OR replaces != event_id)
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX exercise_events_single_void ON exercise_events (void_of) WHERE void_of IS NOT NULL",
        "CREATE UNIQUE INDEX exercise_events_single_replacement ON exercise_events (replaces) WHERE replaces IS NOT NULL",
        "CREATE TRIGGER exercise_events_immutable_update BEFORE UPDATE ON exercise_events " +
            "BEGIN SELECT RAISE(ABORT, 'exercise_log.append_only'); END",
        "CREATE TRIGGER exercise_events_immutable_delete BEFORE DELETE ON exercise_events " +
            "BEGIN SELECT RAISE(ABORT, 'exercise_log.append_only'); END",
        "CREATE TRIGGER exercise_events_void_target BEFORE INSERT ON exercise_events WHEN NEW.void_of IS NOT NULL " +
            "AND NOT EXISTS (SELECT 1 FROM exercise_events e WHERE e.event_id = NEW.void_of AND e.kind = 'session') " +
            "BEGIN SELECT RAISE(ABORT, 'exercise_log.invalid_void_target'); END",
        "CREATE TRIGGER exercise_events_replace_target BEFORE INSERT ON exercise_events WHEN NEW.replaces IS NOT NULL " +
            "AND NOT EXISTS (SELECT 1 FROM exercise_events e WHERE e.event_id = NEW.replaces AND e.kind = 'session') " +
            "BEGIN SELECT RAISE(ABORT, 'exercise_log.invalid_replace_target'); END",
    )

    private fun objects(db: SQLiteDatabase): Map<String, String?> {
        val actual = HashMap<String, String?>()
        db.rawQuery("SELECT name, sql FROM sqlite_master", null).use {
            while (it.moveToNext()) actual[it.getString(0)] = if (it.isNull(1)) null else it.getString(1)
        }
        return actual.filterKeys { it != "android_metadata" && !it.startsWith("sqlite_autoindex_") }
    }

    /** The objects of this version as this device's SQLite writes them, built once in a private in-memory database. */
    private val expected: Map<String, String?> by lazy {
        val db = SQLiteDatabase.create(null)
        try {
            V1.forEach(db::execSQL)
            objects(db)
        } finally {
            db.close()
        }
    }

    /** True when the file holds exactly the objects of the current version with identical SQL. */
    fun matches(db: SQLiteDatabase): Boolean = objects(db) == expected
}

/**
 * Device adapter of the exercise log (ADR 0115), shaped as the meal log: append-only by triggers, `synchronous=FULL`, one
 * exclusive transaction per append. It never deletes, rewrites or repairs: a file that is not exactly this version or
 * holds an inconsistent row is reported as failed and left untouched.
 */
internal class SqliteExerciseLog(context: Context, name: String? = DATABASE_NAME) : ClosableExerciseLog {
    private class UnsupportedSchema : RuntimeException()

    init { ExerciseStorageGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, ExerciseLogSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("exercise_log.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
            db.setForeignKeyConstraintsEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            ExerciseLogSchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!ExerciseLogSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): ExerciseLogRead = try {
        events(helper.readableDatabase)?.let(ExerciseLogState::fold)?.let { ExerciseLogRead.Available(it) }
            ?: ExerciseLogRead.Failed(ExerciseLogCodes.CORRUPT_ROW)
    } catch (_: UnsupportedSchema) {
        ExerciseLogRead.Failed(ExerciseLogCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        ExerciseLogRead.Failed(ExerciseLogCodes.READ_FAILED)
    }

    override fun append(event: ExerciseEvent): ExerciseAppendOutcome = try {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val events = events(db)
            val state = events?.let(ExerciseLogState::fold)
            if (events == null || state == null) {
                ExerciseAppendOutcome.Rejected(ExerciseLogCodes.CORRUPT_ROW)
            } else {
                val outcome = ExerciseLogRules.check(state, events.firstOrNull { it.eventId == event.eventId }, event)
                if (outcome == ExerciseAppendOutcome.Appended) {
                    db.insertOrThrow("exercise_events", null, row(event))
                    db.setTransactionSuccessful()
                }
                outcome
            }
        } finally {
            db.endTransaction()
        }
    } catch (_: UnsupportedSchema) {
        ExerciseAppendOutcome.Rejected(ExerciseLogCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        ExerciseAppendOutcome.Rejected(ExerciseLogCodes.WRITE_FAILED)
    }

    override fun close() = helper.close()

    /** Every event in append order, or null when a row cannot be decoded strictly. */
    private fun events(db: SQLiteDatabase): List<ExerciseEvent>? {
        val events = mutableListOf<ExerciseEvent>()
        db.rawQuery("SELECT event_id, kind, at_ms, writer, started_ms, minutes, intensity, note, replaces, void_of, status " +
            "FROM exercise_events ORDER BY seq", null).use {
            while (it.moveToNext()) events += decode(it) ?: return null
        }
        return events
    }

    private fun decode(c: Cursor): ExerciseEvent? {
        if (c.getString(10) != ExerciseLogCodes.STATUS) return null
        fun text(index: Int): String? = if (c.isNull(index)) null else c.getString(index)
        val id = c.getString(0)
        val at = c.getLong(2)
        val writer = c.getString(3)
        return when (c.getString(1)) {
            "session" -> {
                val minutes = if (c.isNull(5)) null else c.getLong(5).takeIf { it in 1..Int.MAX_VALUE }?.toInt() ?: return null
                ExerciseEvent.Session(id, at, writer, c.getLong(4), minutes,
                    ExerciseIntensity.fromCode(c.getString(6)) ?: return null, text(7), text(8))
            }
            "void" -> ExerciseEvent.Void(id, at, writer, c.getString(9))
            else -> null
        }
    }

    private fun row(event: ExerciseEvent) = ContentValues().apply {
        put("event_id", event.eventId)
        put("at_ms", event.atEpochMs)
        put("writer", event.writer)
        put("status", ExerciseLogCodes.STATUS)
        when (event) {
            is ExerciseEvent.Session -> {
                put("kind", "session")
                put("started_ms", event.startedAtEpochMs)
                event.durationMinutes?.let { put("minutes", it) }
                put("intensity", event.intensity.code)
                event.note?.let { put("note", it) }
                event.replacesEventId?.let { put("replaces", it) }
            }
            is ExerciseEvent.Void -> {
                put("kind", "void")
                put("void_of", event.sessionEventId)
            }
        }
    }

    companion object {
        const val DATABASE_NAME = "exercise-log.db"
    }
}
