package org.bolusai.next.meals

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import org.bolusai.meals.*
import java.io.Closeable

/**
 * Device adapter for the shared draft port. Rows are never rewritten. Since schema v4 (ADR 0034) only the current
 * revision of each meal is kept, plus the revision pinned for Bolo while it stays pinned: every write removes the older
 * ones in its own transaction and proves the result before commit, and triggers abort any other removal, every update of
 * a revision and every insert that is not the latest revision plus one, so numbers are never reused.
 */
internal class SqliteMealRepository(context: Context, name: String? = "meal-drafts.db") :
    MealRepository, MealSelectionRepository, Closeable {
    private class UnsupportedSchema : RuntimeException()
    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, SCHEMA_VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("meal.storage.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
            db.setForeignKeyConstraintsEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name != 'android_metadata'", null).use {
                if (it.moveToFirst()) throw UnsupportedSchema()
            }
            db.execSQL("""
                CREATE TABLE meal_revisions (
                    id TEXT NOT NULL, revision INTEGER NOT NULL CHECK(revision > 0),
                    schema_version INTEGER NOT NULL CHECK(schema_version = 1),
                    kind TEXT NOT NULL CHECK(kind IN ('DRAFT','DISH')),
                    basis TEXT NOT NULL CHECK(basis IN ('UNSPECIFIED','TOTAL_GRAMS')),
                    name TEXT, carbs TEXT, fat TEXT, protein TEXT, fiber TEXT, notes TEXT,
                    source_id TEXT, source_revision INTEGER,
                    $RESTORED_FROM_COLUMN,
                    $FOODS_COLUMN,
                    PRIMARY KEY(id, revision),
                    CHECK((source_id IS NULL AND source_revision IS NULL) OR
                        (kind = 'DRAFT' AND source_id IS NOT NULL AND source_revision > 0))
                )
            """.trimIndent())
            createSelectionTable(db)
            V4_TRIGGERS.forEach(db::execSQL)
        }

        /**
         * Runs inside the helper's upgrade transaction: any invalid row rolls everything back and leaves the file at its
         * version exactly as it was. v1 and v2 -> v3 add restoration provenance as NULL, which is exact because
         * restoration did not exist before v3. v1, v2 and v3 -> v4 (ADR 0034) add the retention triggers and then, once,
         * remove every revision that is neither the latest of its meal nor the one pinned for Bolo. Every version -> v5
         * (ADR 0043) adds the foods column as NULL. No row is rewritten.
         */
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion !in 1..4 || newVersion != SCHEMA_VERSION) throw UnsupportedSchema()
            if (oldVersion < 3) db.execSQL("ALTER TABLE meal_revisions ADD COLUMN $RESTORED_FROM_COLUMN")
            if (oldVersion == 1) createSelectionTable(db)
            // v5 (ADR 0043): every meal saved before it was typed as totals, so its foods are NULL, which is exact.
            db.execSQL("ALTER TABLE meal_revisions ADD COLUMN $FOODS_COLUMN")
            db.rawQuery("SELECT * FROM meal_revisions", null).use {
                while (it.moveToNext()) decode(it)
            }
            db.rawQuery("PRAGMA foreign_key_check", null).use {
                if (it.moveToFirst()) throw SQLiteDatabaseCorruptException(MealFailure.CORRUPT_STORAGE.code)
            }
            if (oldVersion < 4) {
                V4_TRIGGERS.forEach(db::execSQL)
                keepCurrentOnly(db)
            }
        }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
    }

    private fun createSelectionTable(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE meal_selection (
                slot INTEGER PRIMARY KEY CHECK(slot = 1),
                id TEXT NOT NULL, revision INTEGER NOT NULL,
                FOREIGN KEY(id, revision) REFERENCES meal_revisions(id, revision)
            )
        """.trimIndent())
    }

    override fun readSelection(): MealSelection = try {
        val db = helper.readableDatabase
        var result: MealSelection = MealSelection.Missing
        db.transaction {
            db.rawQuery("SELECT id, revision FROM meal_selection WHERE slot = 1", null).use { selection ->
                if (selection.moveToFirst()) {
                    val id = selection.getString(0)
                    val snapshot = db.rawQuery("SELECT * FROM meal_revisions WHERE id = ? AND revision = ?",
                        arrayOf(id, selection.getLong(1).toString())).use {
                        require(it.moveToFirst()); decode(it)
                    }
                    result = MealSelection.Reviewed(snapshot, requireNotNull(latest(db, id)))
                }
            }
        }
        result
    } catch (failure: RuntimeException) {
        MealSelection.Failed(reason(failure, MealFailure.READ_FAILED))
    }

    override fun select(record: MealRecord): MealSelection = try {
        val db = helper.writableDatabase
        var result: MealSelection = MealSelection.Failed(MealFailure.SAVE_FAILED)
        db.transaction {
            val current = latest(db, record.id)
            result = when {
                record.revision <= 0 -> MealSelection.Failed(MealFailure.INVALID_RECORD)
                current != record -> MealSelection.Failed(MealFailure.CONFLICT)
                else -> {
                    val values = ContentValues().apply {
                        put("slot", 1); put("id", record.id); put("revision", record.revision)
                    }
                    if (db.update("meal_selection", values, "slot = 1", null) == 0) {
                        db.insertOrThrow("meal_selection", null, values)
                    }
                    // The revision pinned before, if older than its latest, is no longer needed.
                    keepCurrentOnly(db)
                    MealSelection.Reviewed(record, current)
                }
            }
        }
        result
    } catch (failure: RuntimeException) {
        MealSelection.Failed(reason(failure, MealFailure.SAVE_FAILED))
    }

    override fun clearSelection(): MealSelection = try {
        val db = helper.writableDatabase
        db.transaction {
            db.delete("meal_selection", "slot = 1", null)
            keepCurrentOnly(db)
        }
        // Missing is reported only after commit; the latest revision of every meal stays.
        MealSelection.Missing
    } catch (failure: RuntimeException) {
        MealSelection.Failed(reason(failure, MealFailure.SAVE_FAILED))
    }

    private fun latest(db: SQLiteDatabase, id: String): MealRecord? =
        db.rawQuery("SELECT * FROM meal_revisions WHERE id = ? ORDER BY revision DESC LIMIT 1",
            arrayOf(id)).use { if (it.moveToFirst()) decode(it) else null }

    /**
     * The current revision of each meal of [kind], last saved first (ADR 0081): a save appends a row, so the newest
     * rowid is the latest save. Only the order of the reading; nothing stored changes.
     */
    override fun read(kind: MealKind): MealRead = try {
        val records = helper.readableDatabase.rawQuery("""
            SELECT * FROM meal_revisions m WHERE kind = ? AND revision =
                (SELECT MAX(revision) FROM meal_revisions WHERE id = m.id) ORDER BY rowid DESC
        """.trimIndent(), arrayOf(kind.name)).use { cursor ->
            buildList { while (cursor.moveToNext()) add(decode(cursor)) }
        }
        MealRead.Loaded(records)
    } catch (failure: RuntimeException) {
        MealRead.Failed(reason(failure, MealFailure.READ_FAILED))
    }

    override fun save(editor: MealRecord): MealSave = try {
        val db = helper.writableDatabase
        var result: MealSave = MealSave.Failed(MealFailure.SAVE_FAILED)
        db.transaction {
            val previous = db.rawQuery("SELECT * FROM meal_revisions WHERE id = ? ORDER BY revision DESC LIMIT 1",
                arrayOf(editor.id)).use { if (it.moveToFirst()) decode(it) else null }
            val next = editor.copy(revision = Math.addExact(editor.revision, 1))
            result = when {
                previous == next -> MealSave.Saved(previous)
                (previous?.revision ?: 0) != editor.revision -> MealSave.Failed(MealFailure.CONFLICT)
                previous != null && (previous.kind != editor.kind || previous.copiedFrom != editor.copiedFrom) ->
                    MealSave.Failed(MealFailure.INVALID_RECORD)
                // Restoration is withdrawn (ADR 0034): a new revision never carries restoration provenance.
                next.restoredFrom != null -> MealSave.Failed(MealFailure.INVALID_RECORD)
                else -> {
                    db.insertOrThrow("meal_revisions", null, encode(next))
                    // ADR 0034: only the new revision stays (and a pinned one). Any failure rolls the whole save back.
                    keepCurrentOnly(db)
                    check(latest(db, editor.id) == next)
                    MealSave.Saved(next)
                }
            }
        }
        // Including commit failure: the caller sees Saved only after transaction returns.
        result
    } catch (failure: RuntimeException) {
        MealSave.Failed(reason(failure, MealFailure.SAVE_FAILED))
    }

    /**
     * Removes every revision that is neither the latest of its meal nor the one pinned for Bolo, inside the caller's
     * transaction, and proves the result: no such revision is left, every meal still has its latest revision and the
     * pin still resolves. Throws on any difference, so the caller's transaction never commits a half-pruned store.
     */
    private fun keepCurrentOnly(db: SQLiteDatabase) {
        fun count(sql: String): Long = db.rawQuery(sql, null).use { check(it.moveToFirst()); it.getLong(0) }
        if (count("SELECT COUNT(*) FROM meal_revisions $PRUNABLE") == 0L) return
        val meals = count("SELECT COUNT(DISTINCT id) FROM meal_revisions")
        pruneHook?.invoke(db)
        db.execSQL("DELETE FROM meal_revisions $PRUNABLE")
        check(count("SELECT COUNT(*) FROM meal_revisions $PRUNABLE") == 0L)
        check(count("SELECT COUNT(DISTINCT id) FROM meal_revisions") == meals)
        check(count("SELECT COUNT(*) FROM meal_selection pin WHERE NOT EXISTS (SELECT 1 FROM meal_revisions kept " +
            "WHERE kept.id = pin.id AND kept.revision = pin.revision)") == 0L)
    }

    private fun reason(failure: RuntimeException, fallback: MealFailure): MealFailure = when (failure) {
        is UnsupportedSchema -> MealFailure.UNSUPPORTED_SCHEMA
        is SQLiteDatabaseCorruptException -> MealFailure.CORRUPT_STORAGE
        is IllegalArgumentException, is ArithmeticException -> MealFailure.INVALID_RECORD
        is SQLiteException -> fallback
        else -> fallback
    }

    private fun encode(record: MealRecord) = ContentValues().apply {
        put("id", record.id)
        put("revision", record.revision)
        put("schema_version", record.schemaVersion)
        put("kind", record.kind.name)
        put("basis", record.content.basis.name)
        fieldNames.zip(record.content.fields).forEach { (key, field) ->
            when (field) {
                DraftField.Missing -> putNull(key)
                is DraftField.Entered -> put(key, field.text)
            }
        }
        record.copiedFrom?.let { put("source_id", it.id); put("source_revision", it.revision) }
        record.restoredFrom?.let { put("restored_from", it) }
        record.content.foods?.let { put("foods", MealFoods.encode(it)) }
    }

    private fun decode(cursor: Cursor): MealRecord {
        fun value(key: String): String? = cursor.getColumnIndexOrThrow(key).let {
            if (cursor.isNull(it)) null else cursor.getString(it)
        }
        fun field(key: String): DraftField = value(key)?.let { DraftField.Entered(it) } ?: DraftField.Missing
        val sourceId = value("source_id")
        val sourceRevision = value("source_revision")
        require((sourceId == null) == (sourceRevision == null))
        val revision = value("revision")!!.toLong()
        require(revision > 0)
        if (value("schema_version") != "1") throw UnsupportedSchema()
        return MealRecord(value("id")!!, revision, MealKind.valueOf(value("kind")!!),
            MealContent(field("name"), field("carbs"), field("fat"), field("protein"), field("fiber"),
                field("notes"), NutritionBasis.valueOf(value("basis")!!), value("foods")?.let(MealFoods::decode)),
            sourceId?.let { DishReference(it, sourceRevision!!.toLong()) },
            value("restored_from")?.toLong()).also { require(it.hasValidSavedProvenance) }
    }

    override fun close() = helper.close()

    /**
     * Test seam only: runs inside the write or migration transaction right before the removal, so device tests can make
     * it fail and prove the rollback. Always null in the app.
     */
    @Volatile internal var pruneHook: ((SQLiteDatabase) -> Unit)? = null

    internal companion object {
        const val SCHEMA_VERSION = 5

        /** Rows a write removes: older than the latest of their meal and not pinned for Bolo (ADR 0034). */
        private const val PRUNABLE = "WHERE revision < (SELECT MAX(revision) FROM meal_revisions latest " +
            "WHERE latest.id = meal_revisions.id) AND NOT EXISTS (SELECT 1 FROM meal_selection pin " +
            "WHERE pin.id = meal_revisions.id AND pin.revision = meal_revisions.revision)"

        /**
         * v4 storage invariants (ADR 0034). A revision is deleted only below the latest of its meal and never while it
         * is pinned; no revision is rewritten; a new revision is exactly the latest plus one, so a number is never
         * reused, not even one whose row was removed.
         */
        val V4_TRIGGERS = listOf(
            """
            CREATE TRIGGER meal_revisions_keep_current BEFORE DELETE ON meal_revisions
            WHEN NOT EXISTS (SELECT 1 FROM meal_revisions newer WHERE newer.id = OLD.id AND newer.revision > OLD.revision)
                OR EXISTS (SELECT 1 FROM meal_selection pin WHERE pin.id = OLD.id AND pin.revision = OLD.revision)
            BEGIN SELECT RAISE(ABORT, 'meal.storage.current_revision_kept'); END
            """.trimIndent(),
            """
            CREATE TRIGGER meal_revisions_no_update BEFORE UPDATE ON meal_revisions
            BEGIN SELECT RAISE(ABORT, 'meal.storage.revision_immutable'); END
            """.trimIndent(),
            """
            CREATE TRIGGER meal_revisions_next_only BEFORE INSERT ON meal_revisions
            WHEN NEW.revision != COALESCE((SELECT MAX(revision) FROM meal_revisions WHERE id = NEW.id), 0) + 1
            BEGIN SELECT RAISE(ABORT, 'meal.storage.revision_not_next'); END
            """.trimIndent(),
        )
        /** Shared by onCreate and the v1/v2 upgrade so both paths enforce the same invariant. */
        const val RESTORED_FROM_COLUMN = "restored_from INTEGER CHECK(restored_from IS NULL OR " +
            "(restored_from > 0 AND restored_from < revision - 1))"
        /** ADR 0043: the foods of a meal made of them, as [MealFoods.encode] writes them; NULL for a meal of totals. */
        const val FOODS_COLUMN = "foods TEXT"
        val fieldNames = listOf("name", "carbs", "fat", "protein", "fiber", "notes")
    }
}
