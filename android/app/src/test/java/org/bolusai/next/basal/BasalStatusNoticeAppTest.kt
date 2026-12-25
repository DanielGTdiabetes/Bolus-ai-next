package org.bolusai.next.basal

import org.bolusai.basal.BasalClock
import org.bolusai.basal.BasalDoseLog
import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalStatus
import org.bolusai.basal.BasalStatusFinding
import org.bolusai.basal.BasalStatusNoticeDecision
import org.bolusai.basal.BasalStatusNoticeEpisodes
import org.bolusai.basal.InMemoryBasalLog
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.next.ui.BasalStatusText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** ADR 0096, part 1: what the notice of «Estado basal» reads and says. Synthetic data only. */
class BasalStatusNoticeAppTest {
    private val madrid = ZoneId.of("Europe/Madrid")

    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 1, day, hour, minute).atZone(madrid).toInstant().toEpochMilli()

    private fun date(day: Int) = "2026-01-${day.toString().padStart(2, '0')}"

    private val log = BasalDoseLog(InMemoryBasalLog(), BasalClock { at(30, 9) }, "test")

    private fun wake(day: Int, mgDl: String) =
        log.noteCheckIn("w$day", mgDl, at(day, 7), date(day), BasalEvent.CheckIn.SOURCE_MANUAL)

    private fun series(now: Long, vararg points: GlucoseChartPoint) =
        GlucoseChartPresentation.Series(now - 1, now, points.toList(), emptyList(), 0)

    private fun known(input: BasalStatusNoticeInput) = input as BasalStatusNoticeInput.Known

    @Test fun beforeSixTheDayEvaluatedIsYesterdaySoNothingMovesDuringTheNight() {
        wake(27, "150"); wake(28, "160"); wake(29, "170")
        val night = at(30, 3)
        val input = known(BasalStatusNoticeReader.input(night, madrid, log.read(), series(night), NO_ZONE_CHANGE))
        assertEquals(date(29), input.day)
        assertEquals(BasalStatusFinding.WAKE_MEAN_HIGH, (input.status as BasalStatus.Assessed).finding)
        assertTrue(input.signal)
        // The readings are read from 00:00 of the first of the three days.
        assertEquals(at(27, 0), BasalStatusNoticeReader.windowStart(night, madrid))
        assertEquals(at(28, 0), BasalStatusNoticeReader.windowStart(at(30, 6), madrid))
    }

    @Test fun fromSixTheEndedNightCountsAsBasalShowsIt() {
        wake(29, "100"); wake(30, "105")
        val now = at(30, 6, 5)
        val input = known(BasalStatusNoticeReader.input(now, madrid, log.read(),
            series(now, GlucoseChartPoint(at(30, 3), 62), GlucoseChartPoint(at(29, 3), 98)), NO_ZONE_CHANGE))
        assertEquals(date(30), input.day)
        val status = input.status as BasalStatus.Assessed
        assertEquals(BasalStatusFinding.ONE_NIGHT_HYPO, status.finding)
        assertFalse(input.signal)
        assertTrue(BasalStatusNoticeEpisodes.decide(status, input.signal, null) is BasalStatusNoticeDecision.Notify)
    }

    @Test fun anUnreadableLogOrUnreadableNightsSayNothing() {
        val now = at(30, 9)
        assertEquals(BasalStatusNoticeInput.Unknown("basal_log.read_failed"), BasalStatusNoticeReader.input(now, madrid,
            BasalLogRead.Failed("basal_log.read_failed"), series(now), NO_ZONE_CHANGE))
        assertEquals(BasalStatusNoticeInput.Unknown(BasalStatusNoticeCodes.NIGHTS_UNREADABLE), BasalStatusNoticeReader.input(now,
            madrid, log.read(), GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "dexcom_storage.denied"), NO_ZONE_CHANGE))
    }

    @Test fun theNoticeNamesTheFindingAndItsEvidenceAndNeverADose() {
        wake(28, "150"); wake(29, "160"); wake(30, "171")
        val now = at(30, 9)
        val input = known(BasalStatusNoticeReader.input(now, madrid, log.read(), series(now, GlucoseChartPoint(at(30, 3), 120)), NO_ZONE_CHANGE))
        val (short, long) = BasalStatusNoticeText.notice(input.status as BasalStatus.Assessed, input.signal)
        assertEquals("Glucosa al levantarte alta: media de 160 mg/dL (por encima de 130).", short)
        assertEquals("$short 3 despertares y 1 noche de Dexcom en los últimos 3 días. ${BasalStatusText.SIGNAL}", long)
        for (text in listOf(short, long, BasalStatusNoticeText.CHANNEL_ABOUT, BasalStatusNoticeText.TITLE)) {
            assertFalse(text, Regex("\\bU\\b|unidad|dosis", RegexOption.IGNORE_CASE).containsMatchIn(text))
            assertFalse(text, Regex("bolus_ai|legacy|hermes", RegexOption.IGNORE_CASE).containsMatchIn(text))
        }
    }

    @Test fun hypoNightsAreCountedInTheText() {
        val several = BasalStatus.Assessed(BasalStatusFinding.SEVERAL_NIGHT_HYPOS,
            org.bolusai.basal.BasalStatusConfidence.MEDIUM, 1, 2, 2, 100.0)
        assertEquals("Hipoglucemias nocturnas en 2 noches de los últimos 3 días.",
            BasalStatusNoticeText.notice(several, false).first)
        assertEquals("Hipoglucemias nocturnas en 2 noches de los últimos 3 días. 1 despertar y 2 noches de Dexcom en los " +
            "últimos 3 días.", BasalStatusNoticeText.notice(several, false).second)
    }
}
