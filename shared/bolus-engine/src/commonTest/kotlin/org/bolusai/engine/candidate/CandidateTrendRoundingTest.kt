package org.bolusai.engine.candidate

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR 0090: the rounding by the sensor arrow (Legacy «Redondeo Inteligente (Techne)», `_smart_round`) in the single
 * engine. Every branch, its borders, the vectors captured from Legacy and that the switch off changes nothing at all.
 * Synthetic inputs only.
 */
class CandidateTrendRoundingTest {
    private fun q(text: String) = Quantity(text)
    private fun units(outcome: StepOutcome) = (outcome as StepOutcome.Computed).units
    private fun facts(result: CandidateResult, step: CandidateStep) =
        (result.step(step) as StepOutcome.Computed).facts.associate { it.key to it.value }
    private fun glucose(mgDl: String) = Input.Provided(GlucoseValue(q(mgDl), GlucoseUnitCode.MG_DL,
        GlucoseOrigin.DEXCOM_PERMISSION_SET, 1_000L, measurementTimeVerified = false, sourceReference = "dexcom"))
    private fun trend(t: SensorTrend): Input<SensorTrend> = Input.Provided(t)
    private fun on(t: Input<SensorTrend>, max: String = "0.5") = TrendRounding.On(q(max), t)

    /** 52 g at 10 g/U, glucose 150 to 110 at 40: 5.2 + 1.0 = 6.2 U before rounding. */
    private fun run(rounding: TrendRounding, glucose: String = "150", roundStep: String = "0.5", carbs: String = "52",
                    maxBolus: String = "15", modes: TemporaryModes = TemporaryModes.OFF): CandidateResult =
        CandidateEngine.calculate(request(carbs = carbs, glucose = glucose(glucose), roundStep = roundStep,
            maxBolus = maxBolus).copy(trendRounding = rounding, modes = modes))

    private fun decide(value: Double, step: Double, t: Input<SensorTrend>, max: String = "0.5", bg: Double = 150.0,
                       alcohol: Boolean = false) =
        DirectedRounding.decide(value, step, on(t, max), alcohol, Input.Provided(bg))

    // ---------------------------------------------------------------------------------------------------------------
    // Off: nothing moves

    @Test
    fun withTheSwitchOffTheResultFingerprintAndFactsAreByteIdenticalToBefore() {
        // The golden hashes of CandidateTemporaryModesTest, captured before this rule existed (engine 0.13.0-candidate, again for 0.14.0-candidate by ADR 0097,
        // rule set v7): the same requests with the rounding by the arrow explicitly off give the same texts.
        val golden = listOf(
            request() to ("089d3a851b76e35342b83ac4517d1728fafc8f05aa27838f844be7531495cb09" to
                "97a10b4c68dd2160f4cd8fae893ac1d467f81c4c1e7cdbbbc17812c6269fb916"),
            request(carbs = "0", glucose = Input.Unavailable("glucose.missing")) to
                ("3f1588c8b5badb3427b388d28afaeddd566043c82158c83b1b1476b1c6db2838" to
                    "90ddd301093c1d0e913fd940842e98a302e2ac33b35d20951feb53be94c6b629"),
            request(iob = "1.5", exercise = Input.Provided(ExercisePlan.Planned(45, ExerciseIntensity.HIGH))) to
                ("e9c967c9f5891d7ed593f14c83ad8214cad87be7b1572b765beb89f144c1b86e" to
                    "6d008da692b7e9caf091ba8359094b96da045046ee73703f9b30a06eb2bb18ce"),
        )
        for ((r, expected) in golden) {
            val request = r.copy(trendRounding = TrendRounding.Off)
            val result = CandidateEngine.calculate(request)
            assertEquals(expected.first, result.inputFingerprintSha256)
            assertEquals(expected.second, EngineSha256.hex(("${result.engineVersion}|${result.ruleSetId}|" +
                "${result.legacySha}|${result.steps}|${result.total}|${result.warnings}|${result.notApplied}|" +
                "${result.delivery}|${result.sensitivityAdjustment}").encodeToByteArray()))
            assertNull(result.trendRounding)
            assertFalse(CandidateCodec.encode(request).contains("trend_rounding"))
            assertTrue("techne_rounding" in result.notApplied)
        }
        assertEquals(TrendRounding.Off, request().trendRounding)
    }

    @Test
    fun offRoundsToTheNearestWhateverTheArrowWouldHaveDone() {
        val off = run(TrendRounding.Off)
        assertEquals(6.0, units(off.total))
        assertEquals(setOf("unrounded_u", "round_step_u", "rounded_upfront_u", "unrounded_extended_u", "rounded_extended_u"),
            facts(off, CandidateStep.ROUNDING).keys)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // The rule, branch by branch, through the engine

    @Test
    fun aRisingArrowRoundsTheUpfrontPartUpAndSaysSo() {
        for (t in listOf(SensorTrend.DOUBLE_UP, SensorTrend.SINGLE_UP, SensorTrend.FORTY_FIVE_UP)) {
            val result = run(on(trend(t)))
            assertEquals(6.5, units(result.total), t.code)
            val outcome = result.trendRounding!!
            assertEquals(TrendRoundingCodes.APPLIED_UP, outcome.decision)
            assertTrue(outcome.applied)
            assertEquals(t, outcome.trend)
            assertEquals(6.0, outcome.nearestUnits)
            assertEquals(6.5, outcome.appliedUnits)
            val f = facts(result, CandidateStep.ROUNDING)
            assertEquals(6.5, f["rounded_upfront_u"])
            assertEquals(6.0, f["trend_rounding_nearest_upfront_u"])
            assertEquals(0.5, f["trend_rounding_max_change_u"])
            assertEquals(1.0, f["trend_rounding_direction"])
            assertEquals(6.5, f["trend_rounding_proposed_upfront_u"])
            assertEquals(1.0, f["trend_rounding_applied"])
            assertFalse("techne_rounding" in result.notApplied)
            assertFalse(result.usableForTreatment)
        }
    }

    @Test
    fun aFallingArrowRoundsTheUpfrontPartDown() {
        for (t in listOf(SensorTrend.DOUBLE_DOWN, SensorTrend.SINGLE_DOWN, SensorTrend.FORTY_FIVE_DOWN)) {
            // 5.8 + 1.0 = 6.8: nearest 7.0, falling 6.5.
            val result = run(on(trend(t)), carbs = "58")
            assertEquals(6.5, units(result.total), t.code)
            assertEquals(TrendRoundingCodes.APPLIED_DOWN, result.trendRounding!!.decision)
            assertEquals(-1.0, facts(result, CandidateStep.ROUNDING)["trend_rounding_direction"])
        }
    }

    @Test
    fun aFlatArrowRoundsToTheNearest() {
        val result = run(on(trend(SensorTrend.FLAT)))
        assertEquals(6.0, units(result.total))
        assertEquals(TrendRoundingCodes.FLAT, result.trendRounding!!.decision)
        assertEquals(0.0, facts(result, CandidateStep.ROUNDING)["trend_rounding_direction"])
        assertEquals(0.0, facts(result, CandidateStep.ROUNDING)["trend_rounding_applied"])
        assertNull(result.trendRounding!!.proposedUnits)
    }

    @Test
    fun withoutAnArrowTheRoundingIsTheNearestWithTheCauseAndNothingBlocks() {
        for (cause in listOf("trend.manual_entry", "trend.reading_unavailable", "trend.reading_changed",
            SensorTrends.NO_DIRECTION, SensorTrends.UNRECOGNIZED)) {
            val result = run(on(Input.Unavailable(cause)))
            assertEquals(6.0, units(result.total), cause)
            assertEquals(TrendRoundingCodes.TREND_UNAVAILABLE, result.trendRounding!!.decision)
            assertEquals(cause, result.trendRounding!!.cause)
            assertNull(facts(result, CandidateStep.ROUNDING)["trend_rounding_direction"])
        }
    }

    @Test
    fun belowOneHundredARisingArrowKeepsTheNearestAndAtOneHundredItRoundsUp() {
        // Legacy `bg < 100`, strictly. 54 g at 10 and (99 - 110) / 40: 5.125 U, nearest 5 and up 6 with step 1.
        val below = run(on(trend(SensorTrend.SINGLE_UP)), glucose = "99", roundStep = "1", carbs = "54")
        assertEquals(TrendRoundingCodes.RISING_BELOW_GUARD, below.trendRounding!!.decision)
        assertEquals(5.0, units(below.total))
        val at = run(on(trend(SensorTrend.SINGLE_UP), max = "1"), glucose = "100", roundStep = "1", carbs = "54")
        assertEquals(TrendRoundingCodes.APPLIED_UP, at.trendRounding!!.decision)
        assertEquals(6.0, units(at.total))
        // The guard is only for a rising arrow: falling below 100 still rounds down.
        val falling = run(on(trend(SensorTrend.SINGLE_DOWN)), glucose = "95", carbs = "58")
        assertEquals(TrendRoundingCodes.APPLIED_DOWN, falling.trendRounding!!.decision)
        assertEquals(TrendRoundingCodes.RISING_BELOW_GUARD, decide(2.1, 0.5, trend(SensorTrend.SINGLE_UP), bg = 99.9).decision)
        assertEquals(TrendRoundingCodes.APPLIED_UP, decide(2.1, 0.5, trend(SensorTrend.SINGLE_UP), bg = 100.0).decision)
        assertEquals(100.0, TrendRoundingRules.LEGACY_RISING_GUARD_BELOW_MG_DL)
    }

    @Test
    fun aChangeAboveTheMaximumKeepsTheNearest() {
        // 6.2 with step 1: nearest 6, up 7 is 0.8 away.
        val result = run(on(trend(SensorTrend.SINGLE_UP)), roundStep = "1")
        assertEquals(6.0, units(result.total))
        assertEquals(TrendRoundingCodes.CHANGE_ABOVE_MAX, result.trendRounding!!.decision)
        assertEquals(7.0, result.trendRounding!!.proposedUnits)
        assertEquals(0.0, facts(result, CandidateStep.ROUNDING)["trend_rounding_applied"])
    }

    @Test
    fun theMaximumChangeBorderIsLegacysWithItsTolerance() {
        val up = trend(SensorTrend.SINGLE_UP)
        // 2.0 - 1.4 is 0.6000000000000001 in binary.
        assertEquals(TrendRoundingCodes.APPLIED_UP, decide(1.4, 1.0, up, max = "0.6").decision)
        assertEquals(TrendRoundingCodes.CHANGE_ABOVE_MAX, decide(1.4, 1.0, up, max = "0.5").decision)
        // max + 0.001 = 0.6 and the change is 0.6000000000000001: above, as in Legacy.
        assertEquals(TrendRoundingCodes.CHANGE_ABOVE_MAX, decide(1.4, 1.0, up, max = "0.599").decision)
        // 0.5001 is within 0.5 + 0.001.
        assertEquals(TrendRoundingCodes.APPLIED_UP, decide(1.4999, 1.0, up, max = "0.5").decision)
        assertEquals(0.001, TrendRoundingRules.LEGACY_MAX_CHANGE_TOLERANCE_U)
    }

    @Test
    fun whenTheArrowsMultipleIsTheNearestOneNothingIsSaidToBeApplied() {
        assertEquals(TrendRoundingCodes.SAME_AS_NEAREST, decide(2.4, 0.5, trend(SensorTrend.SINGLE_UP)).decision)
        assertEquals(TrendRoundingCodes.SAME_AS_NEAREST, decide(2.1, 0.5, trend(SensorTrend.SINGLE_DOWN)).decision)
        assertEquals(TrendRoundingCodes.SAME_AS_NEAREST, decide(2.5, 0.5, trend(SensorTrend.SINGLE_UP)).decision)
        assertEquals(TrendRoundingCodes.SAME_AS_NEAREST, decide(0.0, 0.5, trend(SensorTrend.SINGLE_UP)).decision)
        assertFalse(decide(2.5, 0.5, trend(SensorTrend.SINGLE_DOWN)).applied)
    }

    @Test
    fun theAlcoholModeKeepsTheNearest() {
        // Glucose at target: alcohol withholds no correction, so only the rounding is compared.
        val modes = TemporaryModes(alcohol = AlcoholMode.On(0L))
        val result = run(on(trend(SensorTrend.SINGLE_UP)), glucose = "110", modes = modes)
        assertEquals(TrendRoundingCodes.ALCOHOL_MODE, result.trendRounding!!.decision)
        assertEquals(5.0, units(result.total))
        assertNull(result.alcoholWithheldCorrectionUnits)
    }

    @Test
    fun withoutAGlucoseInMgDlTheArrowIsNotFollowed() {
        // As the 70 mg/dL stop: the rule is traced in mg/dL only and nothing is converted. A glucose in mmol/L reaches
        // the rounding as the engine's cause; with a profile in mg/dL the calculation blocks earlier and never rounds.
        val mmolCause = Input.Unavailable("glucose.unit_not_traced_for_candidate")
        val decided = DirectedRounding.decide(6.8, 0.5, on(trend(SensorTrend.SINGLE_DOWN)), false, mmolCause)
        assertEquals(TrendRoundingCodes.GLUCOSE_UNAVAILABLE, decided.decision)
        assertEquals("glucose.unit_not_traced_for_candidate", decided.cause)
        assertEquals(7.0, decided.appliedUnits)
        val mmol = CandidateEngine.calculate(request(carbs = "52", roundStep = "0.5",
            glucose = Input.Provided(GlucoseValue(q("8.3"), GlucoseUnitCode.MMOL_L, GlucoseOrigin.DEXCOM_PERMISSION_SET, 1_000L,
                false, "dexcom"))).copy(trendRounding = on(trend(SensorTrend.SINGLE_DOWN))))
        assertTrue(mmol.trendRounding == null || mmol.trendRounding!!.decision == TrendRoundingCodes.GLUCOSE_UNAVAILABLE)
        // An absent glucose: the meal is dosed (ADR 0039) and rounded to the nearest.
        val absent = CandidateEngine.calculate(request(carbs = "52", roundStep = "0.5",
            glucose = Input.Unavailable("glucose.dexcom.expired")).copy(trendRounding = on(trend(SensorTrend.SINGLE_DOWN))))
        assertEquals(TrendRoundingCodes.GLUCOSE_UNAVAILABLE, absent.trendRounding!!.decision)
        assertEquals(5.0, units(absent.total))
    }

    @Test
    fun aSwitchOnWithoutReadableSettingsRoundsToTheNearestWithTheCause() {
        val result = run(TrendRounding.SettingsUnavailable("profile.trend_rounding_max_change.not_configured"))
        assertEquals(6.0, units(result.total))
        assertEquals(TrendRoundingCodes.SETTINGS_UNAVAILABLE, result.trendRounding!!.decision)
        assertEquals("profile.trend_rounding_max_change.not_configured", result.trendRounding!!.cause)
        assertTrue("techne_rounding" in result.notApplied)
    }

    @Test
    fun theExtendedPartIsAlwaysRoundedToTheNearest() {
        // Warsaw dual: the arrow moves the upfront part only, as Legacy `final_later = _round_step(...)`.
        val rules = NutritionRules(Input.Provided(q("0")), Input.Provided(q("0")), Input.Provided(q("0.1")),
            Input.Provided(q("0.2")), Input.Provided(q("300")))
        val base = request(carbs = "40", glucose = glucose("150"), roundStep = "0.5",
            profile = Input.Provided(profile(roundStep = "0.5", nutritionRules = rules)),
            nutrition = MealNutrition(Input.Provided(q("0")), Input.Provided(q("20")), Input.Provided(q("30"))))
            .copy(dualDelivery = true)
        val off = CandidateEngine.calculate(base)
        val up = CandidateEngine.calculate(base.copy(trendRounding = on(trend(SensorTrend.SINGLE_UP))))
        assertEquals(facts(off, CandidateStep.ROUNDING)["rounded_extended_u"], facts(up, CandidateStep.ROUNDING)["rounded_extended_u"])
        val split = up.delivery as DeliveryOutcome.Split
        assertEquals(units(up.total), split.upfrontUnits + split.laterUnits, 1e-12)
    }

    @Test
    fun theMaximumBolusAndTheHypoStopStillComeAfter() {
        // 5.6 rising with step 0.5 → 6.0 upfront, cut to a maximum of 5.0 on the step.
        val capped = run(on(trend(SensorTrend.SINGLE_UP)), glucose = "110", carbs = "56", maxBolus = "5")
        assertEquals(TrendRoundingCodes.APPLIED_UP, capped.trendRounding!!.decision)
        assertEquals(5.0, units(capped.total))
        assertTrue(Warnings.MAX_BOLUS_LIMITED in capped.warnings)
        val hypo = run(on(trend(SensorTrend.SINGLE_DOWN)), glucose = "65")
        assertEquals(0.0, units(hypo.total))
        assertEquals((hypo.delivery as DeliveryOutcome.Split).upfrontUnits, 0.0)
    }

    @Test
    fun theFingerprintNamesTheSwitchTheMaximumAndTheArrow() {
        val up = request().copy(trendRounding = on(trend(SensorTrend.SINGLE_UP)))
        val text = CandidateCodec.encode(up)
        assertTrue("trend_rounding=on:rule_set=${TrendRoundingRules.ID}:max_change=0.5" in text.lines())
        assertTrue("trend_rounding.trend=single_up" in text.lines())
        val missing = CandidateCodec.encode(request().copy(trendRounding = on(Input.Unavailable("trend.manual_entry"))))
        assertTrue("trend_rounding.trend=~trend.manual_entry" in missing.lines())
        val down = request().copy(trendRounding = on(trend(SensorTrend.SINGLE_DOWN)))
        val fingerprints = listOf(request(), up, down, request().copy(trendRounding = on(trend(SensorTrend.SINGLE_UP), "1")),
            request().copy(trendRounding = TrendRounding.SettingsUnavailable("profile.trend_rounding_max_change.not_configured")))
            .map { CandidateEngine.calculate(it).inputFingerprintSha256 }
        assertEquals(fingerprints.size, fingerprints.toSet().size)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Steps that are not exact in binary, and invariants

    @Test
    fun stepsOfTenthsHalvesAndWholeUnitsKeepTheTotalOnTheStep() {
        for (step in listOf("0.05", "0.1", "0.5", "1")) {
            for (t in SensorTrend.entries) {
                for (carbs in listOf("23", "47", "52", "58", "61.5", "73")) {
                    val result = run(on(trend(t), max = "1"), roundStep = step, carbs = carbs)
                    val total = units(result.total)
                    val s = q(step)
                    val steps = total / s.value
                    assertEquals(kotlin.math.round(steps), steps, 1e-9, "$step ${t.code} $carbs")
                    val split = result.delivery as DeliveryOutcome.Split
                    assertEquals(total, split.upfrontUnits + split.laterUnits, 1e-12)
                    assertTrue(total <= 15.0)
                    // Never more than one step and never more than the maximum change away from the unrounded value.
                    val unrounded = facts(result, CandidateStep.ROUNDING)["unrounded_u"]!!
                    assertTrue(kotlin.math.abs(total - unrounded) <= maxOf(s.value, 1.0) + 1e-9)
                    if (t.rising) assertTrue(total >= units(run(TrendRounding.Off, roundStep = step, carbs = carbs).total))
                    if (t.falling) assertTrue(total <= units(run(TrendRounding.Off, roundStep = step, carbs = carbs).total))
                }
            }
        }
    }

    @Test
    fun aValueOnTheStepFallingIsFlooredAsLegacyDoesInBinary() {
        // Observed in Legacy (ADR 0090, «Observado y no cambiado»): 2.4 / 0.1 is 23.999999999999996 in binary, so a
        // falling arrow takes 2.4 U to 2.3 U. Kept for parity; the vectors below record it.
        val result = decide(2.4, 0.1, trend(SensorTrend.SINGLE_DOWN))
        assertEquals(TrendRoundingCodes.APPLIED_DOWN, result.decision)
        assertEquals(2.3000000000000003, result.appliedUnits)
        // Rising, the same value stays where it is.
        assertEquals(TrendRoundingCodes.SAME_AS_NEAREST, decide(2.4, 0.1, trend(SensorTrend.SINGLE_UP)).decision)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Legacy vectors

    private fun legacyTrend(name: String): Input<SensorTrend> = SensorTrends.fromLiteral(name)

    @Test
    fun matchesEverySmartRoundVectorCapturedFromLegacyExactly() {
        assertEquals(TrendRoundingRules.LEGACY_SHA, TREND_ROUNDING_VECTORS_SHA)
        assertTrue(SMART_ROUND_VECTORS.size >= 35)
        for (v in SMART_ROUND_VECTORS) {
            val outcome = DirectedRounding.decide(v.value, q(v.roundStep).value, on(legacyTrend(v.trend), v.maxChange), false,
                Input.Provided(q(v.glucose).value))
            assertEquals(v.roundedU.toRawBits(), outcome.appliedUnits.toRawBits(), v.name)
        }
    }

    @Test
    fun matchesEveryCoreVectorCapturedFromLegacyWithTheSwitchOnAndOff() {
        assertTrue(TREND_ROUNDING_CORE_VECTORS.size >= 20)
        for (v in TREND_ROUNDING_CORE_VECTORS) {
            val rules = NutritionRules(Input.Provided(q("0")), Input.Provided(q("0")), Input.Provided(q("0.1")),
                Input.Provided(q("0.2")), Input.Provided(q("300")))
            val base = request(
                profile = Input.Provided(profile(v.carbRatio, v.sensitivity, v.target, roundStep = v.roundStep,
                    maxBolus = v.maxBolus, nutritionRules = rules)),
                carbs = v.carbs,
                glucose = glucose(v.glucose),
                iob = v.iob,
                nutrition = MealNutrition(Input.Provided(q("0")), Input.Provided(q(v.fat)), Input.Provided(q(v.protein))),
                exercise = if (v.exerciseMinutes == 0) Input.Provided(ExercisePlan.NotPlanned)
                    else Input.Provided(ExercisePlan.Planned(v.exerciseMinutes, ExerciseIntensity.MODERATE)),
            ).copy(modes = if (v.alcohol) TemporaryModes(alcohol = AlcoholMode.On(0L)) else TemporaryModes.OFF)
            val trend = v.trend?.let { legacyTrend(it) } ?: Input.Unavailable("trend.reading_unavailable")
            val result = CandidateEngine.calculate(base.copy(trendRounding = on(trend, v.maxChange)))
            assertEquals(v.mealU, units(result.step(CandidateStep.MEAL)), 1e-12, v.name)
            assertEquals(v.correctionU, units(result.step(CandidateStep.CORRECTION_LIMIT)), 1e-12, v.name)
            assertEquals(v.totalU, units(result.total), v.name)
            val dual = CandidateEngine.calculate(base.copy(trendRounding = on(trend, v.maxChange), dualDelivery = true))
            assertEquals(DeliveryOutcome.Split(v.upfrontDualU, v.laterDualU,
                if (v.laterDualU > 0) CandidateRuleSet.LEGACY_DUAL_WARSAW_DURATION_MINUTES else 0), dual.delivery, v.name)
            // The switch off is Legacy's `techne_enabled=False`.
            assertEquals(v.nearestTotalU, units(CandidateEngine.calculate(base).total), v.name)
        }
        // The vectors reach every decision of Legacy's rule.
        val decisions = TREND_ROUNDING_CORE_VECTORS.map { it.name }
        assertTrue(listOf("rising_rounds_up", "falling_rounds_down", "rising_below_100_rounds_to_nearest",
            "change_above_max_rounds_to_nearest", "alcohol_rounds_to_nearest", "dual_extended_part_rounds_to_nearest",
            "maximum_bolus_cuts_the_rounded_up_total", "hypo_stop_after_falling").all { it in decisions })
        assertTrue(TREND_ROUNDING_CORE_VECTORS.any { it.totalU != it.nearestTotalU })
    }

    @Test
    fun noCapturedVectorReachesTheMaximumBolusDivergence() {
        // ADR 0085: every maximum of these vectors is on the step, so Next and Legacy cut to the same value.
        for (v in TREND_ROUNDING_CORE_VECTORS) {
            assertTrue(StepArithmetic.isMultiple(q(v.maxBolus), q(v.roundStep)), v.name)
        }
    }
}
