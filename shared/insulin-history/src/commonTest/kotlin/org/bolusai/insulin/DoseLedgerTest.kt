package org.bolusai.insulin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ADR 0028: the local dose ledger. Synthetic doses only. */
class DoseLedgerTest {
    private var now = 1_000L
    private val ledger = InMemoryDoseLedger()
    private val log = DoseHistoryLog(ledger, { now }, "test/synthetic")
    private val sha = CalculationRecord("a".repeat(64), "request", "result")

    private fun state() = (log.read() as LedgerRead.Available).state

    @Test fun anUnstartedLedgerKnowsNothingAndRejectsDoses() {
        assertEquals(LedgerState(null, emptyList(), emptyList()), state())
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.TRACKING_NOT_STARTED),
            log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null))
        assertNull(state().trackingSinceEpochMs)
    }

    @Test fun trackingStartsOnceAtTheInjectedInstant() {
        assertEquals(AppendOutcome.Appended, log.startTracking("t1"))
        now = 2_000
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.TRACKING_ALREADY_STARTED), log.startTracking("t2"))
        assertEquals(1_000L, state().trackingSinceEpochMs)
    }

    @Test fun aDoseIsStoredWithItsOriginAndInstant() {
        log.startTracking("t1")
        now = 5_000
        assertEquals(AppendOutcome.Appended, log.noteDose("d1", "2.5", DoseOrigin.TEST_CALCULATION, sha))
        assertEquals(listOf(DoseEvent.Dose("d1", 5_000, "test/synthetic", "2.5", DoseOrigin.TEST_CALCULATION, sha)),
            state().doses)
    }

    /** ADR 0064: the units given and the calculated ones are two facts of the same dose; IOB reads the given ones. */
    @Test fun aDoseKeepsTheCalculatedUnitsAndItsMealApartFromTheGivenOnes() {
        log.startTracking("t1")
        now = 5_000
        val meal = MealLink("mfp:2026-12-05:Cena", 3, "meal-coverage-v1;synthetic")
        assertEquals(AppendOutcome.Appended, log.noteDose("d1", "3", DoseOrigin.TEST_CALCULATION, sha, "4.5", meal))
        val dose = state().doses.single()
        assertEquals("3", dose.unitsText)
        assertEquals("4.5", dose.calculatedUnitsText)
        assertEquals(meal, dose.meal)
        // A correction keeps both and changes only what was given.
        now = 6_000
        assertEquals(AppendOutcome.Appended, log.correctDose("c1", dose, "2", 5_000, null))
        assertEquals(listOf("4.5" to meal), state().doses.map { it.calculatedUnitsText to it.meal })
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.CORRECTION_ORIGIN_MISMATCH),
            ledger.append(DoseEvent.Dose("c2", 6_000, "w", "2", DoseOrigin.TEST_CALCULATION, sha, 5_000, null, "c1",
                "4.5", meal.copy(mealRevision = 4))))
    }

    @Test fun calculatedUnitsAndMealLinksAreValidated() {
        log.startTracking("t1")
        listOf("-1", "4,5", "", "1.2345").forEach {
            assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.INVALID_CALCULATED_UNITS),
                log.noteDose("d-$it".filter { c -> c.isLetterOrDigit() || c == '-' }, "2", DoseOrigin.USER_NOTE, null, it), it)
        }
        listOf(MealLink("", 1, "x"), MealLink("mfp:x", 0, "x"), MealLink("mfp:x", 1, ""),
            MealLink("mfp:x", 1, "a\nb"), MealLink("m".repeat(201), 1, "x")).forEachIndexed { index, link ->
            assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.INVALID_MEAL_LINK),
                log.noteDose("m$index", "2", DoseOrigin.USER_NOTE, null, null, link))
        }
        assertTrue(state().doses.isEmpty())
    }

    @Test fun theSameIdWithAnotherCalculationRecordIsAConflict() {
        log.startTracking("t1")
        log.noteDose("d1", "2", DoseOrigin.TEST_CALCULATION, sha)
        assertEquals(AppendOutcome.Replayed, log.noteDose("d1", "2", DoseOrigin.TEST_CALCULATION, sha))
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.EVENT_ID_CONFLICT),
            log.noteDose("d1", "2", DoseOrigin.TEST_CALCULATION, sha.copy(resultText = "other")))
    }

    @Test fun aRetryOfTheSameIntentIsAReplayAndNeverASecondDose() {
        log.startTracking("t1")
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        now = 9_000
        assertEquals(AppendOutcome.Replayed, log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null))
        assertEquals(AppendOutcome.Replayed, log.startTracking("t1"))
        assertEquals(1, state().doses.size)
        assertEquals(1_000L, state().doses.single().atEpochMs)
    }

    @Test fun theSameIdWithOtherContentIsAConflict() {
        log.startTracking("t1")
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.EVENT_ID_CONFLICT),
            log.noteDose("d1", "3", DoseOrigin.USER_NOTE, null))
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.EVENT_ID_CONFLICT), log.voidDose("d1", "d1"))
        assertEquals("2", state().doses.single().unitsText)
    }

    @Test fun invalidDosesAreRejectedWithStableCodes() {
        log.startTracking("t1")
        val cases = listOf(
            Triple("0", DoseOrigin.USER_NOTE, null) to DoseLedgerCodes.UNITS_NOT_POSITIVE,
            Triple("", DoseOrigin.USER_NOTE, null) to DoseLedgerCodes.UNITS_NOT_CANONICAL,
            Triple("1.50", DoseOrigin.USER_NOTE, null) to DoseLedgerCodes.UNITS_NOT_CANONICAL,
            Triple("-1", DoseOrigin.USER_NOTE, null) to DoseLedgerCodes.UNITS_NOT_CANONICAL,
            Triple("1.2345", DoseOrigin.USER_NOTE, null) to DoseLedgerCodes.UNITS_NOT_CANONICAL,
            Triple("1", DoseOrigin.USER_NOTE, sha) to DoseLedgerCodes.FINGERPRINT_ORIGIN_MISMATCH,
            Triple("1", DoseOrigin.TEST_CALCULATION, null) to DoseLedgerCodes.FINGERPRINT_ORIGIN_MISMATCH,
            Triple("1", DoseOrigin.TEST_CALCULATION, sha.copy(inputSha256 = "xyz")) to DoseLedgerCodes.INVALID_FINGERPRINT,
            Triple("1", DoseOrigin.TEST_CALCULATION, sha.copy(requestText = "")) to DoseLedgerCodes.INVALID_CALCULATION_RECORD,
            Triple("1", DoseOrigin.TEST_CALCULATION, sha.copy(resultText = "x".repeat(CalculationRecord.MAX_TEXT_LENGTH + 1))) to
                DoseLedgerCodes.INVALID_CALCULATION_RECORD,
        )
        cases.forEachIndexed { index, (input, code) ->
            assertEquals(AppendOutcome.Rejected(code), log.noteDose("d$index", input.first, input.second, input.third))
        }
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.INVALID_EVENT_ID),
            log.noteDose("bad id", "1", DoseOrigin.USER_NOTE, null))
        assertTrue(state().doses.isEmpty())
    }

    @Test fun aClockBehindTheTrackingStartRejectsTheDose() {
        log.startTracking("t1")
        now = 500
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.CLOCK_BEFORE_TRACKING),
            log.noteDose("d1", "1", DoseOrigin.USER_NOTE, null))
    }

    @Test fun voidingKeepsTheDoseForAuditAndCannotBeRepeated() {
        log.startTracking("t1")
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        log.noteDose("d2", "3", DoseOrigin.USER_NOTE, null)
        assertEquals(AppendOutcome.Appended, log.voidDose("v1", "d1"))
        assertEquals(listOf("d2"), state().doses.map { it.eventId })
        assertEquals(listOf("d1"), state().voided.map { it.eventId })
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.ALREADY_VOIDED), log.voidDose("v2", "d1"))
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.UNKNOWN_DOSE), log.voidDose("v3", "nope"))
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.UNKNOWN_DOSE), log.voidDose("v4", "t1"))
        assertEquals(AppendOutcome.Replayed, log.voidDose("v1", "d1"))
    }

    @Test fun inconsistentEventsDoNotFold() {
        val start = DoseEvent.TrackingStarted("t1", 1, "w")
        val dose = DoseEvent.Dose("d1", 2, "w", "1", DoseOrigin.USER_NOTE, null)
        assertNull(LedgerState.fold(listOf(dose)))
        assertNull(LedgerState.fold(listOf(start, start)))
        assertNull(LedgerState.fold(listOf(start, dose, dose)))
        assertNull(LedgerState.fold(listOf(start, DoseEvent.Void("v1", 3, "w", "d1"))))
        assertNull(LedgerState.fold(listOf(start, dose.copy(unitsText = "0"))))
        assertEquals(LedgerState(1, listOf(dose), emptyList()), LedgerState.fold(listOf(start, dose)))
    }

    // ADR 0045: correction, stated instant and note.

    @Test fun aCorrectionReplacesTheDoseKeepsItForAuditAndCarriesItsOrigin() {
        log.startTracking("t1")
        now = 5_000
        log.noteDose("d1", "2", DoseOrigin.TEST_CALCULATION, sha)
        val original = state().doses.single()
        now = 9_000
        assertEquals(AppendOutcome.Appended, log.correctDose("c1", original, "2.5", 4_000, "antes de cenar"))
        val corrected = state().doses.single()
        assertEquals("c1", corrected.eventId)
        assertEquals(9_000L, corrected.atEpochMs)
        assertEquals(4_000L, corrected.takenAtEpochMs)
        assertEquals(DoseOrigin.TEST_CALCULATION, corrected.origin)
        assertEquals(sha, corrected.calculation)
        assertEquals("antes de cenar", corrected.note)
        assertEquals(listOf(original), state().replaced)
        assertTrue(state().voided.isEmpty())
        assertEquals(AppendOutcome.Replayed, log.correctDose("c1", original, "2.5", 4_000, "antes de cenar"))
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.EVENT_ID_CONFLICT),
            log.correctDose("c1", original, "3", 4_000, "antes de cenar"))
    }

    @Test fun aReplacedOrVoidedDoseCannotBeCorrectedOrVoidedAgain() {
        log.startTracking("t1")
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        log.noteDose("d2", "3", DoseOrigin.USER_NOTE, null)
        val d1 = state().doses[0]
        val d2 = state().doses[1]
        log.correctDose("c1", d1, "1", 1_000, null)
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.ALREADY_REPLACED), log.correctDose("c2", d1, "4", 1_000, null))
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.ALREADY_REPLACED), log.voidDose("v1", "d1"))
        log.voidDose("v2", "d2")
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.ALREADY_VOIDED), log.correctDose("c3", d2, "4", 1_000, null))
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.UNKNOWN_DOSE),
            log.correctDose("c4", d1.copy(eventId = "nope"), "4", 1_000, null))
        // A correction can itself be corrected and voided.
        val c1 = state().doses.single()
        assertEquals(AppendOutcome.Appended, log.correctDose("c5", c1, "1.5", 1_000, null))
        assertEquals(AppendOutcome.Appended, log.voidDose("v3", "c5"))
        assertTrue(state().doses.isEmpty())
        assertEquals(listOf("d1", "c1"), state().replaced.map { it.eventId })
    }

    @Test fun aStatedInstantIsNeverAfterTheNoteNorBeforeTheTrackingStart() {
        now = 1_000
        log.startTracking("t1")
        now = 5_000
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        val original = state().doses.single()
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.OCCURRED_AFTER_NOTE),
            log.correctDose("c1", original, "2", 5_001, null))
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.OCCURRED_BEFORE_TRACKING),
            log.correctDose("c2", original, "2", 999, null))
        assertEquals(AppendOutcome.Appended, log.correctDose("c3", original, "2", 1_000, null))
    }

    @Test fun aCorrectionKeepsTheOriginOfTheDoseItReplaces() {
        log.startTracking("t1")
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        val original = state().doses.single()
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.CORRECTION_ORIGIN_MISMATCH),
            ledger.append(DoseEvent.Dose("c1", 1_000, "w", "2", DoseOrigin.TEST_CALCULATION, sha, 1_000, null, original.eventId)))
    }

    @Test fun invalidNotesAndReferencesAreRejected() {
        log.startTracking("t1")
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        val original = state().doses.single()
        listOf(" ", "a\nb", "x".repeat(DoseEvents.MAX_NOTE_LENGTH + 1)).forEachIndexed { index, note ->
            assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.INVALID_NOTE), log.correctDose("c$index", original, "2", 1_000, note))
        }
        assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.INVALID_EVENT_ID),
            ledger.append(DoseEvent.Dose("c9", 1_000, "w", "2", DoseOrigin.USER_NOTE, null, null, null, "c9")))
        assertEquals(AppendOutcome.Appended, log.correctDose("c8", original, "2", 1_000, "x".repeat(DoseEvents.MAX_NOTE_LENGTH)))
    }

    @Test fun aCorrectionOfAnUnknownDoseDoesNotFold() {
        val start = DoseEvent.TrackingStarted("t1", 1, "w")
        val dose = DoseEvent.Dose("d1", 2, "w", "1", DoseOrigin.USER_NOTE, null)
        val correction = DoseEvent.Dose("c1", 3, "w", "2", DoseOrigin.USER_NOTE, null, 2, null, "d1")
        assertNull(LedgerState.fold(listOf(start, correction)))
        assertNull(LedgerState.fold(listOf(start, dose, correction, correction.copy(eventId = "c2"))))
        assertEquals(LedgerState(1, listOf(correction), emptyList(), listOf(dose)),
            LedgerState.fold(listOf(start, dose, correction)))
    }
}
