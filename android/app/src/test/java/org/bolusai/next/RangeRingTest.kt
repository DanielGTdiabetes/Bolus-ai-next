package org.bolusai.next

import org.bolusai.dexcomg7.GlucoseChartGap
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.GlucoseStatsWindow
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.next.stats.StatsRangeRead
import org.bolusai.next.stats.StatsRangeValues
import org.bolusai.next.ui.GlucoseStatsText
import org.bolusai.next.ui.RangeRing
import org.bolusai.next.ui.RangeRingText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** ADR 0106: the ring of Inicio is the time in range of the last 24 h, or its real cause. Synthetic readings only. */
class RangeRingTest {
    private val now = 1_796_461_200_000L
    private val day = GlucoseStatsWindow.DAY.windowMs
    private val declared = StatsRangeRead.Read(StatsRangeValues(70, 180, 250))

    private fun chart(values: List<Int>, gaps: List<GlucoseChartGap> = emptyList()) =
        GlucoseChartPresentation.Series(now - day, now,
            values.mapIndexed { i, v -> GlucoseChartPoint(now - (values.size - 1 - i) * 300_000L, v) }, gaps, 0)

    @Test fun theRingIsTheTimeInRangeOfStatisticsForTheSameReadingsAndLimits() {
        val readings = chart(listOf(60, 150, 160, 260))
        val ring = RangeRingText.of(readings, declared) as RangeRing.Shown
        assertEquals(0.5, ring.share, 1e-9)
        assertEquals("50 % en rango\n24 h", ring.caption)
        // The same figure «Estadísticas» says for 24 h.
        val line = GlucoseStatsText.lines(readings, declared, GlucoseStatsWindow.DAY, ZoneId.of("Europe/Madrid"))
            .single { it.key == "in_range" }.text
        assertTrue(line, line.startsWith("Tiempo en rango (70–180 mg/dL): 50,0 %"))
    }

    @Test fun aDayWithHolesSaysSo() {
        val ring = RangeRingText.of(chart(listOf(100, 120), listOf(GlucoseChartGap(now - day, now - 600_000L))), declared)
        assertEquals("100 % en rango\n24 h con huecos", (ring as RangeRing.Shown).caption)
    }

    @Test fun withoutAFigureTheCauseIsSaidAndNoRingIsDrawn() {
        // No default range: an undeclared one is asked for, never assumed.
        assertEquals(RangeRing.Missing("Tiempo en rango 24 h: escribe tu rango en Estadísticas"),
            RangeRingText.of(chart(listOf(100, 200)), StatsRangeRead.Read(StatsRangeValues.NONE)))
        assertEquals(RangeRing.Missing("Tiempo en rango 24 h: sin lecturas de Dexcom"),
            RangeRingText.of(chart(emptyList()), declared))
        assertEquals(RangeRing.Missing("Tiempo en rango 24 h: no se pueden leer las lecturas de Dexcom " +
            "(${NoReadingCause.LOG_UNREADABLE.code} · dexcom_log.synthetic_failure)"),
            RangeRingText.of(GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "dexcom_log.synthetic_failure"),
                declared))
        assertEquals(RangeRing.Missing("Tiempo en rango 24 h: los límites de Estadísticas no se pueden usar " +
            "(stats.range.unreadable)"),
            RangeRingText.of(chart(listOf(100)), StatsRangeRead.Unreadable("stats.range.unreadable")))
    }

    @Test fun whileTheDayIsBeingReadNothingIsShown() {
        assertNull(RangeRingText.of(null, declared))
    }
}
