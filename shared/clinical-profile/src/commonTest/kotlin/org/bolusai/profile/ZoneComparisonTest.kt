package org.bolusai.profile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * ADR 0120: the saved zone against the zone of the phone, by offset at one instant, and the notice said once per pair.
 * The offsets are a synthetic table with the real rules of 2026; the platform's own database is tested in the app.
 */
class ZoneComparisonTest {
    /** 2026-01-15T09:00:00Z, 2026-07-15T09:00:00Z and 2026-10-28T09:00:00Z. */
    private val winter = 1_768_467_600_000L
    private val summer = 1_784_106_000_000L
    private val lateOctober = 1_793_178_000_000L

    /** 2026-03-29T01:00Z to 2026-10-25T01:00Z in the EU; 2026-03-08T07:00Z to 2026-11-01T06:00Z in New York. */
    private val euSummer = 1_774_746_000_000L until 1_792_890_000_000L
    private val usSummer = 1_772_953_200_000L until 1_793_512_800_000L

    private val offsets = ZoneOffsets { id, at ->
        val minutes = when (id) {
            "Europe/Madrid", "Europe/Paris" -> if (at in euSummer) 120 else 60
            "Atlantic/Canary" -> if (at in euSummer) 60 else 0
            "America/New_York" -> if (at in usSummer) -240 else -300
            "Africa/Algiers" -> 60
            "Asia/Kolkata" -> 330
            "Asia/Kathmandu" -> 345
            else -> null
        }
        minutes?.times(60)
    }

    private fun compare(at: Long, saved: String, phone: String) =
        CompareZones.at(at, Setting.Declared(ProfileTimeZone(saved)), phone, offsets)

    private fun different(at: Long, saved: String, phone: String) =
        assertIs<ZoneComparison.Different>(compare(at, saved, phone))

    @Test fun zonesWithTheSameHourAreTheSameWhateverTheirName() {
        for (at in listOf(winter, summer)) {
            assertIs<ZoneComparison.Same>(compare(at, "Europe/Madrid", "Europe/Paris"))
            assertIs<ZoneComparison.Same>(compare(at, "Europe/Madrid", "Europe/Madrid"))
        }
    }

    @Test fun madridAndTheCanariesDifferByOneHourWithTheHourOfEach() {
        val difference = different(winter, "Europe/Madrid", "Atlantic/Canary")
        assertEquals(ZoneClock("Europe/Madrid", 3_600, 10 * 60), difference.saved)
        assertEquals(ZoneClock("Atlantic/Canary", 0, 9 * 60), difference.phone)
        assertEquals(3_600, difference.savedAheadSeconds)
        assertEquals(-3_600, different(summer, "Atlantic/Canary", "Europe/Madrid").savedAheadSeconds)
    }

    @Test fun aChangeOfHourInOnlyOneZoneMakesTheDifferenceComeAndGo() {
        // Algiers keeps its hour all year: the same as Madrid in winter, one hour behind in summer.
        assertIs<ZoneComparison.Same>(compare(winter, "Europe/Madrid", "Africa/Algiers"))
        assertEquals(3_600, different(summer, "Europe/Madrid", "Africa/Algiers").savedAheadSeconds)
        assertIs<ZoneComparison.Same>(compare(euSummer.first - 1, "Europe/Madrid", "Africa/Algiers"))
        assertIs<ZoneComparison.Different>(compare(euSummer.first, "Europe/Madrid", "Africa/Algiers"))
        // Both change, on different days: 6 h most of the year, 5 h in the week between the two changes.
        assertEquals(6 * 3_600, different(summer, "Europe/Madrid", "America/New_York").savedAheadSeconds)
        assertEquals(5 * 3_600, different(lateOctober, "Europe/Madrid", "America/New_York").savedAheadSeconds)
    }

    @Test fun halfAndQuarterHourOffsetsAreExactAndTheHourWrapsAtMidnight() {
        val kolkata = different(winter, "Europe/Madrid", "Asia/Kolkata")
        assertEquals(14 * 60 + 30, kolkata.phone.minuteOfDay)
        assertEquals(-(4 * 3_600 + 1_800), kolkata.savedAheadSeconds)
        assertEquals(-900, different(winter, "Asia/Kolkata", "Asia/Kathmandu").savedAheadSeconds)
        // 23:30Z is already the next day in Kolkata, 05:00, and still 18:30 of the same day in New York.
        val late = winter + (14 * 60 + 30) * 60_000L
        assertEquals(5 * 60, different(late, "America/New_York", "Asia/Kolkata").phone.minuteOfDay)
        assertEquals(18 * 60 + 30, different(late, "America/New_York", "Asia/Kolkata").saved.minuteOfDay)
        // Before 1970 the minute is still one of the day, never negative.
        assertEquals(23 * 60 + 59, different(-3_600_001L, "Europe/Madrid", "Asia/Kolkata").saved.minuteOfDay)
    }

    @Test fun aZoneThatCannotBeUsedKeepsItsCauseAndIsNeverTheSame() {
        assertEquals(ZoneComparison.Unknown("profile.time_zone.unavailable"),
            CompareZones.at(winter, null, "Europe/Madrid", offsets))
        assertEquals(ZoneComparison.Unknown("profile.time_zone.not_configured"),
            CompareZones.at(winter, Setting.NotConfigured, "Europe/Madrid", offsets))
        assertEquals(ZoneComparison.Unknown("profile.time_zone.unrecognized"),
            compare(winter, "Mars/Olympus", "Europe/Madrid"))
        // The same unrecognised name on both sides is still not a known hour.
        assertEquals(ZoneComparison.Unknown("profile.time_zone.unrecognized"),
            compare(winter, "Mars/Olympus", "Mars/Olympus"))
        assertEquals(ZoneComparison.Unknown("phone.time_zone.unrecognized"),
            compare(winter, "Europe/Madrid", "Mars/Olympus"))
    }

    @Test fun theNoticeIsSaidOncePerPairUntilTheHoursAgreeAgain() {
        val canary = different(winter, "Europe/Madrid", "Atlantic/Canary")
        val first = assertIs<ZoneNoticeStep.Notify>(ZoneNoticeRule.decide(canary, emptyList()))
        assertEquals(listOf(ZonePair("Europe/Madrid", "Atlantic/Canary")), first.said)
        assertEquals(ZoneNoticeStep.Keep, ZoneNoticeRule.decide(canary, first.said))
        // Another pair is another difference; the first one stays said.
        val newYork = different(winter, "Europe/Madrid", "America/New_York")
        val second = assertIs<ZoneNoticeStep.Notify>(ZoneNoticeRule.decide(newYork, first.said))
        assertEquals(listOf(canary.pair, newYork.pair), second.said)
        // Back in the first one, nothing is said again, but the notice about the second zone goes.
        val back = assertIs<ZoneNoticeStep.Withdraw>(ZoneNoticeRule.decide(canary, second.said))
        assertEquals(listOf(newYork.pair, canary.pair), back.said)
        assertEquals(ZoneNoticeStep.Keep, ZoneNoticeRule.decide(canary, back.said))
        // With the same hour again everything is forgotten, so the next trip is said again.
        val equal = assertIs<ZoneNoticeStep.Withdraw>(
            ZoneNoticeRule.decide(compare(winter, "Europe/Madrid", "Europe/Paris"), back.said))
        assertEquals(emptyList(), equal.said)
        assertIs<ZoneNoticeStep.Notify>(ZoneNoticeRule.decide(canary, equal.said))
    }

    @Test fun anUnknownComparisonSaysNothingAndForgetsNothing() {
        for (cause in listOf(CompareZones.UNAVAILABLE, CompareZones.NOT_CONFIGURED, CompareZones.UNRECOGNIZED,
            CompareZones.PHONE_UNRECOGNIZED)) {
            for (said in listOf(emptyList(), listOf(ZonePair("Europe/Madrid", "Atlantic/Canary")))) {
                assertEquals(ZoneNoticeStep.Keep, ZoneNoticeRule.decide(ZoneComparison.Unknown(cause), said))
            }
        }
    }
}
