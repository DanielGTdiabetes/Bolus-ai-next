package org.bolusai.next.plate

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.meals.MealFood
import org.bolusai.meals.MealFoods
import org.bolusai.plate.PlateAmount
import org.bolusai.plate.PlateAppend
import org.bolusai.plate.PlateCodes
import org.bolusai.plate.PlateEntry
import org.bolusai.plate.PlateEvent
import org.bolusai.plate.PlateOrigin
import org.bolusai.plate.PlateRead
import org.bolusai.plate.PlateRules
import org.bolusai.plate.PlateStore
import java.io.Closeable

/** A plate store the activity can close with its view model. */
internal interface ClosablePlateStore : PlateStore, Closeable

/**
 * Barrier for instrumentation, like the other stores. Once activated by the test runner no code in the process may open
 * the app's own `plate.db`. Production never activates it; it can only be switched on.
 */
internal object PlateStorageGuard {
    const val REAL_DATABASE_DENIED = "plate.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqlitePlateStore.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/**
 * Schema of `plate.db` v1 (ADR 0121). `subject` is the food of an addition, correction or removal, the plate of an
 * emptying or a use, and the dose of a dosing. A food and a dose enter once, and triggers forbid any update or delete.
 */
internal object PlateSchema {
    const val VERSION = 1

    val V1: List<String> = listOf(
        """
        CREATE TABLE plate_events (
            seq INTEGER PRIMARY KEY,
            kind TEXT NOT NULL CHECK (kind IN ('added', 'corrected', 'removed', 'emptied', 'used', 'dosing')),
            at_ms INTEGER NOT NULL,
            subject TEXT NOT NULL CHECK (length(subject) > 0),
            origin TEXT CHECK ((kind = 'added') = (origin IS NOT NULL)),
            food TEXT CHECK ((kind IN ('added', 'corrected')) = (food IS NOT NULL)),
            amount TEXT,
            unit TEXT CHECK ((unit IS NULL) = (amount IS NULL)),
            per_100 TEXT,
            label TEXT,
            detail TEXT,
            draft_revision INTEGER CHECK ((kind = 'used') = (draft_revision IS NOT NULL)),
            plate_id TEXT CHECK ((kind = 'dosing') = (plate_id IS NOT NULL)),
            entry_ids TEXT CHECK ((kind = 'dosing') = (entry_ids IS NOT NULL)),
            status TEXT NOT NULL CHECK (status = 'local_note_not_treatment_authority')
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX plate_events_once ON plate_events (kind, subject) WHERE kind IN ('added', 'dosing')",
        "CREATE TRIGGER plate_events_immutable_update BEFORE UPDATE ON plate_events " +
            "BEGIN SELECT RAISE(ABORT, 'plate.append_only'); END",
        "CREATE TRIGGER plate_events_immutable_delete BEFORE DELETE ON plate_events " +
            "BEGIN SELECT RAISE(ABORT, 'plate.append_only'); END",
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

    /** True when the file holds exactly the objects of v1 with identical SQL. */
    fun matches(db: SQLiteDatabase): Boolean = objects(db) == expected
}

/**
 * Device adapter of the plate (ADR 0121). Append-only by triggers, `synchronous=FULL`, one exclusive transaction per
 * append. A file that is not exactly v1, or holds an inconsistent row, is reported and left untouched.
 */
internal class SqlitePlateStore(context: Context, name: String? = DATABASE_NAME) : ClosablePlateStore {
    private class UnsupportedSchema : RuntimeException()

    init { PlateStorageGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, PlateSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("plate.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            PlateSchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!PlateSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): PlateRead = try {
        events(helper.readableDatabase)?.takeIf { PlateRules.defect(it) == null }?.let { PlateRead.Available(it) }
            ?: PlateRead.Failed(PlateCodes.CORRUPT_ROW)
    } catch (_: UnsupportedSchema) {
        PlateRead.Failed(PlateCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        PlateRead.Failed(PlateCodes.READ_FAILED)
    }

    override fun append(events: List<PlateEvent>): PlateAppend = try {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val stored = events(db)
            val defect = if (stored == null || PlateRules.defect(stored) != null) PlateCodes.CORRUPT_ROW
                else PlateRules.defect(stored, events)
            if (defect != null) PlateAppend.Rejected(defect) else {
                events.forEach { db.insertOrThrow("plate_events", null, row(it)) }
                db.setTransactionSuccessful()
                PlateAppend.Appended
            }
        } finally {
            db.endTransaction()
        }
    } catch (_: UnsupportedSchema) {
        PlateAppend.Rejected(PlateCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        PlateAppend.Rejected(PlateCodes.WRITE_FAILED)
    }

    override fun close() = helper.close()

    private fun events(db: SQLiteDatabase): List<PlateEvent>? {
        val events = mutableListOf<PlateEvent>()
        db.rawQuery("SELECT kind, at_ms, subject, origin, food, amount, unit, per_100, label, detail, draft_revision, " +
            "plate_id, entry_ids, status FROM plate_events ORDER BY seq", null).use {
            while (it.moveToNext()) {
                events += try { decode(it) } catch (_: IllegalArgumentException) { null } ?: return null
            }
        }
        return events
    }

    private fun decode(c: Cursor): PlateEvent? {
        fun text(index: Int) = if (c.isNull(index)) null else c.getString(index)
        fun food(index: Int): MealFood? = text(index)?.let { MealFoods.decode(it).single() }
        if (c.getString(13) != PlateCodes.STATUS) return null
        val at = c.getLong(1)
        val subject = c.getString(2)
        val amount = text(5)?.let { PlateAmount(it, c.getString(6)) }
        return when (c.getString(0)) {
            "added" -> PlateEvent.Added(PlateEntry(subject, at, PlateOrigin.of(c.getString(3)) ?: return null,
                food(4) ?: return null, amount, food(7), text(8), text(9)))
            "corrected" -> PlateEvent.Corrected(at, subject, food(4) ?: return null, amount ?: return null)
            "removed" -> PlateEvent.Removed(at, subject)
            "emptied" -> PlateEvent.Emptied(at, subject)
            "used" -> PlateEvent.Used(at, subject, c.getLong(10))
            "dosing" -> PlateEvent.Dosing(at, c.getString(11), subject, c.getString(12).split('\n'))
            else -> null
        }
    }

    private fun row(event: PlateEvent) = ContentValues().apply {
        fun food(column: String, food: MealFood) = put(column, MealFoods.encode(listOf(food)))
        fun amount(amount: PlateAmount) { put("amount", amount.text); put("unit", amount.unit) }
        put("at_ms", event.atEpochMs)
        put("status", PlateCodes.STATUS)
        when (event) {
            is PlateEvent.Added -> event.entry.let { entry ->
                put("kind", "added"); put("subject", entry.id); put("origin", entry.origin.code)
                food("food", entry.food)
                entry.amount?.let(::amount)
                entry.per100?.let { food("per_100", it) }
                entry.label?.let { put("label", it) }
                entry.detail?.let { put("detail", it) }
            }
            is PlateEvent.Corrected -> {
                put("kind", "corrected"); put("subject", event.entryId)
                food("food", event.food)
                amount(event.amount)
            }
            is PlateEvent.Removed -> { put("kind", "removed"); put("subject", event.entryId) }
            is PlateEvent.Emptied -> { put("kind", "emptied"); put("subject", event.plateId) }
            is PlateEvent.Used -> { put("kind", "used"); put("subject", event.plateId); put("draft_revision", event.draftRevision) }
            is PlateEvent.Dosing -> {
                put("kind", "dosing"); put("subject", event.doseEventId); put("plate_id", event.plateId)
                put("entry_ids", event.entryIds.joinToString("\n"))
            }
        }
    }

    companion object {
        const val DATABASE_NAME = "plate.db"
    }
}
