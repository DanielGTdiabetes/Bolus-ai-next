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

    @Test
    fun dualIsPreselectedFromTheAmountsOfLegacyAndNeverFromAnUnknownNutrient() {
        assertTrue(DualSplit.autoEnabled(15.0, 0.0))
        assertTrue(DualSplit.autoEnabled(0.0, 20.0))
        assertTrue(DualSplit.autoEnabled(null, 20.0))
        assertFalse(DualSplit.autoEnabled(14.9, 19.9))
        assertFalse(DualSplit.autoEnabled(null, null))
    }
}
