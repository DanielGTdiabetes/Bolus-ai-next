package org.bolusai.exercise

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** ADR 0115: 100 mg/dL while the exercise lasts and 80 mg/dL until 15 hours after its end. */
class ExerciseAlertRulesTest {
    private val minute = 60_000L
    private val hour = 60 * minute
    private val at = 1_798_200_000_000L

    private fun session(id: String, started: Long, minutes: Int?) =
        ExerciseEvent.Session(id, maxOf(started, at), "test/synthetic", started, minutes, ExerciseIntensity.MODERATE)

    private fun limit(now: Long, vararg sessions: ExerciseEvent.Session): Int? =
        ExerciseAlertRules.lowAtOrBelowMgDl(ExerciseAlertRules.moment(ExerciseLogState(sessions.toList()), now))

    @Test
    fun theFiguresAreTheOnesTheOwnerChose() {
        assertEquals(100, ExerciseAlertRules.DURING_LOW_AT_OR_BELOW_MGDL)
        assertEquals(80, ExerciseAlertRules.AFTER_LOW_AT_OR_BELOW_MGDL)
        assertEquals(15, ExerciseAlertRules.AFTER_HOURS)
        assertEquals("pending", ExerciseAlertRules.VALIDATION)
    }

    @Test
    fun noExerciseLeavesTheFixedRules() {
        assertNull(limit(at))
        assertEquals(ExerciseMoment.None, ExerciseAlertRules.moment(ExerciseLogState(emptyList()), at))
    }

    @Test
    fun theLimitFollowsTheExerciseToTheMillisecond() {
        val session = session("s1", at, 45)
        val end = at + 45 * minute
        assertNull(limit(at - 1, session))
        assertEquals(100, limit(at, session))
        assertEquals(100, limit(end - 1, session))
        assertEquals(80, limit(end, session))
        assertEquals(80, limit(end + 15 * hour - 1, session))
        assertNull(limit(end + 15 * hour, session))
    }

    @Test
    fun aRunningSessionCountsUntilThePersonEndsIt() {
        val running = session("s1", at, null)
        assertEquals(100, limit(at + 72 * hour, running))
        assertEquals(ExerciseMoment.During(running), ExerciseAlertRules.moment(ExerciseLogState(listOf(running)), at + 72 * hour))
        // Ended by a correction with its real minutes, the 15 hours count from that end.
        assertNull(limit(at + 72 * hour, session("s2", at, 60)))
    }

    @Test
    fun ofSeveralSessionsTheHigherLimitAndTheLastEndCount() {
        val ended = session("s1", at - 5 * hour, 60)
        val second = session("s2", at - 2 * hour, 30)
        assertEquals(ExerciseMoment.After(second, at - 90 * minute + 15 * hour),
            ExerciseAlertRules.moment(ExerciseLogState(listOf(second, ended)), at))
        val now = session("s3", at, 20)
        assertEquals(100, limit(at, ended, now, second))
    }
}
