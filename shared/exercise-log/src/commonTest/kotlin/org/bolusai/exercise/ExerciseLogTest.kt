package org.bolusai.exercise

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** ADR 0115. Synthetic sessions only. */
class ExerciseLogTest {
    private val minute = 60_000L
    private val at = 1_798_200_000_000L
    private var now = at
    private val store = InMemoryExerciseLog()
    private val log = ExerciseHistory(store, { now }, "test/synthetic")

    private fun state() = (store.read() as ExerciseLogRead.Available).state
    private fun rejected(code: String) = ExerciseAppendOutcome.Rejected(code)

    @Test
    fun aSessionIsNotedWithItsStartMinutesAndIntensity() {
        assertEquals(ExerciseAppendOutcome.Appended, log.note("s1", at - 60 * minute, 45, ExerciseIntensity.MODERATE, "Bici"))
        val session = state().sessions.single()
        assertEquals(ExerciseEvent.Session("s1", at, "test/synthetic", at - 60 * minute, 45, ExerciseIntensity.MODERATE, "Bici"), session)
        assertEquals(at - 15 * minute, session.endedAtEpochMs)
        assertNull(state().running)
    }

    @Test
    fun whatCannotBeAnExerciseIsRejectedWithItsCause() {
        assertEquals(rejected(ExerciseLogCodes.INVALID_DURATION), log.note("s1", at, 0, ExerciseIntensity.LOW))
        assertEquals(rejected(ExerciseLogCodes.INVALID_DURATION), log.note("s1", at, 10_000, ExerciseIntensity.LOW))
        assertEquals(rejected(ExerciseLogCodes.STARTED_AFTER_NOTE), log.note("s1", at + 1, 30, ExerciseIntensity.LOW))
        assertEquals(rejected(ExerciseLogCodes.INVALID_NOTE), log.note("s1", at, 30, ExerciseIntensity.LOW, " "))
        assertEquals(rejected(ExerciseLogCodes.INVALID_NOTE), log.note("s1", at, 30, ExerciseIntensity.LOW, "a\nb"))
        assertEquals(rejected(ExerciseLogCodes.INVALID_EVENT_ID), log.note("s 1", at, 30, ExerciseIntensity.LOW))
        assertEquals(ExerciseLogState(emptyList()), state())
    }

    @Test
    fun aRunningSessionHasNoEndUntilItIsEnded() {
        assertEquals(ExerciseAppendOutcome.Appended, log.start("s1", ExerciseIntensity.HIGH))
        val running = checkNotNull(state().running)
        assertNull(running.endedAtEpochMs)
        now = at + 50 * minute
        assertEquals(rejected(ExerciseLogCodes.ALREADY_RUNNING), log.start("s2", ExerciseIntensity.LOW))
        // A finished one can still be noted while it runs.
        assertEquals(ExerciseAppendOutcome.Appended, log.note("s3", at - 300 * minute, 20, ExerciseIntensity.LOW))
        now = at + 50 * minute + 1
        assertEquals(ExerciseAppendOutcome.Appended, log.finish("s4", running))
        val ended = state().sessions.last()
        assertEquals(51, ended.durationMinutes)
        assertEquals(running.startedAtEpochMs, ended.startedAtEpochMs)
        assertEquals("s1", ended.replacesEventId)
        assertNull(state().running)
        assertEquals(listOf("s1"), state().replaced.map { it.eventId })
        assertEquals(rejected(ExerciseLogCodes.ALREADY_REPLACED), log.finish("s5", running))
        assertEquals(rejected(ExerciseLogCodes.NOT_RUNNING), log.finish("s5", ended))
    }

    @Test
    fun endingAtOnceCountsOneMinuteAndNoEndIsGuessedForAForgottenOne() {
        log.start("s1", ExerciseIntensity.LOW)
        assertEquals(ExerciseAppendOutcome.Appended, log.finish("s2", checkNotNull(state().running)))
        assertEquals(1, state().sessions.single().durationMinutes)
        log.start("s3", ExerciseIntensity.LOW)
        val running = checkNotNull(state().running)
        now = at + 10_000 * minute
        assertEquals(rejected(ExerciseLogCodes.INVALID_DURATION), log.finish("s4", running))
        assertEquals(running, state().running)
        assertEquals(ExerciseAppendOutcome.Appended,
            log.correct("s4", running, running.startedAtEpochMs, 40, running.intensity, null))
        now = at - minute
        log.start("s5", ExerciseIntensity.LOW)
        val later = checkNotNull(state().running)
        now = at - 2 * minute
        assertEquals(rejected(ExerciseLogCodes.STARTED_AFTER_NOTE), log.finish("s6", later))
    }

    @Test
    fun aCorrectionReplacesAndAVoidRemovesButBothStayStored() {
        log.note("s1", at - 60 * minute, 30, ExerciseIntensity.LOW)
        val first = state().sessions.single()
        assertEquals(ExerciseAppendOutcome.Appended, log.correct("s2", first, at - 90 * minute, 40, ExerciseIntensity.HIGH, "Pesas"))
        assertEquals(listOf("s2"), state().sessions.map { it.eventId })
        assertEquals(rejected(ExerciseLogCodes.ALREADY_REPLACED), log.void("v1", "s1"))
        assertEquals(ExerciseAppendOutcome.Appended, log.void("v1", "s2"))
        assertEquals(emptyList(), state().sessions)
        assertEquals(listOf("s2"), state().voided.map { it.eventId })
        assertEquals(rejected(ExerciseLogCodes.ALREADY_VOIDED), log.void("v2", "s2"))
        assertEquals(rejected(ExerciseLogCodes.UNKNOWN_SESSION), log.void("v2", "s9"))
        assertEquals(rejected(ExerciseLogCodes.UNKNOWN_SESSION), log.correct("s3", first.copy(eventId = "s9"), at, 5, ExerciseIntensity.LOW, null))
    }

    @Test
    fun aRunningSessionCanBeCorrectedAndStayRunning() {
        log.start("s1", ExerciseIntensity.LOW)
        val running = checkNotNull(state().running)
        assertEquals(ExerciseAppendOutcome.Appended, log.correct("s2", running, at - 10 * minute, null, ExerciseIntensity.HIGH, null))
        assertEquals("s2", state().running?.eventId)
        log.note("s3", at - 300 * minute, 20, ExerciseIntensity.LOW)
        val ended = state().sessions.last()
        assertEquals(rejected(ExerciseLogCodes.ALREADY_RUNNING), log.correct("s4", ended, at, null, ExerciseIntensity.LOW, null))
    }

    @Test
    fun aRetryIsAReplayAndAnotherIntentWithTheSameIdIsAConflict() {
        log.start("s1", ExerciseIntensity.LOW)
        now = at + 5_000
        assertEquals(ExerciseAppendOutcome.Replayed, log.start("s1", ExerciseIntensity.LOW))
        assertEquals(at, state().sessions.single().startedAtEpochMs)
        assertEquals(rejected(ExerciseLogCodes.EVENT_ID_CONFLICT), log.start("s1", ExerciseIntensity.HIGH))
        log.note("s2", at - 60 * minute, 10, ExerciseIntensity.LOW)
        now = at + 6_000
        assertEquals(ExerciseAppendOutcome.Replayed, log.note("s2", at - 60 * minute, 10, ExerciseIntensity.LOW))
        assertEquals(rejected(ExerciseLogCodes.EVENT_ID_CONFLICT), log.note("s2", at - 61 * minute, 10, ExerciseIntensity.LOW))
        assertEquals(rejected(ExerciseLogCodes.EVENT_ID_CONFLICT), log.void("s2", "s1"))
        assertEquals(2, state().sessions.size)
    }

    @Test
    fun inconsistentEventsAreNotAnEmptyLog() {
        fun session(id: String, minutes: Int?, replaces: String? = null) =
            ExerciseEvent.Session(id, at, "w", at, minutes, ExerciseIntensity.LOW, null, replaces)
        assertNull(ExerciseLogState.fold(listOf(session("a", 5), session("a", 5))))
        assertNull(ExerciseLogState.fold(listOf(session("a", 5, "b"))))
        assertNull(ExerciseLogState.fold(listOf(ExerciseEvent.Void("v", at, "w", "a"))))
        assertNull(ExerciseLogState.fold(listOf(session("a", null), session("b", null))))
        assertNull(ExerciseLogState.fold(listOf(session("a", 0))))
    }

    @Test
    fun intensityCodesAreStable() {
        assertEquals(listOf("low", "moderate", "high"), ExerciseIntensity.entries.map { it.code })
        assertEquals(ExerciseIntensity.HIGH, ExerciseIntensity.fromCode("high"))
        assertNull(ExerciseIntensity.fromCode("max"))
    }
}
