package org.bolusai.next.morning

import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalLogState
import org.bolusai.basal.BasalReminderTime
import org.bolusai.basal.MorningEventRule
import org.bolusai.basal.MorningNight
import org.bolusai.basal.MorningThresholds
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.next.ui.MorningSummaryChange
import org.bolusai.next.ui.MorningSummaryForm
import org.bolusai.next.ui.MorningSummaryText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * ADR 0061 on the JVM: the night of the phone's zone, the summary from presented readings, the daily notice with a
 * store in memory (also across a restart of the phone and a change of zone) and the texts. Synthetic data only.
 */
class MorningSummaryTest {
    private val madrid = ZoneId.of("Europe/Madrid")
    private val minute = 60_000L

    private fun at(year: Int, month: Int, day: Int, hour: Int, min: Int = 0, zone: ZoneId = madrid) =
        LocalDateTime.of(year, month, day, hour, min).atZone(zone).toInstant().toEpochMilli()

    /** Legacy's observed literals (70 mg/dL and 2 readings, 250 mg/dL and 4), declared as a user would; not a default. */
    private val legacy = MorningThresholds(MorningEventRule(70, 2), MorningEventRule(250, 4))

    private class MemoryStore(var time: BasalReminderTime? = null,
                              var thresholds: MorningThresholds = MorningThresholds.NONE) : MorningSummaryStore {
        val shown = mutableMapOf<String, Long>()
        var unreadable = false
        var closed = 0
        override fun read(): MorningSummaryRead =
            if (unreadable) MorningSummaryRead.Failed(MorningSummaryCodes.READ_FAILED) else MorningSummaryRead.Available(time, thresholds)
        override fun save(time: BasalReminderTime?, thresholds: MorningThresholds): String? {
            this.time = time; this.thresholds = thresholds; return null
        }
        override fun shownOn(day: String): Boolean? = if (unreadable) null else day in shown
        override fun markShown(day: String, atMs: Long): String? { shown[day] = atMs; return null }
        override fun close() { closed++ }
    }

    /** Readings every 5 minutes from [from] to [to], both included, with [value] at each instant. */
    private fun series(from: Long, to: Long, now: Long, value: (Long) -> Int = { 110 }): GlucoseChartPresentation.Series {
        val points = generateSequence(from) { it + 5 * minute }.takeWhile { it <= to }.map { GlucoseChartPoint(it, value(it)) }
            .toList()
        return GlucoseChartPresentation.Series(from, now, points, emptyList(), 0)
    }

    private fun checkIn(date: String, measuredAt: Long, mgDl: String = "118") =
        BasalEvent.CheckIn("c-$date", measuredAt, "test", mgDl, measuredAt, date, BasalEvent.CheckIn.SOURCE_DEXCOM)

    private fun basal(vararg checkIns: BasalEvent.CheckIn) =
        BasalLogRead.Available(BasalLogState(emptyList(), emptyList(), emptyList(), checkIns.toList()))

    // --- The night of the phone ------------------------------------------------------------------------------------

    @Test fun theLastEndedNightIsTodaysFromSixAndYesterdaysBefore() {
        val before = MorningNightWindow.lastEnded(at(2026, 12, 5, 5, 59), madrid)
        assertEquals(MorningNightWindow("2026-12-04", at(2026, 12, 4, 0), at(2026, 12, 4, 6)), before)
        val after = MorningNightWindow.lastEnded(at(2026, 12, 5, 6, 0), madrid)
        assertEquals(MorningNightWindow("2026-12-05", at(2026, 12, 5, 0), at(2026, 12, 5, 6)), after)
    }

    @Test fun theNightFollowsTheWallClockOnChangesOfTime() {
        // Summer time starts at 02:00 on 2027-03-28: the night lasts 5 hours.
        val spring = MorningNightWindow.of(java.time.LocalDate.of(2027, 3, 28), madrid)
        assertEquals(5 * 60 * minute, spring.toEpochMs - spring.fromEpochMs)
        // It ends at 03:00 on 2026-10-25: the night lasts 7 hours.
        val autumn = MorningNightWindow.of(java.time.LocalDate.of(2026, 10, 25), madrid)
        assertEquals(7 * 60 * minute, autumn.toEpochMs - autumn.fromEpochMs)
        // The same instants read in another zone are another night.
        val utc = MorningNightWindow.lastEnded(at(2026, 12, 5, 8), ZoneId.of("UTC"))
        assertEquals(at(2026, 12, 5, 0, zone = ZoneId.of("UTC")), utc.fromEpochMs)
    }

    // --- The summary from the presented readings -------------------------------------------------------------------

    @Test fun aCompleteNightIsSummarizedFromThePresentedReadings() {
        val now = at(2026, 12, 5, 8)
        val from = at(2026, 12, 5, 0)
        var asked: Pair<Long, Long>? = null
        val view = MorningSummaryReader.view(now, madrid, { at, window ->
            asked = at to window
            series(from, now, now) { if (it == from + 100 * minute || it == from + 105 * minute) 65 else 120 }
        }, basal(checkIn("2026-12-05", at(2026, 12, 5, 7, 30))), legacy)
        assertEquals(now to now - from, asked)
        val night = view.night as MorningNight.Summarized
        assertTrue(night.complete)
        assertEquals(73, night.readings)
        assertEquals(1, night.hypoEvents)
        assertEquals(65, night.minMgDl)
        assertTrue(view.wake is MorningWake.Noted)
        assertEquals(GlucoseChartPoint(now, 120), view.latest)
    }

    @Test fun anUnreadableLogKeepsItsCauseAndIsNeverAQuietNight() {
        val now = at(2026, 12, 5, 8)
        val view = MorningSummaryReader.view(now, madrid,
            { _, _ -> GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "dexcom_log.corrupt") },
            BasalLogRead.Failed("basal_log.read_failed"), legacy)
        assertEquals(MorningNight.Unread("2026-12-05", at(2026, 12, 5, 0), at(2026, 12, 5, 6), "dexcom_log.corrupt"),
            view.night)
        assertEquals(MorningWake.Unknown("basal_log.read_failed"), view.wake)
        assertNull(view.latest)
        val withoutDetail = MorningSummaryReader.view(now, madrid,
            { _, _ -> GlucoseChartPresentation.Unavailable(NoReadingCause.RECEIVER_DISABLED, null) }, basal(), legacy)
        assertEquals(NoReadingCause.RECEIVER_DISABLED.code, (withoutDetail.night as MorningNight.Unread).cause)
        val failing = MorningSummaryReader.view(now, madrid, { _, _ -> throw IllegalStateException() }, basal(), legacy)
        assertEquals(MorningSummaryCodes.READINGS_READ_FAILED, (failing.night as MorningNight.Unread).cause)
        assertEquals(MorningWake.NotNoted, failing.wake)
    }

    @Test fun aNightWithFewReadingsSaysHowManyAndWhatIsMissing() {
        val now = at(2026, 12, 5, 8)
        val from = at(2026, 12, 5, 0)
        val view = MorningSummaryReader.view(now, madrid, { _, _ -> series(from, from + 60 * minute, now) }, basal(), legacy)
        val night = view.night as MorningNight.Summarized
        assertFalse(night.complete)
        assertEquals(13, night.readings)
        val lines = MorningSummaryText.lines(view, madrid)
        assertTrue(lines.contains("Noche incompleta: 13 lecturas; faltan datos 5 h 0 min (01:00–06:00)"))
        assertTrue(lines.contains("Las cifras son solo de las lecturas que hay."))
        assertTrue(MorningSummaryText.notice(view, madrid).first.startsWith("00:00–06:00 incompleta (13 lecturas, faltan 5 h 0 min)"))
    }

    // --- The daily notice ------------------------------------------------------------------------------------------

    private fun fire(now: Long, store: MemoryStore, zone: ZoneId = madrid): Pair<Long?, List<MorningSummaryView>> {
        val shown = mutableListOf<MorningSummaryView>()
        val next = MorningSummaryDelivery.fire(now, zone, store, { thresholds ->
            MorningSummaryReader.view(now, zone, { _, _ -> series(at(2026, 12, 5, 0), now, now) }, basal(), thresholds)
        }) { shown += it }
        return next to shown
    }

    @Test fun withoutADeclaredTimeNothingIsScheduledOrShown() {
        val store = MemoryStore()
        assertNull(MorningSummaryDelivery.step(at(2026, 12, 5, 9), madrid, store))
        assertEquals(null to emptyList<MorningSummaryView>(), fire(at(2026, 12, 5, 9), store))
        store.unreadable = true
        store.time = BasalReminderTime(8 * 60)
        assertEquals(null to emptyList<MorningSummaryView>(), fire(at(2026, 12, 5, 9), store))
    }

    @Test fun atTheDeclaredTimeItIsShownOnceAndTheNextIsTomorrow() {
        val store = MemoryStore(BasalReminderTime(8 * 60))
        val (early, none) = fire(at(2026, 12, 5, 7), store)
        assertEquals(at(2026, 12, 5, 8), early)
        assertTrue(none.isEmpty())
        val (next, shown) = fire(at(2026, 12, 5, 8, 3), store)
        assertEquals(at(2026, 12, 6, 8), next)
        assertEquals(1, shown.size)
        assertEquals("2026-12-05", shown.single().night.date)
        assertEquals(mapOf("2026-12-05" to at(2026, 12, 5, 8, 3)), store.shown)
        // Another alarm the same day shows nothing.
        assertEquals(at(2026, 12, 6, 8) to emptyList<MorningSummaryView>(), fire(at(2026, 12, 5, 12), store))
    }

    @Test fun afterARestartOpeningNextShowsTheNoticeOfTheDayOnlyIfItWasNotShown() {
        // The alarm of 08:00 was lost with the restart; Next is opened at 10:00 with the same stored day.
        val store = MemoryStore(BasalReminderTime(8 * 60))
        val step = MorningSummaryDelivery.step(at(2026, 12, 5, 10), madrid, store)!!.second
        assertTrue(step.notifyNow)
        assertEquals(1, fire(at(2026, 12, 5, 10), store).second.size)
        // A second restart the same day: the store says it was shown, so the next one is tomorrow's.
        val again = MorningSummaryDelivery.step(at(2026, 12, 5, 11), madrid, store)!!.second
        assertFalse(again.notifyNow)
        assertEquals(at(2026, 12, 6, 8), again.nextAlarmMs)
        // Restarted before the time: the alarm is set again for today's time.
        val fresh = MemoryStore(BasalReminderTime(8 * 60))
        assertEquals(at(2026, 12, 5, 8), MorningSummaryDelivery.step(at(2026, 12, 5, 6, 30), madrid, fresh)!!.second.nextAlarmMs)
    }

    @Test fun aStoredDayThatCannotBeReadShowsNothing() {
        val store = object : MorningSummaryStore by MemoryStore(BasalReminderTime(8 * 60)) {
            override fun shownOn(day: String): Boolean? = null
        }
        val shown = mutableListOf<MorningSummaryView>()
        val next = MorningSummaryDelivery.fire(at(2026, 12, 5, 9), madrid, store, { error("not built") }) { shown += it }
        assertEquals(at(2026, 12, 6, 8), next)
        assertTrue(shown.isEmpty())
    }

    @Test fun theDeclaredTimeIsTheWallClockOfTheDayAndOfTheZoneOfThePhone() {
        val store = MemoryStore(BasalReminderTime(8 * 60))
        // Summer time starts on 2027-03-28: the alarm is at 08:00 of the new time.
        assertEquals(at(2027, 3, 28, 8), MorningSummaryDelivery.step(at(2027, 3, 28, 1), madrid, store)!!.second.nextAlarmMs)
        // The phone moved to New York before the alarm: it is recomputed at 08:00 there and nothing shows early.
        val newYork = ZoneId.of("America/New_York")
        val (next, shown) = fire(at(2026, 12, 5, 8), store, newYork)
        assertTrue(shown.isEmpty())
        assertEquals(at(2026, 12, 5, 8, zone = newYork), next)
    }

    // --- Texts and form --------------------------------------------------------------------------------------------

    @Test fun theScreenSaysWhatIsKnownAndHowOldTheLatestReadingIs() {
        val now = at(2026, 12, 5, 8)
        val from = at(2026, 12, 5, 0)
        val view = MorningSummaryReader.view(now, madrid, { _, _ ->
            series(from, now - 10 * minute, now) { t -> if (t in from + 200 * minute..from + 215 * minute) 260 else 140 }
        }, basal(checkIn("2026-12-05", at(2026, 12, 5, 7, 30), "131.5")), legacy)
        val lines = MorningSummaryText.lines(view, madrid)
        // The abbreviation of the day depends on the locale data of the JDK («sáb» or «sáb.»).
        assertEquals("noche del sáb 05/12, de 00:00 a 06:00", lines[0].lowercase().replace(".", ""))
        assertEquals(listOf(
            "73 lecturas, sin huecos",
            "Rango: 140–260 mg/dL",
            "Hipos: 0 (2 lecturas seguidas por debajo de 70 mg/dL)",
            "Lecturas por debajo de 70: 0",
            "Hipers: 1 (4 lecturas seguidas por encima de 250 mg/dL)",
            "Hiper persistente (> 250 mg/dL) a las 03:35",
            "Glucosa al levantarte: 131,5 mg/dL a las 07:30",
            "Última lectura: 140 mg/dL a las 07:50 (hace 10 min)",
        ), lines.drop(1))
    }

    @Test fun aNightWithoutReadingsOrUnreadSaysSoInTheNotice() {
        val now = at(2026, 12, 5, 8)
        val empty = MorningSummaryReader.view(now, madrid, { _, _ -> series(now, now - 1, now) }, basal(), legacy)
        assertEquals("Sin lecturas de Dexcom entre las 00:00 y las 06:00.", MorningSummaryText.notice(empty, madrid).first)
        assertTrue(MorningSummaryText.lines(empty, madrid).contains("Última lectura: ninguna desde las 00:00"))
        val unread = MorningSummaryReader.view(now, madrid,
            { _, _ -> GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "x") }, basal(), legacy)
        assertEquals("No se pueden leer las lecturas de Dexcom (x): no hay resumen de la noche.",
            MorningSummaryText.notice(unread, madrid).first)
    }

    @Test fun theNoticeListsThreeEventsAndHowManyMore() {
        val now = at(2026, 12, 5, 8)
        val from = at(2026, 12, 5, 0)
        // Five separate hypos: two low readings, then four normal ones.
        val view = MorningSummaryReader.view(now, madrid, { _, _ ->
            series(from, now, now) { t -> if (((t - from) / (5 * minute)) % 6 < 2 && t < from + 150 * minute) 60 else 100 }
        }, basal(), legacy)
        assertEquals(5, (view.night as MorningNight.Summarized).hypoEvents)
        val (short, long) = MorningSummaryText.notice(view, madrid)
        assertEquals("00:00–06:00 · 60–100 mg/dL · Hipos: 5 · Hipers: 0", short)
        val lines = long.lines()
        assertEquals(3, lines.count { it.startsWith("Hipo detectada") })
        assertTrue(lines.contains("… y 2 más."))
        assertTrue(lines.contains("Glucosa al levantarte: sin anotar en Basal"))
        // Nothing in the notice proposes a dose or an action.
        assertFalse(long.contains(" U") || long.contains("bolo", ignoreCase = true) || long.contains("dosis", ignoreCase = true))
    }

    @Test fun withoutDeclaredThresholdsTheEventsAreNotComputedAndTheCauseIsSaid() {
        val now = at(2026, 12, 5, 8)
        val from = at(2026, 12, 5, 0)
        val view = MorningSummaryReader.view(now, madrid, { _, _ ->
            series(from, now - 10 * minute, now) { t -> if (t in from + 200 * minute..from + 215 * minute) 260 else 60 }
        }, basal(), MorningThresholds.NONE)
        val night = view.night as MorningNight.Summarized
        assertTrue(night.events.isEmpty())
        val lines = MorningSummaryText.lines(view, madrid)
        assertEquals(listOf(
            "73 lecturas, sin huecos",
            "Rango: 60–260 mg/dL",
            "Hipos: no se calculan, falta indicar su glucosa y sus lecturas seguidas en «Aviso del resumen»",
            "Hipers: no se calculan, falta indicar su glucosa y sus lecturas seguidas en «Aviso del resumen»",
            "Glucosa al levantarte: sin anotar en Basal",
            "Última lectura: 60 mg/dL a las 07:50 (hace 10 min)",
        ), lines.drop(1))
        // No threshold appears that the user did not declare.
        assertFalse(lines.any { it.contains("70") || it.contains("250") })
        val (short, long) = MorningSummaryText.notice(view, madrid)
        assertEquals("00:00–06:00 · 60–260 mg/dL · Hipos: sin umbral · Hipers: sin umbral", short)
        assertTrue(long.lines().any { it.startsWith("Hipos: no se calculan") })
        // Only the hyper pair declared: hypos still say why, hypers are counted with the declared values.
        val onlyHyper = MorningSummaryReader.view(now, madrid, { _, _ ->
            series(from, now - 10 * minute, now) { t -> if (t in from + 200 * minute..from + 215 * minute) 260 else 60 }
        }, basal(), MorningThresholds(null, MorningEventRule(250, 4)))
        val hyperLines = MorningSummaryText.lines(onlyHyper, madrid)
        assertTrue(hyperLines.contains("Hipers: 1 (4 lecturas seguidas por encima de 250 mg/dL)"))
        assertTrue(hyperLines.any { it.startsWith("Hipos: no se calculan") })
        assertFalse(hyperLines.any { it.startsWith("Lecturas por debajo") })
    }

    @Test fun theNoticeIsBuiltWithTheStoredThresholds() {
        val store = MemoryStore(BasalReminderTime(8 * 60))
        assertNull((fire(at(2026, 12, 5, 9), store).second.single().night as MorningNight.Summarized).hypoEvents)
        val declared = MemoryStore(BasalReminderTime(8 * 60), legacy)
        assertEquals(0, (fire(at(2026, 12, 5, 9), declared).second.single().night as MorningNight.Summarized).hypoEvents)
    }

    @Test fun theFormHasNoDefaultsAndValidatesOnlyTheStructure() {
        assertEquals(MorningSummaryChange.Settings(null, MorningThresholds.NONE), MorningSummaryText.read(MorningSummaryForm("  ")))
        assertEquals(MorningSummaryChange.Settings(BasalReminderTime(8 * 60), legacy),
            MorningSummaryText.read(MorningSummaryForm("8:00", "70", "2", "250", "4")))
        assertEquals(MorningSummaryChange.Settings(null, MorningThresholds(MorningEventRule(1, 1), null)),
            MorningSummaryText.read(MorningSummaryForm("", " 1 ", "1")))
        // No «reasonable» range: any whole number above zero is accepted.
        assertEquals(MorningSummaryChange.Settings(null, MorningThresholds(null, MorningEventRule(900, 300))),
            MorningSummaryText.read(MorningSummaryForm(hyperMgDl = "900", hyperReadings = "300")))
        assertEquals(MorningSummaryChange.Invalid(MorningSummaryText.PAIR_INCOMPLETE),
            MorningSummaryText.read(MorningSummaryForm(hypoMgDl = "70")))
        assertEquals(MorningSummaryChange.Invalid(MorningSummaryText.PAIR_INCOMPLETE),
            MorningSummaryText.read(MorningSummaryForm(hyperReadings = "4")))
        for (bad in listOf("0", "-3", "7.5", "70,5", "x")) {
            assertEquals(bad, MorningSummaryChange.Invalid(MorningSummaryText.THRESHOLD_INVALID),
                MorningSummaryText.read(MorningSummaryForm(hypoMgDl = bad, hypoReadings = "2")))
        }
        assertEquals(MorningSummaryForm(), MorningSummaryText.typed(MorningSummaryRead.Available(null)))
        assertEquals(MorningSummaryForm(), MorningSummaryText.typed(null))
        assertEquals(MorningSummaryForm("08:15", "70", "2"), MorningSummaryText.typed(
            MorningSummaryRead.Available(BasalReminderTime(8 * 60 + 15), MorningThresholds(MorningEventRule(70, 2), null))))
        assertTrue(MorningSummaryText.rejected(MorningSummaryText.PAIR_INCOMPLETE).contains(MorningSummaryText.PAIR_INCOMPLETE))
    }

    @Test fun theFormAcceptsOnlyTimesFromTheEndOfTheNight() {
        assertEquals(MorningSummaryChange.Settings(BasalReminderTime(6 * 60), MorningThresholds.NONE),
            MorningSummaryText.read(MorningSummaryForm("06:00")))
        assertEquals(MorningSummaryChange.Invalid(MorningSummaryCodes.TIME_BEFORE_NIGHT_END),
            MorningSummaryText.read(MorningSummaryForm("05:59")))
        assertEquals(MorningSummaryChange.Invalid(MorningSummaryText.TIME_INVALID), MorningSummaryText.read(MorningSummaryForm("8h")))
        assertEquals("Sin aviso", MorningSummaryText.state(MorningSummaryRead.Available(null)))
        assertEquals("Aviso diario a las 08:15", MorningSummaryText.state(MorningSummaryRead.Available(BasalReminderTime(495))))
        assertEquals("Aviso no disponible (morning_summary.read_failed)",
            MorningSummaryText.state(MorningSummaryRead.Failed(MorningSummaryCodes.READ_FAILED)))
        assertTrue(MorningSummaryText.rejected(MorningSummaryCodes.TIME_BEFORE_NIGHT_END).contains("06:00"))
    }

    @Test fun durationsAreWholeMinutes() {
        assertEquals("45 min", MorningSummaryText.duration(45 * minute + 59_999))
        assertEquals("2 h 5 min", MorningSummaryText.duration(125 * minute))
    }
}
