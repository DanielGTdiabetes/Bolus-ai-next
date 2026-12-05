package org.bolusai.next.suggestions

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import java.io.Closeable

/** Where a suggestion comes from (ADR 0073): «Comprobar ISF», or the Autosens advisor of ADR 0071 and ADR 0074. */
internal enum class IsfSuggestionSource(val code: String) { ISF_CHECK("isf_check"), AUTOSENS_ADVISOR("autosens_advisor") }

internal enum class IsfSuggestionStatus(val code: String) { PENDING("pending"), ACCEPTED("accepted"), REJECTED("rejected") }

internal enum class IsfSuggestionDirection(val code: String) { INCREASE("increase"), DECREASE("decrease") }

/**
 * Legacy's `evidence` of an ISF suggestion. [changeRatio], [confidence], [medianObserved] and [daysAnalyzed] come from
 * «Comprobar ISF»; [autosensRatio] from the Autosens advisor. What a source does not give is null, never a value.
 */
internal data class IsfSuggestionEvidence(
    val source: IsfSuggestionSource,
    val oldIsf: Double,
    val newIsf: Double,
    val changeRatio: Double? = null,
    val confidence: String? = null,
    val medianObserved: Double? = null,
    val daysAnalyzed: Int? = null,
    val autosensRatio: Double? = null,
) {
    init {
        require(oldIsf.isFinite() && oldIsf > 0 && newIsf.isFinite() && newIsf > 0 && oldIsf != newIsf) {
            IsfSuggestionCodes.INVALID
        }
        require(listOfNotNull(changeRatio, medianObserved, autosensRatio).all { it.isFinite() }) { IsfSuggestionCodes.INVALID }
        require(daysAnalyzed == null || daysAnalyzed > 0) { IsfSuggestionCodes.INVALID }
    }
}

/**
 * One ISF suggestion (ADR 0073), Legacy's `ParameterSuggestion` with `parameter = "isf"`: the stretch of the day it is
 * for, in local minutes `[fromMinute, toMinute)` of the profile's zone, why, the evidence and what the user decided.
 * An accepted one keeps the value written and the settings version that write produced; nothing is ever applied
 * without the user's explicit action.
 */
internal data class IsfSuggestion(
    val id: String,
    val createdAtEpochMs: Long,
    val bucketKey: String,
    val fromMinute: Int,
    val toMinute: Int,
    val direction: IsfSuggestionDirection,
    val reason: String,
    val evidence: IsfSuggestionEvidence,
    val ruleSetId: String,
    val status: IsfSuggestionStatus = IsfSuggestionStatus.PENDING,
    val resolvedAtEpochMs: Long? = null,
    val appliedIsf: Double? = null,
    val appliedProfileVersion: Long? = null,
) {
    val parameter: String get() = PARAMETER

    init {
        require(id.isNotBlank() && bucketKey.isNotBlank() && reason.isNotBlank() && ruleSetId.isNotBlank()) {
            IsfSuggestionCodes.INVALID
        }
        require(fromMinute in 0 until MINUTES_PER_DAY && toMinute in 1..MINUTES_PER_DAY && fromMinute < toMinute) {
            IsfSuggestionCodes.INVALID
        }
        require(direction == if (evidence.newIsf > evidence.oldIsf) IsfSuggestionDirection.INCREASE
            else IsfSuggestionDirection.DECREASE) { IsfSuggestionCodes.INVALID }
        require((status == IsfSuggestionStatus.PENDING) == (resolvedAtEpochMs == null)) { IsfSuggestionCodes.INVALID }
        require((status == IsfSuggestionStatus.ACCEPTED) == (appliedIsf != null) &&
            (status == IsfSuggestionStatus.ACCEPTED) == (appliedProfileVersion != null)) { IsfSuggestionCodes.INVALID }
        require(appliedIsf == null || appliedIsf == evidence.newIsf) { IsfSuggestionCodes.INVALID }
        require(appliedProfileVersion == null || appliedProfileVersion > 0) { IsfSuggestionCodes.INVALID }
    }

    fun overlaps(from: Int, to: Int): Boolean = fromMinute < to && from < toMinute

    companion object {
        const val PARAMETER = "isf"
        const val MINUTES_PER_DAY = 1440
    }
}

internal object IsfSuggestionCodes {
    const val INVALID = "isf_suggestions.invalid"
    const val READ_FAILED = "isf_suggestions.read_failed"
    const val WRITE_FAILED = "isf_suggestions.write_failed"
    const val UNSUPPORTED_SCHEMA = "isf_suggestions.unsupported_schema"
    const val CORRUPT_ROW = "isf_suggestions.corrupt_row"
    const val ID_CONFLICT = "isf_suggestions.id_conflict"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "isf_suggestions.unavailable_in_instrumentation"
}

internal sealed interface IsfSuggestionRead {
    /** Every suggestion, newest first. */
    data class Available(val suggestions: List<IsfSuggestion>) : IsfSuggestionRead {
        val pending: List<IsfSuggestion> get() = suggestions.filter { it.status == IsfSuggestionStatus.PENDING }
        val resolved: List<IsfSuggestion> get() = suggestions.filter { it.status != IsfSuggestionStatus.PENDING }
    }

    /** The store could not be read. Unknown suggestions are never «no suggestion». */
    data class Failed(val code: String) : IsfSuggestionRead
}

internal sealed interface IsfSuggestionInsert {
    data class Inserted(val suggestion: IsfSuggestion) : IsfSuggestionInsert

    /** The same suggestion was stored before under this id: nothing is written again. */
    data class AlreadyStored(val suggestion: IsfSuggestion) : IsfSuggestionInsert

    /** Legacy's one pending suggestion per stretch: [existing] is pending for an overlapping range. Nothing written. */
    data class PendingExists(val existing: IsfSuggestion) : IsfSuggestionInsert
    data class Failed(val code: String) : IsfSuggestionInsert
}

internal sealed interface IsfSuggestionResolve {
    data class Resolved(val suggestion: IsfSuggestion) : IsfSuggestionResolve

    /** Already accepted or discarded: it stays as it was decided. */
    data class NotPending(val suggestion: IsfSuggestion) : IsfSuggestionResolve
    data object NotFound : IsfSuggestionResolve
    data class Failed(val code: String) : IsfSuggestionResolve
}

/**
 * Storage port of the ISF suggestions. Both implementations decide with [IsfSuggestionPolicy] on what they hold, inside
 * one exclusive transaction for SQLite: an id is stored once, at most one suggestion is pending for any overlapping
 * stretch, and a decided one is final.
 */
internal interface IsfSuggestionStore : Closeable {
    fun read(): IsfSuggestionRead
    fun insert(suggestion: IsfSuggestion): IsfSuggestionInsert

    /**
     * Marks the pending suggestion [id] [status] at [atEpochMs]; an accepted one with the value written and the settings
     * version that write produced.
     */
    fun resolve(id: String, status: IsfSuggestionStatus, atEpochMs: Long, appliedIsf: Double?,
                appliedProfileVersion: Long?): IsfSuggestionResolve
}

/** The decisions both stores take, on the suggestions they hold. Pure. */
internal object IsfSuggestionPolicy {
    sealed interface InsertDecision {
        data object Insert : InsertDecision
        data class Answer(val result: IsfSuggestionInsert) : InsertDecision
    }

    fun insert(held: List<IsfSuggestion>, suggestion: IsfSuggestion): InsertDecision {
        if (suggestion.status != IsfSuggestionStatus.PENDING) {
            return InsertDecision.Answer(IsfSuggestionInsert.Failed(IsfSuggestionCodes.INVALID))
        }
        held.firstOrNull { it.id == suggestion.id }?.let { same ->
            return InsertDecision.Answer(if (same.copy(status = IsfSuggestionStatus.PENDING, resolvedAtEpochMs = null,
                    appliedIsf = null, appliedProfileVersion = null) == suggestion) IsfSuggestionInsert.AlreadyStored(same)
                else IsfSuggestionInsert.Failed(IsfSuggestionCodes.ID_CONFLICT))
        }
        held.firstOrNull { it.status == IsfSuggestionStatus.PENDING && it.overlaps(suggestion.fromMinute, suggestion.toMinute) }
            ?.let { return InsertDecision.Answer(IsfSuggestionInsert.PendingExists(it)) }
        return InsertDecision.Insert
    }

    sealed interface ResolveDecision {
        data class Write(val resolved: IsfSuggestion) : ResolveDecision
        data class Answer(val result: IsfSuggestionResolve) : ResolveDecision
    }

    fun resolve(held: List<IsfSuggestion>, id: String, status: IsfSuggestionStatus, atEpochMs: Long, appliedIsf: Double?,
                appliedProfileVersion: Long?): ResolveDecision {
        val current = held.firstOrNull { it.id == id } ?: return ResolveDecision.Answer(IsfSuggestionResolve.NotFound)
        if (current.status != IsfSuggestionStatus.PENDING) {
            return ResolveDecision.Answer(IsfSuggestionResolve.NotPending(current))
        }
        return try {
            ResolveDecision.Write(current.copy(status = status, resolvedAtEpochMs = atEpochMs, appliedIsf = appliedIsf,
                appliedProfileVersion = appliedProfileVersion).also {
                require(it.status != IsfSuggestionStatus.PENDING) { IsfSuggestionCodes.INVALID }
            })
        } catch (_: IllegalArgumentException) {
            ResolveDecision.Answer(IsfSuggestionResolve.Failed(IsfSuggestionCodes.INVALID))
        }
    }
}

/** Suggestions of this process only: JVM tests, and instrumentation without a synthetic store. */
internal class InMemoryIsfSuggestionStore(initial: List<IsfSuggestion> = emptyList()) : IsfSuggestionStore {
    private val held = initial.toMutableList()
    /** Test seam: when set, every operation fails with this code, as an unreadable file would. */
    @Volatile var failure: String? = null

    @Synchronized override fun read(): IsfSuggestionRead = failure?.let { IsfSuggestionRead.Failed(it) }
        // Newest first; on equal instants the one stored later first, as the SQLite store orders by rowid.
        ?: IsfSuggestionRead.Available(held.withIndex()
            .sortedWith(compareByDescending<IndexedValue<IsfSuggestion>> { it.value.createdAtEpochMs }.thenByDescending { it.index })
            .map { it.value })

    @Synchronized override fun insert(suggestion: IsfSuggestion): IsfSuggestionInsert {
        failure?.let { return IsfSuggestionInsert.Failed(it) }
        return when (val decision = IsfSuggestionPolicy.insert(held, suggestion)) {
            is IsfSuggestionPolicy.InsertDecision.Answer -> decision.result
            IsfSuggestionPolicy.InsertDecision.Insert -> { held += suggestion; IsfSuggestionInsert.Inserted(suggestion) }
        }
    }

    @Synchronized override fun resolve(id: String, status: IsfSuggestionStatus, atEpochMs: Long, appliedIsf: Double?,
                                       appliedProfileVersion: Long?): IsfSuggestionResolve {
        failure?.let { return IsfSuggestionResolve.Failed(it) }
        return when (val decision = IsfSuggestionPolicy.resolve(held, id, status, atEpochMs, appliedIsf, appliedProfileVersion)) {
            is IsfSuggestionPolicy.ResolveDecision.Answer -> decision.result
            is IsfSuggestionPolicy.ResolveDecision.Write -> {
                held[held.indexOfFirst { it.id == id }] = decision.resolved
                IsfSuggestionResolve.Resolved(decision.resolved)
            }
        }
    }

    override fun close() = Unit
}

/**
 * Barrier for instrumentation, like the other storage guards. Once activated by the test runner no code in the process
 * may open the app's own `isf-suggestions.db`, show a suggestion notice or act on one. Production never activates it.
 */
internal object IsfSuggestionGuard {
    const val REAL_DATABASE_DENIED = "isf_suggestions.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteIsfSuggestionStore.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** Store used when no synthetic one was injected during instrumentation: unknown, never empty. */
internal object UnavailableIsfSuggestionStore : IsfSuggestionStore {
    override fun read(): IsfSuggestionRead = IsfSuggestionRead.Failed(IsfSuggestionCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun insert(suggestion: IsfSuggestion) = IsfSuggestionInsert.Failed(IsfSuggestionCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun resolve(id: String, status: IsfSuggestionStatus, atEpochMs: Long, appliedIsf: Double?,
                         appliedProfileVersion: Long?) =
        IsfSuggestionResolve.Failed(IsfSuggestionCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun close() = Unit
}

/** Schema text of `isf-suggestions.db` v1 (ADR 0073), frozen: SQLite keeps it in `sqlite_master.sql`. */
internal object IsfSuggestionSchema {
    const val VERSION = 1
    private const val DECIDED = "OLD.status != 'pending' OR NEW.status = 'pending' OR NEW.id IS NOT OLD.id OR " +
        "NEW.created_at_ms IS NOT OLD.created_at_ms OR NEW.bucket_key IS NOT OLD.bucket_key OR " +
        "NEW.from_minute IS NOT OLD.from_minute OR NEW.to_minute IS NOT OLD.to_minute OR " +
        "NEW.parameter IS NOT OLD.parameter OR NEW.direction IS NOT OLD.direction OR NEW.reason IS NOT OLD.reason OR " +
        "NEW.source IS NOT OLD.source OR NEW.old_isf IS NOT OLD.old_isf OR NEW.new_isf IS NOT OLD.new_isf OR " +
        "NEW.change_ratio IS NOT OLD.change_ratio OR NEW.confidence IS NOT OLD.confidence OR " +
        "NEW.median_observed IS NOT OLD.median_observed OR NEW.days_analyzed IS NOT OLD.days_analyzed OR " +
        "NEW.autosens_ratio IS NOT OLD.autosens_ratio OR NEW.rule_set IS NOT OLD.rule_set"

    val V1: List<String> = listOf(
        """
        CREATE TABLE isf_suggestions (
            id TEXT PRIMARY KEY CHECK (length(id) > 0),
            created_at_ms INTEGER NOT NULL,
            bucket_key TEXT NOT NULL CHECK (length(bucket_key) > 0),
            from_minute INTEGER NOT NULL CHECK (from_minute BETWEEN 0 AND 1439),
            to_minute INTEGER NOT NULL CHECK (to_minute BETWEEN 1 AND 1440),
            parameter TEXT NOT NULL CHECK (parameter = 'isf'),
            direction TEXT NOT NULL CHECK (direction IN ('increase', 'decrease')),
            reason TEXT NOT NULL CHECK (length(reason) > 0),
            source TEXT NOT NULL CHECK (source IN ('isf_check', 'autosens_advisor')),
            old_isf REAL NOT NULL CHECK (old_isf > 0),
            new_isf REAL NOT NULL CHECK (new_isf > 0),
            change_ratio REAL,
            confidence TEXT,
            median_observed REAL,
            days_analyzed INTEGER,
            autosens_ratio REAL,
            status TEXT NOT NULL CHECK (status IN ('pending', 'accepted', 'rejected')),
            resolved_at_ms INTEGER,
            applied_isf REAL,
            applied_profile_version INTEGER,
            rule_set TEXT NOT NULL CHECK (length(rule_set) > 0),
            CHECK (from_minute < to_minute),
            CHECK ((status = 'pending') = (resolved_at_ms IS NULL)),
            CHECK ((status = 'accepted') = (applied_isf IS NOT NULL)),
            CHECK ((status = 'accepted') = (applied_profile_version IS NOT NULL))
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX isf_suggestions_one_pending ON isf_suggestions (parameter, from_minute, to_minute) " +
            "WHERE status = 'pending'",
        "CREATE TRIGGER isf_suggestions_decided_once BEFORE UPDATE ON isf_suggestions WHEN $DECIDED " +
            "BEGIN SELECT RAISE(ABORT, 'isf_suggestions.decided_once'); END",
        "CREATE TRIGGER isf_suggestions_kept BEFORE DELETE ON isf_suggestions " +
            "BEGIN SELECT RAISE(ABORT, 'isf_suggestions.kept'); END",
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
 * Device store of the ISF suggestions (`isf-suggestions.db` v1, ADR 0073), Legacy's `parameter_suggestion` table for
 * `parameter = "isf"`. Own file; `synchronous=FULL`; every decision inside one exclusive transaction. A row is written
 * once and changes once, from pending to accepted or discarded (a trigger refuses anything else) and is never deleted.
 * A foreign or later schema, or a row that does not decode, makes the whole store unreadable: never an empty list.
 */
internal class SqliteIsfSuggestionStore(context: Context, name: String? = DATABASE_NAME) : IsfSuggestionStore {
    private class UnsupportedSchema : RuntimeException()
    private class CorruptRow : RuntimeException()

    init { IsfSuggestionGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, IsfSuggestionSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("isf_suggestions.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            IsfSuggestionSchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!IsfSuggestionSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): IsfSuggestionRead = try {
        IsfSuggestionRead.Available(load(helper.readableDatabase))
    } catch (failure: RuntimeException) {
        IsfSuggestionRead.Failed(code(failure, IsfSuggestionCodes.READ_FAILED))
    }

    override fun insert(suggestion: IsfSuggestion): IsfSuggestionInsert = try {
        transaction { db ->
            when (val decision = IsfSuggestionPolicy.insert(load(db), suggestion)) {
                is IsfSuggestionPolicy.InsertDecision.Answer -> decision.result
                IsfSuggestionPolicy.InsertDecision.Insert -> {
                    if (db.insertOrThrow(TABLE, null, row(suggestion)) < 0) throw CorruptRow()
                    // Re-read inside the transaction: what is committed is exactly what the policy approved.
                    check(load(db).single { it.id == suggestion.id } == suggestion)
                    IsfSuggestionInsert.Inserted(suggestion)
                }
            }
        }
    } catch (failure: RuntimeException) {
        IsfSuggestionInsert.Failed(code(failure, IsfSuggestionCodes.WRITE_FAILED))
    }

    override fun resolve(id: String, status: IsfSuggestionStatus, atEpochMs: Long, appliedIsf: Double?,
                         appliedProfileVersion: Long?): IsfSuggestionResolve = try {
        transaction { db ->
            when (val decision = IsfSuggestionPolicy.resolve(load(db), id, status, atEpochMs, appliedIsf, appliedProfileVersion)) {
                is IsfSuggestionPolicy.ResolveDecision.Answer -> decision.result
                is IsfSuggestionPolicy.ResolveDecision.Write -> {
                    val values = ContentValues().apply {
                        put("status", decision.resolved.status.code)
                        put("resolved_at_ms", atEpochMs)
                        if (appliedIsf == null) putNull("applied_isf") else put("applied_isf", appliedIsf)
                        if (appliedProfileVersion == null) putNull("applied_profile_version")
                        else put("applied_profile_version", appliedProfileVersion)
                    }
                    if (db.update(TABLE, values, "id = ? AND status = 'pending'", arrayOf(id)) != 1) throw CorruptRow()
                    check(load(db).single { it.id == id } == decision.resolved)
                    IsfSuggestionResolve.Resolved(decision.resolved)
                }
            }
        }
    } catch (failure: RuntimeException) {
        IsfSuggestionResolve.Failed(code(failure, IsfSuggestionCodes.WRITE_FAILED))
    }

    override fun close() = helper.close()

    private fun <T> transaction(block: (SQLiteDatabase) -> T): T {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val result = block(db)
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    private fun code(failure: RuntimeException, fallback: String): String = when (failure) {
        is UnsupportedSchema -> IsfSuggestionCodes.UNSUPPORTED_SCHEMA
        is CorruptRow -> IsfSuggestionCodes.CORRUPT_ROW
        else -> fallback
    }

    private fun load(db: SQLiteDatabase): List<IsfSuggestion> {
        val rows = mutableListOf<IsfSuggestion>()
        db.rawQuery("SELECT id, created_at_ms, bucket_key, from_minute, to_minute, parameter, direction, reason, source, " +
            "old_isf, new_isf, change_ratio, confidence, median_observed, days_analyzed, autosens_ratio, status, " +
            "resolved_at_ms, applied_isf, applied_profile_version, rule_set FROM $TABLE " +
            "ORDER BY created_at_ms DESC, rowid DESC", null).use {
            while (it.moveToNext()) rows += decode(it)
        }
        return rows
    }

    private fun decode(c: Cursor): IsfSuggestion {
        fun double(i: Int): Double? = if (c.isNull(i)) null else c.getDouble(i)
        fun long(i: Int): Long? = if (c.isNull(i)) null else c.getLong(i)
        fun <T> code(values: List<T>, i: Int, code: (T) -> String): T =
            values.firstOrNull { code(it) == c.getString(i) } ?: throw CorruptRow()
        if (c.getString(5) != IsfSuggestion.PARAMETER) throw CorruptRow()
        return try {
            IsfSuggestion(c.getString(0), c.getLong(1), c.getString(2), c.getInt(3), c.getInt(4),
                code(IsfSuggestionDirection.entries, 6) { it.code }, c.getString(7),
                IsfSuggestionEvidence(code(IsfSuggestionSource.entries, 8) { it.code }, c.getDouble(9), c.getDouble(10),
                    double(11), if (c.isNull(12)) null else c.getString(12), double(13), long(14)?.toInt(), double(15)),
                c.getString(20), code(IsfSuggestionStatus.entries, 16) { it.code }, long(17), double(18), long(19))
        } catch (_: IllegalArgumentException) {
            throw CorruptRow()
        }
    }

    private fun row(s: IsfSuggestion) = ContentValues().apply {
        put("id", s.id)
        put("created_at_ms", s.createdAtEpochMs)
        put("bucket_key", s.bucketKey)
        put("from_minute", s.fromMinute)
        put("to_minute", s.toMinute)
        put("parameter", s.parameter)
        put("direction", s.direction.code)
        put("reason", s.reason)
        put("source", s.evidence.source.code)
        put("old_isf", s.evidence.oldIsf)
        put("new_isf", s.evidence.newIsf)
        s.evidence.changeRatio?.let { put("change_ratio", it) } ?: putNull("change_ratio")
        s.evidence.confidence?.let { put("confidence", it) } ?: putNull("confidence")
        s.evidence.medianObserved?.let { put("median_observed", it) } ?: putNull("median_observed")
        s.evidence.daysAnalyzed?.let { put("days_analyzed", it) } ?: putNull("days_analyzed")
        s.evidence.autosensRatio?.let { put("autosens_ratio", it) } ?: putNull("autosens_ratio")
        put("status", s.status.code)
        putNull("resolved_at_ms")
        putNull("applied_isf")
        putNull("applied_profile_version")
        put("rule_set", s.ruleSetId)
    }

    companion object {
        const val DATABASE_NAME = "isf-suggestions.db"
        private const val TABLE = "isf_suggestions"
    }
}
