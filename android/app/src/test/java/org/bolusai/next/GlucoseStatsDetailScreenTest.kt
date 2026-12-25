package org.bolusai.next

import org.bolusai.dexcomg7.GlucoseChartGap
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.GlucoseDayBlock
import org.bolusai.dexcomg7.GlucoseDayBlockSpan
import org.bolusai.dexcomg7.GlucoseStatsWindow
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.next.stats.DayBlockSpans
import org.bolusai.next.stats.StatsRangeRead
import org.bolusai.next.stats.StatsRangeValues
import org.bolusai.next.stats.VolatileStatsRange
import org.bolusai.next.ui.GlucoseStatsDetailText
import org.bolusai.next.ui.GlucoseStatsModel
import org.bolusai.next.ui.GlucoseStatsText
import org.bolusai.next.ui.RangeBarLayout
import org.bolusai.next.ui.RangeLook
import org.bolusai.next.ui.StatsBlockFigures
import org.bolusai.next.ui.StatsLine
import org.bolusai.next.ui.StatsRangeFields
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** ADR 0119: the text of the further figures of «Estadísticas», the blocks of the local day and the bar. Synthetic only. */
class GlucoseStatsDetailScreenTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val now = local(2026, 12, 25, 10)
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val declared = limits(70, 180, 250)

    private fun local(year: Int, month: Int, dayOfMonth: Int, hour: Int) =
        ZonedDateTime.of(year, month, dayOfMonth, hour, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun limits(low: Int?, high: Int?, veryHigh: Int?) = StatsRangeRead.Read(StatsRangeValues(low, high, veryHigh))

    private fun chart(values: List<Int>, window: GlucoseStatsWindow = GlucoseStatsWindow.DAY, gaps: List<GlucoseChartGap> = emptyList()) =
        GlucoseChartPresentation.Series(now - window.windowMs, now,
            values.mapIndexed { i, v -> GlucoseChartPoint(now - (values.size - 1 - i) * 300_000L, v) }, gaps, 0)

    private fun figures(chart: GlucoseChartPresentation?, range: StatsRangeRead? = declared,
                        window: GlucoseStatsWindow = GlucoseStatsWindow.DAY) = GlucoseStatsDetailText.figures(chart, range, window, zone)

    private fun List<StatsLine>.line(key: String) = single { it.key == key }

    @Test fun theNewFiguresGoNextToTheOnesThereWere() {
        val readings = chart(listOf(50, 60, 150, 260))
        val lines = figures(readings).lines
        assertEquals(listOf("readings", "coverage", "mean", "gmi", "variability", "in_range", "below", "below_54", "very_high", "extremes"),
            lines.map { it.key })
        assertEquals("Por debajo de 54 mg/dL: 25,0 % (1 de 4 lecturas)", lines.line("below_54").text)
        // Mean 130, s = sqrt((6400 + 4900 + 400 + 16900) / 3) = 97.64: 75.1 %.
        assertEquals("Variabilidad (CV): 75,1 %", lines.line("variability").text)
        assertEquals("HbA1c estimada (GMI): hacen falta 14 días con el 70 % de lecturas; este periodo es de 24 h.", lines.line("gmi").text)
        assertFalse(lines.line("gmi").cause)
        // What was there says the same.
        assertEquals(GlucoseStatsText.lines(readings, declared, GlucoseStatsWindow.DAY, zone),
            lines.filter { it.key !in setOf("gmi", "variability", "below_54") })
    }

    @Test fun theEstimatedHbA1cIsShownOnlyForASufficientPeriod() {
        fun gmi(window: GlucoseStatsWindow, holeMs: Long): StatsLine {
            val hole = if (holeMs == 0L) emptyList() else listOf(GlucoseChartGap(now - window.windowMs, now - window.windowMs + holeMs))
            return figures(chart(listOf(140, 160), window, hole), window = window).lines.line("gmi")
        }
        assertEquals(StatsLine("gmi", "HbA1c estimada (GMI): 6,9 %"), gmi(GlucoseStatsWindow.TWO_WEEKS, 0L))
        assertEquals(StatsLine("gmi", "HbA1c estimada (GMI): 6,9 %"), gmi(GlucoseStatsWindow.MONTH, 9 * day))
        assertEquals("HbA1c estimada (GMI): hacen falta 14 días con el 70 % de lecturas; este periodo es de 7 días.",
            gmi(GlucoseStatsWindow.WEEK, 0L).text)
        assertEquals(StatsLine("gmi", "HbA1c estimada (GMI): hacen falta 14 días con el 70 % de lecturas; hay 50,0 %.", cause = true),
            gmi(GlucoseStatsWindow.TWO_WEEKS, 7 * day))
        assertEquals(StatsLine("gmi", "HbA1c estimada (GMI): hace falta el 70 % de lecturas en los 30 días; hay 46,6 %.", cause = true),
            gmi(GlucoseStatsWindow.MONTH, 16 * day))
    }

    @Test fun theReferenceOfTheVariabilityGoesWithASufficientPeriodAndOneReadingHasNone() {
        assertEquals("Variabilidad (CV): 9,4 % (referencia: 36 % o menos)", // s = 14.142, mean 150: 9.43 %
            figures(chart(listOf(140, 160), GlucoseStatsWindow.TWO_WEEKS), window = GlucoseStatsWindow.TWO_WEEKS).lines.line("variability").text)
        assertEquals("Variabilidad (CV): 9,4 %", figures(chart(listOf(140, 160))).lines.line("variability").text)
        assertEquals(StatsLine("variability", "Variabilidad (CV): hace falta más de una lectura.", cause = true),
            figures(chart(listOf(140))).lines.line("variability"))
    }

    @Test fun theBarSaysEveryPartInWordsAndTheExtremesAreStriped() {
        val bar = requireNotNull(figures(chart(listOf(50, 60, 100, 100, 100, 100, 200, 260))).bar)
        assertEquals(listOf("Menos de 54: 12,5 %", "54–69: 12,5 %", "70–180: 50,0 %", "181–250: 12,5 %", "Más de 250: 12,5 %"),
            bar.parts.map { it.label })
        assertEquals("Reparto de las lecturas en mg/dL: menos de 54, 12,5 %; de 54 a 69, 12,5 %; de 70 a 180, 50,0 %; " +
            "de 181 a 250, 12,5 %; más de 250, 12,5 %.", bar.description)
        assertEquals(RangeLook.entries.toList(), bar.parts.map { it.look })
        // Two parts that share a colour never look the same.
        RangeLook.entries.groupBy { it.ink }.values.forEach { same -> assertEquals(same.size, same.map { it.striped }.distinct().size) }
        assertEquals(listOf("Menos de 54: 0,0 %", "54: 0,0 %", "55–180: 100,0 %", "Más de 180: 0,0 %"),
            requireNotNull(figures(chart(listOf(100)), limits(55, 180, null)).bar).parts.map { it.label })
    }

    @Test fun withoutADeclaredRangeThereIsNoBarAndTheBlocksSayWhy() {
        val shown = figures(chart(listOf(50, 100)), StatsRangeRead.Read(StatsRangeValues.NONE))
        assertNull(shown.bar)
        assertEquals("En rango y por debajo del rango: sin rango declarado; escríbelo abajo.", shown.blocksNote)
        assertEquals("Por debajo de 54 mg/dL: 50,0 % (1 de 2 lecturas)", shown.lines.line("below_54").text)
        val morning = shown.blocks[GlucoseDayBlock.MORNING.ordinal]
        assertEquals(listOf("mean", "below_54", "readings"), morning.lines.map { it.key })
        assertNull(morning.bar)
        val unreadable = figures(chart(listOf(50)), StatsRangeRead.Unreadable("stats.range.unreadable"))
        assertEquals("En rango y por debajo del rango: los límites guardados no se pueden usar (stats.range.unreadable); " +
            "vuelve a escribirlos abajo.", unreadable.blocksNote)
        assertNull(figures(chart(listOf(100))).blocksNote)
    }

    @Test fun aRangeFrom54SaysThatFigureOnce() {
        val shown = figures(chart(listOf(50, 100)), limits(54, 180, null))
        assertEquals("Por debajo de 54 mg/dL: 50,0 % (1 de 2 lecturas)", shown.lines.line("below_54").text)
        assertTrue(shown.lines.none { it.key == "below" })
        assertTrue(shown.blocks[GlucoseDayBlock.MORNING.ordinal].lines.none { it.key == "below" })
        val from50 = figures(chart(listOf(50, 100)), limits(50, 180, null))
        assertEquals("Por debajo de 50 mg/dL: 0 lecturas", from50.lines.line("below").text)
        assertEquals("Por debajo de 54 mg/dL: 50,0 % (1 de 2 lecturas)", from50.lines.line("below_54").text)
    }

    @Test fun eachBlockHasItsFiguresAndOneWithoutReadingsOnlySaysSo() {
        // From 10:00 to 10:00: two readings of the night, one of the morning, none of the afternoon and one of the evening.
        val chart = GlucoseChartPresentation.Series(now - day, now, listOf(
            GlucoseChartPoint(local(2026, 12, 24, 20), 200), GlucoseChartPoint(local(2026, 12, 25, 1), 50),
            GlucoseChartPoint(local(2026, 12, 25, 2), 101), GlucoseChartPoint(now, 120),
        ), listOf(GlucoseChartGap(local(2026, 12, 25, 2), local(2026, 12, 25, 5))), 0)
        val blocks = figures(chart).blocks
        assertEquals(listOf("0–6 h", "6–12 h", "12–18 h", "18–24 h"), blocks.map { it.title })
        assertEquals("De 0 a 6 horas", blocks[0].spokenTitle)
        assertEquals(listOf(
            StatsLine("mean", "Media: 76 mg/dL"),
            StatsLine("in_range", "En rango: 50,0 % · Por encima: 0,0 %"),
            StatsLine("below", "Por debajo de 70 mg/dL: 50,0 % (1 lectura)"),
            StatsLine("below_54", "Por debajo de 54 mg/dL: 50,0 % (1 lectura)"),
            StatsLine("readings", "2 lecturas · cobertura: 50,0 %"),
        ), blocks[0].lines)
        assertEquals("1 lectura · cobertura completa", blocks[1].lines.line("readings").text)
        assertEquals(StatsBlockFigures("AFTERNOON", "12–18 h", "De 12 a 18 horas",
            listOf(StatsLine("empty", "Sin lecturas de Dexcom.", cause = true)), null), blocks[2])
        assertEquals("En rango: 0,0 % · Por encima: 100,0 %", blocks[3].lines.line("in_range").text)
        assertTrue(requireNotNull(blocks[3].bar).description.startsWith("De 18 a 24 horas, reparto de las lecturas en mg/dL: menos de 54, 0,0 %;"))
    }

    @Test fun withoutReadingsOnlyTheCauseIsShown() {
        listOf(null, chart(emptyList(), gaps = listOf(GlucoseChartGap(now - day, now))),
            GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, null)).forEach { chart ->
            val shown = figures(chart)
            assertEquals(GlucoseStatsText.lines(chart, declared, GlucoseStatsWindow.DAY, zone), shown.lines)
            assertNull(shown.bar)
            assertNull(shown.blocksNote)
            assertTrue(shown.blocks.isEmpty())
        }
    }

    // The blocks of the local day.

    private fun hoursOf(date: LocalDate): Map<GlucoseDayBlock, Long> = DayBlockSpans
        .of(date.atStartOfDay(zone).toInstant().toEpochMilli(), date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(), zone)
        .associate { it.block to (it.toEpochMs - it.fromEpochMs) / hour }

    @Test fun aDayWithAClockChangeHasAShorterOrLongerNight() {
        fun day(night: Long) = mapOf(GlucoseDayBlock.NIGHT to night, GlucoseDayBlock.MORNING to 6L, GlucoseDayBlock.AFTERNOON to 6L,
            GlucoseDayBlock.EVENING to 6L)
        assertEquals(day(6), hoursOf(LocalDate.of(2026, 12, 24)))
        assertEquals(day(5), hoursOf(LocalDate.of(2026, 3, 29))) // 02:00 goes to 03:00
        assertEquals(day(7), hoursOf(LocalDate.of(2026, 10, 25))) // 03:00 goes back to 02:00
    }

    @Test fun theSpansCoverThePeriodInAnyZone() {
        val zones = listOf("Europe/Madrid", "UTC", "America/Sao_Paulo", "Australia/Lord_Howe", "Asia/Kathmandu", "Pacific/Apia")
        // Clock changes of Madrid, one at midnight of São Paulo (2018) and the day that Samoa skipped (30 December 2011).
        val ends = listOf("2026-12-25T09:12:34.567Z", "2026-04-02T10:00:00Z", "2026-11-01T10:00:00Z", "2018-11-10T10:00:00Z", "2012-01-05T10:00:00Z")
        for (name in zones) for (end in ends) for (window in GlucoseStatsWindow.entries) {
            val at = ZoneId.of(name)
            val to = Instant.parse(end).toEpochMilli()
            val spans = DayBlockSpans.of(to - window.windowMs, to, at)
            assertEquals(to - window.windowMs, spans.first().fromEpochMs)
            assertEquals(to, spans.last().toEpochMs)
            spans.zipWithNext().forEach { (before, after) -> assertEquals(before.toEpochMs, after.fromEpochMs) }
            // The clock at the start of each stretch is inside its block.
            spans.forEach { span ->
                val clock = Instant.ofEpochMilli(span.fromEpochMs).atZone(at).hour
                assertTrue("$name $end $span", clock >= span.block.fromHour && clock < span.block.toHour)
            }
        }
        // 24 h from 10:00 start and end in the morning.
        assertEquals(listOf(GlucoseDayBlock.MORNING, GlucoseDayBlock.AFTERNOON, GlucoseDayBlock.EVENING, GlucoseDayBlock.NIGHT, GlucoseDayBlock.MORNING),
            DayBlockSpans.of(now - day, now, zone).map(GlucoseDayBlockSpan::block))
    }

    @Test fun aReadingOfTheRepeatedHourIsOfTheNight() {
        val night = local(2026, 10, 25, 0)
        val end = night + day
        val points = listOf(2, 3).map { GlucoseChartPoint(night + it * hour + 1_800_000L, 100) } // 02:30 twice
        val blocks = GlucoseStatsDetailText.figures(GlucoseChartPresentation.Series(night, end, points, emptyList(), 0), declared,
            GlucoseStatsWindow.DAY, zone).blocks
        assertEquals("2 lecturas · cobertura completa", blocks[0].lines.line("readings").text)
        assertEquals("empty", blocks[1].lines.single().key)
    }

    // The bar and the screen.

    @Test fun theWidthsOfTheBarFillItInProportionAndAFewReadingsAreStillSeen() {
        assertEquals(listOf(25f, 0f, 75f), RangeBarLayout.widths(listOf(1, 0, 3), 102f, 2f, 4f))
        assertEquals(listOf(0f, 0f), RangeBarLayout.widths(listOf(0, 0), 100f, 2f, 4f))
        assertEquals(listOf(100f), RangeBarLayout.widths(listOf(7), 100f, 2f, 4f))
        val month = RangeBarLayout.widths(listOf(1, 30, 6000, 2000, 1), 300f, 2f, 4f)
        assertEquals(4f, month[0], 0f)
        assertEquals(4f, month[1], 0f)
        assertEquals(4f, month[4], 0f)
        assertEquals(3f, month[2] / month[3], 0.001f)
        assertEquals(300f - 4 * 2f, month.sum(), 0.01f)
        // Too narrow for the minimum: they share what there is.
        assertEquals(listOf(3f, 3f), RangeBarLayout.widths(listOf(1, 9), 8f, 2f, 4f))
    }

    @Test fun theBlocksGoInTwoColumnsOnlyOnAWideScreen() {
        assertEquals(1, GlucoseStatsDetailText.columns(411, 1f))
        assertEquals(2, GlucoseStatsDetailText.columns(790, 1f))
        assertEquals(1, GlucoseStatsDetailText.columns(790, 1.5f))
    }

    @Test fun theFiguresAreComputedOncePerReadAndAgainWhenTheLimitsChange() {
        val model = GlucoseStatsModel(VolatileStatsRange())
        model.load(now) { _, _ -> chart(listOf(50, 100)) }
        val first = model.figures(zone)
        assertSame(first, model.figures(zone))
        assertNull(first.bar)
        model.fields = StatsRangeFields("70", "180", "")
        assertTrue(model.save())
        val declared = model.figures(zone)
        assertNotSame(first, declared)
        assertEquals(4, requireNotNull(declared.bar).parts.size)
        assertSame(declared, model.figures(zone))
        model.load(now) { _, _ -> chart(listOf(100, 100)) }
        assertEquals("Por debajo de 54 mg/dL: 0,0 % (0 de 2 lecturas)", model.figures(zone).lines.line("below_54").text)
    }

    @Test fun aMonthOfReadingsIsComputedWhole() {
        val month = GlucoseStatsWindow.MONTH
        val shown = figures(chart(List(8_640) { 40 + it % 361 }, month), window = month)
        assertEquals("8640 lecturas", shown.lines.line("readings").text.substringBefore(" de Dexcom"))
        assertEquals(8_640, requireNotNull(shown.bar).parts.sumOf { it.count })
        assertEquals(8_640, shown.blocks.sumOf { block -> requireNotNull(block.bar).parts.sumOf { it.count } })
    }

    @Test fun noTextGivesAdvice() {
        val shown = figures(chart(listOf(50, 60, 150, 260), GlucoseStatsWindow.TWO_WEEKS), window = GlucoseStatsWindow.TWO_WEEKS)
        val texts = shown.lines.map { it.text } + shown.blocks.flatMap { block -> block.lines.map { it.text } } +
            listOfNotNull(shown.bar?.description, GlucoseStatsDetailText.BLOCKS_TITLE)
        val advice = Regex("ratio|sensibilidad|basal|insulina|sube|baja la|cambia|ajust|patr[oó]n", RegexOption.IGNORE_CASE)
        assertTrue(texts.none { advice.containsMatchIn(it) })
    }
}
