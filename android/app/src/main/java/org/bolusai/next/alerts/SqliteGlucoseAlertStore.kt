package org.bolusai.next.alerts

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.engine.alerts.AlertEpisode
import org.bolusai.engine.alerts.AlertKind
import org.bolusai.engine.alerts.AlertMode
import org.bolusai.engine.alerts.AlertPreferences
import org.bolusai.engine.alerts.AlertRoute
import org.bolusai.engine.alerts.AlertSeverity
import org.bolusai.engine.alerts.AlertStatus
import org.bolusai.engine.alerts.AlertVariant
import org.bolusai.engine.alerts.CandidateGlucoseAlertRules
import java.io.Closeable

/**
 * What `glucose-alerts.db` holds (ADR 0049): the preferences the user saved, or null while none were saved (there is
 * no default), and the current row of every episode.
 */
internal data class GlucoseAlertData(val preferences: AlertPreferences?, val episodes: List<AlertEpisode>)

internal sealed interface GlucoseAlertRead {
    data class Available(val data: GlucoseAlertData) : GlucoseAlertRead

    /** The store could not be read or written. Unknown alerts are never "no alert". */
    data class Failed(val code: String) : GlucoseAlertRead
}

internal object GlucoseAlertCodes {
    const val READ_FAILED = "glucose_alerts.read_failed"
    const val WRITE_FAILED = "glucose_alerts.write_failed"
    const val UNSUPPORTED_SCHEMA = "glucose_alerts.unsupported_schema"
    const val CORRUPT_ROW = "glucose_alerts.corrupt_row"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "glucose_alerts.unavailable_in_instrumentation"
}

/** Storage port of the alerts. [update] reads, changes and writes in one exclusive transaction. */
internal interface GlucoseAlertStore : Closeable {
    fun read(): GlucoseAlertRead

    /** [change] returns the new data, or null to write nothing. Returns the data as stored afterwards. */
    fun update(change: (GlucoseAlertData) -> GlucoseAlertData?): GlucoseAlertRead
}

/**
 * Barrier for instrumentation, like the other storage guards. Once activated by the test runner no code in the process
 * may open the app's own `glucose-alerts.db`, evaluate alerts in the background, set their alarm or show their notice.
 * Production never activates it; it can only be switched on.
 */
internal object GlucoseAlertStorageGuard {
    const val REAL_DATABASE_DENIED = "glucose_alerts.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteGlucoseAlertStore.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** Store used when no synthetic one was injected during instrumentation: unknown, never empty. */
internal object UnavailableGlucoseAlertStore : GlucoseAlertStore {
    override fun read(): GlucoseAlertRead = GlucoseAlertRead.Failed(GlucoseAlertCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun update(change: (GlucoseAlertData) -> GlucoseAlertData?): GlucoseAlertRead = read()
    override fun close() = Unit
}

/** Schema text of `glucose-alerts.db` v1 (ADR 0049), frozen: SQLite keeps it in `sqlite_master.sql`. */
internal object GlucoseAlertSchema {
    const val VERSION = 1

    val V1: List<String> = listOf(
        """
        CREATE TABLE alert_preferences (
            id INTEGER PRIMARY KEY CHECK (id = 1),
            enabled INTEGER NOT NULL CHECK (enabled IN (0, 1)),
            mode TEXT NOT NULL CHECK (mode IN ('quiet', 'balanced', 'active')),
            quiet_start_minute INTEGER NOT NULL CHECK (quiet_start_minute BETWEEN 0 AND 1439),
            quiet_end_minute INTEGER NOT NULL CHECK (quiet_end_minute BETWEEN 0 AND 1439),
            repeat_critical_minutes INTEGER NOT NULL CHECK (repeat_critical_minutes > 0),
            repeat_high_minutes INTEGER NOT NULL CHECK (repeat_high_minutes > 0),
            CHECK (quiet_start_minute != quiet_end_minute)
        )
        """.trimIndent(),
        """
        CREATE TABLE alert_episodes (
            id TEXT PRIMARY KEY CHECK (length(id) > 0),
            fingerprint TEXT NOT NULL UNIQUE,
            kind TEXT NOT NULL,
            severity TEXT NOT NULL,
            status TEXT NOT NULL,
            variant TEXT NOT NULL,
            route TEXT NOT NULL,
            detail TEXT,
            opened_at_ms INTEGER NOT NULL,
            updated_at_ms INTEGER NOT NULL,
            last_notified_at_ms INTEGER,
            acknowledged_at_ms INTEGER,
            snoozed_until_ms INTEGER,
            resolved_at_ms INTEGER,
            expires_at_ms INTEGER,
            rule_set TEXT NOT NULL CHECK (length(rule_set) > 0)
        )
        """.trimIndent(),
    )

    private val CREATE_NAME = Regex("^CREATE TABLE ([a-z_0-9]+) ")

    fun matches(db: SQLiteDatabase): Boolean {
        val expected = V1.associateBy { requireNotNull(CREATE_NAME.find(it)).groupValues[1] }
        val actual = HashMap<String, String?>()
        db.rawQuery("SELECT name, sql FROM sqlite_master", null).use {
            while (it.moveToNext()) actual[it.getString(0)] = if (it.isNull(1)) null else it.getString(1)
        }
        val own = actual.filterKeys { it != "android_metadata" && !it.startsWith("sqlite_autoindex_") }
        return own == expected
    }
}

/**
 * Device adapter of the alerts (ADR 0049). Unlike the clinical logs this is the mutable state of a notifier, as
 * Legacy's `companion_episodes` and `companion_preferences`: one row of preferences and the current row of every
 * episode, replaced in one exclusive transaction with `synchronous=FULL`. It holds no dose, meal or reading and no
 * calculation reads it. A row of another rule set, or one that does not decode, makes the whole store unreadable.
 */
internal class SqliteGlucoseAlertStore(context: Context, name: String? = DATABASE_NAME) : GlucoseAlertStore {
    private class UnsupportedSchema : RuntimeException()
    private class CorruptRow : RuntimeException()

    init { GlucoseAlertStorageGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, GlucoseAlertSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("glucose_alerts.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            GlucoseAlertSchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!GlucoseAlertSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): GlucoseAlertRead = guarded(GlucoseAlertCodes.READ_FAILED) {
        GlucoseAlertRead.Available(load(helper.readableDatabase))
    }

    override fun update(change: (GlucoseAlertData) -> GlucoseAlertData?): GlucoseAlertRead =
        guarded(GlucoseAlertCodes.WRITE_FAILED) {
            val db = helper.writableDatabase
            db.beginTransaction()
            try {
                val before = load(db)
                val after = change(before) ?: return@guarded GlucoseAlertRead.Available(before)
                write(db, before, after)
                db.setTransactionSuccessful()
                GlucoseAlertRead.Available(after)
            } finally {
                db.endTransaction()
            }
        }

    override fun close() = helper.close()

    private inline fun guarded(failure: String, block: () -> GlucoseAlertRead): GlucoseAlertRead = try {
        block()
    } catch (_: UnsupportedSchema) {
        GlucoseAlertRead.Failed(GlucoseAlertCodes.UNSUPPORTED_SCHEMA)
    } catch (_: CorruptRow) {
        GlucoseAlertRead.Failed(GlucoseAlertCodes.CORRUPT_ROW)
    } catch (_: RuntimeException) {
        GlucoseAlertRead.Failed(failure)
    }

    private fun load(db: SQLiteDatabase): GlucoseAlertData {
        val preferences = db.rawQuery("SELECT enabled, mode, quiet_start_minute, quiet_end_minute, " +
            "repeat_critical_minutes, repeat_high_minutes FROM alert_preferences WHERE id = 1", null).use {
            if (!it.moveToFirst()) null else decodePreferences(it)
        }
        val episodes = mutableListOf<AlertEpisode>()
        db.rawQuery("SELECT id, fingerprint, kind, severity, status, variant, route, detail, opened_at_ms, " +
            "updated_at_ms, last_notified_at_ms, acknowledged_at_ms, snoozed_until_ms, resolved_at_ms, expires_at_ms, " +
            "rule_set FROM alert_episodes ORDER BY rowid", null).use {
            while (it.moveToNext()) episodes += decodeEpisode(it)
        }
        return GlucoseAlertData(preferences, episodes)
    }

    private fun write(db: SQLiteDatabase, before: GlucoseAlertData, after: GlucoseAlertData) {
        val kept = after.episodes.map { it.id }.toSet()
        // The engine never drops an episode; a change that would is refused rather than deleting history.
        if (!before.episodes.all { it.id in kept }) throw CorruptRow()
        if (after.preferences != before.preferences) {
            val p = after.preferences ?: throw CorruptRow()
            db.insertWithOnConflict("alert_preferences", null, ContentValues().apply {
                put("id", 1)
                put("enabled", if (p.enabled) 1 else 0)
                put("mode", p.mode.code)
                put("quiet_start_minute", p.quietStartMinute)
                put("quiet_end_minute", p.quietEndMinute)
                put("repeat_critical_minutes", p.repeatCriticalMinutes)
                put("repeat_high_minutes", p.repeatHighMinutes)
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
        val previous = before.episodes.associateBy { it.id }
        for (episode in after.episodes) {
            if (previous[episode.id] == episode) continue
            db.insertWithOnConflict("alert_episodes", null, episodeRow(episode), SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    private fun episodeRow(e: AlertEpisode) = ContentValues().apply {
        put("id", e.id)
        put("fingerprint", e.fingerprint)
        put("kind", e.kind.code)
        put("severity", e.severity.code)
        put("status", e.status.code)
        put("variant", e.variant.code)
        put("route", e.route.code)
        put("detail", e.detail)
        put("opened_at_ms", e.openedAtEpochMs)
        put("updated_at_ms", e.updatedAtEpochMs)
        put("last_notified_at_ms", e.lastNotifiedAtEpochMs)
        put("acknowledged_at_ms", e.acknowledgedAtEpochMs)
        put("snoozed_until_ms", e.snoozedUntilEpochMs)
        put("resolved_at_ms", e.resolvedAtEpochMs)
        put("expires_at_ms", e.expiresAtEpochMs)
        put("rule_set", CandidateGlucoseAlertRules.ID)
    }

    private fun decodePreferences(c: Cursor): AlertPreferences = try {
        AlertPreferences(c.getInt(0) == 1, AlertMode.entries.single { it.code == c.getString(1) }, c.getInt(2),
            c.getInt(3), c.getInt(4), c.getInt(5))
    } catch (_: IllegalArgumentException) {
        throw CorruptRow()
    } catch (_: NoSuchElementException) {
        throw CorruptRow()
    }

    private fun decodeEpisode(c: Cursor): AlertEpisode {
        if (c.getString(15) != CandidateGlucoseAlertRules.ID) throw CorruptRow()
        fun long(i: Int): Long? = if (c.isNull(i)) null else c.getLong(i)
        fun <T> code(values: Array<T>, i: Int, code: (T) -> String): T =
            values.firstOrNull { code(it) == c.getString(i) } ?: throw CorruptRow()
        return try {
            AlertEpisode(c.getString(0), c.getString(1), code(AlertKind.entries.toTypedArray(), 2) { it.code },
                code(AlertSeverity.entries.toTypedArray(), 3) { it.code }, code(AlertStatus.entries.toTypedArray(), 4) { it.code },
                code(AlertVariant.entries.toTypedArray(), 5) { it.code }, code(AlertRoute.entries.toTypedArray(), 6) { it.code },
                if (c.isNull(7)) null else c.getString(7), c.getLong(8), c.getLong(9), long(10), long(11), long(12),
                long(13), long(14))
        } catch (_: IllegalArgumentException) {
            throw CorruptRow()
        }
    }

    companion object {
        const val DATABASE_NAME = "glucose-alerts.db"
    }
}
