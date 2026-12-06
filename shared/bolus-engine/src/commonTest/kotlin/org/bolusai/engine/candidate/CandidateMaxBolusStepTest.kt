package org.bolusai.engine.candidate

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * ADR 0085, owner decision of 2026-12-06 («Bajar al múltiplo y validar»): a total cut by the maximum bolus goes down to
 * the largest multiple of the rounding step that does not exceed it. Legacy cuts to the maximum itself, so with a
 * maximum off the step its total is not a whole number of steps. A declared divergence from Legacy, named here.
 */
class CandidateMaxBolusStepTest {
    private fun units(outcome: StepOutcome) = (outcome as StepOutcome.Computed).units
    private fun facts(result: CandidateResult) = (result.step(CandidateStep.MAX_BOLUS) as StepOutcome.Computed).facts
        .associate { it.key to it.value }

    /** 60 g at 10 g/U and 190 against 110 at 40 mg/dL/U: 8 U before any maximum. */
    private fun calculate(roundStep: String, maxBolus: String) =
        CandidateEngine.calculate(request(roundStep = roundStep, maxBolus = maxBolus))

    @Test
    fun divergenceMaxBolusDownToStepBeforeAndAfter() {
        val result = calculate(roundStep = "0.5", maxBolus = "7.3")
        // Before (Legacy, and Next up to engine 0.12.0-candidate): 7.3 U, which is not a whole number of 0.5 U steps.
        // After (ADR 0085): 7.0 U, the multiple of 0.5 U below 7.3 U. It never goes up to 7.5 U.
        assertEquals(7.0, units(result.total))
        assertEquals(mapOf("before_limit_u" to 8.0, "max_bolus_u" to 7.3, "limited" to 1.0, "max_bolus_off_step" to 1.0,
            "max_bolus_on_step_u" to 7.0), facts(result))
        assertTrue(Warnings.MAX_BOLUS_LIMITED in result.warnings)
        assertEquals(DeliveryOutcome.Split(7.0, 0.0, 0), result.delivery)
        assertFalse(result.usableForTreatment)
        assertEquals("legacy-backend-core-candidate-v7", result.ruleSetId)
        assertEquals("0.13.0-candidate", result.engineVersion)
    }

    @Test
    fun aMaximumOnTheStepGivesExactlyTheMaximumAndNoNewFact() {
        // floor(7.0 / 0.5) is 14 steps, never 13 because of a binary representation.
        val result = calculate(roundStep = "0.5", maxBolus = "7")
        assertEquals(7.0, units(result.total))
        assertEquals(mapOf("before_limit_u" to 8.0, "max_bolus_u" to 7.0, "limited" to 1.0), facts(result))
        // Steps whose binary form is inexact, and maxima that are a whole number of them.
        for ((step, maximum) in listOf("0.1" to "7.3", "0.05" to "7.35", "0.05" to "0.15", "0.01" to "7.29",
            "0.3" to "6.9", "0.025" to "7.275")) {
            val r = calculate(roundStep = step, maxBolus = maximum)
            assertEquals(maximum.toDouble(), units(r.total), "$step / $maximum")
            assertFalse("max_bolus_off_step" in facts(r), "$step / $maximum")
        }
    }

    @Test
    fun aMaximumOffTheStepThatDoesNotCutAddsTheFactsAndChangesNothing() {
        val result = calculate(roundStep = "0.5", maxBolus = "9.3")
        assertEquals(8.0, units(result.total))
        assertEquals(mapOf("before_limit_u" to 8.0, "max_bolus_u" to 9.3, "limited" to 0.0, "max_bolus_off_step" to 1.0,
            "max_bolus_on_step_u" to 9.0), facts(result))
        assertFalse(Warnings.MAX_BOLUS_LIMITED in result.warnings)
    }

    @Test
    fun aMaximumBelowOneStepGivesNothing() {
        assertEquals(0.0, units(calculate(roundStep = "0.5", maxBolus = "0.3").total))
    }

    @Test
    fun theDualPartsStillAddUpToTheCutTotal() {
        val rules = NutritionRules(Input.Provided(Quantity("0")), Input.Provided(Quantity("5")),
            Input.Provided(Quantity("0.1")), Input.Provided(Quantity("0.2")), Input.Provided(Quantity("300")))
        val meal = MealNutrition(Input.Provided(Quantity("0")), Input.Provided(Quantity("20")), Input.Provided(Quantity("30")))
        val result = CandidateEngine.calculate(request(profile = Input.Provided(profile(roundStep = "0.5", maxBolus = "7.3",
            nutritionRules = rules)), nutrition = meal).copy(dualDelivery = true))
        // Upfront 8 U and later 0.6 U, rounded to 8.0 + 0.5 = 8.5 U; cut to 7.0 U, taken from the upfront part first.
        assertEquals(7.0, units(result.total))
        assertEquals(DeliveryOutcome.Split(6.5, 0.5, 240), result.delivery)
    }

    @Test
    fun noCapturedLegacyVectorReachesTheDivergence() {
        // Every captured vector with a maximum: Legacy's total is never a maximum off the step, so all of them are
        // reproduced unchanged (their own tests assert it) and the divergence has no captured case.
        val cases: List<Triple<String, String, Double>> =
            LEGACY_VECTORS.map { Triple(it.roundStep, it.maxBolus, it.totalU) } +
                NUTRITION_VECTORS.map { Triple(it.roundStep, it.maxBolus, it.totalU) } +
                DUAL_DELIVERY_VECTORS.map { Triple(it.roundStep, it.maxBolus, it.totalU) } +
                EXERCISE_VECTORS.map { Triple(it.roundStep, it.maxBolus, it.totalU) } +
                IOB_CEILING_VECTORS.map { Triple(it.roundStep, it.maxBolus, it.totalU) } +
                NO_GLUCOSE_VECTORS.map { Triple(it.roundStep, it.maxBolus, it.totalU) }
        assertTrue(cases.size > 50)
        val reaching = cases.filter { (step, maximum, total) ->
            val stepQ = Quantity(step)
            val maxQ = Quantity(maximum)
            !StepArithmetic.isMultiple(maxQ, stepQ) && total > StepArithmetic.floorToStep(maxQ, stepQ)
        }
        assertEquals(emptyList(), reaching)
    }

    @Test
    fun stepArithmeticIsExact() {
        assertEquals(7000L, StepArithmetic.thousandths(Quantity("7")))
        assertEquals(7300L, StepArithmetic.thousandths(Quantity("7.3")))
        assertEquals(25L, StepArithmetic.thousandths(Quantity("0.025")))
        assertTrue(StepArithmetic.isMultiple(Quantity("7"), Quantity("0.5")))
        assertTrue(StepArithmetic.isMultiple(Quantity("0.3"), Quantity("0.1")))
        assertFalse(StepArithmetic.isMultiple(Quantity("7.3"), Quantity("0.5")))
        assertEquals(7.0, StepArithmetic.floorToStep(Quantity("7.3"), Quantity("0.5")))
        assertEquals(7.3, StepArithmetic.floorToStep(Quantity("7.3"), Quantity("0.1")))
        assertEquals(0.3, StepArithmetic.floorToStep(Quantity("0.35"), Quantity("0.1")))
        assertEquals(0.0, StepArithmetic.floorToStep(Quantity("0.3"), Quantity("0.5")))
    }
}
