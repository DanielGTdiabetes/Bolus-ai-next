package org.bolusai.next.forecast

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.engine.forecast.OutcomeContext
import org.bolusai.engine.forecast.OutcomeSeed
import org.bolusai.engine.forecast.SeedBucket
import java.io.Closeable
import java.io.File

/** What the seed store holds. Nothing seeded is a fact; an unreadable store is unknown, never «nothing seeded». */
internal sealed interface SeedRead {
    data object None : SeedRead
    data class Loaded(val seed: OutcomeSeed, val importedAtEpochMs: Long) : SeedRead
    data class Failed(val code: String) : SeedRead
}

internal sealed interface SeedImport {
    data object Imported : SeedImport
    data class Rejected(val code: String) : SeedImport
}

internal interface OutcomeSeedStore {
    fun read(): SeedRead

    /** Stores [seed] once and for all: a second seed is rejected with [OutcomeSeedCodes.ALREADY_SEEDED]. */
    fun import(seed: OutcomeSeed, atEpochMs: Long): SeedImport
}

internal interface ClosableOutcomeSeedStore : OutcomeSeedStore, Closeable

/**
 * Barrier for instrumentation, like the other local stores. Once activated by the test runner no code in the process
 * may open the app's own `forecast-seed.db` or touch a seed file waiting in the app's files. Production never activates it.
 */
internal object OutcomeSeedGuard {
    const val REAL_DATABASE_DENIED = "forecast_seed.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteOutcomeSeedStore.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** Store used when no synthetic one was injected during instrumentation: unknown, never empty. */
internal object UnavailableOutcomeSeedStore : ClosableOutcomeSeedStore {
    override fun read(): SeedRead = SeedRead.Failed(OutcomeSeedCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun import(seed: OutcomeSeed, atEpochMs: Long): SeedImport =
        SeedImport.Rejected(OutcomeSeedCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun close() = Unit
}

/**
 * Schema of `forecast-seed.db` v1 (ADR 0057): the single seed and its aggregated cases. Neither table can be updated or
 * deleted, a second seed cannot be inserted, and cases cannot be added once the seed row exists.
 */
internal object OutcomeSeedSchema {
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
        CREATE TABLE seed_cases (
            context TEXT NOT NULL CHECK (context IN ('just_after_event', 'event_within_3h', 'quiet')),
            horizon_min INTEGER NOT NULL CHECK (horizon_min IN (30, 60, 90, 120)),
            delta_mg_dl INTEGER NOT NULL,
            cases INTEGER NOT NULL CHECK (cases > 0),
            PRIMARY KEY (context, horizon_min, delta_mg_dl)
        )
        """.trimIndent(),
        "CREATE TRIGGER seed_immutable_update BEFORE UPDATE ON seed BEGIN SELECT RAISE(ABORT, 'forecast_seed.immutable'); END",
        "CREATE TRIGGER seed_immutable_delete BEFORE DELETE ON seed BEGIN SELECT RAISE(ABORT, 'forecast_seed.immutable'); END",
        "CREATE TRIGGER seed_cases_immutable_update BEFORE UPDATE ON seed_cases " +
            "BEGIN SELECT RAISE(ABORT, 'forecast_seed.immutable'); END",
        "CREATE TRIGGER seed_cases_immutable_delete BEFORE DELETE ON seed_cases " +
            "BEGIN SELECT RAISE(ABORT, 'forecast_seed.immutable'); END",
        "CREATE TRIGGER seed_cases_only_before_seed BEFORE INSERT ON seed_cases WHEN EXISTS (SELECT 1 FROM seed) " +
            "BEGIN SELECT RAISE(ABORT, 'forecast_seed.already_seeded'); END",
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
 * Device adapter of the seed (ADR 0057). `synchronous=FULL`, one exclusive transaction for the whole seed. A file that
 * is not exactly v1, or holds an inconsistent row, is reported and left untouched. Nothing here reads the network.
 */
internal class SqliteOutcomeSeedStore(context: Context, name: String? = DATABASE_NAME) : ClosableOutcomeSeedStore {
    private class UnsupportedSchema : RuntimeException()

    init { OutcomeSeedGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, OutcomeSeedSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("forecast_seed.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            OutcomeSeedSchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!OutcomeSeedSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): SeedRead = try {
        stored(helper.readableDatabase)
    } catch (_: UnsupportedSchema) {
        SeedRead.Failed(OutcomeSeedCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        SeedRead.Failed(OutcomeSeedCodes.READ_FAILED)
    }

    override fun import(seed: OutcomeSeed, atEpochMs: Long): SeedImport = try {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            when (val current = stored(db)) {
                is SeedRead.Loaded -> SeedImport.Rejected(OutcomeSeedCodes.ALREADY_SEEDED)
                is SeedRead.Failed -> SeedImport.Rejected(current.code)
                SeedRead.None -> {
                    seed.buckets.forEach { bucket ->
                        db.insertOrThrow("seed_cases", null, ContentValues().apply {
                            put("context", bucket.context.code)
                            put("horizon_min", bucket.horizonMinutes)
                            put("delta_mg_dl", bucket.deltaMgDl)
                            put("cases", bucket.cases)
                        })
                    }
                    db.insertOrThrow("seed", null, ContentValues().apply {
                        put("id", 1)
                        put("origin", seed.origin)
                        put("source_id", seed.sourceId)
                        put("period_from_ms", seed.periodFromEpochMs)
                        put("period_to_ms", seed.periodToEpochMs)
                        put("imported_at_ms", atEpochMs)
                        put("status", OutcomeSeedCodes.STATUS)
                    })
                    db.setTransactionSuccessful()
                    SeedImport.Imported
                }
            }
        } finally {
            db.endTransaction()
        }
    } catch (_: UnsupportedSchema) {
        SeedImport.Rejected(OutcomeSeedCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        SeedImport.Rejected(OutcomeSeedCodes.WRITE_FAILED)
    }

    override fun close() = helper.close()

    private fun stored(db: SQLiteDatabase): SeedRead {
        val buckets = ArrayList<SeedBucket>()
        db.rawQuery("SELECT context, horizon_min, delta_mg_dl, cases FROM seed_cases ORDER BY context, horizon_min, delta_mg_dl",
            null).use {
            while (it.moveToNext()) {
                val context = OutcomeContext.fromCode(it.getString(0)) ?: return SeedRead.Failed(OutcomeSeedCodes.CORRUPT_ROW)
                buckets += SeedBucket(context, it.getInt(1), it.getInt(2), it.getInt(3))
            }
        }
        db.rawQuery("SELECT origin, source_id, period_from_ms, period_to_ms, imported_at_ms, status FROM seed", null).use {
            if (!it.moveToFirst()) {
                // Cases without their seed row never commit; finding them means the file is not ours.
                return if (buckets.isEmpty()) SeedRead.None else SeedRead.Failed(OutcomeSeedCodes.CORRUPT_ROW)
            }
            if (it.getString(5) != OutcomeSeedCodes.STATUS || buckets.isEmpty()) return SeedRead.Failed(OutcomeSeedCodes.CORRUPT_ROW)
            return try {
                SeedRead.Loaded(OutcomeSeed(it.getString(0), it.getString(1), it.getLong(2), it.getLong(3), buckets), it.getLong(4))
            } catch (_: IllegalArgumentException) {
                SeedRead.Failed(OutcomeSeedCodes.CORRUPT_ROW)
            }
        }
    }

    companion object {
        const val DATABASE_NAME = "forecast-seed.db"
    }
}

/** What happened to a seed file found waiting, for Diagnóstico. Null fields mean there was nothing to say. */
internal data class SeedIntake(val read: SeedRead, val fileCode: String? = null, val fileLine: Int? = null,
                               val importedNow: Boolean = false)

/**
 * The seed as the screens read it, and the single way a seed gets in (ADR 0057): a file named [OutcomeSeedFile.NAME]
 * placed in the app's own files directory, which only the owner of the phone can write to. It is imported once, when
 * nothing is seeded yet, and removed after it is stored; a rejected file stays where it is and its cause is shown.
 */
internal object OutcomeSeeds {
    fun intake(store: OutcomeSeedStore, pending: File?, nowEpochMs: Long): SeedIntake {
        val current = store.read()
        if (pending == null || !pending.isFile) return SeedIntake(current)
        if (current is SeedRead.Loaded) return SeedIntake(current, OutcomeSeedCodes.ALREADY_SEEDED)
        if (current is SeedRead.Failed) return SeedIntake(current)
        if (pending.length() > OutcomeSeedFile.MAX_CHARS) return SeedIntake(current, OutcomeSeedCodes.FILE_TOO_LARGE)
        val text = try {
            pending.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            return SeedIntake(current, OutcomeSeedCodes.FILE_UNREADABLE)
        }
        return when (val parsed = OutcomeSeedFile.parse(text)) {
            is SeedFileRead.Rejected -> SeedIntake(current, parsed.code, parsed.line)
            is SeedFileRead.Parsed -> when (val outcome = store.import(parsed.seed, nowEpochMs)) {
                is SeedImport.Rejected -> SeedIntake(store.read(), outcome.code)
                SeedImport.Imported -> {
                    pending.delete()
                    SeedIntake(store.read(), importedNow = true)
                }
            }
        }
    }

    /** Production read. During instrumentation neither the app's own store nor a waiting file is touched. */
    fun intake(context: Context, nowEpochMs: Long): SeedIntake {
        if (OutcomeSeedGuard.active) return SeedIntake(UnavailableOutcomeSeedStore.read())
        val app = context.applicationContext
        val pending = File(app.filesDir, OutcomeSeedFile.NAME)
        // Nothing seeded and nothing waiting: the database file is not created just to say so.
        if (!pending.isFile && !app.getDatabasePath(SqliteOutcomeSeedStore.DATABASE_NAME).exists()) return SeedIntake(SeedRead.None)
        return SqliteOutcomeSeedStore(app).use { intake(it, pending, nowEpochMs) }
    }
}
