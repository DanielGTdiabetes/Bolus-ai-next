package org.bolusai.engine.candidate

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ADR 0071: an Autosens ratio divides the carb ratio and the sensitivity, as Legacy `_calculate_core`. Synthetic inputs. */
class CandidateAutosensTest {
    private val reference = "f".repeat(64)

    private fun q(text: String) = Quantity(text)

    private fun applied(ratio: Double) = SensitivityAdjustment.Applied(ratio, "Híbrido sintético", reference)

    private fun run(v: AutosensBolusVector, adjustment: SensitivityAdjustment = applied(v.ratio)) =
        CandidateEngine.calculate(request(
            profile = Input.Provided(profile(v.carbRatio, v.sensitivity, v.target, roundStep = AUTOSENS_BOLUS_VECTORS_ROUND_STEP,
                maxBolus = AUTOSENS_BOLUS_VECTORS_MAX_BOLUS, maxCorrection = AUTOSENS_BOLUS_VECTORS_MAX_CORRECTION)),
            carbs = v.carbs,
            glucose = Input.Provided(GlucoseValue(q(v.glucose), GlucoseUnitCode.MG_DL, GlucoseOrigin.MANUAL_ENTRY, 0L, false, "manual")),
            iob = v.iob,
        ).copy(sensitivityAdjustment = adjustment))

    private fun units(outcome: StepOutcome) = (outcome as StepOutcome.Computed).units
    private fun facts(outcome: StepOutcome) = (outcome as StepOutcome.Computed).facts.associate { it.key to it.value }

    @Test
    fun matchesEveryVectorCapturedFromLegacyWithAutosens() {
        assertEquals(CandidateRuleSet.LEGACY_SHA, AUTOSENS_BOLUS_VECTORS_SHA)
        assertEquals(13, AUTOSENS_BOLUS_VECTORS.size)
        for (v in AUTOSENS_BOLUS_VECTORS) {
            val result = run(v)
            assertFalse(result.usableForTreatment, v.name)
            assertEquals(v.shown, applied(v.ratio).shownAsAdjustment, v.name)
            assertTrue(Warnings.AUTOSENS_APPLIED in result.warnings, v.name)
            assertFalse("autosens" in result.notApplied, v.name)
            assertEquals(applied(v.ratio), result.sensitivityAdjustment, v.name)
            if (v.legacySubstitutes) continue
            assertEquals(v.mealU, units(result.step(CandidateStep.MEAL)), v.name)
            assertEquals(v.correctionU, units(result.step(CandidateStep.CORRECTION_LIMIT)), v.name)
            assertEquals(v.iobAppliedU, facts(result.step(CandidateStep.IOB))["iob_applied_to_correction_u"], v.name)
            assertEquals(v.totalU, units(result.total), v.name)
            val correction = facts(result.step(CandidateStep.CORRECTION))
            assertEquals(v.effectiveSensitivity, correction["sensitivity_mg_dl_per_u"], v.name)
            assertEquals(v.sensitivity.toDouble(), correction["sensitivity_base_mg_dl_per_u"], v.name)
            assertEquals(v.ratio, correction["autosens_ratio"], v.name)
            if (v.carbs.toDouble() > 0.0) {
                val meal = facts(result.step(CandidateStep.MEAL))
                assertEquals(v.effectiveCarbRatio, meal["carb_ratio_g_per_u"], v.name)
                assertEquals(v.carbRatio.toDouble(), meal["carb_ratio_base_g_per_u"], v.name)
            }
        }
    }

    @Test
    fun anAdjustedValueAtLegacysInvalidGuardBlocksInsteadOfItsFallback() {
        val carb = run(AUTOSENS_BOLUS_VECTORS.first { it.name == "adjusted_carb_ratio_invalid" })
        assertEquals(listOf("autosens.carb_ratio_adjusted.invalid_for_candidate"),
            (carb.step(CandidateStep.MEAL) as StepOutcome.Blocked).causes)
        assertTrue(carb.total is StepOutcome.Blocked)
        val isf = run(AUTOSENS_BOLUS_VECTORS.first { it.name == "adjusted_sensitivity_invalid" })
        assertEquals(listOf("autosens.sensitivity_adjusted.invalid_for_candidate"),
            (isf.step(CandidateStep.CORRECTION) as StepOutcome.Blocked).causes)
        assertTrue(isf.total is StepOutcome.Blocked)
    }

    @Test
    fun offLeavesTheResultAndTheFingerprintExactlyAsBefore() {
        val v = AUTOSENS_BOLUS_VECTORS.first { it.name == "resistance_1_2" }
        val default = request()
        assertEquals(SensitivityAdjustment.Off, default.sensitivityAdjustment)
        val off = CandidateEngine.calculate(default.copy(sensitivityAdjustment = SensitivityAdjustment.Off))
        assertEquals(CandidateEngine.calculate(default), off)
        assertFalse("autosens" in CandidateCodec.encode(default))
        assertEquals(CandidateRuleSet.NOT_APPLIED, off.notApplied)
        assertFalse(Warnings.AUTOSENS_APPLIED in off.warnings)
        assertTrue(off.steps.flatMap { (it.outcome as? StepOutcome.Computed)?.facts.orEmpty() }
            .none { it.key == "autosens_ratio" || "_base_" in it.key })
        // The codec text with Autosens off is the earlier text plus nothing: Applied adds exactly one last line.
        val withAutosens = default.copy(sensitivityAdjustment = applied(1.2))
        assertEquals(CandidateCodec.encode(default) + "autosens=3ff3333333333333:$reference\n", CandidateCodec.encode(withAutosens))
        // A neutral ratio applied computes the same doses as Off but is a different, traceable input.
        val neutral = run(v, applied(1.0))
        val plain = run(v, SensitivityAdjustment.Off)
        assertEquals(plain.total, neutral.total)
        assertTrue(neutral.inputFingerprintSha256 != plain.inputFingerprintSha256)
    }

    @Test
    fun anInvalidAdjustmentCannotBeBuilt() {
        for (ratio in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertEquals("engine.autosens.invalid_ratio",
                kotlin.runCatching { SensitivityAdjustment.Applied(ratio, "r", reference) }.exceptionOrNull()?.message)
        }
        assertTrue(kotlin.runCatching { SensitivityAdjustment.Applied(1.1, "a\nb", reference) }.isFailure)
        assertTrue(kotlin.runCatching { SensitivityAdjustment.Applied(1.1, "r", " ") }.isFailure)
    }
}
