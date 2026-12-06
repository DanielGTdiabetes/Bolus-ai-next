package org.bolusai.next.externalsync

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.externalsync.Delivery
import org.bolusai.externalsync.DeliveryKind
import org.bolusai.externalsync.DeliveryState
import org.bolusai.externalsync.ExternalSyncCodes
import org.bolusai.externalsync.GlucoseReading
import java.io.Closeable

/**
 * Barrier for instrumentation (ADR 0092). Once activated no code in the process may open the app's own
 * `external-sync.db`, read the stored address or secret, send a note to the Dexcom app or open a connection to
 * Nightscout. Production never activates it; it can only be switched on.
 */
internal object ExternalSyncGuard {
    const val REAL_DATABASE_DENIED = "external_sync.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteExternalSyncStore.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** The last glucose pass to Nightscout as Diagnóstico shows it: when, how it ended, how many wait and since when. */
internal data class GlucosePassRecord(val atEpochMs: Long, val code: String?, val pending: Int, val oldestPendingEpochMs: Long?)

/** Everything the outbox keeps, read at once. */
internal data class ExternalSyncSnapshot(
    val deliveries: Map<String, Delivery>,
    /** Measurement instants of the readings Nightscout confirmed (2xx, or already held). */
    val uploaded: Set<Long>,
    val glucose: GlucosePassRecord?,
)

internal sealed interface ExternalSyncRead {
    data class Available(val snapshot: ExternalSyncSnapshot) : ExternalSyncRead
    data class Failed(val code: String) : ExternalSyncRead
}

/**
 * The outbox of the external writes (ADR 0092): one row per delivery, keyed by its idempotency key, and the readings
 * Nightscout confirmed. A delivery is never deleted: its state says what happened. Not clinical history: the entries
 * stay in their own logs; this records only what was sent where.
 */
internal interface ExternalSyncStore : Closeable {
    fun read(): ExternalSyncRead

    /** Writes every delivery in one transaction (insert or replace by key). Null when stored, else a stable code. */
    fun put(deliveries: Collection<Delivery>): String?

    /** Records readings as uploaded and forgets those measured before [forgetBeforeEpochMs]. Null when stored. */
    fun uploaded(readings: Collection<GlucoseReading>, atEpochMs: Long, forgetBeforeEpochMs: Long): String?

    fun glucosePass(record: GlucosePassRecord): String?
}

/** Store used when no synthetic one was injected during instrumentation: unknown, never «nothing sent». */
internal object UnavailableExternalSyncStore : ExternalSyncStore {
    override fun read(): ExternalSyncRead = ExternalSyncRead.Failed(ExternalSyncCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun put(deliveries: Collection<Delivery>) = ExternalSyncCodes.UNAVAILABLE_IN_INSTRUMENTATION
    override fun uploaded(readings: Collection<GlucoseReading>, atEpochMs: Long, forgetBeforeEpochMs: Long) =
        ExternalSyncCodes.UNAVAILABLE_IN_INSTRUMENTATION
    override fun glucosePass(record: GlucosePassRecord) = ExternalSyncCodes.UNAVAILABLE_IN_INSTRUMENTATION
    override fun close() = Unit
}

/**
 * The instants a row is stored with. The schema requires `updated_at_ms >= created_at_ms`; a wall clock that steps back
 * (a manual change, a network time correction) must not make every later write of that delivery fail, so the stored
 * update instant is never earlier than the creation one (review M5). It is a record of when, never a clinical instant.
 */
internal object ExternalSyncRows {
    fun updatedAt(delivery: Delivery): Long = maxOf(delivery.updatedAtEpochMs, delivery.createdAtEpochMs)
}

/** Schema text of `external-sync.db` v1 (ADR 0092), frozen: SQLite keeps it in `sqlite_master.sql`. */
internal object ExternalSyncSchema {
    const val VERSION = 1

    val V1: List<String> = listOf(
        "CREATE TABLE deliveries (delivery_key TEXT PRIMARY KEY CHECK (length(delivery_key) BETWEEN 1 AND 200), " +
            "kind TEXT NOT NULL CHECK (kind IN ('rapid', 'basal', 'carbs', 'treatment')), " +
            "source_event_id TEXT NOT NULL CHECK (length(source_event_id) BETWEEN 1 AND 128), " +
            "occurred_at_ms INTEGER NOT NULL, " +
            "state TEXT NOT NULL CHECK (state IN ('pending', 'waiting', 'sending', 'sent', 'retry', 'attention', 'expired', " +
            "'cancelled', 'withdrawing', 'withdrawn')), " +
            "code TEXT, detail TEXT, payload TEXT, sent_payload TEXT, remote_id TEXT, " +
            "attempts INTEGER NOT NULL CHECK (attempts >= 0), next_attempt_at_ms INTEGER, " +
            "manual INTEGER NOT NULL CHECK (manual IN (0, 1)), " +
            "created_at_ms INTEGER NOT NULL CHECK (created_at_ms >= 0), " +
            "updated_at_ms INTEGER NOT NULL CHECK (updated_at_ms >= created_at_ms))",
        "CREATE TABLE glucose_uploads (measured_at_ms INTEGER PRIMARY KEY, mg_dl INTEGER NOT NULL CHECK (mg_dl BETWEEN 1 AND 400), " +
            "uploaded_at_ms INTEGER NOT NULL CHECK (uploaded_at_ms >= 0))",
        "CREATE TABLE glucose_pass (id INTEGER PRIMARY KEY CHECK (id = 1), at_ms INTEGER NOT NULL CHECK (at_ms >= 0), " +
            "code TEXT, pending INTEGER NOT NULL CHECK (pending >= 0), oldest_pending_ms INTEGER)",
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

/** Device store of the outbox. A foreign or later file is reported and left untouched. */
internal class SqliteExternalSyncStore(context: Context, name: String? = DATABASE_NAME) : ExternalSyncStore {
    private class UnsupportedSchema : RuntimeException()

    init { ExternalSyncGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, ExternalSyncSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("external_sync.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            ExternalSyncSchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!ExternalSyncSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): ExternalSyncRead = try {
        val db = helper.readableDatabase
        val deliveries = LinkedHashMap<String, Delivery>()
        db.rawQuery("SELECT delivery_key, kind, source_event_id, occurred_at_ms, state, code, detail, payload, sent_payload, " +
            "remote_id, attempts, next_attempt_at_ms, manual, created_at_ms, updated_at_ms FROM deliveries ORDER BY delivery_key",
            null).use { while (it.moveToNext()) deliveries[it.getString(0)] = delivery(it) }
        val uploaded = HashSet<Long>()
        db.rawQuery("SELECT measured_at_ms FROM glucose_uploads", null).use { while (it.moveToNext()) uploaded += it.getLong(0) }
        val pass = db.rawQuery("SELECT at_ms, code, pending, oldest_pending_ms FROM glucose_pass WHERE id = 1", null).use {
            if (!it.moveToFirst()) null
            else GlucosePassRecord(it.getLong(0), it.text(1), it.getInt(2), if (it.isNull(3)) null else it.getLong(3))
        }
        ExternalSyncRead.Available(ExternalSyncSnapshot(deliveries, uploaded, pass))
    } catch (_: UnsupportedSchema) {
        ExternalSyncRead.Failed(ExternalSyncCodes.STORE_UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        ExternalSyncRead.Failed(ExternalSyncCodes.STORE_READ_FAILED)
    }

    private fun Cursor.text(index: Int): String? = if (isNull(index)) null else getString(index)

    private fun delivery(row: Cursor): Delivery = Delivery(
        key = row.getString(0),
        kind = DeliveryKind.fromCode(row.getString(1)) ?: throw UnsupportedSchema(),
        sourceEventId = row.getString(2),
        occurredAtEpochMs = row.getLong(3),
        state = DeliveryState.fromCode(row.getString(4)) ?: throw UnsupportedSchema(),
        code = row.text(5),
        detail = row.text(6),
        payload = row.text(7),
        sentPayload = row.text(8),
        remoteId = row.text(9),
        attempts = row.getInt(10),
        nextAttemptAtEpochMs = if (row.isNull(11)) null else row.getLong(11),
        manual = row.getInt(12) == 1,
        createdAtEpochMs = row.getLong(13),
        updatedAtEpochMs = row.getLong(14),
    )

    override fun put(deliveries: Collection<Delivery>): String? = if (deliveries.isEmpty()) null else write {
        deliveries.forEach { delivery ->
            insertOrThrow(delivery)
        }
        null
    }

    private fun SQLiteDatabase.insertOrThrow(delivery: Delivery) {
        val row = ContentValues().apply {
            put("delivery_key", delivery.key)
            put("kind", delivery.kind.code)
            put("source_event_id", delivery.sourceEventId)
            put("occurred_at_ms", delivery.occurredAtEpochMs)
            put("state", delivery.state.code)
            put("code", delivery.code)
            put("detail", delivery.detail)
            put("payload", delivery.payload)
            put("sent_payload", delivery.sentPayload)
            put("remote_id", delivery.remoteId)
            put("attempts", delivery.attempts)
            put("next_attempt_at_ms", delivery.nextAttemptAtEpochMs)
            put("manual", if (delivery.manual) 1 else 0)
            put("created_at_ms", delivery.createdAtEpochMs)
            put("updated_at_ms", ExternalSyncRows.updatedAt(delivery))
        }
        // A refused row (a check) throws, so the whole transaction is rolled back and nothing half-written remains.
        insertWithOnConflict("deliveries", null, row, SQLiteDatabase.CONFLICT_REPLACE).also {
            if (it < 0) throw IllegalStateException(ExternalSyncCodes.STORE_WRITE_FAILED)
        }
    }

    override fun uploaded(readings: Collection<GlucoseReading>, atEpochMs: Long, forgetBeforeEpochMs: Long): String? = write {
        readings.forEach { reading ->
            val stored = insertWithOnConflict("glucose_uploads", null, ContentValues().apply {
                put("measured_at_ms", reading.measuredAtEpochMs)
                put("mg_dl", reading.mgDl)
                put("uploaded_at_ms", atEpochMs)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            if (stored < 0) throw IllegalStateException(ExternalSyncCodes.STORE_WRITE_FAILED)
        }
        delete("glucose_uploads", "measured_at_ms < ?", arrayOf(forgetBeforeEpochMs.toString()))
        null
    }

    override fun glucosePass(record: GlucosePassRecord): String? = write {
        val stored = insertWithOnConflict("glucose_pass", null, ContentValues().apply {
            put("id", 1)
            put("at_ms", record.atEpochMs)
            put("code", record.code)
            put("pending", record.pending)
            put("oldest_pending_ms", record.oldestPendingEpochMs)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        if (stored < 0) ExternalSyncCodes.STORE_WRITE_FAILED else null
    }

    private fun write(block: SQLiteDatabase.() -> String?): String? = try {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val outcome = db.block()
            if (outcome == null) db.setTransactionSuccessful()
            outcome
        } finally {
            db.endTransaction()
        }
    } catch (_: UnsupportedSchema) {
        ExternalSyncCodes.STORE_UNSUPPORTED_SCHEMA
    } catch (_: RuntimeException) {
        ExternalSyncCodes.STORE_WRITE_FAILED
    }

    override fun close() = helper.close()

    companion object {
        const val DATABASE_NAME = "external-sync.db"
    }
}
