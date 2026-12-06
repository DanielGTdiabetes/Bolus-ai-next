package org.bolusai.next.missedbolus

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
import org.bolusai.missedbolus.MissedBolusDecision
import org.bolusai.missedbolus.MissedBolusMark
import org.bolusai.missedbolus.MissedBolusReminder
import org.bolusai.missedbolus.MissedBolusRules
import org.bolusai.missedbolus.MissedMeal
import org.bolusai.next.MainActivity
import org.bolusai.next.R
import org.bolusai.next.status.TechnicalLog
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.DiagnosticSources
import java.io.Closeable
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/**
 * Barrier for instrumentation (ADR 0086). Once activated no code in the process may open the app's own
 * `missed-bolus.db`, run the reminder, set its alarm or show its notice. Production never activates it.
 */
internal object MissedBolusGuard {
    const val REAL_DATABASE_DENIED = "missed_bolus.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun checkDatabase(context: Context, name: String?) {
        if (!active || name == null) return
        val target = context.getDatabasePath(name).canonicalFile
        val real = context.getDatabasePath(SqliteMissedBolusStore.DATABASE_NAME).canonicalFile
        check(target != real) { REAL_DATABASE_DENIED }
    }
}

/** What the store answers: when the reminder first ran (null = never) and the meals already handled, or why not. */
internal sealed interface MissedBolusRead {
    data class Available(val startedAtEpochMs: Long?, val marks: Map<String, MissedBolusMark>) : MissedBolusRead
    data class Failed(val code: String) : MissedBolusRead
}

internal object MissedBolusStoreCodes {
    const val READ_FAILED = "missed_bolus.read_failed"
    const val WRITE_FAILED = "missed_bolus.write_failed"
    const val UNSUPPORTED_SCHEMA = "missed_bolus.unsupported_schema"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "missed_bolus.unavailable_in_instrumentation"
}

/**
 * The reminder's own record (ADR 0086): the instant it first ran and, by the stable identity of each meal, whether its
 * notice was shown or swiped away. Not clinical: it holds no amount, hour or dose, only event ids and instants.
 */
internal interface MissedBolusStore : Closeable {
    fun read(): MissedBolusRead

    /** Records the first run at [atEpochMs] unless one is recorded; null when stored, else a stable code. */
    fun start(atEpochMs: Long): String?

    /** A shown notice is recorded once and never overwritten; a dismissal replaces it. Null when stored. */
    fun mark(mealId: String, mark: MissedBolusMark, atEpochMs: Long): String?
}

/** Store used when no synthetic one was injected during instrumentation: unknown, never «nothing handled». */
internal object UnavailableMissedBolusStore : MissedBolusStore {
    override fun read(): MissedBolusRead = MissedBolusRead.Failed(MissedBolusStoreCodes.UNAVAILABLE_IN_INSTRUMENTATION)
    override fun start(atEpochMs: Long) = MissedBolusStoreCodes.UNAVAILABLE_IN_INSTRUMENTATION
    override fun mark(mealId: String, mark: MissedBolusMark, atEpochMs: Long) = MissedBolusStoreCodes.UNAVAILABLE_IN_INSTRUMENTATION
    override fun close() = Unit
}

/** Schema text of `missed-bolus.db` v1 (ADR 0086), frozen: SQLite keeps it in `sqlite_master.sql`. */
internal object MissedBolusSchema {
    const val VERSION = 1

    val V1: List<String> = listOf(
        "CREATE TABLE reminder_start (id INTEGER PRIMARY KEY CHECK (id = 1), " +
            "started_at_ms INTEGER NOT NULL CHECK (started_at_ms >= 0))",
        "CREATE TABLE reminder_meals (meal_id TEXT PRIMARY KEY CHECK (length(meal_id) BETWEEN 1 AND 64), " +
            "status TEXT NOT NULL CHECK (status IN ('notified', 'dismissed')), at_ms INTEGER NOT NULL CHECK (at_ms >= 0))",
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
internal class SqliteMissedBolusStore(context: Context, name: String? = DATABASE_NAME) : MissedBolusStore {
    private class UnsupportedSchema : RuntimeException()

    init { MissedBolusGuard.checkDatabase(context, name) }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, MissedBolusSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("missed_bolus.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            MissedBolusSchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!MissedBolusSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun read(): MissedBolusRead = try {
        val db = helper.readableDatabase
        val started = db.rawQuery("SELECT started_at_ms FROM reminder_start WHERE id = 1", null).use {
            if (it.moveToFirst()) it.getLong(0) else null
        }
        val marks = LinkedHashMap<String, MissedBolusMark>()
        db.rawQuery("SELECT meal_id, status FROM reminder_meals ORDER BY meal_id", null).use {
            while (it.moveToNext()) {
                marks[it.getString(0)] = MissedBolusMark.fromCode(it.getString(1)) ?: throw UnsupportedSchema()
            }
        }
        MissedBolusRead.Available(started, marks)
    } catch (_: UnsupportedSchema) {
        MissedBolusRead.Failed(MissedBolusStoreCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        MissedBolusRead.Failed(MissedBolusStoreCodes.READ_FAILED)
    }

    override fun start(atEpochMs: Long): String? = write {
        insertWithOnConflict("reminder_start", null, ContentValues().apply {
            put("id", 1)
            put("started_at_ms", atEpochMs)
        }, SQLiteDatabase.CONFLICT_IGNORE)
        null
    }

    override fun mark(mealId: String, mark: MissedBolusMark, atEpochMs: Long): String? = write {
        val row = ContentValues().apply {
            put("meal_id", mealId)
            put("status", mark.code)
            put("at_ms", atEpochMs)
        }
        val conflict = if (mark == MissedBolusMark.NOTIFIED) SQLiteDatabase.CONFLICT_IGNORE else SQLiteDatabase.CONFLICT_REPLACE
        insertWithOnConflict("reminder_meals", null, row, conflict)
        // Ignored or replaced, the meal is recorded now; a refused row (a check) is a failed write.
        val stored = rawQuery("SELECT status FROM reminder_meals WHERE meal_id = ?", arrayOf(mealId)).use { it.moveToFirst() }
        if (stored) null else MissedBolusStoreCodes.WRITE_FAILED
    }

    private fun write(block: SQLiteDatabase.() -> String?): String? = try {
        helper.writableDatabase.block()
    } catch (_: UnsupportedSchema) {
        MissedBolusStoreCodes.UNSUPPORTED_SCHEMA
    } catch (_: RuntimeException) {
        MissedBolusStoreCodes.WRITE_FAILED
    }

    override fun close() = helper.close()

    companion object {
        const val DATABASE_NAME = "missed-bolus.db"
    }
}

/** Pure text of the reminder, testable without Android. Spanish, neutral, never a dose or an instruction to inject. */
internal object MissedBolusText {
    private val minutes = MissedBolusRules.DELAY_MS / 60_000L
    const val TITLE = "Comida sin dosis anotada"
    const val CHANNEL_NAME = "Comida sin dosis anotada"
    val CHANNEL_ABOUT = "Aviso $minutes minutos después de una comida de ${MissedBolusRules.MIN_CARBS_GRAMS} g de hidratos " +
        "o más que no tiene ninguna dosis anotada."
    const val LIMIT = "Una dosis puesta antes de comer y anotada aparte no se tiene en cuenta en este aviso."
    val STATUS = "$minutes min después de una comida de ${MissedBolusRules.MIN_CARBS_GRAMS} g o más sin dosis anotada"
    const val NEXT_RUN = "al anotar una comida o una dosis, con cada lectura de Dexcom y al abrir Next"

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")
    private val DAY = DateTimeFormatter.ofPattern("d/M")

    /** «Comida de 45 g de hidratos a las 14:05 sin dosis anotada. …»; another day than [nowEpochMs] says its date. */
    fun notice(carbsText: String, takenAtEpochMs: Long, nowEpochMs: Long, zone: ZoneId): String {
        val taken = Instant.ofEpochMilli(takenAtEpochMs).atZone(zone)
        val today = Instant.ofEpochMilli(nowEpochMs).atZone(zone).toLocalDate()
        val at = if (taken.toLocalDate() == today) "a las ${CLOCK.format(taken)}"
            else "del ${DAY.format(taken)} a las ${CLOCK.format(taken)}"
        return "Comida de ${carbsText.replace('.', ',')} g de hidratos $at sin dosis anotada. " +
            "Comprueba si ya te pusiste la insulina. $LIMIT"
    }
}

/**
 * The reminder of a meal noted without a dose on Android (ADR 0086). One evaluation runs on its own worker when Next is
 * opened, after every change of the dose ledger or the meal log, after every reading the Dexcom receiver takes in and
 * when its alarm fires; the rules are [MissedBolusReminder]. The alarm is inexact and needs no extra permission. It is
 * lost when the phone restarts and is set again by the next reading or the next opening of Next, which then shows any
 * notice that fell due in between. A notice is recorded before it is shown, so it is shown at most once per meal.
 * Nothing leaves the phone, nothing is noted in the logs and no dose is computed or suggested: the notice only opens
 * Historial.
 */
internal object MissedBolusNotices {
    const val CHANNEL = "missed-bolus"
    const val ACTION_OPEN = "org.bolusai.next.action.OPEN_MISSED_BOLUS"
    const val ACTION_CHECK = "org.bolusai.next.action.CHECK_MISSED_BOLUS"
    const val ACTION_DISMISS = "org.bolusai.next.action.DISMISS_MISSED_BOLUS"
    const val EXTRA_MEAL = "org.bolusai.next.extra.MISSED_BOLUS_MEAL"
    private const val TAG_PREFIX = "missed-bolus:"
    private const val NOTICE_ID = 86

    private val worker = Executors.newSingleThreadExecutor()

    /** Process-local test seam for the reminder's record; production uses the app database. */
    @Volatile var storeFactory: ((Context) -> MissedBolusStore)? = null

    fun store(context: Context): MissedBolusStore = storeFactory?.invoke(context)
        ?: if (MissedBolusGuard.active) UnavailableMissedBolusStore else SqliteMissedBolusStore(context)

    /** One evaluation off the caller's thread, then the alarm. Never during instrumentation; never throws. */
    fun check(context: Context, done: (() -> Unit)? = null) {
        if (MissedBolusGuard.active) { done?.invoke(); return }
        val app = context.applicationContext
        worker.execute {
            val now = System.currentTimeMillis()
            try {
                run(app, now)
            } catch (_: RuntimeException) {
                // Nothing is claimed; the next run tries again.
                note(app, DiagnosticOutcome.FAILED, "missed_bolus.run_failed", now)
            } finally {
                done?.invoke()
            }
        }
    }

    /** The user swiped a notice away: it is recorded as dismissed. Never during instrumentation; never throws. */
    fun dismiss(context: Context, mealId: String, done: () -> Unit) {
        if (MissedBolusGuard.active) { done(); return }
        val app = context.applicationContext
        worker.execute {
            val now = System.currentTimeMillis()
            try {
                store(app).use { it.mark(mealId, MissedBolusMark.DISMISSED, now) }
                    ?.let { note(app, DiagnosticOutcome.FAILED, it, now) }
            } catch (_: RuntimeException) {
                note(app, DiagnosticOutcome.FAILED, "missed_bolus.dismiss_failed", now)
            } finally {
                done()
            }
        }
    }

    private fun run(app: Context, now: Long) {
        store(app).use { store ->
            val read = store.read()
            if (read is MissedBolusRead.Failed) return note(app, DiagnosticOutcome.FAILED, read.code, now)
            read as MissedBolusRead.Available
            val started = read.startedAtEpochMs ?: now.also { at ->
                store.start(at)?.let { return note(app, DiagnosticOutcome.FAILED, it, now) }
            }
            val meals = MainActivity.mealLogStore(app).use { it.read() }
            val doses = MainActivity.doseLedger(app).use { it.read() }
            when (val decision = MissedBolusReminder.decide(now, started, read.marks, meals, doses)) {
                // Whether a dose was noted cannot be known: nothing is said and what is on screen stays as it is.
                is MissedBolusDecision.Unknown -> note(app, DiagnosticOutcome.SKIPPED, decision.code, now)
                is MissedBolusDecision.Known -> {
                    keepOnly(app, decision.stillMissing)
                    var shown = 0
                    for (meal in decision.notifyNow) {
                        // Recorded before it is shown: a failure after this point never shows it a second time.
                        val failed = store.mark(meal.mealId, MissedBolusMark.NOTIFIED, now)
                        if (failed != null) note(app, DiagnosticOutcome.FAILED, failed, now)
                        else { notify(app, meal, now); shown++ }
                    }
                    schedule(app, decision.nextAlarmEpochMs)
                    if (shown > 0) note(app, DiagnosticOutcome.OK, "missed_bolus.notified", now)
                }
            }
        }
    }

    private fun note(context: Context, outcome: DiagnosticOutcome, code: String, now: Long) {
        TechnicalLog.record(context, DiagnosticSources.MISSED_BOLUS, outcome, code, now)
    }

    private fun checkIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(context, 0,
        Intent(context, MissedBolusReceiver::class.java).setAction(ACTION_CHECK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun schedule(context: Context, at: Long?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        if (at == null) alarms.cancel(checkIntent(context))
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, checkIntent(context))
    }

    /** Withdraws the notices on screen whose meal got a dose, was voided or corrected below the minimum. */
    private fun keepOnly(context: Context, meals: Set<String>) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.activeNotifications.filter { it.notification.channelId == CHANNEL && it.tag?.startsWith(TAG_PREFIX) == true }
            .filter { it.tag.removePrefix(TAG_PREFIX) !in meals }
            .forEach { manager.cancel(it.tag, it.id) }
    }

    private fun notify(context: Context, meal: MissedMeal, now: Long) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, MissedBolusText.CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH).apply { description = MissedBolusText.CHANNEL_ABOUT })
        val open = Intent(context, MainActivity::class.java).setAction(ACTION_OPEN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val dismissed = PendingIntent.getBroadcast(context, meal.mealId.hashCode(),
            Intent(context, MissedBolusReceiver::class.java).setAction(ACTION_DISMISS).putExtra(EXTRA_MEAL, meal.mealId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val text = MissedBolusText.notice(meal.carbsText, meal.takenAtEpochMs, now, ZoneId.systemDefault())
        manager.notify(TAG_PREFIX + meal.mealId, NOTICE_ID, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(MissedBolusText.TITLE)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setDeleteIntent(dismissed)
            .setAutoCancel(true)
            .build())
    }
}

/** Receives only the app's own alarm and the dismissal of its notices: not exported and without an intent filter. */
class MissedBolusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (MissedBolusGuard.active) return
        when (intent.action) {
            MissedBolusNotices.ACTION_CHECK -> {
                val pending = goAsync()
                MissedBolusNotices.check(context) { pending.finish() }
            }
            MissedBolusNotices.ACTION_DISMISS -> {
                val meal = intent.getStringExtra(MissedBolusNotices.EXTRA_MEAL)
                    ?.takeIf { it.length in 1..64 && it.all { c -> c.isLetterOrDigit() || c == '_' || c == '-' } } ?: return
                val pending = goAsync()
                MissedBolusNotices.dismiss(context, meal) { pending.finish() }
            }
        }
    }
}
