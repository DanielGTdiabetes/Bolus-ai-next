package org.bolusai.engine.candidate

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** ADR 0038: dual delivery in the candidate engine. It is metadata of the total. Synthetic inputs only. */
class CandidateDualDeliveryTest {
    private fun q(text: String) = Quantity(text)
    private fun units(outcome: StepOutcome) = (outcome as StepOutcome.Computed).units
    private fun split(result: CandidateResult) = result.delivery as DeliveryOutcome.Split

    /** Legacy `max_iob_u=None` is "no limit"; in Next that is the declared value 0. */
    private fun request(v: DualDeliveryVector, dual: Boolean) = request(
        profile = Input.Provided(profile(v.carbRatio, v.sensitivity, v.target, roundStep = v.roundStep, maxBolus = v.maxBolus,
            nutritionRules = NutritionRules(Input.Provided(q("0")), Input.Provided(q("0")),
                Input.Provided(q(DUAL_DELIVERY_VECTORS_WARSAW_SIMPLE)), Input.Provided(q(DUAL_DELIVERY_VECTORS_WARSAW_DUAL)),
                Input.Provided(q(DUAL_DELIVERY_VECTORS_WARSAW_TRIGGER))),
            maxIob = v.maxIob ?: "0", minBolusInterval = "0")),
        carbs = v.carbs,
        glucose = Input.Provided(GlucoseValue(q(v.glucose), GlucoseUnitCode.MG_DL, GlucoseOrigin.MANUAL_ENTRY, 0L, false,
            "manual")),
        iob = v.iob,
        nutrition = MealNutrition(Input.Provided(q("0")), Input.Provided(q(v.fat)), Input.Provided(q(v.protein))),
        exercise = if (v.exerciseMinutes == 0) Input.Provided(ExercisePlan.NotPlanned) else
            Input.Provided(ExercisePlan.Planned(v.exerciseMinutes, ExerciseIntensity.entries.first { it.code == v.exerciseIntensity })),
    ).copy(dualDelivery = dual)

    @Test
    fun matchesEveryDeliveryVectorCapturedFromLegacyExactly() {
        assertEquals(CandidateRuleSet.LEGACY_SHA, DUAL_DELIVERY_VECTORS_SHA)
        assertTrue(DUAL_DELIVERY_VECTORS.size >= 16)
        for (v in DUAL_DELIVERY_VECTORS) {
            val off = CandidateEngine.calculate(request(v, dual = false))
            val on = CandidateEngine.calculate(request(v, dual = true))
            assertEquals(v.totalU, units(off.total), v.name)
            // The switch never changes the total, nor any step.
            assertEquals(off.total, on.total, v.name)
            assertEquals(off.steps, on.steps, v.name)
            assertEquals(DeliveryOutcome.Split(v.offUpfrontU, v.offLaterU, v.offDurationMin), off.delivery, v.name)
            assertEquals(DeliveryOutcome.Split(v.onUpfrontU, v.onLaterU, v.onDurationMin), on.delivery, v.name)
            assertFalse(on.usableForTreatment, v.name)
        }
    }

    @Test
    fun withoutDualDeliveryEverythingIsGivenNow() {
        for (v in DUAL_DELIVERY_VECTORS) {
            val delivery = split(CandidateEngine.calculate(request(v, dual = false)))
            assertEquals(v.totalU, delivery.upfrontUnits, v.name)
            assertEquals(0.0, delivery.laterUnits, v.name)
            assertEquals(0, delivery.durationMinutes, v.name)
        }
    }

    @Test
    fun anExtendedPartAlwaysLastsTheWarsawDuration() {
        val withLater = DUAL_DELIVERY_VECTORS.map { split(CandidateEngine.calculate(request(it, dual = true))) }
            .filter { it.laterUnits > 0 }
        assertTrue(withLater.size >= 8)
        assertTrue(withLater.all { it.durationMinutes == CandidateRuleSet.LEGACY_DUAL_WARSAW_DURATION_MINUTES })
        assertEquals(240, CandidateRuleSet.LEGACY_DUAL_WARSAW_DURATION_MINUTES)
    }

    /** Observed in Legacy and copied: the parts can add up to less than the total after the maximum bolus. */
    @Test
    fun theMaximumBolusCanLeaveLessInThePartsThanInTheTotal() {
        val v = DUAL_DELIVERY_VECTORS.first { it.name == "maximum_bolus_larger_than_the_upfront_part" }
        val result = CandidateEngine.calculate(request(v, dual = true))
        assertEquals(1.0, units(result.total))
        assertEquals(DeliveryOutcome.Split(0.0, 0.5, 240), result.delivery)
        assertTrue(Warnings.MAX_BOLUS_LIMITED in result.warnings)
    }

    @Test
    fun aBlockedTotalBlocksTheDeliveryWithTheSameCauses() {
        val v = DUAL_DELIVERY_VECTORS.first { it.name == "warsaw_extended_part" }
        val result = CandidateEngine.calculate(request(v, dual = true).copy(glucose = Input.Unavailable("glucose.missing")))
        val total = result.total as StepOutcome.Blocked
        assertEquals(DeliveryOutcome.Blocked(total.causes), result.delivery)
    }

    @Test
    fun thePreferenceIsPartOfTheFingerprintAndNoLongerListedAsNotApplied() {
        val v = DUAL_DELIVERY_VECTORS.first { it.name == "warsaw_extended_part" }
        val off = CandidateEngine.calculate(request(v, dual = false))
        val on = CandidateEngine.calculate(request(v, dual = true))
        assertNotEquals(off.inputFingerprintSha256, on.inputFingerprintSha256)
        assertTrue("dual_delivery=true\n" in CandidateCodec.encode(request(v, dual = true)))
        assertTrue("dual_delivery=false\n" in CandidateCodec.encode(request(v, dual = false)))
        assertFalse("dual_bolus" in on.notApplied)
    }
}
