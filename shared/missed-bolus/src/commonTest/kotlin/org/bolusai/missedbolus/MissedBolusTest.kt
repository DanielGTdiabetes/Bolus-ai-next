package org.bolusai.missedbolus

import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.LedgerState
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealLogState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** ADR 0086 with synthetic logs only. Instants are milliseconds from an arbitrary origin; one minute is [M]. */
class MissedBolusTest {
    private val M = 60_000L
    private val w = "test"
    private val delay = MissedBolusRules.DELAY_MS

    private fun meals(vararg events: MealEvent): MealLogRead =
        MealLogRead.Available(checkNotNull(MealLogState.fold(listOf(MealEvent.TrackingStarted("ms", 0, w)) + events)))

    private fun doses(vararg events: DoseEvent, since: Long = 0): LedgerRead =
        LedgerRead.Available(checkNotNull(LedgerState.fold(listOf(DoseEvent.TrackingStarted("ds", since, w)) + events)))

    private fun meal(id: String, at: Long, carbs: String, dose: String? = null, occurred: Long? = null, replaces: String? = null) =
        MealEvent.Meal(id, at, w, carbs, null, null, null, null, dose, occurred, null, replaces)

    private fun dose(id: String, at: Long, occurred: Long? = null, replaces: String? = null) =
        DoseEvent.Dose(id, at, w, "4", DoseOrigin.USER_NOTE, null, occurred, null, replaces)

    private fun decide(now: Long, meals: MealLogRead, doses: LedgerRead = doses(), started: Long = 0,
                       marks: Map<String, MissedBolusMark> = emptyMap()) =
        MissedBolusReminder.decide(now, started, marks, meals, doses)

    private fun known(decision: MissedBolusDecision) = decision as MissedBolusDecision.Known

    private val nothing = MissedBolusDecision.Known(emptyList(), null, emptySet())

    @Test fun theFiguresAreTheOwners() {
        assertEquals(30L * 60_000L, MissedBolusRules.DELAY_MS)
        assertEquals(15, MissedBolusRules.MIN_CARBS_GRAMS)
    }

    @Test fun aMealBelowFifteenGramsIsNeverReminded() {
        val log = meals(meal("a", 60 * M, "14.999"))
        assertEquals(nothing, decide(61 * M, log))
        assertEquals(nothing, decide(200 * M, log))
    }

    @Test fun aMealOfExactlyFifteenGramsIsRemindedThirtyMinutesAfterItWasEaten() {
        val log = meals(meal("a", 60 * M, "15"))
        assertEquals(MissedBolusDecision.Known(emptyList(), 60 * M + delay, emptySet()), decide(61 * M, log))
        val due = known(decide(60 * M + delay, log))
        assertEquals(listOf(MissedMeal("a", "a", 60 * M, "15", 60 * M + delay)), due.notifyNow)
        assertNull(due.nextAlarmEpochMs)
        assertEquals(setOf("a"), due.stillMissing)
    }

    @Test fun theMinimumIsReadExactlyFromTheCanonicalText() {
        assertEquals(false, MissedBolusReminder.reachesMinimum("0"))
        assertEquals(false, MissedBolusReminder.reachesMinimum("14.999"))
        assertEquals(true, MissedBolusReminder.reachesMinimum("15"))
        assertEquals(true, MissedBolusReminder.reachesMinimum("15.5"))
        assertEquals(true, MissedBolusReminder.reachesMinimum("120"))
        // Not a canonical quantity: unknown, never zero.
        for (text in listOf("", "abc", "015", "15,5", "-20", "15.", " 15")) assertNull(MissedBolusReminder.reachesMinimum(text), text)
    }

    @Test fun anUnreadableAmountIsNotRemindedAndNotTakenAsZero() {
        // The storage refuses such a meal; a state built around that check still never reminds it.
        val state = MealLogState(0, listOf(meal("a", 60 * M, "veinte")), emptyList())
        assertEquals(nothing, decide(200 * M, MealLogRead.Available(state)))
    }

    @Test fun aMealNotedWithItsDoseIsNeverReminded() {
        assertEquals(nothing, decide(200 * M, meals(meal("m-d1", 60 * M, "45", dose = "d1")), doses(dose("d1", 60 * M))))
    }

    /** ADR 0113: a rescue never waits for a dose, whatever its amount; a correction of it is still a rescue. */
    @Test fun theRescueOfALowGlucoseIsNeverReminded() {
        val rescue = meal("a", 60 * M, "45").copy(rescue = true)
        assertEquals(nothing, decide(200 * M, meals(rescue)))
        assertEquals(nothing, decide(200 * M, meals(rescue, rescue.copy(eventId = "b", atEpochMs = 61 * M, carbsText = "60",
            occurredAtEpochMs = 60 * M, replacesEventId = "a"))))
        // It is not an unreadable ledger either: with nothing else to remind, the doses are not even needed.
        assertEquals(nothing, decide(200 * M, meals(rescue), LedgerRead.Failed("dose_ledger.read_failed")))
        // A meal beside it keeps its own reminder.
        assertEquals(listOf("c"), known(decide(200 * M, meals(rescue, meal("c", 65 * M, "45")))).notifyNow.map { it.mealId })
    }

    @Test fun aDoseGivenAtOrAfterTheMealClosesIt() {
        val log = meals(meal("a", 60 * M, "45"))
        assertEquals(nothing, decide(200 * M, log, doses(dose("d", 60 * M))))
        assertEquals(nothing, decide(200 * M, log, doses(dose("d", 75 * M))))
    }

    @Test fun aDoseNotedAfterTheMealClosesItWhateverHourItDeclares() {
        // Noted at 0:65 as given at 0:50, before the meal of 0:60: the user is handling that meal's insulin.
        val log = meals(meal("a", 60 * M, "45"))
        assertEquals(nothing, decide(200 * M, log, doses(dose("d", 65 * M, occurred = 50 * M))))
    }

    @Test fun aPreBolusNotedApartBeforeTheMealIsAKnownLimit() {
        // Given and noted at 0:45, before the meal noted at 0:60: no approved window ties it to the meal.
        val due = known(decide(60 * M + delay, meals(meal("a", 60 * M, "45")), doses(dose("d", 45 * M))))
        assertEquals(listOf("a"), due.notifyNow.map { it.mealId })
    }

    @Test fun aVoidedDoseDoesNotCountAndACorrectedOneKeepsItsFirstNotingInstant() {
        val log = meals(meal("a", 60 * M, "45"))
        val voided = doses(dose("d", 70 * M), DoseEvent.Void("v", 71 * M, w, "d"))
        assertEquals(listOf("a"), known(decide(60 * M + delay, log, voided)).notifyNow.map { it.mealId })
        // A dose noted at 0:10 and corrected at 0:70 is still one noted before the meal.
        val corrected = doses(dose("d", 10 * M), dose("d2", 70 * M, occurred = 10 * M, replaces = "d"))
        assertEquals(listOf("a"), known(decide(60 * M + delay, log, corrected)).notifyNow.map { it.mealId })
    }

    @Test fun aVoidedMealIsNeverRemindedAndItsNoticeIsWithdrawn() {
        val log = meals(meal("a", 60 * M, "45"), MealEvent.Void("v", 95 * M, w, "a"))
        assertEquals(nothing, decide(200 * M, log, marks = mapOf("a" to MissedBolusMark.NOTIFIED)))
    }

    @Test fun aCorrectedMealKeepsItsIdentitySoItIsNeverRemindedTwice() {
        val corrected = meals(meal("a", 60 * M, "45"), meal("b", 100 * M, "50", occurred = 70 * M, replaces = "a"))
        // Already notified for «a» at 0:90: its correction to 0:70 (due 1:40) is the same meal.
        val after = known(decide(110 * M, corrected, marks = mapOf("a" to MissedBolusMark.NOTIFIED)))
        assertEquals(emptyList(), after.notifyNow)
        assertNull(after.nextAlarmEpochMs)
        assertEquals(setOf("a"), after.stillMissing)
        // Never notified: the version in force is what the notice shows, under the first identity.
        assertEquals(listOf(MissedMeal("a", "b", 70 * M, "50", 70 * M + delay)), known(decide(110 * M, corrected)).notifyNow)
    }

    @Test fun aMealCorrectedBelowTheMinimumIsWithdrawn() {
        val corrected = meals(meal("a", 60 * M, "45"), meal("b", 100 * M, "10", occurred = 60 * M, replaces = "a"))
        assertEquals(nothing, decide(110 * M, corrected, marks = mapOf("a" to MissedBolusMark.NOTIFIED)))
    }

    @Test fun aMealNotedAfterItsMarkHadPassedIsNotAForgettingInProgress() {
        // Eaten at 0:20, noted at 0:60: the 30 minutes had already passed when it was noted.
        assertEquals(nothing, decide(200 * M, meals(meal("a", 60 * M, "45", occurred = 20 * M))))
        // Eaten at 0:40, noted at 0:60: still within the 30 minutes, reminded at 1:10.
        assertEquals(40 * M + delay, known(decide(60 * M, meals(meal("a", 60 * M, "45", occurred = 40 * M)))).nextAlarmEpochMs)
    }

    @Test fun mealsNotedBeforeTheReminderStartedAreNeverReminded() {
        val log = meals(meal("old", 10 * M, "45"), meal("new", 60 * M, "45"))
        assertEquals(listOf("new"), known(decide(200 * M, log, started = 30 * M)).notifyNow.map { it.mealId })
    }

    @Test fun anUnreadableOrUnstartedDoseLedgerNeverClaimsNoDose() {
        val log = meals(meal("a", 60 * M, "45"))
        assertEquals(MissedBolusDecision.Unknown(MissedBolusCodes.DOSE_LOG_UNREADABLE),
            decide(200 * M, log, LedgerRead.Failed("dose_ledger.read_failed")))
        assertEquals(MissedBolusDecision.Unknown(MissedBolusCodes.DOSE_LOG_NOT_STARTED),
            decide(200 * M, log, LedgerRead.Available(LedgerState(null, emptyList(), emptyList()))))
        // Started after the meal was eaten: the ledger cannot say whether a dose was given for it.
        assertEquals(nothing, decide(200 * M, log, doses(since = 61 * M)))
        assertEquals(MissedBolusDecision.Unknown(MissedBolusCodes.MEAL_LOG_UNREADABLE),
            decide(200 * M, MealLogRead.Failed("meal_log.read_failed")))
    }

    @Test fun anUnreadableDoseLedgerDoesNotMatterWithoutAnyMealToRemind() {
        assertEquals(nothing, decide(200 * M, meals(meal("a", 60 * M, "10")), LedgerRead.Failed("dose_ledger.read_failed")))
    }

    @Test fun aRestartHalfwayThroughTheWaitGivesTheSameAlarmAndTheNoticeOnTime() {
        val log = meals(meal("a", 60 * M, "45"))
        // Before and after a restart nothing but the stored logs and marks is read: the same alarm.
        assertEquals(known(decide(70 * M, log)), known(decide(80 * M, log)))
        // The alarm was lost; the next run after the mark shows the notice once and then never again.
        assertEquals(listOf("a"), known(decide(120 * M, log)).notifyNow.map { it.mealId })
        assertEquals(emptyList(), known(decide(121 * M, log, marks = mapOf("a" to MissedBolusMark.NOTIFIED))).notifyNow)
    }

    @Test fun twoMealsInARowAreRemindedEachOnItsOwnMark() {
        val log = meals(meal("a", 60 * M, "45"), meal("b", 70 * M, "30"))
        assertEquals(60 * M + delay, known(decide(71 * M, log)).nextAlarmEpochMs)
        val first = known(decide(60 * M + delay, log))
        assertEquals(listOf("a"), first.notifyNow.map { it.mealId })
        assertEquals(70 * M + delay, first.nextAlarmEpochMs)
        val marked = mapOf("a" to MissedBolusMark.NOTIFIED)
        assertEquals(listOf("b"), known(decide(70 * M + delay, log, marks = marked)).notifyNow.map { it.mealId })
        // Both due when nothing ran in between: oldest first.
        assertEquals(listOf("a", "b"), known(decide(200 * M, log)).notifyNow.map { it.mealId })
        // A dose after the second meal closes both.
        assertEquals(nothing, decide(200 * M, log, doses(dose("d", 120 * M))))
    }

    @Test fun aDismissedNoticeIsNeverShownAgain() {
        val decision = known(decide(200 * M, meals(meal("a", 60 * M, "45")), marks = mapOf("a" to MissedBolusMark.DISMISSED)))
        assertEquals(emptyList(), decision.notifyNow)
        assertNull(decision.nextAlarmEpochMs)
    }

    @Test fun marksKeepTheirStorageCodes() {
        assertEquals(MissedBolusMark.NOTIFIED, MissedBolusMark.fromCode("notified"))
        assertEquals(MissedBolusMark.DISMISSED, MissedBolusMark.fromCode("dismissed"))
        assertNull(MissedBolusMark.fromCode("shown"))
    }
}
