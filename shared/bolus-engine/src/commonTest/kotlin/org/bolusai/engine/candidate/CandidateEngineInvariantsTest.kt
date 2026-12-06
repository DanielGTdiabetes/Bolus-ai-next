package org.bolusai.engine.candidate

import kotlin.math.abs
import kotlin.math.round
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Safety invariants of the candidate calculation over many seeded requests (safety audit of 2026-12-06). They are not
 * Legacy vectors and expect no particular dose: they state what no request may ever produce, whatever the rules give.
 * The generator is seeded, so a failure names a request that reproduces.
 */
class CandidateEngineInvariantsTest {
    private val fingerprint = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    private val eps = 1e-9

    private fun q(value: Double, decimals: Int = 1): Quantity {
        val scaled = round(value * 1000.0).toLong().coerceAtLeast(0)
        val step = when (decimals) { 0 -> 1000L; 1 -> 100L; 2 -> 10L; else -> 1L }
        val kept = scaled / step * step
        val whole = kept / 1000
        val fraction = (kept % 1000).toString().padStart(3, '0').trimEnd('0')
        return Quantity(if (fraction.isEmpty()) "$whole" else "$whole.$fraction")
    }

    private data class Case(
        val carbs: Double, val glucose: Double?, val iob: Double, val carbRatio: Double, val sensitivity: Double,
        val target: Double, val roundStep: Double, val maxBolus: Double, val maxCorrection: Double, val maxIob: Double,
        val fiber: Double, val fat: Double, val protein: Double, val fiberFactor: Double, val fiberThreshold: Double,
        val warsawSimple: Double, val warsawDual: Double, val warsawTrigger: Double, val strategy: WarsawStrategy,
        val exercise: ExercisePlan, val dual: Boolean, val autosens: Double?, val modes: TemporaryModes,
    )

    private fun Random.pick(vararg values: Double): Double = values[nextInt(values.size)]

    private fun Random.case(withModes: Boolean): Case {
        val at = AT
        val sick = if (withModes && nextInt(3) == 0) SickDayMode.On(
            startedAtEpochMs = at - nextLong(0, 48L * 3_600_000L),
            ketones = when (nextInt(4)) {
                0 -> Input.Unavailable(TemporaryModeCodes.KETONES_NOT_MEASURED)
                1 -> Input.Provided(KetoneReading(KetoneMeasure.Urine(UrineKetoneLevel.entries[nextInt(5)]),
                    at - nextLong(0, 4L * 3_600_000L)))
                else -> Input.Provided(KetoneReading(KetoneMeasure.Blood(q(nextDouble(0.0, 6.0))),
                    at - nextLong(0, 4L * 3_600_000L)))
            },
            tdd = if (nextInt(6) == 0) Input.Unavailable(TemporaryModeCodes.TDD_NO_HISTORY)
                else Input.Provided(SickDayTdd(nextDouble(10.0, 90.0), SickDayTdd.USUAL, 0)),
            lastSupplement = when (nextInt(4)) {
                0 -> Input.Unavailable("sick.last_supplement.unknown")
                1 -> Input.Provided(LastSupplement.MinutesAgo(nextInt(0, 400)))
                else -> Input.Provided(LastSupplement.NoneInLast(nextInt(0, 3000)))
            },
        ) else SickDayMode.Off
        val alcohol = if (withModes && nextInt(4) == 0) AlcoholMode.On(at - nextLong(0, 20L * 3_600_000L)) else AlcoholMode.Off
        return Case(
            carbs = if (nextInt(5) == 0) 0.0 else nextDouble(0.0, 180.0),
            glucose = if (nextInt(8) == 0) null else nextDouble(30.0, 450.0),
            iob = if (nextInt(3) == 0) 0.0 else nextDouble(0.0, 12.0),
            carbRatio = nextDouble(3.0, 25.0), sensitivity = nextDouble(10.0, 120.0), target = nextDouble(80.0, 140.0),
            roundStep = pick(0.05, 0.1, 0.5, 1.0), maxBolus = nextDouble(1.0, 25.0), maxCorrection = nextDouble(0.0, 8.0),
            maxIob = if (nextInt(2) == 0) 0.0 else nextDouble(1.0, 20.0),
            fiber = if (nextInt(2) == 0) 0.0 else nextDouble(0.0, 40.0),
            fat = if (nextInt(2) == 0) 0.0 else nextDouble(0.0, 80.0),
            protein = if (nextInt(2) == 0) 0.0 else nextDouble(0.0, 80.0),
            fiberFactor = pick(0.0, 0.5, 1.0), fiberThreshold = pick(0.0, 5.0, 10.0),
            warsawSimple = pick(0.0, 0.1, 0.5), warsawDual = pick(0.0, 0.2, 1.0), warsawTrigger = pick(100.0, 300.0, 600.0),
            strategy = if (nextBoolean()) WarsawStrategy.AUTO else WarsawStrategy.NORMAL,
            exercise = if (nextInt(3) == 0) ExercisePlan.Planned(nextInt(0, 240), ExerciseIntensity.entries[nextInt(3)])
                else ExercisePlan.NotPlanned,
            dual = nextBoolean(),
            autosens = if (nextInt(3) == 0) nextDouble(0.7, 1.2) else null,
            modes = TemporaryModes(sick, alcohol),
        )
    }

    private fun Case.request(): CandidateRequest = CandidateRequest(
        calculationAtEpochMs = AT,
        localMinuteOfDay = Input.Provided(600),
        profile = Input.Provided(ProfileSnapshot(
            version = 3, fingerprintSha256 = fingerprint, dataConfirmed = true,
            glucoseUnit = Input.Provided(GlucoseUnitCode.MG_DL), timeZoneId = Input.Provided("Europe/Madrid"),
            carbRatio = listOf(SegmentValue(0, 1440, Input.Provided(q(carbRatio)))),
            sensitivity = listOf(SegmentValue(0, 1440, Input.Provided(q(sensitivity, 0)))),
            target = listOf(SegmentValue(0, 1440, Input.Provided(q(target, 0)))),
            roundStep = Input.Provided(q(roundStep, 2)), maxBolus = Input.Provided(q(maxBolus)),
            maxCorrection = Input.Provided(q(maxCorrection)),
            nutritionRules = NutritionRules(Input.Provided(q(fiberFactor)), Input.Provided(q(fiberThreshold)),
                Input.Provided(q(warsawSimple)), Input.Provided(q(warsawDual)), Input.Provided(q(warsawTrigger, 0))),
            maxIob = Input.Provided(q(maxIob)), minBolusIntervalMin = Input.Provided(Quantity("0")),
        )),
        carbs = Input.Provided(CarbsValue(q(carbs), CarbsOrigin.MANUAL_ENTRY)),
        glucose = glucose?.let { Input.Provided(GlucoseValue(q(it, 0), GlucoseUnitCode.MG_DL, GlucoseOrigin.MANUAL_ENTRY,
            AT - 60_000L, measurementTimeVerified = false, sourceReference = "manual_entry")) }
            ?: Input.Unavailable("glucose.manual.missing"),
        iob = Input.Provided(IobValue(q(iob, 2))),
        nutrition = MealNutrition(Input.Provided(q(fiber)), Input.Provided(q(fat)), Input.Provided(q(protein))),
        warsawStrategy = Input.Provided(strategy),
        exercise = Input.Provided(exercise),
        lastBolus = Input.Provided(LastBolus.NoneInLast(600)),
        dualDelivery = dual,
        sensitivityAdjustment = autosens?.let { SensitivityAdjustment.Applied(it, "test", "ref") } ?: SensitivityAdjustment.Off,
        modes = modes,
    )

    private fun total(result: CandidateResult): Double? = (result.total as? StepOutcome.Computed)?.units

    /**
     * How far two totals that should be ordered may cross. The upfront and the extended part are rounded apart and then
     * added (Legacy, ADR 0038), so with an extended part the same unrounded total can land one step apart; without one
     * the order is exact.
     */
    private fun slack(case: Case, vararg results: CandidateResult): Double =
        if (results.any { ((it.step(CandidateStep.EXTENDED) as? StepOutcome.Computed)?.units ?: 0.0) > 0.0 }) case.roundStep + eps
        else eps

    @Test
    fun noRequestEverGivesANegativeUnboundedOrLowGlucoseDose() {
        val random = Random(20261206)
        var computed = 0
        repeat(CASES) { index ->
            val case = random.case(withModes = index % 2 == 0)
            val request = case.request()
            val result = CandidateEngine.calculate(request)
            assertEquals(false, result.usableForTreatment)
            val total = total(result) ?: return@repeat
            computed++
            val maxBolus = request.profileValue { it.maxBolus }
            assertTrue(total.isFinite() && total >= 0.0, "negative or non-finite total $total for $case")
            assertTrue(total <= maxBolus + eps, "total $total above the maximum bolus $maxBolus for $case")
            val glucose = (request.glucose as? Input.Provided)?.value?.value?.value
            if (glucose != null && glucose < CandidateRuleSet.LEGACY_HYPO_STOP_MG_DL) {
                assertEquals(0.0, total, "a dose with glucose $glucose for $case")
            }
            // Every intermediate step is a finite number too: nothing unbounded hides behind the final limit.
            result.steps.forEach { step ->
                (step.outcome as? StepOutcome.Computed)?.let { assertTrue(it.units.isFinite(), "${step.step} for $case") }
            }
            val delivery = result.delivery as DeliveryOutcome.Split
            assertTrue(delivery.upfrontUnits >= -eps && delivery.laterUnits >= -eps, "negative delivery part for $case")
            // ADR 0082: what is given now and what is given later are always the whole total, never less.
            assertTrue(abs(delivery.upfrontUnits + delivery.laterUnits - total) < 1e-6,
                "delivery parts ${delivery.upfrontUnits} + ${delivery.laterUnits} are not the total $total for $case")
            if (!case.dual) assertEquals(0.0, delivery.laterUnits, "a later part without dual delivery for $case")
            // ADR 0085: the dose is always a whole number of steps, also when the maximum bolus cut it.
            val steps = total / case.roundStep
            assertTrue(abs(steps - round(steps)) < 1e-6, "total $total is not a multiple of ${case.roundStep} for $case")
        }
        assertTrue(computed > CASES / 2, "too few computed results to mean anything: $computed")
    }

    /**
     * ADR 0085: with a maximum bolus that is not a multiple of the step and cuts the dose, the total is still a whole
     * number of steps, is never above the maximum and is the largest such number; the parts still add up to it.
     */
    @Test
    fun aTotalCutByAMaximumOffTheStepIsStillOnTheStep() {
        val random = Random(85)
        var cut = 0
        repeat(CASES) { index ->
            val base = random.case(withModes = index % 2 == 0)
            val step = random.pick(0.05, 0.1, 0.5, 1.0)
            // A maximum with a remainder of a tenth that 0.5 and 1 never divide, often below the dose so that it cuts.
            val case = base.copy(roundStep = step, maxBolus = random.nextInt(1, 12) + random.pick(0.1, 0.2, 0.3, 0.4, 0.7))
            val request = case.request()
            val result = CandidateEngine.calculate(request)
            val total = total(result) ?: return@repeat
            val maxBolus = request.profileValue { it.maxBolus }
            val steps = total / step
            assertTrue(abs(steps - round(steps)) < 1e-6, "total $total is not a multiple of $step for $case")
            assertTrue(total <= maxBolus + eps, "total $total above the maximum bolus $maxBolus for $case")
            val delivery = result.delivery as DeliveryOutcome.Split
            assertTrue(abs(delivery.upfrontUnits + delivery.laterUnits - total) < 1e-6,
                "delivery parts ${delivery.upfrontUnits} + ${delivery.laterUnits} are not the total $total for $case")
            if (Warnings.MAX_BOLUS_LIMITED in result.warnings && total > 0.0) {
                cut++
                // The largest multiple: one more step would exceed the maximum.
                assertTrue(total + step > maxBolus + eps, "total $total is not the largest step under $maxBolus for $case")
            }
        }
        assertTrue(cut > CASES / 10, "too few totals cut by the maximum to mean anything: $cut")
    }

    @Test
    fun moreInsulinOnBoardNeverGivesALargerDose() {
        val random = Random(77)
        repeat(CASES) { index ->
            val case = random.case(withModes = index % 2 == 0)
            val more = case.copy(iob = case.iob + random.nextDouble(0.1, 6.0))
            val first = CandidateEngine.calculate(case.request())
            val second = CandidateEngine.calculate(more.request())
            val base = total(first) ?: return@repeat
            val withMore = total(second) ?: return@repeat
            assertTrue(withMore <= base + slack(case, first, second), "IOB ${more.iob} gave $withMore, above $base with IOB ${case.iob}, for $case")
        }
    }

    @Test
    fun aLowerGlucoseNeverGivesALargerDoseWithoutTemporaryModes() {
        val random = Random(4242)
        repeat(CASES) {
            val case = random.case(withModes = false)
            val glucose = case.glucose ?: return@repeat
            val lower = case.copy(glucose = (glucose - random.nextDouble(1.0, 120.0)).coerceAtLeast(20.0))
            val first = CandidateEngine.calculate(case.request())
            val second = CandidateEngine.calculate(lower.request())
            val base = total(first) ?: return@repeat
            val withLower = total(second) ?: return@repeat
            assertTrue(withLower <= base + slack(case, first, second),
                "glucose ${lower.glucose} gave $withLower, above $base with glucose $glucose, for $case")
        }
    }

    @Test
    fun exerciseAndALowerCeilingNeverGiveALargerDose() {
        val random = Random(991)
        repeat(CASES) {
            val case = random.case(withModes = false).copy(exercise = ExercisePlan.NotPlanned)
            val first = CandidateEngine.calculate(case.request())
            val base = total(first) ?: return@repeat
            val exercised = case.copy(exercise = ExercisePlan.Planned(random.nextInt(1, 240),
                ExerciseIntensity.entries[random.nextInt(3)]))
            val withExercise = total(CandidateEngine.calculate(exercised.request())) ?: return@repeat
            // Rounding is to the nearest step, so a reduced dose can round to the same step, never to a higher one.
            assertTrue(withExercise <= base + slack(case, first), "exercise gave $withExercise, above $base, for $case")
            val capped = case.copy(maxIob = random.nextDouble(1.0, 6.0))
            val withCeiling = total(CandidateEngine.calculate(capped.request())) ?: return@repeat
            if (case.maxIob == 0.0) assertTrue(withCeiling <= base + slack(case, first), "an IOB ceiling gave $withCeiling, above $base, for $case")
        }
    }

    private fun CandidateRequest.profileValue(select: (ProfileSnapshot) -> Input<Quantity>): Double =
        (select((profile as Input.Provided).value) as Input.Provided).value.value

    private companion object {
        const val AT = 1_800_000_000_000L
        const val CASES = 20_000
    }
}
