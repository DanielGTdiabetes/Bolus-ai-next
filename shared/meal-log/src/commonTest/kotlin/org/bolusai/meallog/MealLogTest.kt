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
}
