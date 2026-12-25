package org.bolusai.basal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ADR 0123: which nights count after a change of time zone. Fixed offsets, in hours from an arbitrary origin. */
class BasalNightZonesTest {
    private val h = 3_600_000L
    private val origin = 1_000L * 24 * h

    /** Synthetic zones: MAD and PAR +1 h, NYC −5 h, SUM +1 h and +2 h from hour 27 on. */
    private fun offset(id: String, at: Long): Int? = when (id) {
        "MAD", "PAR" -> 3_600
        "NYC" -> -18_000
        "SUM" -> if (at >= origin + 27 * h) 7_200 else 3_600
        else -> null
    }

    /** The night from hour [from] to [from] + 6, read in [zone]. */
    private fun counts(from: Int, zone: String, vararg stays: PhoneZoneStay) =
        BasalNightZones.counts(origin + from * h, origin + (from + 6) * h, zone, stays.toList(), ::offset)

    private fun stay(zone: String, first: Int, previousLast: Int? = null) =
        PhoneZoneStay(zone, origin + first * h, previousLast?.let { origin + it * h })

    @Test fun withoutARecordOrWithoutAChangeEveryNightCountsAsBefore() {
        assertTrue(counts(0, "MAD"))
        assertTrue(counts(0, "MAD", stay("MAD", 100)))
        assertTrue(counts(200, "MAD", stay("MAD", 100)))
        // The two clock changes of one zone are not a change of zone.
        assertTrue(counts(24, "SUM", stay("SUM", 0)))
    }

    @Test fun nightsBeforeTheChangeAndTheOneThatTouchesItDoNotCount() {
        val record = arrayOf(stay("MAD", 0), stay("NYC", 60, 50))
        assertFalse(counts(24, "NYC", *record))
        assertFalse(counts(40, "NYC", *record))
        assertFalse(counts(55, "NYC", *record))
        // Exactly at the first check in the new zone the night still touches the interval.
        assertFalse(counts(60, "NYC", *record))
        assertTrue(counts(61, "NYC", *record))
    }

    @Test fun backHomeTheNightsSpentWholeAtHomeCountAgain() {
        val record = arrayOf(stay("MAD", 0), stay("NYC", 60, 50), stay("MAD", 200, 190))
        assertTrue(counts(43, "MAD", *record))
        assertFalse(counts(44, "MAD", *record))
        assertFalse(counts(100, "MAD", *record))
        assertFalse(counts(195, "MAD", *record))
        assertFalse(counts(200, "MAD", *record))
        assertTrue(counts(201, "MAD", *record))
    }

    @Test fun zonesWithTheSameClockThatNightAreNotAChange() {
        assertTrue(counts(47, "PAR", stay("MAD", 0), stay("PAR", 60, 50)))
        val record = arrayOf(stay("MAD", 0), stay("SUM", 60, 50))
        assertTrue(counts(20, "SUM", *record))
        // The clocks part at hour 27, in the middle of the night.
        assertFalse(counts(22, "SUM", *record))
        assertFalse(counts(30, "SUM", *record))
    }

    @Test fun aChangeNotRecordedIsSeenAgainstTheZoneOfNow() {
        assertFalse(counts(24, "NYC", stay("MAD", 0)))
        assertFalse(counts(240, "NYC", stay("MAD", 0)))
    }

    @Test fun aZoneThePlatformDoesNotKnowIsOnlyEqualToItself() {
        assertTrue(counts(24, "???", stay("???", 0)))
        assertFalse(counts(24, "MAD", stay("???", 0)))
        assertFalse(counts(24, "???", stay("MAD", 0)))
    }

    @Test fun aClockMovedBackLeavesOutEverythingBetweenBothChecks() {
        val record = arrayOf(stay("MAD", 0), stay("NYC", 50, 80))
        assertFalse(counts(70, "NYC", *record))
        assertTrue(counts(81, "NYC", *record))
        assertFalse(counts(45, "MAD", *record))
    }

    @Test fun onlyAnotherZoneAddsAStayWithTheLastCheckBeforeIt() {
        assertEquals(PhoneZoneStay("MAD", 5, null), BasalNightZones.observed(null, null, "MAD", 5))
        assertNull(BasalNightZones.observed(PhoneZoneStay("MAD", 5, null), 9, "MAD", 12))
        assertEquals(PhoneZoneStay("NYC", 12, 9), BasalNightZones.observed(PhoneZoneStay("MAD", 5, null), 9, "NYC", 12))
    }

    private val day = "2026-12-20"
    private fun d(back: Int) = BasalDays.plus(day, -back)
    private fun timeline(wakes: Map<String, Double>, nights: List<BasalNight>) =
        BasalTimelines.build(day, BasalStatusRules.STATUS_DAYS, emptyMap(), wakes, nights)

    @Test fun theStatusIsNotKnownUntilANightCounts() {
        val nights = listOf(BasalNight(d(0), 100, 0), BasalNight(d(1), 60, 3), BasalNight(d(2), 95, 0))
        val wakes = mapOf(d(0) to 100.0, d(1) to 105.0)
        assertEquals(BasalStatus.ZoneChanged, AssessBasalStatus.assess(timeline(wakes, nights), setOf(d(0), d(1), d(2))))
        val status = assertIs<BasalStatus.Assessed>(AssessBasalStatus.assess(timeline(wakes, nights), setOf(d(1), d(2))))
        assertEquals(1, status.nights)
        assertEquals(0, status.nightHypos)
        // Without readings the zone is not the cause: the status is the one of before.
        assertIs<BasalStatus.Assessed>(AssessBasalStatus.assess(timeline(wakes, emptyList()), emptySet()))
        assertEquals(BasalStatus.NoData, AssessBasalStatus.assess(timeline(emptyMap(), emptyList()), emptySet()))
    }

    @Test fun theNoticeNeitherOpensNorClosesAnEpisodeWithoutNights() {
        assertEquals(BasalStatusNoticeDecision.Quiet(null), BasalStatusNoticeEpisodes.decide(BasalStatus.ZoneChanged, true, null))
        assertEquals(BasalStatusNoticeDecision.Quiet(BasalStatusFinding.ONE_NIGHT_HYPO),
            BasalStatusNoticeEpisodes.decide(BasalStatus.ZoneChanged, false, BasalStatusFinding.ONE_NIGHT_HYPO))
        val outcome = BasalNoticeOutcomes.decide(BasalStatus.ZoneChanged, true, null,
            BasalAdjustment.Unknown(SuggestBasalAdjustment.NIGHT_OTHER_ZONE), "lower")
        assertFalse(outcome.notify)
        assertEquals("lower", outcome.openKind)
    }

    private val totals = (0 until 10).associate { d(it) to 16.0 }
    private val high = (0..2).associate { d(it) to 160.0 }
    private val rising = (0..2).map { BasalNightRise(d(it), 110, 150) }

    private fun suggest(wakes: Map<String, Double>, nights: List<BasalNight>, uncounted: Set<String>) =
        SuggestBasalAdjustment.suggest(day, totals, wakes, nights, rising, uncounted)

    @Test fun aSuggestionThatNeedsANightLeftOutIsUnknown() {
        val unknown = BasalAdjustment.Unknown(SuggestBasalAdjustment.NIGHT_OTHER_ZONE)
        val hypo = listOf(BasalNight(d(0), 58, 4), BasalNight(d(1), 100, 0), BasalNight(d(2), 100, 0))
        assertIs<BasalAdjustment.Lower>(suggest(high, hypo, emptySet()))
        assertEquals(unknown, suggest(high, hypo, setOf(d(0), d(1), d(2))))
        val calm = (0..2).map { BasalNight(d(it), 110, 0) }
        assertIs<BasalAdjustment.Raise>(suggest(high, calm, emptySet()))
        assertEquals(unknown, suggest(high, calm, setOf(d(2))))
        // What does not need the night left out is said as before.
        val lower = assertIs<BasalAdjustment.Lower>(suggest(mapOf(d(0) to 60.0), hypo, setOf(d(0))))
        assertEquals(BasalLowerReason.WAKE_LOW, lower.reason)
        assertEquals(BasalAdjustment.Hold(day, 16.0, BasalHoldReason.WAKES_MISSING), suggest(emptyMap(), calm, setOf(d(2))))
    }
}
