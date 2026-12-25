package org.bolusai.dexcomg7

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs

/** ADR 0119. Synthetic readings only; every expected figure can be checked by hand from the comment beside it. */
class GlucoseStatisticsDetailTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val now = 100 * day
    private val declared = thresholds(70, 180, 250)

    private fun thresholds(low: Int?, high: Int?, veryHigh: Int?) =
        assertIs<GlucoseStatsThresholds.Check.Valid>(GlucoseStatsThresholds.of(low, high, veryHigh)).thresholds

    /** Blocks of a zone without offset: the platform builds the real ones with its own zone. */
    private fun spans(from: Long, to: Long): List<GlucoseDayBlockSpan> = generateSequence(from / (6 * hour)) { it + 1 }
        .takeWhile { it * 6 * hour < to }
        .map { GlucoseDayBlockSpan(GlucoseDayBlock.entries[(it % 4).toInt()], maxOf(from, it * 6 * hour), minOf(to, (it + 1) * 6 * hour)) }
        .toList()

    private fun series(points: List<GlucoseChartPoint>, windowMs: Long = day, gaps: List<GlucoseChartGap> = emptyList(),
                       excluded: Int = 0) = GlucoseChartPresentation.Series(now - windowMs, now, points, gaps, excluded)

    private fun everyFiveMinutes(values: List<Int>) =
        values.mapIndexed { i, v -> GlucoseChartPoint(now - (values.size - 1 - i) * 300_000L, v) }

    private fun detail(chart: GlucoseChartPresentation.Series, with: GlucoseStatsThresholds = declared) =
        assertIs<GlucoseStatsDetail.Computed>(ComputeGlucoseStatsDetail.compute(chart, with,
            spans(chart.fromEpochMs, chart.toEpochMs)))

    private fun detail(values: List<Int>, with: GlucoseStatsThresholds = declared) = detail(series(everyFiveMinutes(values)), with)

    private fun cv(vararg values: Int) =
        assertIs<GlucoseVariability.Computed>(ComputeGlucoseStatsDetail.variability(values.toList())).percent

    @Test fun belowLevel2CountsStrictlyBelow54WithItsShare() {
        // 53 counts and 54 does not: 1 of 3 is 33.3 %.
        assertEquals(GlucoseStatsPortion(1, 33.3), detail(listOf(53, 54, 120)).belowLevel2)
        // 1 of 16 is 6.25 %, a tie that goes to the even tenth, and 3 of 16 is 18.75 %.
        assertEquals(GlucoseStatsPortion(1, 6.2), detail(List(15) { 100 } + 40).belowLevel2)
        assertEquals(GlucoseStatsPortion(3, 18.8), detail(List(13) { 100 } + listOf(40, 45, 50)).belowLevel2)
        // It needs no declared limit, and none is born from it.
        val undeclared = detail(listOf(53, 54, 120), GlucoseStatsThresholds.NONE)
        assertEquals(GlucoseStatsPortion(1, 33.3), undeclared.belowLevel2)
        assertEquals(GlucoseRangeBreakdown.NotDeclared, undeclared.range)
        assertFalse(undeclared.usableForTreatment)
        assertEquals(GlucoseStatsDetailRules.RULE_VERSION, undeclared.ruleVersion)
    }

    @Test fun variabilityIsTheSampleDeviationOverTheMean() {
        assertEquals(10.0, cv(90, 100, 110)) // s = sqrt(200 / 2) = 10, mean 100
        assertEquals(47.1, cv(100, 200)) // s = 70.71, mean 150: 47.14 %
        assertEquals(20.0, cv(80, 100, 120)) // s = sqrt(800 / 2) = 20, mean 100
        // The population deviation would give 8.2, 33.3 and 16.3.
        assertEquals(6.2, cv(150, 160, 170)) // 10 / 160 = 6.25 %, a tie to the even tenth
        assertEquals(18.8, cv(130, 160, 190)) // 30 / 160 = 18.75 %, a tie to the even tenth
        assertEquals(0.0, cv(120, 120, 120, 120))
        assertEquals(0.0, cv(400, 400))
        assertEquals(115.7, cv(40, 400)) // s = 254.558, mean 220: 115.7 %
        assertEquals(GlucoseVariability.NeedsTwoReadings, ComputeGlucoseStatsDetail.variability(listOf(120)))
    }

    @Test fun theIndicatorIsTheTableOfItsPublication() {
        // Table of https://doi.org/10.2337/dc18-1581, mean glucose in mg/dL to GMI in %.
        mapOf(100 to 5.7, 125 to 6.3, 150 to 6.9, 175 to 7.5, 200 to 8.1, 225 to 8.7, 250 to 9.3, 275 to 9.9, 300 to 10.5,
            350 to 11.7).forEach { (mean, percent) -> assertEquals(percent, ComputeGlucoseStatsDetail.gmiPercent(mean.toLong(), 1), "$mean") }
        // 0.02392 × 16750 / 299 = 1.34 and 0.02392 × 18000 / 299 = 1.44: ties at 4.65 and 4.75, to the even tenth.
        assertEquals(4.6, ComputeGlucoseStatsDetail.gmiPercent(16_750L, 299))
        assertEquals(4.8, ComputeGlucoseStatsDetail.gmiPercent(18_000L, 299))
        // The mean is not rounded first: 152.5 gives 6.9578 (7.0), and its rounded 152 would give 6.9458 (6.9).
        assertEquals(7.0, ComputeGlucoseStatsDetail.gmiPercent(305L, 2))
        assertEquals(6.9, ComputeGlucoseStatsDetail.gmiPercent(152L, 1))
    }

    @Test fun theIndicatorNeedsFourteenDaysWithSeventyPercentCovered() {
        val points = everyFiveMinutes(List(10) { 150 })
        fun indicator(window: GlucoseStatsWindow, gapMs: Long): GlucoseManagementIndicator {
            val from = now - window.windowMs
            return detail(series(points, window.windowMs, if (gapMs == 0L) emptyList() else listOf(GlucoseChartGap(from, from + gapMs))))
                .managementIndicator
        }
        assertEquals(GlucoseManagementIndicator.PeriodTooShort(day), indicator(GlucoseStatsWindow.DAY, 0L))
        assertEquals(GlucoseManagementIndicator.PeriodTooShort(7 * day), indicator(GlucoseStatsWindow.WEEK, 0L))
        assertEquals(GlucoseManagementIndicator.Computed(6.9), indicator(GlucoseStatsWindow.TWO_WEEKS, 0L))
        assertEquals(GlucoseManagementIndicator.Computed(6.9), indicator(GlucoseStatsWindow.MONTH, 0L))
        // Exactly 30 % of 14 days without readings is enough; one millisecond more is not.
        val limit = 14 * day * 3 / 10
        assertEquals(GlucoseManagementIndicator.Computed(6.9), indicator(GlucoseStatsWindow.TWO_WEEKS, limit))
        assertEquals(GlucoseManagementIndicator.NotEnoughCoverage(14 * day, 699), indicator(GlucoseStatsWindow.TWO_WEEKS, limit + 1))
        // Fourteen full days are not 70 % of thirty.
        assertEquals(GlucoseManagementIndicator.NotEnoughCoverage(30 * day, 466), indicator(GlucoseStatsWindow.MONTH, 16 * day))
    }

    @Test fun thePartsOfTheRangeHoldEveryReadingOnce() {
        val values = listOf(53, 54, 69, 70, 180, 181, 250, 251)
        val range = assertIs<GlucoseRangeBreakdown.Declared>(detail(values).range)
        assertEquals(listOf(
            GlucoseRangeShare(GlucoseRangePart.VERY_LOW, null, 53, GlucoseStatsPortion(1, 12.5)),
            GlucoseRangeShare(GlucoseRangePart.LOW, 54, 69, GlucoseStatsPortion(2, 25.0)),
            GlucoseRangeShare(GlucoseRangePart.IN_RANGE, 70, 180, GlucoseStatsPortion(2, 25.0)),
            GlucoseRangeShare(GlucoseRangePart.HIGH, 181, 250, GlucoseStatsPortion(2, 25.0)),
            GlucoseRangeShare(GlucoseRangePart.VERY_HIGH, 251, null, GlucoseStatsPortion(1, 12.5)),
        ), range.parts)
        assertEquals(GlucoseStatsPortion(3, 37.5), range.below)
        assertEquals(GlucoseStatsPortion(2, 25.0), range.inRange)
        assertEquals(GlucoseStatsPortion(3, 37.5), range.above)
        // Whatever limits are declared, the parts follow one another and count each reading once.
        for ((low, high, veryHigh) in listOf(Triple(70, 180, null), Triple(70, 180, 180), Triple(70, 180, 100), Triple(54, 140, 250),
            Triple(50, 140, 250), Triple(40, 52, 60), Triple(55, 180, 181))) {
            val parts = assertIs<GlucoseRangeBreakdown.Declared>(detail(values, thresholds(low, high, veryHigh)).range).parts
            assertEquals(values.size, parts.sumOf { it.portion.count }, "$low $high $veryHigh")
            assertEquals(null, parts.first().fromMgDl)
            assertEquals(null, parts.last().toMgDl)
            parts.zipWithNext().forEach { (below, above) -> assertEquals(requireNotNull(below.toMgDl) + 1, above.fromMgDl) }
        }
    }

    @Test fun aRangeThatStartsAtOrBelow54HasNoPartOfLevel2() {
        val from50 = assertIs<GlucoseRangeBreakdown.Declared>(detail(listOf(49, 50, 53, 54), thresholds(50, 180, null)).range)
        assertEquals(listOf(GlucoseRangePart.VERY_LOW, GlucoseRangePart.IN_RANGE, GlucoseRangePart.HIGH), from50.parts.map { it.part })
        assertEquals(49, from50.parts.first().toMgDl)
        assertEquals(GlucoseStatsPortion(1, 25.0), from50.below)
        // A very high limit inside the range is the user's choice, but it is no part of the bar.
        val inside = assertIs<GlucoseRangeBreakdown.Declared>(detail(listOf(100, 200), thresholds(70, 180, 150)).range)
        assertEquals(GlucoseRangeShare(GlucoseRangePart.HIGH, 181, null, GlucoseStatsPortion(1, 50.0)), inside.parts.last())
    }

    @Test fun eachBlockHasItsOwnFiguresAndOneWithoutReadingsHasNone() {
        val from = now - day // midnight: the four blocks in order
        val points = listOf(
            GlucoseChartPoint(from, 50), GlucoseChartPoint(from + 6 * hour - 1, 61), // night
            GlucoseChartPoint(from + 6 * hour, 100), // the instant of 06:00 is already morning
            GlucoseChartPoint(from + 18 * hour, 200), GlucoseChartPoint(now, 101), // the last instant is evening
        )
        val gaps = listOf(GlucoseChartGap(from + 3 * hour, from + 6 * hour - 1), GlucoseChartGap(from + 7 * hour, from + 18 * hour))
        val blocks = detail(series(points, gaps = gaps)).blocks
        assertEquals(GlucoseDayBlock.entries.toList(), blocks.map { it.block })
        val night = assertIs<GlucoseDayBlockStatistics.Computed>(blocks[0])
        assertEquals(2, night.readings)
        assertEquals(56.0, night.meanMgDl) // 55.5, a tie to the even number
        assertEquals(GlucoseStatsPortion(1, 50.0), night.belowLevel2)
        assertEquals(GlucoseStatsPortion(2, 100.0), assertIs<GlucoseRangeBreakdown.Declared>(night.range).below)
        assertEquals(GlucoseStatsCoverage(6 * hour, 3 * hour - 1, 1), night.coverage)
        val morning = assertIs<GlucoseDayBlockStatistics.Computed>(blocks[1])
        assertEquals(1, morning.readings)
        assertEquals(GlucoseStatsCoverage(6 * hour, 5 * hour, 1), morning.coverage) // the gap goes on into the afternoon
        assertEquals(GlucoseDayBlockStatistics.NoReadings(GlucoseDayBlock.AFTERNOON), blocks[2])
        val evening = assertIs<GlucoseDayBlockStatistics.Computed>(blocks[3])
        assertEquals(2, evening.readings)
        assertEquals(150.0, evening.meanMgDl) // 150.5, a tie to the even number
        assertEquals(GlucoseStatsCoverage(6 * hour, 0L, 0), evening.coverage)
        // Without a declared range the block keeps the figures that need none.
        val undeclared = assertIs<GlucoseDayBlockStatistics.Computed>(detail(series(points, gaps = gaps), GlucoseStatsThresholds.NONE).blocks[0])
        assertEquals(GlucoseRangeBreakdown.NotDeclared, undeclared.range)
        assertEquals(GlucoseStatsPortion(1, 50.0), undeclared.belowLevel2)
    }

    @Test fun aBlockAddsUpItsStretchesOfEveryDay() {
        // 36 h from noon: afternoon and evening twice, night and morning once.
        val from = now - 36 * hour
        val points = (0 until 36).map { GlucoseChartPoint(from + it * hour, 100 + it) }
        val blocks = detail(series(points, 36 * hour)).blocks.map { assertIs<GlucoseDayBlockStatistics.Computed>(it) }
        assertEquals(listOf(6, 6, 12, 12), blocks.map { it.readings })
        assertEquals(listOf(6, 6, 12, 12), blocks.map { (it.coverage.windowMs / hour).toInt() })
        assertEquals(36, blocks.sumOf { it.readings })
        // 12 to 17 h of the first day are 100..105, and of the second 124..129: mean 114.5, a tie to the even number.
        assertEquals(114.0, blocks[GlucoseDayBlock.AFTERNOON.ordinal].meanMgDl)
    }

    @Test fun aReadingAFractionOfASecondBeforeThePeriodIsInItsFirstBlock() {
        // The presentation reads whole seconds: with a period that starts at x.600, a reading at x.000 is shown.
        val chart = GlucoseChartPresentation.Series(now - day + 600L, now + 600L, listOf(GlucoseChartPoint(now - day, 90)), emptyList(), 0)
        assertEquals(1, assertIs<GlucoseDayBlockStatistics.Computed>(detail(chart).blocks[0]).readings)
    }

    @Test fun oneReadingGivesItsFiguresAndNoVariability() {
        val one = detail(listOf(53))
        assertEquals(1, one.readings)
        assertEquals(GlucoseStatsPortion(1, 100.0), one.belowLevel2)
        assertEquals(GlucoseVariability.NeedsTwoReadings, one.variability)
    }

    @Test fun withoutReadingsThereIsNoFigure() {
        val empty = series(emptyList(), gaps = listOf(GlucoseChartGap(now - day, now)), excluded = 3)
        assertEquals(GlucoseStatsDetail.NoFigures, ComputeGlucoseStatsDetail.compute(empty, declared, spans(now - day, now)))
        assertEquals(GlucoseStatsDetail.NoFigures, ComputeGlucoseStatsDetail.compute(
            GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, null), declared, emptyList()))
    }

    @Test fun repeatedReadingsStayOutAsInTheOtherFigures() {
        val tx = TransmitterFingerprint("ab12cd34" + "0".repeat(56))
        fun measured(id: String, atSeconds: Long, value: Int, conflictOf: String? = null) = MeasuredReading(
            StoredReading(id, "m-$id", 0, tx, atSeconds, value, "SYNTHETIC_TREND", 7L, conflictOf), atSeconds * 1000L + 3_000L)
        val seconds = now / 1000L
        val chart = PresentGlucoseChart.present(ReceptionGate.OPEN, null, ObservationWindowRead.Loaded(ObservationWindow(
            PresentGlucoseChart.fromSeconds(now, day), seconds, listOf(measured("a", seconds - 600L, 90), measured("b", seconds - 300L, 110),
                measured("first", seconds - 900L, 50), measured("again", seconds - 900L, 300, conflictOf = "first")))), now, day)
        val figures = detail(assertIs<GlucoseChartPresentation.Series>(chart))
        assertEquals(2, figures.readings)
        assertEquals(GlucoseStatsPortion(0, 0.0), figures.belowLevel2)
        assertEquals(GlucoseVariability.Computed(14.1), figures.variability) // s = 14.142, mean 100
    }

    @Test fun spansThatDoNotCoverThePeriodAreRejected() {
        val chart = series(everyFiveMinutes(listOf(100)))
        val whole = spans(now - day, now)
        listOf(emptyList(), whole.drop(1), whole.dropLast(1), whole.filterIndexed { i, _ -> i != 1 }).forEach { spans ->
            assertFailsWith<IllegalArgumentException> { ComputeGlucoseStatsDetail.compute(chart, declared, spans) }
        }
        assertFailsWith<IllegalArgumentException> { GlucoseDayBlockSpan(GlucoseDayBlock.NIGHT, now, now) }
    }
}
