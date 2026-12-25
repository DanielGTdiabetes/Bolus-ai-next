package org.bolusai.next.zone

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import org.bolusai.basal.BasalNightZones
import org.bolusai.basal.PhoneZoneStay
import java.io.Closeable

/**
 * Barrier for instrumentation (ADR 0123). Once activated no code in the process may open the app's own
 * `phone-zones.db`. Production never activates it.
 */
internal object PhoneZoneGuard {
    const val REAL_DATABASE_DENIED = "phone_zones.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqlitePhoneZoneStore.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** The zones the phone has been in, in order, or why they are not known. Unknown is never «no change». */
internal sealed interface PhoneZoneRead {
    data class Available(val stays: List<PhoneZoneStay>) : PhoneZoneRead
    data class Failed(val code: String) : PhoneZoneRead
}

internal object PhoneZoneCodes {
    const val PREFIX = "phone_zones."
    const val READ_FAILED = "phone_zones.read_failed"
    const val WRITE_FAILED = "phone_zones.write_failed"
    const val CORRUPT_ROW = "phone_zones.corrupt_row"
    const val UNSUPPORTED_SCHEMA = "phone_zones.unsupported_schema"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "phone_zones.unavailable_in_instrumentation"
}

/** The record of the zones of the phone (ADR 0123). Zone identifiers and the instants of the checks, nothing else. */
internal interface PhoneZoneStore : Closeable {
    fun read(): PhoneZoneRead

    /** Notes that the phone is in [zoneId] at [atEpochMs]; null when stored, else a stable code. */
    fun observe(zoneId: String, atEpochMs: Long): String?
}

/** Store used when no synthetic one was injected during instrumentation: unknown, never «no change». */
internal object UnavailablePhoneZoneStore : PhoneZoneStore {
    override fun read(): PhoneZoneRead = PhoneZoneRead.Failed(PhoneZoneCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun observe(zoneId: String, atEpochMs: Long) = PhoneZoneCodes.UNAVAILABLE_IN_INSTRUMENTATION
    override fun close() = Unit
}

/**
 * Schema of `phone-zones.db` v1 (ADR 0123), frozen. `zone_stays` is append-only by triggers: one row per change seen.
 * `zone_last_check` is the instant of the latest check, one row that only moves forward; a change copies it, so what
 * was observed never depends on it afterwards.
 */
internal object PhoneZoneSchema {
    const val VERSION = 1

    val V1: List<String> = listOf(
        "CREATE TABLE zone_stays (seq INTEGER PRIMARY KEY, zone_id TEXT NOT NULL CHECK (length(zone_id) BETWEEN 1 AND 64), " +
            "first_seen_ms INTEGER NOT NULL CHECK (first_seen_ms >= 0), " +
            "previous_last_seen_ms INTEGER CHECK (previous_last_seen_ms IS NULL OR previous_last_seen_ms >= 0), " +
            "CHECK ((seq = 1) = (previous_last_seen_ms IS NULL)))",
        "CREATE TABLE zone_last_check (id INTEGER PRIMARY KEY CHECK (id = 1), at_ms INTEGER NOT NULL CHECK (at_ms >= 0))",
        "CREATE TRIGGER zone_stays_immutable_update BEFORE UPDATE ON zone_stays " +
            "BEGIN SELECT RAISE(ABORT, 'phone_zones.append_only'); END",
        "CREATE TRIGGER zone_stays_immutable_delete BEFORE DELETE ON zone_stays " +
            "BEGIN SELECT RAISE(ABORT, 'phone_zones.append_only'); END",
        "CREATE TRIGGER zone_last_check_forward BEFORE UPDATE ON zone_last_check WHEN NEW.at_ms < OLD.at_ms " +
            "BEGIN SELECT RAISE(ABORT, 'phone_zones.last_check_backwards'); END",
        "CREATE TRIGGER zone_last_check_kept BEFORE DELETE ON zone_last_check " +
            "BEGIN SELECT RAISE(ABORT, 'phone_zones.last_check_kept'); END",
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

/** Device store of the zones. A foreign or later file, or an inconsistent row, is reported and left untouched. */
internal class SqlitePhoneZoneStore(context: Context, name: String? = DATABASE_NAME) : PhoneZoneStore {
    private class UnsupportedSchema : RuntimeException()
    private class CorruptRow : RuntimeException()

    init { PhoneZoneGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, PhoneZoneSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("phone_zones.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            PhoneZoneSchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!PhoneZoneSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): PhoneZoneRead = try {
        val db = helper.readableDatabase
        val stays = stays(db)
        if (stays.isEmpty() != (lastCheck(db) == null)) throw CorruptRow()
        PhoneZoneRead.Available(stays)
    } catch (_: UnsupportedSchema) {
        PhoneZoneRead.Failed(PhoneZoneCodes.UNSUPPORTED_SCHEMA)
    } catch (_: CorruptRow) {
        PhoneZoneRead.Failed(PhoneZoneCodes.CORRUPT_ROW)
    } catch (_: RuntimeException) {
        PhoneZoneRead.Failed(PhoneZoneCodes.READ_FAILED)
    }

    override fun observe(zoneId: String, atEpochMs: Long): String? = try {
        helper.writableDatabase.transaction {
            val last = stays(this).lastOrNull()
            val checked = lastCheck(this)
            if ((last == null) != (checked == null)) throw CorruptRow()
            BasalNightZones.observed(last, checked, zoneId, atEpochMs)?.let { stay ->
                insertOrThrow("zone_stays", null, ContentValues().apply {
                    put("zone_id", stay.zoneId)
                    put("first_seen_ms", stay.firstSeenEpochMs)
                    if (stay.previousLastSeenEpochMs == null) putNull("previous_last_seen_ms")
                    else put("previous_last_seen_ms", stay.previousLastSeenEpochMs)
                })
            }
            val row = ContentValues().apply { put("at_ms", atEpochMs) }
            if (checked == null) insertOrThrow("zone_last_check", null, row.apply { put("id", 1) })
            else if (atEpochMs > checked) update("zone_last_check", row, "id = 1", null)
        }
        null
    } catch (_: UnsupportedSchema) {
        PhoneZoneCodes.UNSUPPORTED_SCHEMA
    } catch (_: CorruptRow) {
        PhoneZoneCodes.CORRUPT_ROW
    } catch (_: RuntimeException) {
        PhoneZoneCodes.WRITE_FAILED
    }

    private fun stays(db: SQLiteDatabase): List<PhoneZoneStay> {
        val stays = mutableListOf<PhoneZoneStay>()
        db.rawQuery("SELECT seq, zone_id, first_seen_ms, previous_last_seen_ms FROM zone_stays ORDER BY seq", null).use {
            while (it.moveToNext()) {
                // Consecutive from 1: a missing row would be a stay nobody could see.
                if (it.getLong(0) != stays.size + 1L) throw CorruptRow()
                stays += PhoneZoneStay(it.getString(1), it.getLong(2), if (it.isNull(3)) null else it.getLong(3))
            }
        }
        return stays
    }

    private fun lastCheck(db: SQLiteDatabase): Long? =
        db.rawQuery("SELECT at_ms FROM zone_last_check WHERE id = 1", null).use { if (it.moveToFirst()) it.getLong(0) else null }

    override fun close() = helper.close()

    companion object {
        const val DATABASE_NAME = "phone-zones.db"
    }
}

/**
 * The zones of the phone for the functions that read past nights (ADR 0123). Whoever needs them calls [observe], which
 * first notes the zone of now and then reads: no evaluation can run before the change it depends on is noted.
 */
internal object PhoneZones {
    /** Process-local test seam; production uses the app database. */
    @Volatile var storeFactory: ((Context) -> PhoneZoneStore)? = null

    fun store(context: Context): PhoneZoneStore = storeFactory?.invoke(context)
        ?: if (PhoneZoneGuard.active) UnavailablePhoneZoneStore else SqlitePhoneZoneStore(context)

    /** Never throws. One at a time: the worker of the notice and the screen share the file. */
    @Synchronized fun observe(context: Context, atEpochMs: Long, zoneId: String): PhoneZoneRead = try {
        store(context.applicationContext).use { observe(it, atEpochMs, zoneId) }
    } catch (_: RuntimeException) {
        PhoneZoneRead.Failed(PhoneZoneCodes.READ_FAILED)
    }

    /**
     * A check that could not be noted still reads what there is: the rule compares it with the zone of now. A record
     * that could not even be started is unknown, because later changes would go unseen.
     */
    fun observe(store: PhoneZoneStore, atEpochMs: Long, zoneId: String): PhoneZoneRead {
        val failed = store.observe(zoneId, atEpochMs)
        val read = store.read()
        return if (read is PhoneZoneRead.Available && read.stays.isEmpty())
            PhoneZoneRead.Failed(failed ?: PhoneZoneCodes.READ_FAILED) else read
    }
}
