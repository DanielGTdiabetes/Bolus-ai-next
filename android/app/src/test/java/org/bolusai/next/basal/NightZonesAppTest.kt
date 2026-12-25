package org.bolusai.next.basal

import org.bolusai.basal.BasalAdjustment
import org.bolusai.basal.BasalClock
import org.bolusai.basal.BasalDoseLog
import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalNightZones
import org.bolusai.basal.BasalStatus
import org.bolusai.basal.InMemoryBasalLog
import org.bolusai.basal.PhoneZoneStay
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.next.ui.BasalImpact
import org.bolusai.next.ui.BasalImpactReader
import org.bolusai.next.ui.BasalNightsRead
import org.bolusai.next.ui.BasalStatusModel
import org.bolusai.next.ui.BasalStatusReader
import org.bolusai.next.ui.BasalStatusText
import org.bolusai.next.ui.BasalText
import org.bolusai.next.zone.PhoneZoneCodes
import org.bolusai.next.zone.PhoneZoneRead
import org.bolusai.next.zone.PhoneZoneStore
import org.bolusai.next.zone.PhoneZones
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** A record without any change, for the tests of the functions as they were before ADR 0123. */
internal val NO_ZONE_CHANGE = PhoneZoneRead.Available(emptyList())

/**
 * ADR 0123 in the app: «Estado basal», its notice, «Impacto cambios» and «Sugerir ajuste de la basal» after a change of
 * time zone, with the platform's own zones. Synthetic doses, readings and trips only.
 */
class NightZonesAppTest {
    private val madrid = ZoneId.of("Europe/Madrid")
    private val newYork = ZoneId.of("America/New_York")

    private fun at(zone: ZoneId, day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 1, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun date(day: Int) = "2026-01-${day.toString().padStart(2, '0')}"

    /** The record as the device store keeps it, in memory. */
    private class MemoryStore(var failRead: String? = null, var failWrite: String? = null) : PhoneZoneStore {
        val stays = mutableListOf<PhoneZoneStay>()
        var lastCheck: Long? = null
        override fun read() = failRead?.let { PhoneZoneRead.Failed(it) } ?: PhoneZoneRead.Available(stays.toList())
        override fun observe(zoneId: String, atEpochMs: Long): String? {
            failWrite?.let { return it }
            BasalNightZones.observed(stays.lastOrNull(), lastCheck, zoneId, atEpochMs)?.let(stays::add)
            lastCheck = maxOf(lastCheck ?: atEpochMs, atEpochMs)
            return null
        }
        override fun close() = Unit
    }

    private val store = MemoryStore()
    private fun observe(zone: ZoneId, at: Long) = PhoneZones.observe(store, at, zone.id)

    private val log = BasalDoseLog(InMemoryBasalLog(), BasalClock { at(madrid, 31, 9) }, "test").also { log ->
        (10..29).forEach { log.noteDose("d$it", "16", at(madrid, it, 22), date(it), null) }
    }

    private fun wake(day: Int, mgDl: String) =
        log.noteCheckIn("w$day", mgDl, at(madrid, day, 8), date(day), BasalEvent.CheckIn.SOURCE_MANUAL)

    /** A reading an hour from the 8th to [now], all 110 mg/dL but the given ones. */
    private fun series(now: Long, vararg lows: Pair<Long, Int>): GlucoseChartPresentation.Series {
        val low = lows.toMap()
        val points = generateSequence(at(madrid, 8, 0)) { it + 3_600_000L }.takeWhile { it <= now }
            .map { GlucoseChartPoint(it, low[it] ?: 110) }.toList()
        return GlucoseChartPresentation.Series(points.first().measuredAtEpochMs, now, points, emptyList(), 0)
    }

    private fun suggest(zone: ZoneId, now: Long, chart: GlucoseChartPresentation, zones: PhoneZoneRead) =
        BasalAdjustmentInputs.suggest(now, zone, log.read(), chart, zones)

    private fun status(zone: ZoneId, now: Long, chart: GlucoseChartPresentation, zones: PhoneZoneRead) =
        BasalStatusText.status(log.read(), BasalStatusReader.counted(BasalStatusReader.nights(now, zone) { _, _ -> chart }, zone, zones),
            now, zone)

    /** The defect: 10:00 in Madrid is 04:00 in New York, and the phone has just landed. */
    @Test fun aLowOfTheMorningInMadridIsNotANightLowInNewYork() {
        val low = at(madrid, 29, 10)
        assertEquals(at(newYork, 29, 4), low)
        observe(madrid, at(madrid, 20, 9)); observe(madrid, at(madrid, 29, 12))
        val now = at(newYork, 29, 15)
        val chart = series(now, low to 58)
        // As it was read before, and as it is still read without a change: «bajar 2 U».
        assertTrue(suggest(newYork, now, chart, NO_ZONE_CHANGE) is BasalAdjustment.Lower)

        val zones = observe(newYork, now)
        assertEquals(listOf("Sin calcular por cambio de zona", "Las noches pasadas en otra zona horaria y la del viaje no cuentan."),
            BasalAdjustmentText.lines(suggest(newYork, now, chart, zones)))
        assertEquals(listOf(NightZoneText.TITLE, NightZoneText.WHY), status(newYork, now, chart, zones))
        val input = BasalStatusNoticeReader.input(now, newYork, log.read(), chart, zones) as BasalStatusNoticeInput.Known
        assertEquals(BasalStatus.ZoneChanged, input.status)
    }

    @Test fun aChangeThatCouldNotBeNotedIsSeenAllTheSame() {
        observe(madrid, at(madrid, 29, 12))
        store.failWrite = PhoneZoneCodes.WRITE_FAILED
        val now = at(newYork, 29, 15)
        val chart = series(now, at(madrid, 29, 10) to 58)
        assertEquals(NightZoneText.TITLE, BasalAdjustmentText.lines(suggest(newYork, now, chart, observe(newYork, now))).first())
        assertEquals(NightZoneText.TITLE, status(newYork, now, chart, observe(newYork, now)).first())
    }

    @Test fun theFirstWholeNightInTheNewZoneCounts() {
        observe(madrid, at(madrid, 29, 12)); observe(newYork, at(newYork, 29, 15))
        val now = at(newYork, 30, 9)
        val lowNight = series(now, at(newYork, 30, 3) to 58)
        assertTrue(suggest(newYork, now, lowNight, observe(newYork, now)) is BasalAdjustment.Lower)
        assertEquals("Revisa tu basal: una noche con hipoglucemia.", status(newYork, now, lowNight, observe(newYork, now)).first())
        assertTrue(status(newYork, now, lowNight, observe(newYork, now))[1].contains("1 noche"))
        // A raise still asks for its three nights.
        (28..30).forEach { wake(it, "160") }
        assertEquals(NightZoneText.TITLE, BasalAdjustmentText.lines(suggest(newYork, now, series(now), observe(newYork, now))).first())
    }

    @Test fun backInMadridTheNightsSpentThereCountAgain() {
        observe(madrid, at(madrid, 10, 9)); observe(madrid, at(madrid, 27, 12))
        observe(newYork, at(newYork, 27, 15)); observe(newYork, at(newYork, 28, 18))
        observe(madrid, at(madrid, 29, 9))
        val now = at(madrid, 30, 9)
        val zones = observe(madrid, now) as PhoneZoneRead.Available
        val nights = (BasalStatusReader.nights(now, madrid) { _, _ -> series(now) } as BasalNightsRead.Read).nights
        assertEquals(setOf(date(28), date(29)), NightZones.uncounted(nights, madrid, zones))
        assertTrue(status(madrid, now, series(now), zones)[1].contains("1 noche"))
    }

    @Test fun parisAndTheClockChangesOfMadridAreNotAChange() {
        val paris = ZoneId.of("Europe/Paris")
        observe(madrid, at(madrid, 28, 12))
        val now = at(paris, 30, 9)
        val chart = series(now, at(madrid, 29, 3) to 60)
        assertEquals(status(madrid, now, chart, NO_ZONE_CHANGE), status(paris, now, chart, observe(paris, now)))
        // The night of 29 March 2026 has five hours in Madrid.
        val from = LocalDateTime.of(2026, 3, 29, 0, 0).atZone(madrid).toInstant().toEpochMilli()
        assertEquals(emptySet<String>(), NightZones.uncounted(listOf(org.bolusai.basal.BasalNight("2026-03-29", 100, 0)), madrid,
            PhoneZoneRead.Available(listOf(PhoneZoneStay(madrid.id, from - 1, null)))))
    }

    @Test fun anUnreadableRecordLeavesTheThreeFunctionsWithItsCause() {
        val now = at(madrid, 30, 9)
        val failed = PhoneZones.observe(MemoryStore(failRead = PhoneZoneCodes.READ_FAILED), now, madrid.id)
        val cause = "No se puede leer el registro de cambios de zona horaria (phone_zones.read_failed)."
        assertEquals(listOf(cause), status(madrid, now, series(now), failed))
        assertEquals(listOf("Sin sugerencia", cause), BasalAdjustmentText.lines(suggest(madrid, now, series(now), failed)))
        assertEquals(BasalStatusNoticeInput.Unknown(PhoneZoneCodes.READ_FAILED),
            BasalStatusNoticeReader.input(now, madrid, log.read(), series(now), failed))
        change()
        assertEquals(listOf(cause), BasalText.impact(impact(madrid, now, failed)))
        // A record that cannot even be started would miss every later change.
        assertEquals(PhoneZoneRead.Failed(PhoneZoneCodes.WRITE_FAILED),
            PhoneZones.observe(MemoryStore(failWrite = PhoneZoneCodes.WRITE_FAILED), now, madrid.id))
    }

    @Test fun theFirstRunStartsTheRecordAndReadsAsBefore() {
        val now = at(madrid, 30, 9)
        val chart = series(now, at(madrid, 30, 3) to 60)
        val zones = observe(madrid, now)
        assertEquals(PhoneZoneRead.Available(listOf(PhoneZoneStay(madrid.id, now, null))), zones)
        assertEquals(status(madrid, now, chart, NO_ZONE_CHANGE), status(madrid, now, chart, zones))
        assertEquals(suggest(madrid, now, chart, NO_ZONE_CHANGE), suggest(madrid, now, chart, zones))
        assertTrue(suggest(madrid, now, chart, zones) is BasalAdjustment.Lower)
    }

    /** The dose goes from 18 U to 16 U on the 20th, with four waking values on each side. */
    private fun change() {
        (10..19).forEach { log.noteDose("extra$it", "2", at(madrid, it, 22, 5), date(it), null) }
        (14..25).forEach { wake(it, "120") }
    }

    private fun impact(zone: ZoneId, now: Long, zones: PhoneZoneRead) =
        BasalImpactReader.evaluate(log.read(), 7, now, zone, zones) { _, _ -> series(now) }

    @Test fun theImpactIsNotComparedWithANightOfAnotherZone() {
        change()
        val now = at(madrid, 30, 9)
        observe(madrid, at(madrid, 10, 9))
        val before = impact(madrid, now, NO_ZONE_CHANGE)
        assertTrue(before is BasalImpact.Done)
        assertEquals(before, impact(madrid, now, observe(madrid, now)))
        val there = at(newYork, 30, 9)
        val lines = BasalText.impact(impact(newYork, there, observe(newYork, there)))
        assertEquals(listOf(NightZoneText.TITLE, NightZoneText.WHY), lines.take(2))
        assertTrue(lines[2], lines[2].startsWith("Cambio: 18"))
        // Back home, the nights compared were all spent there: the trip came after them.
        val back = at(madrid, 31, 20)
        assertTrue(impact(madrid, back, observe(madrid, back)) is BasalImpact.Done)
    }

    /** A copy made in Madrid and restored on a phone in New York: the readings came with the zone they belong to. */
    @Test fun aPhoneRestoredInAnotherZoneDoesNotReadTheOldNightsAsItsOwn() {
        observe(madrid, at(madrid, 10, 9)); observe(madrid, at(madrid, 28, 20))
        val now = at(newYork, 29, 15)
        assertEquals(NightZoneText.TITLE, status(newYork, now, series(now), observe(newYork, now)).first())
    }

    @Test fun theNightsKeptByTheScreenAreReadAgainInAnotherZone() {
        val model = BasalStatusModel()
        var reads = 0
        val now = at(madrid, 30, 14)
        val reader = { _: Long, _: Long -> reads++; series(now) as GlucoseChartPresentation }
        model.nights(now, madrid, reader); model.nights(now, madrid, reader)
        assertEquals(1, reads)
        model.nights(now, newYork, reader)
        assertEquals(2, reads)
    }

    @Test fun theTextsNameNoOtherProject() {
        for (text in listOf(NightZoneText.TITLE, NightZoneText.WHY, NightZoneText.unreadable("x"))) {
            assertFalse(text, Regex("bolus_ai|legacy|hermes|techne", RegexOption.IGNORE_CASE).containsMatchIn(text))
        }
    }
}
