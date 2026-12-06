package org.bolusai.dexcomg7

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs

/** ADR 0085: the hourly profile, the GMI and the shares of the clinic report. Synthetic readings only. */
class AmbulatoryGlucoseProfileTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val start = 100 * day

    /** Hour of the day in UTC: the module has no calendar, so the tests pass the simplest one. */
    private val utcHour: (Long) -> Int = { ((it % day) / hour).toInt() }

    private fun series(points: List<GlucoseChartPoint>, gaps: List<GlucoseChartGap> = emptyList()) =
        GlucoseChartPresentation.Series(start, start + 14 * day, points, gaps, 0)

    @Test fun percentilesAreTypeSevenInExactHundredths() {
        val values = listOf(100, 110, 120, 130, 200)
        // h = 4·p/100: p5 → 0.2, p25 → 1, p50 → 2, p75 → 3, p95 → 3.8.
        assertEquals(10_200L, ComputeAmbulatoryGlucoseProfile.percentileHundredths(values, 5))
        assertEquals(11_000L, ComputeAmbulatoryGlucoseProfile.percentileHundredths(values, 25))
        assertEquals(12_000L, ComputeAmbulatoryGlucoseProfile.percentileHundredths(values, 50))
        assertEquals(13_000L, ComputeAmbulatoryGlucoseProfile.percentileHundredths(values, 75))
        assertEquals(18_600L, ComputeAmbulatoryGlucoseProfile.percentileHundredths(values, 95))
        assertEquals(10_000L, ComputeAmbulatoryGlucoseProfile.percentileHundredths(values, 0))
        assertEquals(20_000L, ComputeAmbulatoryGlucoseProfile.percentileHundredths(values, 100))
        // An even count: the median is the mean of the two middle values, as type 7 gives.
        assertEquals(11_500L, ComputeAmbulatoryGlucoseProfile.percentileHundredths(listOf(100, 110, 120, 130), 50))
        // One value is every percentile.
        assertEquals(14_000L, ComputeAmbulatoryGlucoseProfile.percentileHundredths(listOf(140), 95))
        // Hundredths that are not whole: n = 8, p5 → h = 0.35.
        assertEquals(10_350L, ComputeAmbulatoryGlucoseProfile.percentileHundredths(listOf(100, 110, 120, 130, 140, 150, 160, 170), 5))
    }

    @Test fun percentilesRejectWhatTheyCannotDescribe() {
        assertFailsWith<IllegalArgumentException> { ComputeAmbulatoryGlucoseProfile.percentileHundredths(emptyList(), 50) }
        assertFailsWith<IllegalArgumentException> { ComputeAmbulatoryGlucoseProfile.percentileHundredths(listOf(1), 101) }
        assertFailsWith<IllegalArgumentException> { ComputeAmbulatoryGlucoseProfile.percentileHundredths(listOf(2, 1), 50) }
    }

    @Test fun wholeMilligramsRoundHalfToEvenOnTheExactValue() {
        assertEquals(102L, GlucosePercentile(5, 10_249).roundedMgDl)
        assertEquals(102L, GlucosePercentile(5, 10_250).roundedMgDl)
        assertEquals(104L, GlucosePercentile(5, 10_350).roundedMgDl)
        assertEquals(104L, GlucosePercentile(5, 10_351).roundedMgDl)
        assertEquals(103.5, GlucosePercentile(5, 10_350).mgDl)
    }

    @Test fun everyHourHasItsReadingsFromEveryDayAndAnHourWithoutReadingsStaysEmpty() {
        val points = (0 until 14).flatMap { d ->
            // Hour 8 every day, hour 20 only on the first two days, nothing at any other hour.
            listOf(GlucoseChartPoint(start + d * day + 8 * hour + 600_000L, 100 + d)) +
                if (d < 2) listOf(GlucoseChartPoint(start + d * day + 20 * hour, 200 + d)) else emptyList()
        }
        val profile = assertIs<AmbulatoryGlucoseProfile.Computed>(ComputeAmbulatoryGlucoseProfile.compute(series(points), utcHour))
        assertEquals(16, profile.readings)
        assertEquals((0 until 24).toList(), profile.hours.map { it.hour })
        val eight = assertIs<HourProfile.Computed>(profile.hours[8])
        assertEquals(14, eight.readings)
        assertEquals(listOf(5, 25, 50, 75, 95), eight.percentiles.map { it.percentile })
        assertEquals(10_650L, eight.median.hundredthsMgDl) // 100…113: median 106.5
        val twenty = assertIs<HourProfile.Computed>(profile.hours[20])
        assertEquals(2, twenty.readings)
        assertEquals(20_050L, twenty.median.hundredthsMgDl)
        (0 until 24).filter { it != 8 && it != 20 }.forEach { assertIs<HourProfile.NoReadings>(profile.hours[it]) }
        assertFalse(profile.usableForTreatment)
        assertEquals(AmbulatoryGlucoseProfileRules.RULE_VERSION, profile.ruleVersion)
    }

    @Test fun withoutReadingsThereIsNoProfileAndAnUnreadableLogKeepsItsCause() {
        assertIs<AmbulatoryGlucoseProfile.NoReadings>(ComputeAmbulatoryGlucoseProfile.compute(series(emptyList()), utcHour))
        val unavailable = ComputeAmbulatoryGlucoseProfile.compute(
            GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "x"), utcHour)
        assertEquals(AmbulatoryGlucoseProfile.Unavailable(NoReadingCause.LOG_UNREADABLE, "x"), unavailable)
    }

    @Test fun anHourOutsideTheDayIsRejected() {
        assertFailsWith<IllegalArgumentException> {
            ComputeAmbulatoryGlucoseProfile.compute(series(listOf(GlucoseChartPoint(start, 100))), { 24 })
        }
    }

    @Test fun theGmiIsBergenstalsFormulaOnTheExactMean() {
        val thresholds = (GlucoseStatsThresholds.of(70, 180, 250) as GlucoseStatsThresholds.Check.Valid).thresholds
        val points = listOf(150, 151).mapIndexed { i, v -> GlucoseChartPoint(start + i * 300_000L, v) }
        val stats = assertIs<GlucoseStatistics.Computed>(ComputeGlucoseStatistics.compute(series(points), thresholds))
        assertEquals(301L, stats.sumMgDl)
        assertEquals(150.0, stats.meanMgDl) // the shown mean is rounded half to even...
        val gmi = GlucoseManagementIndicator.of(stats)
        assertEquals(150.5, gmi.exactMeanMgDl) // ...the GMI uses the exact one
        assertEquals(6.9, gmi.percent) // 3.31 + 0.02392 × 150.5 = 6.90996
        assertEquals(2, gmi.readings)
        assertFalse(gmi.usableForTreatment)
        val mean154 = listOf(154).map { GlucoseChartPoint(start, it) }
        // 3.31 + 0.02392 × 154 = 6.99368 → 7.0
        assertEquals(7.0, GlucoseManagementIndicator.of(assertIs<GlucoseStatistics.Computed>(
            ComputeGlucoseStatistics.compute(series(mean154), thresholds))).percent)
    }

    @Test fun aboveTheRangeIsTheRestOfTheReadingsWithTheSameDeclaredRange() {
        val values = listOf(60, 70, 180, 181, 260)
        val points = values.mapIndexed { i, v -> GlucoseChartPoint(start + i * 300_000L, v) }
        val declared = (GlucoseStatsThresholds.of(70, 180, 250) as GlucoseStatsThresholds.Check.Valid).thresholds
        val stats = assertIs<GlucoseStatistics.Computed>(ComputeGlucoseStatistics.compute(series(points), declared))
        assertEquals(GlucoseStatsCount.Counted(180, 2), stats.aboveRange)
        assertEquals(stats.readings, assertIs<GlucoseStatsShare.Share>(stats.inRange).count +
            assertIs<GlucoseStatsCount.Counted>(stats.belowRange).count + assertIs<GlucoseStatsCount.Counted>(stats.aboveRange).count)
        val none = assertIs<GlucoseStatistics.Computed>(ComputeGlucoseStatistics.compute(series(points), GlucoseStatsThresholds.NONE))
        assertEquals(GlucoseStatsCount.NotDeclared, none.aboveRange)
    }

    @Test fun aShareIsTheTimeInRangeRule() {
        assertEquals(33.3, ComputeGlucoseStatistics.percent(1, 3))
        assertEquals(66.7, ComputeGlucoseStatistics.percent(2, 3))
        assertEquals(0.0, ComputeGlucoseStatistics.percent(0, 3))
        assertEquals(100.0, ComputeGlucoseStatistics.percent(3, 3))
        assertFailsWith<IllegalArgumentException> { ComputeGlucoseStatistics.percent(1, 0) }
        assertFailsWith<IllegalArgumentException> { ComputeGlucoseStatistics.percent(4, 3) }
    }
}
