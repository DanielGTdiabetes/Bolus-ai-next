package org.bolusai.basal

import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR 0049: parity of «Impacto cambios» with the vectors captured from Legacy at [BasalChangeRules.LEGACY_SHA], and
 * the one documented difference, the day of the change. Synthetic data only.
 */
class BasalChangeEvaluationTest {
    private fun canonical(units: Double): String = units.toString().removeSuffix(".0")

    /** The vector's doses in Legacy's order, one injection per minute so that order is kept by [EvaluateBasalChange]. */
    private fun doses(vector: BasalChangeVector): List<BasalEvent.Dose> = vector.doses.mapIndexed { i, (day, units) ->
        BasalEvent.Dose("d$i", 10_000_000L, "test", canonical(units), 60_000L * i, day)
    }

    private fun nights(vector: BasalChangeVector) = vector.nights.map { (day, hypo) -> BasalNight(day, 50, if (hypo) 1 else 0) }

    private fun round2(value: Double): String = (round(value * 100) / 100).toString()

    /** The text Legacy returns for the same branch, rebuilt from the result of Next. */
    private fun legacySummary(result: BasalChangeEvaluation): String = when (result) {
        is BasalChangeEvaluation.Insufficient -> when (result.reason) {
            BasalInsufficientReason.NOT_ENOUGH_DAYS -> "No hay suficientes datos diarios."
            BasalInsufficientReason.STABLE_DOSE -> "Dosis estable, sin cambios recientes."
            BasalInsufficientReason.FEW_BEFORE -> "Faltan datos previos (n=${result.checkIns}, min 4)."
            BasalInsufficientReason.NONE_AFTER -> "Faltan datos posteriores."
            BasalInsufficientReason.FEW_AFTER -> "Datos posteriores insuficientes (n=${result.checkIns}, min 4)."
        }
        is BasalChangeEvaluation.Evaluated -> when (result.reason) {
            BasalVerdictReason.SCORE_DOWN -> "Mejoró: bajó inestabilidad (${round2(result.scoreBefore)} -> ${round2(result.scoreAfter)})."
            BasalVerdictReason.SCORE_UP -> "Empeoró: aumentó inestabilidad (${round2(result.scoreBefore)} -> ${round2(result.scoreAfter)})."
            BasalVerdictReason.MEAN_WAKE_DOWN ->
                "Mejoró media despertar (${result.before.meanWakeMgDl.toInt()} -> ${result.after.meanWakeMgDl.toInt()})."
            BasalVerdictReason.MEAN_WAKE_DOWN_MORE_NIGHT_HYPOS -> "Bajó media pero aumentaron hipos nocturnas."
            BasalVerdictReason.NOT_SIGNIFICANT -> "Sin cambios significativos."
        }
    }

    private fun legacyResult(result: BasalChangeEvaluation): String = when (result) {
        is BasalChangeEvaluation.Insufficient -> "insufficient"
        is BasalChangeEvaluation.Evaluated -> when (result.verdict) {
            BasalChangeVerdict.IMPROVED -> "improved"
            BasalChangeVerdict.WORSE -> "worse"
            BasalChangeVerdict.NO_CHANGE -> "no_change"
        }
    }

    private fun assertStats(expected: BasalLegacyStats?, actual: BasalWindowStats?, name: String) {
        if (expected == null) return
        requireNotNull(actual) { name }
        assertEquals(expected.n, actual.checkIns, name)
        assertEquals(expected.meanWake, actual.meanWakeMgDl, name)
        assertEquals(expected.pctOver130, actual.fractionAbove130, name)
        assertEquals(expected.pctUnder80, actual.fractionBelow80, name)
        assertEquals(expected.nightHypos, actual.nightHypos, name)
    }

    @Test
    fun the_vectors_were_captured_at_the_pinned_legacy_commit() {
        assertEquals(BasalChangeRules.LEGACY_SHA, BASAL_CHANGE_VECTORS_SHA)
        assertTrue(BASAL_CHANGE_VECTORS.size >= 15)
    }

    /**
     * Given the day Legacy takes as the change (its latest day with a dose), Next reproduces every result, text,
     * window and score of Legacy.
     */
    @Test
    fun with_legacys_change_day_every_vector_reproduces_legacy() {
        for (vector in BASAL_CHANGE_VECTORS) {
            val totals = EvaluateBasalChange.dailyTotals(doses(vector))
            val wakes = vector.checkIns.toMap()
            val result = when (val search = EvaluateBasalChange.findChange(totals)) {
                BasalChangeSearch.NotEnoughDays ->
                    BasalChangeEvaluation.Insufficient(BasalInsufficientReason.NOT_ENOUGH_DAYS, null, null)
                BasalChangeSearch.Stable -> BasalChangeEvaluation.Insufficient(BasalInsufficientReason.STABLE_DOSE, null, null)
                // basal_engine.py: `change_date = dates[0]`, the latest day with a dose.
                is BasalChangeSearch.Found -> EvaluateBasalChange.evaluate(
                    search.change.copy(day = totals.keys.max()), vector.days, wakes, nights(vector))
            }
            assertEquals(vector.result, legacyResult(result), vector.name)
            assertEquals(vector.summary, legacySummary(result), vector.name)
            if (result is BasalChangeEvaluation.Evaluated) {
                assertEquals(vector.changeDay, result.change.day, vector.name)
                assertEquals(vector.fromDose, result.change.fromTotalU, vector.name)
                assertEquals(vector.toDose, result.change.toTotalU, vector.name)
                assertEquals(vector.scoreBefore, result.scoreBefore, vector.name)
                assertEquals(vector.scoreAfter, result.scoreAfter, vector.name)
                assertStats(vector.before, result.before, vector.name)
                assertStats(vector.after, result.after, vector.name)
            } else {
                assertNull(vector.changeDay, vector.name)
            }
        }
    }

    /** When the new dose was noted only on its first day, Legacy's day and Next's coincide: the whole flow matches. */
    @Test
    fun when_the_new_dose_starts_on_the_latest_day_next_matches_legacy_end_to_end() {
        val same = BASAL_CHANGE_VECTORS.filter { it.changeDay != null }
        assertTrue(same.size >= 8)
        for (vector in same) {
            val state = BasalLogState(doses(vector), emptyList(), emptyList(), vector.checkIns.mapIndexed { i, (day, mgDl) ->
                BasalEvent.CheckIn("c$i", 10_000_000L, "test", canonical(mgDl), 0L, day, BasalEvent.CheckIn.SOURCE_MANUAL)
            })
            val result = EvaluateBasalChange.evaluate(state, vector.days, nights(vector))
            assertIs<BasalChangeEvaluation.Evaluated>(result, vector.name)
            assertEquals(vector.changeDay, result.change.day, vector.name)
            assertEquals(vector.summary, legacySummary(result), vector.name)
        }
    }

    /**
     * The documented difference: with a dose noted every day, Legacy takes the last day as the change and finds one
     * check-in after it; Next takes the first day of the new dose and compares the two weeks.
     */
    @Test
    fun with_a_dose_every_day_the_change_is_the_first_day_of_the_new_dose() {
        val vector = BASAL_CHANGE_VECTORS.single { it.name == "daily_logging_takes_the_last_day" }
        assertEquals("Datos posteriores insuficientes (n=1, min 4).", vector.summary)
        val totals = EvaluateBasalChange.dailyTotals(doses(vector))
        val change = (EvaluateBasalChange.findChange(totals) as BasalChangeSearch.Found).change
        assertEquals(BasalChange("2026-01-08", 18.0, 20.0), change)
        val result = EvaluateBasalChange.evaluate(change, 7, vector.checkIns.toMap(), nights(vector))
        assertIs<BasalChangeEvaluation.Evaluated>(result)
        assertEquals(BasalChangeVerdict.IMPROVED, result.verdict)
        assertEquals(7, result.before.checkIns)
        assertEquals(7, result.after.checkIns)
    }

    @Test
    fun the_night_scan_reproduces_legacy() {
        for (vector in BASAL_NIGHT_VECTORS) {
            val night = EvaluateBasalChange.night("2026-01-10", vector.values.filterNotNull())
            if (vector.status == "ok") {
                requireNotNull(night) { vector.name }
                assertEquals(vector.hadHypo, night.hadHypo, vector.name)
                assertEquals(vector.minMgDl, night.minMgDl, vector.name)
            } else {
                assertNull(night, vector.name)
            }
        }
    }

    @Test
    fun the_last_check_in_of_a_day_is_the_one_that_counts() {
        val state = BasalLogState(emptyList(), emptyList(), emptyList(), listOf(
            BasalEvent.CheckIn("c1", 2L, "test", "150", 1L, "2026-01-02", BasalEvent.CheckIn.SOURCE_DEXCOM),
            BasalEvent.CheckIn("c2", 3L, "test", "110", 2L, "2026-01-02", BasalEvent.CheckIn.SOURCE_MANUAL),
            BasalEvent.CheckIn("c3", 4L, "test", "98.5", 3L, "2026-01-03", BasalEvent.CheckIn.SOURCE_DEXCOM),
        ))
        assertEquals(mapOf("2026-01-02" to "110", "2026-01-03" to "98.5"), state.wakeByDate.mapValues { it.value.mgDlText })
    }

    @Test
    fun voided_and_replaced_doses_do_not_count_in_the_daily_totals() {
        val store = InMemoryBasalLog()
        val log = BasalDoseLog(store, BasalClock { 10_000_000L }, "test")
        log.noteDose("a", "18", 1L, "2026-01-01", null)
        log.noteDose("b", "20", 2L, "2026-01-08", null)
        log.noteDose("c", "5", 3L, "2026-01-08", null)
        log.voidDose("v", "c")
        val state = (log.read() as BasalLogRead.Available).state
        log.correctDose("d", state.doses.first { it.eventId == "a" }, "16", 1L, "2026-01-01", null)
        val totals = EvaluateBasalChange.dailyTotals((log.read() as BasalLogRead.Available).state.doses)
        assertEquals(mapOf("2026-01-01" to 16.0, "2026-01-08" to 20.0), totals)
    }

    @Test
    fun the_comparison_reads_the_days_before_and_from_the_change_on() {
        assertEquals("2026-01-01" to "2026-01-14", EvaluateBasalChange.span(BasalChange("2026-01-08", 18.0, 20.0), 7))
        assertEquals("2025-12-04" to "2026-01-28", EvaluateBasalChange.span(BasalChange("2026-01-01", 18.0, 20.0), 28))
    }

    @Test
    fun calendar_days_cross_months_years_and_leap_days() {
        assertEquals("2024-03-01", BasalDays.plus("2024-02-28", 2))
        assertEquals("2024-02-29", BasalDays.plus("2024-03-01", -1))
        assertEquals("2023-03-01", BasalDays.plus("2023-02-28", 1))
        assertEquals("2027-01-03", BasalDays.plus("2026-12-27", 7))
        assertEquals(0L, BasalDays.toEpochDay("1970-01-01"))
        assertEquals(20_454L, BasalDays.toEpochDay("2026-01-01"))
        for (day in listOf("2000-02-29", "1999-12-31", "2026-12-04")) {
            assertEquals(day, BasalDays.fromEpochDay(BasalDays.toEpochDay(day)))
        }
    }

    @Test
    fun a_check_in_is_validated_and_idempotent() {
        val log = BasalDoseLog(InMemoryBasalLog(), BasalClock { 10_000L }, "test")
        assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.GLUCOSE_NOT_POSITIVE),
            log.noteCheckIn("c0", "0", 1L, "2026-01-01", BasalEvent.CheckIn.SOURCE_MANUAL))
        assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.GLUCOSE_NOT_CANONICAL),
            log.noteCheckIn("c0", "098", 1L, "2026-01-01", BasalEvent.CheckIn.SOURCE_MANUAL))
        assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.INVALID_SOURCE),
            log.noteCheckIn("c0", "98", 1L, "2026-01-01", "nightscout"))
        assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.OCCURRED_AFTER_NOTE),
            log.noteCheckIn("c0", "98", 20_000L, "2026-01-01", BasalEvent.CheckIn.SOURCE_DEXCOM))
        assertEquals(BasalAppendOutcome.Appended, log.noteCheckIn("c1", "98", 1L, "2026-01-01", BasalEvent.CheckIn.SOURCE_DEXCOM))
        assertEquals(BasalAppendOutcome.Replayed, log.noteCheckIn("c1", "98", 1L, "2026-01-01", BasalEvent.CheckIn.SOURCE_DEXCOM))
        assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.EVENT_ID_CONFLICT),
            log.noteCheckIn("c1", "99", 1L, "2026-01-01", BasalEvent.CheckIn.SOURCE_DEXCOM))
    }
}
