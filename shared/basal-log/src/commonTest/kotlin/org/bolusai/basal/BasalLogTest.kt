package org.bolusai.basal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BasalLogTest {
    private var now = 1_000_000L
    private val store = InMemoryBasalLog()
    private val log = BasalDoseLog(store, BasalClock { now }, "test")

    private fun state() = (log.read() as BasalLogRead.Available).state

    @Test
    fun an_empty_log_is_available_and_has_no_latest_dose() {
        assertEquals(BasalLogState.EMPTY, state())
        assertNull(state().latest)
    }

    @Test
    fun a_dose_is_stored_with_its_day_instant_and_note() {
        assertEquals(BasalAppendOutcome.Appended, log.noteDose("b1", "18", now - 60_000L, "2026-12-04", "cena"))
        val dose = state().doses.single()
        assertEquals(BasalEvent.Dose("b1", now, "test", "18", now - 60_000L, "2026-12-04", "cena"), dose)
        assertEquals(dose, state().latest)
    }

    @Test
    fun a_retry_with_the_same_intent_is_replayed_and_another_intent_is_a_conflict() {
        log.noteDose("b1", "18", now, "2026-12-04", null)
        now += 5_000L
        assertEquals(BasalAppendOutcome.Replayed, log.noteDose("b1", "18", now - 5_000L, "2026-12-04", null))
        assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.EVENT_ID_CONFLICT),
            log.noteDose("b1", "19", now - 5_000L, "2026-12-04", null))
        assertEquals(1, state().doses.size)
    }

    @Test
    fun several_doses_of_the_same_day_coexist_as_in_legacy() {
        // Legacy's upsert_basal_dose is a plain INSERT: a second dose of a day does not replace the first.
        log.noteDose("b1", "10", now - 2_000L, "2026-12-04", null)
        log.noteDose("b2", "8", now - 1_000L, "2026-12-04", null)
        assertEquals(listOf("b1", "b2"), state().doses.map { it.eventId })
        assertEquals("b2", state().latest?.eventId)
    }

    @Test
    fun the_latest_dose_is_ordered_by_day_then_by_instant() {
        log.noteDose("later-day-early", "16", now - 10_000L, "2026-12-05", null)
        log.noteDose("earlier-day-late", "17", now - 1_000L, "2026-12-04", null)
        assertEquals("later-day-early", state().latest?.eventId)
    }

    @Test
    fun invalid_doses_are_rejected_with_stable_codes() {
        fun rejected(code: String, outcome: BasalAppendOutcome) = assertEquals(BasalAppendOutcome.Rejected(code), outcome)
        rejected(BasalLogCodes.UNITS_NOT_CANONICAL, log.noteDose("a", "", now, "2026-12-04", null))
        rejected(BasalLogCodes.UNITS_NOT_CANONICAL, log.noteDose("a", "1,5", now, "2026-12-04", null))
        rejected(BasalLogCodes.UNITS_NOT_CANONICAL, log.noteDose("a", "-2", now, "2026-12-04", null))
        rejected(BasalLogCodes.UNITS_NOT_CANONICAL, log.noteDose("a", "1.50", now, "2026-12-04", null))
        rejected(BasalLogCodes.UNITS_NOT_POSITIVE, log.noteDose("a", "0", now, "2026-12-04", null))
        rejected(BasalLogCodes.INVALID_DATE, log.noteDose("a", "18", now, "2026-02-30", null))
        rejected(BasalLogCodes.INVALID_DATE, log.noteDose("a", "18", now, "04/12/2026", null))
        rejected(BasalLogCodes.OCCURRED_AFTER_NOTE, log.noteDose("a", "18", now + 1, "2026-12-04", null))
        rejected(BasalLogCodes.INVALID_NOTE, log.noteDose("a", "18", now, "2026-12-04", "  "))
        rejected(BasalLogCodes.INVALID_NOTE, log.noteDose("a", "18", now, "2026-12-04", "dos\nlíneas"))
        rejected(BasalLogCodes.INVALID_EVENT_ID, log.noteDose("a b", "18", now, "2026-12-04", null))
        assertEquals(BasalLogState.EMPTY, state())
    }

    @Test
    fun calendar_days_are_checked_exactly() {
        assertTrue(BasalEvents.isDate("2024-02-29"))
        assertFalse(BasalEvents.isDate("2026-02-29"))
        assertFalse(BasalEvents.isDate("1900-02-29"))
        assertTrue(BasalEvents.isDate("2000-02-29"))
        assertFalse(BasalEvents.isDate("2026-13-01"))
        assertFalse(BasalEvents.isDate("2026-04-31"))
        assertFalse(BasalEvents.isDate("0000-01-01"))
    }

    @Test
    fun a_correction_replaces_the_dose_in_force_and_keeps_the_original_for_audit() {
        log.noteDose("b1", "18", now - 1_000L, "2026-12-04", null)
        val original = state().doses.single()
        now += 1_000L
        assertEquals(BasalAppendOutcome.Appended, log.correctDose("b2", original, "16", now - 3_000L, "2026-12-03", "corregida"))
        val corrected = state()
        assertEquals(listOf("b2"), corrected.doses.map { it.eventId })
        assertEquals("b1", corrected.doses.single().replacesEventId)
        assertEquals(listOf(original), corrected.replaced)
        assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.ALREADY_REPLACED),
            log.correctDose("b3", original, "15", now, "2026-12-04", null))
        assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.ALREADY_REPLACED), log.voidDose("v1", "b1"))
    }

    @Test
    fun a_void_removes_the_dose_from_force_once() {
        log.noteDose("b1", "18", now, "2026-12-04", null)
        assertEquals(BasalAppendOutcome.Appended, log.voidDose("v1", "b1"))
        assertEquals(emptyList(), state().doses)
        assertEquals(listOf("b1"), state().voided.map { it.eventId })
        assertNull(state().latest)
        assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.ALREADY_VOIDED), log.voidDose("v2", "b1"))
        assertEquals(BasalAppendOutcome.Replayed, log.voidDose("v1", "b1"))
        assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.UNKNOWN_DOSE), log.voidDose("v3", "nope"))
        val voided = BasalEvent.Dose("b1", now, "test", "18", now, "2026-12-04")
        assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.ALREADY_VOIDED),
            log.correctDose("c1", voided, "17", now, "2026-12-04", null))
    }

    @Test
    fun a_correction_of_an_unknown_dose_is_rejected() {
        val ghost = BasalEvent.Dose("ghost", now, "test", "18", now, "2026-12-04")
        assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.UNKNOWN_DOSE),
            log.correctDose("c1", ghost, "17", now, "2026-12-04", null))
    }

    @Test
    fun inconsistent_events_fold_to_null() {
        val dose = BasalEvent.Dose("b1", now, "test", "18", now, "2026-12-04")
        assertNull(BasalLogState.fold(listOf(dose, dose)))
        assertNull(BasalLogState.fold(listOf(BasalEvent.Void("v1", now, "test", "b1"))))
        assertNull(BasalLogState.fold(listOf(dose.copy(eventId = "b2", replacesEventId = "b1"))))
        assertNull(BasalLogState.fold(listOf(dose.copy(unitsText = "0"))))
    }

    @Test
    fun a_void_and_a_dose_never_share_an_intent() {
        log.noteDose("b1", "18", now, "2026-12-04", null)
        assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.EVENT_ID_CONFLICT), log.voidDose("b1", "b1"))
    }
}
