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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/**
 * Diagnosis of 2026-12-25 (alarms that come back before the 30 minutes), the part of the phone: races between an
 * evaluation and a button, and what is on screen. As in `AlertOverlapDiagnosisTest` of the engine, `defect_` tests
 * document TODAY'S WRONG BEHAVIOUR and go red when it is fixed; `correct_` tests must stay green. Synthetic data only.
 */
class AlertOverlapDiagnosisAppTest {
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

    private fun <T> defect(actual: T, today: T, wanted: T) {
        assertNotEquals(today, wanted)
        assertEquals("today's wrong behaviour changed; if the fix landed, assert the wanted one: $wanted", today, actual)
    }

    /**
     * Compañero answers on the main thread (`MainActivity.renderAlerts`, `alerts.service.act`) while the evaluation runs
     * on the worker of `GlucoseAlerts`. When the answer lands between the evaluation's transaction and its
     * `notices.show`, the alarm sounds after it was answered and `sync` keeps it with the data read before the answer:
     * it stays, stored as postponed, until the next evaluation.
     */
    @Test fun defect_anAnswerInCompaneroDuringAnEvaluationSoundsAndStays() {
        val alerts = service()
        store.onClose = { alerts.act(store.data.episodes.single().id, AlertAction.SNOOZE, noon) }
        alerts.evaluate(noon)
        assertEquals(AlertStatus.SNOOZED, store.data.episodes.single().status)
        assertEquals(listOf("withdrawn", "sounds hypo_risk"), notices.events)
        defect(notices.screen.values.toList(), today = listOf(AlertKind.HYPO_RISK), wanted = emptyList())
        // The next evaluation, up to five minutes later, is what takes it away.
        alerts.evaluate(noon + 5 * minute)
        assertTrue(notices.screen.isEmpty())
    }

    /**
     * The button of the notice, or of the full screen, does not have that problem: its answer waits its turn on the
     * same worker. If it is pressed just as a repeat is about to show, the notice blinks back and is withdrawn at once.
     */
    @Test fun correct_aNoticeButtonDuringAnEvaluationEndsWithNothingOnScreen() {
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

    /** One high after a meal: two notices on screen at the same time, and answering one leaves the other. */
    @Test fun defect_theSameHighHasTwoNoticesOnScreen() {
        val alerts = service { now ->
            AlertInput(now, AlertGlucose.Readings((0..3).map { AlertReading(now - (3 - it) * 5 * minute, 190) }),
                AlertIob.Known(0.0), AlertMeals.Known(listOf(AlertMeal("m1", noon - 120 * minute, 50.0))))
        }
        alerts.evaluate(noon)
        alerts.evaluate(noon + 10_000) // Next is opened from the notice: `MainActivity.onResume` evaluates again
        defect(notices.screen.values.toList(), today = listOf(AlertKind.POSTMEAL_HIGH, AlertKind.SUSTAINED_HIGH),
            wanted = listOf(AlertKind.POSTMEAL_HIGH))
        alerts.act(store.data.episodes.single { it.kind == AlertKind.POSTMEAL_HIGH }.id, AlertAction.ACKNOWLEDGE, noon + 20_000)
        defect(notices.screen.values.toList(), today = listOf(AlertKind.SUSTAINED_HIGH), wanted = emptyList())
    }

    /**
     * ADR 0091 takes the notice away before storing the answer. If the store then fails, the user saw it accepted but
     * the episode is still unanswered and repeats at the minutes of «Repetir urgentes cada». The technical log has it.
     */
    @Test fun defect_anAnswerThatWasNotStoredLooksAcceptedAndRepeats() {
        val alerts = service()
        alerts.evaluate(noon)
        store.fail = true
        alerts.act(store.data.episodes.single().id, AlertAction.SNOOZE, noon + minute)
        store.fail = false
        alerts.evaluate(noon + 20 * minute)
        defect(notices.events.toList(), today = listOf("sounds hypo_risk", "withdrawn", "sounds hypo_risk"),
            wanted = listOf("sounds hypo_risk", "withdrawn"))
    }

    /**
     * The other side of the same cause: one failed read of the Dexcom log resolves a low nobody has answered, so its
     * notice (and the insistent alarm and the full screen with it) goes away, and comes back with the next reading.
     */
    @Test fun defect_oneFailedReadTakesAnUnansweredLowAway() {
        var readable = true
        val alerts = service { now ->
            if (readable) low(now) else low(now).copy(glucose = AlertGlucose.Unavailable("glucose.log_unreadable"))
        }
        alerts.evaluate(noon)
        readable = false
        alerts.evaluate(noon + 5 * minute)
        defect(notices.screen.values.toList(), today = emptyList(), wanted = listOf(AlertKind.HYPO_RISK))
        readable = true
        alerts.evaluate(noon + 6 * minute)
        assertEquals(listOf("sounds hypo_risk", "sounds hypo_risk"), notices.events)
    }
}
