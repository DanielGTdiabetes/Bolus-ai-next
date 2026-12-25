package org.bolusai.next.externalsync

import org.bolusai.backup.BackupHeader
import org.bolusai.backup.BackupSummary
import org.bolusai.backup.RestoreOutcome
import org.bolusai.externalsync.BasalEntriesRead
import org.bolusai.externalsync.Delivery
import org.bolusai.externalsync.DeliveryKind
import org.bolusai.externalsync.DeliveryState
import org.bolusai.externalsync.DexcomContract
import org.bolusai.externalsync.DexcomNote
import org.bolusai.externalsync.ExternalSyncCodes
import org.bolusai.externalsync.ExternalSyncSettings
import org.bolusai.externalsync.GlucoseRead
import org.bolusai.externalsync.GlucoseReading
import org.bolusai.externalsync.NightscoutAddress
import org.bolusai.externalsync.NightscoutTransport
import org.bolusai.externalsync.NsExchange
import org.bolusai.externalsync.NsRequest
import org.bolusai.externalsync.SyncSources
import org.bolusai.externalsync.WriteSwitch
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.DualPlanRead
import org.bolusai.insulin.DualPlanState
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.LedgerState
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealLogState
import org.bolusai.next.backup.GuardedRestore
import org.bolusai.next.backup.RestoreParticipant
import org.bolusai.next.ui.EntryAction
import org.bolusai.next.ui.ExternalSyncTargets
import org.bolusai.next.ui.ExternalSyncText
import org.bolusai.next.ui.NightscoutForm
import org.bolusai.next.ui.SlotGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * ADR 0092, review of the external writes: the sender's order and crash recovery, the restore, the switch, the
 * deletion barrier and the unreadable sources, through the seams of [ExternalSyncEngine]. Synthetic data only; no
 * network, no broadcast: the transport and the emitter are fakes.
 */
class ExternalSyncEngineTest {
    private val t0 = 1_782_388_800_000L // 2026-06-25T12:00:00Z
    private val min = 60_000L
    private val secret = "synthetic-test-secret"
    private val address = "https://ns.example.test"

    private val allOn = ExternalSyncSettings(dexcom = WriteSwitch(true, t0), dexcomRapid = WriteSwitch(true, t0),
        dexcomBasal = WriteSwitch(true, t0), dexcomCarbs = WriteSwitch(true, t0),
        nightscoutTreatments = WriteSwitch(true, t0), nightscoutGlucose = WriteSwitch.OFF, nightscoutConfigured = true)
    private val dexcomOnly = allOn.copy(nightscoutTreatments = WriteSwitch.OFF)
    private val nsOnly = allOn.copy(dexcom = WriteSwitch.OFF)

    private fun dose(id: String, units: String, at: Long, replaces: String? = null) =
        DoseEvent.Dose(id, at, "test", units, DoseOrigin.USER_NOTE, null, occurredAtEpochMs = at, replacesEventId = replaces)

    private fun meal(id: String, carbs: String, at: Long) =
        MealEvent.Meal(id, at, "test", carbs, null, null, null, null, null, occurredAtEpochMs = at)

    private fun sources(doses: List<DoseEvent.Dose> = emptyList(), voided: List<DoseEvent.Dose> = emptyList(),
                        replaced: List<DoseEvent.Dose> = emptyList(), meals: List<MealEvent.Meal> = emptyList(),
                        doseRead: LedgerRead? = null, readings: List<GlucoseReading> = listOf(GlucoseReading(t0 - 2 * min, 123))) =
        SyncSources(doseRead ?: LedgerRead.Available(LedgerState(t0 - 86_400_000L, doses, voided, replaced)),
            MealLogRead.Available(MealLogState(t0 - 86_400_000L, meals, emptyList(), emptyList())),
            DualPlanRead.Available(DualPlanState(emptyList())), BasalEntriesRead.Available(emptyList(), emptyList(), emptyList()),
            GlucoseRead.Available(readings))

    /** An outbox in memory with the schema's check on the instants; it can fail the writes a test chooses. */
    private class MemoryStore : ExternalSyncStore {
        val rows = LinkedHashMap<String, Delivery>()
        val writes = mutableListOf<Pair<String, DeliveryState>>()
        var failWhen: (Delivery) -> Boolean = { false }
        var readFailure: String? = null

        override fun read(): ExternalSyncRead = readFailure?.let { ExternalSyncRead.Failed(it) }
            ?: ExternalSyncRead.Available(ExternalSyncSnapshot(LinkedHashMap(rows), emptySet(), null))

        override fun put(deliveries: Collection<Delivery>): String? {
            if (deliveries.any(failWhen)) return ExternalSyncCodes.STORE_WRITE_FAILED
            for (delivery in deliveries) {
                val row = delivery.copy(updatedAtEpochMs = ExternalSyncRows.updatedAt(delivery))
                // `updated_at_ms >= created_at_ms` of the schema: a refused row fails the whole write.
                if (row.updatedAtEpochMs < row.createdAtEpochMs) return ExternalSyncCodes.STORE_WRITE_FAILED
            }
            deliveries.forEach { rows[it.key] = it.copy(updatedAtEpochMs = ExternalSyncRows.updatedAt(it)); writes += it.key to it.state }
            return null
        }

        override fun uploaded(readings: Collection<GlucoseReading>, atEpochMs: Long, forgetBeforeEpochMs: Long): String? = null
        override fun glucosePass(record: GlucosePassRecord): String? = null
        override fun close() = Unit
    }

    /** Records each note and the stored state of its delivery at the moment it leaves. */
    private class RecordingEmitter(private val store: MemoryStore, private val key: (DexcomNote) -> String) : DexcomEventEmitter {
        val emitted = mutableListOf<DexcomNote>()
        val storedAtEmit = mutableListOf<DeliveryState?>()
        var crash = false
        override fun available() = true
        override fun emit(note: DexcomNote): DexcomEmission {
            storedAtEmit += store.rows[key(note)]?.state
            emitted += note
            if (crash) throw IllegalStateException("process died")
            return DexcomEmission.Sent
        }
    }

    private class FakeTransport(private val store: MemoryStore, private val answer: (NsRequest) -> NsExchange) : NightscoutTransport {
        val requests = mutableListOf<String>()
        val storedAtSend = mutableListOf<List<DeliveryState>>()
        override fun send(request: NsRequest): NsExchange {
            requests += "${request.method} ${request.pathAndQuery}"
            storedAtSend += store.rows.values.map { it.state }
            return answer(request)
        }
    }

    private val notes = mutableListOf<String>()

    private fun engine(settings: ExternalSettingsStore, store: MemoryStore, read: () -> SyncSources,
                       emitter: DexcomEventEmitter = RecordingEmitter(store) { "" },
                       transport: NightscoutTransport = FakeTransport(store) { fail("no request expected"); NsExchange.TimedOut },
                       restoring: () -> Boolean = { false }) = ExternalSyncEngine(
        settingsStore = settings, openStore = { store }, outboxExists = { true },
        readSources = { _ -> read().let { it to SyncReadings(it.glucose, null, null) } },
        emitter = { emitter }, transport = { transport }, note = { _, code, _ -> notes += code }, restoring = restoring)

    private fun settings(on: ExternalSyncSettings, restorePending: Boolean = false) =
        VolatileExternalSettingsStore(StoredExternalSettings(on, address, true, restorePending), secret)

    private val rapid = Delivery.key(DeliveryKind.DEXCOM_RAPID, "d")
    private val ns = Delivery.key(DeliveryKind.NIGHTSCOUT_TREATMENT, "d")

    // The sender ------------------------------------------------------------------------------------------------------

    @Test
    fun `a note is stored as sending before it leaves and as sent after`() {
        val store = MemoryStore()
        val emitter = RecordingEmitter(store) { rapid }
        engine(settings(dexcomOnly), store, { sources(doses = listOf(dose("d", "1", t0))) }, emitter).pass(t0 + min)
        assertEquals(1, emitter.emitted.size)
        assertEquals(listOf(DeliveryState.SENDING), emitter.storedAtEmit)
        assertEquals(listOf(DeliveryState.PENDING, DeliveryState.SENDING, DeliveryState.SENT),
            store.writes.filter { it.first == rapid }.map { it.second })
    }

    @Test
    fun `a lost outcome write is recovered as unknown and never sent again on its own`() {
        val store = MemoryStore().apply { failWhen = { it.state == DeliveryState.SENT } }
        val emitter = RecordingEmitter(store) { rapid }
        val read = { sources(doses = listOf(dose("d", "1", t0))) }
        engine(settings(dexcomOnly), store, read, emitter).pass(t0 + min)
        assertEquals(DeliveryState.SENDING, store.rows.getValue(rapid).state)
        store.failWhen = { false }
        engine(settings(dexcomOnly), store, read, emitter).pass(t0 + 2 * min)
        assertEquals(DeliveryState.ATTENTION, store.rows.getValue(rapid).state)
        assertEquals(ExternalSyncCodes.DEXCOM_OUTCOME_UNKNOWN, store.rows.getValue(rapid).code)
        engine(settings(dexcomOnly), store, read, emitter).pass(t0 + 3 * min)
        assertEquals(ManualResult.Refused(ExternalSyncCodes.DUPLICATE_NEEDS_CONFIRMATION),
            engine(settings(dexcomOnly), store, read, emitter).retry(rapid, acceptDuplicate = false, t0 + 4 * min))
        assertEquals(1, emitter.emitted.size)
        // Only the explicit «Enviar otra vez aunque pueda quedar repetido» sends it again.
        val again = engine(settings(dexcomOnly), store, read, emitter).retry(rapid, acceptDuplicate = true, t0 + 5 * min)
        assertEquals(DeliveryState.SENT, (again as ManualResult.Done).delivery.state)
        assertEquals(2, emitter.emitted.size)
    }

    @Test
    fun `a process that dies while sending leaves sending, found later as unknown and never re-sent`() {
        val store = MemoryStore()
        val emitter = RecordingEmitter(store) { rapid }.apply { crash = true }
        val read = { sources(doses = listOf(dose("d", "1", t0))) }
        try {
            engine(settings(dexcomOnly), store, read, emitter).pass(t0 + min)
            fail("the emitter died")
        } catch (_: IllegalStateException) {
        }
        assertEquals(DeliveryState.SENDING, store.rows.getValue(rapid).state)
        emitter.crash = false
        engine(settings(dexcomOnly), store, read, emitter).pass(t0 + 2 * min)
        assertEquals(ExternalSyncCodes.DEXCOM_OUTCOME_UNKNOWN, store.rows.getValue(rapid).code)
        assertEquals(1, emitter.emitted.size)
    }

    @Test
    fun `a nightscout post is stored as sending before the request`() {
        val store = MemoryStore()
        val transport = FakeTransport(store) { NsExchange.Answered(200, "[{\"_id\":\"abc123\"}]") }
        engine(settings(nsOnly), store, { sources(doses = listOf(dose("d", "1", t0))) }, transport = transport).pass(t0 + min)
        assertEquals(listOf("POST /api/v1/treatments"), transport.requests)
        assertEquals(listOf(listOf(DeliveryState.SENDING)), transport.storedAtSend)
        assertEquals("abc123", store.rows.getValue(ns).remoteId)
    }

    // S2: the switch, in the sender too --------------------------------------------------------------------------------

    @Test
    fun `with the switch off nothing reaches nightscout, not even a deletion or a retry that may duplicate`() {
        val store = MemoryStore()
        store.rows[ns] = Delivery(ns, DeliveryKind.NIGHTSCOUT_TREATMENT, "d", t0, DeliveryState.SENT, payload = "[]",
            sentPayload = "[]", remoteId = "abc123", createdAtEpochMs = t0, updatedAtEpochMs = t0)
        val retry = Delivery.key(DeliveryKind.NIGHTSCOUT_TREATMENT, "e")
        store.rows[retry] = Delivery(retry, DeliveryKind.NIGHTSCOUT_TREATMENT, "e", t0, DeliveryState.RETRY,
            code = ExternalSyncCodes.NS_TIMEOUT, payload = "[]", attempts = 1, nextAttemptAtEpochMs = t0,
            createdAtEpochMs = t0, updatedAtEpochMs = t0)
        val off = nsOnly.copy(nightscoutTreatments = WriteSwitch.OFF)
        val transport = FakeTransport(store) { fail("nothing may be sent with the switch off"); NsExchange.TimedOut }
        engine(settings(off), store, { sources(voided = listOf(dose("d", "1", t0)), doses = listOf(dose("e", "1", t0))) },
            transport = transport).pass(t0 + 10 * min)
        assertEquals(DeliveryState.WITHDRAWING, store.rows.getValue(ns).state)
        // It may be in Nightscout: never cancelled by the switch, never sent while it is off.
        assertTrue(store.rows.getValue(retry).state != DeliveryState.CANCELLED)
        assertTrue(transport.requests.isEmpty())
        assertEquals(ManualResult.Refused(ExternalSyncCodes.SWITCH_OFF),
            engine(settings(off), store, { sources() }, transport = transport).retry(ns, true, t0 + 11 * min))
    }

    // S4: the deletion barrier -----------------------------------------------------------------------------------------

    @Test
    fun `a failed deletion holds its replacement and stops nightscout for the pass`() {
        for (status in listOf(503, 429)) {
            val store = MemoryStore()
            store.rows[ns] = Delivery(ns, DeliveryKind.NIGHTSCOUT_TREATMENT, "d", t0, DeliveryState.SENT, payload = "[]",
                sentPayload = "[]", remoteId = "abc123", createdAtEpochMs = t0, updatedAtEpochMs = t0)
            val transport = FakeTransport(store) { NsExchange.Answered(status, "") }
            engine(settings(nsOnly), store, { sources(doses = listOf(dose("d2", "1.5", t0, "d"), dose("other", "2", t0 + min)),
                replaced = listOf(dose("d", "1", t0))) }, transport = transport).pass(t0 + 2 * min)
            // One request only: the failed deletion; neither the replacement nor the unrelated dose was posted.
            assertEquals(listOf("DELETE /api/v1/treatments/abc123"), transport.requests)
            assertEquals(DeliveryState.WITHDRAWING, store.rows.getValue(ns).state)
            assertEquals(DeliveryState.WAITING, store.rows.getValue(Delivery.key(DeliveryKind.NIGHTSCOUT_TREATMENT, "d2")).state)
        }
    }

    @Test
    fun `a deletion that goes through lets its replacement follow in the same pass`() {
        val store = MemoryStore()
        store.rows[ns] = Delivery(ns, DeliveryKind.NIGHTSCOUT_TREATMENT, "d", t0, DeliveryState.SENT, payload = "[]",
            sentPayload = "[]", remoteId = "abc123", createdAtEpochMs = t0, updatedAtEpochMs = t0)
        val transport = FakeTransport(store) { NsExchange.Answered(200, "[{\"_id\":\"new1\"}]") }
        engine(settings(nsOnly), store, { sources(doses = listOf(dose("d2", "1.5", t0, "d")), replaced = listOf(dose("d", "1", t0))) },
            transport = transport).pass(t0 + 2 * min)
        assertEquals(listOf("DELETE /api/v1/treatments/abc123", "POST /api/v1/treatments"), transport.requests)
        assertEquals(DeliveryState.SENT, store.rows.getValue(Delivery.key(DeliveryKind.NIGHTSCOUT_TREATMENT, "d2")).state)
    }

    // M1: an unreadable source ----------------------------------------------------------------------------------------

    @Test
    fun `nothing that depends on an unreadable ledger is sent in that pass`() {
        val store = MemoryStore()
        store.rows[rapid] = Delivery(rapid, DeliveryKind.DEXCOM_RAPID, "d", t0, DeliveryState.PENDING,
            payload = DexcomNote(DexcomContract.ACTION_INSULIN, DexcomContract.FAST_ACTING, 1.0, null, t0, 123).canonical(),
            createdAtEpochMs = t0, updatedAtEpochMs = t0)
        val carbs = Delivery.key(DeliveryKind.DEXCOM_CARBS, "m")
        val emitter = RecordingEmitter(store) { carbs }
        engine(settings(dexcomOnly), store, { sources(doseRead = LedgerRead.Failed("dose_ledger.x"), meals = listOf(meal("m", "20", t0))) },
            emitter).pass(t0 + min)
        assertEquals(listOf(20), emitter.emitted.map { it.carbs })
        assertEquals(DeliveryState.PENDING, store.rows.getValue(rapid).state)
        assertTrue("dose_ledger.x" in notes)
    }

    // S1: a restore ---------------------------------------------------------------------------------------------------

    @Test
    fun `a pending restore turns every switch off and makes the outbox safe before anything is sent`() {
        val store = MemoryStore()
        store.rows[rapid] = Delivery(rapid, DeliveryKind.DEXCOM_RAPID, "d", t0, DeliveryState.PENDING,
            payload = DexcomNote(DexcomContract.ACTION_INSULIN, DexcomContract.FAST_ACTING, 1.0, null, t0, 123).canonical(),
            createdAtEpochMs = t0, updatedAtEpochMs = t0)
        val settings = settings(allOn, restorePending = true)
        // While the mark is there, every switch reads off.
        assertFalse((settings.read() as ExternalSettingsRead.Loaded).stored.settings.enabled(DeliveryKind.DEXCOM_RAPID))
        val emitter = RecordingEmitter(store) { rapid }
        engine(settings, store, { sources(doses = listOf(dose("d", "1", t0))) }, emitter).pass(t0 + min)
        assertTrue(emitter.emitted.isEmpty())
        val stored = (settings.read() as ExternalSettingsRead.Loaded).stored
        assertFalse(stored.restorePending)
        assertEquals(ExternalSyncSettings(nightscoutConfigured = true), stored.settings)
        assertEquals(DeliveryState.ATTENTION, store.rows.getValue(rapid).state)
        assertEquals(ExternalSyncCodes.RESTORED_MAYBE_SENT, store.rows.getValue(rapid).code)
        // Turned on again: it is not sent on its own.
        settings.saveDexcom(true, true, true, true, t0 + 2 * min)
        engine(settings, store, { sources(doses = listOf(dose("d", "1", t0))) }, emitter).pass(t0 + 3 * min)
        assertTrue(emitter.emitted.isEmpty())
    }

    @Test
    fun `a restore that cannot be settled sends nothing and keeps its mark`() {
        val store = MemoryStore().apply { failWhen = { true } }
        store.rows[rapid] = Delivery(rapid, DeliveryKind.DEXCOM_RAPID, "d", t0, DeliveryState.PENDING, payload = "x",
            createdAtEpochMs = t0, updatedAtEpochMs = t0)
        val settings = settings(allOn, restorePending = true)
        val emitter = RecordingEmitter(store) { rapid }
        engine(settings, store, { sources(doses = listOf(dose("d", "1", t0))) }, emitter).pass(t0 + min)
        assertTrue(emitter.emitted.isEmpty())
        assertTrue((settings.read() as ExternalSettingsRead.Loaded).stored.restorePending)
        assertEquals(ManualResult.Refused(ExternalSyncCodes.STORE_WRITE_FAILED),
            engine(settings, store, { sources(doses = listOf(dose("d", "1", t0))) }, emitter).retry(rapid, true, t0 + 2 * min))
    }

    @Test
    fun `nothing runs while a restore is in progress in the process`() {
        val store = MemoryStore()
        val emitter = RecordingEmitter(store) { rapid }
        val engine = engine(settings(dexcomOnly), store, { sources(doses = listOf(dose("d", "1", t0))) }, emitter, restoring = { true })
        engine.pass(t0 + min)
        assertTrue(store.writes.isEmpty())
        assertEquals(ManualResult.Refused(ExternalSyncCodes.RESTORE_PENDING), engine.sendByHand(DeliveryKind.DEXCOM_RAPID, "d", t0 + min))
    }

    private class Participant(private val refuse: String? = null) : RestoreParticipant {
        val calls = mutableListOf<String>()
        override fun begin(): String? = refuse.also { calls += "begin" }
        override fun end(restored: Boolean?) { calls += "end:$restored" }
    }

    @Test
    fun `the restore runs between the external writes' begin and end`() {
        val summary = BackupSummary(BackupHeader(1, "test", t0), emptyList())
        val refused = Participant(ExternalSyncCodes.RESTORE_MARK_FAILED)
        var ran = false
        val outcome = GuardedRestore.run(refused) { ran = true; RestoreOutcome.Restored(summary) }
        assertEquals(RestoreOutcome.Rejected(ExternalSyncCodes.RESTORE_MARK_FAILED, listOf(RestoreParticipant.EXTERNAL_WRITES)), outcome)
        assertFalse(ran)
        assertEquals(listOf("begin"), refused.calls)
        val restored = Participant()
        GuardedRestore.run(restored) { RestoreOutcome.Restored(summary) }
        assertEquals(listOf("begin", "end:true"), restored.calls)
        val rejected = Participant()
        GuardedRestore.run(rejected) { RestoreOutcome.Rejected("x", emptyList()) }
        assertEquals(listOf("begin", "end:false"), rejected.calls)
        val thrown = Participant()
        try {
            GuardedRestore.run(thrown) { throw IllegalStateException("io") }
            fail("rethrown")
        } catch (_: IllegalStateException) {
        }
        assertEquals(listOf("begin", "end:null"), thrown.calls)
    }

    @Test
    fun `the settings store marks, switches off and clears around a restore`() {
        val settings = settings(allOn)
        assertNull(settings.markRestore())
        assertEquals(ExternalSyncCodes.RESTORE_PENDING, settings.saveDexcom(true, true, true, true, t0))
        assertNull(settings.switchAllOff())
        assertNull(settings.clearRestore())
        assertEquals(ExternalSyncSettings(nightscoutConfigured = true), (settings.read() as ExternalSettingsRead.Loaded).stored.settings)
        // A refused restore leaves the switches as they were.
        val untouched = settings(allOn)
        untouched.markRestore()
        untouched.cancelRestore()
        assertEquals(allOn, (untouched.read() as ExternalSettingsRead.Loaded).stored.settings)
    }

    // M4: the receiver hands its finish to the pass -------------------------------------------------------------------

    @Test
    fun `the receiver finishes exactly once, after the pass, even when it fails or is refused`() {
        val order = mutableListOf<String>()
        val pool = Executors.newSingleThreadExecutor()
        val finished = CountDownLatch(1)
        PassHandOver.run(pool::execute, { order += "pass" }, { order += "finish"; finished.countDown() })
        assertTrue(finished.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("pass", "finish"), order)
        val failed = CountDownLatch(1)
        val count = AtomicInteger()
        PassHandOver.run(pool::execute, { throw IllegalStateException("pass failed") }, { count.incrementAndGet(); failed.countDown() })
        assertTrue(failed.await(5, TimeUnit.SECONDS))
        pool.shutdown()
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
        assertEquals(1, count.get())
        val refused = AtomicInteger()
        PassHandOver.run({ throw RejectedExecutionException() }, { fail("not run") }, { refused.incrementAndGet() })
        assertEquals(1, refused.get())
    }

    // M5: a clock that steps back -------------------------------------------------------------------------------------

    @Test
    fun `a clock that steps back never makes a write fail`() {
        val store = MemoryStore()
        val emitter = RecordingEmitter(store) { rapid }
        val read = { sources(doses = listOf(dose("d", "1", t0)), readings = emptyList()) }
        engine(settings(dexcomOnly), store, read, emitter).pass(t0 + 10 * min)
        assertEquals(DeliveryState.WAITING, store.rows.getValue(rapid).state)
        // An hour back, with the reading now there: the note goes and every write is stored.
        engine(settings(dexcomOnly), store, { sources(doses = listOf(dose("d", "1", t0))) }, emitter).pass(t0 + 10 * min - 3_600_000L)
        assertEquals(DeliveryState.SENT, store.rows.getValue(rapid).state)
        assertTrue(store.rows.getValue(rapid).updatedAtEpochMs >= store.rows.getValue(rapid).createdAtEpochMs)
        val stepped = Delivery(rapid, DeliveryKind.DEXCOM_RAPID, "d", t0, DeliveryState.SENT, createdAtEpochMs = t0 + min,
            updatedAtEpochMs = t0)
        assertEquals(t0 + min, ExternalSyncRows.updatedAt(stepped))
    }

    // M6: the secret never in a text ----------------------------------------------------------------------------------

    @Test
    fun `no class holding the secret prints it`() {
        val present = NightscoutCredentials.Present(NightscoutAddress.parse(address)!!, secret)
        val texts = listOf(present.toString(), SecretChange.Replace(secret).toString(),
            NightscoutForm(address, secret, false, true, true).toString(), settings(allOn).toString(),
            NsRequest("POST", present.address, "/api/v1/treatments", listOf("API-SECRET" to secret), "{}").toString())
        texts.forEach { assertFalse(it, it.contains(secret)) }
        assertTrue(texts[0].contains("<hidden>"))
    }

    // M7: taps from two threads ---------------------------------------------------------------------------------------

    @Test
    fun `only one of many simultaneous taps on an entry runs`() {
        val gate = SlotGate()
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val entered = AtomicInteger()
        repeat(64) { pool.execute { start.await(); if (gate.enter("d:rapid")) entered.incrementAndGet() } }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
        assertEquals(1, entered.get())
        gate.leave("d:rapid")
        assertFalse(gate.busy("d:rapid"))
    }

    // M3: «Reintentar» on screen ----------------------------------------------------------------------------------------

    @Test
    fun `an uncertain delivery offers only the duplicate-worded button and only with its switch on`() {
        val unknown = Delivery(rapid, DeliveryKind.DEXCOM_RAPID, "d", t0, DeliveryState.ATTENTION,
            code = ExternalSyncCodes.DEXCOM_OUTCOME_UNKNOWN, createdAtEpochMs = t0, updatedAtEpochMs = t0)
        val snapshot = ExternalSyncSnapshot(mapOf(rapid to unknown), emptySet(), null)
        val on = ExternalSyncText.entry("d", ExternalSyncTargets.dose("d"), dexcomOnly, snapshot, true, ZoneOffset.UTC, emptyMap())
        assertEquals(ExternalSyncText.RETRY_DUPLICATE, on[0].button)
        assertEquals(EntryAction.Retry(rapid, acceptDuplicate = true), on[0].action)
        val off = ExternalSyncText.entry("d", ExternalSyncTargets.dose("d"), dexcomOnly.copy(dexcom = WriteSwitch(false, null)),
            snapshot, true, ZoneOffset.UTC, emptyMap())
        assertNull(off[0].button)
        assertTrue(off[0].text, off[0].text.contains("no se envía: el interruptor está apagado"))
    }

    // Seams that need no network ------------------------------------------------------------------------------------------

    @Test
    fun `the dexcom extras use only each approved receiver version's glucose type`() {
        val insulin = DexcomNote(DexcomContract.ACTION_INSULIN, DexcomContract.FAST_ACTING, 3.25, null, t0, 123)
        val legacy = requireNotNull(DexcomExtras.of(insulin, DexcomExtras.INT_GLUCOSE_VERSION))
        assertEquals(listOf("insulinType", "insulinUnits", "timestamp", "glucose"), legacy.map { it.first })
        assertEquals(listOf(String::class.javaObjectType, Double::class.javaObjectType, Long::class.javaObjectType,
            Int::class.javaObjectType), legacy.map { it.second.javaClass })
        assertEquals(listOf("FAST_ACTING", 3.25, t0, 123), legacy.map { it.second })

        assertTrue(DexcomExtras.supportsVersion(17825L))
        assertFalse(DexcomExtras.supportsVersion(17826L))
        val g7_216 = requireNotNull(DexcomExtras.of(insulin, 17825L))
        assertEquals(listOf(String::class.javaObjectType, Double::class.javaObjectType, Long::class.javaObjectType,
            Double::class.javaObjectType), g7_216.map { it.second.javaClass })
        assertEquals(123.0, g7_216.last().second)

        val basalAtLowerGlucoseLimit = DexcomNote(DexcomContract.ACTION_INSULIN, DexcomContract.LONG_ACTING, 1.0, null, t0, 1)
        val g7Basal = requireNotNull(DexcomExtras.of(basalAtLowerGlucoseLimit, 17825L))
        assertEquals(listOf("LONG_ACTING", 1.0, t0, 1.0), g7Basal.map { it.second })
        assertSame(Double::class.javaObjectType, g7Basal.last().second.javaClass)

        val carbs = DexcomNote(DexcomContract.ACTION_MEAL, null, null, 43, t0, 400)
        val g7Carbs = requireNotNull(DexcomExtras.of(carbs, 17825L))
        assertEquals(listOf("carbs", "timestamp", "glucose"), g7Carbs.map { it.first })
        assertSame(Int::class.javaObjectType, g7Carbs[0].second.javaClass)
        assertSame(Double::class.javaObjectType, g7Carbs[2].second.javaClass)
        assertEquals(listOf<Any>(43, t0, 400.0), g7Carbs.map { it.second })

        // The adapter refuses invalid note limits/actions and every unapproved receiver version without emitting.
        assertNull(DexcomExtras.of(insulin.copy(glucoseMgDl = 0), DexcomExtras.DOUBLE_GLUCOSE_VERSION))
        assertNull(DexcomExtras.of(insulin.copy(glucoseMgDl = 401), DexcomExtras.DOUBLE_GLUCOSE_VERSION))
        assertNull(DexcomExtras.of(insulin.copy(action = "unexpected"), DexcomExtras.DOUBLE_GLUCOSE_VERSION))
        assertNull(DexcomExtras.of(insulin, DexcomExtras.INT_GLUCOSE_VERSION + 1))
        assertNull(DexcomExtras.of(insulin, DexcomExtras.DOUBLE_GLUCOSE_VERSION + 1))
    }

    @Test
    fun `the transport refuses plain http outside the local network and any other scheme, without a connection`() {
        val transport = AndroidNightscoutTransport()
        fun request(scheme: String, host: String) =
            NsRequest("GET", NightscoutAddress(scheme, host, 80, "/"), "/api/v1/status", emptyList(), null)
        // 203.0.113.0/24 is a documentation range: an address literal, so not even a name is resolved.
        assertEquals(NsExchange.Refused(AndroidNightscoutTransport.ADDRESS_NOT_LOCAL), transport.send(request("http", "203.0.113.7")))
        assertEquals(NsExchange.Refused(AndroidNightscoutTransport.ADDRESS_NOT_LOCAL), transport.send(request("http", "8.8.8.8")))
        assertEquals(NsExchange.Refused(ExternalSyncCodes.NS_URL_INVALID), transport.send(request("ftp", "192.168.1.2")))
        assertEquals(NsExchange.Refused(ExternalSyncCodes.NS_URL_INVALID), transport.send(request("file", "localhost")))
    }

    @Test
    fun `the stored settings read every write off by default`() {
        val empty = object : ExternalSettingsValues {
            override fun has(key: String) = false
            override fun flag(key: String) = false
            override fun instant(key: String) = 0L
            override fun text(key: String): String? = null
        }
        val read = ExternalSettingsFile.read(empty)
        assertEquals(ExternalSyncSettings.DEFAULT, read.settings)
        assertFalse(read.secretSaved)
        assertFalse(read.restorePending)
        // «on» without its instant is off; a pending restore reads every switch off.
        val values = mutableMapOf<String, Any>("on.dexcom" to true, "on.dexcom_rapid" to true, "since.dexcom_rapid" to t0)
        val map = object : ExternalSettingsValues {
            override fun has(key: String) = key in values
            override fun flag(key: String) = values[key] as? Boolean ?: false
            override fun instant(key: String) = values[key] as? Long ?: 0L
            override fun text(key: String): String? = values[key] as? String
        }
        assertNull(ExternalSettingsFile.read(map).settings.activation(DeliveryKind.DEXCOM_RAPID))
        values["since.dexcom"] = t0
        assertEquals(t0, ExternalSettingsFile.read(map).settings.activation(DeliveryKind.DEXCOM_RAPID))
        values["restore_pending"] = true
        assertNull(ExternalSettingsFile.read(map).settings.activation(DeliveryKind.DEXCOM_RAPID))
    }
}
