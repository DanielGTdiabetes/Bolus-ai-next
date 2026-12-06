package org.bolusai.next.externalsync

import org.bolusai.externalsync.ConnectionCheck
import org.bolusai.externalsync.Delivery
import org.bolusai.externalsync.DeliveryKind
import org.bolusai.externalsync.DeliveryState
import org.bolusai.externalsync.Destination
import org.bolusai.externalsync.DexcomNote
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
import org.bolusai.externalsync.NsRequest
import org.bolusai.externalsync.SendOutcomes
import org.bolusai.externalsync.SyncSources
import org.bolusai.status.DiagnosticOutcome

/**
 * Hands one pass to a worker for a broadcast receiver that must finish (review M4): [done] runs exactly once, after
 * [work] ended (or failed), or at once when the worker refuses the task, so the receiver never finishes before the
 * outcome of a send is stored and never stays unfinished.
 */
internal object PassHandOver {
    fun run(execute: (Runnable) -> Unit, work: () -> Unit, done: () -> Unit) {
        try {
            execute(Runnable { try { work() } finally { done() } })
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            done()
        }
    }
}

/** Result of a tap on «Enviar a Dexcom», «Enviar a Nightscout» or «Reintentar». */
internal sealed interface ManualResult {
    /** The delivery now (sent, waiting with its cause…); a second tap finds the same one. */
    data class Done(val delivery: Delivery) : ManualResult
    data class Refused(val code: String) : ManualResult
}

/**
 * The external writes without Android (ADR 0092): one pass, a manual send, a retry and the settlement of a restored
 * outbox, over the ports [ExternalSync] builds from the app. Everything runs on the caller's thread (the external-sync
 * worker in the app; the test thread in the JVM tests), so the ordering below is what the tests check:
 *
 * 1. the settings are read; a restore not yet settled makes the outbox safe first, or nothing runs;
 * 2. the outbox is reconciled with the ledgers ([ExternalSyncPlanner]) and stored before anything is sent;
 * 3. each due delivery is written as «sending» before it leaves and its outcome after, so a process killed in between
 *    is found on the next pass (Dexcom: outcome unknown, never re-sent on its own; Nightscout: sent again with the same
 *    body). When a deletion went through, the pass reconciles once more so its replacement can go after it;
 * 4. the Dexcom readings are uploaded to Nightscout when that switch is on.
 */
internal class ExternalSyncEngine(
    private val settingsStore: ExternalSettingsStore,
    private val openStore: () -> ExternalSyncStore,
    /** Whether the outbox file exists; a phone where nothing was ever turned on creates none. */
    private val outboxExists: () -> Boolean,
    private val readSources: (Long) -> Pair<SyncSources, SyncReadings>,
    private val emitter: () -> DexcomEventEmitter,
    private val transport: () -> NightscoutTransport,
    private val note: (DiagnosticOutcome, String, Long) -> Unit,
    /** True while a restore of a copy runs in this process: nothing is read or sent until it ends. */
    private val restoring: () -> Boolean = { false },
) {
    /** Technical margin before a confirmed reading is forgotten: a day beyond the backfill bound. */
    private val forgetMarginMs = 24 * 3_600_000L

    /**
     * The settings to work with, after a pending restore was made safe: every switch off, every delivery not settled
     * when the copy was made moved to «needs the user» ([ExternalSyncPlanner.quarantineRestored]), then the mark
     * removed. Null with the code of what failed; nothing may be sent then.
     */
    private fun settled(nowEpochMs: Long): Pair<ExternalSyncSettings?, String?> {
        if (restoring()) return null to ExternalSyncCodes.RESTORE_PENDING
        val stored = when (val read = settingsStore.read()) {
            is ExternalSettingsRead.Failed -> return null to read.code
            is ExternalSettingsRead.Loaded -> read.stored
        }
        if (!stored.restorePending) return stored.settings to null
        settingsStore.switchAllOff()?.let { return null to it }
        if (outboxExists()) {
            openStore().use { store ->
                val deliveries = when (val read = store.read()) {
                    is ExternalSyncRead.Failed -> return null to read.code
                    is ExternalSyncRead.Available -> read.snapshot.deliveries.values
                }
                store.put(ExternalSyncPlanner.quarantineRestored(deliveries, nowEpochMs))?.let { return null to it }
            }
        }
        settingsStore.clearRestore()?.let { return null to it }
        note(DiagnosticOutcome.OK, ExternalSyncCodes.RESTORED_MAYBE_SENT, nowEpochMs)
        return when (val read = settingsStore.read()) {
            is ExternalSettingsRead.Failed -> null to read.code
            is ExternalSettingsRead.Loaded -> read.stored.settings to null
        }
    }

    fun pass(nowEpochMs: Long) {
        val (settings, failure) = settled(nowEpochMs)
        if (settings == null) return note(DiagnosticOutcome.FAILED, failure!!, nowEpochMs)
        val anySwitch = DeliveryKind.entries.any { settings.enabled(it) } || settings.glucoseActivation != null
        // Never turned on: no file is created and no log is read.
        if (!anySwitch && !outboxExists()) return
        openStore().use { store ->
            val snapshot = when (val read = store.read()) {
                is ExternalSyncRead.Failed -> return note(DiagnosticOutcome.FAILED, read.code, nowEpochMs)
                is ExternalSyncRead.Available -> read.snapshot
            }
            // With every switch off and nothing left open, there is nothing to look at: the logs are not even read.
            if (!anySwitch && snapshot.deliveries.values.none { it.state.open || it.state == DeliveryState.SENDING ||
                    it.state == DeliveryState.WITHDRAWING }) return
            val (sources, readings) = readSources(nowEpochMs)
            var deliveries = snapshot.deliveries
            val sender = Sender(store, settings, nowEpochMs)
            for (round in 0 until ROUNDS) {
                val reconciled = ExternalSyncPlanner.reconcile(nowEpochMs, settings, sources, deliveries)
                if (round == 0) reconciled.unreadable.firstOrNull()?.let { note(DiagnosticOutcome.SKIPPED, it, nowEpochMs) }
                store.put(reconciled.changed)?.let { return note(DiagnosticOutcome.FAILED, it, nowEpochMs) }
                deliveries = deliveries + reconciled.changed.associateBy { it.key }
                sender.deleted = false
                for (due in ExternalSyncPlanner.due(deliveries.values, nowEpochMs, settings, reconciled.blocked)) {
                    val outcome = sender.send(due)
                    deliveries = deliveries + (outcome.key to outcome)
                    if (sender.storeFailed) break
                }
                if (sender.storeFailed || !sender.deleted) break
            }
            sender.outcome()?.let { note(it.first, it.second, nowEpochMs) }
            // A Nightscout that just failed is not asked again for the readings in this pass (it keeps the pass short
            // inside the receiver's time); they wait for the next one.
            if (!sender.nightscoutDown) glucose(store, snapshot, settings, readings, nowEpochMs)
        }
    }

    private fun glucose(store: ExternalSyncStore, snapshot: ExternalSyncSnapshot, settings: ExternalSyncSettings,
                        readings: SyncReadings, nowEpochMs: Long) {
        val activation = settings.glucoseActivation ?: return
        val credentials = settingsStore.credentials() as? NightscoutCredentials.Present
        val pass = GlucoseUploader.run(nowEpochMs, activation, credentials?.address, credentials?.secret, readings.glucose,
            snapshot.uploaded, readings::directionOf, transport())
        val forget = nowEpochMs - GlucoseUpload.BACKFILL_MS - forgetMarginMs
        val record = when (pass) {
            GlucosePass.Off, GlucosePass.NothingPending -> GlucosePassRecord(nowEpochMs, null, 0, null)
            is GlucosePass.Done -> {
                store.uploaded(pass.uploaded, nowEpochMs, forget)?.let { return note(DiagnosticOutcome.FAILED, it, nowEpochMs) }
                GlucosePassRecord(nowEpochMs, null, pass.pending, null)
            }
            is GlucosePass.Failed -> {
                if (pass.confirmed.isNotEmpty()) store.uploaded(pass.confirmed, nowEpochMs, forget)
                note(DiagnosticOutcome.FAILED, pass.code, nowEpochMs)
                GlucosePassRecord(nowEpochMs, pass.code, pass.pending, pass.oldestPendingEpochMs)
            }
        }
        store.glucosePass(record)?.let { note(DiagnosticOutcome.FAILED, it, nowEpochMs) }
    }

    /** Sends one entry by hand (ADR 0092, owner request of 2026-12-06). */
    fun sendByHand(kind: DeliveryKind, eventId: String, nowEpochMs: Long): ManualResult =
        manual(nowEpochMs) { settings, sources, existing ->
            ExternalSyncPlanner.requestManual(kind, eventId, nowEpochMs, settings, sources, existing)
        }

    /** «Reintentar», or «Enviar otra vez aunque pueda quedar repetido» when [acceptDuplicate]. */
    fun retry(key: String, acceptDuplicate: Boolean, nowEpochMs: Long): ManualResult =
        manual(nowEpochMs) { settings, sources, existing ->
            ExternalSyncPlanner.retry(key, nowEpochMs, settings, sources, existing, acceptDuplicate)
        }

    private fun manual(nowEpochMs: Long,
                       request: (ExternalSyncSettings, SyncSources, Map<String, Delivery>) -> ManualOutcome): ManualResult {
        val (settings, failure) = settled(nowEpochMs)
        if (settings == null) return ManualResult.Refused(failure!!)
        openStore().use { store ->
            val existing = when (val read = store.read()) {
                is ExternalSyncRead.Failed -> return ManualResult.Refused(read.code)
                is ExternalSyncRead.Available -> read.snapshot.deliveries
            }
            val (sources, _) = readSources(nowEpochMs)
            val delivery = when (val outcome = request(settings, sources, existing)) {
                is ManualOutcome.Refused -> return ManualResult.Refused(outcome.code)
                is ManualOutcome.Existing -> return ManualResult.Done(outcome.delivery)
                is ManualOutcome.Created -> outcome.delivery
            }
            store.put(listOf(delivery))?.let { return ManualResult.Refused(it) }
            return ManualResult.Done(Sender(store, settings, nowEpochMs).send(delivery))
        }
    }

    /** «Probar conexión»: one status request with the typed address and the typed or saved secret; never stored. */
    fun testConnection(address: String, typedSecret: String?): ConnectionCheck {
        val parsed = NightscoutAddress.parse(address) ?: return ConnectionCheck.Failed(ExternalSyncCodes.NS_URL_INVALID, null)
        val secret = typedSecret?.takeIf { it.isNotEmpty() }
            ?: (settingsStore.credentials() as? NightscoutCredentials.Present)?.secret
            ?: return ConnectionCheck.Failed(ExternalSyncCodes.NS_NOT_CONFIGURED, null)
        return try {
            ConnectionCheck.of(transport().send(NightscoutRequests.status(parsed, secret)))
        } catch (_: RuntimeException) {
            ConnectionCheck.Failed(ExternalSyncCodes.NS_UNREACHABLE, "io")
        }
    }

    /**
     * Sends due deliveries one by one, storing «sending» before and the outcome after. It checks the switch of every
     * delivery itself, whatever the planner said (defence in depth: nothing leaves with its switch off). After
     * Nightscout fails to answer, is down (5xx) or asks to wait (429) once, the other Nightscout deliveries of the pass
     * wait for the next one.
     */
    private inner class Sender(private val store: ExternalSyncStore, private val settings: ExternalSyncSettings,
                               private val now: Long) {
        /** Nightscout did not answer, is down or asked to wait: nothing more goes to it in this pass. */
        var nightscoutDown = false
            private set
        private var credentials: NightscoutCredentials? = null
        private var sent = 0
        private var failed: String? = null

        /** A deletion went through in this round: its replacement may now be due. */
        var deleted = false

        /** An outcome could not be stored: the pass stops sending. */
        var storeFailed = false
            private set

        fun outcome(): Pair<DiagnosticOutcome, String>? = when {
            failed != null -> DiagnosticOutcome.FAILED to failed!!
            sent > 0 -> DiagnosticOutcome.OK to "external_sync.sent"
            else -> null
        }

        fun send(delivery: Delivery): Delivery {
            if (!settings.canSend(delivery.kind)) return delivery
            return when (delivery.kind.destination) {
                Destination.DEXCOM -> dexcom(delivery)
                Destination.NIGHTSCOUT -> nightscout(delivery)
            }
        }

        private fun record(delivery: Delivery): Boolean {
            val code = store.put(listOf(delivery)) ?: return true
            failed = code
            storeFailed = true
            return false
        }

        private fun dexcom(delivery: Delivery): Delivery {
            if (delivery.state != DeliveryState.PENDING && delivery.state != DeliveryState.RETRY) return delivery
            val note = delivery.payload?.let(DexcomNote::parse) ?: return delivery
            val emitter = emitter()
            if (!emitter.available()) return SendOutcomes.dexcomUnavailable(delivery, now).also { record(it) }
            val sending = SendOutcomes.sending(delivery, now)
            if (!record(sending)) return delivery
            val outcome = when (val emission = emitter.emit(note)) {
                DexcomEmission.Sent -> SendOutcomes.dexcomSent(sending, now).also { sent++ }
                DexcomEmission.ReceiverUnavailable -> SendOutcomes.dexcomUnavailable(sending, now)
                is DexcomEmission.Failed -> SendOutcomes.dexcomFailed(sending, emission.cause, now)
                    .also { failed = ExternalSyncCodes.DEXCOM_BROADCAST_FAILED }
            }
            // If this write fails, «sending» stays stored and the next pass reads it as an unknown outcome.
            record(outcome)
            return outcome
        }

        private fun credentials(): NightscoutCredentials.Present? {
            val known = credentials ?: settingsStore.credentials().also { credentials = it }
            if (known is NightscoutCredentials.Failed) failed = known.code
            return known as? NightscoutCredentials.Present
        }

        private fun nightscout(delivery: Delivery): Delivery {
            if (nightscoutDown) return delivery
            val (address, secret) = credentials() ?: return delivery
            var current = delivery
            if (current.state == DeliveryState.WITHDRAWING) {
                val remoteId = current.remoteId ?: return SendOutcomes.withoutRemoteId(current, now).also { record(it) }
                val exchange = exchange(NightscoutRequests.deleteTreatment(address, secret, remoteId))
                current = SendOutcomes.nightscoutDeleted(current, exchange, now)
                if (!record(current)) return current
                // A failed deletion stays a barrier: nothing replaces it in Nightscout until it goes through.
                if (current.state == DeliveryState.WITHDRAWING) return current.also { it.code?.let { code -> failed = code } }
                deleted = true
                if (current.state != DeliveryState.PENDING || nightscoutDown) return current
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

        private fun exchange(request: NsRequest): NsExchange {
            val exchange = try {
                transport().send(request)
            } catch (_: RuntimeException) {
                NsExchange.Unreachable("io")
            }
            if (exchange is NsExchange.TimedOut || exchange is NsExchange.Unreachable ||
                (exchange is NsExchange.Answered && (exchange.status == 408 || exchange.status == 429 || exchange.status in 500..599))) {
                nightscoutDown = true
            }
            return exchange
        }
    }

    private companion object {
        /** A pass reconciles at most twice: once, and once more after a deletion so its replacement can follow. */
        const val ROUNDS = 2
    }
}
