package org.bolusai.next.supplies

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.supplies.ExpiryDeclaration
import org.bolusai.supplies.ExpiryEvent
import org.bolusai.supplies.ExpiryItem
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
    override fun append(events: List<SupplyEvent>, expiry: List<ExpiryEvent>): SupplyAppendOutcome =
        SupplyAppendOutcome.Rejected(SupplyCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun close() = Unit
}

/**
 * Schema of `supplies.db`. v1 (ADR 0052): one append-only table of counts, thresholds, uses and notices. A dose uses an
 * item once and a day warns once, by unique indexes; triggers forbid any update or delete. v2 (ADR 0118) adds a second
 * append-only table with what expires and leaves the first one exactly as it was.
 */
internal object SupplySchema {
    const val VERSION = 2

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

    /** What v2 adds to v1, run as is by the upgrade from v1. */
    val V2_ADDED: List<String> = listOf(
        """
        CREATE TABLE supply_expiry_events (
            seq INTEGER PRIMARY KEY,
            event_id TEXT NOT NULL UNIQUE CHECK (length(event_id) > 0),
            at_ms INTEGER NOT NULL,
            writer TEXT NOT NULL CHECK (length(writer) > 0),
            item TEXT NOT NULL CHECK (item IN ('supplies_rapid_pen_1', 'supplies_rapid_pen_2', 'supplies_basal_pen',
                'supplies_glucagon', 'supplies_ketone_strips')),
            kind TEXT NOT NULL CHECK (kind IN ('declared', 'notice')),
            label TEXT CHECK (label IS NULL OR length(label) > 0),
            opened_day TEXT CHECK (opened_day IS NULL OR length(opened_day) = 10),
            lasts_days INTEGER CHECK (lasts_days IS NULL OR lasts_days > 0),
            expires_day TEXT CHECK (expires_day IS NULL OR length(expires_day) = 10),
            quantity INTEGER CHECK (quantity IS NULL OR quantity >= 0),
            notice_days INTEGER CHECK (notice_days IS NULL OR notice_days >= 0),
            day TEXT CHECK (day IS NULL OR length(day) = 10),
            status TEXT NOT NULL CHECK (status = 'local_inventory_not_clinical'),
            CHECK ((kind = 'notice') = (day IS NOT NULL)),
            CHECK (kind = 'declared' OR (label IS NULL AND opened_day IS NULL AND lasts_days IS NULL AND
                expires_day IS NULL AND quantity IS NULL AND notice_days IS NULL)),
            CHECK (item IN ('supplies_glucagon', 'supplies_ketone_strips') OR (expires_day IS NULL AND quantity IS NULL)),
            CHECK (item NOT IN ('supplies_glucagon', 'supplies_ketone_strips') OR
                (label IS NULL AND opened_day IS NULL AND lasts_days IS NULL))
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX supply_expiry_events_one_notice_per_day ON supply_expiry_events (item, day) " +
            "WHERE day IS NOT NULL",
        "CREATE TRIGGER supply_expiry_events_immutable_update BEFORE UPDATE ON supply_expiry_events " +
            "BEGIN SELECT RAISE(ABORT, 'supplies.append_only'); END",
        "CREATE TRIGGER supply_expiry_events_immutable_delete BEFORE DELETE ON supply_expiry_events " +
            "BEGIN SELECT RAISE(ABORT, 'supplies.append_only'); END",
        "CREATE TRIGGER supply_expiry_events_shared_id BEFORE INSERT ON supply_expiry_events " +
            "WHEN EXISTS (SELECT 1 FROM supply_events s WHERE s.event_id = NEW.event_id) " +
            "BEGIN SELECT RAISE(ABORT, 'supplies.event_id_conflict'); END",
    )

    /** The objects and SQL text of each version, as this device's SQLite writes them, built once in memory. */
    private val expectedV1: Map<String, String?> by lazy { reference(V1) }
    private val expected: Map<String, String?> by lazy { reference(V1 + V2_ADDED) }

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

    fun matches(db: SQLiteDatabase): Boolean = objects(db) == expected

    /** True when a file to upgrade holds exactly the objects of v1: nothing else is ever upgraded. */
    fun matchesV1(db: SQLiteDatabase): Boolean = objects(db) == expectedV1
}

/**
 * Device adapter of the supply stock (ADR 0052, ADR 0118). Append-only by triggers, `synchronous=FULL`, one exclusive
 * transaction per batch. A file that is not exactly the current version, or holds an inconsistent row, is reported and
 * left untouched. The only upgrade is v1 → v2, which adds a table inside the open transaction of the helper and keeps
 * every v1 row as it was.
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
            (SupplySchema.V1 + SupplySchema.V2_ADDED).forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // The notices and the screen may open the file at once: the second finds it already upgraded by the first.
            if (SupplySchema.matches(db)) return
            if (oldVersion != 1 || newVersion != 2 || !SupplySchema.matchesV1(db)) throw UnsupportedSchema()
            SupplySchema.V2_ADDED.forEach(db::execSQL)
        }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!SupplySchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): SupplyRead = try {
        state(helper.readableDatabase)?.let { SupplyRead.Available(it) } ?: SupplyRead.Failed(SupplyCodes.CORRUPT_ROW)
    } catch (_: UnsupportedSchema) {
        SupplyRead.Failed(SupplyCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        SupplyRead.Failed(SupplyCodes.READ_FAILED)
    }

    override fun append(events: List<SupplyEvent>, expiry: List<ExpiryEvent>): SupplyAppendOutcome = try {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val state = state(db)
            if (state == null) {
                SupplyAppendOutcome.Rejected(SupplyCodes.CORRUPT_ROW)
            } else {
                val outcome = SupplyRules.check(state, events, expiry)
                if (outcome == SupplyAppendOutcome.Appended) {
                    events.forEach { db.insertOrThrow("supply_events", null, row(it)) }
                    expiry.forEach { db.insertOrThrow("supply_expiry_events", null, row(it)) }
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

    private fun state(db: SQLiteDatabase): SupplyState? {
        return SupplyState.fold(events(db) ?: return null, expiryEvents(db) ?: return null)
    }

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

    private fun expiryEvents(db: SQLiteDatabase): List<ExpiryEvent>? {
        val events = mutableListOf<ExpiryEvent>()
        db.rawQuery("SELECT event_id, at_ms, writer, item, kind, label, opened_day, lasts_days, expires_day, quantity, " +
            "notice_days, day, status FROM supply_expiry_events ORDER BY seq", null).use {
            while (it.moveToNext()) events += decodeExpiry(it) ?: return null
        }
        return events
    }

    private fun decodeExpiry(c: Cursor): ExpiryEvent? {
        if (c.getString(12) != SupplyCodes.STATUS) return null
        fun text(column: Int) = if (c.isNull(column)) null else c.getString(column)
        fun number(column: Int) = if (c.isNull(column)) null else c.getInt(column)
        val item = ExpiryItem.of(c.getString(3)) ?: return null
        return when (c.getString(4)) {
            "declared" -> ExpiryEvent.Declared(c.getString(0), c.getLong(1), c.getString(2), item,
                ExpiryDeclaration(text(5), text(6), number(7), text(8), number(9), number(10)))
            "notice" -> ExpiryEvent.Notice(c.getString(0), c.getLong(1), c.getString(2), item, c.getString(11))
            else -> null
        }
    }

    private fun row(event: ExpiryEvent) = ContentValues().apply {
        put("event_id", event.eventId)
        put("at_ms", event.atEpochMs)
        put("writer", event.writer)
        put("item", event.item.key)
        put("status", SupplyCodes.STATUS)
        when (event) {
            is ExpiryEvent.Declared -> {
                put("kind", "declared")
                event.declaration.label?.let { put("label", it) }
                event.declaration.openedDay?.let { put("opened_day", it) }
                event.declaration.lastsDays?.let { put("lasts_days", it) }
                event.declaration.expiresDay?.let { put("expires_day", it) }
                event.declaration.quantity?.let { put("quantity", it) }
                event.declaration.noticeDays?.let { put("notice_days", it) }
            }
            is ExpiryEvent.Notice -> { put("kind", "notice"); put("day", event.day) }
        }
    }

    companion object {
        const val DATABASE_NAME = "supplies.db"
    }
}
