package org.bolusai.engine.candidate

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ADR 0039: without a usable glucose Legacy gives no correction and still doses the meal. Synthetic inputs only. */
class CandidateNoGlucoseTest {
    private fun q(text: String) = Quantity(text)
    private fun units(outcome: StepOutcome) = (outcome as StepOutcome.Computed).units

    private fun run(v: NoGlucoseVector, cause: String = "glucose.manual.missing") = CandidateEngine.calculate(request(
        profile = Input.Provided(profile(v.carbRatio, v.sensitivity, v.target, roundStep = v.roundStep, maxBolus = v.maxBolus,
            nutritionRules = NutritionRules(Input.Provided(q("0")), Input.Provided(q("0")),
                Input.Provided(q(NO_GLUCOSE_VECTORS_WARSAW_SIMPLE)), Input.Provided(q(NO_GLUCOSE_VECTORS_WARSAW_DUAL)),
                Input.Provided(q(NO_GLUCOSE_VECTORS_WARSAW_TRIGGER))),
            maxIob = v.maxIob ?: "0", minBolusInterval = "0")),
        carbs = v.carbs,
        glucose = Input.Unavailable(cause),
        iob = v.iob,
        nutrition = MealNutrition(Input.Provided(q("0")), Input.Provided(q(v.fat)), Input.Provided(q(v.protein))),
        exercise = if (v.exerciseMinutes == 0) Input.Provided(ExercisePlan.NotPlanned) else
            Input.Provided(ExercisePlan.Planned(v.exerciseMinutes, ExerciseIntensity.entries.first { it.code == v.exerciseIntensity })),
    ))

    @Test
    fun matchesEveryVectorCapturedFromLegacyWithoutGlucoseExactly() {
        assertEquals(CandidateRuleSet.LEGACY_SHA, NO_GLUCOSE_VECTORS_SHA)
        assertTrue(NO_GLUCOSE_VECTORS.size >= 8)
        for (v in NO_GLUCOSE_VECTORS) {
            val result = run(v)
            assertEquals(v.mealU, units(result.step(CandidateStep.MEAL)), v.name)
            assertEquals(v.correctionU, units(result.step(CandidateStep.CORRECTION_LIMIT)), v.name)
            assertEquals(v.totalU, units(result.total), v.name)
            assertTrue(Warnings.NO_GLUCOSE_NO_CORRECTION in result.warnings, v.name)
            assertFalse(result.usableForTreatment, v.name)
            // An expired reading is the same absence: the same doses, as Legacy with a stale glucose.
            assertEquals(result.total, run(v, "glucose.dexcom_presentation.expired").total, v.name)
        }
    }

    @Test
    fun anUnknownIobStillBlocksAndAGlucoseInAnotherUnitIsNotAnAbsence() {
        val v = NO_GLUCOSE_VECTORS.first()
        val noIob = CandidateEngine.calculate(request(carbs = v.carbs, glucose = Input.Unavailable("glucose.manual.missing"),
            iob = null))
        assertTrue(noIob.total is StepOutcome.Blocked)
        val mmol = CandidateEngine.calculate(request(glucose = Input.Provided(GlucoseValue(q("7"), GlucoseUnitCode.MMOL_L,
            GlucoseOrigin.MANUAL_ENTRY, 0L, false, "manual"))))
        assertTrue(mmol.total is StepOutcome.Blocked)
        assertFalse(Warnings.NO_GLUCOSE_NO_CORRECTION in mmol.warnings)
    }
}
