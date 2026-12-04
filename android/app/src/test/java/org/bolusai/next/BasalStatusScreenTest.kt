package org.bolusai.next

import org.bolusai.basal.BasalClock
import org.bolusai.basal.BasalDoseLog
import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalLateDose
import org.bolusai.basal.BasalLogCodes
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalNight
import org.bolusai.basal.InMemoryBasalLog
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.next.ui.BasalLateEditing
import org.bolusai.next.ui.BasalLateForm
import org.bolusai.next.ui.BasalLateResult
import org.bolusai.next.ui.BasalNightsRead
import org.bolusai.next.ui.BasalStatusModel
import org.bolusai.next.ui.BasalStatusReader
import org.bolusai.next.ui.BasalStatusText
import org.bolusai.next.ui.BasalText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** ADR 0054: «Estado basal», the 14-day history and the late-dose calculation. Synthetic data only. */
class BasalStatusScreenTest {
    private val madrid = ZoneId.of("Europe/Madrid")

    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 1, day, hour, minute).atZone(madrid).toInstant().toEpochMilli()

    /** 2026-01-30 09:00 in Madrid. */
    private val now = at(30, 9)
    private val log = BasalDoseLog(InMemoryBasalLog(), BasalClock { now }, "test")

    private fun date(day: Int) = "2026-01-${day.toString().padStart(2, '0')}"

    private fun wake(day: Int, mgDl: String) =
        log.noteCheckIn("w$day", mgDl, at(day, 7), date(day), BasalEvent.CheckIn.SOURCE_MANUAL)

    private fun read(vararg nights: BasalNight) = BasalNightsRead.Read(nights.toList())

    @Test fun theNightsOfFourteenDaysAreReadOnceEnded() {
        val asked = mutableListOf<Pair<Long, Long>>()
        val early = at(30, 5, 30)
        val nights = BasalStatusReader.nights(early, madrid) { end, window ->
            asked += end to window
            GlucoseChartPresentation.Series(end - window, end, listOf(GlucoseChartPoint(at(17, 0), 66),
                GlucoseChartPoint(at(29, 6), 91), GlucoseChartPoint(at(30, 2), 50), GlucoseChartPoint(at(16, 3), 40)), emptyList(), 0)
        }
        // From 00:00 of the first of the 14 days; the night of today has not ended at 05:30.
        assertEquals(listOf(early to early - at(17, 0)), asked)
        assertEquals(read(BasalNight(date(17), 66, 1), BasalNight(date(29), 91, 0)), nights)
        assertEquals(BasalNightsRead.Unavailable("dexcom_storage.denied"), BasalStatusReader.nights(now, madrid) { _, _ ->
            GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "dexcom_storage.denied")
        })
    }

    @Test fun theNightsAreReadAgainOnlyWhenTheDayChangesOrTheNightEnds() {
        val model = BasalStatusModel()
        var reads = 0
        val reader = { end: Long, window: Long ->
            reads++
            GlucoseChartPresentation.Series(end - window, end, emptyList(), emptyList(), 0)
        }
        model.nights(at(30, 5), madrid, reader)
        model.nights(at(30, 5, 59), madrid, reader)
        assertEquals(1, reads)
        model.nights(at(30, 6), madrid, reader)
        model.nights(at(30, 23), madrid, reader)
        assertEquals(2, reads)
        model.nights(at(31, 0), madrid, reader)
        assertEquals(3, reads)
        model.reset()
        model.nights(at(31, 0), madrid, reader)
        assertEquals(4, reads)
    }

    @Test fun theStatusShowsLegacysFindingWithItsEvidence() {
        wake(28, "140"); wake(29, "150"); wake(30, "135.5")
        assertEquals(listOf("Revisa tu basal: glucosa al levantarte alta (media por encima de 130 mg/dL).",
            "Confianza: alta · 3 despertares y 2 noches de los últimos 3 días", "Media al levantarte: 141,8 mg/dL"),
            BasalStatusText.status(log.read(), read(BasalNight(date(29), 90, 0), BasalNight(date(30), 85, 0)), now, madrid))
        assertEquals(listOf("Revisa tu basal: una noche con hipoglucemia.",
            "Confianza: media · 3 despertares y 1 noche de los últimos 3 días", "Media al levantarte: 141,8 mg/dL"),
            BasalStatusText.status(log.read(), read(BasalNight(date(30), 61, 2)), now, madrid))
        assertEquals("Revisa tu basal: hipoglucemias nocturnas en 2 noches.", BasalStatusText.status(log.read(),
            read(BasalNight(date(29), 61, 2), BasalNight(date(30), 66, 1)), now, madrid).first())
        // A night older than the three days does not count.
        assertEquals("Confianza: baja · 3 despertares y 0 noches de los últimos 3 días",
            BasalStatusText.status(log.read(), read(BasalNight(date(27), 50, 5)), now, madrid)[1])
    }

    @Test fun withoutDataTheStatusIsNotOk() {
        wake(20, "110")
        assertEquals(listOf("Sin datos", "No hay glucosa al levantarte ni noches de Dexcom en los últimos 3 días."),
            BasalStatusText.status(log.read(), read(), now, madrid))
        wake(30, "110")
        assertEquals(listOf("Basal OK", "Confianza: baja · 1 despertar y 0 noches de los últimos 3 días",
            "Media al levantarte: 110 mg/dL"), BasalStatusText.status(log.read(), read(), now, madrid))
    }

    /** An unread Dexcom log or basal log gives its cause, never «Basal OK». */
    @Test fun unreadNightsOrLogGiveTheirCause() {
        wake(29, "110"); wake(30, "112")
        assertEquals(listOf("No se pueden leer las noches de Dexcom (dexcom_storage.denied): no se valora el estado sin ellas."),
            BasalStatusText.status(log.read(), BasalNightsRead.Unavailable("dexcom_storage.denied"), now, madrid))
        assertEquals(listOf(BasalText.unavailable(BasalLogCodes.READ_FAILED)),
            BasalStatusText.status(BasalLogRead.Failed(BasalLogCodes.READ_FAILED), read(), now, madrid))
        assertEquals(listOf(BasalText.unavailable("basal_log.read_pending")), BasalStatusText.status(null, read(), now, madrid))
        assertNull(BasalStatusText.timeline(BasalLogRead.Failed(BasalLogCodes.READ_FAILED), read(), now, madrid))
        assertNull(BasalStatusText.signal(BasalLogRead.Failed(BasalLogCodes.READ_FAILED), now, madrid))
    }

    @Test fun theNoticeNeedsTodayAndTheTwoDaysBefore() {
        wake(27, "140"); wake(28, "150"); wake(29, "160")
        assertNull(BasalStatusText.signal(log.read(), now, madrid))
        wake(30, "131")
        assertEquals(BasalStatusText.SIGNAL, BasalStatusText.signal(log.read(), now, madrid))
        // The last check-in of a day is the one that counts.
        log.noteCheckIn("w30b", "130", at(30, 8), date(30), BasalEvent.CheckIn.SOURCE_MANUAL)
        assertNull(BasalStatusText.signal(log.read(), now, madrid))
    }

    @Test fun theHistoryShowsEachDayWithTheRealStateOfItsData() {
        log.noteDose("d1", "10", at(29, 22), date(29), null)
        log.noteDose("d2", "8.5", at(29, 22, 5), date(29), null)
        wake(29, "104.5")
        val nights = read(BasalNight(date(29), 85, 0), BasalNight(date(28), 58, 3), BasalNight(date(27), 69, 1))
        val early = at(30, 5)
        val timeline = requireNotNull(BasalStatusText.timeline(log.read(), nights, early, madrid))
        val rows = BasalStatusText.rows(timeline, nights, early, madrid)
        assertEquals(14, rows.size)
        assertEquals("vie 30/01 · sin basal · sin despertar · noche sin terminar", rows[0].lowercase().replace(".", ""))
        assertTrue(rows[1], rows[1].endsWith(" 29/01 · 18,5 U · despertar 104,5 mg/dL · noche OK (mín. 85)"))
        assertTrue(rows[2], rows[2].endsWith(" · sin basal · sin despertar · noche con hipo: 3 lecturas < 70 (mín. 58)"))
        assertTrue(rows[3], rows[3].endsWith("noche con hipo: 1 lectura < 70 (mín. 69)"))
        assertTrue(rows[4], rows[4].endsWith("noche sin lecturas"))
        assertTrue(rows[13], rows[13].contains("17/01"))
        assertEquals("Días con dato: basal 1 · despertar 1 · noche 3", BasalStatusText.counters(timeline, nights))
        // Once 06:00 has passed, a night of today without readings says so.
        assertTrue(BasalStatusText.rows(timeline, nights, now, madrid)[0].endsWith("noche sin lecturas"))

        val unread = BasalNightsRead.Unavailable("dexcom_storage.denied")
        val blind = requireNotNull(BasalStatusText.timeline(log.read(), unread, now, madrid))
        assertTrue(BasalStatusText.rows(blind, unread, now, madrid).all { it.endsWith("noche no leída") })
        assertEquals("Días con dato: basal 1 · despertar 1 · noche sin leer", BasalStatusText.counters(blind, unread))
    }

    @Test fun theLateFormHasNoDefaultsAndRejectsWhatItCannotRead() {
        assertEquals(BasalLateForm("", "", null), BasalLateForm())
        assertEquals(BasalLateResult.Invalid(BasalLateEditing.TIME_INVALID), BasalLateEditing.read(BasalLateForm("", "16"), now, madrid))
        assertEquals(BasalLateResult.Invalid(BasalLateEditing.TIME_INVALID),
            BasalLateEditing.read(BasalLateForm("25:00", "16"), now, madrid))
        for (dose in listOf("", "0", "-4", "abc")) {
            assertEquals(dose, BasalLateResult.Invalid(BasalLateEditing.DOSE_INVALID),
                BasalLateEditing.read(BasalLateForm("22:00", dose), now, madrid))
        }
        assertEquals(listOf("Escribe la hora habitual como hh:mm (${BasalLateEditing.TIME_INVALID})."),
            BasalStatusText.late(BasalLateResult.Invalid(BasalLateEditing.TIME_INVALID)))
        assertEquals(emptyList<String>(), BasalStatusText.late(null))
    }

    @Test fun theLateDoseIsLegacysFromTheUsualTimeOfToday() {
        // 09:00 with a usual time of 03:00: six hours late.
        val late = BasalLateEditing.read(BasalLateForm(" 3:00 ", "16"), now, madrid) as BasalLateResult.Done
        assertEquals(BasalLateDose.Calculated(6.0, 16.0, 13.0), late.dose)
        assertEquals("13", late.unitsText)
        assertEquals(listOf("13 U", "Retraso de 6 h 0 min: 16 U menos el 18,8 % tras redondear a unidades enteras."),
            BasalStatusText.late(late))
        // Up to two hours the dose is the typed one, also with halves.
        val onTime = BasalLateEditing.read(BasalLateForm("07:30", "16,5"), now, madrid) as BasalLateResult.Done
        assertEquals("16.5", onTime.unitsText)
        assertEquals(listOf("16,5 U", "Retraso de 1 h 30 min: la dosis habitual, sin cambio."), BasalStatusText.late(onTime))
        // A result of zero units is shown but cannot be used as a dose.
        val zero = BasalLateEditing.read(BasalLateForm("00:00", "0,5"), at(30, 23), madrid) as BasalLateResult.Done
        assertEquals(0.0, (zero.dose as BasalLateDose.Calculated).adjustedU, 0.0)
        assertNull(zero.unitsText)
    }

    /** Before the usual time of today, also past midnight, the delay is unknown: nothing is calculated. */
    @Test fun beforeTheUsualTimeNothingIsCalculated() {
        val pastMidnight = BasalLateEditing.read(BasalLateForm("22:00", "16"), at(30, 0, 30), madrid) as BasalLateResult.Done
        assertEquals(BasalLateDose.BeforeUsualTime, pastMidnight.dose)
        assertEquals(LocalTime.of(22, 0), pastMidnight.usualTime)
        assertNull(pastMidnight.unitsText)
        assertEquals(listOf("Sin ajuste que calcular", "Aún no son las 22:00 de hoy. El retraso se cuenta desde la hora " +
            "habitual del mismo día; pasada la medianoche no se calcula."), BasalStatusText.late(pastMidnight))
    }
}
