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

    /**
     * ADR 0082: a typed glucose that is not a number, or whose entry instant is unknown, was meant to be given. It is not
     * the absence of ADR 0039: the meal is not dosed behind a glucose nobody could read, and the cause is the typed one.
     */
    @Test
    fun aTypedGlucoseThatCannotBeReadBlocksInsteadOfDosingTheMealUnchecked() {
        val v = NO_GLUCOSE_VECTORS.first()
        for (cause in GlucoseCauses.BLOCKING) {
            val result = run(v, cause)
            assertEquals(StepOutcome.Blocked(listOf(cause)), result.step(CandidateStep.CORRECTION), cause)
            assertTrue(result.total is StepOutcome.Blocked, cause)
            assertTrue(result.delivery is DeliveryOutcome.Blocked, cause)
            assertFalse(Warnings.NO_GLUCOSE_NO_CORRECTION in result.warnings, cause)
            // The meal component is still worked out and shown; only what needs the glucose is blocked.
            assertEquals(v.mealU, units(result.step(CandidateStep.MEAL)), cause)
        }
        assertEquals(setOf("glucose.manual.invalid", "glucose.manual.entry_time_unknown"), GlucoseCauses.BLOCKING)
    }

    @Test
    fun aTypedGlucoseThatCannotBeReadBlocksInSickModeToo() {
        val v = NO_GLUCOSE_VECTORS.first()
        val base = run(v, GlucoseCauses.MANUAL_INVALID)
        val sick = CandidateEngine.calculate(request(carbs = v.carbs, glucose = Input.Unavailable(GlucoseCauses.MANUAL_INVALID),
            iob = v.iob).copy(modes = TemporaryModes(sick = SickDayMode.On(0L,
            Input.Provided(KetoneReading(KetoneMeasure.Blood(q("2")), 1_000L)),
            Input.Provided(SickDayTdd(40.0, SickDayTdd.USUAL, 0)), Input.Provided(LastSupplement.NoneInLast(600))))))
        assertTrue(base.total is StepOutcome.Blocked)
        assertEquals(StepOutcome.Blocked(listOf(GlucoseCauses.MANUAL_INVALID)), sick.step(CandidateStep.CORRECTION))
        assertTrue(sick.total is StepOutcome.Blocked)
    }
}
