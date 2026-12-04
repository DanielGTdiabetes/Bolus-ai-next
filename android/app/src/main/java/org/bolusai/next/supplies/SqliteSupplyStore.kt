package org.bolusai.next.supplies

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.supplies.SupplyAppendOutcome
import org.bolusai.supplies.SupplyCodes
import org.bolusai.supplies.SupplyEvent
import org.bolusai.supplies.SupplyItem
import org.bolusai.supplies.SupplyRead
import org.bolusai.supplies.SupplyRules
import org.bolusai.supplies.SupplyState
import org.bolusai.supplies.SupplyStore
import java.io.Closeable

/** A supply store the activity can close with its view model. */
internal interface ClosableSupplyStore : SupplyStore, Closeable

/**
 * Barrier for instrumentation, like the basal log guard. Once activated by the test runner no code in the process may
 * open the app's own `supplies.db` or post a real low-stock notice. Production never activates it.
 */
internal object SupplyStorageGuard {
    const val REAL_DATABASE_DENIED = "supplies.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteSupplyStore.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** Store used when no synthetic one was injected during instrumentation: unknown, never empty. */
internal object UnavailableSupplyStore : ClosableSupplyStore {
    override fun read(): SupplyRead = SupplyRead.Failed(SupplyCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun append(events: List<SupplyEvent>): SupplyAppendOutcome =
        SupplyAppendOutcome.Rejected(SupplyCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun close() = Unit
}

/**
 * Schema of `supplies.db` v1 (ADR 0052): one append-only table of counts, thresholds, uses and notices. A dose uses an
 * item once and a day warns once, by unique indexes; triggers forbid any update or delete.
 */
internal object SupplySchema {
    const val VERSION = 1

    val V1: List<String> = listOf(
        """
        CREATE TABLE supply_events (
            seq INTEGER PRIMARY KEY,
            event_id TEXT NOT NULL UNIQUE CHECK (length(event_id) > 0),
            at_ms INTEGER NOT NULL,
            writer TEXT NOT NULL CHECK (length(writer) > 0),
            item TEXT NOT NULL CHECK (item IN ('supplies_needles', 'supplies_sensors')),
            kind TEXT NOT NULL CHECK (kind IN ('count', 'threshold', 'use', 'notice')),
            quantity INTEGER CHECK (quantity IS NULL OR quantity >= 0),
            dose_event_id TEXT CHECK (dose_event_id IS NULL OR length(dose_event_id) > 0),
            day TEXT CHECK (day IS NULL OR length(day) = 10),
            status TEXT NOT NULL CHECK (status = 'local_inventory_not_clinical'),
            CHECK ((kind = 'use') = (dose_event_id IS NOT NULL)),
            CHECK ((kind = 'notice') = (day IS NOT NULL)),
            CHECK (kind NOT IN ('count', 'notice') OR quantity IS NOT NULL),
            CHECK (kind != 'use' OR quantity IS NULL)
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX supply_events_one_use_per_dose ON supply_events (item, dose_event_id) " +
            "WHERE dose_event_id IS NOT NULL",
        "CREATE UNIQUE INDEX supply_events_one_notice_per_day ON supply_events (item, day) WHERE day IS NOT NULL",
        "CREATE TRIGGER supply_events_immutable_update BEFORE UPDATE ON supply_events " +
            "BEGIN SELECT RAISE(ABORT, 'supplies.append_only'); END",
        "CREATE TRIGGER supply_events_immutable_delete BEFORE DELETE ON supply_events " +
            "BEGIN SELECT RAISE(ABORT, 'supplies.append_only'); END",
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

/**
 * Device adapter of the supply stock (ADR 0052). Append-only by triggers, `synchronous=FULL`, one exclusive transaction
 * per batch. A file that is not exactly v1, or holds an inconsistent row, is reported and left untouched.
 */
internal class SqliteSupplyStore(context: Context, name: String? = DATABASE_NAME) : ClosableSupplyStore {
    private class UnsupportedSchema : RuntimeException()

    init { SupplyStorageGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, SupplySchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("supplies.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            SupplySchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!SupplySchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): SupplyRead = try {
        events(helper.readableDatabase)?.let(SupplyState::fold)?.let { SupplyRead.Available(it) }
            ?: SupplyRead.Failed(SupplyCodes.CORRUPT_ROW)
    } catch (_: UnsupportedSchema) {
        SupplyRead.Failed(SupplyCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        SupplyRead.Failed(SupplyCodes.READ_FAILED)
    }

    override fun append(events: List<SupplyEvent>): SupplyAppendOutcome = try {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val state = events(db)?.let(SupplyState::fold)
            if (state == null) {
                SupplyAppendOutcome.Rejected(SupplyCodes.CORRUPT_ROW)
            } else {
                val outcome = SupplyRules.check(state, events)
                if (outcome == SupplyAppendOutcome.Appended) {
                    events.forEach { db.insertOrThrow("supply_events", null, row(it)) }
                    db.setTransactionSuccessful()
                }
                outcome
            }
        } finally {
            db.endTransaction()
        }
    } catch (_: UnsupportedSchema) {
        SupplyAppendOutcome.Rejected(SupplyCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        SupplyAppendOutcome.Rejected(SupplyCodes.WRITE_FAILED)
    }

    override fun close() = helper.close()

    private fun events(db: SQLiteDatabase): List<SupplyEvent>? {
        val events = mutableListOf<SupplyEvent>()
        db.rawQuery("SELECT event_id, at_ms, writer, item, kind, quantity, dose_event_id, day, status FROM supply_events " +
            "ORDER BY seq", null).use {
            while (it.moveToNext()) events += decode(it) ?: return null
        }
        return events
    }

    private fun decode(c: Cursor): SupplyEvent? {
        if (c.getString(8) != SupplyCodes.STATUS) return null
        val id = c.getString(0)
        val at = c.getLong(1)
        val writer = c.getString(2)
        val item = SupplyItem.of(c.getString(3)) ?: return null
        val quantity = if (c.isNull(5)) null else c.getInt(5)
        return when (c.getString(4)) {
            "count" -> SupplyEvent.Count(id, at, writer, item, quantity ?: return null)
            "threshold" -> SupplyEvent.Threshold(id, at, writer, item, quantity)
            "use" -> SupplyEvent.Use(id, at, writer, item, c.getString(6))
            "notice" -> SupplyEvent.Notice(id, at, writer, item, c.getString(7), quantity ?: return null)
            else -> null
        }
    }

    private fun row(event: SupplyEvent) = ContentValues().apply {
        put("event_id", event.eventId)
        put("at_ms", event.atEpochMs)
        put("writer", event.writer)
        put("item", event.item.key)
        put("status", SupplyCodes.STATUS)
        when (event) {
            is SupplyEvent.Count -> { put("kind", "count"); put("quantity", event.quantity) }
            is SupplyEvent.Threshold -> { put("kind", "threshold"); event.threshold?.let { put("quantity", it) } }
            is SupplyEvent.Use -> { put("kind", "use"); put("dose_event_id", event.doseEventId) }
            is SupplyEvent.Notice -> { put("kind", "notice"); put("day", event.day); put("quantity", event.quantity) }
        }
    }

    companion object {
        const val DATABASE_NAME = "supplies.db"
    }
}
