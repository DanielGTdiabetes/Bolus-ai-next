package org.bolusai.externalsync

import org.bolusai.externalsync.Fx.HOUR
import org.bolusai.externalsync.Fx.MIN
import org.bolusai.externalsync.Fx.T0
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NightscoutPlannerTest {
    private val nsOnly = Fx.allOn(T0).copy(dexcom = WriteSwitch.OFF)
    private val iso = "2026-06-25T12:00:00.000Z"

    private fun body(vararg members: String) = "[{" + members.joinToString(",") + ",\"enteredBy\":\"BolusAI-Next\"}]"

    @Test
    fun aDoseWithItsMealIsOneMealBolusAndUnknownNutrientsAreLeftOut() {
        val sources = Fx.sources(doses = listOf(Fx.dose("d", "3.25", T0)),
            meals = listOf(Fx.meal("m", "42.5", T0, "d", fat = "12", name = "Pasta")))
        val map = Fx.pass(T0 + MIN, nsOnly, sources)
        val delivery = map.getValue(Fx.nsKey("d"))
        assertEquals(DeliveryState.PENDING, delivery.state)
        assertEquals(body("\"eventType\":\"Meal Bolus\"", "\"created_at\":\"$iso\"", "\"insulin\":3.25", "\"carbs\":42.5",
            "\"fat\":12", "\"notes\":\"Pasta\""), delivery.payload)
        assertNull(map[Fx.nsKey("m")])
    }

    @Test
    fun aDoseAloneIsACorrectionBolusAndAMealAloneAMealBolusWithoutInsulin() {
        val sources = Fx.sources(doses = listOf(Fx.dose("d", "1.5", T0)), meals = listOf(Fx.meal("m", "20", T0)))
        val map = Fx.pass(T0 + MIN, nsOnly, sources)
        assertEquals(body("\"eventType\":\"Correction Bolus\"", "\"created_at\":\"$iso\"", "\"insulin\":1.5"),
            map.getValue(Fx.nsKey("d")).payload)
        assertEquals(body("\"eventType\":\"Meal Bolus\"", "\"created_at\":\"$iso\"", "\"insulin\":0", "\"carbs\":20"),
            map.getValue(Fx.nsKey("m")).payload)
    }

    @Test
    fun theSecondPartOfADualPlanCarriesTheSplitNoteAndBasalNeverGoesToNightscout() {
        val sources = Fx.sources(doses = listOf(Fx.dose("first", "2", T0), Fx.dose("second", "1.5", T0 + HOUR)),
            meals = listOf(Fx.meal("pizza", "80", T0, "first")), plans = listOf(Fx.plan("p", "first", T0, "second")),
            basal = listOf(Fx.basal("b", "16", T0)))
        val map = Fx.pass(T0 + 2 * HOUR, nsOnly, sources)
        assertTrue(map.getValue(Fx.nsKey("first")).payload!!.contains("\"eventType\":\"Meal Bolus\""))
        assertEquals(body("\"eventType\":\"Correction Bolus\"", "\"created_at\":\"2026-06-25T13:00:00.000Z\"", "\"insulin\":1.5",
            "\"notes\":\"Bolo Dividido (Parte 2)\""), map.getValue(Fx.nsKey("second")).payload)
        assertTrue(map.keys.none { it.contains(":b:") })
    }

    @Test
    fun nothingIsSentWithoutAnAddressAndSecret() {
        val sources = Fx.sources(doses = listOf(Fx.dose("d", "1", T0)))
        assertTrue(Fx.pass(T0 + MIN, nsOnly.copy(nightscoutConfigured = false), sources).isEmpty())
    }

    private fun sent(map: Map<String, Delivery>, key: String, id: String) =
        map + (key to SendOutcomes.nightscoutPosted(SendOutcomes.sending(map.getValue(key), T0 + MIN),
            NsExchange.Answered(200, "[{\"_id\":\"$id\",\"eventType\":\"x\"}]"), T0 + MIN))

    @Test
    fun aSentTreatmentKeepsItsRemoteIdAndAVoidDeletesIt() {
        val d = Fx.dose("d", "1", T0)
        val sent = sent(Fx.pass(T0 + MIN, nsOnly, Fx.sources(doses = listOf(d))), Fx.nsKey("d"), "abc123")
        assertEquals("abc123", sent.getValue(Fx.nsKey("d")).remoteId)
        assertEquals(DeliveryState.SENT, sent.getValue(Fx.nsKey("d")).state)
        val voided = Fx.pass(T0 + 2 * MIN, nsOnly, Fx.sources(voidedDoses = listOf(d)), sent)
        val withdrawing = voided.getValue(Fx.nsKey("d"))
        assertEquals(DeliveryState.WITHDRAWING, withdrawing.state)
        assertNull(withdrawing.payload)
        assertEquals(listOf(withdrawing), ExternalSyncPlanner.due(voided.values, T0 + 2 * MIN, nsOnly))
        assertEquals("/api/v1/treatments/abc123", NightscoutContract.deletePath(withdrawing.remoteId!!))
        val done = SendOutcomes.nightscoutDeleted(withdrawing, NsExchange.Answered(200, "{}"), T0 + 3 * MIN)
        assertEquals(DeliveryState.WITHDRAWN, done.state)
        assertEquals(DeliveryState.WITHDRAWN,
            SendOutcomes.nightscoutDeleted(withdrawing, NsExchange.Answered(404, ""), T0 + 3 * MIN).state)
    }

    /** Declared divergence: bolus_ai leaves Nightscout stale after an edit; Next deletes the old one and sends the new. */
    @Test
    fun aCorrectionOfASentDoseDeletesTheOldTreatmentAndSendsTheNewOneFirstDeletingThenPosting() {
        val original = Fx.dose("d", "1", T0)
        val correction = Fx.dose("d2", "1.5", T0 - 10 * MIN, replaces = "d")
        val sent = sent(Fx.pass(T0 + MIN, nsOnly, Fx.sources(doses = listOf(original))), Fx.nsKey("d"), "old")
        val map = Fx.pass(T0 + 2 * MIN, nsOnly, Fx.sources(doses = listOf(correction), replacedDoses = listOf(original)), sent)
        assertEquals(DeliveryState.WITHDRAWING, map.getValue(Fx.nsKey("d")).state)
        // Before the activation instant, but it replaces a treatment Next wrote: it is sent, once the old one is deleted.
        assertEquals(DeliveryState.WAITING, map.getValue(Fx.nsKey("d2")).state)
        assertEquals(ExternalSyncCodes.NS_AFTER_DELETION, map.getValue(Fx.nsKey("d2")).code)
        assertEquals(listOf(Fx.nsKey("d")), ExternalSyncPlanner.due(map.values, T0 + 2 * MIN, nsOnly).map { it.key })
        val deleted = map + (Fx.nsKey("d") to SendOutcomes.nightscoutDeleted(map.getValue(Fx.nsKey("d")),
            NsExchange.Answered(200, ""), T0 + 2 * MIN))
        val next = Fx.pass(T0 + 2 * MIN, nsOnly, Fx.sources(doses = listOf(correction), replacedDoses = listOf(original)), deleted)
        assertEquals(DeliveryState.PENDING, next.getValue(Fx.nsKey("d2")).state)
        assertEquals(listOf(Fx.nsKey("d2")), ExternalSyncPlanner.due(next.values, T0 + 2 * MIN, nsOnly).map { it.key })
    }

    @Test
    fun aMealCorrectedAfterItsDoseWasSentReplacesTheSameTreatment() {
        val d = Fx.dose("d", "3", T0)
        val meal = Fx.meal("m", "40", T0, "d")
        val sent = sent(Fx.pass(T0 + MIN, nsOnly, Fx.sources(doses = listOf(d), meals = listOf(meal))), Fx.nsKey("d"), "id1")
        val fixed = Fx.meal("m2", "50", T0, "d", replaces = "m")
        val map = Fx.pass(T0 + 2 * MIN, nsOnly, Fx.sources(doses = listOf(d), meals = listOf(fixed), replacedMeals = listOf(meal)), sent)
        val withdrawing = map.getValue(Fx.nsKey("d"))
        assertEquals(DeliveryState.WITHDRAWING, withdrawing.state)
        assertTrue(withdrawing.payload!!.contains("\"carbs\":50"))
        val deleted = SendOutcomes.nightscoutDeleted(withdrawing, NsExchange.Answered(200, ""), T0 + 3 * MIN)
        assertEquals(DeliveryState.PENDING, deleted.state)
        val reposted = SendOutcomes.nightscoutPosted(deleted, NsExchange.Answered(200, "{\"_id\":\"id2\"}"), T0 + 3 * MIN)
        assertEquals("id2", reposted.remoteId)
        assertEquals(reposted.payload, reposted.sentPayload)
        assertNull(map[Fx.nsKey("m2")])
    }

    @Test
    fun aVoidedDoseLeavesItsMealAsItsOwnTreatment() {
        val d = Fx.dose("d", "3", T0)
        val meal = Fx.meal("m", "40", T0, "d")
        val sent = sent(Fx.pass(T0 + MIN, nsOnly, Fx.sources(doses = listOf(d), meals = listOf(meal))), Fx.nsKey("d"), "id1")
        val map = Fx.pass(T0 + 2 * MIN, nsOnly.copy(nightscoutTreatments = WriteSwitch(true, T0 + HOUR)),
            Fx.sources(voidedDoses = listOf(d), meals = listOf(meal)), sent)
        assertEquals(DeliveryState.WITHDRAWING, map.getValue(Fx.nsKey("d")).state)
        // The meal alone replaces the treatment that carried it: it goes once that one is deleted (ADR 0092, barrier).
        assertEquals(DeliveryState.WAITING, map.getValue(Fx.nsKey("m")).state)
        assertEquals(ExternalSyncCodes.NS_AFTER_DELETION, map.getValue(Fx.nsKey("m")).code)
    }

    @Test
    fun aLostAnswerIsRetriedWithTheSameKeyAndBody() {
        val map = Fx.pass(T0 + MIN, nsOnly, Fx.sources(doses = listOf(Fx.dose("d", "1", T0))))
        val delivery = map.getValue(Fx.nsKey("d"))
        val timedOut = SendOutcomes.nightscoutPosted(SendOutcomes.sending(delivery, T0 + MIN), NsExchange.TimedOut, T0 + MIN)
        assertEquals(DeliveryState.RETRY, timedOut.state)
        assertEquals(ExternalSyncCodes.NS_TIMEOUT, timedOut.code)
        assertEquals(delivery.payload, timedOut.payload)
        // The process died while sending: the next pass retries it, never a second delivery.
        val restarted = Fx.pass(T0 + 5 * MIN, nsOnly, Fx.sources(doses = listOf(Fx.dose("d", "1", T0))),
            map + (delivery.key to SendOutcomes.sending(delivery, T0 + MIN)))
        assertEquals(ExternalSyncCodes.NS_RESPONSE_LOST, restarted.getValue(delivery.key).code)
        assertEquals(listOf(delivery.key), ExternalSyncPlanner.due(restarted.values, T0 + 5 * MIN, nsOnly).map { it.key })
        assertEquals(1, restarted.size)
    }

    @Test
    fun credentialsAndAddressProblemsNeedTheUserAndServerErrorsAreRetried() {
        val delivery = Fx.pass(T0 + MIN, nsOnly, Fx.sources(doses = listOf(Fx.dose("d", "1", T0)))).getValue(Fx.nsKey("d"))
        val unauthorized = SendOutcomes.nightscoutPosted(delivery, NsExchange.Answered(401, ""), T0)
        assertEquals(DeliveryState.ATTENTION, unauthorized.state)
        assertEquals(ExternalSyncCodes.NS_UNAUTHORIZED, unauthorized.code)
        assertEquals(DeliveryState.RETRY, SendOutcomes.nightscoutPosted(delivery, NsExchange.Answered(503, ""), T0).state)
        val unreachable = SendOutcomes.nightscoutPosted(delivery, NsExchange.Unreachable("dns"), T0)
        assertEquals(ExternalSyncCodes.NS_UNREACHABLE, unreachable.code)
        assertEquals("dns", unreachable.detail)
        assertEquals(DeliveryState.ATTENTION, SendOutcomes.nightscoutPosted(delivery,
            NsExchange.Refused(ExternalSyncCodes.NS_URL_INVALID), T0).state)
        val noId = SendOutcomes.nightscoutPosted(delivery, NsExchange.Answered(200, ""), T0)
        assertEquals(DeliveryState.SENT, noId.state)
        assertEquals(ExternalSyncCodes.NS_NO_REMOTE_ID, noId.code)
    }

    @Test
    fun aMealJoinedToADoseIsSentByHandWithThatDose() {
        val sources = Fx.sources(doses = listOf(Fx.dose("d", "3", T0 - HOUR)), meals = listOf(Fx.meal("m", "40", T0 - HOUR, "d")))
        val outcome = ExternalSyncPlanner.requestManual(DeliveryKind.NIGHTSCOUT_TREATMENT, "m", T0, nsOnly, sources, emptyMap())
        outcome as ManualOutcome.Created
        assertEquals(Fx.nsKey("d"), outcome.delivery.key)
        assertTrue(outcome.delivery.manual)
        val stored = mapOf(outcome.delivery.key to outcome.delivery)
        assertEquals(ManualOutcome.Existing(outcome.delivery),
            ExternalSyncPlanner.requestManual(DeliveryKind.NIGHTSCOUT_TREATMENT, "d", T0, nsOnly, sources, stored))
        assertEquals(stored, Fx.pass(T0 + MIN, nsOnly, sources, stored))
    }
}
