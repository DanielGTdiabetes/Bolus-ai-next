package org.bolusai.engine.candidate

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR 0107: carbohydrates added to a meal that already has its dose. The declaration withholds a positive correction
 * and the rounding by the arrow, keeps the negative correction and the low-glucose stop, and without it nothing at all
 * changes. Synthetic inputs only: 10 g/U, 40 mg/dL per U, target 110 mg/dL.
 */
class CandidateMealAdditionTest {
    private fun q(text: String) = Quantity(text)
    private fun units(outcome: StepOutcome) = (outcome as StepOutcome.Computed).units
    private fun facts(result: CandidateResult, step: CandidateStep) =
        (result.step(step) as StepOutcome.Computed).facts.associate { it.key to it.value }
    private fun glucose(mgDl: String): Input<GlucoseValue> = Input.Provided(GlucoseValue(q(mgDl), GlucoseUnitCode.MG_DL,
        GlucoseOrigin.DEXCOM_PERMISSION_SET, 1_000L, measurementTimeVerified = false, sourceReference = "dexcom"))
    private fun addition(request: CandidateRequest = request()) = CandidateEngine.calculate(request.copy(mealAddition = true))

    @Test
    fun withoutTheDeclarationTheResultFingerprintAndFactsAreByteIdenticalToBefore() {
        // The golden hashes of CandidateTemporaryModesTest for the default request, captured before this rule existed.
        val request = request().copy(mealAddition = false)
        assertEquals(request(), request)
        assertFalse(request().mealAddition)
        val result = CandidateEngine.calculate(request)
        assertEquals("089d3a851b76e35342b83ac4517d1728fafc8f05aa27838f844be7531495cb09", result.inputFingerprintSha256)
        assertEquals("97a10b4c68dd2160f4cd8fae893ac1d467f81c4c1e7cdbbbc17812c6269fb916",
            EngineSha256.hex(("${result.engineVersion}|${result.ruleSetId}|${result.legacySha}|${result.steps}|" +
                "${result.total}|${result.warnings}|${result.notApplied}|${result.delivery}|" +
                "${result.sensitivityAdjustment}").encodeToByteArray()))
        assertFalse(CandidateCodec.encode(request).contains("meal_addition"))
        assertNull(result.mealAdditionWithheldCorrectionUnits)
        assertFalse(result.warnings.any { it.startsWith("meal_addition.") })
        assertEquals(8.0, units(result.total), 1e-9)
    }

    @Test
    fun aHighGlucoseIsNotCorrectedAgainAndTheResultSaysHowMuchWasWithheld() {
        // 60 g are 6 U; 190 mg/dL would add (190 - 110) / 40 = 2 U.
        val result = addition()
        assertEquals(6.0, units(result.total), 1e-9)
        assertEquals(0.0, units(result.step(CandidateStep.CORRECTION)))
        val correction = facts(result, CandidateStep.CORRECTION)
        assertEquals(2.0, correction.getValue("meal_addition_withheld_correction_u"), 1e-12)
        assertEquals(190.0, correction["glucose_mg_dl"])
        assertEquals(2.0, result.mealAdditionWithheldCorrectionUnits!!, 1e-12)
        assertTrue(MealAdditionRules.DECLARED in result.warnings)
        assertTrue(MealAdditionRules.CORRECTION_WITHHELD in result.warnings)
        assertFalse(result.usableForTreatment)
        assertEquals("pending", MealAdditionRules.VALIDATION)
    }

    @Test
    fun theDeclarationEntersTheFingerprintWithItsRuleSet() {
        val declared = request().copy(mealAddition = true)
        assertTrue(CandidateCodec.encode(declared).endsWith("meal_addition=declared:rule_set=meal-addition-candidate-v1\n"))
        assertNotEquals(CandidateEngine.calculate(request()).inputFingerprintSha256,
            CandidateEngine.calculate(declared).inputFingerprintSha256)
    }

    @Test
    fun theInsulinOnBoardNeverReducesTheAddedCarbohydrates() {
        val result = addition(request(iob = "3"))
        assertEquals(6.0, units(result.total), 1e-9)
        assertEquals(0.0, facts(result, CandidateStep.IOB)["iob_applied_to_correction_u"])
    }

    @Test
    fun aGlucoseUnderTheTargetStillReducesTheDose() {
        // (90 - 110) / 40 = -0.5 U.
        val result = addition(request(glucose = glucose("90")))
        assertEquals(5.5, units(result.total), 1e-9)
        assertEquals(-0.5, facts(result, CandidateStep.IOB).getValue("low_glucose_adjustment_u"), 1e-12)
        assertNull(result.mealAdditionWithheldCorrectionUnits)
        assertTrue(MealAdditionRules.DECLARED in result.warnings)
        assertFalse(MealAdditionRules.CORRECTION_WITHHELD in result.warnings)
    }

    @Test
    fun theLowGlucoseStopStillStopsTheDose() {
        val result = addition(request(glucose = glucose("65")))
        assertEquals(0.0, units(result.total))
        assertTrue(Warnings.BELOW_HYPO_STOP in result.warnings)
    }

    @Test
    fun withoutGlucoseTheAddedCarbohydratesAreDosedAndTheResultSaysTheGlucoseWasNotChecked() {
        val result = addition(request(glucose = Input.Unavailable("glucose.missing")))
        assertEquals(6.0, units(result.total), 1e-9)
        assertTrue(Warnings.NO_GLUCOSE_NO_CORRECTION in result.warnings)
        assertNull(result.mealAdditionWithheldCorrectionUnits)
    }

    @Test
    fun aGlucoseThatCannotBeReadStillBlocks() {
        val result = addition(request(glucose = Input.Unavailable(GlucoseCauses.MANUAL_INVALID)))
        assertTrue(result.total is StepOutcome.Blocked)
    }

    @Test
    fun unknownCarbohydratesStillBlockAndAreNeverZero() {
        val result = addition(request(carbs = null))
        assertTrue(result.total is StepOutcome.Blocked)
    }

    @Test
    fun withTheAlcoholModeOnItsOwnRuleWithholdsTheCorrection() {
        val result = addition(request().copy(modes = TemporaryModes(alcohol = AlcoholMode.On(1_000L))))
        assertEquals(6.0, units(result.total), 1e-9)
        assertEquals(2.0, result.alcoholWithheldCorrectionUnits!!, 1e-12)
        assertNull(result.mealAdditionWithheldCorrectionUnits)
    }

    @Test
    fun theArrowNeverMovesTheRoundingOfAnAddition() {
        // 52 g are 5.2 U: nearest 5.0 U with a 0.5 U step; a rising arrow alone would give 5.5 U.
        val rising = TrendRounding.On(q("0.5"), Input.Provided(SensorTrend.SINGLE_UP))
        val base = request(carbs = "52", glucose = glucose("150"), roundStep = "0.5").copy(trendRounding = rising)
        val result = addition(base)
        assertEquals(5.0, units(result.total), 1e-9)
        assertEquals(TrendRoundingCodes.MEAL_ADDITION, result.trendRounding!!.decision)
        assertFalse(result.trendRounding!!.applied)
        val decided = DirectedRounding.decide(5.2, 0.5, rising, false, Input.Provided(150.0), mealAddition = true)
        assertEquals(TrendRoundingCodes.MEAL_ADDITION, decided.decision)
        assertEquals(5.0, decided.appliedUnits, 1e-9)
    }
}
