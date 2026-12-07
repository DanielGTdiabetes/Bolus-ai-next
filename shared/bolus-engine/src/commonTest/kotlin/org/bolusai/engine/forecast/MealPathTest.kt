package org.bolusai.engine.forecast

import org.bolusai.engine.candidate.Input
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val T0 = 1791799200000L
private const val MIN = 60_000L
private const val HOUR = 60 * MIN
private const val DAY = 24 * HOUR
private const val STEP = 5 * MIN
private const val CENTRE = 120

/** The wave of `GlucoseTrendTest`: every horizon of the trend line has an exact answer on it. */
private val HALF = intArrayOf(120, 131, 139, 150, 158, 149, 163, 160, 148, 141, 128, 123)

/**
 * Synthetic readings, meals and seeds only (ADR 0093). Every expected figure is computed here by brute force over the
 * synthetic anchors themselves (mean residual of the fitted line, within-cell least-squares slope pooled over the
 * slots), never read back from the engine.
 */
class MealPathTest {
    private fun wave(i: Int): Int = (i % 24).let { if (it < 12) HALF[it] else 2 * CENTRE - HALF[it - 12] }

    private fun series(count: Int, value: (Int) -> Int = ::wave) = List(count) { GlucoseSample(T0 + it * STEP, value(it)) }

    private val atLunch: (Long) -> Input<Int> = { Input.Provided(13) }

    private fun noEvents(): Input<EventLog> = Input.Provided(EventLog(T0 - 3 * HOUR, emptyList()))

    private fun fitted(samples: List<GlucoseSample>) =
        GlucoseTrend.fit(OutcomeRecords(samples.last().atEpochMs, Input.Provided(samples), noEvents(), noEvents())) as TrendFit.Fitted

    private fun log(vararg meals: MealCarbs, from: Long = T0 - DAY): Input<MealCarbsLog> = Input.Provided(MealCarbsLog(from, meals.toList()))

    private fun records(samples: List<GlucoseSample>, meals: Input<MealCarbsLog>, now: Long = samples.maxOf { it.atEpochMs },
                        hour: (Long) -> Input<Int> = atLunch) = MealPathRecords(now, Input.Provided(samples), meals, hour)

    private fun computed(statistics: MealPathStatistics) = statistics as MealPathStatistics.Computed

    /** One synthetic anchor of a cell: the change at the horizon, the three terms and the grams of its meal. */
    private class A(val y: Double, val level: Double, val short: Double, val long: Double, val carbs: Double)

    private fun change(h: TrendHorizon, a: A) = h.intercept + h.level * a.level + h.shortChange * a.short + h.longChange * a.long

    private fun cell(slot: MealSlot, since: Int, horizon: Int, anchors: List<A>, meals: Int = anchors.size) = MealPathCell(
        slot, since, horizon, meals, anchors.size, anchors.sumOf { it.y }, anchors.sumOf { it.level }, anchors.sumOf { it.short },
        anchors.sumOf { it.long }, anchors.sumOf { it.carbs }, anchors.sumOf { it.carbs * it.carbs },
        anchors.sumOf { it.carbs * it.y }, anchors.sumOf { it.carbs * it.level }, anchors.sumOf { it.carbs * it.short },
        anchors.sumOf { it.carbs * it.long })

    /** 25 anchors whose change departs from [h] by [offset] plus [slope] per gram above their mean, plus [noise]. */
    private fun anchors(h: TrendHorizon, offset: Double, slope: Double, carbs: (Int) -> Double, noise: (Int) -> Double = { 0.0 }): List<A> {
        val grams = List(25, carbs)
        val mean = grams.average()
        return List(25) { k ->
            val bare = A(0.0, 90.0 + (k * 37) % 120, (k % 5) - 2.0, (k % 7) - 3.0, grams[k])
            A(change(h, bare) + offset + slope * (grams[k] - mean) + noise(k), bare.level, bare.short, bare.long, grams[k])
        }
    }

    private fun bruteOffset(h: TrendHorizon, cell: List<A>) = cell.map { it.y - change(h, it) }.average()

    private fun bruteSlope(h: TrendHorizon, cells: List<List<A>>): Double {
        var cross = 0.0
        var spread = 0.0
        cells.forEach { cell ->
            val c = cell.map { it.carbs }.average()
            val r = bruteOffset(h, cell)
            cell.forEach { cross += (it.carbs - c) * (it.y - change(h, it) - r); spread += (it.carbs - c) * (it.carbs - c) }
        }
        return cross / spread
    }

    private fun seed(cells: List<MealPathCell>, to: Long) = MealPathSeed("synthetic", "0123456789ab", to - DAY, to, cells)

    private val lunchCarbs: (Int) -> Double = { 20.0 + 2 * it }
    private val dinnerCarbs: (Int) -> Double = { 10.0 + (it * 3) % 17 }

    /** Lunch and dinner cells of one stretch at every horizon, against the lines of [fit]. */
    private fun stretch(fit: TrendFit.Fitted, since: Int, noise: Boolean = false): Map<Pair<MealSlot, Int>, List<A>> = buildMap {
        fit.horizons.forEachIndexed { index, h ->
            put(MealSlot.LUNCH to h.horizonMinutes, anchors(h, 10.0 + index, 0.3 + index / 10.0, lunchCarbs,
                if (noise) ({ k -> ((k * 13) % 9) - 4.0 }) else ({ 0.0 })))
            put(MealSlot.DINNER to h.horizonMinutes, anchors(h, -5.0 - index, 0.3 + index / 10.0, dinnerCarbs,
                if (noise) ({ k -> ((k * 5) % 7) - 3.0 + k / 10.0 }) else ({ 0.0 })))
        }
    }

    private fun cells(since: Int, anchors: Map<Pair<MealSlot, Int>, List<A>>) =
        anchors.map { (key, list) -> cell(key.first, since, key.second, list) }

    @Test fun slotsAndStretchesHaveTheBoundariesOfTheMeasurement() {
        assertEquals(listOf(0, 30, 60, 90, 120, 150), MealPathRules.SINCE_MINUTES)
        assertEquals(listOf(30, 60, 90, 120), MealPathRules.HORIZONS_MINUTES)
        assertEquals(MealSlot.DINNER, MealSlot.ofLocalHour(4))
        assertEquals(MealSlot.BREAKFAST, MealSlot.ofLocalHour(5))
        assertEquals(MealSlot.BREAKFAST, MealSlot.ofLocalHour(10))
        assertEquals(MealSlot.LUNCH, MealSlot.ofLocalHour(11))
        assertEquals(MealSlot.LUNCH, MealSlot.ofLocalHour(16))
        assertEquals(MealSlot.DINNER, MealSlot.ofLocalHour(17))
        assertEquals(MealSlot.DINNER, MealSlot.ofLocalHour(0))
        assertNull(MealSlot.ofLocalHour(24))
        assertNull(MealSlot.ofLocalHour(-1))
        assertEquals(MealSlot.LUNCH, MealSlot.fromCode("lunch"))
        assertNull(MealSlot.fromCode("snack"))

        // A meal at reading 100: readings 100..105 are 0-30 min after it, 130..135 are 150-180 and 136 is 180 min.
        val samples = series(400)
        val stats = computed(MealPath.collect(records(samples, log(MealCarbs(T0 + 100 * STEP, 30.0), from = T0)),
            MealPathSeedInput.None))
        assertEquals(6, stats.cell(MealSlot.LUNCH, 0, 30)?.anchors)
        assertEquals(6, stats.cell(MealSlot.LUNCH, 150, 30)?.anchors)
        assertEquals(MealPathRules.SINCE_MINUTES.toSet(), stats.cells.map { it.sinceMinutes }.toSet())
        assertEquals(setOf(MealSlot.LUNCH), stats.cells.map { it.slot }.toSet())
        // Before reading 36 the log (started at reading 0) cannot vouch for three hours: unknown, never «no meal».
        assertEquals(36, stats.exclusions.lastMealUnknown)
        assertEquals(400 - 36 - 36, stats.exclusions.withoutRecentMeal)
        assertEquals(1, stats.ownMeals)
        assertEquals(OutcomePeriod(T0 + 100 * STEP, T0 + 135 * STEP), stats.ownPeriod)
        assertFalse(stats.usableForTreatment)
        assertEquals("pending", MealPathRules.VALIDATION)
        assertEquals(MealPathRules.ID, stats.ruleSetId)
    }

    @Test fun ownCellsAreTheExactSumsOfTheirAnchors() {
        fun g(i: Int) = 100 + (i * 7) % 23 + i / 50
        val samples = series(400, ::g)
        val meal = T0 + 100 * STEP
        val stats = computed(MealPath.collect(records(samples, log(MealCarbs(meal, 32.5))), MealPathSeedInput.None))
        listOf(Triple(60, 30, 112..117), Triple(150, 120, 130..135), Triple(0, 90, 100..105)).forEach { (since, horizon, range) ->
            val expected = cell(MealSlot.LUNCH, since, horizon, range.map { i ->
                A((g(i + horizon / 5) - g(i)).toDouble(), g(i).toDouble(), (g(i) - g(i - 3)).toDouble(), (g(i) - g(i - 6)).toDouble(), 32.5)
            }, meals = 1)
            assertEquals(expected, stats.cell(MealSlot.LUNCH, since, horizon), "cell $since $horizon")
        }
        assertEquals(stats.cells, stats.ownCells)
        assertNull(stats.seed)
        assertEquals(0, stats.exclusions.outcomesMissing)
        assertEquals(32.5, stats.cell(MealSlot.LUNCH, 0, 30)?.usualCarbsGrams)
    }

    @Test fun theAdditionIsTheMeanResidualPlusThePooledSlopeTimesTheCarbsAboveTheUsual() {
        val samples = series(2400)
        val fit = fitted(samples)
        val current = samples.last()
        val now = current.atEpochMs + 2 * MIN
        val request = TrendRequest(now, Input.Provided(current), Input.Provided(samples), noEvents(), noEvents())
        val plain = GlucoseTrend.line(fit, request).outcome as TrendOutcome.Drawn
        listOf(false, true).forEach { noise ->
            val synthetic = stretch(fit, 30, noise)
            // Every local anchor falls inside the seeded period: the cells are the seed's.
            val stats = MealPath.collect(records(samples, log()), MealPathSeedInput.Loaded(seed(cells(30, synthetic), now)))
            val meals = log(MealCarbs(current.atEpochMs - 40 * MIN, 50.0))
            val drawn = GlucoseTrend.line(fit, request, MealPathInput(stats, meals, atLunch)).outcome as TrendOutcome.Drawn
            val applied = assertNotNull(drawn.mealPath)
            assertNull(drawn.mealPathCause)
            fit.horizons.forEachIndexed { index, h ->
                val lunch = synthetic.getValue(MealSlot.LUNCH to h.horizonMinutes)
                val dinner = synthetic.getValue(MealSlot.DINNER to h.horizonMinutes)
                val slope = bruteSlope(h, listOf(lunch, dinner))
                if (!noise) {
                    assertEquals(10.0 + index, bruteOffset(h, lunch), 1e-9)
                    assertEquals(0.3 + index / 10.0, slope, 1e-9)
                }
                val added = bruteOffset(h, lunch) + slope * (50.0 - lunch.map { it.carbs }.average())
                assertEquals(added, applied.addedMgDl[index], 1e-7, "horizon ${h.horizonMinutes}")
                // The margin is the line's, moved with it.
                assertEquals(plain.points[index].medianMgDl + added, drawn.points[index].medianMgDl, 1e-7)
                assertEquals(plain.points[index].lowMgDl + added, drawn.points[index].lowMgDl, 1e-7)
                assertEquals(plain.points[index].highMgDl + added, drawn.points[index].highMgDl, 1e-7)
            }
            assertEquals(MealPathApplied(MealSlot.LUNCH, 30, 25, 0, 25, 50.0, lunchCarbs.let { f -> List(25, f).average() },
                applied.addedMgDl), applied)
            assertEquals(plain.copy(points = drawn.points, mealPath = applied), drawn)
        }
    }

    @Test fun withoutTheMealPathTheLineIsExactlyTheOneOfBefore() {
        val samples = series(2400)
        val fit = fitted(samples)
        val current = samples.last()
        val request = TrendRequest(current.atEpochMs, Input.Provided(current), Input.Provided(samples), noEvents(), noEvents())
        val plain = GlucoseTrend.line(fit, request)
        assertEquals(plain, GlucoseTrend.line(fit, request, null))
        val none = MealPath.collect(records(samples, log()), MealPathSeedInput.None)
        val noMeal = GlucoseTrend.line(fit, request, MealPathInput(none, log(), atLunch))
        val drawn = noMeal.outcome as TrendOutcome.Drawn
        assertEquals(MealPathCauses.NO_RECENT_MEAL, drawn.mealPathCause)
        assertEquals((plain.outcome as TrendOutcome.Drawn).copy(mealPathCause = MealPathCauses.NO_RECENT_MEAL), drawn)
    }

    /** The cause the line gives with these cells, this meal log and this resolver. */
    private fun cause(cells: List<MealPathCell>, meals: Input<MealCarbsLog>, hour: (Long) -> Input<Int> = atLunch,
                      statistics: MealPathStatistics? = null): String? {
        val samples = series(2400)
        val fit = fitted(samples)
        val current = samples.last()
        val request = TrendRequest(current.atEpochMs, Input.Provided(current), Input.Provided(samples), noEvents(), noEvents())
        val stats = statistics ?: MealPath.collect(records(samples, log()), MealPathSeedInput.Loaded(seed(cells, current.atEpochMs)))
        val drawn = GlucoseTrend.line(fit, request, MealPathInput(stats, meals, hour)).outcome as TrendOutcome.Drawn
        val plain = GlucoseTrend.line(fit, request).outcome as TrendOutcome.Drawn
        if (drawn.mealPath == null) assertEquals(plain.points, drawn.points)
        return drawn.mealPathCause
    }

    @Test fun eachReasonNotToAddThePathLeavesTheLineAsItWasAndSaysWhy() {
        val samples = series(2400)
        val fit = fitted(samples)
        val at = samples.last().atEpochMs
        val good = cells(30, stretch(fit, 30))
        val meal = MealCarbs(at - 40 * MIN, 50.0)
        assertNull(cause(good, log(meal)))
        // A missing horizon: never a line that mixes horizons with and without the path.
        assertEquals(MealPathCauses.TOO_FEW_MEALS, cause(good.filterNot { it.slot == MealSlot.LUNCH && it.horizonMinutes == 120 }, log(meal)))
        // 19 meals in one horizon of the slot.
        val few = good.map { if (it.slot == MealSlot.LUNCH && it.horizonMinutes == 90) it.copy(meals = 19) else it }
        assertEquals(MealPathCauses.TOO_FEW_MEALS, cause(few, log(meal)))
        // 20 meals are enough.
        assertNull(cause(good.map { if (it.slot == MealSlot.LUNCH && it.horizonMinutes == 90) it.copy(meals = 20) else it }, log(meal)))
        // The last meal is three hours old: no recent meal; one minute less is the stretch of 150, which has no cells.
        assertEquals(MealPathCauses.NO_RECENT_MEAL, cause(good, log(MealCarbs(at - 180 * MIN, 50.0))))
        assertEquals(MealPathCauses.TOO_FEW_MEALS, cause(good, log(MealCarbs(at - 179 * MIN, 50.0))))
        // The last meal, whatever an earlier one had: unknown carbs and 0 g are never the usual meal nor 0 g silently.
        assertEquals(MealPathCauses.MEAL_CARBS_UNKNOWN, cause(good, log(meal, MealCarbs(at - 35 * MIN, null))))
        assertEquals(MealPathCauses.MEAL_WITHOUT_CARBS, cause(good, log(meal, MealCarbs(at - 35 * MIN, 0.0))))
        assertEquals(MealPathCauses.MEALS_AT_SAME_INSTANT, cause(good, log(meal, MealCarbs(at - 40 * MIN, 20.0))))
        // Carbs that do not vary within their cells: no slope, never a slope of 0.
        val flat = cells(30, fit.horizons.flatMap { h ->
            listOf((MealSlot.LUNCH to h.horizonMinutes) to anchors(h, 3.0, 0.0, { 40.0 }),
                (MealSlot.DINNER to h.horizonMinutes) to anchors(h, 1.0, 0.0, { 25.0 }))
        }.toMap())
        assertEquals(MealPathCauses.CARBS_DO_NOT_VARY, cause(flat, log(meal)))
        // An unreadable or late log, an unknown hour and unavailable statistics pass their cause through.
        assertEquals("cob.history.unreadable", cause(good, Input.Unavailable("cob.history.unreadable")))
        assertEquals(MealPathCauses.MEAL_LOG_SHORT, cause(good, log(from = at - 60 * MIN)))
        // A meal inside a log started an hour ago is known to be the last one.
        assertNull(cause(good, log(meal, from = at - 60 * MIN)))
        assertEquals("profile.time_zone.not_configured", cause(good, log(meal), { Input.Unavailable("profile.time_zone.not_configured") }))
        assertEquals(MealPathCauses.LOCAL_HOUR_INVALID, cause(good, log(meal), { Input.Provided(24) }))
        assertEquals("meal_path_seed.read_failed", cause(good, log(meal),
            statistics = MealPathStatistics.Blocked(listOf("meal_path_seed.read_failed"))))
        // Breakfast has no cells: too few meals there, whatever lunch has.
        assertEquals(MealPathCauses.TOO_FEW_MEALS, cause(good, log(meal), { Input.Provided(8) }))
    }

    @Test fun unreadableSourcesBlockTheStatistics() {
        val samples = series(400)
        assertEquals(MealPathStatistics.Blocked(listOf("meal_path_seed.read_failed")),
            MealPath.collect(records(samples, log()), MealPathSeedInput.Unavailable("meal_path_seed.read_failed")))
        assertEquals(MealPathStatistics.Blocked(listOf("cob.history.unreadable")),
            MealPath.collect(records(samples, Input.Unavailable("cob.history.unreadable")), MealPathSeedInput.None))
        assertEquals(MealPathStatistics.Blocked(listOf("glucose_history.unreadable")), MealPath.collect(MealPathRecords(T0,
            Input.Unavailable("glucose_history.unreadable"), log(), atLunch), MealPathSeedInput.None))
    }

    @Test fun theSeedPeriodLeavesEarlierLocalAnchorsOutAndItsCellsAddUp() {
        val samples = series(400)
        // Two meals: one at reading 100, inside the seeded period, and one at reading 250, after it.
        val meals = log(MealCarbs(T0 + 100 * STEP, 30.0), MealCarbs(T0 + 250 * STEP, 45.0))
        val alone = computed(MealPath.collect(records(samples, meals), MealPathSeedInput.None))
        val seedCell = cell(MealSlot.LUNCH, 0, 30, List(30) { A(5.0, 150.0, 1.0, 2.0, 40.0 + it) }, meals = 22)
        val to = T0 + 200 * STEP
        val seeded = computed(MealPath.collect(records(samples, meals), MealPathSeedInput.Loaded(seed(listOf(seedCell), to))))
        assertEquals(201, seeded.exclusions.insideSeedPeriod)
        assertEquals(1, seeded.ownMeals)
        assertEquals(2, alone.ownMeals)
        val own = assertNotNull(seeded.ownCells.firstOrNull { it.sinceMinutes == 0 && it.horizonMinutes == 30 })
        assertEquals(1, own.meals)
        assertEquals(6, own.anchors)
        assertEquals(own + seedCell, seeded.cell(MealSlot.LUNCH, 0, 30))
        assertEquals(23, seeded.cell(MealSlot.LUNCH, 0, 30)?.meals)
        // A cell only the seed has is the seed's.
        val onlySeed = cell(MealSlot.BREAKFAST, 90, 60, List(3) { A(1.0, 100.0, 0.0, 0.0, 10.0) })
        val both = computed(MealPath.collect(records(samples, meals), MealPathSeedInput.Loaded(seed(listOf(seedCell, onlySeed), to))))
        assertEquals(onlySeed, both.cell(MealSlot.BREAKFAST, 90, 60))
        assertEquals(seedCell, both.seed?.cells?.first())
    }

    @Test fun repeatedAndFutureReadingsAreCountedAndNotUsed() {
        val samples = series(400)
        val meals = log(MealCarbs(T0 + 100 * STEP, 30.0))
        val now = samples.last().atEpochMs
        val noisy = samples + GlucoseSample(T0 + 110 * STEP, 300) + GlucoseSample(now + STEP, 90)
        val stats = computed(MealPath.collect(records(noisy, meals, now = now), MealPathSeedInput.None))
        assertEquals(1, stats.exclusions.futureSamples)
        assertEquals(2, stats.exclusions.duplicateSamples)
        // Reading 110 is gone: the 30 min horizon of reading 104 lands on it, a gap that is never filled.
        assertEquals(5, stats.cell(MealSlot.LUNCH, 0, 30)?.anchors)
        assertTrue(stats.exclusions.outcomesMissing > 0)
        // An hour that is not known leaves the anchors of that meal out, counted.
        val unknown = computed(MealPath.collect(records(samples, meals, hour = { Input.Unavailable("profile.time_zone.not_configured") }),
            MealPathSeedInput.None))
        assertEquals(36, unknown.exclusions.slotUnknown)
        assertTrue(unknown.cells.isEmpty())
        // Old readings before the window are counted, not used.
        val windowed = computed(MealPath.collect(records(samples, meals, now = T0 + 95 * DAY), MealPathSeedInput.None))
        assertEquals(400, windowed.exclusions.beforeWindow)
        assertTrue(windowed.cells.isEmpty())
    }

    @Test fun theBenchCandidateAddsThePathOnlyWhereItAppliesAndOtherwiseIsThePlainLine() {
        val samples = series(3000)
        val now = samples.last().atEpochMs
        val outcome = OutcomeRecords(now, Input.Provided(samples), noEvents(), noEvents())
        val fit = fitted(series(2400))
        // Seeded cells of every lunch stretch, from before the window; two lunches in the measured quarter.
        val synthetic = MealPathRules.SINCE_MINUTES.associateWith { stretch(fit, it) }
        val seed = seed(synthetic.flatMap { (since, anchors) -> cells(since, anchors) }, T0 - 30 * DAY)
        val meals = log(MealCarbs(T0 + 2700 * STEP, 40.0), MealCarbs(T0 + 2800 * STEP, 60.0), from = T0 - 100 * DAY)
        val candidate = MealPath.holdout(records(samples, meals), MealPathSeedInput.Loaded(seed))
        val plain = GlucoseTrend.holdout(outcome)
        assertEquals(MealPath.HOLDOUT_ID, candidate.id)
        fun ask(c: ForecastCandidate, i: Int, horizon: Int) = c.predictMgDl(BenchAnchor(samples[i], OutcomeContext.QUIET), horizon)
        // Before the split neither states anything; without a recent meal both state the same.
        assertNull(ask(candidate, 100, 60))
        assertNull(ask(plain, 100, 60))
        assertEquals(assertNotNull(ask(plain, 2600, 60)), ask(candidate, 2600, 60))
        // Forty minutes after the 40 g lunch: the plain line plus the offset and the slope against the usual carbs.
        listOf(30, 60, 120).forEach { horizon ->
            val h = fit.of(horizon)
            val lunch = synthetic.getValue(30).getValue(MealSlot.LUNCH to horizon)
            val dinner = synthetic.getValue(30).getValue(MealSlot.DINNER to horizon)
            val added = bruteOffset(h, lunch) + bruteSlope(h, listOf(lunch, dinner)) * (40.0 - lunch.map { it.carbs }.average())
            assertEquals(assertNotNull(ask(plain, 2708, horizon)) + added, assertNotNull(ask(candidate, 2708, horizon)), 1e-4)
        }
        // Measured over the same cases as the plain candidate.
        val rows = (GlucoseOutcomes.bench(outcome, candidate).outcome as BenchOutcome.Measured).rows
        val plainRows = (GlucoseOutcomes.bench(outcome, plain).outcome as BenchOutcome.Measured).rows
        assertEquals(plainRows.map { it.cases to it.unpredicted }, rows.map { it.cases to it.unpredicted })
        // An unreadable seed or log leaves the plain line; unreadable readings state nothing.
        assertEquals(ask(plain, 2708, 60), ask(MealPath.holdout(records(samples, meals), MealPathSeedInput.Unavailable("meal_path_seed.read_failed")), 2708, 60))
        assertEquals(ask(plain, 2708, 60), ask(MealPath.holdout(records(samples, Input.Unavailable("cob.history.unreadable")), MealPathSeedInput.Loaded(seed)), 2708, 60))
        // Inside the seeded period the seed may have seen the readings: the plain line.
        val late = seed.copy(periodToEpochMs = now)
        assertEquals(ask(plain, 2708, 60), ask(MealPath.holdout(records(samples, meals), MealPathSeedInput.Loaded(late)), 2708, 60))
        assertNull(MealPath.holdout(MealPathRecords(now, Input.Unavailable("glucose_history.unreadable"), meals, atLunch), MealPathSeedInput.None)
            .predictMgDl(BenchAnchor(samples[2708], OutcomeContext.QUIET), 60))
    }

    @Test fun theFingerprintFollowsTheSeedAndTheCarbsOfEachMeal() {
        val samples = series(400)
        val meals = log(MealCarbs(T0 + 100 * STEP, 30.0))
        val seedCell = cell(MealSlot.LUNCH, 0, 30, List(3) { A(5.0, 150.0, 1.0, 2.0, 40.0 + it) })
        val seed = seed(listOf(seedCell), T0 - DAY)
        fun print(m: Input<MealCarbsLog>, s: MealPathSeedInput) = computed(MealPath.collect(records(samples, m), s)).inputFingerprintSha256
        val base = print(meals, MealPathSeedInput.Loaded(seed))
        assertEquals(64, base.length)
        assertEquals(base, print(meals, MealPathSeedInput.Loaded(seed)))
        assertNotEquals(base, print(meals, MealPathSeedInput.Loaded(seed.copy(sourceId = "ba9876543210"))))
        assertNotEquals(base, print(meals, MealPathSeedInput.None))
        assertNotEquals(base, print(log(MealCarbs(T0 + 100 * STEP, 31.0)), MealPathSeedInput.Loaded(seed)))
        assertNotEquals(base, print(log(MealCarbs(T0 + 100 * STEP, null)), MealPathSeedInput.Loaded(seed)))
    }

    @Test fun aSeedOrACellThatCannotBeRightIsRefused() {
        fun refused(block: () -> Unit) = assertTrue(runCatching(block).isFailure)
        refused { cell(MealSlot.LUNCH, 45, 30, List(3) { A(1.0, 100.0, 0.0, 0.0, 10.0) }) }
        refused { cell(MealSlot.LUNCH, 30, 45, List(3) { A(1.0, 100.0, 0.0, 0.0, 10.0) }) }
        refused { cell(MealSlot.LUNCH, 30, 30, List(3) { A(1.0, 100.0, 0.0, 0.0, 10.0) }, meals = 4) }
        refused { cell(MealSlot.LUNCH, 30, 30, emptyList(), meals = 0) }
        refused { MealCarbs(T0, -1.0) }
        val one = cell(MealSlot.LUNCH, 30, 30, List(3) { A(1.0, 100.0, 0.0, 0.0, 10.0) })
        refused { MealPathSeed("synthetic", "x", 2, 1, listOf(one)) }
        refused { MealPathSeed(" ", "x", 1, 2, listOf(one)) }
        refused { MealPathSeed("synthetic", "x", 1, 2, listOf(one, one)) }
    }
}
