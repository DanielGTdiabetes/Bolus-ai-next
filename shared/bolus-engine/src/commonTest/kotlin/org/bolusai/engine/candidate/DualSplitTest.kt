package org.bolusai.engine.candidate

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ADR 0038: the dual plan split of Legacy `create_plan`, bit for bit, and what blocks it. */
class DualSplitTest {
    private fun causes(outcome: DualSplitOutcome) = (outcome as DualSplitOutcome.Blocked).causes

    @Test
    fun matchesEveryPlanVectorCapturedFromLegacyExactly() {
        assertEquals(DualSplitRules.LEGACY_SHA, DUAL_SPLIT_VECTORS_SHA)
        assertTrue(DUAL_SPLIT_VECTORS.size >= 14)
        for (v in DUAL_SPLIT_VECTORS) {
            val split = DualSplit.calculate(v.total, v.roundStep.toDouble(), v.percentNow, 120) as DualSplitOutcome.Split
            assertEquals(v.nowU.toRawBits(), split.nowUnits.toRawBits(), v.name)
            assertEquals(v.laterU.toRawBits(), split.laterUnits.toRawBits(), v.name)
            assertEquals(120, split.afterMinutes, v.name)
        }
    }

    @Test
    fun thePartsMayNotAddUpToTheTotalAsInLegacy() {
        val v = DUAL_SPLIT_VECTORS.first { it.name == "parts_do_not_add_up_to_the_total" }
        assertFalse(v.nowU + v.laterU == v.total)
    }

    @Test
    fun whatLegacyRejectsOrHasNoMeaningBlocksWithoutSubstitutingAValue() {
        assertEquals(listOf("dual.percent_now.out_of_range"), causes(DualSplit.calculate(5.0, 0.5, 9, 120)))
        assertEquals(listOf("dual.percent_now.out_of_range"), causes(DualSplit.calculate(5.0, 0.5, 91, 120)))
        assertEquals(listOf("dual.after_minutes.out_of_range"), causes(DualSplit.calculate(5.0, 0.5, 70, 14)))
        assertEquals(listOf("dual.after_minutes.out_of_range"), causes(DualSplit.calculate(5.0, 0.5, 70, 361)))
        assertEquals(listOf("dual.total_not_positive"), causes(DualSplit.calculate(0.0, 0.5, 70, 120)))
        assertEquals(listOf("dual.total_not_positive"), causes(DualSplit.calculate(Double.NaN, 0.5, 70, 120)))
        assertEquals(listOf("round_step.not_positive"), causes(DualSplit.calculate(5.0, 0.0, 70, 120)))
        assertTrue(DualSplit.calculate(5.0, 0.5, 10, 15) is DualSplitOutcome.Split)
        assertTrue(DualSplit.calculate(5.0, 0.5, 90, 360) is DualSplitOutcome.Split)
    }

    /** ADR 0089: the rule of the web of Legacy with the amounts the user declared; synthetic amounts. */
    @Test
    fun dualIsPreselectedFromTheDeclaredAmountsAndNeverFromAnUnknownNutrient() {
        // Just below, at and above each amount, fat alone and protein alone.
        assertFalse(DualSplit.autoEnabled(24.9, 0.0, 25.0, 30.0))
        assertTrue(DualSplit.autoEnabled(25.0, 0.0, 25.0, 30.0))
        assertTrue(DualSplit.autoEnabled(25.1, 0.0, 25.0, 30.0))
        assertFalse(DualSplit.autoEnabled(0.0, 29.9, 25.0, 30.0))
        assertTrue(DualSplit.autoEnabled(0.0, 30.0, 25.0, 30.0))
        assertTrue(DualSplit.autoEnabled(0.0, 30.1, 25.0, 30.0))
        assertFalse(DualSplit.autoEnabled(24.9, 29.9, 25.0, 30.0))
        // An unknown nutrient reaches nothing; the other one still counts.
        assertFalse(DualSplit.autoEnabled(null, null, 25.0, 30.0))
        assertTrue(DualSplit.autoEnabled(null, 30.0, 25.0, 30.0))
        assertFalse(DualSplit.autoEnabled(Double.NaN, 0.0, 25.0, 30.0))
        // An amount not configured never fires, whatever the meal.
        assertFalse(DualSplit.autoEnabled(500.0, 500.0, null, null))
        assertFalse(DualSplit.autoEnabled(500.0, 0.0, null, 30.0))
        assertTrue(DualSplit.autoEnabled(0.0, 30.0, null, 30.0))
        assertFalse(DualSplit.autoEnabled(0.0, 0.0, 0.0, 0.0))
    }
}
