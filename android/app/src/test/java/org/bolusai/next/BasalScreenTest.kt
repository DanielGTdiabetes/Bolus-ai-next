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
import org.bolusai.basal.BasalChangeEvaluation
import org.bolusai.basal.BasalChangeVerdict
import org.bolusai.basal.BasalInsufficientReason
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.next.ui.BasalChange
import org.bolusai.next.ui.BasalCheckIns
import org.bolusai.next.ui.BasalImpact
import org.bolusai.next.ui.BasalImpactReader
import org.bolusai.next.ui.CheckInChange
import org.bolusai.next.ui.CheckInForm
import org.bolusai.next.ui.CheckInPrefill
import org.bolusai.next.ui.BasalEditing
import org.bolusai.next.ui.BasalForm
import org.bolusai.next.ui.BasalText
import org.bolusai.next.ui.BasalView
import org.bolusai.next.ui.GlucoseChartBlock
import org.bolusai.next.ui.HistoryEditing
import org.bolusai.next.ui.UiText
import org.bolusai.next.ui.WakeLookup
import org.bolusai.next.ui.WakeWithDose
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

    /** ADR 0110: the confirmation says what the log holds, with its own time. */
    @Test fun theConfirmationSaysWhatWasStored() {
        log.noteDose("b1", "18.5", now, "2026-12-04", null)
        log.noteCheckIn("w1", "112", now - 60_000L, "2026-12-04", BasalEvent.CheckIn.SOURCE_DEXCOM)
        val state = (log.read() as BasalLogRead.Available).state
        assertEquals("18,5 U · 04/12/2026 21:30", BasalText.savedLine(state.doses.single(), madrid))
        assertEquals("112 mg/dL · 04/12/2026 21:29", BasalText.savedLine(state.checkIns.single(), madrid))
    }

    /** ADR 0077: the units of the latest dose in force, never a value of the app; blank without one. */
    @Test fun aNewFormStartsWithTheUnitsOfTheLatestDoseAndNotesThemAsStored() {
        val taken = now - 24 * 3_600_000L
        log.noteDose("b1", "18.5", taken, "2026-12-03", null)
        val latest = (log.read() as BasalLogRead.Available).state.latest
        val form = BasalEditing.new("e2", now, madrid, latest)
        assertEquals(BasalForm(null, "e2", "18,5", "04/12/2026 21:30", "", latest), form)
        assertTrue(BasalEditing.showsPrefill(form))
        assertEquals("Rellenada con la última basal, del 03/12/2026 21:30. Cámbiala si hoy es otra.",
            BasalText.prefillLine(requireNotNull(latest), madrid))
        // «Guardar» notes a new dose of now with those units, exactly as they were stored.
        assertEquals(BasalChange.Dose("18.5", now, "2026-12-04", null), BasalEditing.read(form, null, madrid))
        // What is typed over them is what counts, and a cleared field is rejected as any blank one.
        val typed = form.copy(units = "20")
        assertEquals(false, BasalEditing.showsPrefill(typed))
        assertEquals(BasalChange.Dose("20", now, "2026-12-04", null), BasalEditing.read(typed, null, madrid))
        assertEquals(BasalChange.Invalid(BasalEditing.UNITS_INVALID), BasalEditing.read(form.copy(units = ""), null, madrid))
        // Without a dose in the log nothing is proposed.
        assertEquals(false, BasalEditing.showsPrefill(BasalEditing.new("e3", now, madrid, null)))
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

    /** ADR 0081: the history lists the ten newest doses and never pages; a search by dates lists its days, paged. */
    @Test fun theHistoryListsTheTenNewestAndASearchByDatesFindsTheRest() {
        val today = java.time.LocalDate.of(2026, 12, 4)
        repeat(14) { back ->
            log.noteDose("b$back", "10", now - back * 86_400_000L, today.minusDays(back.toLong()).toString(), null)
        }
        val newest = BasalText.view(log.read(), madrid, now, 1_000) as BasalView.Loaded
        assertEquals(10, newest.shown)
        assertEquals(14, newest.total)
        assertEquals(null, newest.period)
        assertTrue(!newest.pages)
        assertEquals((0 until 10).map { "b$it" }, newest.days.flatMap { it.entries }.map { it.eventId })
        assertEquals(10, BasalText.PAGE)

        val (dates, code) = HistoryEditing.dates("20/11/2026", "22/11/2026")
        assertEquals(null, code)
        val found = BasalText.view(log.read(), madrid, now, BasalText.PAGE, dates) as BasalView.Loaded
        assertEquals("Del 20/11/2026 al 22/11/2026", found.period)
        assertTrue(found.pages)
        assertEquals(listOf("b12", "b13"), found.days.flatMap { it.entries }.map { it.eventId })
        assertEquals(listOf("22/11/2026 · 10 U", "21/11/2026 · 10 U"), found.days.map { it.header })

        val wide = HistoryEditing.dates("01/11/2026", "04/12/2026").first
        val page = BasalText.view(log.read(), madrid, now, BasalText.PAGE, wide) as BasalView.Loaded
        assertEquals(10, page.shown)
        assertEquals(14, page.total)
        val empty = BasalText.view(log.read(), madrid, now, BasalText.PAGE,
            HistoryEditing.dates("01/10/2026", "02/10/2026").first) as BasalView.Loaded
        assertEquals(0, empty.total)
        assertEquals("Del 01/10/2026 al 02/10/2026", empty.period)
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

    /** ADR 0049: the check-in is Dexcom only while it still shows the reading as it came; its day is the local one. */
    @Test fun aCheckInKeepsTheReadingOrBecomesManual() {
        val measured = now - 7 * 60_000L - 12_345L
        val form = CheckInForm("w1", "112", HistoryEditing.whenText(measured, madrid), CheckInPrefill("112", measured))
        assertEquals(CheckInChange.CheckIn("112", measured, "2026-12-04", BasalEvent.CheckIn.SOURCE_DEXCOM),
            BasalCheckIns.read(form, madrid))
        val typed = BasalCheckIns.read(form.copy(value = "108,5"), madrid) as CheckInChange.CheckIn
        assertEquals("108.5" to BasalEvent.CheckIn.SOURCE_MANUAL, typed.mgDlText to typed.source)
        val early = BasalCheckIns.read(form.copy(whenText = "04/12/2026 00:20"), madrid) as CheckInChange.CheckIn
        assertEquals("2026-12-04" to BasalEvent.CheckIn.SOURCE_MANUAL, early.checkInDate to early.source)
        assertEquals(CheckInChange.Invalid(BasalCheckIns.VALUE_INVALID), BasalCheckIns.read(form.copy(value = ""), madrid))
        assertEquals(CheckInChange.Invalid(BasalCheckIns.VALUE_INVALID), BasalCheckIns.read(form.copy(value = "0"), madrid))
        assertEquals("Lectura Dexcom de las 21:22 (hace 7 min). Si la cambias, se guarda como manual.",
            BasalText.prefillLine(form.prefill, now, madrid))
        assertEquals("Sin lectura Dexcom: escribe la glucosa.", BasalText.prefillLine(null, now, madrid))
    }

    private fun dec(hour: Int, minute: Int, second: Int = 0, day: Int = 4) =
        LocalDateTime.of(2026, 12, day, hour, minute, second).atZone(madrid).toInstant().toEpochMilli()

    /** The synthetic readings of the lookups of ADR 0104, cut to the window asked for as the real reader does. */
    private val asked = mutableListOf<Pair<Long, Long>>()
    private fun readings(vararg points: GlucoseChartPoint) = { end: Long, window: Long ->
        asked += end to window
        GlucoseChartPresentation.Series(end - window, end,
            points.filter { it.measuredAtEpochMs in (end - window)..end }, emptyList(), 0) as GlucoseChartPresentation
    }

    /** ADR 0104: a time asked for brings the last reading of that day up to the end of that minute, never another day's. */
    @Test fun theReadingOfATimeIsTheLastOneOfThatDayUpToIt() {
        val log = readings(GlucoseChartPoint(dec(23, 50, day = 3), 140), GlucoseChartPoint(dec(7, 23, 10), 118),
            GlucoseChartPoint(dec(7, 28, 40), 112), GlucoseChartPoint(dec(7, 33, 10), 109))
        val found = BasalCheckIns.readingAt(dec(7, 28), "04/12/2026 07:28", madrid, log) as WakeLookup.Found
        assertEquals(CheckInPrefill("112", dec(7, 28, 40), "04/12/2026 07:28"), found.prefill)
        // The window asked for starts at 00:00 of that day and ends with the minute.
        assertEquals(dec(7, 28, 59) + 999L to dec(7, 28, 59) + 999L - dec(0, 0), asked.single())
        assertEquals(WakeLookup.NoReading, BasalCheckIns.readingAt(dec(7, 0), "04/12/2026 07:00", madrid, log))
        assertEquals(WakeLookup.Unreadable("LOG_UNREADABLE"), BasalCheckIns.readingAt(dec(7, 28), "x", madrid) { _, _ ->
            GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, null)
        })
    }

    /** ADR 0104: a new check-in shows the time of now and keeps the instant of today's latest reading. */
    @Test fun aNewCheckInStartsAtNowWithTheLatestReadingOfToday() {
        fun reading(measured: Long) = org.bolusai.dexcomg7.LatestReadingPresentation.Reading(112, measured, now - measured,
            measured + 3_000L, org.bolusai.dexcomg7.ApprovedPermissionSet("synthetic-policy", "c".repeat(64)), "ab12cd34",
            "SYNTHETIC_TREND")
        val measured = now - 7 * 60_000L
        val form = BasalCheckIns.new("w1", reading(measured), now, madrid)
        assertEquals(HistoryEditing.whenText(now, madrid) to "112", form.whenText to form.value)
        assertEquals(CheckInChange.CheckIn("112", measured, "2026-12-04", BasalEvent.CheckIn.SOURCE_DEXCOM),
            BasalCheckIns.read(form, madrid))
        // Yesterday's reading is not offered for today; without any reading the form is blank at now.
        val stale = BasalCheckIns.new("w1", reading(now - 24 * 3_600_000L), now, madrid)
        assertEquals(Triple("", null, WakeLookup.NoReading), Triple(stale.value, stale.prefill, stale.lookup))
        val none = BasalCheckIns.new("w1", null, now, madrid)
        assertEquals(Triple("", HistoryEditing.whenText(now, madrid), null), Triple(none.value, none.whenText, none.lookup))
    }

    /** ADR 0104: a forgotten check-in takes the reading of the time typed, with its own instant, as Dexcom. */
    @Test fun aRetimedCheckInTakesTheReadingOfThatTimeAndKeepsATypedValue() {
        val log = readings(GlucoseChartPoint(dec(7, 28, 40), 112), GlucoseChartPoint(dec(21, 22), 150))
        val form = CheckInForm("w1", "150", HistoryEditing.whenText(dec(21, 22), madrid), CheckInPrefill("150", dec(21, 22)))
        val retimed = BasalCheckIns.retimed(form, "04/12/2026 07:30", madrid, log)
        assertEquals("112" to null, retimed.value to retimed.lookup)
        assertEquals(CheckInChange.CheckIn("112", dec(7, 28, 40), "2026-12-04", BasalEvent.CheckIn.SOURCE_DEXCOM),
            BasalCheckIns.read(retimed, madrid))
        assertEquals("Lectura Dexcom de las 07:28 (hace 14 h 1 min). Si la cambias, se guarda como manual.",
            BasalText.prefillLine(retimed.prefill, now, madrid, retimed.lookup))
        // A time still being typed changes nothing; a time without a reading leaves the value blank with its cause.
        assertEquals(retimed.copy(whenText = "04/12/2026 07:3"), BasalCheckIns.retimed(retimed, "04/12/2026 07:3", madrid, log))
        val none = BasalCheckIns.retimed(retimed, "04/12/2026 06:00", madrid, log)
        assertEquals(Triple("", null, WakeLookup.NoReading), Triple(none.value, none.prefill, none.lookup))
        assertEquals("Sin lectura Dexcom de ese día hasta esa hora: escribe la glucosa.",
            BasalText.prefillLine(none.prefill, now, madrid, none.lookup))
        assertEquals(CheckInChange.Invalid(BasalCheckIns.VALUE_INVALID), BasalCheckIns.read(none, madrid))
        // From blank, a time with a reading fills it again; a value the user typed is never replaced.
        assertEquals("112", BasalCheckIns.retimed(none, "04/12/2026 07:30", madrid, log).value)
        val typed = BasalCheckIns.retimed(retimed.copy(value = "99"), "04/12/2026 21:30", madrid, log)
        assertEquals("99", typed.value)
        assertEquals(BasalEvent.CheckIn.SOURCE_MANUAL, (BasalCheckIns.read(typed, madrid) as CheckInChange.CheckIn).source)
    }

    /** ADR 0104: the box of «Anotar basal» notes the reading of the time of the dose, and never replaces a noted day. */
    @Test fun theDoseNotesTheWakingGlucoseOnlyWhenTheDayHasNone() {
        val log = readings(GlucoseChartPoint(dec(7, 28, 40), 112))
        assertEquals(false, BasalEditing.new("a", now, madrid).withWake)
        assertEquals(true, BasalEditing.new("a", now, madrid, withWake = true).withWake)
        val reading = BasalCheckIns.withDose("04/12/2026 07:30", madrid, this.log.read(), log) as WakeWithDose.Reading
        assertEquals("112" to dec(7, 28, 40), reading.prefill.mgDlText to reading.prefill.measuredAtEpochMs)
        assertEquals("Se anotará 112 mg/dL. Lectura Dexcom de las 07:28 (hace 14 h 1 min).",
            BasalText.withDoseLine(reading, now, madrid))
        assertEquals("Glucosa al levantarme guardada: 112 mg/dL, lectura Dexcom de las 07:28.",
            BasalText.withDoseSaved(reading, null, madrid))
        assertEquals(WakeWithDose.NoReading, BasalCheckIns.withDose("04/12/2026 07:00", madrid, this.log.read(), log))
        assertEquals("Sin lectura Dexcom de ese día hasta esa hora: solo se guardará la dosis.",
            BasalText.withDoseLine(WakeWithDose.NoReading, now, madrid))
        assertEquals(WakeWithDose.TimeUnread, BasalCheckIns.withDose("04/12/2026 7", madrid, this.log.read(), log))
        assertEquals(null, BasalText.withDoseLine(WakeWithDose.TimeUnread, now, madrid))
        // A day with a waking glucose keeps it: the log is not even asked.
        assertEquals(BasalAppendOutcome.Appended, this.log.noteCheckIn("c1", "101", dec(6, 50), "2026-12-04",
            BasalEvent.CheckIn.SOURCE_MANUAL))
        asked.clear()
        val noted = BasalCheckIns.withDose("04/12/2026 07:30", madrid, this.log.read(), log) as WakeWithDose.AlreadyNoted
        assertEquals("101", noted.checkIn.mgDlText)
        assertTrue(asked.isEmpty())
        assertEquals("Ese día ya tiene glucosa al levantarme (101 mg/dL): no se anota otra.",
            BasalText.withDoseLine(noted, now, madrid))
    }

    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 1, day, hour, minute).atZone(madrid).toInstant().toEpochMilli()

    /** Nights are 00:00–06:00 of each day in the zone of the phone, both ends included, and only once they ended. */
    @Test fun nightsAreReadBetweenMidnightAndSixOnlyOnceEnded() {
        val points = listOf(GlucoseChartPoint(at(2, 0), 65), GlucoseChartPoint(at(2, 6), 90),
            GlucoseChartPoint(at(2, 6, 5), 50), GlucoseChartPoint(at(3, 3), 110), GlucoseChartPoint(at(4, 2), 60))
        val nights = BasalImpactReader.nights("2026-01-01", "2026-01-04", points, at(4, 5, 59), madrid)
        assertEquals(listOf(org.bolusai.basal.BasalNight("2026-01-02", 65, 1), org.bolusai.basal.BasalNight("2026-01-03", 110, 0)),
            nights)
    }

    private fun weekOfDoses() {
        log.noteDose("d1", "18", at(1, 22), "2026-01-01", null)
        log.noteDose("d2", "20", at(8, 22), "2026-01-08", null)
        (1..14).forEach { day ->
            log.noteCheckIn("c$day", if (day < 8) "150" else "110", at(day, 7), "2026-01-${day.toString().padStart(2, '0')}",
                BasalEvent.CheckIn.SOURCE_MANUAL)
        }
    }

    /** The whole comparison on the phone: the change, the readings of the span and the verdict with its evidence. */
    @Test fun theImpactComparesTheDaysAroundTheChange() {
        weekOfDoses()
        val asked = mutableListOf<Pair<Long, Long>>()
        val evaluationNow = at(20, 12)
        val impact = BasalImpactReader.evaluate(log.read(), 7, evaluationNow, madrid, org.bolusai.next.basal.NO_ZONE_CHANGE) { now, window ->
            asked += now to window
            GlucoseChartPresentation.Series(now - window, now, listOf(GlucoseChartPoint(at(9, 3), 64)), emptyList(), 0)
        }
        // The readings span from 00:00 of the first day before the change.
        assertEquals(listOf(evaluationNow to evaluationNow - at(1, 0)), asked)
        val result = (impact as BasalImpact.Done).result as BasalChangeEvaluation.Evaluated
        assertEquals(BasalChangeVerdict.IMPROVED, result.verdict)
        assertEquals(1, result.after.nightHypos)
        assertEquals(listOf("Mejoría", "Bajó la inestabilidad (1 → 0).", "Cambio: 18 → 20 U al día desde el 08/01/2026",
            "Antes (7 días): 7 despertares, media 150 mg/dL, 100 % por encima de 130, 0 % por debajo de 80, 0 noches con hipo (< 70)",
            "Después (7 días): 7 despertares, media 110 mg/dL, 0 % por encima de 130, 0 % por debajo de 80, 1 noche con hipo (< 70)"),
            BasalText.impact(impact))
    }

    /** An unreadable Dexcom log or basal log compares nothing: an unread night is not a night without hypo. */
    @Test fun withoutNightsOrLogNothingIsCompared() {
        weekOfDoses()
        val unread = BasalImpactReader.evaluate(log.read(), 7, at(20, 12), madrid, org.bolusai.next.basal.NO_ZONE_CHANGE) { _, _ ->
            GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "dexcom_storage.denied")
        }
        assertEquals(BasalImpact.NightsUnavailable("dexcom_storage.denied"), unread)
        assertEquals(listOf("No se pueden leer las noches de Dexcom (dexcom_storage.denied): no se compara sin ellas."),
            BasalText.impact(unread))
        assertEquals(BasalImpact.LogUnavailable(BasalLogCodes.READ_FAILED), BasalImpactReader.evaluate(
            BasalLogRead.Failed(BasalLogCodes.READ_FAILED), 7, now, madrid, org.bolusai.next.basal.NO_ZONE_CHANGE) { _, _ -> error("not read") })
    }

    /** ADR 0109: replacing the waking glucose of a day names both values with their times. */
    @Test fun replacingTheWakingGlucoseOfADayNamesBothReadings() {
        val noted = BasalEvent.CheckIn("c1", at(4, 8), "test/synthetic", "112", at(4, 7), "2026-01-04",
            BasalEvent.CheckIn.SOURCE_DEXCOM)
        assertEquals("Ese día ya tiene glucosa al levantarte: 112 mg/dL de las 07:00. ¿La sustituyes por 140,5 mg/dL de las " +
            "08:00? La dosis de basal se guarda aparte, en «Anotar basal».", BasalText.replaceWakeQuestion(noted,
            CheckInChange.CheckIn("140.5", at(4, 8), "2026-01-04", BasalEvent.CheckIn.SOURCE_MANUAL), madrid))
    }

    @Test fun aStableDoseNeedsNoReadings() {
        log.noteDose("d1", "18", at(1, 22), "2026-01-01", null)
        log.noteDose("d2", "18", at(2, 22), "2026-01-02", null)
        val impact = BasalImpactReader.evaluate(log.read(), 14, at(20, 12), madrid, org.bolusai.next.basal.NO_ZONE_CHANGE) { _, _ -> error("not read") }
        assertEquals(BasalImpact.Done(BasalChangeEvaluation.Insufficient(BasalInsufficientReason.STABLE_DOSE, null, null), 14),
            impact)
        assertEquals(listOf("Insuficiente", "Dosis estable, sin cambios recientes."), BasalText.impact(impact))
    }
}
