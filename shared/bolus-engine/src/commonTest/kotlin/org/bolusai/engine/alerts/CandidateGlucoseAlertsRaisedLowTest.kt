package org.bolusai.engine.alerts

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** ADR 0115: the raised low limit of the hypoglycaemia warning. Without it the Legacy vectors are the proof (ADR 0053). */
class CandidateGlucoseAlertsRaisedLowTest {
    private val balanced = AlertPreferences(true, AlertMode.BALANCED, 23 * 60, 7 * 60, 20, 120)
    private val noon = 12 * 3600
    private var now = 1_791_799_200_000L
    private var next = 0
    private var episodes = emptyList<AlertEpisode>()

    private fun hypo() = episodes.single { it.kind == AlertKind.HYPO_RISK }

    /** One evaluation of a steady glucose five minutes after the previous one: slope 0 unless [before] says otherwise. */
    private fun step(current: Int, raised: Int?, before: Int = current, minutes: Int = 5): AlertCycle {
        now += minutes * 60_000L
        val glucose = AlertGlucose.Readings(listOf(AlertReading(now - 300_000L, before), AlertReading(now, current)))
        return CandidateGlucoseAlerts.cycle(episodes, balanced, AlertInput(now, glucose, AlertIob.Known(0.0),
            AlertMeals.Known(emptyList()), raised), noon) { "e${++next}" }.also { episodes = it.episodes }
    }

    @Test
    fun withoutARaisedLimitNothingIsEarly() {
        for (value in listOf(76, 80, 81, 100, 101)) {
            episodes = emptyList()
            assertNull(step(value, null).notify, "$value")
            assertEquals(emptyList(), episodes, "$value")
        }
        assertEquals(AlertVariant.HYPO_RISK, step(75, null).notify?.variant)
    }

    @Test
    fun theWarningSoundsAtTheRaisedLimitAndSaysWhichOne() {
        for (limit in listOf(100, 80)) {
            episodes = emptyList()
            assertNull(step(limit + 1, limit).notify)
            assertEquals(emptyList(), episodes)
            val notice = assertNotNull(step(limit, limit).notify)
            assertEquals(AlertVariant.HYPO_RISK_EXERCISE, notice.variant)
            assertEquals(AlertKind.HYPO_RISK, notice.kind)
            assertEquals(AlertSeverity.CRITICAL, notice.severity)
            assertEquals("hypo_risk:active", notice.fingerprint)
            assertEquals(limit.toString(), notice.detail)
        }
    }

    @Test
    fun theFixedRulesKeepTheirOwnTextUnderARaisedLimit() {
        assertEquals(AlertVariant.HYPO_RISK, step(75, 100).notify?.variant)
        assertNull(hypo().detail)
        // Falling 3 mg/dL per minute from 125: 65 in 20 minutes, the prediction rule of ADR 0053, unchanged.
        episodes = emptyList()
        assertEquals(AlertVariant.HYPO_RISK, step(125, 100, before = 140).notify?.variant)
    }

    @Test
    fun anEpisodeDoesNotSwingBetweenRiskAndRecovery() {
        assertNotNull(step(80, 80).notify)
        for (value in listOf(81, 80, 84, 79, 82, 80)) {
            // Within the 20 minutes of the repeat nothing sounds, and no recovery is announced.
            assertNull(step(value, 80, minutes = 1).notify, "$value")
            assertEquals(1, episodes.size, "$value")
            assertEquals(AlertStatus.NOTIFIED, hypo().status, "$value")
        }
        step(85, 80)
        assertEquals(AlertStatus.RESOLVED, hypo().status)
        assertEquals(1, episodes.count { it.kind == AlertKind.HYPO_RECOVERY })
    }

    @Test
    fun recoveryDuringExerciseWaitsForTheRaisedLimitToo() {
        step(70, 100)
        step(90, 100)
        assertEquals(emptyList(), episodes.filter { it.kind == AlertKind.HYPO_RECOVERY })
        step(104, 100)
        assertEquals(emptyList(), episodes.filter { it.kind == AlertKind.HYPO_RECOVERY })
        step(105, 100)
        assertEquals(1, episodes.count { it.kind == AlertKind.HYPO_RECOVERY })
    }

    @Test
    fun noAnswerToTheEarlyWarningSilencesTheAlertOfTheFixedRules() {
        for (action in AlertAction.entries) {
            episodes = emptyList()
            val early = assertNotNull(step(95, 100).notify)
            episodes = CandidateGlucoseAlerts.act(episodes, early.id, action, now)
            assertNull(step(90, 100).notify, action.code)
            val low = assertNotNull(step(75, 100, before = 76).notify, action.code)
            assertEquals(AlertVariant.HYPO_RISK, low.variant)
            assertNull(low.acknowledgedAtEpochMs)
            assertNull(low.snoozedUntilEpochMs)
        }
    }

    /** Leaving and reaching the fixed rule again sounds as it does without the raised limit, also after an answer. */
    @Test
    fun aSecondLowSoundsAgainAsWithoutTheRaisedLimit() {
        for (raised in listOf(null, 80, 100)) {
            episodes = emptyList()
            val low = assertNotNull(step(70, raised).notify, "$raised")
            episodes = CandidateGlucoseAlerts.act(episodes, low.id, AlertAction.ACKNOWLEDGE, now)
            assertNull(step(78, raised).notify, "$raised")
            assertEquals(AlertVariant.HYPO_RISK, step(72, raised, before = 73).notify?.variant, "$raised")
        }
    }

    @Test
    fun aRapidDropStillHasItsOwnEpisodeBesideTheEarlyWarning() {
        // 104 falling 1.6 per minute: 72 in 20 minutes, a rapid drop and not a predicted low.
        step(100, 100)
        step(104, 100, before = 112)
        assertEquals(setOf(AlertKind.HYPO_RISK, AlertKind.RAPID_DROP), episodes.filter { it.status.active }.map { it.kind }.toSet())
    }

    @Test
    fun aLimitThatEndsClosesTheWarningWithoutAnnouncingARecovery() {
        for (after in listOf(80, null)) {
            episodes = emptyList()
            step(95, 100)
            assertNull(step(95, after).notify, "$after")
            assertEquals(AlertStatus.RESOLVED, hypo().status, "$after")
            assertEquals(1, episodes.size, "$after")
        }
        episodes = emptyList()
        step(95, 100)
        step(105, null)
        assertEquals(1, episodes.count { it.kind == AlertKind.HYPO_RECOVERY })
    }

    @Test
    fun aRaisedLimitNeverLowersTheRule() {
        assertFailsWith<IllegalArgumentException> { step(90, 75) }
        assertFailsWith<IllegalArgumentException> { step(90, 60) }
    }
}
