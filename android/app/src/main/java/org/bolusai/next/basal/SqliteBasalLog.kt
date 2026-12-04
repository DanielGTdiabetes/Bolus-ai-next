package org.bolusai.next.basal

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.basal.BasalAppendOutcome
import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalLogCodes
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalLogRules
import org.bolusai.basal.BasalLogState
import org.bolusai.basal.BasalLogStore
import java.io.Closeable

/** A basal log the activity can close with its view model. */
internal interface ClosableBasalLog : BasalLogStore, Closeable

/**
 * Barrier for instrumentation, like the dose ledger and meal log guards. Once activated by the test runner no code in
 * the process may open the app's own `basal-doses.db`. Production never activates it; it can only be switched on.
 */
internal object BasalStorageGuard {
    const val REAL_DATABASE_DENIED = "basal_storage.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteBasalLog.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** Log used when no synthetic one was injected during instrumentation: unknown, never empty. */
internal object UnavailableBasalLog : ClosableBasalLog {
    override fun read(): BasalLogRead = BasalLogRead.Failed(BasalLogCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun append(event: BasalEvent): BasalAppendOutcome =
        BasalAppendOutcome.Rejected(BasalLogCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun close() = Unit
}

/**
 * Schema of `basal-doses.db` (ADR 0046, v2 by ADR 0049). The checks repeat the structural rules of the common module,
 * so a row that bypassed it still cannot store a dose without units, day or instant, a void without its target, or a
 * second void or correction of the same dose; triggers forbid any update or delete. v2 adds the check-ins on waking in
 * their own table, append-only as well, sharing one space of event ids with the doses.
 */
internal object BasalLogSchema {
    const val VERSION = 2

    val V1: List<String> = listOf(
        """
        CREATE TABLE basal_events (
            seq INTEGER PRIMARY KEY,
            event_id TEXT NOT NULL UNIQUE CHECK (length(event_id) > 0),
            kind TEXT NOT NULL CHECK (kind IN ('dose', 'void')),
            at_ms INTEGER NOT NULL,
            writer TEXT NOT NULL CHECK (length(writer) > 0),
            units TEXT CHECK (units IS NULL OR length(units) > 0),
            taken_ms INTEGER CHECK (taken_ms IS NULL OR taken_ms <= at_ms),
            effective_date TEXT CHECK (effective_date IS NULL OR length(effective_date) = 10),
            note TEXT CHECK (note IS NULL OR length(note) > 0),
            replaces TEXT REFERENCES basal_events(event_id),
            void_of TEXT REFERENCES basal_events(event_id),
            status TEXT NOT NULL CHECK (status = 'local_note_not_treatment_authority'),
            CHECK ((kind = 'dose') = (units IS NOT NULL AND taken_ms IS NOT NULL AND effective_date IS NOT NULL)),
            CHECK (kind = 'dose' OR (units IS NULL AND taken_ms IS NULL AND effective_date IS NULL AND note IS NULL AND
                replaces IS NULL)),
            CHECK ((kind = 'void') = (void_of IS NOT NULL)),
            CHECK (replaces IS NULL OR replaces != event_id)
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX basal_events_single_void ON basal_events (void_of) WHERE void_of IS NOT NULL",
        "CREATE UNIQUE INDEX basal_events_single_replacement ON basal_events (replaces) WHERE replaces IS NOT NULL",
        "CREATE TRIGGER basal_events_immutable_update BEFORE UPDATE ON basal_events " +
            "BEGIN SELECT RAISE(ABORT, 'basal_log.append_only'); END",
        "CREATE TRIGGER basal_events_immutable_delete BEFORE DELETE ON basal_events " +
            "BEGIN SELECT RAISE(ABORT, 'basal_log.append_only'); END",
        "CREATE TRIGGER basal_events_void_target BEFORE INSERT ON basal_events WHEN NEW.void_of IS NOT NULL " +
            "AND NOT EXISTS (SELECT 1 FROM basal_events b WHERE b.event_id = NEW.void_of AND b.kind = 'dose') " +
            "BEGIN SELECT RAISE(ABORT, 'basal_log.invalid_void_target'); END",
        "CREATE TRIGGER basal_events_replace_target BEFORE INSERT ON basal_events WHEN NEW.replaces IS NOT NULL " +
            "AND NOT EXISTS (SELECT 1 FROM basal_events b WHERE b.event_id = NEW.replaces AND b.kind = 'dose') " +
            "BEGIN SELECT RAISE(ABORT, 'basal_log.invalid_replace_target'); END",
    )

    /** What v2 adds to v1, run as is by the upgrade from v1. */
    val V2_ADDED: List<String> = listOf(
        """
        CREATE TABLE basal_check_ins (
            seq INTEGER PRIMARY KEY,
            event_id TEXT NOT NULL UNIQUE CHECK (length(event_id) > 0),
            at_ms INTEGER NOT NULL,
            writer TEXT NOT NULL CHECK (length(writer) > 0),
            mg_dl TEXT NOT NULL CHECK (length(mg_dl) > 0),
            measured_ms INTEGER NOT NULL CHECK (measured_ms <= at_ms),
            check_in_date TEXT NOT NULL CHECK (length(check_in_date) = 10),
            source TEXT NOT NULL CHECK (source IN ('dexcom', 'manual')),
            status TEXT NOT NULL CHECK (status = 'local_note_not_treatment_authority')
        )
        """.trimIndent(),
        "CREATE TRIGGER basal_check_ins_immutable_update BEFORE UPDATE ON basal_check_ins " +
            "BEGIN SELECT RAISE(ABORT, 'basal_log.append_only'); END",
        "CREATE TRIGGER basal_check_ins_immutable_delete BEFORE DELETE ON basal_check_ins " +
            "BEGIN SELECT RAISE(ABORT, 'basal_log.append_only'); END",
        "CREATE TRIGGER basal_check_ins_shared_id BEFORE INSERT ON basal_check_ins " +
            "WHEN EXISTS (SELECT 1 FROM basal_events b WHERE b.event_id = NEW.event_id) " +
            "BEGIN SELECT RAISE(ABORT, 'basal_log.event_id_conflict'); END",
        "CREATE TRIGGER basal_events_shared_id BEFORE INSERT ON basal_events " +
            "WHEN EXISTS (SELECT 1 FROM basal_check_ins c WHERE c.event_id = NEW.event_id) " +
            "BEGIN SELECT RAISE(ABORT, 'basal_log.event_id_conflict'); END",
    )

    val V2: List<String> = V1 + V2_ADDED

    /** The objects and SQL text of each version, as this device's SQLite writes them, built once in memory. */
    private val expectedV1: Map<String, String?> by lazy { reference(V1) }
    private val expected: Map<String, String?> by lazy { reference(V2) }

    private fun reference(statements: List<String>): Map<String, String?> {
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

    /** True when the file holds exactly the objects of the current version with identical SQL. */
    fun matches(db: SQLiteDatabase): Boolean = objects(db) == expected

    /** True when a file to upgrade holds exactly the objects of v1: nothing else is ever upgraded. */
    fun matchesV1(db: SQLiteDatabase): Boolean = objects(db) == expectedV1
}

/**
 * Device adapter of the basal log (ADR 0046, ADR 0049). Append-only by triggers, `synchronous=FULL`, one exclusive
 * transaction per append. It never deletes, rewrites or repairs: a file that is not exactly the current version, or
 * holds an inconsistent row, is reported as failed and left untouched. The only upgrade is v1 → v2, which adds the
 * check-in table inside the open transaction of the helper and keeps every v1 row as it was.
 */
internal class SqliteBasalLog(context: Context, name: String? = DATABASE_NAME) : ClosableBasalLog {
    private class UnsupportedSchema : RuntimeException()

    init { BasalStorageGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, BasalLogSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("basal_log.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
            db.setForeignKeyConstraintsEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            BasalLogSchema.V2.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion != 1 || newVersion != 2 || !BasalLogSchema.matchesV1(db)) throw UnsupportedSchema()
            BasalLogSchema.V2_ADDED.forEach(db::execSQL)
        }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!BasalLogSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): BasalLogRead = try {
        events(helper.readableDatabase)?.let(BasalLogState::fold)?.let { BasalLogRead.Available(it) }
            ?: BasalLogRead.Failed(BasalLogCodes.CORRUPT_ROW)
    } catch (_: UnsupportedSchema) {
        BasalLogRead.Failed(BasalLogCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        BasalLogRead.Failed(BasalLogCodes.READ_FAILED)
    }

    override fun append(event: BasalEvent): BasalAppendOutcome = try {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val events = events(db)
            val state = events?.let(BasalLogState::fold)
            if (events == null || state == null) {
                BasalAppendOutcome.Rejected(BasalLogCodes.CORRUPT_ROW)
            } else {
                val outcome = BasalLogRules.check(state, events.firstOrNull { it.eventId == event.eventId }, event)
                if (outcome == BasalAppendOutcome.Appended) {
                    db.insertOrThrow(if (event is BasalEvent.CheckIn) "basal_check_ins" else "basal_events", null, row(event))
                    db.setTransactionSuccessful()
                }
                outcome
            }
        } finally {
            db.endTransaction()
        }
    } catch (_: UnsupportedSchema) {
        BasalAppendOutcome.Rejected(BasalLogCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        BasalAppendOutcome.Rejected(BasalLogCodes.WRITE_FAILED)
    }

    override fun close() = helper.close()

    /**
     * Every event, or null when a row cannot be decoded strictly: doses and voids in append order, then the check-ins
     * in append order. The two never refer to each other, so the fold of either does not depend on the other.
     */
    private fun events(db: SQLiteDatabase): List<BasalEvent>? {
        val events = mutableListOf<BasalEvent>()
        db.rawQuery("SELECT event_id, kind, at_ms, writer, units, taken_ms, effective_date, note, replaces, void_of, " +
            "status FROM basal_events ORDER BY seq", null).use {
            while (it.moveToNext()) events += decode(it) ?: return null
        }
        db.rawQuery("SELECT event_id, at_ms, writer, mg_dl, measured_ms, check_in_date, source, status " +
            "FROM basal_check_ins ORDER BY seq", null).use {
            while (it.moveToNext()) {
                if (it.getString(7) != BasalLogCodes.STATUS) return null
                events += BasalEvent.CheckIn(it.getString(0), it.getLong(1), it.getString(2), it.getString(3),
                    it.getLong(4), it.getString(5), it.getString(6))
            }
        }
        return events
    }

    private fun decode(c: Cursor): BasalEvent? {
        if (c.getString(10) != BasalLogCodes.STATUS) return null
        val id = c.getString(0)
        val at = c.getLong(2)
        val writer = c.getString(3)
        return when (c.getString(1)) {
            "dose" -> BasalEvent.Dose(id, at, writer, c.getString(4), c.getLong(5), c.getString(6),
                if (c.isNull(7)) null else c.getString(7), if (c.isNull(8)) null else c.getString(8))
            "void" -> BasalEvent.Void(id, at, writer, c.getString(9))
            else -> null
        }
    }

    private fun row(event: BasalEvent) = ContentValues().apply {
        put("event_id", event.eventId)
        put("at_ms", event.atEpochMs)
        put("writer", event.writer)
        put("status", BasalLogCodes.STATUS)
        when (event) {
            is BasalEvent.Dose -> {
                put("kind", "dose")
                put("units", event.unitsText)
                put("taken_ms", event.takenAtEpochMs)
                put("effective_date", event.effectiveDate)
                event.note?.let { put("note", it) }
                event.replacesEventId?.let { put("replaces", it) }
            }
            is BasalEvent.Void -> {
                put("kind", "void")
                put("void_of", event.doseEventId)
            }
            is BasalEvent.CheckIn -> {
                put("mg_dl", event.mgDlText)
                put("measured_ms", event.measuredAtEpochMs)
                put("check_in_date", event.checkInDate)
                put("source", event.source)
            }
        }
    }

    companion object {
        const val DATABASE_NAME = "basal-doses.db"
    }
}
