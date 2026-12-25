package org.bolusai.next.rescue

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
import org.bolusai.hyporescue.HypoRescueDecision
import org.bolusai.hyporescue.HypoRescueReminder
import org.bolusai.hyporescue.RescueRecheck
import org.bolusai.next.MainActivity
import org.bolusai.next.R
import org.bolusai.next.status.TechnicalLog
import org.bolusai.next.ui.UiText
import org.bolusai.next.widget.GlucoseWidget
import org.bolusai.next.widget.GlucoseWidgetView
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.DiagnosticSources
import java.io.Closeable
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Barrier for instrumentation (ADR 0113). Once activated no code in the process may open the app's own
 * `hypo-rescue.db`, run the reminder, set its alarm or show its notice. Production never activates it.
 */
internal object HypoRescueGuard {
    const val REAL_DATABASE_DENIED = "hypo_rescue.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteHypoRescueStore.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** What the store answers: the rescues whose notice was already shown, or why it is not known. */
internal sealed interface HypoRescueRead {
    data class Available(val shown: Set<String>) : HypoRescueRead
    data class Failed(val code: String) : HypoRescueRead
}

internal object HypoRescueStoreCodes {
    const val READ_FAILED = "hypo_rescue.read_failed"
    const val WRITE_FAILED = "hypo_rescue.write_failed"
    const val UNSUPPORTED_SCHEMA = "hypo_rescue.unsupported_schema"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "hypo_rescue.unavailable_in_instrumentation"
}

/**
 * The reminder's own record (ADR 0113): the stable identity of each rescue whose notice was shown, and when. Not
 * clinical: it holds no amount and no hour of the rescue, which stay in the meal log.
 */
internal interface HypoRescueStore : Closeable {
    fun read(): HypoRescueRead

    /** Records the notice of [rescueId] once, never overwritten; null when stored, else a stable code. */
    fun markShown(rescueId: String, atEpochMs: Long): String?
}

/** Store used when no synthetic one was injected during instrumentation: unknown, never «nothing shown». */
internal object UnavailableHypoRescueStore : HypoRescueStore {
    override fun read(): HypoRescueRead = HypoRescueRead.Failed(HypoRescueStoreCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun markShown(rescueId: String, atEpochMs: Long) = HypoRescueStoreCodes.UNAVAILABLE_IN_INSTRUMENTATION
    override fun close() = Unit
}

/** Schema text of `hypo-rescue.db` v1 (ADR 0113), frozen: SQLite keeps it in `sqlite_master.sql`. */
internal object HypoRescueSchema {
    const val VERSION = 1

    val V1: List<String> = listOf(
        "CREATE TABLE rescue_notices (rescue_id TEXT PRIMARY KEY CHECK (length(rescue_id) BETWEEN 1 AND 64), " +
            "shown_at_ms INTEGER NOT NULL CHECK (shown_at_ms >= 0))",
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

/** Device store of the reminder. A foreign or later file is reported and left untouched. */
internal class SqliteHypoRescueStore(context: Context, name: String? = DATABASE_NAME) : HypoRescueStore {
    private class UnsupportedSchema : RuntimeException()

    init { HypoRescueGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, HypoRescueSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("hypo_rescue.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            HypoRescueSchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!HypoRescueSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): HypoRescueRead = try {
        HypoRescueRead.Available(helper.readableDatabase
            .rawQuery("SELECT rescue_id FROM rescue_notices ORDER BY rescue_id", null).use {
                buildSet { while (it.moveToNext()) add(it.getString(0)) }
            })
    } catch (_: UnsupportedSchema) {
        HypoRescueRead.Failed(HypoRescueStoreCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        HypoRescueRead.Failed(HypoRescueStoreCodes.READ_FAILED)
    }

    override fun markShown(rescueId: String, atEpochMs: Long): String? = try {
        val db = helper.writableDatabase
        db.insertWithOnConflict("rescue_notices", null, ContentValues().apply {
            put("rescue_id", rescueId)
            put("shown_at_ms", atEpochMs)
        }, SQLiteDatabase.CONFLICT_IGNORE)
        // Ignored or written, the rescue is recorded now; a row refused by a check is a failed write.
        val stored = db.rawQuery("SELECT 1 FROM rescue_notices WHERE rescue_id = ?", arrayOf(rescueId)).use { it.moveToFirst() }
        if (stored) null else HypoRescueStoreCodes.WRITE_FAILED
    } catch (_: UnsupportedSchema) {
        HypoRescueStoreCodes.UNSUPPORTED_SCHEMA
    } catch (_: RuntimeException) {
        HypoRescueStoreCodes.WRITE_FAILED
    }

    override fun close() = helper.close()

    companion object {
        const val DATABASE_NAME = "hypo-rescue.db"
    }
}

/**
 * The reminder to look at the glucose again after a rescue on Android (ADR 0113). One evaluation runs on its own worker
 * when Next is opened, after every change of the meal log, after every reading the Dexcom receiver takes in and when its
 * alarm fires; the rules are [HypoRescueReminder]. The alarm is inexact and needs no extra permission. It is lost when
 * the phone restarts and is set again by the next reading or the next opening of Next, which then shows any notice that
 * fell due in between. A notice is recorded before it is shown, so it is shown at most once per rescue. Nothing leaves
 * the phone, nothing is noted in the logs and no dose is computed or suggested: the notice only opens Inicio.
 */
internal object HypoRescueNotices {
    const val CHANNEL = "hypo-rescue"
    const val ACTION_OPEN = "org.bolusai.next.action.OPEN_HYPO_RESCUE"
    const val ACTION_CHECK = "org.bolusai.next.action.CHECK_HYPO_RESCUE"
    private const val TAG_PREFIX = "hypo-rescue:"
    private const val NOTICE_ID = 113

    private val worker = Executors.newSingleThreadExecutor()
    private val saved = AtomicBoolean(false)

    /** Process-local test seam for the reminder's record; production uses the app database. */
    @Volatile var storeFactory: ((Context) -> HypoRescueStore)? = null

    fun store(context: Context): HypoRescueStore = storeFactory?.invoke(context)
        ?: if (HypoRescueGuard.active) UnavailableHypoRescueStore else SqliteHypoRescueStore(context)

    /** A rescue was noted outside [MainActivity], which reads the meal log again when it comes back ([takeSaved]). */
    fun rescueSaved() = saved.set(true)

    /** Whether a rescue was noted since the last call. */
    fun takeSaved(): Boolean = saved.getAndSet(false)

    /** Whether the notice can be seen: the app's notices and this channel are allowed. */
    fun allowed(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** One evaluation off the caller's thread, then the alarm. Never during instrumentation; never throws. */
    fun check(context: Context, done: (() -> Unit)? = null) {
        if (HypoRescueGuard.active) { done?.invoke(); return }
        val app = context.applicationContext
        worker.execute {
            val now = System.currentTimeMillis()
            try {
                run(app, now)
            } catch (_: RuntimeException) {
                // Nothing is claimed; the next run tries again.
                note(app, DiagnosticOutcome.FAILED, "hypo_rescue.run_failed", now)
            } finally {
                done?.invoke()
            }
        }
    }

    private fun run(app: Context, now: Long) {
        store(app).use { store ->
            val read = store.read()
            if (read is HypoRescueRead.Failed) return note(app, DiagnosticOutcome.FAILED, read.code, now)
            val meals = MainActivity.mealLogStore(app).use { it.read() }
            when (val decision = HypoRescueReminder.decide(now, (read as HypoRescueRead.Available).shown, meals)) {
                // Whether there was a rescue cannot be known: nothing is said and what is on screen stays as it is.
                is HypoRescueDecision.Unknown -> note(app, DiagnosticOutcome.SKIPPED, decision.code, now)
                is HypoRescueDecision.Known -> {
                    keepOnly(app, decision.inForce)
                    var shown = 0
                    for (rescue in decision.notifyNow) {
                        // Recorded before it is shown: a failure after this point never shows it a second time.
                        val failed = store.markShown(rescue.rescueId, now)
                        if (failed != null) note(app, DiagnosticOutcome.FAILED, failed, now)
                        else { notify(app, rescue, now); shown++ }
                    }
                    schedule(app, decision.nextAlarmEpochMs)
                    if (shown > 0) note(app, DiagnosticOutcome.OK, "hypo_rescue.notified", now)
                }
            }
        }
    }

    private fun note(context: Context, outcome: DiagnosticOutcome, code: String, now: Long) {
        TechnicalLog.record(context, DiagnosticSources.HYPO_RESCUE, outcome, code, now)
    }

    private fun checkIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(context, 0,
        Intent(context, HypoRescueReceiver::class.java).setAction(ACTION_CHECK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun schedule(context: Context, at: Long?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        if (at == null) alarms.cancel(checkIntent(context))
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, checkIntent(context))
    }

    /** Withdraws the notices on screen whose rescue was voided. */
    private fun keepOnly(context: Context, rescues: Set<String>) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.activeNotifications.filter { it.notification.channelId == CHANNEL && it.tag?.startsWith(TAG_PREFIX) == true }
            .filter { it.tag.removePrefix(TAG_PREFIX) !in rescues }
            .forEach { manager.cancel(it.tag, it.id) }
    }

    /** The latest glucose as the widget composes it, in plain texts. */
    private fun glucose(context: Context, view: GlucoseWidgetView): RescueGlucose {
        fun text(value: UiText) = context.getString(value.id, *value.args.toTypedArray())
        return RescueGlucose(view.value?.let(::text), view.trend, text(view.status), view.measured?.let(::text))
    }

    private fun notify(context: Context, rescue: RescueRecheck, now: Long) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, RescueText.NOTICE_TITLE,
            NotificationManager.IMPORTANCE_HIGH).apply { description = RescueText.CHANNEL_ABOUT })
        val open = Intent(context, MainActivity::class.java).setAction(ACTION_OPEN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val text = RescueText.notice(rescue.carbsText, rescue.takenAtEpochMs, now, ZoneId.systemDefault(),
            glucose(context, GlucoseWidget.currentView(context, now)))
        manager.notify(TAG_PREFIX + rescue.rescueId, NOTICE_ID, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(RescueText.NOTICE_TITLE)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build())
    }
}

/** Receives only the app's own alarm: not exported and without an intent filter. */
class HypoRescueReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (HypoRescueGuard.active || intent.action != HypoRescueNotices.ACTION_CHECK) return
        val pending = goAsync()
        HypoRescueNotices.check(context) { pending.finish() }
    }
}
