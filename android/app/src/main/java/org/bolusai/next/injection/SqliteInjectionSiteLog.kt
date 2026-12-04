package org.bolusai.next.injection

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.injection.InjectionSiteCodes
import org.bolusai.injection.InsulinKind
import org.bolusai.injection.SiteAppendOutcome
import org.bolusai.injection.SiteEvent
import org.bolusai.injection.SiteLogRead
import org.bolusai.injection.SiteLogRules
import org.bolusai.injection.SiteLogState
import org.bolusai.injection.SiteLogStore
import java.io.Closeable

/** A site log the activity can close with its view model. */
internal interface ClosableSiteLog : SiteLogStore, Closeable

/**
 * Barrier for instrumentation, like the basal log guard. Once activated by the test runner no code in the process may
 * open the app's own `injection-sites.db`. Production never activates it; it can only be switched on.
 */
internal object InjectionSiteStorageGuard {
    const val REAL_DATABASE_DENIED = "injection_sites.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteInjectionSiteLog.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** Log used when no synthetic one was injected during instrumentation: unknown, never empty. */
internal object UnavailableSiteLog : ClosableSiteLog {
    override fun read(): SiteLogRead = SiteLogRead.Failed(InjectionSiteCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun append(event: SiteEvent): SiteAppendOutcome =
        SiteAppendOutcome.Rejected(InjectionSiteCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun close() = Unit
}

/**
 * Schema of `injection-sites.db` v1 (ADR 0050). The checks repeat the structural rules of the common module, a dose has
 * at most one site, and triggers forbid any update or delete.
 */
internal object InjectionSiteSchema {
    const val VERSION = 1

    val V1: List<String> = listOf(
        """
        CREATE TABLE site_events (
            seq INTEGER PRIMARY KEY,
            event_id TEXT NOT NULL UNIQUE CHECK (length(event_id) > 0),
            at_ms INTEGER NOT NULL,
            writer TEXT NOT NULL CHECK (length(writer) > 0),
            kind TEXT NOT NULL CHECK (kind IN ('rapid', 'basal')),
            site TEXT NOT NULL CHECK (length(site) > 2),
            used_ms INTEGER NOT NULL CHECK (used_ms <= at_ms),
            dose_event_id TEXT CHECK (dose_event_id IS NULL OR length(dose_event_id) > 0),
            status TEXT NOT NULL CHECK (status = 'local_note_not_treatment_authority')
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX site_events_one_per_dose ON site_events (dose_event_id) WHERE dose_event_id IS NOT NULL",
        "CREATE TRIGGER site_events_immutable_update BEFORE UPDATE ON site_events " +
            "BEGIN SELECT RAISE(ABORT, 'injection_sites.append_only'); END",
        "CREATE TRIGGER site_events_immutable_delete BEFORE DELETE ON site_events " +
            "BEGIN SELECT RAISE(ABORT, 'injection_sites.append_only'); END",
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
 * Device adapter of the injection site log (ADR 0050). Append-only by triggers, `synchronous=FULL`, one exclusive
 * transaction per append. A file that is not exactly v1, or holds an inconsistent row, is reported and left untouched.
 */
internal class SqliteInjectionSiteLog(context: Context, name: String? = DATABASE_NAME) : ClosableSiteLog {
    private class UnsupportedSchema : RuntimeException()

    init { InjectionSiteStorageGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, InjectionSiteSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("injection_sites.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            InjectionSiteSchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!InjectionSiteSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): SiteLogRead = try {
        events(helper.readableDatabase)?.let(SiteLogState::fold)?.let { SiteLogRead.Available(it) }
            ?: SiteLogRead.Failed(InjectionSiteCodes.CORRUPT_ROW)
    } catch (_: UnsupportedSchema) {
        SiteLogRead.Failed(InjectionSiteCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        SiteLogRead.Failed(InjectionSiteCodes.READ_FAILED)
    }

    override fun append(event: SiteEvent): SiteAppendOutcome = try {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val state = events(db)?.let(SiteLogState::fold)
            if (state == null) {
                SiteAppendOutcome.Rejected(InjectionSiteCodes.CORRUPT_ROW)
            } else {
                val outcome = SiteLogRules.check(state, event)
                if (outcome == SiteAppendOutcome.Appended) {
                    db.insertOrThrow("site_events", null, row(event))
                    db.setTransactionSuccessful()
                }
                outcome
            }
        } finally {
            db.endTransaction()
        }
    } catch (_: UnsupportedSchema) {
        SiteAppendOutcome.Rejected(InjectionSiteCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        SiteAppendOutcome.Rejected(InjectionSiteCodes.WRITE_FAILED)
    }

    override fun close() = helper.close()

    private fun events(db: SQLiteDatabase): List<SiteEvent>? {
        val events = mutableListOf<SiteEvent>()
        db.rawQuery("SELECT event_id, at_ms, writer, kind, site, used_ms, dose_event_id, status FROM site_events " +
            "ORDER BY seq", null).use {
            while (it.moveToNext()) events += decode(it) ?: return null
        }
        return events
    }

    private fun decode(c: Cursor): SiteEvent? {
        if (c.getString(7) != InjectionSiteCodes.STATUS) return null
        val kind = InsulinKind.of(c.getString(3)) ?: return null
        return SiteEvent(c.getString(0), c.getLong(1), c.getString(2), kind, c.getString(4), c.getLong(5),
            if (c.isNull(6)) null else c.getString(6))
    }

    private fun row(event: SiteEvent) = ContentValues().apply {
        put("event_id", event.eventId)
        put("at_ms", event.atEpochMs)
        put("writer", event.writer)
        put("kind", event.kind.code)
        put("site", event.siteId)
        put("used_ms", event.usedAtEpochMs)
        event.doseEventId?.let { put("dose_event_id", it) }
        put("status", InjectionSiteCodes.STATUS)
    }

    companion object {
        const val DATABASE_NAME = "injection-sites.db"
    }
}
