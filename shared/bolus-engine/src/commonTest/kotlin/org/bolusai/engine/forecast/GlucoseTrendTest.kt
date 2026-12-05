package org.bolusai.engine.forecast

import org.bolusai.engine.candidate.Input
import kotlin.math.abs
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

/** Half a wave of one hour; the other half mirrors it around [CENTRE], so the wave repeats every two hours. */
private val HALF = intArrayOf(120, 131, 139, 150, 158, 149, 163, 160, 148, 141, 128, 123)

/** A ripple of 35 minutes on top of the wave, so that no horizon has an exact answer and the margins are not zero. */
private val RIPPLE = intArrayOf(0, 3, -2, 1, -3, 2, -1)

/**
 * Synthetic readings only (ADR 0076). The plain series is a wave that an hour later is its own mirror around
 * 120 mg/dL and two hours later repeats itself, so every horizon has an exact answer: the reading of 30 min ago comes
 * back mirrored 30 min from now (change 240 - 2 x glucose + change of the last 30 min) and as it was 90 min from now
 * (minus the change of the last 30 min); at 60 min the change is 240 - 2 x glucose and at 120 min it is zero. The
 * rough series adds a ripple; there the fit is checked by what defines least squares: residuals of zero mean that no
 * term explains.
 */
class GlucoseTrendTest {
    private fun wave(i: Int): Int = (i % 24).let { if (it < 12) HALF[it] else 2 * CENTRE - HALF[it - 12] }

    private fun rough(i: Int): Int = wave(i) + RIPPLE[i % 7]

    private fun series(count: Int, value: (Int) -> Int = ::wave) = List(count) { GlucoseSample(T0 + it * STEP, value(it)) }

    private fun log(vararg eventsAt: Long, from: Long = T0 - 3 * HOUR): Input<EventLog> = Input.Provided(EventLog(from, eventsAt.toList()))

    private fun records(samples: List<GlucoseSample>, doses: Input<EventLog> = log(), meals: Input<EventLog> = log(),
                        now: Long = samples.maxOf { it.atEpochMs }) = OutcomeRecords(now, Input.Provided(samples), doses, meals)

    private fun fitted(records: OutcomeRecords) = GlucoseTrend.fit(records) as TrendFit.Fitted

    private fun request(samples: List<GlucoseSample>, current: GlucoseSample? = samples.last(), doses: Input<EventLog> = log(),
                        meals: Input<EventLog> = log(), now: Long = samples.last().atEpochMs + 2 * MIN) =
        TrendRequest(now, current?.let { Input.Provided(it) } ?: Input.Unavailable("glucose.expired"), Input.Provided(samples),
            doses, meals)

    private fun drawn(line: GlucoseTrendLine) = line.outcome as TrendOutcome.Drawn

    private fun percentile(values: List<Double>, percent: Int): Double {
        val sorted = values.sorted()
        val position = percent / 100.0 * (sorted.size - 1)
        val below = position.toInt()
        return sorted[below] + (position - below) * (sorted[minOf(below + 1, sorted.size - 1)] - sorted[below])
    }

    /** What the fit of one horizon leaves unexplained at each anchor `6..count-1-steps` of the rough series. */
    private fun residuals(fit: TrendHorizon, count: Int, anchors: IntRange = 6..count - 1 - fit.horizonMinutes / 5) = anchors.map { i ->
        (rough(i + fit.horizonMinutes / 5) - fit.stateMgDl(rough(i), rough(i - 3), rough(i - 6)))
    }

    private fun assertLine(fit: TrendHorizon, intercept: Double, level: Double, shortChange: Double, longChange: Double) {
        assertEquals(intercept, fit.intercept, 1e-7, "intercept at ${fit.horizonMinutes}")
        assertEquals(level, fit.level, 1e-7, "level at ${fit.horizonMinutes}")
        assertEquals(shortChange, fit.shortChange, 1e-7, "15 min at ${fit.horizonMinutes}")
        assertEquals(longChange, fit.longChange, 1e-7, "30 min at ${fit.horizonMinutes}")
        assertEquals(0.0, fit.margin.lowMgDl, 1e-6)
        assertEquals(0.0, fit.margin.highMgDl, 1e-6)
    }

    @Test fun theExactAnswerOfEachHorizonIsRecovered() {
        val fit = fitted(records(series(2400)))
        assertLine(fit.of(30), 240.0, -2.0, 0.0, 1.0)
        assertLine(fit.of(60), 240.0, -2.0, 0.0, 0.0)
        assertLine(fit.of(90), 0.0, 0.0, 0.0, -1.0)
        assertLine(fit.of(120), 0.0, 0.0, 0.0, 0.0)
        // Anchors need the readings 15 and 30 min before and the one at the horizon: 2400 - 6 - horizon / 5.
        assertEquals(listOf(2388, 2382, 2376, 2370), fit.horizons.map { it.cases })
        assertEquals(listOf(30, 60, 90, 120), fit.horizons.map { it.horizonMinutes })
        assertEquals(OutcomePeriod(T0 + 6 * STEP, T0 + (2400 - 1 - 6) * STEP), fit.period)
        // A horizon that falls after the calculation instant has not happened yet: it is not a gap.
        assertEquals(TrendExclusions(0, 0, 0, 6, 0), fit.exclusions)
        assertFalse(fit.usableForTreatment)
        assertEquals(GlucoseTrendRules.ID, fit.ruleSetId)
        assertEquals("pending", GlucoseTrendRules.VALIDATION)
    }

    @Test fun withoutAnExactAnswerTheResidualsHaveZeroMeanAndNoTermExplainsThem() {
        val fit = fitted(records(series(2400, ::rough)))
        listOf(30, 60, 90, 120).forEach { horizon ->
            val h = fit.of(horizon)
            val anchors = 6..2400 - 1 - horizon / 5
            val r = residuals(h, 2400)
            assertEquals(0.0, r.average(), 1e-7, "mean at $horizon")
            assertEquals(0.0, anchors.mapIndexed { k, i -> r[k] * rough(i) }.average(), 1e-5, "level at $horizon")
            assertEquals(0.0, anchors.mapIndexed { k, i -> r[k] * (rough(i) - rough(i - 3)) }.average(), 1e-5, "15 min at $horizon")
            assertEquals(0.0, anchors.mapIndexed { k, i -> r[k] * (rough(i) - rough(i - 6)) }.average(), 1e-5, "30 min at $horizon")
            // The line explains something: it errs less than «stays as it is» on its own cases.
            assertTrue(r.sumOf { it * it } < anchors.sumOf { i -> (rough(i + horizon / 5) - rough(i)).toDouble().let { it * it } })
            assertEquals(r.size, h.margin.cases)
            assertEquals(percentile(r, 10), h.margin.lowMgDl, 1e-9)
            assertEquals(percentile(r, 90), h.margin.highMgDl, 1e-9)
        }
    }

    @Test fun oneCaseShortOfAWeekGivesNoFit() {
        // The 120 min horizon has count - 30 cases: 2015 with 2045 readings, 2016 with 2046.
        assertEquals(TrendFit.TooFewCases(2015, 1), GlucoseTrend.fit(records(series(2045))))
        assertEquals(2016, fitted(records(series(2046))).of(120).cases)
        assertEquals(TrendFit.TooFewCases(0, 2016), GlucoseTrend.fit(records(series(1))))
        val line = GlucoseTrend.line(GlucoseTrend.fit(records(series(2045))), request(series(2045)))
        assertEquals(TrendOutcome.TooFewCases(2015, 1), line.outcome)
        assertNull(line.fitFingerprintSha256)
    }

    @Test fun readingsThatDoNotVaryOrCannotBeReadGiveNoFit() {
        assertEquals(TrendFit.Blocked(listOf(GlucoseTrendCauses.FIT_DEGENERATE)), GlucoseTrend.fit(records(series(2400) { 100 })))
        // A steady rise changes the same in every 15 and 30 min: its terms cannot be told apart either.
        assertEquals(TrendFit.Blocked(listOf(GlucoseTrendCauses.FIT_DEGENERATE)),
            GlucoseTrend.fit(records(series(2400) { 100 + it })))
        val unreadable = OutcomeRecords(T0, Input.Unavailable("glucose_history.unreadable"), log(), log())
        assertEquals(TrendFit.Blocked(listOf("glucose_history.unreadable")), GlucoseTrend.fit(unreadable))
        val line = GlucoseTrend.line(GlucoseTrend.fit(unreadable), request(series(40)))
        assertEquals(TrendOutcome.Blocked(listOf("glucose_history.unreadable")), line.outcome)
    }

    @Test fun onlyTheWindowIsFittedAndWhatIsSetAsideIsCounted() {
        val base = series(2400)
        val plain = fitted(records(base))
        // A hundred readings from before the window change nothing and are counted.
        val old = List(100) { GlucoseSample(T0 - 80 * DAY + it * STEP, 300) }
        val windowed = fitted(records(old + base, now = T0 + 11 * DAY))
        assertEquals(100, windowed.exclusions.beforeWindow)
        assertEquals(plain.horizons, windowed.horizons)
        // Everything before the window: nothing to fit, never a line from old readings.
        assertEquals(TrendFit.TooFewCases(0, 2016), GlucoseTrend.fit(records(base, now = T0 + 100 * DAY)))
        // Two readings at one instant are both dropped; a reading after the calculation instant is not history.
        val twice = fitted(records(base + GlucoseSample(T0 + 1000 * STEP, 300)))
        assertEquals(2, twice.exclusions.duplicateSamples)
        // Reading 1000 is no anchor and anchors 1003 and 1006 lose an earlier reading.
        assertEquals(6 + 2, twice.exclusions.anchorsWithoutEarlierReadings)
        assertEquals(2388 - 3 - 1, twice.of(30).cases)
        val future = fitted(records(base + GlucoseSample(T0 + 3000 * STEP, 90), now = T0 + 2399 * STEP))
        assertEquals(1, future.exclusions.futureSamples)
        assertEquals(plain.horizons, future.horizons)
        // A gap is never filled: the same as the duplicate, without a reading to drop.
        val gap = fitted(records(base.filterIndexed { i, _ -> i != 1000 }))
        assertEquals(twice.horizons, gap.horizons)
        assertEquals(0, gap.exclusions.duplicateSamples)
    }

    @Test fun theLineStartsAtTheCurrentReadingAndStatesEachHorizonWithItsMargin() {
        val samples = series(2400)
        val fit = fitted(records(samples))
        val line = GlucoseTrend.line(fit, request(samples))
        val out = drawn(line)
        val current = samples.last()
        assertEquals(current, out.start)
        assertEquals(listOf(30, 60, 90, 120).map { current.atEpochMs + it * MIN }, out.points.map { it.atEpochMs })
        // What the wave really does next: the fit states it, and the margin around an exact answer is zero.
        listOf(6, 12, 18, 24).forEachIndexed { index, steps ->
            assertEquals(wave(2399 + steps).toDouble(), out.points[index].medianMgDl, 1e-6)
            assertEquals(out.points[index].medianMgDl, out.points[index].lowMgDl, 1e-6)
            assertEquals(out.points[index].medianMgDl, out.points[index].highMgDl, 1e-6)
        }
        assertEquals(2370, out.cases)
        assertEquals(fit.period, out.period)
        assertFalse(out.outOfScale)
        assertFalse(line.usableForTreatment)
        assertEquals(fit.inputFingerprintSha256, line.fitFingerprintSha256)
        assertEquals(GlucoseTrendRules.ID, line.ruleSetId)
    }

    @Test fun theMarginIsTheOneOfTheContextOnlyWhenItHasCasesOfItsOwn() {
        val samples = series(2400, ::rough)
        // A dose at minute 50: four anchors just after it, thirty-three within 3 h, the rest in a quiet stretch.
        val dose = log(T0 + 50 * MIN)
        val fit = fitted(records(samples, doses = dose))
        val half = fit.of(30)
        assertTrue(half.margin.lowMgDl < 0 && half.margin.highMgDl > 0)
        assertEquals(setOf(OutcomeContext.EVENT_WITHIN_3H, OutcomeContext.QUIET), half.marginByContext.keys)
        val within = residuals(half, 2400, 14..46)
        val own = half.marginByContext.getValue(OutcomeContext.EVENT_WITHIN_3H)
        assertEquals(33, own.cases)
        assertEquals(percentile(within, 10), own.lowMgDl, 1e-9)
        assertEquals(percentile(within, 90), own.highMgDl, 1e-9)
        // The coefficients are those of every reading, whatever the logs say.
        assertEquals(fitted(records(samples)).horizons.map { it.level }, fit.horizons.map { it.level })

        // Now in a quiet stretch: the quiet margin.
        val quiet = drawn(GlucoseTrend.line(fit, request(samples, doses = dose)))
        assertEquals(OutcomeContext.QUIET, quiet.marginContext)
        assertEquals(half.stateMgDl(rough(2399), rough(2396), rough(2393)) + half.marginByContext.getValue(OutcomeContext.QUIET).highMgDl,
            quiet.points[0].highMgDl, 1e-9)
        // Now just after a dose: that context has too few cases, so the margin is the one of every case and it is said.
        val recent = log(T0 + 50 * MIN, samples.last().atEpochMs)
        val just = drawn(GlucoseTrend.line(fit, request(samples, doses = recent)))
        assertNull(just.marginContext)
        assertEquals(OutcomeContext.JUST_AFTER_EVENT, just.context)
        assertNull(just.contextCause)
        assertEquals(half.stateMgDl(rough(2399), rough(2396), rough(2393)) + half.margin.highMgDl, just.points[0].highMgDl, 1e-9)
        // Logs that cannot tell the context: still a line, with the margin of every case and the real cause.
        val unknown = drawn(GlucoseTrend.line(fit, request(samples, doses = Input.Unavailable("iob.history.unreadable"))))
        assertNull(unknown.marginContext)
        assertNull(unknown.context)
        assertEquals("iob.history.unreadable", unknown.contextCause)
        val unlogged = fitted(records(samples, doses = Input.Unavailable("iob.history.tracking_not_started")))
        assertTrue(unlogged.horizons.all { it.marginByContext.isEmpty() })
        assertEquals(fit.horizons.map { it.margin }, unlogged.horizons.map { it.margin })
    }

    @Test fun withoutCurrentGlucoseOrItsEarlierReadingsThereIsNoLine() {
        val samples = series(2400)
        val fit = fitted(records(samples))
        assertEquals(TrendOutcome.Blocked(listOf("glucose.expired")), GlucoseTrend.line(fit, request(samples, current = null)).outcome)
        val ahead = request(samples, now = samples.last().atEpochMs - MIN)
        assertEquals(TrendOutcome.Blocked(listOf(GlucoseOutcomeCauses.CURRENT_AFTER_NOW)), GlucoseTrend.line(fit, ahead).outcome)
        // The reading of 15 min before is missing: no line, and nothing is interpolated from its neighbours.
        val gap = samples.filterIndexed { i, _ -> i != 2396 }
        assertEquals(TrendOutcome.Blocked(listOf(GlucoseTrendCauses.EARLIER_READING_MISSING)),
            GlucoseTrend.line(fit, request(gap)).outcome)
        val unread = TrendRequest(samples.last().atEpochMs, Input.Provided(samples.last()),
            Input.Unavailable("glucose_history.read_pending"), log(), log())
        assertEquals(TrendOutcome.Blocked(listOf("glucose_history.read_pending")), GlucoseTrend.line(fit, unread).outcome)
        // A current reading that is not among the stored ones still finds its earlier readings by their instants.
        val fresh = GlucoseSample(samples.last().atEpochMs + STEP, 30)
        val low = drawn(GlucoseTrend.line(fit, request(samples, current = fresh, now = fresh.atEpochMs)))
        assertEquals(fresh, low.start)
        assertTrue(low.outOfScale)
    }

    @Test fun theBenchCandidateIsMeasuredOnlyOnReadingsItsFitDidNotSee() {
        val samples = series(3000)
        val records = records(samples)
        // The last quarter of the span is kept apart: the split falls between readings 2249 and 2250.
        val bench = GlucoseOutcomes.bench(records, GlucoseTrend.holdout(records))
        assertEquals(GlucoseTrend.HOLDOUT_ID, bench.candidateId)
        val hour = (bench.outcome as BenchOutcome.Measured).rows.first { it.horizonMinutes == 60 && it.context == null }
        assertEquals(2987 - 2250 + 1, hour.cases)
        assertEquals(2250, hour.unpredicted)
        val errors = assertNotNull(hour.errors)
        assertEquals(0.0, errors.candidateMae, 1e-6)
        assertTrue(errors.persistenceMae > 10)
        // With too little history before the split it states nothing: unknown, never an error of zero.
        val short = records(series(2400))
        val nothing = (GlucoseOutcomes.bench(short, GlucoseTrend.holdout(short)).outcome as BenchOutcome.Measured).rows
        assertTrue(nothing.all { it.errors == null && it.cases == 0 })
        val unreadable = OutcomeRecords(T0, Input.Unavailable("glucose_history.unreadable"), log(), log())
        assertNull(GlucoseTrend.holdout(unreadable).predictMgDl(BenchAnchor(samples[2500], OutcomeContext.QUIET), 60))
    }

    @Test fun theFingerprintFollowsTheReadingsOfTheWindowAndNothingElse() {
        val base = series(2400)
        val fit = fitted(records(base))
        assertEquals(fit.inputFingerprintSha256, fitted(records(base)).inputFingerprintSha256)
        assertEquals(64, fit.inputFingerprintSha256.length)
        val changed = base.toMutableList().also { it[1200] = it[1200].copy(mgDl = it[1200].mgDl + 1) }
        assertNotEquals(fit.inputFingerprintSha256, fitted(records(changed)).inputFingerprintSha256)
        val now = T0 + 11 * DAY
        val old = GlucoseSample(T0 - 80 * DAY, 300)
        assertEquals(fitted(records(base, now = now)).inputFingerprintSha256, fitted(records(base + old, now = now)).inputFingerprintSha256)
        assertTrue(abs(fit.of(60).level + 2.0) < 1e-7)
    }
}
