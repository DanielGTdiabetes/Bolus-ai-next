package org.bolusai.meallog

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** ADR 0037: the local meal log. Synthetic meals only. */
class MealLogTest {
    private var now = 1_000L
    private val store = InMemoryMealLog()
    private val log = MealHistoryLog(store, { now }, "test/synthetic")

    private fun state() = (log.read() as MealLogRead.Available).state

    @Test fun anUnstartedLogKnowsNothingAndRejectsMeals() {
        assertEquals(MealLogState(null, emptyList(), emptyList()), state())
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.TRACKING_NOT_STARTED), log.noteMeal("m1", MealNote("40")))
        assertNull(state().trackingSinceEpochMs)
    }

    @Test fun trackingStartsOnceAtTheInjectedInstant() {
        assertEquals(MealAppendOutcome.Appended, log.startTracking("t1"))
        now = 2_000
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.TRACKING_ALREADY_STARTED), log.startTracking("t2"))
        assertEquals(1_000L, state().trackingSinceEpochMs)
    }

    @Test fun aMealKeepsWhatWasStatedAndUnknownNutrientsStayUnknown() {
        log.startTracking("t1")
        now = 5_000
        assertEquals(MealAppendOutcome.Appended,
            log.noteMeal("m1", MealNote("45.5", fiberText = "6", name = "Comida sintética"), doseEventId = "d1"))
        assertEquals(listOf(MealEvent.Meal("m1", 5_000, "test/synthetic", "45.5", "6", null, null, "Comida sintética", "d1")),
            state().meals)
        // Zero carbohydrates is a statement, not an absence.
        assertEquals(MealAppendOutcome.Appended, log.noteMeal("m2", MealNote("0", proteinText = "30")))
    }

    @Test fun aRetryIsNotASecondMealAndAnotherMealUnderTheSameIdIsAConflict() {
        log.startTracking("t1")
        log.noteMeal("m1", MealNote("40"))
        now = 9_000
        assertEquals(MealAppendOutcome.Replayed, log.noteMeal("m1", MealNote("40")))
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.EVENT_ID_CONFLICT), log.noteMeal("m1", MealNote("41")))
        assertEquals(1, state().meals.size)
        assertEquals(1_000L, state().meals.single().atEpochMs)
    }

    @Test fun malformedMealsAreRejectedWithStableCodes() {
        log.startTracking("t1")
        for (text in listOf("", "1,5", "01", "1.50", "-1", "1e2", "1234567", "1.2345")) {
            assertEquals(MealAppendOutcome.Rejected(MealLogCodes.QUANTITY_NOT_CANONICAL), log.noteMeal("m1", MealNote(text)), text)
            assertEquals(MealAppendOutcome.Rejected(MealLogCodes.QUANTITY_NOT_CANONICAL),
                log.noteMeal("m1", MealNote("10", fatText = text)), text)
        }
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.INVALID_NAME), log.noteMeal("m1", MealNote("10", name = " ")))
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.INVALID_NAME), log.noteMeal("m1", MealNote("10", name = "a\nb")))
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.INVALID_EVENT_ID), log.noteMeal("m 1", MealNote("10")))
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.INVALID_EVENT_ID), log.noteMeal("m1", MealNote("10"), "d 1"))
        now = 500
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.CLOCK_BEFORE_TRACKING), log.noteMeal("m1", MealNote("10")))
        assertEquals(emptyList(), state().meals)
    }

    @Test fun aVoidedMealLeavesTheListAndStaysForAudit() {
        log.startTracking("t1")
        log.noteMeal("m1", MealNote("40"))
        log.noteMeal("m2", MealNote("20"))
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.UNKNOWN_MEAL), log.voidMeal("v0", "nope"))
        assertEquals(MealAppendOutcome.Appended, log.voidMeal("v1", "m1"))
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.ALREADY_VOIDED), log.voidMeal("v2", "m1"))
        assertEquals(listOf("m2"), state().meals.map { it.eventId })
        assertEquals(listOf("m1"), state().voided.map { it.eventId })
    }

    @Test fun inconsistentEventsFoldToNothing() {
        val meal = MealEvent.Meal("m1", 2, "w", "10", null, null, null, null, null)
        assertNull(MealLogState.fold(listOf(meal)))
        val start = MealEvent.TrackingStarted("t1", 1, "w")
        assertNull(MealLogState.fold(listOf(start, meal, meal)))
        assertNull(MealLogState.fold(listOf(start, MealEvent.Void("v1", 3, "w", "m1"))))
        assertNull(MealLogState.fold(listOf(start, start.copy(eventId = "t2"))))
    }

    // ADR 0045: correction, stated instant and note.

    @Test fun aCorrectionReplacesTheMealKeepsItForAuditAndItsDose() {
        log.startTracking("t1")
        now = 5_000
        log.noteMeal("m1", MealNote("40", name = "Pasta"), "d1")
        val original = state().meals.single()
        now = 9_000
        assertEquals(MealAppendOutcome.Appended,
            log.correctMeal("c1", original, MealNote("45", "3", null, "10", "Pasta con atún"), 4_000, "media ración"))
        val corrected = state().meals.single()
        assertEquals(MealEvent.Meal("c1", 9_000, "test/synthetic", "45", "3", null, "10", "Pasta con atún", "d1", 4_000,
            "media ración", "m1"), corrected)
        assertEquals(4_000L, corrected.takenAtEpochMs)
        assertEquals(listOf(original), state().replaced)
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.ALREADY_REPLACED), log.voidMeal("v1", "m1"))
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.ALREADY_REPLACED),
            log.correctMeal("c2", original, MealNote("1"), 4_000, null))
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.CORRECTION_DOSE_MISMATCH),
            store.append(corrected.copy(eventId = "c3", replacesEventId = "c1", doseEventId = null)))
    }

    @Test fun aMealStatedInstantIsNeverAfterTheNoteNorBeforeTheTrackingStart() {
        log.startTracking("t1")
        now = 5_000
        log.noteMeal("m1", MealNote("40"))
        val original = state().meals.single()
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.OCCURRED_AFTER_NOTE),
            log.correctMeal("c1", original, MealNote("40"), 5_001, null))
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.OCCURRED_BEFORE_TRACKING),
            log.correctMeal("c2", original, MealNote("40"), 999, null))
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.INVALID_NOTE),
            log.correctMeal("c3", original, MealNote("40"), 1_000, " "))
        log.voidMeal("v1", "m1")
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.ALREADY_VOIDED),
            log.correctMeal("c4", original, MealNote("40"), 1_000, null))
    }

    /** ADR 0113: the mark is a field of its own, never the name, the amount or the absence of a dose. */
    @Test fun aRescueIsMarkedAndAMealIsNot() {
        log.startTracking("t1")
        now = 5_000
        assertEquals(MealAppendOutcome.Appended, log.noteRescue("r1", "15", 4_000, modes = setOf(MealMode.SICK)))
        assertEquals(MealAppendOutcome.Appended, log.noteMeal("m1", MealNote("15", name = "Rescate")))
        assertEquals(MealEvent.Meal("r1", 5_000, "test/synthetic", "15", null, null, null, null, null, 4_000, null, null,
            setOf(MealMode.SICK), rescue = true), state().meals.single { it.eventId == "r1" })
        assertEquals(listOf("m1" to false, "r1" to true), state().meals.map { it.eventId to it.rescue }.sortedBy { it.first })
    }

    @Test fun aRescueRetryIsNotASecondOneAndAMealUnderItsIdIsAConflict() {
        log.startTracking("t1")
        now = 5_000
        log.noteRescue("r1", "15", 4_000)
        now = 6_000
        assertEquals(MealAppendOutcome.Replayed, log.noteRescue("r1", "15", 4_000))
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.EVENT_ID_CONFLICT), log.noteRescue("r1", "20", 4_000))
        // The same carbohydrates at the same hour without the mark are another statement.
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.EVENT_ID_CONFLICT),
            store.append(state().meals.single().copy(rescue = false)))
        assertEquals(1, state().meals.size)
    }

    @Test fun aRescueNeverHasADoseAndFollowsTheRulesOfAnyMeal() {
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.TRACKING_NOT_STARTED), log.noteRescue("r1", "15", 900))
        log.startTracking("t1")
        now = 5_000
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.RESCUE_WITH_DOSE), store.append(
            MealEvent.Meal("r1", 5_000, "w", "15", null, null, null, null, "d1", rescue = true)))
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.QUANTITY_NOT_CANONICAL), log.noteRescue("r1", "15,5", 4_000))
        assertEquals(emptyList(), state().meals)
    }

    @Test fun aCorrectionKeepsTheRescueAndCannotAddNorRemoveIt() {
        log.startTracking("t1")
        now = 5_000
        log.noteRescue("r1", "15", 4_000)
        log.noteMeal("m1", MealNote("40"))
        now = 6_000
        val rescue = state().meals.single { it.eventId == "r1" }
        assertEquals(MealAppendOutcome.Appended, log.correctMeal("r2", rescue, MealNote("20"), 3_000, null))
        val corrected = state().meals.single { it.eventId == "r2" }
        assertEquals(listOf<Any?>(true, "20", 3_000L), listOf(corrected.rescue, corrected.carbsText, corrected.takenAtEpochMs))
        val mismatch = MealAppendOutcome.Rejected(MealLogCodes.CORRECTION_RESCUE_MISMATCH)
        assertEquals(mismatch, store.append(MealEvent.Meal("r3", 6_000, "w", "20", null, null, null, null, null, 3_000, null, "r2")))
        assertEquals(mismatch, store.append(
            MealEvent.Meal("m2", 6_000, "w", "40", null, null, null, null, null, 3_000, null, "m1", rescue = true)))
    }

    /** ADR 0079: a meal carries the modes on when it was noted and a correction keeps them. */
    @Test fun aMealCarriesItsModesAndACorrectionKeepsThem() {
        log.startTracking("t1")
        now = 2_000
        assertEquals(MealAppendOutcome.Appended, log.noteMeal("m1", MealNote("40"), modes = setOf(MealMode.ALCOHOL)))
        val original = state().meals.single()
        assertEquals(setOf(MealMode.ALCOHOL), original.modes)
        now = 3_000
        assertEquals(MealAppendOutcome.Appended, log.correctMeal("c1", original, MealNote("30"), 2_000, null))
        assertEquals(setOf(MealMode.ALCOHOL), state().meals.single().modes)
        assertEquals(MealAppendOutcome.Rejected(MealLogCodes.CORRECTION_DOSE_MISMATCH), store.append(
            MealEvent.Meal("c2", 3_000, "w", "20", null, null, null, null, null, 2_000, null, "c1")))
        assertEquals("sick,alcohol", MealMode.encode(setOf(MealMode.ALCOHOL, MealMode.SICK)))
        assertEquals(setOf(MealMode.SICK), MealMode.decode("sick"))
        listOf("", "alcohol,sick", "sport").forEach { assertNull(MealMode.decode(it), it) }
    }

    /** ADR 0131: the check read by hand accepts exactly what the pattern does. */
    @Test
    fun theCanonicalFormIsThatOfItsPattern() {
        val pattern = Regex("^(0|[1-9][0-9]{0,5})(\\.[0-9]{0,2}[1-9])?$")
        var texts = listOf("")
        repeat(7) { texts = texts + texts.filter { t -> t.length == it }.flatMap { t -> listOf("0", "1", ".", "x").map { c -> t + c } } }
        val long = listOf("999999", "1000000", "123456.789", "1234567.1", "1.2345", "12.340", "1\n", "\n1", "\u0661", "-1", "1,5", " 1")
        (texts + long).forEach { assertEquals(pattern.matches(it), MealEvents.isQuantity(it), it) }
    }
}
