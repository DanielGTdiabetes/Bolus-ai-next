package org.bolusai.next.basal

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalTrip
import org.bolusai.basal.BasalTripPlan
import org.bolusai.basal.BasalTripRules
import org.bolusai.basal.TripDirection
import org.bolusai.next.zone.AndroidZoneOffsets
import java.io.Closeable

/** What the store of the trip answers: the trip saved (null = none) or why it cannot be read. */
internal sealed interface BasalTripRead {
    data class Available(val trip: BasalTrip?) : BasalTripRead

    /** Unknown is never «no trip». */
    data class Failed(val code: String) : BasalTripRead
}

/** The trip of «Voy a viajar» (ADR 0124): one at a time, as every form only its current values (ADR 0034). */
internal interface BasalTripStore : Closeable {
    fun read(): BasalTripRead

    /** Stores [trip] in place of the one there was, or none; null when stored, else a stable code. */
    fun save(trip: BasalTrip?, atEpochMs: Long): String?
}

internal object BasalTripStoreCodes {
    const val READ_FAILED = "basal_trip.read_failed"
    const val WRITE_FAILED = "basal_trip.write_failed"
    const val CORRUPT_ROW = "basal_trip.corrupt_row"
    const val UNSUPPORTED_SCHEMA = "basal_trip.unsupported_schema"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "basal_trip.unavailable_in_instrumentation"
}

/** Barrier for instrumentation. Once activated no code in the process may open the app's own `basal-trip.db`. */
internal object BasalTripGuard {
    const val REAL_DATABASE_DENIED = "basal_trip.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteBasalTripStore.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** Store used when no synthetic one was injected during instrumentation: unknown, never «no trip». */
internal object UnavailableBasalTripStore : BasalTripStore {
    override fun read(): BasalTripRead = BasalTripRead.Failed(BasalTripStoreCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun save(trip: BasalTrip?, atEpochMs: Long) = BasalTripStoreCodes.UNAVAILABLE_IN_INSTRUMENTATION
    override fun close() = Unit
}

/** Schema of `basal-trip.db` v1 (ADR 0124), frozen. Only what the person typed: the doses are calculated each time. */
internal object BasalTripSchema {
    const val VERSION = 1

    val V1: List<String> = listOf(
        "CREATE TABLE basal_trip (id INTEGER PRIMARY KEY CHECK (id = 1), " +
            "saved_at_ms INTEGER NOT NULL CHECK (saved_at_ms >= 0), " +
            "home_zone TEXT NOT NULL CHECK (length(home_zone) BETWEEN 1 AND 64), " +
            "destination_zone TEXT NOT NULL CHECK (length(destination_zone) BETWEEN 1 AND 64), " +
            "departure_ms INTEGER NOT NULL, return_ms INTEGER, " +
            "usual_units TEXT NOT NULL CHECK (length(usual_units) BETWEEN 1 AND 10), " +
            "usual_minute INTEGER NOT NULL CHECK (usual_minute BETWEEN 0 AND 1439), " +
            "outbound_direction TEXT CHECK (outbound_direction IS NULL OR outbound_direction IN ('east', 'west')), " +
            "return_direction TEXT CHECK (return_direction IS NULL OR return_direction IN ('east', 'west')), " +
            "status TEXT NOT NULL CHECK (status = '${BasalTripRules.STATUS}'), " +
            "CHECK (home_zone != destination_zone), CHECK (return_ms IS NULL OR return_ms > departure_ms))",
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

/** Device store of the trip. A foreign or later file, or a row that is no trip, is reported and left untouched. */
internal class SqliteBasalTripStore(context: Context, name: String? = DATABASE_NAME) : BasalTripStore {
    private class UnsupportedSchema : RuntimeException()
    private class CorruptRow : RuntimeException()

    init { BasalTripGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, BasalTripSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("basal_trip.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            BasalTripSchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!BasalTripSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): BasalTripRead = try {
        helper.readableDatabase.rawQuery("SELECT home_zone, destination_zone, departure_ms, return_ms, usual_units, " +
            "usual_minute, outbound_direction, return_direction FROM basal_trip WHERE id = 1", null).use {
            fun direction(column: Int) = when (if (it.isNull(column)) null else it.getString(column)) {
                null -> null
                EAST -> TripDirection.EAST
                WEST -> TripDirection.WEST
                else -> throw CorruptRow()
            }
            BasalTripRead.Available(if (!it.moveToFirst()) null else BasalTrip(it.getString(0), it.getString(1), it.getLong(2),
                if (it.isNull(3)) null else it.getLong(3), it.getString(4), it.getInt(5), direction(6), direction(7)))
        }
    } catch (_: UnsupportedSchema) {
        BasalTripRead.Failed(BasalTripStoreCodes.UNSUPPORTED_SCHEMA)
    } catch (_: CorruptRow) {
        BasalTripRead.Failed(BasalTripStoreCodes.CORRUPT_ROW)
    } catch (_: RuntimeException) {
        BasalTripRead.Failed(BasalTripStoreCodes.READ_FAILED)
    }

    override fun save(trip: BasalTrip?, atEpochMs: Long): String? = try {
        val db = helper.writableDatabase
        if (trip == null) db.delete("basal_trip", null, null)
        else db.insertWithOnConflict("basal_trip", null, ContentValues().apply {
            put("id", 1)
            put("saved_at_ms", atEpochMs)
            put("home_zone", trip.homeZone)
            put("destination_zone", trip.destinationZone)
            put("departure_ms", trip.departureEpochMs)
            trip.returnEpochMs.let { if (it == null) putNull("return_ms") else put("return_ms", it) }
            put("usual_units", trip.usualUnitsText)
            put("usual_minute", trip.usualMinuteOfDay)
            put("outbound_direction", text(trip.outboundDirection))
            put("return_direction", text(trip.returnDirection))
            put("status", BasalTripRules.STATUS)
        }, SQLiteDatabase.CONFLICT_REPLACE).let { check(it >= 0) }
        // Read back: it is saved only when the file holds it now.
        if (read() == BasalTripRead.Available(trip)) null else BasalTripStoreCodes.WRITE_FAILED
    } catch (_: UnsupportedSchema) {
        BasalTripStoreCodes.UNSUPPORTED_SCHEMA
    } catch (_: RuntimeException) {
        BasalTripStoreCodes.WRITE_FAILED
    }

    private fun text(direction: TripDirection?) = when (direction) {
        null -> null
        TripDirection.EAST -> EAST
        TripDirection.WEST -> WEST
    }

    override fun close() = helper.close()

    companion object {
        const val DATABASE_NAME = "basal-trip.db"
        private const val EAST = "east"
        private const val WEST = "west"
    }
}

/** What the reminder and the time zone notice know of the trip at an instant. */
internal sealed interface BasalTripNow {
    data object None : BasalTripNow
    data class Active(val plan: BasalTripPlan.Ready) : BasalTripNow

    /** There is no plan to show: the trip [saved] cannot be calculated, or it cannot be known whether there is one. */
    data class Unknown(val code: String, val saved: Boolean) : BasalTripNow
}

/**
 * The trip saved, for whoever only shows it (ADR 0124): Basal, the text of the basal reminder and the time zone notice.
 * No calculation, no suggestion and no alarm reads it.
 */
internal object BasalTrips {
    /** Process-local test seam; production uses the app database. */
    @Volatile var storeFactory: ((Context) -> BasalTripStore)? = null

    fun store(context: Context): BasalTripStore = storeFactory?.invoke(context)
        ?: if (BasalTripGuard.active) UnavailableBasalTripStore else SqliteBasalTripStore(context)

    fun plan(trip: BasalTrip): BasalTripPlan = BasalTripRules.plan(trip, AndroidZoneOffsets::secondsAt)

    fun at(read: BasalTripRead, nowEpochMs: Long): BasalTripNow = when (read) {
        is BasalTripRead.Failed -> BasalTripNow.Unknown(read.code, false)
        is BasalTripRead.Available -> when (val plan = read.trip?.let(::plan)) {
            null -> BasalTripNow.None
            is BasalTripPlan.Refused -> BasalTripNow.Unknown(plan.code, true)
            is BasalTripPlan.Ready -> if (over(plan, nowEpochMs)) BasalTripNow.None else BasalTripNow.Active(plan)
        }
    }

    fun over(plan: BasalTripPlan.Ready, nowEpochMs: Long): Boolean =
        BasalTripRules.overAt(plan, AndroidZoneOffsets::secondsAt)?.let { nowEpochMs >= it } == true

    /** Never throws. */
    fun now(context: Context, nowEpochMs: Long): BasalTripNow = try {
        store(context.applicationContext).use { at(it.read(), nowEpochMs) }
    } catch (_: RuntimeException) {
        BasalTripNow.Unknown(BasalTripStoreCodes.READ_FAILED, false)
    }

    /** The text of the basal reminder with the trip that is saved, if any. The reminder keeps its own hours. */
    fun reminderText(context: Context, nowEpochMs: Long, basal: BasalLogRead): String =
        BasalTripNoticeText.reminder(now(context, nowEpochMs), nowEpochMs, basal, AndroidTripCities::name)
}
