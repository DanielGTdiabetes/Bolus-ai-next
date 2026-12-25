package org.bolusai.next.backup

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import org.bolusai.backup.AutoBackupCodes
import org.bolusai.backup.AutoBackupRun
import org.bolusai.backup.AutoBackupSource
import org.bolusai.backup.AutoBackupState
import org.bolusai.backup.AutoBackupStateRead
import org.bolusai.backup.ByteSink
import org.bolusai.backup.ByteSource
import org.bolusai.next.MainActivity
import org.bolusai.next.R
import org.bolusai.next.status.TechnicalLog
import org.bolusai.next.ui.AutoBackupText
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.DiagnosticSources
import java.time.ZoneId
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** What Ajustes → Datos shows of the automatic copy; [read] is null until the first look. */
internal data class AutoBackupView(
    val read: AutoBackupStateRead? = null,
    val working: Boolean = false,
    /** Code of the last button that could not do what it says; the state itself says how a copy ended. */
    val refused: String? = null,
)

/**
 * The automatic daily copy on Android (ADR 0116). Every chance to run (opening Next, a reading the Dexcom receiver has
 * already stored, its own alarm) only queues a look on one worker thread, which ends at once when no copy is due. The
 * alarm is inexact, needs no permission, is lost when the phone restarts and is set again by the next look. Next opens
 * no connection here: it writes the one document the person chose, through the system.
 */
internal object AutoBackups {
    const val CHANNEL = "auto-backup"
    const val ACTION_OPEN = "org.bolusai.next.action.OPEN_AUTO_BACKUP"
    const val ACTION_CHECK = "org.bolusai.next.action.CHECK_AUTO_BACKUP"
    private const val NOTICE_ID = 116

    /** Technical: pause between two read-backs of a slow provider, and how long a restore waits for a copy in progress. */
    private const val READ_BACK_PAUSE_MS = 2_000L
    private const val RESTORE_WAIT_S = 90L

    private val worker = Executors.newSingleThreadExecutor()
    private val restoring = AtomicBoolean(false)

    /** Process-local test seam: a synthetic store, folder and destination. Without it instrumentation runs nothing. */
    @Volatile var portsFactory: ((Context) -> AutoBackupPorts)? = null

    @Volatile var view = AutoBackupView()
        private set

    /** Told, on the worker thread, when [view] changed. */
    @Volatile var changed: (() -> Unit)? = null

    private fun control(app: Context): AutoBackupControl? {
        val ports = portsFactory?.invoke(app) ?: if (LocalBackupGuard.active) return null else real(app)
        return AutoBackupControl(ports, restoring::get) { show(view.copy(working = true)) }
    }

    private fun real(app: Context): AutoBackupPorts {
        val folder = AutoBackupFolder(app.noBackupFilesDir.resolve(AutoBackupFolder.NAME))
        // Built only when a copy is due: a look every five minutes must not open anything else.
        val backups by lazy { LocalBackups(app) }
        val source = object : AutoBackupSource {
            override fun export(sink: ByteSink, createdAtEpochMs: Long) = backups.exportAutomatic(sink, createdAtEpochMs)
            override fun inspect(source: ByteSource) = backups.stores.inspect(source)
        }
        return AutoBackupPorts(FileAutoBackupStateStore(folder), source, FileAutoBackupVault(folder), SystemAutoBackupPlace(app),
            ZoneDays { ZoneId.systemDefault() }, { app.getDatabasePath(FileSwapCommit.JOURNAL).exists() },
            { Thread.sleep(READ_BACK_PAUSE_MS) })
    }

    /** One look off the caller's thread. Never throws. */
    fun check(context: Context, done: (() -> Unit)? = null) = work(context, done) { control, now ->
        note(context, control.run(now), now)
    }

    /** The person chose [address] in the system picker: on, and the copy made now. */
    fun choose(context: Context, address: String, now: Long = System.currentTimeMillis()) = act(context, now) { it.choose(address, now) }

    /** «Reintentar ahora». */
    fun retry(context: Context, now: Long = System.currentTimeMillis()) = act(context, now) { it.run(now, force = true) }

    fun turnOff(context: Context, now: Long = System.currentTimeMillis()) = act(context, now) { control ->
        control.turnOff()?.let { AutoBackupRun.Failed(it) } ?: AutoBackupRun.Off
    }

    /** Reads the state for the screen without making any copy. */
    fun load(context: Context) = work(context, null) { _, _ -> }

    /** What «Estado» reads; it makes no copy and creates no file. */
    fun read(context: Context): AutoBackupStateRead = control(context.applicationContext)?.read()
        ?: AutoBackupStateRead.Failed(LocalBackupGuard.REAL_STORES_DENIED)

    private fun act(context: Context, now: Long, block: (AutoBackupControl) -> AutoBackupRun) {
        show(view.copy(working = true, refused = null))
        work(context, null, now) { control, _ ->
            val run = block(control)
            // A copy that failed is in the state, with its cause and since when; only what never got there is said here.
            val stated = (control.read() as? AutoBackupStateRead.Loaded)?.state?.failure?.code
            show(view.copy(refused = when (run) {
                is AutoBackupRun.Failed -> run.code.takeIf { it != stated }
                is AutoBackupRun.Skipped -> run.code
                else -> null
            }))
            note(context, run, now)
        }
    }

    private fun work(context: Context, done: (() -> Unit)?, at: Long? = null, block: (AutoBackupControl, Long) -> Unit) {
        val app = context.applicationContext
        worker.execute {
            val now = at ?: System.currentTimeMillis()
            var read: AutoBackupStateRead = AutoBackupStateRead.Failed(LocalBackupGuard.REAL_STORES_DENIED)
            try {
                val control = control(app)
                if (control != null) {
                    try { block(control, now) } finally { read = control.read() }
                    if (!LocalBackupGuard.active) {
                        notice(app, control, now)
                        schedule(app, control.nextAlarm(now))
                    }
                }
            } catch (_: Exception) {
                // Nothing is claimed; the next chance tries again.
                TechnicalLog.record(app, DiagnosticSources.AUTO_BACKUP, DiagnosticOutcome.FAILED, AutoBackupCodes.RUN_FAILED, now)
            } finally {
                show(view.copy(read = read, working = false))
                done?.invoke()
            }
        }
    }

    private fun show(next: AutoBackupView) {
        if (next == view) return
        view = next
        changed?.invoke()
    }

    private fun note(context: Context, run: AutoBackupRun, now: Long) {
        val (outcome, code) = when (run) {
            AutoBackupRun.Copied -> DiagnosticOutcome.OK to AutoBackupCodes.DONE
            is AutoBackupRun.Failed -> DiagnosticOutcome.FAILED to run.code
            is AutoBackupRun.Skipped -> DiagnosticOutcome.SKIPPED to run.code
            AutoBackupRun.Off, AutoBackupRun.NotDue -> return
        }
        TechnicalLog.record(context, DiagnosticSources.AUTO_BACKUP, outcome, code, now)
    }

    private fun schedule(context: Context, at: Long?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val check = PendingIntent.getBroadcast(context, 0, Intent(context, AutoBackupReceiver::class.java).setAction(ACTION_CHECK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if (at == null) alarms.cancel(check) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, check)
    }

    private fun notice(context: Context, control: AutoBackupControl, now: Long) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (control.noticeOver(now)) manager.cancel(NOTICE_ID)
        if (!manager.areNotificationsEnabled()) return
        val state: AutoBackupState = control.takeNotice(now) ?: return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, AutoBackupText.NOTICE_TITLE,
            NotificationManager.IMPORTANCE_DEFAULT).apply { description = AutoBackupText.CHANNEL_ABOUT })
        val open = Intent(context, MainActivity::class.java).setAction(ACTION_OPEN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val text = AutoBackupText.notice(state, ZoneId.systemDefault())
        manager.notify(NOTICE_ID, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(AutoBackupText.NOTICE_TITLE)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build())
    }

    /**
     * The automatic copy as a participant of a restore: no copy starts from here on, the one in progress ends first and
     * the choice of this phone is marked; a restore that replaced the files, or may have, leaves it off.
     */
    fun restoreParticipant(context: Context): RestoreParticipant = object : RestoreParticipant {
        private val app = context.applicationContext
        override val id: String get() = AutoBackupText.STORE_ID

        override fun begin(): String? {
            restoring.set(true)
            val mark = worker.submit<String?> { control(app)?.beginRestore() }
            val refused = wait(mark, AutoBackupCodes.RESTORE_BUSY)
            if (refused != null) {
                // Refused while it waited its turn: a late mark would turn the copy off for a restore that never was.
                mark.cancel(false)
                restoring.set(false)
            }
            return refused
        }

        override fun end(restored: Boolean?) {
            try {
                // Not possible now, the mark stays: it keeps the copy off and the next look settles it.
                wait(worker.submit<String?> { control(app)?.endRestore(restored); null }, null)
            } finally {
                restoring.set(false)
            }
        }

        private fun wait(answer: Future<String?>, otherwise: String?): String? = try {
            answer.get(RESTORE_WAIT_S, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            otherwise
        } catch (_: ExecutionException) {
            otherwise
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            otherwise
        }
    }
}

/** Receives only the app's own alarm: not exported and without an intent filter. */
class AutoBackupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (LocalBackupGuard.active || intent.action != AutoBackups.ACTION_CHECK) return
        val pending = goAsync()
        val finished = AtomicBoolean(false)
        val finish = { if (finished.compareAndSet(false, true)) pending.finish() }
        // A slow provider must not hold the broadcasts of Next, among them the readings of Dexcom.
        Handler(Looper.getMainLooper()).postDelayed(finish, HOLD_MS)
        AutoBackups.check(context, finish)
    }

    private companion object {
        /** Technical: the longest this alarm keeps the process awake for the copy; what is left goes on or is retried. */
        const val HOLD_MS = 10_000L
    }
}
