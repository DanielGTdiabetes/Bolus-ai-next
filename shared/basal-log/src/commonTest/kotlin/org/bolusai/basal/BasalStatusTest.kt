package org.bolusai.basal

import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR 0054: parity of the history, «Estado basal», the waking notice and the late dose with the vectors captured from
 * Legacy at [BasalStatusRules.LEGACY_SHA], and the four documented differences. Synthetic data only.
 */
class BasalStatusTest {
    private val today = BASAL_STATUS_VECTORS_TODAY

    private fun canonical(units: Double): String = units.toString().removeSuffix(".0")

    /** The vector's doses, one injection per minute in the order Legacy created them. */
    private fun totals(vector: BasalStatusVector): Map<String, Double> =
        EvaluateBasalChange.dailyTotals(vector.doses.mapIndexed { i, (day, units) ->
            BasalEvent.Dose("d$i", 10_000_000L, "test", canonical(units), 60_000L * i, day)
        })

    private fun nights(vector: BasalStatusVector) = vector.nights.map { BasalNight(it.date, it.minMgDl, it.below70) }

    private fun timeline(vector: BasalStatusVector, days: Int) =
        BasalTimelines.build(today, days, totals(vector), vector.checkIns.toMap(), nights(vector))

    private fun legacyMessage(status: BasalStatus.Assessed): String = when (status.finding) {
        BasalStatusFinding.OK -> "Basal OK"
        BasalStatusFinding.SEVERAL_NIGHT_HYPOS ->
            "Revisa tu basal: hipoglucemias nocturnas detectadas en ${status.nightHypos} noches."
        BasalStatusFinding.ONE_NIGHT_HYPO -> "Revisa tu basal: detectada hipoglucemia nocturna."
        BasalStatusFinding.WAKE_MEAN_HIGH -> "Revisa tu basal: glucosa en ayunas alta (>130 mg/dL)."
        BasalStatusFinding.WAKE_MEAN_LOW -> "Revisa tu basal: glucosa en ayunas baja (<80 mg/dL)."
    }

    @Test
    fun the_vectors_were_captured_at_the_pinned_legacy_commit() {
        assertEquals(BasalStatusRules.LEGACY_SHA, BASAL_STATUS_VECTORS_SHA)
        assertEquals(BasalChangeRules.LEGACY_SHA, BasalStatusRules.LEGACY_SHA)
        assertTrue(BASAL_STATUS_VECTORS.size >= 15 && BASAL_LATE_VECTORS.size >= 15 && BASAL_SIGNAL_VECTORS.size >= 8)
    }

    @Test
    fun the_rows_of_the_history_reproduce_legacy() {
        for (vector in BASAL_STATUS_VECTORS) {
            val timeline = timeline(vector, BasalStatusRules.TIMELINE_DAYS)
            assertEquals(vector.timeline.size, timeline.days.size, vector.name)
            vector.timeline.zip(timeline.days).forEach { (legacy, next) ->
                val at = "${vector.name} ${legacy.date}"
                assertEquals(legacy.date, next.date, at)
                assertEquals(legacy.doseU, next.doseTotalU, at)
                assertEquals(legacy.wakeBg, next.wakeMgDl, at)
                assertEquals(legacy.nightHadHypo, next.night?.hadHypo, at)
                assertEquals(legacy.nightMinBg, next.night?.minMgDl, at)
                assertEquals(legacy.nightEventsBelow70, next.night?.readingsBelow ?: 0, at)
            }
        }
    }

    /** Difference 2: Legacy counts from one day before the rows and into the future; Next counts the rows. */
    @Test
    fun the_counters_count_the_days_of_the_rows() {
        val first = BasalDays.plus(today, -(BasalStatusRules.TIMELINE_DAYS - 1))
        var differing = 0
        for (vector in BASAL_STATUS_VECTORS) {
            val timeline = timeline(vector, BasalStatusRules.TIMELINE_DAYS)
            assertEquals(vector.timeline.count { it.wakeBg != null }, timeline.wakeDays, vector.name)
            assertEquals(vector.timeline.count { it.nightHadHypo != null }, timeline.nightDays, vector.name)
            assertEquals(vector.timeline.count { it.doseU != null }, timeline.doseDays, vector.name)
            val outside = (vector.doses.map { it.first } + vector.checkIns.map { it.first } + vector.nights.map { it.date })
                .any { it < first || it > today }
            val legacy = Triple(vector.wakeDays, vector.nightDays, vector.doseDays)
            val next = Triple(timeline.wakeDays, timeline.nightDays, timeline.doseDays)
            if (outside) differing++ else assertEquals(legacy, next, vector.name)
        }
        val before = BASAL_STATUS_VECTORS.single { it.name == "counters_reach_one_day_before_the_rows" }
        assertEquals(Triple(2, 2, 2), Triple(before.wakeDays, before.nightDays, before.doseDays))
        assertEquals(BasalTimeline(timeline(before, 14).days, 1, 1, 1), timeline(before, 14))
        val future = BASAL_STATUS_VECTORS.single { it.name == "counters_include_future_days" }
        assertEquals(Triple(2, 2, 2), Triple(future.wakeDays, future.nightDays, future.doseDays))
        assertEquals(Triple(1, 1, 1), timeline(future, 14).let { Triple(it.wakeDays, it.nightDays, it.doseDays) })
        assertTrue(differing >= 2)
    }

    @Test
    fun the_status_reproduces_legacy_whenever_there_is_data() {
        var withData = 0
        for (vector in BASAL_STATUS_VECTORS) {
            val timeline = timeline(vector, BasalStatusRules.STATUS_DAYS)
            val legacyRule = AssessBasalStatus.judge(timeline.days.mapNotNull { it.wakeMgDl }, timeline.days.mapNotNull { it.night })
            assertEquals(vector.message, legacyMessage(legacyRule), vector.name)
            assertEquals(vector.confidence, legacyRule.confidence.name.lowercase(), vector.name)
            assertEquals(vector.nightHypos, legacyRule.nightHypos, vector.name)
            // Python's round(x, 0) and kotlin.math.round both round ties to even.
            assertEquals(vector.avgWake, legacyRule.meanWakeMgDl?.let(::round), vector.name)
            when (val status = AssessBasalStatus.assess(timeline)) {
                // Difference 1: Legacy says «Basal OK» with low confidence without a single datum.
                BasalStatus.ZoneChanged -> error("no vector changes zone")
                BasalStatus.NoData -> {
                    assertEquals("Basal OK" to "low", vector.message to vector.confidence, vector.name)
                    assertEquals(0 to 0, legacyRule.checkIns to legacyRule.nights, vector.name)
                }
                is BasalStatus.Assessed -> {
                    withData++
                    assertEquals(legacyRule, status, vector.name)
                }
            }
        }
        assertTrue(withData >= 12)
        for (name in listOf("no_data", "data_older_than_three_days_is_ignored")) {
            assertEquals(BasalStatus.NoData, AssessBasalStatus.assess(timeline(BASAL_STATUS_VECTORS.single { it.name == name }, 3)))
        }
    }

    @Test
    fun a_night_that_was_not_read_is_not_a_night_without_hypo() {
        val timeline = BasalTimelines.build("2026-01-30", 3, emptyMap(), mapOf("2026-01-30" to 110.0), emptyList())
        assertTrue(timeline.days.all { it.night == null })
        assertEquals(0, timeline.nightDays)
        val status = assertIs<BasalStatus.Assessed>(AssessBasalStatus.assess(timeline))
        assertEquals(0, status.nights)
        assertEquals(BasalStatusConfidence.LOW, status.confidence)
    }

    @Test
    fun the_history_reads_the_log() {
        val log = BasalDoseLog(InMemoryBasalLog(), BasalClock { 10_000_000L }, "test")
        log.noteDose("a", "10", 1L, "2026-01-29", null)
        log.noteDose("b", "8.5", 2L, "2026-01-29", null)
        log.noteDose("c", "3", 3L, "2026-01-29", null)
        log.voidDose("v", "c")
        log.noteCheckIn("w1", "150", 1L, "2026-01-30", BasalEvent.CheckIn.SOURCE_DEXCOM)
        log.noteCheckIn("w2", "104.5", 2L, "2026-01-30", BasalEvent.CheckIn.SOURCE_MANUAL)
        val state = (log.read() as BasalLogRead.Available).state
        val timeline = BasalTimelines.build("2026-01-30", 2, state, listOf(BasalNight("2026-01-30", 66, 2)))
        assertEquals(listOf(
            BasalTimelineDay("2026-01-30", null, 104.5, BasalNight("2026-01-30", 66, 2)),
            BasalTimelineDay("2026-01-29", 18.5, null, null),
        ), timeline.days)
        assertEquals(Triple(1, 1, 1), Triple(timeline.wakeDays, timeline.nightDays, timeline.doseDays))
    }

    @Test
    fun the_threshold_of_the_waking_notice_reproduces_legacy() {
        for (vector in BASAL_SIGNAL_VECTORS) {
            assertEquals(vector.signal != null, BasalWakeSignal.allHigh(vector.last3.map { it.second }), vector.name)
            vector.signal?.let {
                assertEquals("BG matinal elevada en los últimos 3 registros. Considera revisarlo con tu endocrino.", it)
            }
        }
    }

    /** Difference 3: the three values must be those of today and the two days before. */
    @Test
    fun the_waking_notice_needs_three_days_in_a_row_up_to_today() {
        var legacyOnly = 0
        for (vector in BASAL_SIGNAL_VECTORS) {
            val wakes = LinkedHashMap<String, Double>().apply { vector.saves.forEach { (day, value) -> put(day, value) } }
            val day = wakes.keys.max()
            val inARow = vector.last3.map { it.first } == listOf(day, BasalDays.plus(day, -1), BasalDays.plus(day, -2))
            val raised = BasalWakeSignal.raised(wakes, day)
            assertEquals(vector.signal != null && inARow, raised, vector.name)
            if (vector.signal != null && !raised) legacyOnly++
            assertFalse(BasalWakeSignal.raised(wakes, BasalDays.plus(day, 1)), vector.name)
        }
        assertEquals(2, legacyOnly)
        for (name in listOf("three_high_with_a_day_missing", "three_high_weeks_apart")) {
            val vector = BASAL_SIGNAL_VECTORS.single { it.name == name }
            assertTrue(vector.signal != null)
            assertFalse(BasalWakeSignal.raised(vector.saves.toMap(), vector.saves.maxOf { it.first }))
        }
    }

    @Test
    fun the_late_dose_reproduces_legacy() {
        for (vector in BASAL_LATE_VECTORS) {
            val name = "${vector.hoursLate} h, ${vector.scheduledU} U"
            assertEquals(vector.result, BasalLateDoses.adjusted(vector.hoursLate, vector.scheduledU), name)
        }
    }

    @Test
    fun the_delay_is_counted_from_the_usual_time_of_the_same_day() {
        val usual = 1_000L * 3_600_000L
        assertEquals(BasalLateDose.BeforeUsualTime, BasalLateDoses.calculate(usual - 1, usual, 16.0))
        assertEquals(BasalLateDose.Calculated(0.0, 16.0, 16.0), BasalLateDoses.calculate(usual, usual, 16.0))
        val late = assertIs<BasalLateDose.Calculated>(BasalLateDoses.calculate(usual + 6 * 3_600_000L, usual, 16.0))
        assertEquals(BasalLateDose.Calculated(6.0, 16.0, 13.0), late)
        assertFalse(late.unchanged)
        assertTrue(assertIs<BasalLateDose.Calculated>(BasalLateDoses.calculate(usual + 7_200_000L, usual, 16.5)).unchanged)
        assertNull(runCatching { BasalLateDoses.calculate(usual, usual, 0.0) }.getOrNull())
        assertNull(runCatching { BasalLateDoses.adjusted(Double.NaN, 16.0) }.getOrNull())
    }
}
