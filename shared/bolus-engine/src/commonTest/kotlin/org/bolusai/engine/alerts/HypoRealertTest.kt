package org.bolusai.engine.alerts

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** ADR 0114: when an answered risk of hypoglycaemia notifies again. Synthetic readings every 5 minutes. */
class HypoRealertTest {
    private val t0 = 1_791_799_200_000L
    private val minute = 60_000L
    private val night = 3 * 3600
    private val noon = 12 * 3600
    /** Long repeats, so any notice seen here is one of the new rule. */
    private val preferences = AlertPreferences(true, AlertMode.QUIET, 23 * 60, 7 * 60, 600, 600)

    /** The state of the phone between evaluations. */
    private inner class Phone(var preferences: AlertPreferences = this@HypoRealertTest.preferences, val second: Int = noon) {
        var episodes = emptyList<AlertEpisode>()
        var followUp: HypoFollowUp? = null
        private var next = 0
        private val history = mutableListOf<AlertReading>()
        val hypo get() = episodes.single { it.kind == AlertKind.HYPO_RISK }

        /** A reading of [mgDl] measured at [at] minutes and evaluated then. */
        fun reading(at: Long, mgDl: Int): HypoRealertCycle {
            history += AlertReading(t0 + at * minute, mgDl)
            return evaluate(at, AlertGlucose.Readings(history.toList()))
        }

        fun evaluate(at: Long, glucose: AlertGlucose = AlertGlucose.Readings(history.toList())): HypoRealertCycle =
            HypoRealert.cycle(followUp, episodes, preferences, AlertInput(t0 + at * minute, glucose, AlertIob.Known(0.0),
                AlertMeals.Known(emptyList())), second) { "e${++next}" }.also {
                episodes = it.cycle.episodes
                followUp = it.followUp
                assertFalse(it.usableForTreatment)
            }

        fun press(at: Long, action: AlertAction) {
            val answer = HypoRealert.act(followUp, episodes, hypo.id, action, t0 + at * minute)
            episodes = answer.episodes
            followUp = answer.followUp
        }
    }

    private fun answered(action: AlertAction, mgDl: Int = 66, phone: Phone = Phone()): Phone = phone.apply {
        assertNotNull(reading(0, mgDl).cycle.notify)
        press(1, action)
    }

    @Test
    fun theFiguresAreThoseAlreadyInTheProject() {
        assertEquals(54, HypoRealertRules.LEVEL_2_BELOW_MGDL)
        assertEquals(70, HypoRealertRules.STILL_LOW_BELOW_MGDL)
        assertEquals(15, HypoRealertRules.RECHECK_MINUTES)
        assertEquals(15.0, HypoRealertRules.FRESH_UP_TO_MINUTES)
    }

    @Test
    fun aReadingBelow54NotifiesAgainOnceWhateverButtonWasPressed() {
        for (action in AlertAction.entries) for (second in listOf(noon, night)) {
            val phone = answered(action, phone = Phone(second = second))
            assertNull(phone.reading(5, 54).cycle.notify, "$action: 54 is not below 54")
            val again = phone.reading(10, 53)
            assertEquals(HypoRealertReason.BELOW_LEVEL_2, again.reopened, "$action")
            assertEquals(phone.hypo, again.cycle.notify, "$action")
            assertEquals(AlertStatus.NOTIFIED, phone.hypo.status)
            assertNull(phone.hypo.snoozedUntilEpochMs)
            // Once per episode: answered again, a lower reading is silent.
            phone.press(11, action)
            val lower = phone.reading(15, 45)
            assertNull(lower.cycle.notify, "$action")
            assertNull(lower.reopened)
        }
    }

    @Test
    fun fifteenMinutesAfterEntendidoOrDescartarItNotifiesAgainIfItDoesNotRise() {
        for (action in listOf(AlertAction.ACKNOWLEDGE, AlertAction.DISMISS)) for (last in listOf(60, 66)) {
            val phone = answered(action)
            assertNull(phone.reading(5, 64).cycle.notify)
            assertNull(phone.reading(10, 62).cycle.notify)
            assertNull(phone.reading(15, last).cycle.notify, "14 minutes after the button")
            val again = phone.evaluate(16)
            assertEquals(HypoRealertReason.STILL_LOW, again.reopened, "$action $last")
            assertEquals(phone.hypo.id, again.cycle.notify?.id)
            // Pressing again starts the 15 minutes again, against the reading of this second button.
            phone.press(17, action)
            assertNull(phone.reading(20, last).cycle.notify)
            assertNull(phone.reading(30, last).cycle.notify)
            assertEquals(HypoRealertReason.STILL_LOW, phone.reading(32, last).reopened)
        }
    }

    @Test
    fun itStaysSilentWhenItRisesOrIsNoLongerBelow70() {
        for ((atButton, later) in listOf(66 to 67, 72 to 70, 72 to 71)) {
            val phone = answered(AlertAction.ACKNOWLEDGE, atButton)
            assertNull(phone.reading(16, later).cycle.notify, "$atButton then $later")
            assertEquals(AlertStatus.MONITORING, phone.hypo.status)
        }
    }

    @Test
    fun thirtyMinutesAreThirtyMinutesOfSilenceAbove54() {
        val phone = answered(AlertAction.SNOOZE)
        for (at in 5L..30L step 5) assertNull(phone.reading(at, 60).cycle.notify, "minute $at")
        assertEquals(AlertStatus.SNOOZED, phone.hypo.status)
        // At its end the episode is due as it was before ADR 0114: by the repeat of the preferences.
        assertNull(phone.evaluate(31).cycle.notify)
        assertEquals(AlertStatus.OPEN, phone.hypo.status)
        phone.preferences = phone.preferences.copy(repeatCriticalMinutes = 30)
        val repeated = phone.evaluate(32)
        assertEquals(phone.hypo.id, repeated.cycle.notify?.id)
        assertNull(repeated.reopened, "the usual repeat is not one of the new rule")
    }

    @Test
    fun staleFutureOrMissingReadingsNeverNotifyAgain() {
        // The same reading, evaluated again after the button, is the one the person already saw.
        val seen = answered(AlertAction.ACKNOWLEDGE, 50)
        assertNull(seen.evaluate(5).cycle.notify)
        assertNull(seen.evaluate(15).cycle.notify)
        // Past 15 minutes of age it is stale: the episode is resolved as before, without a notice.
        val stale = answered(AlertAction.ACKNOWLEDGE)
        assertNull(stale.evaluate(17).cycle.notify)
        assertEquals(AlertStatus.RESOLVED, stale.hypo.status)
        assertNull(stale.followUp)
        val missing = answered(AlertAction.DISMISS)
        assertNull(missing.evaluate(16, AlertGlucose.Unavailable("glucose.source_unavailable")).cycle.notify)
        val future = answered(AlertAction.SNOOZE)
        assertNull(future.evaluate(5, AlertGlucose.Readings(listOf(AlertReading(t0 + 9 * minute, 50)))).cycle.notify)
    }

    @Test
    fun withoutTheReadingOfTheButtonOnlyTheLevel2RuleApplies() {
        val phone = answered(AlertAction.ACKNOWLEDGE)
        // An episode answered before the store kept anything of this rule.
        phone.followUp = null
        assertNull(phone.reading(10, 60).cycle.notify)
        assertNull(phone.reading(20, 58).cycle.notify)
        assertEquals(HypoRealertReason.BELOW_LEVEL_2, phone.reading(25, 53).reopened)
    }

    @Test
    fun aResolvedAndReopenedEpisodeStartsAgainFromNothing() {
        val phone = answered(AlertAction.SNOOZE)
        assertEquals(HypoRealertReason.BELOW_LEVEL_2, phone.reading(5, 50).reopened)
        phone.press(6, AlertAction.SNOOZE)
        // One reading out of the risk resolves the episode, as before ADR 0114.
        phone.reading(10, 78)
        assertEquals(AlertStatus.RESOLVED, phone.hypo.status)
        assertNull(phone.followUp)
        val opened = phone.reading(15, 66)
        assertEquals(phone.hypo.id, opened.cycle.notify?.id)
        assertNull(opened.reopened, "opening an episode is not a repeat of an answered one")
        assertEquals(HypoFollowUp(phone.hypo.id, t0 + 15 * minute, AlertReading(t0 + 15 * minute, 66), null, null),
            phone.followUp)
    }

    @Test
    fun anUnansweredEpisodeIsTheUnchangedEvaluation() {
        val values = listOf(120, 90, 74, 66, 53, 50, 60, 78, 85, 190, 200, 210, 220, 60)
        var episodes = emptyList<AlertEpisode>()
        val phone = Phone(AlertPreferences(true, AlertMode.ACTIVE, 23 * 60, 7 * 60, 10, 20))
        val history = mutableListOf<AlertReading>()
        var next = 0
        values.forEachIndexed { i, value ->
            history += AlertReading(t0 + i * 5 * minute, value)
            val expected = CandidateGlucoseAlerts.cycle(episodes, phone.preferences, AlertInput(t0 + i * 5 * minute,
                AlertGlucose.Readings(history.toList()), AlertIob.Known(0.0), AlertMeals.Known(emptyList())), noon) { "e${++next}" }
            episodes = expected.episodes
            val actual = phone.reading(i * 5L, value)
            assertEquals(expected, actual.cycle, "step $i")
            assertNull(actual.reopened)
        }
    }

    @Test
    fun alertsTurnedOffNeverNotifyAgain() {
        val phone = answered(AlertAction.ACKNOWLEDGE)
        phone.preferences = phone.preferences.copy(enabled = false)
        val off = phone.reading(5, 50)
        assertNull(off.cycle.notify)
        assertNull(off.followUp)
    }

    @Test
    fun aButtonOfAnotherEpisodeOrOfAResolvedOneChangesNothingHere() {
        val phone = answered(AlertAction.ACKNOWLEDGE)
        phone.reading(10, 85)
        val recovery = phone.episodes.single { it.kind == AlertKind.HYPO_RECOVERY }
        assertNull(HypoRealert.act(phone.followUp, phone.episodes, recovery.id, AlertAction.DISMISS, t0).followUp)
        val resolved = HypoRealert.act(null, phone.episodes, phone.hypo.id, AlertAction.SNOOZE, t0 + 11 * minute)
        assertEquals(HypoRealertAnswer(phone.episodes, null), resolved)
    }
}
