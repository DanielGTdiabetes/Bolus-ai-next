package org.bolusai.next.externalsync

import android.content.Context
import org.bolusai.externalsync.ConnectionCheck
import org.bolusai.externalsync.DeliveryKind
import org.bolusai.externalsync.ExternalSyncCodes
import org.bolusai.externalsync.NightscoutTransport
import org.bolusai.next.backup.RestoreParticipant
import org.bolusai.next.status.TechnicalLog
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.DiagnosticSources
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The external writes on Android (ADR 0092). One pass ([ExternalSyncEngine]) runs on its own worker after every change
 * of the dose ledger, the meal log or the basal log, after every reading the Dexcom receiver takes in (inside the
 * receiver's own time) and when Next is opened; the readings every five minutes are also what brings a delayed retry
 * back (no alarm of its own).
 *
 * Nothing here runs on the main thread, nothing blocks the local path (the logs are written before a pass starts and
 * never by it), nothing is logged except stable codes in the technical log, and during instrumentation nothing runs.
 */
internal object ExternalSync {
    /** Technical: a dose, its meal and its dual plan are noted in quick succession; one pass sees them together. */
    const val DEBOUNCE_MS = 2_000L

    /** Technical: how long a restore waits for a pass in progress to end before it gives up. */
    private const val RESTORE_WAIT_S = 90L

    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private val queued = AtomicBoolean(false)

    /** True while a restore runs in this process: no pass, manual send or retry starts until it ends. */
    private val restoring = AtomicBoolean(false)

    /** Process-local test seams; production uses the app's stores, the Dexcom app and the network. */
    @Volatile var storeFactory: ((Context) -> ExternalSyncStore)? = null
    @Volatile var settingsFactory: ((Context) -> ExternalSettingsStore)? = null
    @Volatile var emitterFactory: ((Context) -> DexcomEventEmitter)? = null
    @Volatile var transportFactory: (() -> NightscoutTransport)? = null
    @Volatile var clock: () -> Long = { System.currentTimeMillis() }

    /** Told after every pass, on the worker, so an open screen reads the outbox again. */
    @Volatile var afterPass: (() -> Unit)? = null

    fun store(context: Context): ExternalSyncStore = storeFactory?.invoke(context)
        ?: if (ExternalSyncGuard.active) UnavailableExternalSyncStore else SqliteExternalSyncStore(context)

    fun settings(context: Context): ExternalSettingsStore = settingsFactory?.invoke(context)
        ?: if (ExternalSyncGuard.active) VolatileExternalSettingsStore() else KeystoreExternalSettingsStore(context)

    private fun emitter(context: Context): DexcomEventEmitter = emitterFactory?.invoke(context) ?: AndroidDexcomEventEmitter(context)
    private fun transport(): NightscoutTransport = transportFactory?.invoke() ?: AndroidNightscoutTransport()

    private fun outboxExists(app: Context): Boolean = storeFactory != null || ExternalSyncGuard.active ||
        app.getDatabasePath(SqliteExternalSyncStore.DATABASE_NAME).exists()

    private fun engine(app: Context) = ExternalSyncEngine(
        settingsStore = settings(app),
        openStore = { store(app) },
        outboxExists = { outboxExists(app) },
        readSources = { now -> ExternalSyncSources.read(app, now) },
        emitter = { emitter(app) },
        transport = ::transport,
        note = { outcome, code, now -> note(app, outcome, code, now) },
        restoring = restoring::get,
    )

    private val instrumented get() = ExternalSyncGuard.active && storeFactory == null

    /** Asks for one pass soon; calls in quick succession run one pass. Never during instrumentation; never throws. */
    fun schedule(context: Context) {
        if (instrumented) return
        val app = context.applicationContext
        if (!queued.compareAndSet(false, true)) return
        try {
            worker.schedule({
                queued.set(false)
                runGuarded(app)
            }, DEBOUNCE_MS, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            queued.set(false)
        }
    }

    /**
     * Runs one pass on the worker now and calls [done] exactly once after it, whatever happens: a receiver that must
     * finish passes `pending.finish()` so the process is kept alive until the outcome of every send is stored.
     */
    fun runNow(context: Context, done: () -> Unit) {
        if (instrumented) { done(); return }
        val app = context.applicationContext
        PassHandOver.run(worker::execute, { runGuarded(app) }, done)
    }

    private fun runGuarded(app: Context) {
        val now = clock()
        try {
            engine(app).pass(now)
        } catch (_: RuntimeException) {
            // Nothing is claimed as sent; the next pass tries again from what is stored.
            note(app, DiagnosticOutcome.FAILED, "external_sync.pass_failed", now)
        } finally {
            afterPass?.invoke()
        }
    }

    private fun manualOnWorker(context: Context, done: (ManualResult) -> Unit, run: (ExternalSyncEngine, Long) -> ManualResult) {
        if (instrumented) { done(ManualResult.Refused(ExternalSyncCodes.UNAVAILABLE_IN_INSTRUMENTATION)); return }
        val app = context.applicationContext
        worker.execute {
            val result = try {
                run(engine(app), clock())
            } catch (_: RuntimeException) {
                ManualResult.Refused("external_sync.pass_failed")
            }
            done(result)
        }
    }

    /** Sends one entry by hand (ADR 0092, owner request of 2026-12-06), then reports the delivery on the worker. */
    fun sendByHand(context: Context, kind: DeliveryKind, eventId: String, done: (ManualResult) -> Unit) =
        manualOnWorker(context, done) { engine, now -> engine.sendByHand(kind, eventId, now) }

    /** «Reintentar» (or, when [acceptDuplicate], «Enviar otra vez aunque pueda quedar repetido»): same key. */
    fun retry(context: Context, key: String, acceptDuplicate: Boolean, done: (ManualResult) -> Unit) =
        manualOnWorker(context, done) { engine, now -> engine.retry(key, acceptDuplicate, now) }

    /** «Probar conexión»: one status request with the typed address and the typed or saved secret; never stored. */
    fun testConnection(context: Context, address: String, typedSecret: String?, done: (ConnectionCheck) -> Unit) {
        val app = context.applicationContext
        worker.execute { done(engine(app).testConnection(address, typedSecret)) }
    }

    /** Runs a read of the screens on the worker, after any pass in progress, so it never sees a pass half written. */
    fun background(block: () -> Unit) = worker.execute(block)

    /** Whether the Dexcom app on this phone can take notes; read off the main thread by the caller. */
    fun dexcomAvailable(context: Context): Boolean = emitter(context.applicationContext).available()

    /**
     * Snapshot of the outbox for the screens, read off the main thread by the caller. A phone where nothing was ever
     * sent has no file, and reading it here never creates one («Estado» looks without creating, ADR 0065).
     */
    fun snapshot(context: Context): ExternalSyncRead {
        val app = context.applicationContext
        if (!outboxExists(app)) return ExternalSyncRead.Available(ExternalSyncSnapshot(emptyMap(), emptySet(), null))
        return store(app).use { it.read() }
    }

    /**
     * The external writes as a participant of a restore (ADR 0092, review S1). Before any file is replaced: no new pass
     * starts, the one in progress ends, and the settings are marked so every switch reads off from then on. After it:
     * a refused restore removes the mark; a restore that replaced the files (or whose end is unknown) turns every
     * switch off and leaves the mark, so the next pass makes the restored outbox safe before anything is sent.
     */
    fun restoreParticipant(context: Context): RestoreParticipant = object : RestoreParticipant {
        private val app = context.applicationContext

        override fun begin(): String? {
            restoring.set(true)
            val drained = try {
                worker.submit {}.get(RESTORE_WAIT_S, TimeUnit.SECONDS)
                null
            } catch (_: TimeoutException) {
                ExternalSyncCodes.RESTORE_BUSY
            } catch (_: ExecutionException) {
                ExternalSyncCodes.RESTORE_BUSY
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                ExternalSyncCodes.RESTORE_BUSY
            } catch (_: RejectedExecutionException) {
                null
            }
            val failed = drained ?: try {
                settings(app).markRestore()?.let { ExternalSyncCodes.RESTORE_MARK_FAILED }
            } catch (_: RuntimeException) {
                ExternalSyncCodes.RESTORE_MARK_FAILED
            }
            if (failed != null) restoring.set(false)
            return failed
        }

        override fun end(restored: Boolean?) {
            try {
                val settings = settings(app)
                if (restored == false) settings.cancelRestore() else settings.switchAllOff()
            } catch (_: RuntimeException) {
                // The mark stays: every switch reads off and the next pass settles the outbox.
            } finally {
                restoring.set(false)
            }
        }
    }

    private fun note(context: Context, outcome: DiagnosticOutcome, code: String, now: Long) {
        TechnicalLog.record(context, DiagnosticSources.EXTERNAL_SYNC, outcome, code, now)
    }
}
