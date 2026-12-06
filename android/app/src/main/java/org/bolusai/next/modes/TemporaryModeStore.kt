package org.bolusai.next.modes

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.next.MainActivity
import org.bolusai.next.R
import org.bolusai.next.application.TemporaryModeRead
import org.bolusai.next.application.TemporaryModeState
import org.bolusai.next.application.TemporaryModeStore
import org.bolusai.next.application.TemporaryModeStoreCodes
import org.bolusai.next.application.SickReminderRules
import org.bolusai.next.status.TechnicalLog
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.DiagnosticSources

/**
 * Barrier for instrumentation (ADR 0079). Once activated no code in the process may open the app's own
 * `temporary-modes.db`, set the real reminder alarm or show its notice. Production never activates it.
 */
internal object TemporaryModeGuard {
    const val REAL_DATABASE_DENIED = "temporary_modes.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteTemporaryModeStore.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** Store used when no synthetic one was injected during instrumentation: unknown, never «modes off». */
internal object UnavailableTemporaryModeStore : TemporaryModeStore {
    override fun read(): TemporaryModeRead = TemporaryModeRead.Failed(TemporaryModeStoreCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun save(state: TemporaryModeState): String? = TemporaryModeStoreCodes.UNAVAILABLE_IN_INSTRUMENTATION
    override fun close() = Unit
}

/**
 * Schema of `temporary-modes.db` v1 (ADR 0079): one row with the instant each mode was switched on, or null when it is
 * off. Only the current state is kept, as every setting (ADR 0034); the doses and meals noted while a mode is on carry
 * it in their own registers.
 */
internal object TemporaryModeSchema {
    const val VERSION = 1

    val V1: List<String> = listOf(
        "CREATE TABLE temporary_modes (id INTEGER PRIMARY KEY CHECK (id = 1), " +
            "sick_since_ms INTEGER CHECK (sick_since_ms IS NULL OR sick_since_ms >= 0), " +
            "alcohol_since_ms INTEGER CHECK (alcohol_since_ms IS NULL OR alcohol_since_ms >= 0))",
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

/** Device store of the modes. A foreign or later file is reported and left untouched. */
internal class SqliteTemporaryModeStore(context: Context, name: String? = DATABASE_NAME) : TemporaryModeStore {
    private class UnsupportedSchema : RuntimeException()

    init { TemporaryModeGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, TemporaryModeSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("temporary_modes.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            TemporaryModeSchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!TemporaryModeSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): TemporaryModeRead = try {
        helper.readableDatabase.rawQuery("SELECT sick_since_ms, alcohol_since_ms FROM temporary_modes WHERE id = 1", null).use {
            TemporaryModeRead.Available(if (!it.moveToFirst()) TemporaryModeState.OFF else
                TemporaryModeState(if (it.isNull(0)) null else it.getLong(0), if (it.isNull(1)) null else it.getLong(1)))
        }
    } catch (_: UnsupportedSchema) {
        TemporaryModeRead.Failed(TemporaryModeStoreCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        TemporaryModeRead.Failed(TemporaryModeStoreCodes.READ_FAILED)
    }

    override fun save(state: TemporaryModeState): String? = try {
        val row = ContentValues().apply {
            put("id", 1)
            state.sickSinceEpochMs?.let { put("sick_since_ms", it) } ?: putNull("sick_since_ms")
            state.alcoholSinceEpochMs?.let { put("alcohol_since_ms", it) } ?: putNull("alcohol_since_ms")
        }
        if (helper.writableDatabase.insertWithOnConflict("temporary_modes", null, row, SQLiteDatabase.CONFLICT_REPLACE) < 0) {
            TemporaryModeStoreCodes.WRITE_FAILED
        } else null
    } catch (_: UnsupportedSchema) {
        TemporaryModeStoreCodes.UNSUPPORTED_SCHEMA
    } catch (_: RuntimeException) {
        TemporaryModeStoreCodes.WRITE_FAILED
    }

    override fun close() = helper.close()

    companion object {
        const val DATABASE_NAME = "temporary-modes.db"
    }
}

/**
 * ADR 0079: the reminder of sick mode, «Mide glucosa y cetonas» every two hours from the instant the mode was switched
 * on (DAFNE: check glucose and ketones every 2 hours when ill). One inexact alarm without any extra permission; when it
 * fires the store is read again and the notice is shown only if sick mode is still on. The notice opens Bolo. An alarm
 * is lost when the phone restarts; opening Next sets it again. Nothing leaves the phone and nothing is noted.
 */
internal object SickReminder {
    const val CHANNEL = "sick-mode-reminder"
    const val ACTION_OPEN_BOLUS = "org.bolusai.next.action.OPEN_BOLUS_SICK_MODE"
    private const val NOTICE_TAG = "sick-mode-reminder"
    const val TITLE = "Modo enfermo"
    const val TEXT = "Mide glucosa y cetonas."
    const val CHANNEL_NAME = "Modo enfermo"
    const val CHANNEL_ABOUT = "Aviso cada 2 horas para medir glucosa y cetonas mientras el modo enfermo está activado."

    private fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(context, NOTICE_TAG.hashCode(),
        Intent(context, SickReminderReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** Sets the next alarm from what is stored, or cancels it with its notice; instrumentation never reaches it. */
    fun sync(context: Context, now: Long, read: TemporaryModeRead) {
        if (TemporaryModeGuard.active) return
        val alarms = context.getSystemService(AlarmManager::class.java)
        val since = (read as? TemporaryModeRead.Available)?.state?.sickSinceEpochMs
        if (since == null) {
            alarms.cancel(pending(context))
            clear(context)
            return
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, SickReminderRules.nextAfter(since, now), pending(context))
    }

    fun clear(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTICE_TAG, 0)
    }

    fun notify(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH).apply { description = CHANNEL_ABOUT })
        val open = Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_BOLUS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        manager.notify(NOTICE_TAG, 0, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(TITLE)
            .setContentText(TEXT)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build())
    }
}

/** Receives only the app's own alarm: not exported and without an intent filter. */
class SickReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (TemporaryModeGuard.active) return
        val now = System.currentTimeMillis()
        try {
            SqliteTemporaryModeStore(context).use { store ->
                val read = store.read()
                if ((read as? TemporaryModeRead.Available)?.state?.sickSinceEpochMs != null) {
                    SickReminder.notify(context)
                    TechnicalLog.record(context, DiagnosticSources.SICK_REMINDER, DiagnosticOutcome.OK, "sick_reminder.notified", now)
                } else {
                    TechnicalLog.record(context, DiagnosticSources.SICK_REMINDER, DiagnosticOutcome.SKIPPED, "sick_reminder.mode_off", now)
                }
                SickReminder.sync(context, now, read)
            }
        } catch (_: RuntimeException) {
            // A store that cannot be opened says nothing; opening Next shows why in Bolo. Estado shows it ran.
            TechnicalLog.record(context, DiagnosticSources.SICK_REMINDER, DiagnosticOutcome.FAILED, "sick_reminder.run_failed", now)
        }
    }
}
