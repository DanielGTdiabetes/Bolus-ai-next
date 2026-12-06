package org.bolusai.next.externalsync

import android.content.Context
import org.bolusai.externalsync.ConnectionCheck
import org.bolusai.externalsync.Delivery
import org.bolusai.externalsync.DeliveryKind
import org.bolusai.externalsync.DeliveryState
import org.bolusai.externalsync.DexcomNote
import org.bolusai.externalsync.Destination
import org.bolusai.externalsync.ExternalSyncCodes
import org.bolusai.externalsync.ExternalSyncPlanner
import org.bolusai.externalsync.ExternalSyncSettings
import org.bolusai.externalsync.GlucosePass
import org.bolusai.externalsync.GlucoseUpload
import org.bolusai.externalsync.GlucoseUploader
import org.bolusai.externalsync.ManualOutcome
import org.bolusai.externalsync.NightscoutAddress
import org.bolusai.externalsync.NightscoutRequests
import org.bolusai.externalsync.NightscoutTransport
import org.bolusai.externalsync.NsExchange
import org.bolusai.externalsync.SendOutcomes
import org.bolusai.externalsync.SyncSources
import org.bolusai.next.status.TechnicalLog
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.DiagnosticSources
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Result of a tap on «Enviar a Dexcom», «Enviar a Nightscout» or «Reintentar». */
internal sealed interface ManualResult {
    /** The delivery now (sent, waiting with its cause…); a second tap finds the same one. */
    data class Done(val delivery: Delivery) : ManualResult
    data class Refused(val code: String) : ManualResult
}

/**
 * The external writes on Android (ADR 0092). One pass runs on its own worker after every change of the dose ledger,
 * the meal log or the basal log, after every reading the Dexcom receiver takes in and when Next is opened; the readings
 * every five minutes are also what brings a delayed retry back (no alarm of its own). A pass:
 *
 * 1. reads the switches, the outbox and, read-only, the logs and the readings;
 * 2. reconciles the outbox with them ([ExternalSyncPlanner]) and stores the result before sending anything;
 * 3. sends what is due, each delivery written as «sending» first and its outcome after, so a process killed in between
 *    is found on the next pass (Dexcom: outcome unknown, never re-sent on its own; Nightscout: sent again with the same
 *    body, which Nightscout keeps once by its `created_at` and `eventType`);
 * 4. uploads the Dexcom readings to Nightscout when that switch is on.
 *
 * Nothing here runs on the main thread, nothing blocks the local path (the logs are written before a pass starts and
 * never by it), nothing is logged except stable codes in the technical log, and during instrumentation nothing runs.
 */
internal object ExternalSync {
    /** Technical: a dose, its meal and its dual plan are noted in quick succession; one pass sees them together. */
    const val DEBOUNCE_MS = 2_000L

    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private val queued = AtomicBoolean(false)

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

    /** Asks for one pass soon; calls in quick succession run one pass. Never during instrumentation; never throws. */
    fun schedule(context: Context) {
        if (ExternalSyncGuard.active && storeFactory == null) return
        val app = context.applicationContext
        if (!queued.compareAndSet(false, true)) return
        worker.schedule({
            queued.set(false)
            runGuarded(app)
        }, DEBOUNCE_MS, TimeUnit.MILLISECONDS)
    }

    /** Runs one pass on the worker and calls [done] after it, for a receiver that must finish. */
    fun runNow(context: Context, done: (() -> Unit)? = null) {
        if (ExternalSyncGuard.active && storeFactory == null) { done?.invoke(); return }
        val app = context.applicationContext
        worker.execute {
            try { runGuarded(app) } finally { done?.invoke() }
        }
    }

    private fun runGuarded(app: Context) {
        val now = clock()
        try {
            pass(app, now)
        } catch (_: RuntimeException) {
            // Nothing is claimed as sent; the next pass tries again from what is stored.
            note(app, DiagnosticOutcome.FAILED, "external_sync.pass_failed", now)
        } finally {
            afterPass?.invoke()
        }
    }

    /** Sends one entry by hand (ADR 0092, owner request of 2026-12-06), then reports the delivery on the worker. */
    fun sendByHand(context: Context, kind: DeliveryKind, eventId: String, done: (ManualResult) -> Unit) {
        if (ExternalSyncGuard.active && storeFactory == null) {
            done(ManualResult.Refused(ExternalSyncCodes.UNAVAILABLE_IN_INSTRUMENTATION)); return
        }
        val app = context.applicationContext
        worker.execute {
            val now = clock()
            val result = try {
                manual(app, now) { settings, sources, existing ->
                    ExternalSyncPlanner.requestManual(kind, eventId, now, settings, sources, existing)
                }
            } catch (_: RuntimeException) {
                ManualResult.Refused("external_sync.pass_failed")
            }
            done(result)
        }
    }

    /** «Reintentar» on a delivery that waits, failed or needs attention: same key, sent again now. */
    fun retry(context: Context, key: String, done: (ManualResult) -> Unit) {
        if (ExternalSyncGuard.active && storeFactory == null) {
            done(ManualResult.Refused(ExternalSyncCodes.UNAVAILABLE_IN_INSTRUMENTATION)); return
        }
        val app = context.applicationContext
        worker.execute {
            val now = clock()
            val result = try {
                manual(app, now) { _, _, existing ->
                    val delivery = existing[key] ?: return@manual ManualOutcome.Refused(ExternalSyncCodes.ENTRY_NOT_FOUND)
                    ExternalSyncPlanner.retry(delivery, now)?.let { ManualOutcome.Created(it) }
                        ?: ManualOutcome.Refused(ExternalSyncCodes.NOT_RETRYABLE)
                }
            } catch (_: RuntimeException) {
                ManualResult.Refused("external_sync.pass_failed")
            }
            done(result)
        }
    }

    /** «Probar conexión»: one status request with the typed address and the typed or saved secret; never stored. */
    fun testConnection(context: Context, address: String, typedSecret: String?, done: (ConnectionCheck) -> Unit) {
        val app = context.applicationContext
        worker.execute {
            val parsed = NightscoutAddress.parse(address)
            val secret = typedSecret?.takeIf { it.isNotEmpty() }
                ?: (settings(app).credentials() as? NightscoutCredentials.Present)?.secret
            val result = when {
                parsed == null -> ConnectionCheck.Failed(ExternalSyncCodes.NS_URL_INVALID, null)
                secret == null -> ConnectionCheck.Failed(ExternalSyncCodes.NS_NOT_CONFIGURED, null)
                else -> try {
                    ConnectionCheck.of(transport().send(NightscoutRequests.status(parsed, secret)))
                } catch (_: RuntimeException) {
                    ConnectionCheck.Failed(ExternalSyncCodes.NS_UNREACHABLE, "io")
                }
            }
            done(result)
        }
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
        if (storeFactory == null && !ExternalSyncGuard.active && !app.getDatabasePath(SqliteExternalSyncStore.DATABASE_NAME).exists()) {
            return ExternalSyncRead.Available(ExternalSyncSnapshot(emptyMap(), emptySet(), null))
        }
        return store(app).use { it.read() }
    }

    private fun manual(app: Context, now: Long,
                       request: (ExternalSyncSettings, SyncSources, Map<String, Delivery>) -> ManualOutcome): ManualResult {
        val settings = when (val read = settings(app).read()) {
            is ExternalSettingsRead.Failed -> return ManualResult.Refused(read.code)
            is ExternalSettingsRead.Loaded -> read.stored.settings
        }
        store(app).use { store ->
            val existing = when (val read = store.read()) {
                is ExternalSyncRead.Failed -> return ManualResult.Refused(read.code)
                is ExternalSyncRead.Available -> read.snapshot.deliveries
            }
            val (sources, _) = ExternalSyncSources.read(app, now)
            val delivery = when (val outcome = request(settings, sources, existing)) {
                is ManualOutcome.Refused -> return ManualResult.Refused(outcome.code)
                is ManualOutcome.Existing -> return ManualResult.Done(outcome.delivery)
                is ManualOutcome.Created -> outcome.delivery
            }
            store.put(listOf(delivery))?.let { return ManualResult.Refused(it) }
            val sent = Sender(app, store, now).send(delivery)
            return ManualResult.Done(sent)
        }
    }

    private fun pass(app: Context, now: Long) {
        val settings = when (val read = settings(app).read()) {
            is ExternalSettingsRead.Failed -> return note(app, DiagnosticOutcome.FAILED, read.code, now)
            is ExternalSettingsRead.Loaded -> read.stored.settings
        }
        val anySwitch = DeliveryKind.entries.any { settings.enabled(it) } || settings.glucoseActivation != null
        // Never turned on: no file is created and no log is read.
        if (!anySwitch && storeFactory == null && !app.getDatabasePath(SqliteExternalSyncStore.DATABASE_NAME).exists()) return
        store(app).use { store ->
            val snapshot = when (val read = store.read()) {
                is ExternalSyncRead.Failed -> return note(app, DiagnosticOutcome.FAILED, read.code, now)
                is ExternalSyncRead.Available -> read.snapshot
            }
            // With every switch off and nothing left open, there is nothing to look at: the logs are not even read.
            if (!anySwitch && snapshot.deliveries.values.none { it.state.open || it.state == DeliveryState.SENDING ||
                    it.state == DeliveryState.WITHDRAWING }) return
            val (sources, readings) = ExternalSyncSources.read(app, now)
            val reconciled = ExternalSyncPlanner.reconcile(now, settings, sources, snapshot.deliveries)
            reconciled.unreadable.firstOrNull()?.let { note(app, DiagnosticOutcome.SKIPPED, it, now) }
            store.put(reconciled.changed)?.let { return note(app, DiagnosticOutcome.FAILED, it, now) }
            val deliveries = snapshot.deliveries + reconciled.changed.associateBy { it.key }
            val sender = Sender(app, store, now)
            ExternalSyncPlanner.due(deliveries.values, now).forEach { sender.send(it) }
            sender.outcome()?.let { note(app, it.first, it.second, now) }
            glucose(app, store, snapshot, settings, readings, now)
        }
    }

    private fun glucose(app: Context, store: ExternalSyncStore, snapshot: ExternalSyncSnapshot, settings: ExternalSyncSettings,
                        readings: SyncReadings, now: Long) {
        val activation = settings.glucoseActivation ?: return
        val credentials = settings(app).credentials() as? NightscoutCredentials.Present
        val pass = GlucoseUploader.run(now, activation, credentials?.address, credentials?.secret, readings.glucose,
            snapshot.uploaded, readings::directionOf, transport())
        val forget = now - GlucoseUpload.BACKFILL_MS - FORGET_MARGIN_MS
        val record = when (pass) {
            GlucosePass.Off, GlucosePass.NothingPending -> GlucosePassRecord(now, null, 0, null)
            is GlucosePass.Done -> {
                store.uploaded(pass.uploaded, now, forget)?.let { return note(app, DiagnosticOutcome.FAILED, it, now) }
                GlucosePassRecord(now, null, pass.pending, null)
            }
            is GlucosePass.Failed -> {
                if (pass.confirmed.isNotEmpty()) store.uploaded(pass.confirmed, now, forget)
                note(app, DiagnosticOutcome.FAILED, pass.code, now)
                GlucosePassRecord(now, pass.code, pass.pending, pass.oldestPendingEpochMs)
            }
        }
        store.glucosePass(record)?.let { note(app, DiagnosticOutcome.FAILED, it, now) }
    }

    /** Technical margin before a confirmed reading is forgotten: a day beyond the backfill bound. */
    private const val FORGET_MARGIN_MS = 24 * 3_600_000L

    /**
     * Sends due deliveries one by one, storing «sending» before and the outcome after. After Nightscout fails to answer
     * once, the other Nightscout deliveries of the pass wait for the next one (no burst against a server that is down).
     */
    private class Sender(private val app: Context, private val store: ExternalSyncStore, private val now: Long) {
        private var nightscoutDown = false
        private var credentials: NightscoutCredentials? = null
        private var sent = 0
        private var failed: String? = null

        fun outcome(): Pair<DiagnosticOutcome, String>? = when {
            failed != null -> DiagnosticOutcome.FAILED to failed!!
            sent > 0 -> DiagnosticOutcome.OK to "external_sync.sent"
            else -> null
        }

        fun send(delivery: Delivery): Delivery = when (delivery.kind.destination) {
            Destination.DEXCOM -> dexcom(delivery)
            Destination.NIGHTSCOUT -> nightscout(delivery)
        }

        private fun record(delivery: Delivery): Boolean {
            val code = store.put(listOf(delivery)) ?: return true
            failed = code
            return false
        }

        private fun dexcom(delivery: Delivery): Delivery {
            if (delivery.state != DeliveryState.PENDING && delivery.state != DeliveryState.RETRY) return delivery
            val note = delivery.payload?.let(DexcomNote::parse) ?: return delivery
            val emitter = emitter(app)
            if (!emitter.available()) return SendOutcomes.dexcomUnavailable(delivery, now).also { record(it) }
            val sending = SendOutcomes.sending(delivery, now)
            if (!record(sending)) return delivery
            val outcome = when (val emission = emitter.emit(note)) {
                DexcomEmission.Sent -> SendOutcomes.dexcomSent(sending, now).also { sent++ }
                DexcomEmission.ReceiverUnavailable -> SendOutcomes.dexcomUnavailable(sending, now)
                is DexcomEmission.Failed -> SendOutcomes.dexcomFailed(sending, emission.cause, now)
                    .also { failed = ExternalSyncCodes.DEXCOM_BROADCAST_FAILED }
            }
            record(outcome)
            return outcome
        }

        private fun credentials(): NightscoutCredentials.Present? {
            val known = credentials ?: settings(app).credentials().also { credentials = it }
            if (known is NightscoutCredentials.Failed) failed = known.code
            return known as? NightscoutCredentials.Present
        }

        private fun nightscout(delivery: Delivery): Delivery {
            if (nightscoutDown) return delivery
            val (address, secret) = credentials() ?: return delivery
            var current = delivery
            if (current.state == DeliveryState.WITHDRAWING) {
                val remoteId = current.remoteId
                if (remoteId == null) return SendOutcomes.withoutRemoteId(current, now).also { record(it) }
                val exchange = exchange(NightscoutRequests.deleteTreatment(address, secret, remoteId))
                current = SendOutcomes.nightscoutDeleted(current, exchange, now)
                if (!record(current)) return current
                if (current.state != DeliveryState.PENDING) return current
            }
            if (current.state != DeliveryState.PENDING && current.state != DeliveryState.RETRY) return current
            val body = current.payload ?: return current
            val sending = SendOutcomes.sending(current, now)
            if (!record(sending)) return current
            val outcome = SendOutcomes.nightscoutPosted(sending, exchange(NightscoutRequests.postTreatment(address, secret, body)), now)
            if (outcome.state == DeliveryState.SENT) sent++ else outcome.code?.let { failed = it }
            record(outcome)
            return outcome
        }

        private fun exchange(request: org.bolusai.externalsync.NsRequest): NsExchange {
            val exchange = try {
                transport().send(request)
            } catch (_: RuntimeException) {
                NsExchange.Unreachable("io")
            }
            if (exchange is NsExchange.TimedOut || exchange is NsExchange.Unreachable) nightscoutDown = true
            return exchange
        }
    }

    private fun note(context: Context, outcome: DiagnosticOutcome, code: String, now: Long) {
        TechnicalLog.record(context, DiagnosticSources.EXTERNAL_SYNC, outcome, code, now)
    }
}
