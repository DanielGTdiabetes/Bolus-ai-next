package org.bolusai.next.alerts

import org.bolusai.engine.alerts.AlertAction
import org.bolusai.engine.alerts.AlertEpisode
import org.bolusai.engine.alerts.AlertGlucose
import org.bolusai.engine.alerts.AlertInput
import org.bolusai.engine.alerts.AlertIob
import org.bolusai.engine.alerts.AlertKind
import org.bolusai.engine.alerts.AlertMeal
import org.bolusai.engine.alerts.AlertMeals
import org.bolusai.engine.alerts.AlertMode
import org.bolusai.engine.alerts.AlertPreferences
import org.bolusai.engine.alerts.AlertReading
import org.bolusai.engine.alerts.AlertStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/**
 * Diagnosis of 2026-12-25 (alarms that come back before the 30 minutes), the part of the phone: races between an
 * evaluation and a button, and what is on screen. The rules of ADR 0122 fixed each of them. Synthetic data only.
 */
class AlertOverlapAppTest {
    /** In memory; [onClose] runs once when a transaction has ended, the gap in which another thread can get in. */
    private class MemoryStore(var data: GlucoseAlertData, var fail: Boolean = false) : GlucoseAlertStore {
        var onClose: (() -> Unit)? = null
        override fun read(): GlucoseAlertRead = GlucoseAlertRead.Available(data)
        override fun update(change: (GlucoseAlertData) -> GlucoseAlertData?): GlucoseAlertRead {
            if (fail) return GlucoseAlertRead.Failed(GlucoseAlertCodes.WRITE_FAILED)
            change(data)?.let { data = it }
            return GlucoseAlertRead.Available(data)
        }
        override fun close() { onClose?.also { onClose = null }?.invoke() }
    }

    /** What Android would do: [events] in order, and the notices left on [screen]. */
    private class Notices : AlertNotices {
        val events = mutableListOf<String>()
        val screen = linkedMapOf<String, AlertKind>()
        override fun show(episode: AlertEpisode, iob: AlertIob) {
            events += "sounds ${episode.kind.code}"
            screen[episode.id] = episode.kind
        }
        override fun showSilently(episode: AlertEpisode, iob: AlertIob) {
            events += "shows ${episode.kind.code}"
            screen[episode.id] = episode.kind
        }
        override fun keepOnly(keep: Set<String>) { screen.keys.retainAll(keep) }
        override fun withdraw(episodeId: String) {
            events += "withdrawn"
            screen.remove(episodeId)
        }
    }

    private val noon = 1_791_799_200_000L
    private val minute = 60_000L
    private val preferences = AlertPreferences(true, AlertMode.BALANCED, 23 * 60, 7 * 60, 20, 120)
    private val store = MemoryStore(GlucoseAlertData(preferences, emptyList()))
    private val notices = Notices()

    private fun service(input: (Long) -> AlertInput = ::low): GlucoseAlertService {
        var next = 0
        return GlucoseAlertService({ store }, input, notices, { ZoneOffset.UTC }) { "e${++next}" }
    }

    private fun low(now: Long) = AlertInput(now, AlertGlucose.Readings(listOf(AlertReading(now - minute, 70))),
        AlertIob.Known(0.0), AlertMeals.Known(emptyList()))

    /**
     * Compañero answers on the main thread (`MainActivity.renderAlerts`, `alerts.service.act`) while the evaluation runs
     * on the worker of `GlucoseAlerts`. An answer between the evaluation's transaction and its `notices.show` is seen
     * before showing anything.
     */
    @Test fun anAnswerDuringAnEvaluationNeitherSoundsNorStays() {
        val alerts = service()
        store.onClose = { alerts.act(store.data.episodes.single().id, AlertAction.SNOOZE, noon) }
        alerts.evaluate(noon)
        assertEquals(AlertStatus.SNOOZED, store.data.episodes.single().status)
        assertEquals(listOf("withdrawn"), notices.events)
        assertTrue(notices.screen.isEmpty())
        alerts.evaluate(noon + 5 * minute)
        assertEquals(listOf("withdrawn"), notices.events)
    }

    /** With real threads: whatever the order, an answered low ends postponed and with nothing on screen. */
    @Test fun answersAndEvaluationsOnTwoThreadsNeverLeaveAnAnsweredNotice() {
        repeat(200) {
            val store = MemoryStore(GlucoseAlertData(preferences, emptyList()))
            val notices = Notices()
            var next = 0
            val alerts = GlucoseAlertService({ store }, ::low, notices, { ZoneOffset.UTC }) { "e${++next}" }
            alerts.evaluate(noon)
            val id = store.data.episodes.single().id
            // The repeat of 20 minutes is due just as the button is pressed.
            val worker = Thread { alerts.evaluate(noon + 20 * minute) }
            worker.start()
            alerts.act(id, AlertAction.SNOOZE, noon + 20 * minute)
            worker.join()
            assertEquals(AlertStatus.SNOOZED, store.data.episodes.single().status)
            assertEquals(emptyMap<String, AlertKind>(), notices.screen)
        }
    }

    /** An answer while the inputs are read makes the evaluation read them again, so it never judges the past. */
    @Test fun anAnswerWhileTheInputsAreReadStartsTheEvaluationAgain() {
        lateinit var alerts: GlucoseAlertService
        var now = noon
        var pressed = false
        alerts = service { at ->
            if (at == noon + 20 * minute && !pressed) {
                pressed = true
                now = at + 5
                alerts.act("e1", AlertAction.SNOOZE, now)
            }
            low(at)
        }
        alerts.evaluate { now }
        now = noon + 20 * minute
        alerts.evaluate { now }
        assertTrue(pressed)
        assertEquals(AlertStatus.SNOOZED, store.data.episodes.single().status)
        assertEquals(1, notices.events.count { it.startsWith("sounds") })
    }

    /** The process dies and comes back inside the pause: another service on the same store keeps it, and ends it. */
    @Test fun aRestartInsideThePauseKeepsItAndDoesNotStretchIt() {
        val first = service()
        first.evaluate(noon)
        first.act(store.data.episodes.single().id, AlertAction.SNOOZE, noon + minute)
        service().evaluate(noon + 25 * minute)
        assertEquals(listOf("sounds hypo_risk", "withdrawn"), notices.events)
        service().evaluate(noon + 31 * minute)
        assertEquals(listOf("sounds hypo_risk", "withdrawn", "sounds hypo_risk"), notices.events)
    }

    /** The recovery of a postponed low goes to the screen by the way without sound, and stays there. */
    @Test fun theRecoveryOfAPostponedLowIsOnScreenWithoutSound() {
        var mgDl = 70
        val alerts = service { now -> AlertInput(now, AlertGlucose.Readings(listOf(AlertReading(now - minute, mgDl))),
            AlertIob.Known(0.0), AlertMeals.Known(emptyList())) }
        alerts.evaluate(noon)
        alerts.act(store.data.episodes.single().id, AlertAction.SNOOZE, noon + minute)
        mgDl = 90
        alerts.evaluate(noon + 10 * minute)
        assertEquals(listOf("sounds hypo_risk", "withdrawn", "shows hypo_recovery"), notices.events)
        assertEquals(listOf(AlertKind.HYPO_RECOVERY), notices.screen.values.toList())
    }

    /**
     * The button of the notice, or of the full screen, waits too: its answer waits its turn on the
     * same worker. If it is pressed just as a repeat is about to show, the notice blinks back and is withdrawn at once.
     */
    @Test fun aNoticeButtonDuringAnEvaluationEndsWithNothingOnScreen() {
        val alerts = service()
        alerts.evaluate(noon)
        val id = store.data.episodes.single().id
        notices.events.clear()
        store.onClose = { notices.withdraw(id) } // GlucoseAlertReceiver, on the main thread
        alerts.evaluate(noon + 20 * minute) // the repeat of 20 minutes, already running on the worker
        alerts.act(id, AlertAction.SNOOZE, noon + 20 * minute) // queued behind it on the same worker
        assertEquals(listOf("withdrawn", "sounds hypo_risk", "withdrawn"), notices.events)
        assertTrue(notices.screen.isEmpty())
        assertEquals(AlertStatus.SNOOZED, store.data.episodes.single().status)
    }

    /** One high after a meal: one notice on screen, and answering it answers the high. */
    @Test fun theSameHighHasOneNoticeOnScreen() {
        val alerts = service { now ->
            AlertInput(now, AlertGlucose.Readings((0..3).map { AlertReading(now - (3 - it) * 5 * minute, 190) }),
                AlertIob.Known(0.0), AlertMeals.Known(listOf(AlertMeal("m1", noon - 120 * minute, 50.0))))
        }
        alerts.evaluate(noon)
        alerts.evaluate(noon + 10_000) // Next is opened from the notice: `MainActivity.onResume` evaluates again
        assertEquals(listOf(AlertKind.POSTMEAL_HIGH), notices.screen.values.toList())
        alerts.act(store.data.episodes.single { it.kind == AlertKind.POSTMEAL_HIGH }.id, AlertAction.ACKNOWLEDGE, noon + 20_000)
        assertTrue(notices.screen.isEmpty())
    }

    /**
     * ADR 0091 takes the notice away before storing the answer. If the store then fails, the answer waits in memory
     * and is stored with the next evaluation. The technical log has the failure.
     */
    @Test fun anAnswerThatWasNotStoredIsKeptForTheNextEvaluation() {
        val alerts = service()
        alerts.evaluate(noon)
        store.fail = true
        alerts.act(store.data.episodes.single().id, AlertAction.SNOOZE, noon + minute)
        store.fail = false
        alerts.evaluate(noon + 20 * minute)
        assertEquals(listOf("sounds hypo_risk", "withdrawn"), notices.events)
        assertEquals(AlertStatus.SNOOZED, store.data.episodes.single().status)
        // Its thirty minutes are those of the button, not of when it was stored.
        alerts.evaluate(noon + 31 * minute)
        assertEquals(listOf("sounds hypo_risk", "withdrawn", "sounds hypo_risk"), notices.events)
    }

    /**
     * A failed read of the Dexcom log leaves a low nobody has answered as it was: its notice, the insistent alarm and
     * the full screen stay, and the next reading does not sound as if it were another low.
     */
    @Test fun aFailedReadKeepsAnUnansweredLowOnScreen() {
        var readable = true
        val alerts = service { now ->
            if (readable) low(now) else low(now).copy(glucose = AlertGlucose.Unavailable("glucose.log_unreadable"))
        }
        alerts.evaluate(noon)
        readable = false
        alerts.evaluate(noon + 5 * minute)
        assertEquals(listOf(AlertKind.HYPO_RISK), notices.screen.values.toList())
        readable = true
        alerts.evaluate(noon + 6 * minute)
        assertEquals(listOf("sounds hypo_risk"), notices.events)
    }
}
