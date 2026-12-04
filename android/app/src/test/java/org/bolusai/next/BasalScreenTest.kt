package org.bolusai.next

import org.bolusai.basal.BasalAppendOutcome
import org.bolusai.basal.BasalClock
import org.bolusai.basal.BasalDoseLog
import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalLogCodes
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.InMemoryBasalLog
import org.bolusai.dexcomg7.GlucoseChartGap
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.PresentGlucoseChart
import org.bolusai.next.ui.BasalChange
import org.bolusai.next.ui.BasalEditing
import org.bolusai.next.ui.BasalForm
import org.bolusai.next.ui.BasalText
import org.bolusai.next.ui.BasalView
import org.bolusai.next.ui.GlucoseChartBlock
import org.bolusai.next.ui.HistoryEditing
import org.bolusai.next.ui.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** ADR 0046: the Basal screen, its form and its 24 h chart. Synthetic doses and readings only. */
class BasalScreenTest {
    private val madrid = ZoneId.of("Europe/Madrid")
    private val utc = ZoneId.of("UTC")

    /** 2026-12-04 21:30 in Madrid (UTC+1). */
    private val now = LocalDateTime.of(2026, 12, 4, 20, 30).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val store = InMemoryBasalLog()
    private val log = BasalDoseLog(store, BasalClock { now }, "test")

    private fun loaded() = BasalText.view(log.read(), madrid, now, BasalText.PAGE) as BasalView.Loaded

    @Test fun aNewFormStartsAtNowWithoutUnits() {
        val form = BasalEditing.new("e1", now, madrid)
        assertEquals(BasalForm(null, "e1", "", "04/12/2026 21:30", ""), form)
        assertEquals(BasalChange.Invalid(BasalEditing.UNITS_INVALID), BasalEditing.read(form, null, madrid))
        assertEquals(BasalChange.Invalid(BasalEditing.UNITS_INVALID), BasalEditing.read(form.copy(units = "0"), null, madrid))
        assertEquals(BasalChange.Invalid(BasalEditing.UNITS_INVALID), BasalEditing.read(form.copy(units = "-3"), null, madrid))
    }

    @Test fun theTypedDoseTimeAndDayAreRead() {
        val form = BasalForm(null, "e1", " 18,5 ", "03/12/2026 23:15", " cena ")
        val at = LocalDateTime.of(2026, 12, 3, 22, 15).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals(BasalChange.Dose("18.5", at, "2026-12-03", "cena"), BasalEditing.read(form, null, madrid))
        // The day is the local day of the typed time, not the UTC one.
        val justAfterMidnight = BasalEditing.read(form.copy(whenText = "04/12/2026 00:30"), null, madrid) as BasalChange.Dose
        assertEquals("2026-12-04", justAfterMidnight.effectiveDate)
    }

    @Test fun anUnreadableOrAmbiguousTimeIsRejectedNeverGuessed() {
        val form = BasalForm(null, "e1", "18", "32/12/2026 10:00")
        assertEquals(BasalChange.Invalid(HistoryEditing.TIME_INVALID), BasalEditing.read(form, null, madrid))
        // 02:30 on the last Sunday of October happens twice in Madrid.
        assertEquals(BasalChange.Invalid(HistoryEditing.TIME_AMBIGUOUS),
            BasalEditing.read(form.copy(whenText = "25/10/2026 02:30"), null, madrid))
        assertEquals(BasalChange.Invalid(BasalEditing.NOTE_INVALID),
            BasalEditing.read(form.copy(whenText = "04/12/2026 10:00", note = "x".repeat(501)), null, madrid))
    }

    @Test fun aCorrectionKeepsWhatTheFormStillShowsAndDetectsNoChange() {
        val taken = now - 90_500L
        log.noteDose("b1", "18", taken, "2026-12-04", null)
        val original = (log.read() as BasalLogRead.Available).state.doses.single()
        val form = BasalEditing.edit(original, "e2", madrid)
        assertEquals(BasalForm("b1", "e2", "18", HistoryEditing.whenText(taken, madrid), ""), form)
        assertEquals(BasalChange.Unchanged, BasalEditing.read(form, original, madrid))
        // Seconds of the stored instant are kept while the time is not retyped.
        assertEquals(BasalChange.Dose("16", taken, "2026-12-04", null), BasalEditing.read(form.copy(units = "16"), original, madrid))
    }

    @Test fun theHistoryListsDaysNewestFirstWithExactTotalsAndMarks() {
        assertEquals(BasalAppendOutcome.Appended, log.noteDose("b1", "10", now - 26 * 3_600_000L, "2026-12-03", null))
        log.noteDose("b2", "8.5", now - 3_600_000L, "2026-12-04", "noche")
        log.noteDose("b3", "4", now - 1_800_000L, "2026-12-04", null)
        log.voidDose("v1", "b3")
        val b1 = (log.read() as BasalLogRead.Available).state.doses.first { it.eventId == "b1" }
        log.correctDose("b4", b1, "9", b1.takenAtEpochMs, "2026-12-03", null)
        val view = loaded()
        assertEquals("Última basal: 8,5 U · 04/12/2026 20:30", view.latest)
        assertEquals(listOf("Hoy · 8,5 U", "Ayer · 9 U"), view.days.map { it.header })
        assertEquals(listOf("21:00 · 4 U · anulada", "20:30 · 8,5 U · «noche»"), view.days[0].entries.map { it.line })
        assertEquals(listOf(false, true), view.days[0].entries.map { it.editable })
        assertEquals(listOf("19:30 · 9 U · corregida"), view.days[1].entries.map { it.line })
        assertEquals(3, view.total)
    }

    @Test fun anUnknownLogIsNeverEmptyAndAnEmptyOneSaysSo() {
        assertEquals(BasalView.Unavailable("Registro de basal no disponible (basal_log.read_pending)"),
            BasalText.view(null, madrid, now, BasalText.PAGE))
        assertEquals(BasalView.Unavailable("Registro de basal no disponible (basal_log.unavailable_in_instrumentation)"),
            BasalText.view(BasalLogRead.Failed(BasalLogCodes.UNAVAILABLE_IN_INSTRUMENTATION), madrid, now, BasalText.PAGE))
        assertEquals(BasalView.Loaded(BasalText.EMPTY, emptyList(), 0, 0), loaded())
    }

    @Test fun pagesNeverHideTheTotalOfADay() {
        repeat(3) { log.noteDose("b$it", "1", now - it * 60_000L, "2026-12-04", null) }
        val view = BasalText.view(log.read(), madrid, now, 2) as BasalView.Loaded
        assertEquals(2, view.shown)
        assertEquals(3, view.total)
        assertEquals("Hoy · 3 U", view.days.single().header)
    }

    @Test fun theLatestLineNeverShowsARate() {
        val dose = BasalEvent.Dose("b1", now, "test", "18", now, "2026-12-04")
        val line = BasalText.latest(dose, madrid)
        assertEquals("Última basal: 18 U · 04/12/2026 21:30", line)
        assertTrue("/h" !in line && "/día" !in line)
    }

    /** The chart of Basal is the one of Inicio over 24 h: labels every three whole hours and its own title. */
    @Test fun theBasalChartSpansTwentyFourHours() {
        val to = 86_400_000L * 2
        val from = to - PresentGlucoseChart.BASAL_WINDOW_MS
        val series = GlucoseChartPresentation.Series(from, to, listOf(GlucoseChartPoint(from + 3_600_000L, 110),
            GlucoseChartPoint(to, 150)), listOf(GlucoseChartGap(from + 3_600_000L, to)), 0)
        val data = GlucoseChartBlock.view(series, utc, windowMs = PresentGlucoseChart.BASAL_WINDOW_MS)
        assertEquals(UiText(R.string.glucose_chart_title, listOf(24)), data.title)
        val labels = checkNotNull(data.plot).timeTicks.map { it.label }
        assertEquals(listOf("00:00", "03:00", "06:00", "09:00", "12:00", "15:00", "18:00", "21:00", "00:00"), labels)
        // No marker and no target line: bolus_ai's 70 and 160 mg/dL lines have no approved source (ADR 0046).
        val plot = checkNotNull(data.plot)
        assertEquals(emptyList<Any>(), plot.markers)
        assertEquals(listOf("100", "150", "200"), plot.valueTicks.map { it.label })
        assertEquals(UiText(R.string.glucose_chart_empty, listOf(24)), GlucoseChartBlock.view(
            GlucoseChartPresentation.Series(from, to, emptyList(), emptyList(), 0), utc,
            windowMs = PresentGlucoseChart.BASAL_WINDOW_MS).lines.single())
    }
}
