package org.bolusai.engine.alerts

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** ADR 0122, which takes in ADR 0114: when an answered risk of hypoglycaemia sounds again. Synthetic readings every 5 minutes. */
class AlertEventsTest {
    private val t0 = 1_791_799_200_000L
    private val minute = 60_000L
    private val night = 3 * 3600
    private val noon = 12 * 3600
    /** Long repeats, so any notice seen here is one of the new rule. */
    private val preferences = AlertPreferences(true, AlertMode.QUIET, 23 * 60, 7 * 60, 600, 600)

    /** The state of the phone between evaluations. */
    private inner class Phone(var preferences: AlertPreferences = this@AlertEventsTest.preferences, val second: Int = noon) {
        var episodes = emptyList<AlertEpisode>()
        var events = AlertEventState()
        private var next = 0
        private val history = mutableListOf<AlertReading>()
        val hypo get() = episodes.single { it.kind == AlertKind.HYPO_RISK }

        /** A reading of [mgDl] measured at [at] minutes and evaluated then. */
        fun reading(at: Long, mgDl: Int): AlertEventCycle {
            history += AlertReading(t0 + at * minute, mgDl)
            return evaluate(at, AlertGlucose.Readings(history.toList()))
        }

        fun evaluate(at: Long, glucose: AlertGlucose = AlertGlucose.Readings(history.toList())): AlertEventCycle =
            AlertEvents.cycle(events, episodes, preferences, AlertInput(t0 + at * minute, glucose, AlertIob.Known(0.0),
                AlertMeals.Known(emptyList())), second) { "e${++next}" }.also {
                episodes = it.cycle.episodes
                events = it.state
                assertFalse(it.usableForTreatment)
            }

        fun press(at: Long, action: AlertAction) {
            val answer = AlertEvents.act(events, episodes, hypo.id, action, t0 + at * minute)
            episodes = answer.episodes
            events = answer.state
        }
    }

    private fun answered(action: AlertAction, mgDl: Int = 66, phone: Phone = Phone()): Phone = phone.apply {
        assertNotNull(reading(0, mgDl).cycle.notify)
        press(1, action)
    }

    @Test
    fun theFiguresAreThoseAlreadyInTheProject() {
        assertEquals(54, AlertEventRules.LEVEL_2_BELOW_MGDL)
        assertEquals(70, AlertEventRules.STILL_LOW_BELOW_MGDL)
        assertEquals(15, AlertEventRules.RECHECK_MINUTES)
        assertEquals(15.0, AlertEventRules.FRESH_UP_TO_MINUTES)
    }

    @Test
    fun aReadingBelow54NotifiesAgainOnceWhateverButtonWasPressed() {
        for (action in AlertAction.entries) for (second in listOf(noon, night)) {
            val phone = answered(action, phone = Phone(second = second))
            assertNull(phone.reading(5, 54).cycle.notify, "$action: 54 is not below 54")
            val again = phone.reading(10, 53)
            assertEquals(AlertAgainReason.BELOW_LEVEL_2, again.again, "$action")
            assertEquals(phone.hypo, again.cycle.notify, "$action")
            assertEquals(AlertStatus.NOTIFIED, phone.hypo.status)
            assertNull(phone.hypo.snoozedUntilEpochMs)
            // Once per episode: answered again, a lower reading is silent.
            phone.press(11, action)
            val lower = phone.reading(15, 45)
            assertNull(lower.cycle.notify, "$action")
            assertNull(lower.again)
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
            assertEquals(AlertAgainReason.STILL_LOW, again.again, "$action $last")
            assertEquals(phone.hypo.id, again.cycle.notify?.id)
            // Pressing again starts the 15 minutes again, against the reading of this second button.
            phone.press(17, action)
            assertNull(phone.reading(20, last).cycle.notify)
            assertNull(phone.reading(30, last).cycle.notify)
            assertEquals(AlertAgainReason.STILL_LOW, phone.reading(32, last).again)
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
        // The silence is of thirty minutes, not of the repeat of the preferences, here 600: still low, it sounds.
        val ended = phone.evaluate(31)
        assertEquals(phone.hypo.id, ended.cycle.notify?.id)
        assertNull(ended.again, "the end of a pause is not an answered notice that comes back")
        // Unanswered, it then repeats as the preferences say.
        assertNull(phone.reading(35, 60).cycle.notify)
        phone.preferences = phone.preferences.copy(repeatCriticalMinutes = 20)
        assertEquals(phone.hypo.id, phone.reading(51, 60).cycle.notify?.id)
    }

    @Test
    fun staleFutureOrMissingReadingsNeverNotifyAgain() {
        // The same reading, evaluated again after the button, is the one the person already saw.
        val seen = answered(AlertAction.ACKNOWLEDGE, 50)
        assertNull(seen.evaluate(5).cycle.notify)
        assertNull(seen.evaluate(15).cycle.notify)
        // Past 15 minutes of age it is stale: nothing sounds and the low is not closed either.
        val stale = answered(AlertAction.ACKNOWLEDGE)
        assertNull(stale.evaluate(17).cycle.notify)
        assertEquals(AlertStatus.MONITORING, stale.hypo.status)
        val missing = answered(AlertAction.DISMISS)
        assertNull(missing.evaluate(16, AlertGlucose.Unavailable("glucose.source_unavailable")).cycle.notify)
        val future = answered(AlertAction.SNOOZE)
        assertNull(future.evaluate(5, AlertGlucose.Readings(listOf(AlertReading(t0 + 9 * minute, 50)))).cycle.notify)
    }

    /** A lost or unreadable state, or an episode answered before this rule existed: what cannot be told sounds. */
    @Test
    fun withoutWhatIsRememberedAnAnsweredLowSounds() {
        for (action in AlertAction.entries) {
            val phone = answered(action)
            phone.events = AlertEventState()
            assertEquals(phone.hypo.id, phone.reading(5, 66).cycle.notify?.id, "$action")
            assertEquals(AlertStatus.NOTIFIED, phone.hypo.status)
        }
    }

    /** The reading of the button is not known: «without having risen» cannot be told, so it sounds. */
    @Test
    fun withoutTheReadingOfTheButtonItSoundsAtFifteenMinutes() {
        val phone = answered(AlertAction.ACKNOWLEDGE)
        phone.events = phone.events.copy(low = phone.events.low.copy(answer =
            phone.events.low.answer!!.copy(seen = null, checkMgDl = null)))
        assertNull(phone.reading(10, 68).cycle.notify)
        assertEquals(AlertAgainReason.STILL_LOW, phone.reading(16, 69).again)
    }

    @Test
    fun aReadingOutOfTheRulesDoesNotStartTheEventAgain() {
        val phone = answered(AlertAction.SNOOZE)
        assertEquals(AlertAgainReason.BELOW_LEVEL_2, phone.reading(5, 50).again)
        phone.press(6, AlertAction.SNOOZE)
        assertNull(phone.reading(10, 78).cycle.notify)
        assertEquals(AlertStatus.SNOOZED, phone.hypo.status)
        assertNull(phone.reading(15, 66).cycle.notify)
        // From 54 or more, a new fall below 54 is a new fact, also inside the pause.
        assertEquals(AlertAgainReason.BELOW_LEVEL_2, phone.reading(20, 53).again)
    }

    @Test
    fun anUnansweredEpisodeIsTheUnchangedEvaluation() {
        val values = listOf(120, 90, 74, 66, 53, 50, 60, 78, 85, 190, 200, 210, 220, 60)
        var episodes = emptyList<AlertEpisode>()
        // Balanced: with every severity, the rise and the high after it are one alarm here and two there (rule 5).
        val phone = Phone(AlertPreferences(true, AlertMode.BALANCED, 23 * 60, 7 * 60, 10, 20))
        val history = mutableListOf<AlertReading>()
        var next = 0
        values.forEachIndexed { i, value ->
            history += AlertReading(t0 + i * 5 * minute, value)
            val expected = CandidateGlucoseAlerts.cycle(episodes, phone.preferences, AlertInput(t0 + i * 5 * minute,
                AlertGlucose.Readings(history.toList()), AlertIob.Known(0.0), AlertMeals.Known(emptyList())), noon) { "e${++next}" }
            episodes = expected.episodes
            val actual = phone.reading(i * 5L, value)
            assertEquals(expected, actual.cycle, "step $i")
            assertNull(actual.again)
        }
    }

    @Test
    fun alertsTurnedOffNeverNotifyAgain() {
        val phone = answered(AlertAction.ACKNOWLEDGE)
        phone.preferences = phone.preferences.copy(enabled = false)
        val off = phone.reading(5, 50)
        assertNull(off.cycle.notify)
        assertEquals(AlertEventState(), off.state)
    }

    @Test
    fun aButtonOfTheRecoveryOrOfAResolvedLowAnswersNoLow() {
        val phone = Phone()
        phone.reading(0, 66)
        phone.reading(10, 85)
        val recovery = phone.episodes.single { it.kind == AlertKind.HYPO_RECOVERY }
        assertEquals(phone.events, AlertEvents.act(phone.events, phone.episodes, recovery.id, AlertAction.DISMISS, t0 + 11 * minute).state)
        assertEquals(AlertEventAnswer(phone.episodes, phone.events),
            AlertEvents.act(phone.events, phone.episodes, phone.hypo.id, AlertAction.SNOOZE, t0 + 11 * minute))
    }

    /** «Entendido» holds until 15 minutes at 80 or more without falling; the next low is then a new one, at 75. */
    @Test
    fun anAnsweredLowIsOverAfterFifteenSteadyMinutesAt80() {
        for (action in listOf(AlertAction.ACKNOWLEDGE, AlertAction.DISMISS)) {
            val early = answered(action)
            listOf(72, 79, 84, 88, 90).forEachIndexed { i, v -> assertNull(early.reading(5L + i * 5, v).cycle.notify) }
            // Ten minutes at 80 or more: 74 is the same low, and only below 70 it sounds.
            assertNull(early.reading(30, 74).cycle.notify)
            assertEquals(AlertAgainReason.FELL_AGAIN, early.reading(35, 69).again, "$action")

            val over = answered(action)
            listOf(72, 79, 84, 88, 90, 92).forEachIndexed { i, v -> over.reading(5L + i * 5, v) }
            assertNull(over.events.low.answer)
            val next = over.reading(35, 74)
            assertEquals(over.hypo.id, next.cycle.notify?.id, "$action")
            assertNull(next.again)
        }
    }

    /** At 80 or more but falling the 15 minutes do not count, so the low is not declared over on the way down. */
    @Test
    fun fallingReadingsDoNotEndAnAnsweredLow() {
        val phone = answered(AlertAction.ACKNOWLEDGE)
        phone.reading(5, 130)
        for ((i, v) in listOf(120, 108, 98, 90).withIndex()) phone.reading(10L + i * 5, v)
        assertNotNull(phone.events.low.answer)
    }

    /** Risen a little and stuck: each rise starts another 15 minutes, so a low that stays does not go quiet for good. */
    @Test
    fun aLowThatRisesAndStopsSoundsFifteenMinutesLater() {
        val phone = answered(AlertAction.ACKNOWLEDGE, 60)
        for (at in 5L..30L step 5) assertNull(phone.reading(at, 63).cycle.notify, "minute $at")
        assertEquals(AlertAgainReason.STILL_LOW, phone.reading(35, 63).again)
    }

    /** Answered below 54, it is not silent for longer than 15 minutes there, risen or not. */
    @Test
    fun belowLevel2AnAnswerLastsFifteenMinutes() {
        val phone = answered(AlertAction.ACKNOWLEDGE, 45)
        assertEquals(AlertAgainReason.BELOW_LEVEL_2, phone.reading(5, 45).again)
        phone.press(6, AlertAction.ACKNOWLEDGE)
        for (at in 10L..20L step 5) assertNull(phone.reading(at, 50).cycle.notify)
        assertEquals(AlertAgainReason.BELOW_LEVEL_2, phone.reading(25, 51).again)
    }

    /** Rule 6: whatever is missing, a low stays open; unanswered it stays pending and repeats. */
    @Test
    fun noMissingReadingClosesALow() {
        for (glucose in listOf(AlertGlucose.Unavailable("glucose.log_unreadable"), AlertGlucose.Readings(emptyList()))) {
            val phone = Phone(preferences.copy(repeatCriticalMinutes = 20))
            phone.reading(0, 66)
            assertNull(phone.evaluate(5, glucose).cycle.notify)
            assertEquals(AlertStatus.NOTIFIED, phone.hypo.status)
            assertEquals(phone.hypo.id, phone.evaluate(20, glucose).cycle.notify?.id)
        }
    }

    /** Thirty minutes without readings pass like any others: the pause does not wait for the sensor. */
    @Test
    fun aPauseEndsWithoutReadings() {
        val phone = answered(AlertAction.SNOOZE)
        assertNull(phone.evaluate(30).cycle.notify)
        assertEquals(phone.hypo.id, phone.evaluate(31).cycle.notify?.id)
    }

    /** More than 30 minutes without readings: nobody knows whether the low ended, so an answer does not outlive them. */
    @Test
    fun anAnswerDoesNotOutliveALongGap() {
        for (action in listOf(AlertAction.ACKNOWLEDGE, AlertAction.DISMISS)) {
            val short = answered(action, 72)
            short.evaluate(20)
            assertNull(short.reading(30, 73).cycle.notify)
            val long = answered(action, 72)
            long.evaluate(20)
            assertEquals(long.hypo.id, long.reading(31, 73).cycle.notify?.id, "$action")
        }
    }

    /** A clock moved back would stretch the pause and the repeats: the answer is forgotten and the low sounds. */
    @Test
    fun aClockMovedBackNeverStretchesASilence() {
        for (action in AlertAction.entries) {
            val phone = answered(action)
            val back = AlertGlucose.Readings(listOf(AlertReading(t0 - 60 * minute, 66)))
            assertEquals(phone.hypo.id, phone.evaluate(-60, back).cycle.notify?.id, "$action")
        }
        val pending = Phone(preferences.copy(repeatCriticalMinutes = 20))
        pending.reading(0, 66)
        assertNotNull(pending.evaluate(-60, AlertGlucose.Readings(listOf(AlertReading(t0 - 60 * minute, 66)))).cycle.notify)
        // Forward, the pause ends before; it is never longer.
        assertNotNull(answered(AlertAction.SNOOZE).reading(180, 66).cycle.notify)
    }

    /** Readings that arrive together are taken one by one: the recovery between two evaluations is not lost. */
    @Test
    fun readingsThatArriveTogetherCountOneByOne() {
        val phone = answered(AlertAction.ACKNOWLEDGE)
        val late = listOf(66, 75, 84, 88, 92, 95, 74).mapIndexed { i, v -> AlertReading(t0 + i * 5 * minute, v) }
        assertEquals(phone.hypo.id, phone.evaluate(30, AlertGlucose.Readings(late)).cycle.notify?.id)
    }
}
