package org.bolusai.next.status

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.status.DiagnosticEvent
import org.bolusai.status.DiagnosticLogCodes
import org.bolusai.status.DiagnosticLogRead
import org.bolusai.status.DiagnosticLogStore
import org.bolusai.status.DiagnosticOutcome
import java.io.Closeable

/**
 * Barrier for instrumentation (ADR 0065). Once activated no code in the process opens the app's own
 * `diagnostic-log.db`, and «Estado» looks at no file of the app: every store is reported as not checked. Production
 * never activates it.
 */
internal object LocalStatusGuard {
    const val REAL_DATABASE_DENIED = "technical_log.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteDiagnosticLog.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

internal interface ClosableDiagnosticLog : DiagnosticLogStore, Closeable

/** The log during instrumentation when no synthetic one was injected: unknown, never empty. */
internal object UnavailableDiagnosticLog : ClosableDiagnosticLog {
    override fun read(): DiagnosticLogRead = DiagnosticLogRead.Failed(DiagnosticLogCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun append(event: DiagnosticEvent) = DiagnosticLogCodes.UNAVAILABLE_IN_INSTRUMENTATION
    override fun clear() = DiagnosticLogCodes.UNAVAILABLE_IN_INSTRUMENTATION
    override fun close() = Unit
}

internal object DiagnosticLogSchema {
    const val VERSION = 1

    val V1: List<String> = listOf(
        "CREATE TABLE diagnostic_events (id INTEGER PRIMARY KEY AUTOINCREMENT, at_ms INTEGER NOT NULL, " +
            "source TEXT NOT NULL CHECK (length(source) BETWEEN 1 AND 80), " +
            "outcome TEXT NOT NULL CHECK (outcome IN ('ok', 'failed', 'skipped')), " +
            "code TEXT NOT NULL CHECK (length(code) BETWEEN 1 AND 80))",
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
        return actual.filterKeys { it != "android_metadata" && it != "sqlite_sequence" && !it.startsWith("sqlite_autoindex_") }
    }

    fun matches(db: SQLiteDatabase): Boolean = objects(db) == expected
}

/**
 * The technical log (`diagnostic-log.db` v1, ADR 0065): when a background job ran, how it ended and its stable code.
 * It holds no clinical datum and is the only file «Borrar registro técnico» empties. The newest
 * [DiagnosticLogCodes.MAX_EVENTS] entries of each source are kept; older ones are dropped in the same transaction. A foreign or later
 * file is reported and left untouched.
 */
internal class SqliteDiagnosticLog(context: Context, name: String? = DATABASE_NAME) : ClosableDiagnosticLog {
    private class UnsupportedSchema : RuntimeException()

    init { LocalStatusGuard.checkDatabase(context.applicationContext, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, DiagnosticLogSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("technical_log.corrupt") }) {
        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            DiagnosticLogSchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!DiagnosticLogSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): DiagnosticLogRead = try {
        helper.readableDatabase.rawQuery("SELECT at_ms, source, outcome, code FROM diagnostic_events ORDER BY id", null).use {
            val events = ArrayList<DiagnosticEvent>()
            while (it.moveToNext()) {
                val outcome = DiagnosticOutcome.of(it.getString(2)) ?: return DiagnosticLogRead.Failed(DiagnosticLogCodes.READ_FAILED)
                events += DiagnosticEvent.of(it.getLong(0), it.getString(1), outcome, it.getString(3))
                    ?: return DiagnosticLogRead.Failed(DiagnosticLogCodes.READ_FAILED)
            }
            DiagnosticLogRead.Available(events)
        }
    } catch (_: UnsupportedSchema) {
        DiagnosticLogRead.Failed(DiagnosticLogCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        DiagnosticLogRead.Failed(DiagnosticLogCodes.READ_FAILED)
    }

    override fun append(event: DiagnosticEvent): String? = write {
        val id = insert("diagnostic_events", null, ContentValues().apply {
            put("at_ms", event.atEpochMs)
            put("source", event.source)
            put("outcome", event.outcome.code)
            put("code", event.code)
        })
        if (id < 0) return@write false
        // Per source, so the frequent alert checks never push out a rarer reading or reminder.
        execSQL("DELETE FROM diagnostic_events WHERE source = ? AND id NOT IN (SELECT id FROM diagnostic_events " +
            "WHERE source = ? ORDER BY id DESC LIMIT ?)", arrayOf<Any>(event.source, event.source, DiagnosticLogCodes.MAX_EVENTS))
        true
    }

    /** Deletes the rows of this file's only table. No other file is named here. */
    override fun clear(): String? = write {
        delete("diagnostic_events", null, null)
        true
    }

    private fun write(block: SQLiteDatabase.() -> Boolean): String? = try {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            if (!db.block()) DiagnosticLogCodes.WRITE_FAILED else { db.setTransactionSuccessful(); null }
        } finally {
            db.endTransaction()
        }
    } catch (_: UnsupportedSchema) {
        DiagnosticLogCodes.UNSUPPORTED_SCHEMA
    } catch (_: RuntimeException) {
        DiagnosticLogCodes.WRITE_FAILED
    }

    override fun close() = helper.close()

    companion object {
        const val DATABASE_NAME = "diagnostic-log.db"
    }
}

/**
 * Where the background jobs note their runs (ADR 0065). It never throws and never blocks a job: a note that cannot be
 * stored is lost, and «Estado» then shows the run as unknown. Instrumentation never reaches the app's own file.
 */
internal object TechnicalLog {
    /** Process-local test seam; production uses the app database. */
    @Volatile var factory: ((Context) -> ClosableDiagnosticLog)? = null

    fun open(context: Context): ClosableDiagnosticLog = factory?.invoke(context)
        ?: if (LocalStatusGuard.active) UnavailableDiagnosticLog else SqliteDiagnosticLog(context)

    fun record(context: Context, source: String, outcome: DiagnosticOutcome, code: String, atEpochMs: Long = System.currentTimeMillis()) {
        val event = DiagnosticEvent.of(atEpochMs, source, outcome, code) ?: return
        try {
            open(context.applicationContext).use { it.append(event) }
        } catch (_: RuntimeException) {
            // The job goes on; its run is simply not noted.
        }
    }
}
