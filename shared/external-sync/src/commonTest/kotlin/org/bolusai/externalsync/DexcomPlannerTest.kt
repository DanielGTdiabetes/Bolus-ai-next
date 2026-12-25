package org.bolusai.externalsync

import org.bolusai.externalsync.Fx.HOUR
import org.bolusai.externalsync.Fx.MIN
import org.bolusai.externalsync.Fx.T0
import org.bolusai.insulin.LedgerRead
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DexcomPlannerTest {
    private val reading = GlucoseReading(T0 - 2 * MIN, 123)

    @Test
    fun nothingIsSentWithTheDefaultSettings() {
        val sources = Fx.sources(doses = listOf(Fx.dose("d1", "3.25", T0)), meals = listOf(Fx.meal("m1", "42.5", T0)),
            basal = listOf(Fx.basal("b1", "16", T0)), readings = listOf(reading))
        assertEquals(ExternalSyncSettings(), ExternalSyncSettings.DEFAULT)
        val result = ExternalSyncPlanner.reconcile(T0 + MIN, ExternalSyncSettings.DEFAULT, sources, emptyMap())
        assertTrue(result.changed.isEmpty())
    }

    @Test
    fun aSwitchTurnedOnStartsItsInstantAndKeepsItUntilTurnedOff() {
        val on = WriteSwitch.OFF.saved(true, T0)
        assertEquals(WriteSwitch(true, T0), on)
        assertEquals(on, on.saved(true, T0 + HOUR))
        assertEquals(WriteSwitch.OFF, on.saved(false, T0 + HOUR))
        assertEquals(WriteSwitch(true, T0 + 2 * HOUR), on.saved(false, T0 + HOUR).saved(true, T0 + 2 * HOUR))
    }

    @Test
    fun onlyEntriesAtOrAfterTheActivationInstantAreSentOnTheirOwn() {
        val sources = Fx.sources(doses = listOf(Fx.dose("before", "2", T0 - 1), Fx.dose("at", "2", T0), Fx.dose("after", "2", T0 + MIN)),
            readings = listOf(GlucoseReading(T0, 120)))
        val map = Fx.pass(T0 + 2 * MIN, Fx.allOn(T0), sources)
        assertNull(map[Fx.rapidKey("before")])
        assertEquals(DeliveryState.PENDING, map.getValue(Fx.rapidKey("at")).state)
        assertEquals(DeliveryState.PENDING, map.getValue(Fx.rapidKey("after")).state)
    }

    @Test
    fun theActivationOfDexcomIsTheLaterOfItsTwoSwitches() {
        val settings = Fx.allOn(T0).copy(dexcomRapid = WriteSwitch(true, T0 + HOUR))
        assertEquals(T0 + HOUR, settings.activation(DeliveryKind.DEXCOM_RAPID))
        assertEquals(T0, settings.activation(DeliveryKind.DEXCOM_CARBS))
        assertNull(settings.copy(dexcom = WriteSwitch.OFF).activation(DeliveryKind.DEXCOM_RAPID))
    }

    /**
     * Regression of 2026-12-07: a dose and its meal recorded 22 ms apart reached the Dexcom app, but its web upload kept
     * only the meal. As bolus_ai's one treatment, both notes take the dose's instant and the insulin goes first.
     */
    @Test
    fun aMealBolusSendsBothNotesWithTheDoseInstantInsulinFirst() {
        val mealAt = T0 + 22
        val sources = Fx.sources(doses = listOf(Fx.dose("d", "1.5", T0)), meals = listOf(Fx.meal("a-meal", "5", mealAt, "d")),
            readings = listOf(reading))
        val map = Fx.pass(T0 + MIN, Fx.allOn(T0), sources)
        assertEquals("action=com.bolusai.ADD_INSULIN_EVENT;insulinType=FAST_ACTING;insulinUnits=1.5;timestamp=$T0;glucose=123",
            map.getValue(Fx.rapidKey("d")).payload)
        assertEquals("action=com.bolusai.ADD_MEAL_EVENT;carbs=5;timestamp=$T0;glucose=123", map.getValue(Fx.carbsKey("a-meal")).payload)
        val due = ExternalSyncPlanner.due(map.values, T0 + MIN, Fx.allOn(T0)).filter { it.kind.destination == Destination.DEXCOM }
        assertEquals(listOf(Fx.rapidKey("d"), Fx.carbsKey("a-meal")), due.map { it.key })
    }

    @Test
    fun aMealWithoutADoseOrWithTheSecondPartOfADualKeepsItsOwnInstant() {
        val sources = Fx.sources(doses = listOf(Fx.dose("first", "2", T0), Fx.dose("second", "1", T0 + HOUR)),
            meals = listOf(Fx.meal("alone", "10", T0 + 5 * MIN), Fx.meal("late", "20", T0 + HOUR + 22, "second")),
            plans = listOf(Fx.plan("p", "first", T0, "second")),
            readings = listOf(reading, GlucoseReading(T0 + HOUR, 140)))
        val map = Fx.pass(T0 + 2 * HOUR, Fx.allOn(T0), sources)
        assertEquals("action=com.bolusai.ADD_MEAL_EVENT;carbs=10;timestamp=${T0 + 5 * MIN};glucose=123",
            map.getValue(Fx.carbsKey("alone")).payload)
        assertEquals("action=com.bolusai.ADD_MEAL_EVENT;carbs=20;timestamp=${T0 + HOUR + 22};glucose=140",
            map.getValue(Fx.carbsKey("late")).payload)
    }

    /** ADR 0113: a rescue goes out exactly as the same meal without the mark, to both destinations. */
    @Test
    fun aRescueIsSentAsAnyMealWithoutADose() {
        val meal = Fx.meal("m", "15", T0)
        fun sent(meal: org.bolusai.meallog.MealEvent.Meal) =
            Fx.pass(T0 + MIN, Fx.allOn(T0), Fx.sources(meals = listOf(meal), readings = listOf(reading)))
        val map = sent(meal.copy(rescue = true))
        assertEquals(sent(meal), map)
        assertEquals("action=com.bolusai.ADD_MEAL_EVENT;carbs=15;timestamp=$T0;glucose=123", map.getValue(Fx.carbsKey("m")).payload)
        assertEquals(DeliveryState.PENDING, map.getValue(Fx.nsKey("m")).state)
    }

    /** Vectors of bolus_ai `test_treatment_produces_separate_rapid_and_rounded_carbs_events` (e48c4ab). */
    @Test
    fun aRapidDoseAndItsMealBecomeTwoNotesWithTheLegacyExtras() {
        val sources = Fx.sources(doses = listOf(Fx.dose("meal-1", "3.25", T0)), meals = listOf(Fx.meal("m", "42.5", T0, "meal-1")),
            readings = listOf(reading))
        val map = Fx.pass(T0 + MIN, Fx.allOn(T0), sources)
        assertEquals("action=com.bolusai.ADD_INSULIN_EVENT;insulinType=FAST_ACTING;insulinUnits=3.25;timestamp=$T0;glucose=123",
            map.getValue(Fx.rapidKey("meal-1")).payload)
        assertEquals("action=com.bolusai.ADD_MEAL_EVENT;carbs=43;timestamp=$T0;glucose=123", map.getValue(Fx.carbsKey("m")).payload)
    }

    /** bolus_ai `test_carbs_only_treatment_is_exported_and_half_rounds_up` and `test_basal_produces_long_acting_event`. */
    @Test
    fun carbsRoundHalfUpAndBasalIsLongActing() {
        assertEquals(11, DecimalText.gramsHalfUp("10.5"))
        assertEquals(43, DecimalText.gramsHalfUp("42.5"))
        assertEquals(42, DecimalText.gramsHalfUp("42.49"))
        assertNull(DecimalText.gramsHalfUp("4,5"))
        val sources = Fx.sources(meals = listOf(Fx.meal("c", "10.5", T0), Fx.meal("tiny", "0.4", T0), Fx.meal("zero", "0", T0)),
            basal = listOf(Fx.basal("b", "16", T0)), readings = listOf(reading))
        val map = Fx.pass(T0 + MIN, Fx.allOn(T0), sources)
        assertEquals("action=com.bolusai.ADD_MEAL_EVENT;carbs=11;timestamp=$T0;glucose=123", map.getValue(Fx.carbsKey("c")).payload)
        assertNull(map[Fx.carbsKey("tiny")])
        assertNull(map[Fx.carbsKey("zero")])
        assertEquals("action=com.bolusai.ADD_INSULIN_EVENT;insulinType=LONG_ACTING;insulinUnits=16.0;timestamp=$T0;glucose=123",
            map.getValue(Fx.basalKey("b")).payload)
    }

    /**
     * bolus_ai `test_missing_basal_glucose_is_enriched_from_nearest_direct_reading` (reading 80 s after the event) and
     * `test_missing_event_glucose_stays_empty_without_a_reading_in_safety_window` (reading 16 min 19 s before).
     */
    @Test
    fun withoutARealReadingWithin15MinutesTheNoteWaitsAndNeverInventsOne() {
        val event = 1_787_539_579_000L
        val near = Fx.sources(basal = listOf(Fx.basal("basal-1", "17", event)),
            readings = listOf(GlucoseReading(1_787_539_659_000L, 134)))
        assertEquals(DeliveryState.PENDING, Fx.pass(event + MIN, Fx.allOn(event), near).getValue(Fx.basalKey("basal-1")).state)
        val far = Fx.sources(basal = listOf(Fx.basal("basal-1", "17", event)),
            readings = listOf(GlucoseReading(1_787_538_600_000L, 140)))
        val waiting = Fx.pass(event + MIN, Fx.allOn(event), far).getValue(Fx.basalKey("basal-1"))
        assertEquals(DeliveryState.WAITING, waiting.state)
        assertEquals(ExternalSyncCodes.DEXCOM_NO_GLUCOSE, waiting.code)
        assertNull(waiting.payload)
    }

    @Test
    fun aReadingOutsideTheDexcomRangeOrAnUnreadableLogIsNoGlucose() {
        val dose = listOf(Fx.dose("d", "1", T0))
        val high = Fx.pass(T0 + MIN, Fx.allOn(T0), Fx.sources(doses = dose, readings = listOf(GlucoseReading(T0, 401))))
        assertEquals(ExternalSyncCodes.DEXCOM_NO_GLUCOSE, high.getValue(Fx.rapidKey("d")).code)
        val unreadable = Fx.pass(T0 + MIN, Fx.allOn(T0), Fx.sources(doses = dose, glucose = GlucoseRead.Unavailable("dexcom_log.x")))
        assertEquals(ExternalSyncCodes.DEXCOM_GLUCOSE_UNREADABLE, unreadable.getValue(Fx.rapidKey("d")).code)
        assertEquals("dexcom_log.x", unreadable.getValue(Fx.rapidKey("d")).detail)
    }

    @Test
    fun aWaitingNoteIsSentWhenItsReadingArrivesAndExpiresAfter48Hours() {
        val dose = listOf(Fx.dose("d", "1", T0))
        val first = Fx.pass(T0 + MIN, Fx.allOn(T0), Fx.sources(doses = dose))
        assertEquals(DeliveryState.WAITING, first.getValue(Fx.rapidKey("d")).state)
        val second = Fx.pass(T0 + 5 * MIN, Fx.allOn(T0), Fx.sources(doses = dose, readings = listOf(GlucoseReading(T0 + 4 * MIN, 99))), first)
        assertEquals(DeliveryState.PENDING, second.getValue(Fx.rapidKey("d")).state)
        val late = Fx.pass(T0 + 48 * HOUR + 1, Fx.allOn(T0), Fx.sources(doses = dose), first)
        assertEquals(DeliveryState.EXPIRED, late.getValue(Fx.rapidKey("d")).state)
        assertEquals(ExternalSyncCodes.DEXCOM_WINDOW_PASSED, late.getValue(Fx.rapidKey("d")).code)
    }

    @Test
    fun aVoidedEntryNotYetSentIsCancelledAndASentOneStaysSent() {
        val d = Fx.dose("d", "1", T0)
        val pending = Fx.pass(T0 + MIN, Fx.allOn(T0), Fx.sources(doses = listOf(d), readings = listOf(reading)))
        val voided = Fx.pass(T0 + 2 * MIN, Fx.allOn(T0), Fx.sources(voidedDoses = listOf(d), readings = listOf(reading)), pending)
        assertEquals(DeliveryState.CANCELLED, voided.getValue(Fx.rapidKey("d")).state)
        assertEquals(ExternalSyncCodes.ENTRY_VOIDED, voided.getValue(Fx.rapidKey("d")).code)
        val sent = pending + (Fx.rapidKey("d") to SendOutcomes.dexcomSent(pending.getValue(Fx.rapidKey("d")), T0 + MIN))
        val after = Fx.pass(T0 + 2 * MIN, Fx.allOn(T0), Fx.sources(voidedDoses = listOf(d), readings = listOf(reading)), sent)
        assertEquals(DeliveryState.SENT, after.getValue(Fx.rapidKey("d")).state)
    }

    @Test
    fun aCorrectionOfASentEntryIsNotSentAndOfAnUnsentOneOnlyTheCorrectionGoes() {
        val original = Fx.dose("d", "1", T0)
        val correction = Fx.dose("d2", "1.5", T0, replaces = "d")
        val first = Fx.pass(T0 + MIN, Fx.allOn(T0), Fx.sources(doses = listOf(original), readings = listOf(reading)))
        val sent = first + (Fx.rapidKey("d") to SendOutcomes.dexcomSent(first.getValue(Fx.rapidKey("d")), T0 + MIN))
        val corrected = Fx.sources(doses = listOf(correction), replacedDoses = listOf(original), readings = listOf(reading))
        val afterSent = Fx.pass(T0 + 2 * MIN, Fx.allOn(T0), corrected, sent)
        assertEquals(DeliveryState.CANCELLED, afterSent.getValue(Fx.rapidKey("d2")).state)
        assertEquals(ExternalSyncCodes.DEXCOM_ORIGINAL_SENT, afterSent.getValue(Fx.rapidKey("d2")).code)
        val afterUnsent = Fx.pass(T0 + 2 * MIN, Fx.allOn(T0), corrected, first)
        assertEquals(ExternalSyncCodes.ENTRY_REPLACED, afterUnsent.getValue(Fx.rapidKey("d")).code)
        assertEquals(DeliveryState.PENDING, afterUnsent.getValue(Fx.rapidKey("d2")).state)
        assertTrue(afterUnsent.getValue(Fx.rapidKey("d2")).payload!!.contains("insulinUnits=1.5"))
    }

    @Test
    fun anUnreadableLedgerCancelsNothingAndIsReported() {
        val d = Fx.dose("d", "1", T0)
        val first = Fx.pass(T0 + MIN, Fx.allOn(T0), Fx.sources(doses = listOf(d), readings = listOf(reading)))
        val result = ExternalSyncPlanner.reconcile(T0 + 2 * MIN, Fx.allOn(T0),
            Fx.sources(doseRead = LedgerRead.Failed("dose_ledger.read_failed"), readings = listOf(reading)), first)
        assertTrue(result.changed.none { it.key == Fx.rapidKey("d") })
        assertTrue("dose_ledger.read_failed" in result.unreadable)
    }

    @Test
    fun aSendLostByARestartIsNeverResentAutomatically() {
        val dexcomOnly = Fx.allOn(T0).copy(nightscoutTreatments = WriteSwitch.OFF)
        val first = Fx.pass(T0 + MIN, dexcomOnly, Fx.sources(doses = listOf(Fx.dose("d", "1", T0)), readings = listOf(reading)))
        val sending = first.mapValues { SendOutcomes.sending(it.value, T0 + MIN) }
        val restarted = Fx.pass(T0 + 3 * MIN, dexcomOnly, Fx.sources(doses = listOf(Fx.dose("d", "1", T0)), readings = listOf(reading)), sending)
        val delivery = restarted.getValue(Fx.rapidKey("d"))
        assertEquals(DeliveryState.ATTENTION, delivery.state)
        assertEquals(ExternalSyncCodes.DEXCOM_OUTCOME_UNKNOWN, delivery.code)
        assertTrue(ExternalSyncPlanner.due(restarted.values, T0 + 3 * MIN, dexcomOnly).isEmpty())
        val sources = Fx.sources(doses = listOf(Fx.dose("d", "1", T0)), readings = listOf(reading))
        // «Reintentar» alone is refused: it may already be in Dexcom; only the explicit duplicate-accepting tap sends it.
        assertEquals(ManualOutcome.Refused(ExternalSyncCodes.DUPLICATE_NEEDS_CONFIRMATION),
            ExternalSyncPlanner.retry(delivery.key, T0 + 4 * MIN, dexcomOnly, sources, restarted, acceptDuplicate = false))
        val retried = (ExternalSyncPlanner.retry(delivery.key, T0 + 4 * MIN, dexcomOnly, sources, restarted,
            acceptDuplicate = true) as ManualOutcome.Created).delivery
        assertEquals(delivery.key, retried.key)
        assertEquals(DeliveryState.PENDING, retried.state)
    }

    @Test
    fun turningTheSwitchOffCancelsWhatWasNotSent() {
        val first = Fx.pass(T0 + MIN, Fx.allOn(T0), Fx.sources(doses = listOf(Fx.dose("d", "1", T0))))
        val off = Fx.pass(T0 + 2 * MIN, Fx.allOn(T0).copy(dexcom = WriteSwitch.OFF), Fx.sources(doses = listOf(Fx.dose("d", "1", T0))), first)
        assertEquals(ExternalSyncCodes.SWITCH_OFF, off.getValue(Fx.rapidKey("d")).code)
        assertEquals(DeliveryState.CANCELLED, off.getValue(Fx.rapidKey("d")).state)
    }

    @Test
    fun theReceiverMissingWaitsAndABroadcastErrorRetriesWithTheSameKey() {
        val first = Fx.pass(T0 + MIN, Fx.allOn(T0), Fx.sources(doses = listOf(Fx.dose("d", "1", T0)), readings = listOf(reading)))
        val d = first.getValue(Fx.rapidKey("d"))
        assertEquals(ExternalSyncCodes.DEXCOM_RECEIVER_UNAVAILABLE, SendOutcomes.dexcomUnavailable(d, T0).code)
        val failed = SendOutcomes.dexcomFailed(SendOutcomes.sending(d, T0), "SecurityException", T0)
        assertEquals(DeliveryState.RETRY, failed.state)
        assertEquals(d.key, failed.key)
        assertEquals(T0 + MIN, failed.nextAttemptAtEpochMs)
        assertTrue(ExternalSyncPlanner.due(listOf(failed), T0 + 30_000, Fx.allOn(T0)).isEmpty())
        assertEquals(listOf(failed), ExternalSyncPlanner.due(listOf(failed), T0 + MIN, Fx.allOn(T0)))
    }

    /** Owner request of 2026-12-06: an entry before the activation is sent only by hand, once. */
    @Test
    fun aPreActivationEntryIsSentByHandOnceAndASecondTapCreatesNothing() {
        val sources = Fx.sources(doses = listOf(Fx.dose("pizza", "4", T0 - HOUR)), readings = listOf(GlucoseReading(T0 - HOUR + 3 * MIN, 140)))
        val settings = Fx.allOn(T0)
        val auto = Fx.pass(T0 + MIN, settings, sources)
        assertNull(auto[Fx.rapidKey("pizza")])
        val first = ExternalSyncPlanner.requestManual(DeliveryKind.DEXCOM_RAPID, "pizza", T0 + MIN, settings, sources, auto)
        first as ManualOutcome.Created
        assertTrue(first.delivery.manual)
        assertEquals(DeliveryState.PENDING, first.delivery.state)
        assertEquals("action=com.bolusai.ADD_INSULIN_EVENT;insulinType=FAST_ACTING;insulinUnits=4.0;timestamp=${T0 - HOUR};glucose=140",
            first.delivery.payload)
        val stored = auto + (first.delivery.key to first.delivery)
        // The pass keeps it: the activation instant never cancels a delivery the user asked for.
        val passed = Fx.pass(T0 + 2 * MIN, settings, sources, stored)
        assertEquals(DeliveryState.PENDING, passed.getValue(Fx.rapidKey("pizza")).state)
        val second = ExternalSyncPlanner.requestManual(DeliveryKind.DEXCOM_RAPID, "pizza", T0 + 3 * MIN, settings, sources, passed)
        assertEquals(ManualOutcome.Existing(passed.getValue(Fx.rapidKey("pizza"))), second)
    }

    @Test
    fun aManualSendOutsideTheWindowOrWithoutGlucoseSaysWhyAndSendsNothing() {
        val settings = Fx.allOn(T0)
        val old = Fx.sources(doses = listOf(Fx.dose("old", "4", T0 - 49 * HOUR)))
        assertEquals(ManualOutcome.Refused(ExternalSyncCodes.DEXCOM_WINDOW_PASSED),
            ExternalSyncPlanner.requestManual(DeliveryKind.DEXCOM_RAPID, "old", T0, settings, old, emptyMap()))
        val blind = Fx.sources(doses = listOf(Fx.dose("blind", "4", T0 - HOUR)), readings = listOf(GlucoseReading(T0 - 20 * MIN, 120)))
        val outcome = ExternalSyncPlanner.requestManual(DeliveryKind.DEXCOM_RAPID, "blind", T0, settings, blind, emptyMap())
        outcome as ManualOutcome.Created
        assertEquals(DeliveryState.WAITING, outcome.delivery.state)
        assertEquals(ExternalSyncCodes.DEXCOM_NO_GLUCOSE, outcome.delivery.code)
        assertTrue(ExternalSyncPlanner.due(listOf(outcome.delivery), T0, settings).isEmpty())
        assertEquals(ManualOutcome.Refused(ExternalSyncCodes.SWITCH_OFF), ExternalSyncPlanner.requestManual(
            DeliveryKind.DEXCOM_RAPID, "blind", T0, ExternalSyncSettings.DEFAULT, blind, emptyMap()))
        assertEquals(ManualOutcome.Refused(ExternalSyncCodes.ENTRY_NOT_FOUND), ExternalSyncPlanner.requestManual(
            DeliveryKind.DEXCOM_RAPID, "none", T0, settings, blind, emptyMap()))
    }

    /** A dual bolus works as its parts: first dose, its meal's carbs and the second dose, each with its own instant. */
    @Test
    fun aDualBolusIsSentAsItsPartsWithTheirOwnInstants() {
        val first = Fx.dose("first", "2", T0)
        val second = Fx.dose("second", "1.5", T0 + 2 * HOUR)
        val pizza = Fx.meal("pizza", "80", T0, "first", fat = "30", protein = "25")
        val readings = listOf(GlucoseReading(T0 + MIN, 150), GlucoseReading(T0 + 2 * HOUR - MIN, 180))
        val sources = Fx.sources(doses = listOf(first, second), meals = listOf(pizza), readings = readings,
            plans = listOf(Fx.plan("plan", "first", T0, "second")))
        val map = Fx.pass(T0 + 3 * HOUR, Fx.allOn(T0 - HOUR), sources)
        assertTrue(map.getValue(Fx.rapidKey("first")).payload!!.contains("timestamp=$T0;glucose=150"))
        assertTrue(map.getValue(Fx.carbsKey("pizza")).payload!!.contains("carbs=80;timestamp=$T0"))
        assertTrue(map.getValue(Fx.rapidKey("second")).payload!!.contains("insulinUnits=1.5;timestamp=${T0 + 2 * HOUR};glucose=180"))
        val due = ExternalSyncPlanner.due(map.values, T0 + 3 * HOUR, Fx.allOn(T0 - HOUR)).map { it.key }
        assertTrue(due.indexOf(Fx.rapidKey("first")) < due.indexOf(Fx.rapidKey("second")))
    }
}
