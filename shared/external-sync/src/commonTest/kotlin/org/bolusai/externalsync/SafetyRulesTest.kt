package org.bolusai.externalsync

import org.bolusai.externalsync.Fx.HOUR
import org.bolusai.externalsync.Fx.MIN
import org.bolusai.externalsync.Fx.T0
import org.bolusai.insulin.LedgerRead
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The review findings of ADR 0092 (S1–S4, M1–M3, M8): each case failed with the first version of the planner. */
class SafetyRulesTest {
    private val reading = GlucoseReading(T0 - 2 * MIN, 123)
    private val nsOnly = Fx.allOn(T0).copy(dexcom = WriteSwitch.OFF)
    private val nsOff = nsOnly.copy(nightscoutTreatments = WriteSwitch.OFF)
    private val dexcomOnly = Fx.allOn(T0).copy(nightscoutTreatments = WriteSwitch.OFF)

    private fun sentNs(map: Map<String, Delivery>, key: String, answer: String = "[{\"_id\":\"abc${key.length}def\"}]") =
        map + (key to SendOutcomes.nightscoutPosted(SendOutcomes.sending(map.getValue(key), T0 + MIN),
            NsExchange.Answered(200, answer), T0 + MIN))

    private fun timedOut(map: Map<String, Delivery>, key: String) =
        map + (key to SendOutcomes.nightscoutPosted(SendOutcomes.sending(map.getValue(key), T0 + MIN), NsExchange.TimedOut, T0 + MIN))

    // S2 ------------------------------------------------------------------------------------------------------------

    @Test
    fun s2WithTheNightscoutSwitchOffNothingGoesOutNotEvenADeletionOrARepost() {
        val d = Fx.dose("d", "1", T0)
        val meal = Fx.meal("m", "40", T0, "d")
        val sent = sentNs(Fx.pass(T0 + MIN, nsOnly, Fx.sources(doses = listOf(d))), Fx.nsKey("d"))
        // A voided entry: the deletion is recorded but waits for the switch.
        val voided = Fx.pass(T0 + 2 * MIN, nsOff, Fx.sources(voidedDoses = listOf(d)), sent)
        assertEquals(DeliveryState.WITHDRAWING, voided.getValue(Fx.nsKey("d")).state)
        assertTrue(ExternalSyncPlanner.due(voided.values, T0 + 2 * MIN, nsOff).isEmpty())
        // A changed body (delete and post again) waits too.
        val changed = Fx.pass(T0 + 2 * MIN, nsOff, Fx.sources(doses = listOf(d), meals = listOf(meal)), sent)
        assertEquals(DeliveryState.WITHDRAWING, changed.getValue(Fx.nsKey("d")).state)
        assertTrue(ExternalSyncPlanner.due(changed.values, T0 + 2 * MIN, nsOff).isEmpty())
        // Without the address and secret, the same.
        val unconfigured = nsOnly.copy(nightscoutConfigured = false)
        assertTrue(ExternalSyncPlanner.due(changed.values, T0 + 2 * MIN, unconfigured).isEmpty())
        // Turned on again, the deletion goes first.
        assertEquals(listOf(Fx.nsKey("d")), ExternalSyncPlanner.due(changed.values, T0 + 2 * MIN, nsOnly).map { it.key })
    }

    @Test
    fun s2AWithdrawnTreatmentWantedAgainIsNotPendingWithTheSwitchOff() {
        val withdrawn = Delivery(Fx.nsKey("d"), DeliveryKind.NIGHTSCOUT_TREATMENT, "d", T0, DeliveryState.WITHDRAWN,
            createdAtEpochMs = T0, updatedAtEpochMs = T0)
        val map = Fx.pass(T0 + MIN, nsOff, Fx.sources(doses = listOf(Fx.dose("d", "1", T0))), mapOf(withdrawn.key to withdrawn))
        assertEquals(DeliveryState.WITHDRAWN, map.getValue(Fx.nsKey("d")).state)
        assertTrue(ExternalSyncPlanner.due(map.values, T0 + MIN, nsOff).isEmpty())
    }

    @Test
    fun s2AndS3ADeliveryThatMayBeInNightscoutIsNeitherCancelledNorSentWithTheSwitchOff() {
        val d = Fx.dose("d", "1", T0)
        val map = timedOut(Fx.pass(T0 + MIN, nsOnly, Fx.sources(doses = listOf(d))), Fx.nsKey("d"))
        val off = Fx.pass(T0 + 10 * MIN, nsOff, Fx.sources(doses = listOf(d)), map)
        assertEquals(DeliveryState.RETRY, off.getValue(Fx.nsKey("d")).state)
        assertTrue(ExternalSyncPlanner.due(off.values, T0 + 2 * HOUR, nsOff).isEmpty())
    }

    // S3 ------------------------------------------------------------------------------------------------------------

    private fun unknownDexcom(): Map<String, Delivery> {
        val first = Fx.pass(T0 + MIN, dexcomOnly, Fx.sources(doses = listOf(Fx.dose("d", "1", T0)), readings = listOf(reading)))
        val sending = first.mapValues { SendOutcomes.sending(it.value, T0 + MIN) }
        return Fx.pass(T0 + 2 * MIN, dexcomOnly, Fx.sources(doses = listOf(Fx.dose("d", "1", T0)), readings = listOf(reading)), sending)
    }

    @Test
    fun s3ACorrectionOfADexcomNoteOfUnknownOutcomeIsNotSent() {
        val unknown = unknownDexcom()
        assertEquals(ExternalSyncCodes.DEXCOM_OUTCOME_UNKNOWN, unknown.getValue(Fx.rapidKey("d")).code)
        val corrected = Fx.pass(T0 + 3 * MIN, dexcomOnly, Fx.sources(doses = listOf(Fx.dose("d2", "1.5", T0, replaces = "d")),
            replacedDoses = listOf(Fx.dose("d", "1", T0)), readings = listOf(reading)), unknown)
        assertEquals(DeliveryState.CANCELLED, corrected.getValue(Fx.rapidKey("d2")).state)
        assertEquals(ExternalSyncCodes.DEXCOM_ORIGINAL_MAYBE_SENT, corrected.getValue(Fx.rapidKey("d2")).code)
        // The original stays visible: it may be in Dexcom.
        assertEquals(DeliveryState.ATTENTION, corrected.getValue(Fx.rapidKey("d")).state)
        assertEquals(ExternalSyncCodes.DEXCOM_MAYBE_SENT_ENDED, corrected.getValue(Fx.rapidKey("d")).code)
        val manual = ExternalSyncPlanner.requestManual(DeliveryKind.DEXCOM_RAPID, "d2", T0 + 4 * MIN, dexcomOnly,
            Fx.sources(doses = listOf(Fx.dose("d2", "1.5", T0, replaces = "d")), replacedDoses = listOf(Fx.dose("d", "1", T0)),
                readings = listOf(reading)), corrected)
        assertEquals(ManualOutcome.Refused(ExternalSyncCodes.DEXCOM_ORIGINAL_MAYBE_SENT), manual)
    }

    @Test
    fun s3AVoidOfADexcomNoteOfUnknownOutcomeLeavesItVisible() {
        val voided = Fx.pass(T0 + 3 * MIN, dexcomOnly, Fx.sources(voidedDoses = listOf(Fx.dose("d", "1", T0)),
            readings = listOf(reading)), unknownDexcom())
        val delivery = voided.getValue(Fx.rapidKey("d"))
        assertEquals(DeliveryState.ATTENTION, delivery.state)
        assertEquals(ExternalSyncCodes.DEXCOM_MAYBE_SENT_ENDED, delivery.code)
        assertEquals(ManualOutcome.Refused(ExternalSyncCodes.ENTRY_VOIDED), ExternalSyncPlanner.retry(delivery.key, T0 + 4 * MIN,
            dexcomOnly, Fx.sources(voidedDoses = listOf(Fx.dose("d", "1", T0)), readings = listOf(reading)), voided, true))
    }

    @Test
    fun s3AVoidOfANightscoutPostThatTimedOutSaysItMayExist() {
        val d = Fx.dose("d", "1", T0)
        val map = timedOut(Fx.pass(T0 + MIN, nsOnly, Fx.sources(doses = listOf(d))), Fx.nsKey("d"))
        val voided = Fx.pass(T0 + 2 * MIN, nsOnly, Fx.sources(voidedDoses = listOf(d)), map)
        val delivery = voided.getValue(Fx.nsKey("d"))
        assertEquals(DeliveryState.ATTENTION, delivery.state)
        assertEquals(ExternalSyncCodes.NS_MAYBE_EXISTS, delivery.code)
        assertNull(delivery.payload)
        assertTrue(ExternalSyncPlanner.due(voided.values, T0 + 2 * HOUR, nsOnly).isEmpty())
    }

    @Test
    fun s3ACorrectionOfANightscoutPostWithALostAnswerWaitsForTheUser() {
        val d = Fx.dose("d", "1", T0)
        val d2 = Fx.dose("d2", "1.5", T0, replaces = "d")
        val lost = Fx.pass(T0 + MIN, nsOnly, Fx.sources(doses = listOf(d))).mapValues { SendOutcomes.sending(it.value, T0 + MIN) }
        val sources = Fx.sources(doses = listOf(d2), replacedDoses = listOf(d))
        val corrected = Fx.pass(T0 + 2 * MIN, nsOnly, sources, lost)
        assertEquals(ExternalSyncCodes.NS_MAYBE_EXISTS, corrected.getValue(Fx.nsKey("d")).code)
        val replacement = corrected.getValue(Fx.nsKey("d2"))
        assertEquals(DeliveryState.ATTENTION, replacement.state)
        assertEquals(ExternalSyncCodes.NS_REPLACES_UNCERTAIN, replacement.code)
        assertTrue(ExternalSyncPlanner.due(corrected.values, T0 + 2 * HOUR, nsOnly).isEmpty())
        // It stays so on the next pass; only the explicit tap sends it.
        assertEquals(corrected, Fx.pass(T0 + 3 * MIN, nsOnly, sources, corrected))
        assertEquals(ManualOutcome.Refused(ExternalSyncCodes.DUPLICATE_NEEDS_CONFIRMATION),
            ExternalSyncPlanner.retry(replacement.key, T0 + 4 * MIN, nsOnly, sources, corrected, acceptDuplicate = false))
        val accepted = ExternalSyncPlanner.retry(replacement.key, T0 + 4 * MIN, nsOnly, sources, corrected, acceptDuplicate = true)
        accepted as ManualOutcome.Created
        assertEquals(DeliveryState.PENDING, accepted.delivery.state)
        val after = corrected + (accepted.delivery.key to accepted.delivery)
        assertEquals(DeliveryState.PENDING, Fx.pass(T0 + 5 * MIN, nsOnly, sources, after).getValue(Fx.nsKey("d2")).state)
    }

    @Test
    fun s3OnlyFailuresThatProveNothingLeftThePhoneCountAsNotSent() {
        val base = Delivery(Fx.nsKey("d"), DeliveryKind.NIGHTSCOUT_TREATMENT, "d", T0, DeliveryState.PENDING, payload = "[]",
            createdAtEpochMs = T0, updatedAtEpochMs = T0)
        fun after(exchange: NsExchange) = ExternalSyncPlanner.possiblySent(SendOutcomes.nightscoutPosted(base, exchange, T0))
        assertTrue(after(NsExchange.TimedOut))
        assertTrue(after(NsExchange.Unreachable("io")))
        assertTrue(after(NsExchange.Answered(502, "")))
        assertEquals(false, after(NsExchange.Answered(429, "")))
        assertEquals(false, after(NsExchange.Unreachable("dns")))
        assertEquals(false, after(NsExchange.Unreachable("connection_refused")))
        assertEquals(false, after(NsExchange.Answered(401, "")))
    }

    // S4 ------------------------------------------------------------------------------------------------------------

    @Test
    fun s4AFailedDeletionKeepsTheReplacementWaitingWhateverTheFailure() {
        val original = Fx.dose("d", "1", T0)
        val correction = Fx.dose("d2", "1.5", T0, replaces = "d")
        val sources = Fx.sources(doses = listOf(correction), replacedDoses = listOf(original))
        val sent = sentNs(Fx.pass(T0 + MIN, nsOnly, Fx.sources(doses = listOf(original))), Fx.nsKey("d"))
        val corrected = Fx.pass(T0 + 2 * MIN, nsOnly, sources, sent)
        for (failure in listOf(NsExchange.Answered(503, ""), NsExchange.Answered(429, ""), NsExchange.TimedOut,
                NsExchange.Unreachable("io"), NsExchange.Answered(401, ""))) {
            val failed = corrected + (Fx.nsKey("d") to SendOutcomes.nightscoutDeleted(corrected.getValue(Fx.nsKey("d")), failure,
                T0 + 2 * MIN))
            val next = Fx.pass(T0 + 3 * HOUR, nsOnly, sources, failed)
            assertEquals(DeliveryState.WITHDRAWING, next.getValue(Fx.nsKey("d")).state, "$failure")
            assertEquals(DeliveryState.WAITING, next.getValue(Fx.nsKey("d2")).state, "$failure")
            assertTrue(ExternalSyncPlanner.due(next.values, T0 + 3 * HOUR, nsOnly).none { it.key == Fx.nsKey("d2") }, "$failure")
        }
    }

    // M1 ------------------------------------------------------------------------------------------------------------

    @Test
    fun m1NothingThatDependsOnAnUnreadableSourceIsSentInThatPass() {
        val d = Fx.dose("d", "1", T0)
        val first = Fx.pass(T0 + MIN, Fx.allOn(T0), Fx.sources(doses = listOf(d), meals = listOf(Fx.meal("m", "20", T0)),
            basal = listOf(Fx.basal("b", "10", T0)), readings = listOf(reading)))
        assertEquals(5, ExternalSyncPlanner.due(first.values, T0 + MIN, Fx.allOn(T0)).size)
        val failed = ExternalSyncPlanner.reconcile(T0 + 2 * MIN, Fx.allOn(T0), Fx.sources(doseRead = LedgerRead.Failed("dose_ledger.x"),
            meals = listOf(Fx.meal("m", "20", T0)), basal = listOf(Fx.basal("b", "10", T0)), readings = listOf(reading)), first)
        assertEquals(setOf(DeliveryKind.DEXCOM_RAPID, DeliveryKind.NIGHTSCOUT_TREATMENT), failed.blocked)
        val due = ExternalSyncPlanner.due(Fx.apply(first, failed).values, T0 + 2 * MIN, Fx.allOn(T0), failed.blocked)
        assertEquals(setOf(Fx.carbsKey("m"), Fx.basalKey("b")), due.map { it.key }.toSet())
        assertEquals(ManualOutcome.Refused("dose_ledger.x"), ExternalSyncPlanner.retry(Fx.rapidKey("d"), T0 + 2 * MIN,
            Fx.allOn(T0), Fx.sources(doseRead = LedgerRead.Failed("dose_ledger.x")), first, true))
    }

    // M2 ------------------------------------------------------------------------------------------------------------

    @Test
    fun m2AManualSendOfACancelledDeliveryIsCheckedAsANewOneWithAFreshPayload() {
        val d = Fx.dose("d", "1", T0)
        val pending = Fx.pass(T0 + MIN, dexcomOnly, Fx.sources(doses = listOf(d), readings = listOf(reading)))
        val off = Fx.pass(T0 + 2 * MIN, dexcomOnly.copy(dexcom = WriteSwitch.OFF), Fx.sources(doses = listOf(d)), pending)
        val cancelled = off.getValue(Fx.rapidKey("d"))
        assertEquals(DeliveryState.CANCELLED, cancelled.state)
        // Voided since: refused, never revived with the old payload.
        assertEquals(ManualOutcome.Refused(ExternalSyncCodes.ENTRY_VOIDED), ExternalSyncPlanner.requestManual(
            DeliveryKind.DEXCOM_RAPID, "d", T0 + 3 * MIN, dexcomOnly, Fx.sources(voidedDoses = listOf(d), readings = listOf(reading)), off))
        // Past 48 h: refused.
        assertEquals(ManualOutcome.Refused(ExternalSyncCodes.DEXCOM_WINDOW_PASSED), ExternalSyncPlanner.requestManual(
            DeliveryKind.DEXCOM_RAPID, "d", T0 + 49 * HOUR, dexcomOnly, Fx.sources(doses = listOf(d), readings = listOf(reading)), off))
        // Without a reading now (the old payload had one): it waits, with no payload.
        val blind = ExternalSyncPlanner.requestManual(DeliveryKind.DEXCOM_RAPID, "d", T0 + 3 * MIN, dexcomOnly,
            Fx.sources(doses = listOf(d)), off) as ManualOutcome.Created
        assertEquals(DeliveryState.WAITING, blind.delivery.state)
        assertNull(blind.delivery.payload)
        // With another reading: its glucose, not the old one.
        val fresh = ExternalSyncPlanner.requestManual(DeliveryKind.DEXCOM_RAPID, "d", T0 + 3 * MIN, dexcomOnly,
            Fx.sources(doses = listOf(d), readings = listOf(GlucoseReading(T0 + MIN, 150))), off) as ManualOutcome.Created
        assertTrue(fresh.delivery.payload!!.endsWith("glucose=150"))
        assertEquals(cancelled.createdAtEpochMs, fresh.delivery.createdAtEpochMs)
    }

    // M3 ------------------------------------------------------------------------------------------------------------

    @Test
    fun m3ARetryRespectsTheSwitchAndThe48HoursAndRebuildsThePayload() {
        val d = Fx.dose("d", "1", T0)
        val sources = Fx.sources(doses = listOf(d), readings = listOf(reading))
        val pending = Fx.pass(T0 + MIN, dexcomOnly, sources)
        val failed = pending.mapValues { SendOutcomes.dexcomFailed(SendOutcomes.sending(it.value, T0 + MIN), "broadcast", T0 + MIN) }
        val key = Fx.rapidKey("d")
        assertEquals(ManualOutcome.Refused(ExternalSyncCodes.SWITCH_OFF), ExternalSyncPlanner.retry(key, T0 + 2 * MIN,
            ExternalSyncSettings.DEFAULT, sources, failed, false))
        assertEquals(ManualOutcome.Refused(ExternalSyncCodes.DEXCOM_WINDOW_PASSED), ExternalSyncPlanner.retry(key, T0 + 49 * HOUR,
            dexcomOnly, sources, failed, false))
        val retried = ExternalSyncPlanner.retry(key, T0 + 2 * MIN, dexcomOnly,
            Fx.sources(doses = listOf(d), readings = listOf(GlucoseReading(T0, 111))), failed, false) as ManualOutcome.Created
        assertEquals(DeliveryState.PENDING, retried.delivery.state)
        assertTrue(retried.delivery.payload!!.endsWith("glucose=111"))
        val ns = Fx.pass(T0 + MIN, nsOnly, Fx.sources(doses = listOf(d)))
        assertEquals(ManualOutcome.Refused(ExternalSyncCodes.NS_NOT_CONFIGURED), ExternalSyncPlanner.retry(Fx.nsKey("d"), T0 + 2 * MIN,
            nsOnly.copy(nightscoutConfigured = false), Fx.sources(doses = listOf(d)),
            ns.mapValues { it.value.copy(state = DeliveryState.RETRY, code = ExternalSyncCodes.NS_UNREACHABLE, detail = "dns") }, false))
    }

    // M8 ------------------------------------------------------------------------------------------------------------

    @Test
    fun m8ATreatmentWithoutItsIdThatMustChangeSaysItStaysAndBlocksNothingElse() {
        val d = Fx.dose("d", "1", T0)
        val other = Fx.dose("other", "2", T0 + MIN)
        val sent = sentNs(Fx.pass(T0 + MIN, nsOnly, Fx.sources(doses = listOf(d))), Fx.nsKey("d"), answer = "")
        assertEquals(ExternalSyncCodes.NS_NO_REMOTE_ID, sent.getValue(Fx.nsKey("d")).code)
        // Voided: it stays in Nightscout; the user must delete it there. An unrelated dose is sent at once.
        val voided = Fx.pass(T0 + 2 * MIN, nsOnly, Fx.sources(doses = listOf(other), voidedDoses = listOf(d)), sent)
        assertEquals(DeliveryState.ATTENTION, voided.getValue(Fx.nsKey("d")).state)
        assertEquals(ExternalSyncCodes.NS_OLD_STAYS, voided.getValue(Fx.nsKey("d")).code)
        assertEquals(listOf(Fx.nsKey("other")), ExternalSyncPlanner.due(voided.values, T0 + 2 * MIN, nsOnly).map { it.key })
        // Its body changed (a meal joined it): the old one stays, the new one waits for the user's explicit tap.
        val sources = Fx.sources(doses = listOf(d), meals = listOf(Fx.meal("m", "30", T0, "d")))
        val changed = Fx.pass(T0 + 2 * MIN, nsOnly, sources, sent)
        val delivery = changed.getValue(Fx.nsKey("d"))
        assertEquals(DeliveryState.ATTENTION, delivery.state)
        assertEquals(ExternalSyncCodes.NS_OLD_STAYS, delivery.code)
        assertTrue(delivery.payload!!.contains("\"carbs\":30"))
        assertTrue(ExternalSyncPlanner.due(changed.values, T0 + 2 * MIN, nsOnly).isEmpty())
        val accepted = ExternalSyncPlanner.retry(delivery.key, T0 + 3 * MIN, nsOnly, sources, changed, true) as ManualOutcome.Created
        assertEquals(DeliveryState.PENDING, accepted.delivery.state)
        // A stored deletion without an `_id` is never attempted; the Sender records it as staying.
        val stuck = SendOutcomes.withoutRemoteId(delivery.copy(state = DeliveryState.WITHDRAWING), T0)
        assertEquals(DeliveryState.ATTENTION, stuck.state)
        assertEquals(ExternalSyncCodes.NS_OLD_STAYS, stuck.code)
    }

    // S1 ------------------------------------------------------------------------------------------------------------

    @Test
    fun s1ARestoredOutboxNeverSendsAgainOnItsOwnWhatWasNotSettled() {
        fun delivery(id: String, state: DeliveryState, payload: String? = "p", remoteId: String? = null) =
            Delivery(Fx.nsKey(id), DeliveryKind.NIGHTSCOUT_TREATMENT, id, T0, state, payload = payload, remoteId = remoteId,
                createdAtEpochMs = T0, updatedAtEpochMs = T0)
        val restored = listOf(delivery("pending", DeliveryState.PENDING), delivery("retry", DeliveryState.RETRY),
            delivery("waiting", DeliveryState.WAITING), delivery("sending", DeliveryState.SENDING),
            delivery("repost", DeliveryState.WITHDRAWING, remoteId = "x"), delivery("attention", DeliveryState.ATTENTION),
            delivery("delete", DeliveryState.WITHDRAWING, payload = null, remoteId = "y"), delivery("sent", DeliveryState.SENT, remoteId = "z"))
        val quarantined = ExternalSyncPlanner.quarantineRestored(restored, T0 + HOUR).associateBy { it.sourceEventId }
        assertEquals(setOf("pending", "retry", "waiting", "sending", "repost", "attention"), quarantined.keys)
        assertTrue(quarantined.values.all { it.state == DeliveryState.ATTENTION && it.code == ExternalSyncCodes.RESTORED_MAYBE_SENT })
        assertTrue(quarantined.values.all(ExternalSyncPlanner::possiblySent))
        val map = restored.associateBy { it.key } + quarantined.values.associateBy { it.key }
        // Nothing of it is due, and the switches back on (with a new instant) do not cancel or send it.
        assertEquals(listOf(Fx.nsKey("delete")), ExternalSyncPlanner.due(map.values, T0 + 2 * HOUR, nsOnly).map { it.key })
        // As in the restored ledger: the pure deletion is of a voided entry.
        val sources = Fx.sources(doses = listOf("pending", "retry", "waiting", "sending", "repost", "attention", "sent")
            .map { Fx.dose(it, "1", T0) }, voidedDoses = listOf(Fx.dose("delete", "1", T0)))
        val again = Fx.pass(T0 + 2 * HOUR, nsOnly.copy(nightscoutTreatments = WriteSwitch(true, T0 + 2 * HOUR)), sources, map)
        assertTrue(quarantined.keys.all { again.getValue(Fx.nsKey(it)).code == ExternalSyncCodes.RESTORED_MAYBE_SENT })
        assertEquals(ManualOutcome.Refused(ExternalSyncCodes.DUPLICATE_NEEDS_CONFIRMATION),
            ExternalSyncPlanner.retry(Fx.nsKey("pending"), T0 + 2 * HOUR, nsOnly, sources, again, false))
        // Quarantining twice changes nothing.
        assertTrue(ExternalSyncPlanner.quarantineRestored(quarantined.keys.map { again.getValue(Fx.nsKey(it)) }, T0 + 3 * HOUR).isEmpty())
    }
}
