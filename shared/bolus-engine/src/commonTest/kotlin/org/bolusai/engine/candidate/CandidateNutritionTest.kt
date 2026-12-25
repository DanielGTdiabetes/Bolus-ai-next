package org.bolusai.engine.candidate

import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** ADR 0029 and ADR 0127: Warsaw, and the fibre that is never deducted, in the candidate engine. Synthetic inputs only. */
class CandidateNutritionTest {
    private fun q(text: String) = Quantity(text)
    private fun given(text: String?, cause: String): Input<Quantity> =
        if (text == null) Input.Unavailable(cause) else Input.Provided(q(text))

    private fun rules(simple: String? = "0.1", dual: String? = "0.2", trigger: String? = "300") = NutritionRules(
        given(simple, "profile.warsaw_factor_simple.not_configured"),
        given(dual, "profile.warsaw_factor_dual.not_configured"),
        given(trigger, "profile.warsaw_trigger.not_configured"))

    private fun meal(fiber: String? = "0", fat: String? = "0", protein: String? = "0") = MealNutrition(
        given(fiber, "meal.fiber.missing"), given(fat, "meal.fat.missing"), given(protein, "meal.protein.missing"))

    /** 60 g at 10 g/U and glucose on target: 6 U without any nutrition rule. */
    private fun calculate(rules: NutritionRules = rules(), meal: MealNutrition = meal(), carbs: String? = "60",
                          confirmed: Boolean = true, strategy: WarsawStrategy? = WarsawStrategy.AUTO) =
        CandidateEngine.calculate(request(profile = Input.Provided(profile(target = "190", nutritionRules = rules,
            confirmed = confirmed)), carbs = carbs, nutrition = meal,
            strategy = strategy?.let { Input.Provided(it) } ?: Input.Unavailable(UNKNOWN_STRATEGY)))

    private companion object {
        const val UNKNOWN_STRATEGY = "profile.warsaw_strategy.not_configured"

        /** The captured vectors where Legacy deducted fibre: the declared divergence of ADR 0127, and only these. */
        val DEDUCTED_BY_LEGACY = setOf("fiber_deducted", "fiber_just_above_threshold", "fiber_factor_one",
            "fiber_and_warsaw_with_iob_and_correction")
    }

    private fun units(outcome: StepOutcome) = (outcome as StepOutcome.Computed).units
    private fun causes(outcome: StepOutcome) = (outcome as StepOutcome.Blocked).causes
    private fun fact(result: CandidateResult, step: CandidateStep, key: String) =
        (result.step(step) as StepOutcome.Computed).facts.first { it.key == key }.value

    /** Legacy `_calculate_core`, operation by operation: the carbohydrates it doses after its fibre rule. */
    private fun legacyDosedCarbs(v: NutritionVector): Double {
        val carbs = v.carbs.toDouble()
        val fiber = v.fiber.toDouble()
        if (fiber >= carbs || fiber <= v.fiberThreshold.toDouble()) return carbs
        return max(0.0, carbs - fiber * v.fiberFactor.toDouble())
    }

    private fun run(v: NutritionVector, carbs: String) = CandidateEngine.calculate(request(
        profile = Input.Provided(profile(v.carbRatio, v.sensitivity, v.target, roundStep = v.roundStep,
            maxBolus = v.maxBolus, maxCorrection = v.maxCorrection, nutritionRules = NutritionRules(
                Input.Provided(q(v.warsawSimple)), Input.Provided(q(v.warsawDual)), Input.Provided(q(v.warsawTrigger))))),
        carbs = carbs,
        glucose = Input.Provided(GlucoseValue(q(v.glucose), GlucoseUnitCode.MG_DL, GlucoseOrigin.MANUAL_ENTRY,
            0L, false, "manual")),
        iob = v.iob,
        nutrition = MealNutrition(Input.Provided(q(v.fiber)), Input.Provided(q(v.fat)), Input.Provided(q(v.protein))),
        strategy = Input.Provided(WarsawStrategy.entries.first { it.code == v.strategy }),
    ))

    /**
     * Every captured vector is still reproduced bit by bit. Where Legacy deducted fibre, its formula runs here, in the
     * test, and the engine gives Legacy's numbers with the carbohydrates that formula leaves.
     */
    @Test
    fun matchesEveryNutritionVectorCapturedFromLegacyExactly() {
        assertEquals(CandidateRuleSet.LEGACY_SHA, NUTRITION_VECTORS_SHA)
        assertTrue(NUTRITION_VECTORS.size >= 20)
        for (v in NUTRITION_VECTORS) {
            val dosed = legacyDosedCarbs(v)
            val carbs = if (dosed == v.carbs.toDouble()) v.carbs else dosed.toString().removeSuffix(".0")
            assertEquals(dosed, carbs.toDouble(), v.name)
            val result = run(v, carbs)
            assertEquals(v.mealU, units(result.step(CandidateStep.MEAL)), v.name)
            assertEquals(v.correctionU, units(result.step(CandidateStep.CORRECTION_LIMIT)), v.name)
            assertEquals(v.iobAppliedU, fact(result, CandidateStep.IOB, "iob_applied_to_correction_u"), v.name)
            assertEquals(v.totalU, units(result.total), v.name)
            // Legacy reports the rounded later part only before the maximum bolus and the hypo stop reduce it.
            val reduced = fact(result, CandidateStep.MAX_BOLUS, "limited") == 1.0 ||
                fact(result, CandidateStep.HYPO_STOP, "applied") == 1.0
            if (!reduced) assertEquals(v.extendedU, fact(result, CandidateStep.ROUNDING, "rounded_extended_u"), v.name)
            assertFalse(result.usableForTreatment, v.name)
        }
    }

    /** ADR 0127: with the carbohydrates of the meal, exactly the vectors where Legacy deducted fibre give more. */
    @Test
    fun theFibreIsTheOnlyDeclaredDivergenceOfTheNutritionVectors() {
        assertEquals(DEDUCTED_BY_LEGACY,
            NUTRITION_VECTORS.filter { legacyDosedCarbs(it) != it.carbs.toDouble() }.map { it.name }.toSet())
        for (v in NUTRITION_VECTORS) {
            val result = run(v, v.carbs)
            if (v.name in DEDUCTED_BY_LEGACY) {
                val back = (v.carbs.toDouble() - legacyDosedCarbs(v)) / v.carbRatio.toDouble()
                assertEquals(v.mealU + back, units(result.step(CandidateStep.MEAL)), 1e-12, v.name)
                assertTrue(units(result.total) > v.totalU, v.name)
            } else {
                assertEquals(v.mealU, units(result.step(CandidateStep.MEAL)), v.name)
                assertEquals(v.totalU, units(result.total), v.name)
            }
        }
    }

    @Test
    fun theFibreNeverChangesTheDoseWhateverItsAmount() {
        val none = calculate(meal = meal(fat = "20", protein = "30"))
        for (fiber in listOf("0.1", "5", "5.001", "12", "59.9", "60", "80", null)) {
            val result = calculate(meal = meal(fiber = fiber, fat = "20", protein = "30"))
            assertEquals(none.steps, result.steps, "$fiber")
            assertEquals(none.total, result.total, "$fiber")
            assertEquals(none.delivery, result.delivery, "$fiber")
        }
        assertEquals(6.0, units(calculate(meal = meal(fiber = "12")).total))
    }

    /** ADR 0039: a typed amount that is not a number still blocks, also when no rule would use it. */
    @Test
    fun aFibreThatIsNotANumberStillBlocks() {
        val typed = meal().copy(fiber = Input.Unavailable(FiberCauses.INVALID))
        assertEquals(listOf("meal.fiber.invalid"), causes(calculate(meal = typed).step(CandidateStep.MEAL)))
        assertTrue(calculate(meal = typed).total is StepOutcome.Blocked)
    }

    @Test
    fun theResultSaysTheFibreDeductionIsNotApplied() {
        val notApplied = calculate().notApplied
        assertTrue("fiber_deduction" in notApplied)
        assertFalse("warsaw_fat_protein" in notApplied)
        assertFalse("dual_bolus" in notApplied)
    }

    @Test
    fun anUnknownNutrientBlocksTheMealInsteadOfCountingAsZero() {
        val result = calculate(meal = MealNutrition.UNKNOWN)
        assertEquals(listOf("meal.fat.missing", "meal.protein.missing"),
            causes(result.step(CandidateStep.MEAL)))
        assertEquals(listOf("depends_on.meal"), causes(result.step(CandidateStep.EXTENDED)))
        assertTrue(result.total is StepOutcome.Blocked)
        assertEquals(listOf("meal.fat.missing"), causes(calculate(meal = meal(fat = null)).step(CandidateStep.MEAL)))
    }

    @Test
    fun aFactorOfZeroSwitchesTheRuleOffAndItsNutrientIsNotRead() {
        val off = rules(simple = "0", dual = "0")
        assertEquals(6.0, units(calculate(off, MealNutrition.UNKNOWN).total))
    }

    @Test
    fun declaredZeroNutrientsNeedNoRulesAtAll() {
        assertEquals(6.0, units(calculate(NutritionRules.NOT_IN_SCHEMA, meal()).total))
        // Without carbohydrates fat and protein are still read.
        assertEquals(listOf("meal.fat.missing", "meal.protein.missing"),
            causes(calculate(NutritionRules.NOT_IN_SCHEMA, MealNutrition.UNKNOWN, carbs = "0").step(CandidateStep.MEAL)))
        assertEquals(0.0, units(calculate(NutritionRules.NOT_IN_SCHEMA, meal(fiber = null), carbs = "0")
            .step(CandidateStep.MEAL)))
    }

    @Test
    fun rulesMissingFromTheProfileBlockOnlyWhenTheyWouldBeRead() {
        val none = NutritionRules.NOT_IN_SCHEMA
        // The fibre needs no rule at all.
        assertEquals(6.0, units(calculate(none, meal(fiber = "12")).total))
        assertEquals(listOf("profile.warsaw_trigger.not_in_schema"),
            causes(calculate(none, meal(fat = "20", protein = "30")).step(CandidateStep.MEAL)))
        // At or below 50 kcal Legacy applies nothing, so no rule is read.
        assertEquals(6.0, units(calculate(none, meal(protein = "12.5")).total))
        assertEquals(listOf("profile.warsaw_factor_simple.not_configured"),
            causes(calculate(rules(simple = null), meal(fat = "10", protein = "20")).step(CandidateStep.MEAL)))
        assertEquals(listOf("profile.warsaw_factor_dual.not_configured"),
            causes(calculate(rules(dual = null), meal(fat = "20", protein = "30")).step(CandidateStep.MEAL)))
    }

    @Test
    fun theNormalStrategyNeverReadsTheTriggerOrTheDualFactor() {
        val result = calculate(rules(dual = null, trigger = null), meal(fat = "20", protein = "30"),
            strategy = WarsawStrategy.NORMAL)
        // 300 kcal = 3 FPU x 10 g x 0.1 = 3 g at 10 g/U = 0.3 U on top of 6 U.
        assertEquals(6.3, units(result.step(CandidateStep.MEAL)), 1e-12)
        assertEquals(0.0, units(result.step(CandidateStep.EXTENDED)))
    }

    /** ADR 0048: an unknown strategy blocks only a meal that reaches the Warsaw rule, never assumes `auto`. */
    @Test
    fun anUnknownStrategyBlocksOnlyAMealThatNeedsIt() {
        assertEquals(listOf(UNKNOWN_STRATEGY),
            causes(calculate(meal = meal(fat = "20", protein = "30"), strategy = null).step(CandidateStep.MEAL)))
        assertEquals(listOf(UNKNOWN_STRATEGY),
            causes(calculate(meal = meal(fat = "10", protein = "20"), strategy = null).step(CandidateStep.MEAL)))
        // No fat or protein, 50 kcal or less, or both factors at 0: the strategy is not read.
        assertEquals(6.0, units(calculate(strategy = null).total))
        assertEquals(6.0, units(calculate(meal = meal(protein = "12.5"), strategy = null).total))
        assertEquals(6.0, units(calculate(rules(simple = "0", dual = "0"), meal(fat = "20", protein = "30"),
            strategy = null).total))
    }

    @Test
    fun anUnconfirmedProfileBlocksTheRules() {
        assertEquals(listOf("profile.unconfirmed"),
            causes(calculate(meal = meal(fat = "10", protein = "20"), confirmed = false).step(CandidateStep.MEAL)))
    }

    @Test
    fun warsawWithoutCarbohydratesStillNeedsTheCarbRatio() {
        val result = CandidateEngine.calculate(request(profile = Input.Provided(profile(carbRatio = null, target = "190",
            nutritionRules = rules())), carbs = "0", nutrition = meal(fat = "10", protein = "10")))
        assertEquals(listOf("profile.carb_ratio.not_configured"), causes(result.step(CandidateStep.MEAL)))
    }

    @Test
    fun theExtendedPartIsAStepOfItsOwnAndIsAddedToTheTotal() {
        val result = calculate(meal = meal(fat = "20", protein = "30"))
        assertEquals(6.0, units(result.step(CandidateStep.MEAL)))
        // 3 FPU x 10 g x 0.2 = 6 g at 10 g/U.
        assertEquals(0.6, units(result.step(CandidateStep.EXTENDED)), 1e-12)
        assertEquals(6.6, units(result.total), 1e-12)
    }

    @Test
    fun theFingerprintCoversNutrientsRulesAndStrategy() {
        val base = calculate(meal = meal(fiber = "12", fat = "20", protein = "30")).inputFingerprintSha256
        val variants = listOf(
            calculate(meal = meal(fiber = "11", fat = "20", protein = "30")),
            calculate(meal = meal(fiber = "12", fat = "21", protein = "30")),
            calculate(meal = meal(fiber = "12", fat = "20", protein = "31")),
            calculate(meal = meal(fiber = null, fat = "20", protein = "30")),
            calculate(rules(simple = "0.2"), meal(fiber = "12", fat = "20", protein = "30")),
            calculate(rules(dual = "0.3"), meal(fiber = "12", fat = "20", protein = "30")),
            calculate(rules(trigger = "301"), meal(fiber = "12", fat = "20", protein = "30")),
            calculate(meal = meal(fiber = "12", fat = "20", protein = "30"), strategy = WarsawStrategy.NORMAL),
            calculate(meal = meal(fiber = "12", fat = "20", protein = "30"), strategy = null),
        )
        variants.forEach { assertNotEquals(base, it.inputFingerprintSha256) }
    }
}
