package org.bolusai.next.forecast

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.engine.forecast.MealPathCell
import org.bolusai.engine.forecast.MealPathSeed
import org.bolusai.engine.forecast.MealSlot
import java.io.Closeable
import java.io.File

/** What the meal-path seed store holds. Nothing seeded is a fact; an unreadable store is unknown, never «nothing seeded». */
internal sealed interface MealPathSeedRead {
    data object None : MealPathSeedRead
    data class Loaded(val seed: MealPathSeed, val importedAtEpochMs: Long) : MealPathSeedRead
    data class Failed(val code: String) : MealPathSeedRead
}

internal interface MealPathSeedStore {
    fun read(): MealPathSeedRead

    /** Stores [seed] once and for all: a second seed is rejected with [MealPathSeedCodes.ALREADY_SEEDED]. */
    fun import(seed: MealPathSeed, atEpochMs: Long): SeedImport
}

internal interface ClosableMealPathSeedStore : MealPathSeedStore, Closeable

/**
 * Barrier for instrumentation, like the other local stores. Once activated by the test runner no code in the process
 * may open the app's own `meal-path-seed.db` or touch a seed file waiting in the app's files. Production never activates it.
 */
internal object MealPathSeedGuard {
    const val REAL_DATABASE_DENIED = "meal_path_seed.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteMealPathSeedStore.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** Store used when no synthetic one was injected during instrumentation: unknown, never empty. */
internal object UnavailableMealPathSeedStore : ClosableMealPathSeedStore {
    override fun read(): MealPathSeedRead = MealPathSeedRead.Failed(MealPathSeedCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun import(seed: MealPathSeed, atEpochMs: Long): SeedImport =
        SeedImport.Rejected(MealPathSeedCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun close() = Unit
}

/**
 * Schema of `meal-path-seed.db` v1 (ADR 0093): the single seed and its aggregated cells, every sum a whole number as
 * the file states it. Neither table can be updated or deleted, a second seed cannot be inserted, and cells cannot be
 * added once the seed row exists.
 */
internal object MealPathSeedSchema {
    const val VERSION = 1

    val V1: List<String> = listOf(
        """
        CREATE TABLE seed (
            id INTEGER PRIMARY KEY CHECK (id = 1),
            origin TEXT NOT NULL CHECK (length(origin) > 0),
            source_id TEXT NOT NULL CHECK (length(source_id) > 0),
            period_from_ms INTEGER NOT NULL,
            period_to_ms INTEGER NOT NULL CHECK (period_to_ms >= period_from_ms),
            imported_at_ms INTEGER NOT NULL,
            status TEXT NOT NULL CHECK (status = 'informative_not_treatment')
        )
        """.trimIndent(),
        """
        CREATE TABLE seed_cells (
            slot TEXT NOT NULL CHECK (slot IN ('breakfast', 'lunch', 'dinner')),
            since_min INTEGER NOT NULL CHECK (since_min IN (0, 30, 60, 90, 120, 150)),
            horizon_min INTEGER NOT NULL CHECK (horizon_min IN (30, 60, 90, 120)),
            meals INTEGER NOT NULL CHECK (meals > 0),
            anchors INTEGER NOT NULL CHECK (anchors >= meals),
            sum_change INTEGER NOT NULL,
            sum_level INTEGER NOT NULL CHECK (sum_level >= 0),
            sum_short INTEGER NOT NULL,
            sum_long INTEGER NOT NULL,
            sum_carbs INTEGER NOT NULL CHECK (sum_carbs >= 0),
            sum_carbs_squared INTEGER NOT NULL CHECK (sum_carbs_squared >= 0),
            sum_carbs_change INTEGER NOT NULL,
            sum_carbs_level INTEGER NOT NULL CHECK (sum_carbs_level >= 0),
            sum_carbs_short INTEGER NOT NULL,
            sum_carbs_long INTEGER NOT NULL,
            PRIMARY KEY (slot, since_min, horizon_min)
        )
        """.trimIndent(),
        "CREATE TRIGGER seed_immutable_update BEFORE UPDATE ON seed BEGIN SELECT RAISE(ABORT, 'meal_path_seed.immutable'); END",
        "CREATE TRIGGER seed_immutable_delete BEFORE DELETE ON seed BEGIN SELECT RAISE(ABORT, 'meal_path_seed.immutable'); END",
        "CREATE TRIGGER seed_cells_immutable_update BEFORE UPDATE ON seed_cells " +
            "BEGIN SELECT RAISE(ABORT, 'meal_path_seed.immutable'); END",
        "CREATE TRIGGER seed_cells_immutable_delete BEFORE DELETE ON seed_cells " +
            "BEGIN SELECT RAISE(ABORT, 'meal_path_seed.immutable'); END",
        "CREATE TRIGGER seed_cells_only_before_seed BEFORE INSERT ON seed_cells WHEN EXISTS (SELECT 1 FROM seed) " +
            "BEGIN SELECT RAISE(ABORT, 'meal_path_seed.already_seeded'); END",
    )

    /** The sums of a cell in the order of their columns, after slot, since, horizon, meals and anchors. */
    val SUMS: List<String> = listOf("sum_change", "sum_level", "sum_short", "sum_long", "sum_carbs", "sum_carbs_squared",
        "sum_carbs_change", "sum_carbs_level", "sum_carbs_short", "sum_carbs_long")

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

    /** The sums of [cell] as the whole numbers they were imported as; null when one is not whole. */
    fun wholeSums(cell: MealPathCell): List<Long>? = listOf(cell.sumChange, cell.sumLevel, cell.sumShortChange,
        cell.sumLongChange, cell.sumCarbs, cell.sumCarbsSquared, cell.sumCarbsChange, cell.sumCarbsLevel,
        cell.sumCarbsShortChange, cell.sumCarbsLongChange).map { value ->
        val whole = value.toLong()
        if (whole.toDouble() != value) return null
        whole
    }
}

/**
 * Device adapter of the seed of the meal path (ADR 0093). `synchronous=FULL`, one exclusive transaction for the whole
 * seed. A file that is not exactly v1, or holds an inconsistent row, is reported and left untouched. Nothing here
 * reads the network.
 */
internal class SqliteMealPathSeedStore(context: Context, name: String? = DATABASE_NAME) : ClosableMealPathSeedStore {
    private class UnsupportedSchema : RuntimeException()

    init { MealPathSeedGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, MealPathSeedSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("meal_path_seed.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            MealPathSeedSchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!MealPathSeedSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): MealPathSeedRead = try {
        stored(helper.readableDatabase)
    } catch (_: UnsupportedSchema) {
        MealPathSeedRead.Failed(MealPathSeedCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        MealPathSeedRead.Failed(MealPathSeedCodes.READ_FAILED)
    }

    override fun import(seed: MealPathSeed, atEpochMs: Long): SeedImport {
        // Every sum is stored as the whole number the file stated; a seed that is not whole is not one of its files.
        val rows = seed.cells.map { cell -> cell to (MealPathSeedSchema.wholeSums(cell) ?: return SeedImport.Rejected(MealPathSeedCodes.WRITE_FAILED)) }
        return write(seed, rows, atEpochMs)
    }

    private fun write(seed: MealPathSeed, rows: List<Pair<MealPathCell, List<Long>>>, atEpochMs: Long): SeedImport = try {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            when (val current = stored(db)) {
                is MealPathSeedRead.Loaded -> SeedImport.Rejected(MealPathSeedCodes.ALREADY_SEEDED)
                is MealPathSeedRead.Failed -> SeedImport.Rejected(current.code)
                MealPathSeedRead.None -> {
                    rows.forEach { (cell, sums) ->
                        db.insertOrThrow("seed_cells", null, ContentValues().apply {
                            put("slot", cell.slot.code)
                            put("since_min", cell.sinceMinutes)
                            put("horizon_min", cell.horizonMinutes)
                            put("meals", cell.meals)
                            put("anchors", cell.anchors)
                            MealPathSeedSchema.SUMS.forEachIndexed { index, column -> put(column, sums[index]) }
                        })
                    }
                    db.insertOrThrow("seed", null, ContentValues().apply {
                        put("id", 1)
                        put("origin", seed.origin)
                        put("source_id", seed.sourceId)
                        put("period_from_ms", seed.periodFromEpochMs)
                        put("period_to_ms", seed.periodToEpochMs)
                        put("imported_at_ms", atEpochMs)
                        put("status", MealPathSeedCodes.STATUS)
                    })
                    db.setTransactionSuccessful()
                    SeedImport.Imported
                }
            }
        } finally {
            db.endTransaction()
        }
    } catch (_: UnsupportedSchema) {
        SeedImport.Rejected(MealPathSeedCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        SeedImport.Rejected(MealPathSeedCodes.WRITE_FAILED)
    }

    override fun close() = helper.close()

    private fun stored(db: SQLiteDatabase): MealPathSeedRead {
        val cells = ArrayList<MealPathCell>()
        db.rawQuery("SELECT slot, since_min, horizon_min, meals, anchors, ${MealPathSeedSchema.SUMS.joinToString()} " +
            "FROM seed_cells ORDER BY slot, since_min, horizon_min", null).use {
            while (it.moveToNext()) {
                val slot = MealSlot.fromCode(it.getString(0)) ?: return MealPathSeedRead.Failed(MealPathSeedCodes.CORRUPT_ROW)
                cells += try {
                    MealPathCell(slot, it.getInt(1), it.getInt(2), it.getInt(3), it.getInt(4), it.getLong(5).toDouble(),
                        it.getLong(6).toDouble(), it.getLong(7).toDouble(), it.getLong(8).toDouble(), it.getLong(9).toDouble(),
                        it.getLong(10).toDouble(), it.getLong(11).toDouble(), it.getLong(12).toDouble(), it.getLong(13).toDouble(),
                        it.getLong(14).toDouble())
                } catch (_: IllegalArgumentException) {
                    return MealPathSeedRead.Failed(MealPathSeedCodes.CORRUPT_ROW)
                }
            }
        }
        db.rawQuery("SELECT origin, source_id, period_from_ms, period_to_ms, imported_at_ms, status FROM seed", null).use {
            if (!it.moveToFirst()) {
                // Cells without their seed row never commit; finding them means the file is not ours.
                return if (cells.isEmpty()) MealPathSeedRead.None else MealPathSeedRead.Failed(MealPathSeedCodes.CORRUPT_ROW)
            }
            if (it.getString(5) != MealPathSeedCodes.STATUS || cells.isEmpty()) {
                return MealPathSeedRead.Failed(MealPathSeedCodes.CORRUPT_ROW)
            }
            return try {
                MealPathSeedRead.Loaded(MealPathSeed(it.getString(0), it.getString(1), it.getLong(2), it.getLong(3), cells),
                    it.getLong(4))
            } catch (_: IllegalArgumentException) {
                MealPathSeedRead.Failed(MealPathSeedCodes.CORRUPT_ROW)
            }
        }
    }

    companion object {
        const val DATABASE_NAME = "meal-path-seed.db"
    }
}

/** What happened to a meal-path seed file found waiting, for Diagnóstico. Null fields mean there was nothing to say. */
internal data class MealPathSeedIntake(val read: MealPathSeedRead, val fileCode: String? = null, val fileLine: Int? = null,
                                       val importedNow: Boolean = false)

/**
 * The seed of the meal path as the screens read it, and the single way it gets in (ADR 0093), as the seed of the band
 * (ADR 0057): a file named [MealPathSeedFile.NAME] placed in the app's own files directory, imported once when nothing
 * is seeded yet and removed after it is stored; a rejected file stays where it is and its cause is shown.
 */
internal object MealPathSeeds {
    fun intake(store: MealPathSeedStore, pending: File?, nowEpochMs: Long): MealPathSeedIntake {
        val current = store.read()
        if (pending == null || !pending.isFile) return MealPathSeedIntake(current)
        if (current is MealPathSeedRead.Loaded) return MealPathSeedIntake(current, MealPathSeedCodes.ALREADY_SEEDED)
        if (current is MealPathSeedRead.Failed) return MealPathSeedIntake(current)
        if (pending.length() > MealPathSeedFile.MAX_CHARS) return MealPathSeedIntake(current, MealPathSeedCodes.FILE_TOO_LARGE)
        val text = try {
            pending.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            return MealPathSeedIntake(current, MealPathSeedCodes.FILE_UNREADABLE)
        }
        return when (val parsed = MealPathSeedFile.parse(text)) {
            is MealPathSeedFileRead.Rejected -> MealPathSeedIntake(current, parsed.code, parsed.line)
            is MealPathSeedFileRead.Parsed -> when (val outcome = store.import(parsed.seed, nowEpochMs)) {
                is SeedImport.Rejected -> MealPathSeedIntake(store.read(), outcome.code)
                SeedImport.Imported -> {
                    pending.delete()
                    MealPathSeedIntake(store.read(), importedNow = true)
                }
            }
        }
    }

    /** Production read. During instrumentation neither the app's own store nor a waiting file is touched. */
    fun intake(context: Context, nowEpochMs: Long): MealPathSeedIntake {
        if (MealPathSeedGuard.active) return MealPathSeedIntake(UnavailableMealPathSeedStore.read())
        val app = context.applicationContext
        val pending = File(app.filesDir, MealPathSeedFile.NAME)
        // Nothing seeded and nothing waiting: the database file is not created just to say so.
        if (!pending.isFile && !app.getDatabasePath(SqliteMealPathSeedStore.DATABASE_NAME).exists()) {
            return MealPathSeedIntake(MealPathSeedRead.None)
        }
        return SqliteMealPathSeedStore(app).use { intake(it, pending, nowEpochMs) }
    }
}
