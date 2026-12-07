package org.bolusai.basal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** ADR 0096, part 2: the suggestion of a basal change with the owner's figures. Synthetic data only. */
class BasalAdjustmentTest {
    private val day = "2026-12-20"
    private fun d(back: Int) = BasalDays.plus(day, -back)

    /** The same dose every day from [days] days back to [day]. */
    private fun steady(units: Double, days: Int = 10) = (0 until days).associate { d(it) to units }

    private val high = mapOf(d(0) to 160.0, d(1) to 150.0, d(2) to 170.0)
    private val calmNights = (0..2).map { BasalNight(d(it), 110, 0) }
    private val risingNights = (0..2).map { BasalNightRise(d(it), 110, 150) }

    private fun suggest(totals: Map<String, Double> = steady(16.0), wakes: Map<String, Double> = high,
                        nights: List<BasalNight> = calmNights, rises: List<BasalNightRise> = risingNights) =
        SuggestBasalAdjustment.suggest(day, totals, wakes, nights, rises)

    @Test fun theOwnersFiguresAreTheRule() {
        assertEquals(2.0, BasalAdjustmentRules.RAISE_U)
        assertEquals(2.0, BasalAdjustmentRules.LOWER_U)
        assertEquals(130.0, BasalAdjustmentRules.WAKE_HIGH_ABOVE_MG_DL)
        assertEquals(70.0, BasalAdjustmentRules.WAKE_LOW_BELOW_MG_DL)
        assertEquals(27.0, BasalAdjustmentRules.NIGHT_RISE_ABOVE_MG_DL)
        assertEquals(3, BasalAdjustmentRules.PATTERN_DAYS)
        assertEquals(5, BasalAdjustmentRules.WAIT_DAYS)
    }

    @Test fun threeHighMorningsAfterRisingNightsRaiseByTwoUnits() {
        val raise = assertIs<BasalAdjustment.Raise>(suggest())
        assertEquals(16.0, raise.fromU)
        assertEquals(18.0, raise.toU)
        assertEquals(listOf(160.0, 150.0, 170.0), raise.wakesMgDl)
        assertEquals("raise", raise.kind)
    }

    @Test fun aNightHypoLowersByTwoUnitsWithoutWaitingForAPattern() {
        val lower = assertIs<BasalAdjustment.Lower>(suggest(wakes = mapOf(d(0) to 95.0),
            nights = listOf(BasalNight(d(0), 58, 4))))
        assertEquals(BasalLowerReason.NIGHT_HYPO, lower.reason)
        assertEquals(16.0, lower.fromU)
        assertEquals(14.0, lower.toU)
        assertEquals("lower", lower.kind)
    }

    @Test fun aLowWakingGlucoseLowersToo() {
        val lower = assertIs<BasalAdjustment.Lower>(suggest(wakes = mapOf(d(0) to 65.0), nights = emptyList()))
        assertEquals(BasalLowerReason.WAKE_LOW, lower.reason)
        assertEquals(65.0, lower.wakeMgDl)
        // 70 itself is not below 70.
        assertIs<BasalAdjustment.Hold>(suggest(wakes = mapOf(d(0) to 70.0), nights = emptyList()))
    }

    @Test fun aLowBeforeADoseChangedTodayIsAlreadyChanged() {
        val totals = steady(16.0) + (d(0) to 14.0)
        assertEquals(BasalAdjustment.AlreadyChanged(day, d(0)),
            suggest(totals = totals, nights = listOf(BasalNight(d(0), 58, 4))))
    }

    @Test fun aLowerThatWouldReachZeroIsNotSuggested() {
        assertEquals(BasalAdjustment.Unknown(SuggestBasalAdjustment.LOWER_NOT_POSSIBLE),
            suggest(totals = steady(2.0), nights = listOf(BasalNight(d(0), 58, 4))))
    }

    @Test fun withoutAnyDoseNothingIsSuggested() {
        assertEquals(BasalAdjustment.Unknown(SuggestBasalAdjustment.NO_DOSE), suggest(totals = emptyMap()))
    }

    @Test fun aRaiseNeedsEveryOneOfTheThreeDays() {
        assertEquals(BasalHoldReason.WAKES_MISSING, (suggest(wakes = high - d(1)) as BasalAdjustment.Hold).reason)
        assertEquals(BasalHoldReason.WAKES_NOT_ALL_HIGH,
            (suggest(wakes = high + (d(1) to 130.0)) as BasalAdjustment.Hold).reason)
        assertEquals(BasalHoldReason.NIGHT_MISSING, (suggest(nights = calmNights.drop(1)) as BasalAdjustment.Hold).reason)
        assertEquals(BasalHoldReason.NIGHT_RISE_UNKNOWN, (suggest(rises = risingNights.drop(1)) as BasalAdjustment.Hold).reason)
    }

    @Test fun noRaiseAfterAnyLowOfThoseDays() {
        val nights = listOf(calmNights[0], BasalNight(d(1), 62, 2), calmNights[2])
        assertEquals(BasalHoldReason.RECENT_LOW, (suggest(nights = nights) as BasalAdjustment.Hold).reason)
    }

    @Test fun aNightThatStartedHighAndDidNotRiseHoldsTheRaise() {
        val rises = listOf(risingNights[0], BasalNightRise(d(1), 160, 187), risingNights[2])
        assertEquals(BasalHoldReason.NIGHT_DID_NOT_RISE, (suggest(rises = rises) as BasalAdjustment.Hold).reason)
        // 28 mg/dL is more than 27.
        assertIs<BasalAdjustment.Raise>(suggest(rises = listOf(risingNights[0], BasalNightRise(d(1), 160, 188), risingNights[2])))
    }

    @Test fun aRaiseWaitsFiveDaysOfTheCurrentDoseTheDayOfTheChangeIncluded() {
        // Changed four days ago: today is its fifth day, a raise is due.
        assertIs<BasalAdjustment.Raise>(suggest(totals = steady(14.0) + steady(16.0, 5)))
        // Changed three days ago: it can be raised tomorrow.
        assertEquals(BasalAdjustment.Waiting(day, d(3), BasalDays.plus(day, 1), 16.0),
            suggest(totals = steady(14.0) + steady(16.0, 4)))
        // A log that starts three days ago does not show five days of the dose either.
        assertIs<BasalAdjustment.Waiting>(suggest(totals = steady(16.0, 4)))
    }

    @Test fun inRangeMorningsHold() {
        val fine = mapOf(d(0) to 110.0, d(1) to 120.0, d(2) to 100.0)
        assertEquals(BasalAdjustment.Hold(day, 16.0, BasalHoldReason.WAKES_NOT_ALL_HIGH), suggest(wakes = fine))
        assertNull(suggest(wakes = fine).kind)
    }

    @Test fun theRiseOfANightNeedsBothEndsSeen() {
        val gap = 15 * 60_000L
        val from = 0L
        val to = 6 * 3_600_000L
        assertEquals(BasalNightRise(day, 100, 140),
            BasalNightRises.of(day, from, to, listOf(to - 60_000L to 140, from + 300_000L to 100, from + 3_600_000L to 0), gap))
        assertNull(BasalNightRises.of(day, from, to, listOf(from + gap + 1 to 100, to to 140), gap))
        assertNull(BasalNightRises.of(day, from, to, listOf(from to 100, to - gap - 1 to 140), gap))
        assertNull(BasalNightRises.of(day, from, to, emptyList(), gap))
    }
}
