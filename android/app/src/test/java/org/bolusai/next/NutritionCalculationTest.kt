package org.bolusai.next

import org.bolusai.engine.candidate.CandidateStep
import org.bolusai.engine.candidate.ExerciseIntensity
import org.bolusai.engine.candidate.ExercisePlan
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.engine.candidate.WarsawStrategy
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.TestCalculationForm
import org.bolusai.next.ui.TestCalculationText
import org.bolusai.profile.CanonicalDecimal
import org.bolusai.profile.ConfirmationContract
import org.bolusai.profile.ConfirmationEvent
import org.bolusai.profile.ConfirmationEventKind
import org.bolusai.profile.GlucoseUnit
import org.bolusai.profile.OperationId
import org.bolusai.profile.ParameterSchedule
import org.bolusai.profile.ProfileCodec
import org.bolusai.profile.ProfileContent
import org.bolusai.profile.ProfileGateState
import org.bolusai.profile.ProfileLimit
import org.bolusai.profile.ProfileOrigin
import org.bolusai.profile.ProfileParameter
import org.bolusai.profile.ProfileRecord
import org.bolusai.profile.ProfileRecordRead
import org.bolusai.profile.ProfileTimeZone
import org.bolusai.profile.ProfileValue
import org.bolusai.profile.ProfileVersion
import org.bolusai.profile.Setting
import org.bolusai.profile.TimeZoneRules
import org.bolusai.profile.WarsawStrategyCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR 0029 and ADR 0127: fibre and Warsaw from the profile version and the meal reach the single engine. Synthetic values only:
 * ratio 10 g/U, sensitivity 40, target 110; 60 g and 190 mg/dL give meal 6 U and correction 2 U.
 */
class NutritionCalculationTest {
    private val at = 1_791_793_800_000L
    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    private fun profile(rules: Map<ProfileLimit, String>? = mapOf(ProfileLimit.FIBER_FACTOR to "0.5",
        ProfileLimit.FIBER_THRESHOLD to "5", ProfileLimit.WARSAW_FACTOR_SIMPLE to "0.1",
        ProfileLimit.WARSAW_FACTOR_DUAL to "0.2", ProfileLimit.WARSAW_TRIGGER to "300"),
                        strategy: Setting<WarsawStrategyCode>? = Setting.Declared(WarsawStrategyCode.AUTO)): ProfileGateState {
        var content = ProfileContent(2, Setting.Declared(GlucoseUnit.MG_DL), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
                ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("40")),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))),
            mapOf(ProfileLimit.ROUND_STEP to entered("0.1"), ProfileLimit.MAX_BOLUS to entered("15"),
                ProfileLimit.MAX_CORRECTION to entered("5")))
        rules?.forEach { (limit, value) -> content = content.withLimit(limit, entered(value)) }
        // ADR 0033: the IOB ceiling and the bolus interval declared as 0, switched off.
        content = content.withLimit(ProfileLimit.MAX_IOB, entered("0")).withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, entered("0"))
        // ADR 0048: the Warsaw strategy is declared in the profile (content schema 7); null keeps an earlier schema.
        strategy?.let { content = content.withWarsawStrategy(Setting.Declared(WarsawStrategyCode.AUTO)).withWarsawStrategy(it) }
        val version = ProfileVersion(1, content, ProfileCodec.sha256(content), ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = listOf(ConfirmationEvent(1, OperationId("00000000-0000-4000-8000-000000000001"),
            ConfirmationEventKind.CONFIRM, ConfirmationContract.CURRENT, 1, version.contentSha256, null, 0, 2L, "test/synthetic"))
        return ProfileGateState.of((ProfileRecord.validate(listOf(version), events) as ProfileRecordRead.Loaded).record,
            TimeZoneRules { true })
    }

    private val form = TestCalculationForm(carbs = "60", fiber = "0", fat = "0", protein = "0", glucoseMgDl = "190",
        glucoseEnteredAtEpochMs = at - 60_000, iobUnits = "0")

    private fun calculate(form: TestCalculationForm, profile: ProfileGateState = profile()) =
        TestCalculation.calculate(TestCalculation.request(at, profile, null, null, form))

    private fun total(form: TestCalculationForm, profile: ProfileGateState = profile()) =
        (calculate(form, profile).total as StepOutcome.Computed).units

    private fun mealCauses(form: TestCalculationForm, profile: ProfileGateState = profile()): List<String> {
        val result = calculate(form, profile)
        assertTrue(result.total is StepOutcome.Blocked)
        return (result.step(CandidateStep.MEAL) as StepOutcome.Blocked).causes
    }

    /**
     * ADR 0127, owner decision of 2026-12-25: every source gives the carbohydrates without the fibre, so Bolo never takes
     * it out again, whatever factor and threshold an earlier version left in the profile. Before: 54 g and 7.4 U.
     */
    @Test fun fibreIsNeverDeductedWhateverTheProfileStillStores() {
        for (fiber in listOf("0", "5", "12", "59.9", "60", "80")) assertEquals(fiber, 8.0, total(form.copy(fiber = fiber)), 1e-9)
        assertEquals(8.0, total(form.copy(fiber = "12"), profile(mapOf(ProfileLimit.FIBER_FACTOR to "1",
            ProfileLimit.FIBER_THRESHOLD to "0", ProfileLimit.WARSAW_FACTOR_SIMPLE to "0",
            ProfileLimit.WARSAW_FACTOR_DUAL to "0"))), 1e-9)
    }

    @Test fun warsawUsesTheSimpleFactorBelowTheTriggerAndTheDualFactorFromIt() {
        // 10 g fat + 20 g protein = 170 kcal: 1.7 FPU x 10 g x 0.1 = 1.7 g -> 0.17 U in the meal.
        val simple = calculate(form.copy(fat = "10", protein = "20"))
        assertEquals(6.17, (simple.step(CandidateStep.MEAL) as StepOutcome.Computed).units, 1e-9)
        assertEquals(0.0, (simple.step(CandidateStep.EXTENDED) as StepOutcome.Computed).units, 0.0)
        // 20 g fat + 30 g protein = 300 kcal: 3 FPU x 10 g x 0.2 = 6 g -> 0.6 U apart, added to the total.
        val dual = calculate(form.copy(fat = "20", protein = "30"))
        assertEquals(0.6, (dual.step(CandidateStep.EXTENDED) as StepOutcome.Computed).units, 1e-9)
        assertEquals(8.6, (dual.total as StepOutcome.Computed).units, 1e-9)
        assertEquals(8.3, total(form.copy(fat = "20", protein = "30"),
            profile(strategy = Setting.Declared(WarsawStrategyCode.NORMAL))), 1e-9)
        assertFalse(dual.usableForTreatment)
    }

    /**
     * ADR 0048: the strategy comes only from the profile. A version saved before schema 7, or one where it is not
     * chosen, blocks only a meal whose fat and protein need it; it is never read as `auto`.
     */
    @Test fun theStrategyComesFromTheProfileAndAnUnknownOneBlocksOnlyWhatNeedsIt() {
        val old = profile(strategy = null)
        val notChosen = profile(strategy = Setting.NotConfigured)
        assertEquals(listOf("profile.warsaw_strategy.not_in_schema"), mealCauses(form.copy(fat = "20", protein = "30"), old))
        assertEquals(listOf("profile.warsaw_strategy.not_configured"),
            mealCauses(form.copy(fat = "10", protein = "20"), notChosen))
        assertEquals(Input.Unavailable("profile.warsaw_strategy.not_in_schema"), TestCalculation.warsawStrategy(old))
        assertEquals(Input.Provided(WarsawStrategy.NORMAL),
            TestCalculation.warsawStrategy(profile(strategy = Setting.Declared(WarsawStrategyCode.NORMAL))))
        assertEquals(Input.Unavailable("profile.read.pending"), TestCalculation.warsawStrategy(null))
        // Without fat and protein, or at 50 kcal or less, the meal does not need it.
        for (state in listOf(old, notChosen)) {
            assertEquals(8.0, total(form, state), 1e-9)
            assertEquals(8.0, total(form.copy(protein = "12.5"), state), 1e-9)
        }
        assertEquals("Elige la estrategia Warsaw en Ajustes → Cálculo (profile.warsaw_strategy.not_configured)",
            TestCalculationText.cause("profile.warsaw_strategy.not_configured"))
    }

    /** ADR 0039, as Legacy: an amount left blank in the manual form is none; an invalid one still blocks. */
    @Test fun aBlankManualNutrientIsNoneAndAnInvalidOneStillBlocks() {
        assertEquals(total(form.copy(fiber = "0")), total(form.copy(fiber = "")), 0.0)
        assertEquals(total(form.copy(fat = "0", protein = "0")), total(form.copy(fat = "", protein = " ")), 0.0)
        assertEquals(listOf("meal.protein.invalid"), mealCauses(form.copy(protein = "abc")))
        assertEquals(listOf("meal.fiber.invalid"), mealCauses(form.copy(fiber = "abc")))
    }

    @Test fun aProfileWithoutRulesComputesOnlyWhatDoesNotNeedThem() {
        val none = profile(rules = null)
        assertEquals(8.0, total(form, none), 1e-9)
        // The profile of these tests declares the IOB ceiling (ADR 0033), so it is content schema 5: the rules exist
        // in it and are not configured. The earlier-schema case is covered in TestCalculationTest.
        assertEquals(8.0, total(form.copy(fiber = "12"), none), 1e-9)
        assertEquals(listOf("profile.warsaw_trigger.not_configured"), mealCauses(form.copy(fat = "20", protein = "30"), none))
        // Only one rule entered: the others of schema 4 stay not configured and block when read.
        val partial = profile(mapOf(ProfileLimit.WARSAW_TRIGGER to "300"))
        assertEquals(listOf("profile.warsaw_factor_dual.not_configured"),
            mealCauses(form.copy(fat = "20", protein = "30"), partial))
    }

    @Test fun factorsAtZeroSwitchTheRulesOffSoNutrientsAreNotNeeded() {
        val off = profile(mapOf(ProfileLimit.FIBER_FACTOR to "0", ProfileLimit.WARSAW_FACTOR_SIMPLE to "0",
            ProfileLimit.WARSAW_FACTOR_DUAL to "0"))
        assertEquals(8.0, total(form.copy(fiber = "", fat = "", protein = ""), off), 1e-9)
        assertEquals(8.0, total(form.copy(fiber = "12", fat = "40", protein = "40"), off), 1e-9)
        assertTrue("Warsaw: factor simple: 0 × (regla desactivada)" in
            TestCalculationText.limits(TestCalculation.profile(off)).lines())
    }

    @Test fun aPlannedExerciseReducesTheDoseThroughTheEngine() {
        // ADR 0031: 8 U reduced 30 % by 60 min of moderate intensity.
        val planned = form.copy(exercisePlanned = true, exerciseMinutes = "60", exerciseIntensity = ExerciseIntensity.MODERATE)
        assertEquals(5.6, total(planned), 1e-9)
        assertEquals(Input.Provided(ExercisePlan.Planned(60, ExerciseIntensity.MODERATE)), TestCalculation.exercise(planned))
        // Minutes and intensity typed while "not planned" is selected are not used.
        assertEquals(8.0, total(planned.copy(exercisePlanned = false)), 1e-9)
        assertEquals(Input.Provided(ExercisePlan.NotPlanned), TestCalculation.exercise(form))
        assertNotEquals(calculate(form).inputFingerprintSha256, calculate(planned).inputFingerprintSha256)
        assertFalse(calculate(planned).usableForTreatment)
    }

    @Test fun aPlannedExerciseWithUnknownDataBlocksAndIsNeverReadAsNone() {
        fun exerciseCauses(form: TestCalculationForm): List<String> {
            val result = calculate(form)
            assertTrue(result.total is StepOutcome.Blocked)
            return (result.step(CandidateStep.EXERCISE) as StepOutcome.Blocked).causes
        }
        val planned = form.copy(exercisePlanned = true, exerciseMinutes = "45", exerciseIntensity = ExerciseIntensity.LOW)
        assertEquals(listOf("exercise.minutes.missing"), exerciseCauses(planned.copy(exerciseMinutes = " ")))
        assertEquals(listOf("exercise.intensity.missing"), exerciseCauses(planned.copy(exerciseIntensity = null)))
        listOf("4.5", "-10", "media hora", "45 min", "99999").forEach {
            assertEquals(it, listOf("exercise.minutes.invalid"), exerciseCauses(planned.copy(exerciseMinutes = it)))
        }
        // Zero minutes is a declared value: no reduction.
        assertEquals(8.0, total(planned.copy(exerciseMinutes = "0")), 1e-9)
    }

    @Test fun nutrientsRulesAndStrategyEnterTheFingerprint() {
        val base = calculate(form.copy(fiber = "12", fat = "20", protein = "30")).inputFingerprintSha256
        listOf(calculate(form.copy(fiber = "11", fat = "20", protein = "30")),
            calculate(form.copy(fiber = "12", fat = "20", protein = "30"), profile(strategy = Setting.Declared(WarsawStrategyCode.NORMAL))),
            calculate(form.copy(fiber = "12", fat = "20", protein = "30"), profile(mapOf(ProfileLimit.FIBER_FACTOR to "0.5",
                ProfileLimit.FIBER_THRESHOLD to "5", ProfileLimit.WARSAW_FACTOR_SIMPLE to "0.15",
                ProfileLimit.WARSAW_FACTOR_DUAL to "0.2", ProfileLimit.WARSAW_TRIGGER to "300"))),
        ).forEach { assertNotEquals(base, it.inputFingerprintSha256) }
    }
}
