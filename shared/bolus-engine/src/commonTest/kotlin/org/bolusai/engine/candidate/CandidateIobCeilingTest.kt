package org.bolusai.engine.candidate

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** ADR 0033: IOB ceiling and stacking warning in the candidate engine. Synthetic inputs only. */
class CandidateIobCeilingTest {
    private fun q(text: String) = Quantity(text)
    private fun units(outcome: StepOutcome) = (outcome as StepOutcome.Computed).units
    private fun causes(outcome: StepOutcome) = (outcome as StepOutcome.Blocked).causes
    private fun fact(result: CandidateResult, step: CandidateStep, key: String) =
        (result.step(step) as StepOutcome.Computed).facts.first { it.key == key }.value
    private fun minutesAgo(minutes: Int): Input<LastBolus> = Input.Provided(LastBolus.MinutesAgo(minutes))
    private val stacking = setOf(Warnings.STACKING_BELOW_MIN_INTERVAL, Warnings.STACKING_LAST_BOLUS_UNKNOWN,
        Warnings.STACKING_INTERVAL_UNKNOWN)

    /** Legacy `max_iob_u=None` is "no limit"; in Next that is the declared value 0. */
    private fun run(v: IobCeilingVector, maxIob: String? = v.maxIob ?: "0") = CandidateEngine.calculate(request(
        profile = Input.Provided(profile(v.carbRatio, v.sensitivity, v.target, roundStep = v.roundStep, maxBolus = v.maxBolus,
            nutritionRules = NutritionRules(Input.Provided(q("0")), Input.Provided(q("0")),
                Input.Provided(q(IOB_CEILING_VECTORS_WARSAW_SIMPLE)), Input.Provided(q(IOB_CEILING_VECTORS_WARSAW_DUAL)),
                Input.Provided(q(IOB_CEILING_VECTORS_WARSAW_TRIGGER))),
            maxIob = maxIob, minBolusInterval = v.minBolusIntervalMin.toString())),
        carbs = v.carbs,
        glucose = Input.Provided(GlucoseValue(q(v.glucose), GlucoseUnitCode.MG_DL, GlucoseOrigin.MANUAL_ENTRY, 0L, false,
            "manual")),
        iob = v.iob,
        nutrition = MealNutrition(Input.Provided(q("0")), Input.Provided(q(v.fat)), Input.Provided(q(v.protein))),
        exercise = if (v.exerciseMinutes == 0) Input.Provided(ExercisePlan.NotPlanned) else
            Input.Provided(ExercisePlan.Planned(v.exerciseMinutes, ExerciseIntensity.entries.first { it.code == v.exerciseIntensity })),
        lastBolus = v.lastBolusMinutes?.let(::minutesAgo) ?: Input.Unavailable("last_bolus.unknown"),
    ))

    @Test
    fun matchesEveryCeilingAndStackingVectorCapturedFromLegacyExactly() {
        assertEquals(CandidateRuleSet.LEGACY_SHA, IOB_CEILING_VECTORS_SHA)
        assertTrue(IOB_CEILING_VECTORS.size >= 25)
        for (v in IOB_CEILING_VECTORS) {
            val result = run(v)
            assertEquals(v.mealU, units(result.step(CandidateStep.MEAL)), v.name)
            assertEquals(v.correctionU, units(result.step(CandidateStep.CORRECTION_LIMIT)), v.name)
            assertEquals(v.totalU, units(result.total), v.name)
            val reduced = fact(result, CandidateStep.MAX_BOLUS, "limited") == 1.0 ||
                fact(result, CandidateStep.HYPO_STOP, "applied") == 1.0
            if (!reduced) assertEquals(v.extendedU, fact(result, CandidateStep.ROUNDING, "rounded_extended_u"), v.name)
            assertEquals(v.ceilingWarned, Warnings.MAX_IOB_LIMITED in result.warnings, v.name)
            assertEquals(v.ceilingWarned, fact(result, CandidateStep.IOB_CEILING, "limited") == 1.0, v.name)
            assertEquals(v.stackingWarned, Warnings.STACKING_BELOW_MIN_INTERVAL in result.warnings, v.name)
            // The same case with the ceiling declared off is the uncut Legacy total.
            assertEquals(v.totalWithoutCeilingU, units(run(v, maxIob = "0").total), v.name)
            assertFalse(result.usableForTreatment, v.name)
        }
    }

    @Test
    fun theCeilingIsAStepOfItsOwnBetweenIobAndExercise() {
        // 60 g at 10 g/U and 190 against 110 at 40: 8 U. With 1 U on board and a ceiling of 6 U only 5 U fit.
        val result = CandidateEngine.calculate(request(profile = Input.Provided(profile(maxIob = "6")), iob = "1"))
        val order = result.steps.map { it.step }
        assertEquals(order.indexOf(CandidateStep.IOB) + 1, order.indexOf(CandidateStep.IOB_CEILING))
        assertEquals(order.indexOf(CandidateStep.IOB_CEILING) + 1, order.indexOf(CandidateStep.EXERCISE))
        assertEquals(7.0, units(result.step(CandidateStep.IOB)))
        assertEquals(5.0, units(result.step(CandidateStep.IOB_CEILING)))
        assertEquals(8.0, fact(result, CandidateStep.IOB_CEILING, "projected_iob_u"))
        assertEquals(5.0, fact(result, CandidateStep.IOB_CEILING, "allowed_u"))
        assertEquals(7.0, fact(result, CandidateStep.IOB_CEILING, "before_ceiling_u"))
        assertEquals(5.0, units(result.total))
        assertTrue(Warnings.MAX_IOB_LIMITED in result.warnings)
        assertFalse("max_iob_ceiling" in result.notApplied)
        assertFalse("stacking_warning" in result.notApplied)
    }

    @Test
    fun zeroIsADeclaredNoLimitAndAnAbsentCeilingBlocksInsteadOfMeaningNoLimit() {
        val off = CandidateEngine.calculate(request(profile = Input.Provided(profile(maxIob = "0")), iob = "50"))
        assertEquals(0.0, fact(off, CandidateStep.IOB_CEILING, "limited"))
        assertEquals(6.0, units(off.total))
        for (cause in listOf("profile.max_iob.not_configured", "profile.max_iob.not_in_schema")) {
            val snapshot = profile().copy(maxIob = Input.Unavailable(cause))
            val result = CandidateEngine.calculate(request(profile = Input.Provided(snapshot)))
            assertEquals(listOf(cause), causes(result.step(CandidateStep.IOB_CEILING)))
            assertEquals(listOf("depends_on.iob_ceiling"), causes(result.step(CandidateStep.EXERCISE)))
            assertTrue(result.total is StepOutcome.Blocked)
            // What comes before is still computed and shown.
            assertEquals(8.0, units(result.step(CandidateStep.IOB)))
        }
        // The engine default of a snapshot built without the field is unknown, never 0.
        val bare = ProfileSnapshot(1, "a".repeat(64), true, Input.Provided(GlucoseUnitCode.MG_DL), Input.Provided("Europe/Madrid"),
            emptyList(), emptyList(), emptyList(), Input.Provided(q("0.1")), Input.Provided(q("15")), Input.Provided(q("5")))
        assertEquals(Input.Unavailable("profile.max_iob.not_in_schema"), bare.maxIob)
        assertEquals(Input.Unavailable("profile.min_bolus_interval.not_in_schema"), bare.minBolusIntervalMin)
    }

    @Test
    fun anUnknownIobBlocksBeforeTheCeilingIsRead() {
        val result = CandidateEngine.calculate(request(profile = Input.Provided(profile(maxIob = "6")), iob = null))
        assertEquals(listOf("iob.unknown"), causes(result.step(CandidateStep.IOB)))
        assertEquals(listOf("depends_on.iob"), causes(result.step(CandidateStep.IOB_CEILING)))
    }

    @Test
    fun theStackingCheckOnlyWarnsAndSaysWhenItCouldNotBeMade() {
        fun warnings(interval: String?, last: Input<LastBolus>): Pair<Set<String>, Double> {
            val snapshot = if (interval == null) {
                profile().copy(minBolusIntervalMin = Input.Unavailable("profile.min_bolus_interval.not_configured"))
            } else profile(minBolusInterval = interval)
            val result = CandidateEngine.calculate(request(profile = Input.Provided(snapshot), lastBolus = last))
            return result.warnings.toSet().intersect(stacking) to units(result.total)
        }
        val unknown: Input<LastBolus> = Input.Unavailable("last_bolus.history_unreadable")
        val cases = listOf(
            warnings("120", minutesAgo(30)) to setOf(Warnings.STACKING_BELOW_MIN_INTERVAL),
            warnings("120", minutesAgo(120)) to emptySet(),
            warnings("120", minutesAgo(500)) to emptySet(),
            // Legacy says nothing here; Next says the check could not be made.
            warnings("120", unknown) to setOf(Warnings.STACKING_LAST_BOLUS_UNKNOWN),
            // No dose in the last 200 minutes proves the interval is respected; in the last 60 it does not.
            warnings("120", Input.Provided(LastBolus.NoneInLast(200))) to emptySet(),
            warnings("120", Input.Provided(LastBolus.NoneInLast(120))) to emptySet(),
            warnings("120", Input.Provided(LastBolus.NoneInLast(60))) to setOf(Warnings.STACKING_LAST_BOLUS_UNKNOWN),
            // Declared off: the last bolus is not read at all.
            warnings("0", minutesAgo(1)) to emptySet(),
            warnings("0", unknown) to emptySet(),
            warnings(null, minutesAgo(1)) to setOf(Warnings.STACKING_INTERVAL_UNKNOWN),
        )
        for ((actual, expected) in cases) {
            assertEquals(expected, actual.first)
            // Never a change of dose, whatever the check says.
            assertEquals(8.0, actual.second)
        }
        assertFailsWith<IllegalArgumentException> { LastBolus.MinutesAgo(-1) }
        assertFailsWith<IllegalArgumentException> { LastBolus.NoneInLast(-1) }
    }

    @Test
    fun theFingerprintCoversTheCeilingTheIntervalAndTheLastBolus() {
        fun print(snapshot: ProfileSnapshot = profile(), last: Input<LastBolus> = Input.Unavailable("last_bolus.unknown")) =
            CandidateEngine.calculate(request(profile = Input.Provided(snapshot), lastBolus = last)).inputFingerprintSha256
        val all = listOf(print(), print(profile(maxIob = "6")), print(profile(maxIob = "6.5")),
            print(profile().copy(maxIob = Input.Unavailable("profile.max_iob.not_configured"))),
            print(profile(minBolusInterval = "120")), print(last = minutesAgo(30)), print(last = minutesAgo(31)),
            print(last = Input.Provided(LastBolus.NoneInLast(30))), print(last = Input.Unavailable("last_bolus.history_unreadable")))
        assertEquals(all.size, all.toSet().size)
        assertNotEquals(print(), print(profile(maxIob = "6")))
    }
}
