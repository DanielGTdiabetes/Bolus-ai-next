package org.bolusai.basal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR 0061. Legacy's `morning_summary` never ran (the counting sits after the end of the function), so no vector of
 * Legacy exists: the expected values below follow from the rule as written in `proactive.py` at
 * [MorningSummaryRules.LEGACY_SHA] and from the documented differences. Synthetic readings only.
 */
class MorningSummaryTest {
    private val minute = 60_000L
    // A synthetic night: 00:00 is instant 0 and 06:00 is 360 minutes later.
    private val from = 0L
    private val to = 360 * minute
    private val gap = 7 * minute
    private val after = to + 2 * 60 * minute

    private fun every5(values: List<Int>, startMinute: Int = 0) =
        values.mapIndexed { i, v -> MorningReading((startMinute + 5L * i) * minute, v) }

    private fun flat(value: Int) = every5(List(73) { value })

    /**
     * The literals observed in Legacy (`conf_hypo_mgdl = 70`, `min_readings_low = 2`, `conf_hyper_mgdl = 250`,
     * `max(1, int(conf_hyper_min / 5))` with `conf_hyper_min = 20`, that is 4), declared as a user would. They are not
     * a default of Next: these tests show that declaring them gives what Legacy's code says.
     */
    private val legacy = MorningThresholds(MorningEventRule(70, 2), MorningEventRule(250, 4))

    private fun summarize(readings: List<MorningReading>?, now: Long = after, cause: String? = null,
                          thresholds: MorningThresholds = legacy) =
        MorningSummaries.summarize("2026-12-05", from, to, now, readings, cause, gap, thresholds)

    @Test
    fun rulesAreCandidatesWithoutDefaultThresholds() {
        assertEquals(3, MorningSummaryRules.EVENTS_SHOWN)
        assertEquals("candidate_rule_not_treatment_authority", MorningSummaryRules.STATUS)
        assertEquals(BasalStatusRules.LEGACY_SHA, MorningSummaryRules.LEGACY_SHA)
    }

    @Test
    fun aCompleteQuietNightHasItsRangeAndNoEvent() {
        val readings = every5(List(73) { 100 + it % 5 })
        val night = assertIs<MorningNight.Summarized>(summarize(readings))
        assertEquals(73, night.readings)
        assertTrue(night.complete)
        assertEquals(100, night.minMgDl)
        assertEquals(104, night.maxMgDl)
        assertEquals(0, night.readingsBelowHypo)
        assertEquals(emptyList(), night.events)
        assertEquals(0L, night.missingMs)
    }

    @Test
    fun twoConsecutiveLowReadingsAreOneHypoAtTheSecond() {
        val values = MutableList(73) { 110 }
        values[30] = 68; values[31] = 64; values[32] = 62; values[33] = 90
        values[50] = 65 // a single low reading is no event, but it is a reading below 70
        val night = assertIs<MorningNight.Summarized>(summarize(every5(values)))
        assertEquals(listOf(MorningEvent(MorningEventKind.HYPO, 155 * minute, 64)), night.events)
        assertEquals(1, night.hypoEvents)
        assertEquals(4, night.readingsBelowHypo)
        assertEquals(62, night.minMgDl)
    }

    @Test
    fun seventyIsNotLowAndTwoHundredFiftyIsNotHigh() {
        val values = MutableList(73) { 120 }
        for (i in 10..14) values[i] = 70
        for (i in 20..30) values[i] = 250
        assertEquals(emptyList(), assertIs<MorningNight.Summarized>(summarize(every5(values))).events)
    }

    @Test
    fun fourConsecutiveHighReadingsAreOnePersistentHyper() {
        val values = MutableList(73) { 180 }
        for (i in 40..43) values[i] = 260 // four: one event at the fourth
        for (i in 60..62) values[i] = 300 // three: none
        val night = assertIs<MorningNight.Summarized>(summarize(every5(values)))
        assertEquals(listOf(MorningEvent(MorningEventKind.HYPER, 215 * minute, 260)), night.events)
        assertEquals(1, night.hyperEvents)
        assertEquals(300, night.maxMgDl)
    }

    @Test
    fun aRunCountsOnceAndANewRunCountsAgain() {
        val values = MutableList(73) { 100 }
        for (i in 5..15) values[i] = 60
        for (i in 20..21) values[i] = 66
        val night = assertIs<MorningNight.Summarized>(summarize(every5(values)))
        assertEquals(listOf(30 * minute, 105 * minute), night.events.map { it.atEpochMs })
    }

    @Test
    fun aMissingStretchIsReportedAndTheNightIsNotComplete() {
        // Readings from 00:00 to 01:00 and from 03:00 to 06:00: two hours missing.
        val readings = every5(List(13) { 120 }) + every5(List(37) { 130 }, startMinute = 180)
        val night = assertIs<MorningNight.Summarized>(summarize(readings))
        assertFalse(night.complete)
        assertEquals(50, night.readings)
        assertEquals(listOf(MorningGap(60 * minute, 180 * minute)), night.gaps)
        assertEquals(120 * minute, night.missingMs)
    }

    @Test
    fun theEdgesOfTheNightCount() {
        // The first reading at 00:20 and the last at 05:40: both ends are uncovered stretches.
        val night = assertIs<MorningNight.Summarized>(summarize(every5(List(65) { 120 }, startMinute = 20)))
        assertEquals(listOf(MorningGap(0, 20 * minute), MorningGap(340 * minute, to)), night.gaps)
    }

    @Test
    fun aMissingStretchEndsARun() {
        // One low reading before a gap and one after it: in Legacy they would be consecutive, here they are not.
        val readings = every5(List(13) { 120 }).dropLast(1) + MorningReading(60 * minute, 60) +
            MorningReading(90 * minute, 61) + every5(List(54) { 120 }, startMinute = 95)
        val night = assertIs<MorningNight.Summarized>(summarize(readings))
        assertEquals(emptyList(), night.events)
        assertEquals(listOf(MorningGap(60 * minute, 90 * minute)), night.gaps)
        // Without the gap the same two readings are one event, as in Legacy.
        assertEquals(1, MorningSummaries.events(readings, 60 * minute, legacy).size)
    }

    @Test
    fun onlyReadingsInsideTheNightBothEndsIncludedAreRead() {
        val readings = listOf(MorningReading(-minute, 40), MorningReading(-1, 41), MorningReading(from, 100),
            MorningReading(to, 101), MorningReading(to + 1, 42))
        val night = assertIs<MorningNight.Summarized>(summarize(readings))
        assertEquals(2, night.readings)
        assertEquals(100, night.minMgDl)
        assertEquals(101, night.maxMgDl)
    }

    @Test
    fun readingsAreTakenInTimeOrderAndZerosAreDropped() {
        val readings = listOf(MorningReading(10 * minute, 65), MorningReading(8 * minute, 0), MorningReading(5 * minute, 66))
        val night = assertIs<MorningNight.Summarized>(summarize(readings))
        assertEquals(2, night.readings)
        assertEquals(listOf(MorningEvent(MorningEventKind.HYPO, 10 * minute, 65)), night.events)
    }

    @Test
    fun withoutReadingsTheNightSaysSoAndIsNeverQuiet() {
        assertEquals(MorningNight.NoReadings("2026-12-05", from, to), summarize(emptyList()))
        assertEquals(MorningNight.NoReadings("2026-12-05", from, to), summarize(listOf(MorningReading(to + minute, 50))))
    }

    @Test
    fun unreadReadingsKeepTheirCause() {
        assertEquals(MorningNight.Unread("2026-12-05", from, to, "dexcom_log.unreadable"),
            summarize(null, cause = "dexcom_log.unreadable"))
        assertFailsWith<IllegalArgumentException> { summarize(null) }
    }

    @Test
    fun aNightThatHasNotEndedIsNotSummarized() {
        assertEquals(MorningNight.NotEnded("2026-12-05", from, to), summarize(flat(100), now = to - 1))
        assertIs<MorningNight.Summarized>(summarize(flat(100), now = to))
    }

    @Test
    fun aShorterOrLongerNightOfAChangeOfTimeIsReadAsGiven() {
        // A night of 5 hours (summer time starts) with a reading every 5 minutes is complete; the caller gives the edges.
        val short = MorningSummaries.summarize("2027-03-28", from, 300 * minute, after, every5(List(61) { 110 }), null, gap, legacy)
        assertTrue(assertIs<MorningNight.Summarized>(short).complete)
        // A night of 7 hours (summer time ends) with readings for only 6 of them misses the last hour.
        val long = MorningSummaries.summarize("2026-10-25", from, 420 * minute, after, flat(110), null, gap, legacy)
        assertEquals(listOf(MorningGap(360 * minute, 420 * minute)), assertIs<MorningNight.Summarized>(long).gaps)
    }

    @Test
    fun withoutDeclaredThresholdsNoEventIsComputedAndTheRestIsTheSame() {
        val values = MutableList(73) { 110 }
        values[30] = 60; values[31] = 61
        for (i in 40..45) values[i] = 300
        val night = assertIs<MorningNight.Summarized>(summarize(every5(values), thresholds = MorningThresholds.NONE))
        assertEquals(emptyList(), night.events)
        assertNull(night.hypoEvents)
        assertNull(night.hyperEvents)
        assertNull(night.readingsBelowHypo)
        assertEquals(73, night.readings)
        assertEquals(60, night.minMgDl)
        assertEquals(300, night.maxMgDl)
        assertTrue(night.complete)
    }

    @Test
    fun onlyTheDeclaredKindIsComputed() {
        val values = MutableList(73) { 110 }
        values[30] = 60; values[31] = 61
        for (i in 40..45) values[i] = 300
        val onlyHypo = assertIs<MorningNight.Summarized>(
            summarize(every5(values), thresholds = MorningThresholds(MorningEventRule(70, 2), null)))
        assertEquals(listOf(MorningEventKind.HYPO), onlyHypo.events.map { it.kind })
        assertEquals(1, onlyHypo.hypoEvents)
        assertNull(onlyHypo.hyperEvents)
        val onlyHyper = assertIs<MorningNight.Summarized>(
            summarize(every5(values), thresholds = MorningThresholds(null, MorningEventRule(250, 4))))
        assertEquals(listOf(MorningEventKind.HYPER), onlyHyper.events.map { it.kind })
        assertNull(onlyHyper.hypoEvents)
        assertNull(onlyHyper.readingsBelowHypo)
    }

    @Test
    fun otherDeclaredValuesAreUsedAsGiven() {
        val values = MutableList(73) { 110 }
        values[10] = 79; values[11] = 78; values[12] = 77 // three below 80
        for (i in 40..41) values[i] = 190 // two above 180
        val night = assertIs<MorningNight.Summarized>(summarize(every5(values),
            thresholds = MorningThresholds(MorningEventRule(80, 3), MorningEventRule(180, 2))))
        assertEquals(listOf(MorningEvent(MorningEventKind.HYPO, 60 * minute, 77),
            MorningEvent(MorningEventKind.HYPER, 205 * minute, 190)), night.events)
        assertEquals(3, night.readingsBelowHypo)
    }

    @Test
    fun aRuleIsOnlyStructurallyValidated() {
        assertNull(MorningEventRule.of(0, 2))
        assertNull(MorningEventRule.of(70, 0))
        assertNull(MorningEventRule.of(-1, 2))
        assertEquals(MorningEventRule(1, 1), MorningEventRule.of(1, 1))
        assertEquals(MorningEventRule(1000, 500), MorningEventRule.of(1000, 500))
        assertFailsWith<IllegalArgumentException> { MorningEventRule(70, 0) }
    }

    @Test
    fun theDeclaredTimeMustBeAtOrAfterTheEndOfTheNight() {
        assertFalse(MorningSummarySchedule.accepts(BasalReminderTime(5 * 60 + 59)))
        assertTrue(MorningSummarySchedule.accepts(BasalReminderTime(6 * 60)))
        assertTrue(MorningSummarySchedule.accepts(BasalReminderTime(23 * 60 + 59)))
    }

    @Test
    fun theNoticeIsShownOnceADayAtOrAfterTheDeclaredTime() {
        val due = 480 * minute
        val tomorrow = (1440 + 480) * minute
        assertEquals(MorningSummaryStep(false, due), MorningSummarySchedule.step(300 * minute, due, tomorrow, false))
        assertEquals(MorningSummaryStep(true, tomorrow), MorningSummarySchedule.step(due, due, tomorrow, false))
        // The phone restarted and Next was opened at 21:00 without the notice of the day: it is shown then.
        assertEquals(MorningSummaryStep(true, tomorrow), MorningSummarySchedule.step(1260 * minute, due, tomorrow, false))
        // Already shown, or unknown whether it was: the next one is tomorrow's.
        assertEquals(MorningSummaryStep(false, tomorrow), MorningSummarySchedule.step(1260 * minute, due, tomorrow, true))
        assertEquals(MorningSummaryStep(false, tomorrow), MorningSummarySchedule.step(300 * minute, due, tomorrow, null))
    }
}
