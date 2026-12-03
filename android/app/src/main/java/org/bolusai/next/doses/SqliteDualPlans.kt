package org.bolusai.next.doses

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.insulin.AppendOutcome
import org.bolusai.insulin.DualPlanCodes
import org.bolusai.insulin.DualPlanEvent
import org.bolusai.insulin.DualPlanOutcome
import org.bolusai.insulin.DualPlanRead
import org.bolusai.insulin.DualPlanRules
import org.bolusai.insulin.DualPlanState
import org.bolusai.insulin.DualPlanStore
import java.io.Closeable

/** A dual plan record the activity can close with its view model. */
internal interface ClosableDualPlans : DualPlanStore, Closeable

/**
 * Barrier for instrumentation, like the other storage guards. Once activated by the test runner no code in the process
 * may open the app's own `dual-plans.db`. Production never activates it; it can only be switched on.
 */
internal object DualPlanStorageGuard {
    const val REAL_DATABASE_DENIED = "dual_plan_storage.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteDualPlans.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** Record used when no synthetic one was injected during instrumentation: unknown, never "no plan". */
internal object UnavailableDualPlans : ClosableDualPlans {
    override fun read(): DualPlanRead = DualPlanRead.Failed(DualPlanCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun append(event: DualPlanEvent): AppendOutcome =
        AppendOutcome.Rejected(DualPlanCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun close() = Unit
}

/** Schema text of `dual-plans.db` v1 (ADR 0038), frozen: SQLite keeps it in `sqlite_master.sql`. */
internal object DualPlanSchema {
    const val VERSION = 1

    val V1: List<String> = listOf(
        """
        CREATE TABLE dual_plan_events (
            seq INTEGER PRIMARY KEY,
            event_id TEXT NOT NULL UNIQUE CHECK (length(event_id) > 0),
            kind TEXT NOT NULL CHECK (kind IN ('opened', 'closed')),
            at_ms INTEGER NOT NULL,
            writer TEXT NOT NULL CHECK (length(writer) > 0),
            first_dose_event_id TEXT,
            upfront_units TEXT,
            later_units TEXT,
            after_minutes INTEGER CHECK (after_minutes IS NULL OR after_minutes > 0),
            total_units TEXT,
            plan_id TEXT REFERENCES dual_plan_events(event_id),
            outcome TEXT CHECK (outcome IS NULL OR outcome IN ('given', 'cancelled')),
            second_dose_event_id TEXT,
            status TEXT NOT NULL CHECK (status = 'local_note_not_treatment_authority'),
            CHECK ((kind = 'opened') = (first_dose_event_id IS NOT NULL AND upfront_units IS NOT NULL
                AND later_units IS NOT NULL AND after_minutes IS NOT NULL AND total_units IS NOT NULL)),
            CHECK ((kind = 'closed') = (plan_id IS NOT NULL AND outcome IS NOT NULL)),
            CHECK (kind = 'closed' OR second_dose_event_id IS NULL),
            CHECK (kind = 'opened' OR (first_dose_event_id IS NULL AND upfront_units IS NULL AND later_units IS NULL
                AND after_minutes IS NULL AND total_units IS NULL))
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX dual_plan_events_single_close ON dual_plan_events (plan_id) WHERE plan_id IS NOT NULL",
        "CREATE TRIGGER dual_plan_events_immutable_update BEFORE UPDATE ON dual_plan_events " +
            "BEGIN SELECT RAISE(ABORT, 'dual_plan.append_only'); END",
        "CREATE TRIGGER dual_plan_events_immutable_delete BEFORE DELETE ON dual_plan_events " +
            "BEGIN SELECT RAISE(ABORT, 'dual_plan.append_only'); END",
    )

    private val CREATE_NAME = Regex("^CREATE (?:TABLE|UNIQUE INDEX|TRIGGER) ([a-z_0-9]+) ")

    fun matches(db: SQLiteDatabase): Boolean {
        val expected = V1.associateBy { requireNotNull(CREATE_NAME.find(it)).groupValues[1] }
        val actual = HashMap<String, String?>()
        db.rawQuery("SELECT name, sql FROM sqlite_master", null).use {
            while (it.moveToNext()) actual[it.getString(0)] = if (it.isNull(1)) null else it.getString(1)
        }
        val own = actual.filterKeys { it != "android_metadata" && !it.startsWith("sqlite_autoindex_") }
        return own == expected
    }
}

/**
 * Device adapter of the dual plan record (ADR 0038). Append-only by triggers, `synchronous=FULL`, one exclusive
 * transaction per append. It never deletes, rewrites or repairs.
 */
internal class SqliteDualPlans(context: Context, name: String? = DATABASE_NAME) : ClosableDualPlans {
    private class UnsupportedSchema : RuntimeException()

    init { DualPlanStorageGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, DualPlanSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("dual_plan.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
            db.setForeignKeyConstraintsEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            DualPlanSchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!DualPlanSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): DualPlanRead = try {
        events(helper.readableDatabase)?.let(DualPlanState::fold)?.let { DualPlanRead.Available(it) }
            ?: DualPlanRead.Failed(DualPlanCodes.CORRUPT_ROW)
    } catch (_: UnsupportedSchema) {
        DualPlanRead.Failed(DualPlanCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        DualPlanRead.Failed(DualPlanCodes.READ_FAILED)
    }

    override fun append(event: DualPlanEvent): AppendOutcome = try {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val events = events(db)
            val state = events?.let(DualPlanState::fold)
            if (events == null || state == null) {
                AppendOutcome.Rejected(DualPlanCodes.CORRUPT_ROW)
            } else {
                val outcome = DualPlanRules.check(state, events.firstOrNull { it.eventId == event.eventId }, event)
                if (outcome == AppendOutcome.Appended) {
                    db.insertOrThrow("dual_plan_events", null, row(event))
                    db.setTransactionSuccessful()
                }
                outcome
            }
        } finally {
            db.endTransaction()
        }
    } catch (_: UnsupportedSchema) {
        AppendOutcome.Rejected(DualPlanCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        AppendOutcome.Rejected(DualPlanCodes.WRITE_FAILED)
    }

    override fun close() = helper.close()

    private fun events(db: SQLiteDatabase): List<DualPlanEvent>? {
        val events = mutableListOf<DualPlanEvent>()
        db.rawQuery("SELECT event_id, kind, at_ms, writer, first_dose_event_id, upfront_units, later_units, after_minutes, " +
            "total_units, plan_id, outcome, second_dose_event_id, status FROM dual_plan_events ORDER BY seq", null).use {
            while (it.moveToNext()) events += decode(it) ?: return null
        }
        return events
    }

    private fun decode(c: Cursor): DualPlanEvent? {
        if (c.getString(12) != DualPlanCodes.STATUS) return null
        val id = c.getString(0)
        val at = c.getLong(2)
        val writer = c.getString(3)
        return when (c.getString(1)) {
            "opened" -> DualPlanEvent.Opened(id, at, writer, c.getString(4), c.getString(5), c.getString(6), c.getInt(7),
                c.getString(8))
            "closed" -> DualPlanEvent.Closed(id, at, writer, c.getString(9), DualPlanOutcome.fromCode(c.getString(10)) ?: return null,
                if (c.isNull(11)) null else c.getString(11))
            else -> null
        }
    }

    private fun row(event: DualPlanEvent) = ContentValues().apply {
        put("event_id", event.eventId)
        put("at_ms", event.atEpochMs)
        put("writer", event.writer)
        put("status", DualPlanCodes.STATUS)
        when (event) {
            is DualPlanEvent.Opened -> {
                put("kind", "opened")
                put("first_dose_event_id", event.firstDoseEventId)
                put("upfront_units", event.upfrontUnitsText)
                put("later_units", event.laterUnitsText)
                put("after_minutes", event.afterMinutes)
                put("total_units", event.totalUnitsText)
            }
            is DualPlanEvent.Closed -> {
                put("kind", "closed")
                put("plan_id", event.planId)
                put("outcome", event.outcome.code)
                event.secondDoseEventId?.let { put("second_dose_event_id", it) }
            }
        }
    }

    companion object {
        const val DATABASE_NAME = "dual-plans.db"
    }
}
