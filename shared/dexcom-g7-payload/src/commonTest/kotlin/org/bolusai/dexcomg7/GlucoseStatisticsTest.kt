package org.bolusai.dexcomg7

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** ADR 0060. Synthetic readings only; Legacy's behaviour comes from [GLUCOSE_STATS_VECTORS]. */
class GlucoseStatisticsTest {
    private val tx = TransmitterFingerprint("ab12cd34" + "0".repeat(56))
    private val day = GlucoseStatsWindow.DAY.windowMs
    private val now = 10 * day

    /** Legacy's literals, used here only as test inputs to show that the formulas match; Next never defaults to them. */
    private val legacyLike = (GlucoseStatsThresholds.of(70, 180, 250) as GlucoseStatsThresholds.Check.Valid).thresholds

    private fun thresholds(low: Int?, high: Int?, veryHigh: Int?) =
        assertIs<GlucoseStatsThresholds.Check.Valid>(GlucoseStatsThresholds.of(low, high, veryHigh)).thresholds

    /** The readings as the chart presents them: one every five minutes up to now, without gaps unless stated. */
    private fun series(values: List<Int>, windowMs: Long = day, gaps: List<GlucoseChartGap> = emptyList(), excluded: Int = 0) =
        GlucoseChartPresentation.Series(now - windowMs, now,
            values.mapIndexed { i, v -> GlucoseChartPoint(now - (values.size - 1 - i) * 300_000L, v) }, gaps, excluded)

    private fun computed(values: List<Int>, with: GlucoseStatsThresholds = legacyLike) =
        assertIs<GlucoseStatistics.Computed>(ComputeGlucoseStatistics.compute(series(values), with))

    @Test fun theFiguresMatchEveryLegacyVector() {
        assertEquals(GlucoseStatisticsRules.LEGACY_SHA, GLUCOSE_STATS_VECTORS_SHA)
        GLUCOSE_STATS_VECTORS.forEach { vector ->
            // Next has no entry without a value: the parser rejects it before storage. Legacy skips it.
            val values = vector.entries.filterNotNull()
            val result = ComputeGlucoseStatistics.compute(series(values), legacyLike)
            if (vector.quality == "empty") {
                assertIs<GlucoseStatistics.NoReadings>(result, vector.name)
                assertEquals(0, vector.sampleSize, vector.name)
                return@forEach
            }
            assertEquals("live", vector.quality, vector.name)
            val stats = assertIs<GlucoseStatistics.Computed>(result, vector.name)
            assertEquals(vector.sampleSize, stats.readings, vector.name)
            assertEquals(vector.avgBg, stats.meanMgDl, vector.name)
            assertEquals(vector.minBg, stats.minMgDl, vector.name)
            assertEquals(vector.maxBg, stats.maxMgDl, vector.name)
            assertEquals(vector.tirPct, assertIs<GlucoseStatsShare.Share>(stats.inRange).percent, vector.name)
            assertEquals(vector.lows, assertIs<GlucoseStatsCount.Counted>(stats.belowRange).count, vector.name)
            assertEquals(vector.highs, assertIs<GlucoseStatsCount.Counted>(stats.veryHigh).count, vector.name)
        }
    }

    @Test fun thePeriodsIncludeTheDayAndTheWeekOfLegacy() {
        // `/stats` asks Nightscout for the hours before now; its default is 24 and its tool names 168.
        GLUCOSE_STATS_VECTORS.forEach { assertEquals(it.rangeHours * 3_600_000L, it.requestStartBeforeNowMs, it.name) }
        assertEquals(24, GLUCOSE_STATS_COMMAND_VECTORS.single { it.args.isEmpty() }.rangeHours)
        assertEquals(GlucoseStatsWindow.DAY.hours, GLUCOSE_STATS_COMMAND_VECTORS.single { it.args.isEmpty() }.rangeHours)
        assertEquals(GlucoseStatsWindow.WEEK.hours, GLUCOSE_STATS_VECTORS.single { it.name == "week_window" }.rangeHours)
        assertEquals(listOf(86_400_000L, 604_800_000L, 1_209_600_000L, 2_592_000_000L),
            GlucoseStatsWindow.entries.map { it.windowMs })
    }

    @Test fun roundingIsPythonsRoundToOneDecimalOnTheExactBinaryValue() {
        val round = ComputeGlucoseStatistics::roundToTenthHalfEven
        assertEquals(6.2, round(6.25))
        assertEquals(18.8, round(18.75))
        assertEquals(62.5, round(62.5))
        assertEquals(66.7, round(2.0 / 3 * 100))
        assertEquals(33.3, round(1.0 / 3 * 100))
        assertEquals(0.0, round(0.0))
        assertEquals(100.0, round(100.0))
        assertEquals(0.0, round(0.04))
        assertEquals(0.1, round(0.05000000000000001))
        // Values as Python 3 rounds them: 0.05 is stored a little above 0.05, 0.15 and 0.35 a little below, and
        // 0.25 is exact and goes to the even tenth.
        assertEquals(0.1, round(0.05))
        assertEquals(0.1, round(0.15))
        assertEquals(0.2, round(0.25))
        assertEquals(0.3, round(0.35))
        assertFailsWith<IllegalArgumentException> { round(-0.1) }
        assertFailsWith<IllegalArgumentException> { round(Double.NaN) }
    }

    @Test fun withoutDeclaredThresholdsOnlyTheFiguresThatNeedNoneHaveAValue() {
        val stats = computed(listOf(100, 150, 200), GlucoseStatsThresholds.NONE)
        assertEquals(3, stats.readings)
        assertEquals(150.0, stats.meanMgDl)
        assertEquals(100, stats.minMgDl)
        assertEquals(200, stats.maxMgDl)
        assertEquals(GlucoseStatsShare.NotDeclared, stats.inRange)
        assertEquals(GlucoseStatsCount.NotDeclared, stats.belowRange)
        assertEquals(GlucoseStatsCount.NotDeclared, stats.veryHigh)
        // The very-high count needs only its own threshold.
        val onlyVeryHigh = computed(listOf(100, 260), thresholds(null, null, 250))
        assertEquals(GlucoseStatsShare.NotDeclared, onlyVeryHigh.inRange)
        assertEquals(GlucoseStatsCount.Counted(250, 1), onlyVeryHigh.veryHigh)
    }

    @Test fun theDeclaredRangeIsInclusiveAndItsLowEndCountsWhatIsBelow() {
        val stats = computed(listOf(79, 80, 140, 141, 300), thresholds(80, 140, 299))
        assertEquals(GlucoseStatsShare.Share(80, 140, 2, 40.0), stats.inRange)
        assertEquals(GlucoseStatsCount.Counted(80, 1), stats.belowRange)
        assertEquals(GlucoseStatsCount.Counted(299, 1), stats.veryHigh)
        assertFalse(stats.usableForTreatment)
        assertEquals(GlucoseStatisticsRules.RULE_VERSION, stats.ruleVersion)
    }

    @Test fun thresholdsAreCheckedForStructureOnly() {
        assertEquals(GlucoseStatsThresholds.Check.Rejected(GlucoseStatisticsRules.RANGE_INCOMPLETE),
            GlucoseStatsThresholds.of(70, null, null))
        assertEquals(GlucoseStatsThresholds.Check.Rejected(GlucoseStatisticsRules.RANGE_INCOMPLETE),
            GlucoseStatsThresholds.of(null, 180, 250))
        assertEquals(GlucoseStatsThresholds.Check.Rejected(GlucoseStatisticsRules.RANGE_REVERSED),
            GlucoseStatsThresholds.of(180, 180, null))
        assertEquals(GlucoseStatsThresholds.Check.Rejected(GlucoseStatisticsRules.RANGE_REVERSED),
            GlucoseStatsThresholds.of(181, 180, null))
        assertEquals(GlucoseStatsThresholds.Check.Rejected(GlucoseStatisticsRules.THRESHOLD_NOT_POSITIVE),
            GlucoseStatsThresholds.of(0, 180, null))
        assertEquals(GlucoseStatsThresholds.Check.Rejected(GlucoseStatisticsRules.THRESHOLD_NOT_POSITIVE),
            GlucoseStatsThresholds.of(null, null, -1))
        assertEquals(GlucoseStatsThresholds.NONE, thresholds(null, null, null))
        // No bound is invented: a very-high threshold below the range is the user's choice.
        assertEquals(60, thresholds(70, 180, 60).veryHighAboveMgDl)
    }

    @Test fun anUnreadableLogGivesItsCauseAndNoFigure() {
        assertEquals(GlucoseStatistics.Unavailable(NoReadingCause.LOG_UNREADABLE, "dexcom_observation.corrupt_storage"),
            ComputeGlucoseStatistics.compute(GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE,
                "dexcom_observation.corrupt_storage"), legacyLike))
        assertEquals(GlucoseStatistics.Unavailable(NoReadingCause.RECEIVER_DISABLED, null),
            ComputeGlucoseStatistics.compute(GlucoseChartPresentation.Unavailable(NoReadingCause.RECEIVER_DISABLED, null),
                legacyLike))
    }

    @Test fun aPeriodWithoutReadingsHasNoFigureNotAZero() {
        val empty = ComputeGlucoseStatistics.compute(series(emptyList(), gaps = listOf(GlucoseChartGap(now - day, now)),
            excluded = 2), legacyLike)
        assertEquals(GlucoseStatistics.NoReadings(now - day, now, 2), empty)
    }

    @Test fun coverageIsTheTimeOutsideTheGapsAndNeverRoundsUpToComplete() {
        val full = computed(listOf(120, 130))
        assertTrue(full.coverage.complete)
        assertEquals(1000, full.coverage.coveredPerMille)
        val gaps = listOf(GlucoseChartGap(now - day, now - day + 6 * 3_600_000L), GlucoseChartGap(now - 600_000L, now))
        val holed = assertIs<GlucoseStatistics.Computed>(ComputeGlucoseStatistics.compute(series(listOf(120, 130),
            gaps = gaps), legacyLike))
        assertEquals(GlucoseStatsCoverage(day, 6 * 3_600_000L + 600_000L, 2), holed.coverage)
        assertFalse(holed.coverage.complete)
        assertEquals(743, holed.coverage.coveredPerMille)
        // One millisecond missing is not 100 %.
        assertEquals(999, GlucoseStatsCoverage(day, 1L, 1).coveredPerMille)
        assertFailsWith<IllegalArgumentException> { GlucoseStatsCoverage(day, 0L, 1) }
        assertFailsWith<IllegalArgumentException> { GlucoseStatsCoverage(day, day + 1, 1) }
    }

    /**
     * Legacy counts every entry Nightscout returns, repeated or not. Next counts the readings the chart shows: a
     * conflict, two transmitters at one instant, a value outside the producer interval and a reading measured after its
     * own reception are left out and counted apart; a reading measured after now is outside the period.
     */
    @Test fun duplicatesConflictsOutOfIntervalAndFutureReadingsAreNotCounted() {
        fun measured(id: String, atSeconds: Long, value: Int, conflictOf: String? = null,
                     receivedAtEpochMs: Long = atSeconds * 1000L + 3_000L) =
            MeasuredReading(StoredReading(id, "m-$id", 0, tx, atSeconds, value, "SYNTHETIC_TREND", 7L, conflictOf),
                receivedAtEpochMs)
        val nowSeconds = now / 1000L
        val from = PresentGlucoseChart.fromSeconds(now, day)
        val readings = listOf(
            measured("a", nowSeconds - 600L, 100), measured("b", nowSeconds - 300L, 200),
            measured("first", nowSeconds - 900L, 120), measured("again", nowSeconds - 900L, 300, conflictOf = "first"),
            measured("high", nowSeconds - 1_200L, 401),
            measured("early", nowSeconds - 1_500L, 50, receivedAtEpochMs = (nowSeconds - 1_500L) * 1000L - 1L),
        )
        val chart = PresentGlucoseChart.present(ReceptionGate.OPEN, null,
            ObservationWindowRead.Loaded(ObservationWindow(from, nowSeconds, readings)), now, day)
        val stats = assertIs<GlucoseStatistics.Computed>(ComputeGlucoseStatistics.compute(chart, legacyLike))
        assertEquals(2, stats.readings)
        assertEquals(4, stats.excludedReadings)
        assertEquals(150.0, stats.meanMgDl)
        assertEquals(GlucoseStatsShare.Share(70, 180, 1, 50.0), stats.inRange)
        assertEquals(GlucoseStatsCount.Counted(70, 0), stats.belowRange)
        assertEquals(GlucoseStatsCount.Counted(250, 0), stats.veryHigh)
        assertFalse(stats.coverage.complete)
    }
}
