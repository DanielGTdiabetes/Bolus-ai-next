package org.bolusai.hyporescue

import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealLogState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** ADR 0113 with synthetic logs only. Instants are milliseconds from an arbitrary origin; one minute is [M]. */
class HypoRescueTest {
    private val M = 60_000L
    private val w = "test"

    private fun meals(vararg events: MealEvent): MealLogRead =
        MealLogRead.Available(checkNotNull(MealLogState.fold(listOf(MealEvent.TrackingStarted("ms", 0, w)) + events)))

    private fun rescue(id: String, at: Long, carbs: String = "15", taken: Long? = null, replaces: String? = null) =
        MealEvent.Meal(id, at, w, carbs, null, null, null, null, null, taken, null, replaces, rescue = true)

    private fun known(now: Long, meals: MealLogRead, shown: Set<String> = emptySet()) =
        HypoRescueReminder.decide(now, shown, meals) as HypoRescueDecision.Known

    @Test fun theFiguresAreThoseOfTheRuleOf15() {
        assertEquals(15, HypoRescueRules.PROPOSED_CARBS_GRAMS)
        assertEquals(15, HypoRescueRules.RECHECK_MINUTES)
        assertEquals(75 * M, HypoRescueRules.recheckAt(60 * M))
    }

    @Test fun aRescueIsRemindedOnceFifteenMinutesAfterItWasTaken() {
        val log = meals(rescue("a", 62 * M, taken = 60 * M))
        assertEquals(HypoRescueDecision.Known(emptyList(), 75 * M, setOf("a")), known(74 * M, log))
        val due = known(75 * M, log)
        assertEquals(listOf(RescueRecheck("a", 60 * M, "15", 75 * M)), due.notifyNow)
        assertNull(due.nextAlarmEpochMs)
        // Shown: never again, while its notice may stay on screen.
        assertEquals(HypoRescueDecision.Known(emptyList(), null, setOf("a")), known(80 * M, log, setOf("a")))
    }

    @Test fun aNoticeMissedWhileThePhoneWasOffIsShownLate() {
        assertEquals(listOf("a"), known(300 * M, meals(rescue("a", 60 * M))).notifyNow.map { it.rescueId })
    }

    @Test fun aMealIsNotARescueWhateverItsNameOrAmount() {
        val meal = MealEvent.Meal("a", 60 * M, w, "15", null, null, null, "Rescate", null)
        assertEquals(HypoRescueDecision.Known(emptyList(), null, emptySet()), known(75 * M, meals(meal)))
    }

    @Test fun aRescueNotedOnceItsFifteenMinutesHavePassedHasNoNotice() {
        val nothing = HypoRescueDecision.Known(emptyList(), null, emptySet())
        assertEquals(nothing, known(100 * M, meals(rescue("a", 75 * M, taken = 60 * M))))
        assertEquals(nothing, known(100 * M, meals(rescue("a", 90 * M, taken = 60 * M))))
    }

    @Test fun aVoidedRescueHasNoNoticeAndOneOnScreenNoLongerHolds() {
        val log = meals(rescue("a", 60 * M), MealEvent.Void("v", 70 * M, w, "a"))
        assertEquals(HypoRescueDecision.Known(emptyList(), null, emptySet()), known(75 * M, log, setOf("a")))
    }

    @Test fun aCorrectionKeepsTheIdentityAndMovesTheHour() {
        val log = meals(rescue("a", 60 * M), rescue("b", 65 * M, "20", taken = 55 * M, replaces = "a"),
            rescue("c", 66 * M, "10", taken = 57 * M, replaces = "b"))
        assertEquals(listOf(RescueRecheck("a", 57 * M, "10", 72 * M)), known(72 * M, log).notifyNow)
        assertEquals(emptyList(), known(72 * M, log, setOf("a")).notifyNow)
    }

    @Test fun eachRescueHasItsOwnNotice() {
        val log = meals(rescue("a", 60 * M), rescue("b", 70 * M))
        val first = known(75 * M, log)
        assertEquals(listOf("a"), first.notifyNow.map { it.rescueId })
        assertEquals(85 * M, first.nextAlarmEpochMs)
        assertEquals(listOf("a", "b"), known(90 * M, log).notifyNow.map { it.rescueId })
    }

    @Test fun anUnreadableLogClaimsNothing() {
        assertEquals(HypoRescueDecision.Unknown(HypoRescueCodes.MEAL_LOG_UNREADABLE),
            HypoRescueReminder.decide(75 * M, emptySet(), MealLogRead.Failed("meal_log.read_failed")))
    }
}
