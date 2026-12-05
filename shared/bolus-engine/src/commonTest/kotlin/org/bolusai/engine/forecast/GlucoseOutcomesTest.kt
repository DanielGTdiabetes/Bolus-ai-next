package org.bolusai.engine.forecast

import org.bolusai.engine.candidate.Input
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val T0 = 1791799200000L
private const val MIN = 60_000L
private const val HOUR = 60 * MIN
private const val STEP = 5 * MIN
private val NO_LOWS = BenchLows(0, 0, 0, 0)

/** Synthetic records only (ADR 0057): every expected figure follows from the series written in the test. */
class GlucoseOutcomesTest {
    /** [count] readings every five minutes from [T0]; the value of reading `i` is [value]. */
    private fun series(count: Int, value: (Int) -> Int = { 100 + it }) = List(count) { GlucoseSample(T0 + it * STEP, value(it)) }

    private fun log(vararg eventsAt: Long, from: Long = T0 - 3 * HOUR): Input<EventLog> = Input.Provided(EventLog(from, eventsAt.toList()))

    private fun records(samples: List<GlucoseSample>, doses: Input<EventLog> = log(), meals: Input<EventLog> = log(),
                        now: Long = samples.maxOf { it.atEpochMs }) = OutcomeRecords(now, Input.Provided(samples), doses, meals)

    private fun rows(bench: ForecastBench) = (bench.outcome as BenchOutcome.Measured).rows

    private fun computed(records: OutcomeRecords, seed: SeedInput = SeedInput.None) =
        GlucoseOutcomes.collect(records, seed) as OutcomeStatistics.Computed

    private fun seed(context: OutcomeContext, deltas: List<Int>, horizons: List<Int> = GlucoseOutcomeRules.BAND_HORIZONS_MINUTES,
                     from: Long = T0 - 30 * 24 * HOUR, to: Long = T0 - HOUR) = OutcomeSeed("bolus_ai", "e48c4ab8", from, to,
        horizons.flatMap { h -> deltas.groupingBy { it }.eachCount().map { (delta, n) -> SeedBucket(context, h, delta, n) } })

    private fun request(now: Long, mgDl: Int? = 120, doses: Input<EventLog> = log(), meals: Input<EventLog> = log()) =
        BandRequest(now, mgDl?.let { Input.Provided(GlucoseSample(now - 2 * MIN, it)) } ?: Input.Unavailable("glucose.expired"),
            doses, meals)

    @Test fun percentilesAreLinearBetweenRanksOverTheKnownChanges() {
        // 1..21: ranks 2, 10 and 18 fall on whole positions. 1..20: positions 1.9, 9.5 and 17.1.
        val odd = computed(records(series(1)), SeedInput.Loaded(seed(OutcomeContext.QUIET, (1..21).toList())))
        assertEquals(OutcomePercentiles.Known(3.0, 11.0, 19.0), odd.of(OutcomeContext.QUIET, 60).percentiles)
        val even = computed(records(series(1)), SeedInput.Loaded(seed(OutcomeContext.QUIET, (1..20).toList())))
        val p = even.of(OutcomeContext.QUIET, 120).percentiles as OutcomePercentiles.Known
        assertEquals(2.9, p.low, 1e-9)
        assertEquals(10.5, p.median, 1e-9)
        assertEquals(18.1, p.high, 1e-9)
        assertFalse(odd.usableForTreatment)
        assertEquals(GlucoseOutcomeRules.ID, odd.ruleSetId)
    }

    @Test fun nineteenCasesGiveNoPercentileAndTwentyDo() {
        val below = computed(records(series(1)), SeedInput.Loaded(seed(OutcomeContext.QUIET, List(19) { 4 })))
        assertEquals(OutcomePercentiles.TooFew(1), below.of(OutcomeContext.QUIET, 30).percentiles)
        // A context without any case needs all twenty: never a band of zero.
        assertEquals(OutcomePercentiles.TooFew(20), below.of(OutcomeContext.JUST_AFTER_EVENT, 30).percentiles)
        val exact = computed(records(series(1)), SeedInput.Loaded(seed(OutcomeContext.QUIET, List(20) { 4 })))
        assertEquals(OutcomePercentiles.Known(4.0, 4.0, 4.0), exact.of(OutcomeContext.QUIET, 30).percentiles)
    }

    @Test fun ownCasesAreTheStoredReadingAHorizonLaterMinusTheAnchor() {
        // Glucose rises 1 mg/dL every five minutes: the change is 6, 12, 18 and 24 at the four horizons.
        val stats = computed(records(series(44)))
        listOf(30 to 6.0, 60 to 12.0, 90 to 18.0, 120 to 24.0).forEach { (horizon, change) ->
            val d = stats.of(OutcomeContext.QUIET, horizon)
            assertEquals(44 - horizon / 5, d.ownCases, "cases at $horizon")
            assertEquals(0, d.seededCases)
            assertEquals(OutcomePercentiles.Known(change, change, change), d.percentiles)
            assertEquals(OutcomePeriod(T0, T0 + (44 - horizon / 5 - 1) * STEP), d.ownPeriod)
        }
        // The last anchors have no reading a horizon later: counted as missing, not filled.
        assertEquals(6 + 12 + 18 + 24, stats.exclusions.outcomesMissing)
    }

    @Test fun theContextOfEachAnchorComesFromTheLoggedEventsBeforeIt() {
        // A dose at minute 50: minutes 50..65 are just after it, up to minute 230 it is within 3 h, then quiet again.
        val stats = computed(records(series(80), doses = log(T0 + 50 * MIN)))
        assertEquals(4, stats.of(OutcomeContext.JUST_AFTER_EVENT, 30).ownCases)
        assertEquals((230 - 65) / 5, stats.of(OutcomeContext.EVENT_WITHIN_3H, 30).ownCases)
        // Quiet: minutes 0..45 (10 anchors) and 235..365 (27 anchors with a reading 30 min later).
        assertEquals(10 + 27, stats.of(OutcomeContext.QUIET, 30).ownCases)
        // A meal counts as an event exactly as a dose does.
        val meal = computed(records(series(80), meals = log(T0 + 50 * MIN)))
        assertEquals(stats.distributions, meal.distributions)
    }

    @Test fun anUnknownStretchOfALogIsNeverReadAsNoEvents() {
        // Both logs started at T0: nothing before is known, so no anchor before minute 180 can be called quiet.
        val late = computed(records(series(44), doses = log(from = T0), meals = log(from = T0)))
        assertEquals(36, late.exclusions.anchorsWithoutContext)
        assertEquals(44 - 36 - 6, late.of(OutcomeContext.QUIET, 30).ownCases)
        // An event seen in the last 15 minutes settles the context even when the other log is unreadable.
        val unreadable = computed(records(series(44), doses = log(T0 + 50 * MIN), meals = Input.Unavailable("cob.history.unreadable")))
        assertEquals(4, unreadable.of(OutcomeContext.JUST_AFTER_EVENT, 30).ownCases)
        assertEquals(0, unreadable.of(OutcomeContext.EVENT_WITHIN_3H, 30).ownCases)
        assertEquals(0, unreadable.of(OutcomeContext.QUIET, 30).ownCases)
        assertEquals(40, unreadable.exclusions.anchorsWithoutContext)
    }

    @Test fun gapsDuplicatesAndFutureReadingsAreLeftOutAndCounted() {
        val base = series(44)
        // Reading 20 is missing: the anchors that would land on it lose that horizon; reading 20 is no anchor either.
        val gap = computed(records(base.filterIndexed { i, _ -> i != 20 }))
        assertEquals(38 - 2, gap.of(OutcomeContext.QUIET, 30).ownCases)
        // Two readings at one instant: neither is used.
        val twice = computed(records(base + GlucoseSample(T0 + 20 * STEP, 300)))
        assertEquals(2, twice.exclusions.duplicateSamples)
        assertEquals(gap.distributions, twice.distributions)
        // A reading measured after the calculation instant is not history.
        val future = computed(records(base + GlucoseSample(T0 + 60 * STEP, 90), now = T0 + 43 * STEP))
        assertEquals(1, future.exclusions.futureSamples)
        assertEquals(computed(records(base)).distributions, future.distributions)
        // A reading 3 minutes off the horizon is outside the tolerance: no case, no interpolation.
        val off = computed(records(listOf(GlucoseSample(T0, 100), GlucoseSample(T0 + 33 * MIN, 140))))
        assertEquals(0, off.of(OutcomeContext.QUIET, 30).ownCases)
        val near = computed(records(listOf(GlucoseSample(T0, 100), GlucoseSample(T0 + 32 * MIN, 140))))
        assertEquals(1, near.of(OutcomeContext.QUIET, 30).ownCases)
    }

    @Test fun seededAndOwnCasesAreCountedApartAndNoMomentCountsTwice() {
        // The seed covers up to reading 9: those anchors are not counted again.
        val seeded = seed(OutcomeContext.QUIET, List(30) { -10 }, to = T0 + 9 * STEP)
        val stats = computed(records(series(44)), SeedInput.Loaded(seeded))
        val d = stats.of(OutcomeContext.QUIET, 30)
        assertEquals(38 - 10, d.ownCases)
        assertEquals(30, d.seededCases)
        assertEquals(10, stats.exclusions.anchorsInsideSeedPeriod)
        assertEquals(OutcomePeriod(T0 + 10 * STEP, T0 + 37 * STEP), d.ownPeriod)
        assertEquals(seeded, stats.seed)
        // 30 cases of -10 and 28 of +6, 58 in all: position 5.7 is -10, 28.5 is -10 and 51.3 is +6.
        assertEquals(OutcomePercentiles.Known(-10.0, -10.0, 6.0), d.percentiles)
    }

    @Test fun anUnreadableSeedBlocksInsteadOfCountingWithoutIt() {
        val blocked = GlucoseOutcomes.collect(records(series(44)), SeedInput.Unavailable("forecast_seed.read_failed"))
        assertEquals(OutcomeStatistics.Blocked(listOf("forecast_seed.read_failed")), blocked)
        val band = GlucoseOutcomes.band(blocked, request(T0 + 43 * STEP))
        assertEquals(BandOutcome.Blocked(listOf("forecast_seed.read_failed")), band.outcome)
        assertNull(band.statisticsFingerprintSha256)
    }

    @Test fun theBandStartsAtTheCurrentGlucoseAndOpensToThePercentiles() {
        val stats = computed(records(series(1)), SeedInput.Loaded(seed(OutcomeContext.QUIET, (1..21).toList())))
        val now = T0 + 10 * MIN
        val band = GlucoseOutcomes.band(stats, request(now))
        val drawn = band.outcome as BandOutcome.Drawn
        assertEquals(OutcomeContext.QUIET, drawn.context)
        assertEquals(GlucoseSample(now, 120), drawn.start)
        assertEquals(listOf(30, 60, 90, 120).map { BandPoint(it, now + it * MIN, 123.0, 131.0, 139.0) }, drawn.points)
        assertEquals(0, drawn.ownCases)
        assertEquals(21, drawn.seededCases)
        assertNull(drawn.ownPeriod)
        assertFalse(drawn.outOfScale)
        assertFalse(band.usableForTreatment)
        assertEquals(stats.inputFingerprintSha256, band.statisticsFingerprintSha256)
        assertEquals("bolus_ai", band.seed?.origin)
    }

    @Test fun theBandUsesTheContextOfNow() {
        val stats = computed(records(series(1)), SeedInput.Loaded(OutcomeSeed("bolus_ai", "e48c4ab8", T0 - 10 * HOUR, T0 - HOUR,
            seed(OutcomeContext.QUIET, List(20) { 1 }).buckets + seed(OutcomeContext.JUST_AFTER_EVENT, List(20) { 30 }).buckets +
                seed(OutcomeContext.EVENT_WITHIN_3H, List(20) { -20 }).buckets)))
        val now = T0 + 4 * HOUR
        fun median(doses: Input<EventLog>) =
            (GlucoseOutcomes.band(stats, request(now, doses = doses)).outcome as BandOutcome.Drawn).points.first().medianMgDl
        assertEquals(121.0, median(log()))
        assertEquals(150.0, median(log(now - 15 * MIN)))
        assertEquals(100.0, median(log(now - 15 * MIN - 1)))
        assertEquals(100.0, median(log(now - 3 * HOUR)))
        assertEquals(121.0, median(log(now - 3 * HOUR - 1)))
    }

    @Test fun oneCaseShortOfTwentyAtAnyHorizonLeavesNoBandAndSaysHowManyAreMissing() {
        // 43 readings: 19 anchors reach +120 min, 37 reach +30.
        val short = computed(records(series(43)))
        val now = T0 + 42 * STEP
        assertEquals(BandOutcome.TooFewCases(OutcomeContext.QUIET, 19, 0, 1), GlucoseOutcomes.band(short, request(now)).outcome)
        val enough = computed(records(series(44)))
        val drawn = GlucoseOutcomes.band(enough, request(now + STEP)).outcome as BandOutcome.Drawn
        assertEquals(20, drawn.ownCases)
        assertEquals(144.0, drawn.points.last().highMgDl)
        assertEquals(OutcomePeriod(T0, T0 + 37 * STEP), drawn.ownPeriod)
    }

    @Test fun aBandOutsideTheScaleIsMarkedAndNotFlattened() {
        val stats = computed(records(series(1)), SeedInput.Loaded(seed(OutcomeContext.QUIET, (1..21).map { it * 5 - 60 })))
        val high = GlucoseOutcomes.band(stats, request(T0 + 10 * MIN, mgDl = 380)).outcome as BandOutcome.Drawn
        assertTrue(high.outOfScale)
        assertEquals(380 + 35.0, high.points.first().highMgDl)
        val low = GlucoseOutcomes.band(stats, request(T0 + 10 * MIN, mgDl = 70)).outcome as BandOutcome.Drawn
        assertTrue(low.outOfScale)
        assertEquals(70 - 45.0, low.points.first().lowMgDl)
        // 40 and 400 themselves are inside the scale.
        val edge = computed(records(series(1)), SeedInput.Loaded(seed(OutcomeContext.QUIET, List(20) { 0 })))
        assertFalse((GlucoseOutcomes.band(edge, request(T0, mgDl = 400)).outcome as BandOutcome.Drawn).outOfScale)
        assertFalse((GlucoseOutcomes.band(edge, request(T0, mgDl = 40)).outcome as BandOutcome.Drawn).outOfScale)
    }

    @Test fun withoutCurrentGlucoseOrContextThereIsNoBandAndTheCauseIsTheRealOne() {
        val stats = computed(records(series(1)), SeedInput.Loaded(seed(OutcomeContext.QUIET, List(20) { 0 })))
        val now = T0 + 10 * MIN
        assertEquals(BandOutcome.Blocked(listOf("glucose.expired")), GlucoseOutcomes.band(stats, request(now, mgDl = null)).outcome)
        val ahead = BandRequest(now, Input.Provided(GlucoseSample(now + 1, 120)), log(), log())
        assertEquals(BandOutcome.Blocked(listOf(GlucoseOutcomeCauses.CURRENT_AFTER_NOW)), GlucoseOutcomes.band(stats, ahead).outcome)
        assertEquals(BandOutcome.Blocked(listOf("iob.history.unreadable")),
            GlucoseOutcomes.band(stats, request(now, doses = Input.Unavailable("iob.history.unreadable"))).outcome)
        assertEquals(BandOutcome.Blocked(listOf(GlucoseOutcomeCauses.CONTEXT_HISTORY_SHORT)),
            GlucoseOutcomes.band(stats, request(now, meals = log(from = now - HOUR))).outcome)
    }

    @Test fun theBenchMeasuresACandidateAgainstWhatHappenedNextToStaysAsItIs() {
        // Rising 1 mg/dL every five minutes; the candidate always says «6 more».
        val plusSix = ForecastCandidate("plus_six") { anchor, _ -> anchor.sample.mgDl + 6.0 }
        val bench = GlucoseOutcomes.bench(records(series(44), doses = log(T0 + 50 * MIN)), plusSix)
        assertEquals("plus_six", bench.candidateId)
        assertFalse(bench.usableForTreatment)
        assertEquals(12, rows(bench).size)
        fun row(horizon: Int, context: OutcomeContext? = null) = rows(bench).first { it.horizonMinutes == horizon && it.context == context }
        assertEquals(BenchRow(null, 30, 38, 0, BenchErrors(0.0, 6.0, 0.0, NO_LOWS)), row(30))
        assertEquals(BenchRow(null, 60, 32, 0, BenchErrors(6.0, 12.0, -6.0, NO_LOWS)), row(60))
        assertEquals(BenchRow(null, 120, 20, 0, BenchErrors(18.0, 24.0, -18.0, NO_LOWS)), row(120))
        assertEquals(4, row(30, OutcomeContext.JUST_AFTER_EVENT).cases)
        assertEquals(10, row(30, OutcomeContext.QUIET).cases)
        assertEquals(24, row(30, OutcomeContext.EVENT_WITHIN_3H).cases)
        assertEquals(OutcomePeriod(T0, T0 + 37 * STEP), (bench.outcome as BenchOutcome.Measured).period)
    }

    @Test fun theBenchCountsTheLowsACandidateAnnouncedAndTheOnesThatHappened() {
        // Readings alternate 60 and 80; thirty minutes later the value is the same one. The cut is «below 70».
        val data = records(series(44) { if (it % 2 == 0) 60 else 80 })
        fun lows(candidate: ForecastCandidate) =
            rows(GlucoseOutcomes.bench(data, candidate)).first { it.horizonMinutes == 30 && it.context == null }.errors!!.lows
        assertEquals(BenchLows(38, 19, 19, 0), lows(ForecastCandidate("always_low") { _, _ -> 69.9 }))
        assertEquals(BenchLows(0, 0, 19, 19), lows(ForecastCandidate("never_low") { _, _ -> 70.0 }))
        assertEquals(BenchLows(19, 0, 19, 0), lows(GlucoseOutcomes.PERSISTENCE))
        assertEquals(70, GlucoseOutcomeRules.BENCH_LOW_BELOW_MG_DL)
    }

    @Test fun theBenchAsksTheCandidateOncePerCase() {
        var asked = 0
        val counting = ForecastCandidate("counting") { anchor, _ -> asked++; anchor.sample.mgDl.toDouble() }
        val bench = GlucoseOutcomes.bench(records(series(44)), counting)
        assertEquals(rows(bench).filter { it.context == null }.sumOf { it.cases }, asked)
    }

    @Test fun unreadableReadingsBlockTheStatisticsAndTheBench() {
        val unread = OutcomeRecords(T0, Input.Unavailable("glucose_history.unreadable"), log(), log())
        assertEquals(OutcomeStatistics.Blocked(listOf("glucose_history.unreadable")), GlucoseOutcomes.collect(unread, SeedInput.None))
        assertEquals(BenchOutcome.Blocked(listOf("glucose_history.unreadable")),
            GlucoseOutcomes.bench(unread, GlucoseOutcomes.PERSISTENCE).outcome)
    }

    @Test fun aRowWithoutPredictedCasesHasNoErrorNeverZero() {
        val onlyShort = ForecastCandidate("only_30") { anchor, horizon -> if (horizon == 30) anchor.sample.mgDl.toDouble() else null }
        val bench = GlucoseOutcomes.bench(records(series(44)), onlyShort)
        val long = rows(bench).first { it.horizonMinutes == 120 && it.context == null }
        assertEquals(BenchRow(null, 120, 0, 20, null), long)
        assertNull(rows(bench).first { it.horizonMinutes == 30 && it.context == OutcomeContext.JUST_AFTER_EVENT }.errors)
        // Persistence measured against itself has the same error on both sides.
        val same = rows(GlucoseOutcomes.bench(records(series(44)), GlucoseOutcomes.PERSISTENCE)).first { it.horizonMinutes == 60 && it.context == null }
        assertEquals(BenchErrors(12.0, 12.0, -12.0, NO_LOWS), same.errors)
    }

    @Test fun theMedianOfTheBandIsACandidateOnlyWhereTheBandHasEnoughCases() {
        val data = records(series(44))
        val median = GlucoseOutcomes.bandMedian(computed(data))
        val bench = GlucoseOutcomes.bench(data, median)
        assertEquals(BenchErrors(0.0, 24.0, 0.0, NO_LOWS), rows(bench).first { it.horizonMinutes == 120 && it.context == null }.errors)
        val few = GlucoseOutcomes.bench(records(series(30)), GlucoseOutcomes.bandMedian(computed(records(series(30)))))
        // 30 readings: 6 anchors reach +120 min, fewer than twenty, so the candidate states nothing there.
        assertEquals(BenchRow(null, 120, 0, 6, null), rows(few).first { it.horizonMinutes == 120 && it.context == null })
    }

    @Test fun theSameInputsGiveTheSameResultAndFingerprint() {
        val a = computed(records(series(44).shuffledDeterministically()), SeedInput.Loaded(seed(OutcomeContext.QUIET, listOf(1, 2))))
        val b = computed(records(series(44)), SeedInput.Loaded(seed(OutcomeContext.QUIET, listOf(1, 2))))
        assertEquals(a, b)
        assertNotEquals(a.inputFingerprintSha256, computed(records(series(44))).inputFingerprintSha256)
        assertNotEquals(a.inputFingerprintSha256,
            computed(records(series(44) { 101 + it }), SeedInput.Loaded(seed(OutcomeContext.QUIET, listOf(1, 2)))).inputFingerprintSha256)
    }

    @Test fun aMalformedSeedIsRejected() {
        assertFailsWith<IllegalArgumentException> { OutcomeSeed("bolus_ai", "x", 2, 1, emptyList()) }
        assertFailsWith<IllegalArgumentException> {
            OutcomeSeed("bolus_ai", "x", 1, 2, listOf(SeedBucket(OutcomeContext.QUIET, 45, 0, 1)))
        }
        assertFailsWith<IllegalArgumentException> {
            OutcomeSeed("bolus_ai", "x", 1, 2, listOf(SeedBucket(OutcomeContext.QUIET, 30, 0, 0)))
        }
        assertFailsWith<IllegalArgumentException> {
            OutcomeSeed("bolus_ai", "x", 1, 2, List(2) { SeedBucket(OutcomeContext.QUIET, 30, 5, 1) })
        }
        assertFailsWith<IllegalArgumentException> { OutcomeSeed(" ", "x", 1, 2, emptyList()) }
    }

    /** A fixed permutation: the order the readings arrive in must not matter. */
    private fun <T> List<T>.shuffledDeterministically(): List<T> = filterIndexed { i, _ -> i % 2 == 1 } + filterIndexed { i, _ -> i % 2 == 0 }
}
