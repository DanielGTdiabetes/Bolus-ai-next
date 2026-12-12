package org.bolusai.next

import org.bolusai.dexcomg7.GlucoseChartGap
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.GlucoseStatisticsRules
import org.bolusai.dexcomg7.GlucoseStatsWindow
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.next.stats.StatsRangeRead
import org.bolusai.next.stats.StatsRangeStore
import org.bolusai.next.stats.StatsRangeValues
import org.bolusai.next.stats.VolatileStatsRange
import org.bolusai.next.ui.GlucoseStatsModel
import org.bolusai.next.ui.GlucoseStatsText
import org.bolusai.next.ui.RangeRing
import org.bolusai.next.ui.RangeRingText
import org.bolusai.next.ui.StatsLine
import org.bolusai.next.ui.StatsRangeChange
import org.bolusai.next.ui.StatsRangeFields
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** ADR 0060: the text and the form of «Estadísticas». Synthetic readings only. */
class GlucoseStatsScreenTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val now = ZonedDateTime.of(2026, 12, 5, 10, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val day = GlucoseStatsWindow.DAY.windowMs
    private val declared = StatsRangeRead.Read(StatsRangeValues(70, 180, 250))

    /** One reading every five minutes ending now, as the chart presents them. */
    private fun chart(values: List<Int>, gaps: List<GlucoseChartGap> = emptyList(), excluded: Int = 0, windowMs: Long = day) =
        GlucoseChartPresentation.Series(now - windowMs, now,
            values.mapIndexed { i, v -> GlucoseChartPoint(now - (values.size - 1 - i) * 300_000L, v) }, gaps, excluded)

    private fun lines(chart: GlucoseChartPresentation?, range: StatsRangeRead? = declared,
                      window: GlucoseStatsWindow = GlucoseStatsWindow.DAY) = GlucoseStatsText.lines(chart, range, window, zone)

    private fun List<StatsLine>.line(key: String) = single { it.key == key }

    @Test fun everyFigureOfStatsIsShownWithWhatItCounts() {
        val shown = lines(chart(listOf(60, 150, 260)))
        assertEquals(listOf("readings", "coverage", "mean", "in_range", "below", "very_high", "extremes"), shown.map { it.key })
        assertEquals("3 lecturas de Dexcom entre el 04/12 10:00 y el 05/12 10:00", shown.line("readings").text)
        assertEquals("Cobertura completa: ningún hueco de más de 7 min sin lectura", shown.line("coverage").text)
        assertEquals("Media: 157 mg/dL", shown.line("mean").text)
        assertEquals("Tiempo en rango (70–180 mg/dL): 33,3 % (1 de 3 lecturas)", shown.line("in_range").text)
        assertEquals("Por debajo de 70 mg/dL: 1 lectura", shown.line("below").text)
        assertEquals("Por encima de 250 mg/dL: 1 lectura", shown.line("very_high").text)
        assertEquals("Mínima: 60 mg/dL · Máxima: 260 mg/dL", shown.line("extremes").text)
        assertTrue(shown.none { it.cause })
    }

    @Test fun withoutDeclaredLimitsThoseFiguresSayWhyAndTheOthersStay() {
        val shown = lines(chart(listOf(100, 200)), StatsRangeRead.Read(StatsRangeValues.NONE))
        assertEquals("Tiempo en rango: sin rango declarado; escríbelo abajo.", shown.line("in_range").text)
        assertEquals("Por debajo del rango: sin rango declarado.", shown.line("below").text)
        assertEquals("Muy altas: sin límite declarado.", shown.line("very_high").text)
        assertTrue(listOf("in_range", "below", "very_high").all { shown.line(it).cause })
        assertEquals("Media: 150 mg/dL", shown.line("mean").text)
        // No number appears where a limit is missing; no default limit is used.
        assertTrue(listOf("in_range", "below", "very_high").none { key -> shown.line(key).text.any(Char::isDigit) })
    }

    @Test fun storedLimitsThatCannotBeUsedAreNamedNotTakenAsNone() {
        val reversed = lines(chart(listOf(100)), StatsRangeRead.Read(StatsRangeValues(180, 70, null)))
        assertEquals("Tiempo en rango: los límites guardados no se pueden usar (${GlucoseStatisticsRules.RANGE_REVERSED}); " +
            "vuelve a escribirlos abajo.", reversed.line("in_range").text)
        val unreadable = lines(chart(listOf(100)), StatsRangeRead.Unreadable("stats.range.unreadable"))
        assertTrue(unreadable.line("very_high").text.contains("stats.range.unreadable"))
        assertTrue(unreadable.line("very_high").cause)
    }

    @Test fun anIncompletePeriodSaysItsCoverageAndThatTheShareIsOfTheReadingsThatExist() {
        val gaps = listOf(GlucoseChartGap(now - day, now - day + 6 * 3_600_000L), GlucoseChartGap(now - 600_000L, now))
        val shown = lines(chart(listOf(120, 130), gaps))
        assertEquals("Cobertura: 74,3 % del periodo · 2 huecos sin lecturas (6 h 10 min en total)", shown.line("coverage").text)
        assertTrue(shown.line("coverage").cause)
        assertEquals("Tiempo en rango (70–180 mg/dL): 100,0 % (2 de 2 lecturas), sobre las lecturas que hay, no sobre " +
            "todo el periodo", shown.line("in_range").text)
        val oneGap = lines(chart(listOf(120), listOf(GlucoseChartGap(now - day, now - day + 1_800_000L))))
        assertEquals("Cobertura: 97,9 % del periodo · 1 hueco sin lecturas (30 min en total)", oneGap.line("coverage").text)
    }

    @Test fun noReadingsAndUnreadableLogsGiveTheirCauseAndNoFigure() {
        val empty = lines(chart(emptyList(), listOf(GlucoseChartGap(now - day, now)), excluded = 2))
        assertEquals(listOf("empty", "excluded"), empty.map { it.key })
        assertEquals("Sin lecturas de Dexcom en las últimas 24 h: no hay estadísticas.", empty.line("empty").text)
        assertEquals("2 lecturas guardadas no se cuentan: repetidas o en conflicto en el mismo instante, fuera del " +
            "intervalo del sensor o medidas después de recibirse.", empty.line("excluded").text)
        val week = lines(chart(emptyList(), listOf(GlucoseChartGap(now - 7 * day, now)), windowMs = 7 * day),
            window = GlucoseStatsWindow.WEEK)
        assertEquals("Sin lecturas de Dexcom en los últimos 7 días: no hay estadísticas.", week.single().text)
        val unreadable = lines(GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "dexcom_observation.corrupt_storage"))
        assertEquals(listOf(StatsLine("unavailable", "No se pueden leer las lecturas de Dexcom " +
            "(dexcom_presentation.log_unreadable · dexcom_observation.corrupt_storage): no hay estadísticas.", cause = true)),
            unreadable)
        assertEquals("pending", lines(null).single().key)
    }

    @Test fun excludedReadingsAreCountedApartFromTheFigures() {
        val shown = lines(chart(listOf(150), excluded = 1))
        assertEquals("1 lectura guardada no se cuenta: repetidas o en conflicto en el mismo instante, fuera del intervalo " +
            "del sensor o medidas después de recibirse.", shown.line("excluded").text)
        assertEquals("1 lectura de Dexcom entre el 04/12 10:00 y el 05/12 10:00", shown.line("readings").text)
    }

    @Test fun theFormHasNoDefaultsAndChecksOnlyStructure() {
        assertEquals(StatsRangeFields("", "", ""), GlucoseStatsText.fields(StatsRangeRead.Read(StatsRangeValues.NONE)))
        assertEquals(StatsRangeFields("", "", ""), GlucoseStatsText.fields(StatsRangeRead.Unreadable("x")))
        assertEquals(StatsRangeFields("70", "180", ""), GlucoseStatsText.fields(StatsRangeRead.Read(StatsRangeValues(70, 180, null))))
        assertEquals(StatsRangeChange.Values(StatsRangeValues.NONE), GlucoseStatsText.read(StatsRangeFields(" ", "", "")))
        assertEquals(StatsRangeChange.Values(StatsRangeValues(80, 160, 300)),
            GlucoseStatsText.read(StatsRangeFields("80", " 160 ", "300")))
        assertEquals(StatsRangeChange.Invalid(GlucoseStatsText.NOT_WHOLE_NUMBER), GlucoseStatsText.read(StatsRangeFields("70,5", "180", "")))
        assertEquals(StatsRangeChange.Invalid(GlucoseStatsText.NOT_WHOLE_NUMBER), GlucoseStatsText.read(StatsRangeFields("-1", "180", "")))
        assertEquals(StatsRangeChange.Invalid(GlucoseStatisticsRules.RANGE_INCOMPLETE), GlucoseStatsText.read(StatsRangeFields("70", "", "")))
        assertEquals(StatsRangeChange.Invalid(GlucoseStatisticsRules.RANGE_REVERSED), GlucoseStatsText.read(StatsRangeFields("180", "70", "")))
        assertEquals(StatsRangeChange.Invalid(GlucoseStatisticsRules.THRESHOLD_NOT_POSITIVE),
            GlucoseStatsText.read(StatsRangeFields("", "", "0")))
        assertEquals("«Desde» tiene que ser menor que «hasta» (${GlucoseStatisticsRules.RANGE_REVERSED}).",
            GlucoseStatsText.rejected(GlucoseStatisticsRules.RANGE_REVERSED))
    }

    @Test fun theModelReadsThePeriodItShowsAndSavesOnlyValidLimits() {
        val asked = mutableListOf<Pair<Long, Long>>()
        val model = GlucoseStatsModel(VolatileStatsRange())
        model.load(now) { at, window -> asked += at to window; chart(listOf(100), windowMs = window) }
        assertEquals(listOf(now to day), asked)
        assertEquals(StatsRangeRead.Read(StatsRangeValues.NONE), model.range)
        model.window = GlucoseStatsWindow.MONTH
        model.load(now) { at, window -> asked += at to window; chart(listOf(100), windowMs = window) }
        assertEquals(now to 30 * day, asked.last())

        model.fields = StatsRangeFields("180", "70", "")
        assertFalse(model.save())
        assertEquals(GlucoseStatisticsRules.RANGE_REVERSED, model.rejection)
        assertEquals(StatsRangeRead.Read(StatsRangeValues.NONE), model.range)

        model.fields = StatsRangeFields("70", "180", "250")
        assertTrue(model.save())
        assertNull(model.rejection)
        assertNull(model.fields)
        assertEquals(declared, model.range)

        model.reset()
        assertEquals(GlucoseStatsWindow.DAY, model.window)
        assertNull(model.chart)
    }

    @Test fun limitsThatCannotBeStoredSaySo() {
        val failing = object : StatsRangeStore {
            override fun read(): StatsRangeRead = StatsRangeRead.Read(StatsRangeValues.NONE)
            override fun save(values: StatsRangeValues) = false
        }
        val model = GlucoseStatsModel(failing)
        model.fields = StatsRangeFields("70", "180", "")
        assertFalse(model.save())
        assertEquals(GlucoseStatsText.NOT_STORED, model.rejection)
        assertFalse(model.saved)
    }

    // ADR 0106: the ring of Inicio is the time in range of the last 24 h, or its real cause.

    @Test fun theRingIsTheTimeInRangeOfStatisticsForTheSameReadingsAndLimits() {
        val readings = chart(listOf(60, 150, 160, 260))
        val ring = RangeRingText.of(readings, declared) as RangeRing.Shown
        assertEquals(0.5, ring.share, 1e-9)
        assertEquals("50 % en rango\n24 h", ring.caption)
        // The same figure «Estadísticas» says for 24 h.
        val line = GlucoseStatsText.lines(readings, declared, GlucoseStatsWindow.DAY, zone)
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
