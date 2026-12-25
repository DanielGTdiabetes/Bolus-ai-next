package org.bolusai.next.alerts

import org.bolusai.engine.alerts.AlertAction
import org.bolusai.engine.alerts.AlertAgainReason
import org.bolusai.engine.alerts.AlertEpisode
import org.bolusai.engine.alerts.AlertGlucose
import org.bolusai.engine.alerts.AlertInput
import org.bolusai.engine.alerts.AlertIob
import org.bolusai.engine.alerts.AlertKind
import org.bolusai.engine.alerts.AlertMeals
import org.bolusai.engine.alerts.AlertMode
import org.bolusai.engine.alerts.AlertPreferences
import org.bolusai.engine.alerts.AlertReading
import org.bolusai.engine.alerts.AlertStatus
import org.bolusai.engine.alerts.AlertVariant
import org.bolusai.next.ui.GlucoseAlertChange
import org.bolusai.next.ui.GlucoseAlertEditing
import org.bolusai.next.ui.GlucoseAlertForm
import org.bolusai.next.ui.GlucoseAlertText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** ADR 0053: the use case of the alerts with a store in memory and recorded notices. Synthetic data only. */
class GlucoseAlertServiceTest {
    private class MemoryStore(var data: GlucoseAlertData = GlucoseAlertData(null, emptyList()), var fail: Boolean = false) :
        GlucoseAlertStore {
        var closed = 0
        override fun read(): GlucoseAlertRead =
            if (fail) GlucoseAlertRead.Failed(GlucoseAlertCodes.READ_FAILED) else GlucoseAlertRead.Available(data)
        override fun update(change: (GlucoseAlertData) -> GlucoseAlertData?): GlucoseAlertRead {
            if (fail) return GlucoseAlertRead.Failed(GlucoseAlertCodes.WRITE_FAILED)
            change(data)?.let { data = it }
            return GlucoseAlertRead.Available(data)
        }
        override fun close() { closed++ }
    }

    private class Notices : AlertNotices {
        val shown = mutableListOf<Pair<AlertEpisode, AlertIob>>()
        var kept: Set<String>? = null
        val withdrawn = mutableListOf<String>()
        val again = mutableListOf<AlertAgainReason>()
        override fun show(episode: AlertEpisode, iob: AlertIob) { shown += episode to iob }
        override fun showAgain(episode: AlertEpisode, iob: AlertIob, reason: AlertAgainReason) {
            again += reason
            show(episode, iob)
        }
        val silent = mutableListOf<AlertEpisode>()
        override fun showSilently(episode: AlertEpisode, iob: AlertIob) { silent += episode }
        override fun keepOnly(keep: Set<String>) { kept = keep }
        override fun withdraw(episodeId: String) { withdrawn += episodeId }
    }

    private val noon = 1_791_799_200_000L // 2026-10-12T08:00Z, 08:00 at UTC
    private val preferences = AlertPreferences(true, AlertMode.BALANCED, 23 * 60, 7 * 60, 20, 120)

    private fun low(now: Long, iob: AlertIob = AlertIob.Known(0.0)) =
        AlertInput(now, AlertGlucose.Readings(listOf(AlertReading(now - 60_000, 70))), iob, AlertMeals.Known(emptyList()))

    private fun service(store: MemoryStore, notices: Notices, input: (Long) -> AlertInput = ::low): GlucoseAlertService {
        var next = 0
        return GlucoseAlertService({ store }, input, notices, { ZoneOffset.UTC }) { "e${++next}" }
    }

    @Test fun withoutSavedPreferencesNothingIsEvaluatedOrShown() {
        val store = MemoryStore()
        val notices = Notices()
        assertNull(service(store, notices).evaluate(noon))
        assertTrue(store.data.episodes.isEmpty())
        assertTrue(notices.shown.isEmpty())
        assertFalse(service(store, notices).enabled())
    }

    @Test fun aLowIsStoredShownOnceAndItsButtonsRemoveTheNotice() {
        val store = MemoryStore(GlucoseAlertData(preferences, emptyList()))
        val notices = Notices()
        val alerts = service(store, notices)
        val cycle = alerts.evaluate(noon)!!
        assertFalse(cycle.usableForTreatment)
        val hypo = store.data.episodes.single()
        assertEquals(AlertKind.HYPO_RISK, hypo.kind)
        assertEquals(AlertStatus.NOTIFIED, hypo.status)
        assertEquals(listOf(hypo.id), notices.shown.map { it.first.id })
        assertEquals(setOf(hypo.id), notices.kept)
        // Five minutes later the repeat of 20 min has not come: nothing new is shown.
        alerts.evaluate(noon + 300_000)
        assertEquals(1, notices.shown.size)
        alerts.act(hypo.id, AlertAction.SNOOZE, noon + 360_000)
        assertEquals(AlertStatus.SNOOZED, store.data.episodes.single().status)
        assertEquals(emptySet<String>(), notices.kept)
        // An id that does not exist changes nothing.
        assertEquals(GlucoseAlertRead.Available(store.data), alerts.act("missing", AlertAction.DISMISS, noon + 400_000))
        assertTrue(store.closed > 0)
    }

    /** One reading, just measured, whose value the test changes between evaluations. */
    private class Falling(var mgDl: Int) : (Long) -> AlertInput {
        override fun invoke(now: Long) = AlertInput(now, AlertGlucose.Readings(listOf(AlertReading(now - 1_000, mgDl))),
            AlertIob.Known(0.0), AlertMeals.Known(emptyList()))
    }

    private val minute = 60_000L

    /** ADR 0114, rule b): 15 minutes after «Entendido» or «Descartar», still below 70 and not higher. */
    @Test fun anAnsweredLowThatDoesNotRiseNotifiesAgainAfterFifteenMinutes() {
        for (action in listOf(AlertAction.ACKNOWLEDGE, AlertAction.DISMISS)) {
            val store = MemoryStore(GlucoseAlertData(preferences, emptyList()))
            val notices = Notices()
            val glucose = Falling(66)
            val alerts = service(store, notices, glucose)
            alerts.evaluate(noon)
            val id = store.data.episodes.single().id
            alerts.act(id, action, noon + minute)
            alerts.evaluate(noon + 10 * minute)
            assertEquals(1, notices.shown.size)
            alerts.evaluate(noon + 16 * minute)
            assertEquals(listOf(AlertAgainReason.STILL_LOW), notices.again)
            assertEquals(listOf(id, id), notices.shown.map { it.first.id })
            // The notice is back on screen until it is answered again, and the answer starts the 15 minutes again.
            assertEquals(setOf(id), notices.kept)
            alerts.act(id, action, noon + 17 * minute)
            assertEquals(emptySet<String>(), notices.kept)
            alerts.evaluate(noon + 31 * minute)
            assertEquals(2, notices.shown.size)
            alerts.evaluate(noon + 32 * minute)
            assertEquals(3, notices.shown.size)
            // Risen above the reading of the button, it stays quiet.
            alerts.act(id, action, noon + 33 * minute)
            glucose.mgDl = 69
            alerts.evaluate(noon + 50 * minute)
            assertEquals(3, notices.shown.size)
        }
    }

    /** ADR 0114: «30 min» is silence for the episode, and only a reading below 54 breaks it, once. */
    @Test fun aSnoozeIsOnlyBrokenBelow54AndOnce() {
        val store = MemoryStore(GlucoseAlertData(preferences, emptyList()))
        val notices = Notices()
        val glucose = Falling(66)
        val alerts = service(store, notices, glucose)
        alerts.evaluate(noon)
        val id = store.data.episodes.single().id
        alerts.act(id, AlertAction.SNOOZE, noon + minute)
        glucose.mgDl = 56
        for (after in 5..25 step 5) alerts.evaluate(noon + after * minute)
        assertEquals(1, notices.shown.size)
        assertEquals(AlertStatus.SNOOZED, store.data.episodes.single().status)
        glucose.mgDl = 53
        alerts.evaluate(noon + 26 * minute)
        assertEquals(listOf(AlertAgainReason.BELOW_LEVEL_2), notices.again)
        assertEquals(2, notices.shown.size)
        // Postponed again, the same episode has used its one notice below 54.
        alerts.act(id, AlertAction.SNOOZE, noon + 27 * minute)
        glucose.mgDl = 50
        for (after in 30..55 step 5) alerts.evaluate(noon + after * minute)
        assertEquals(2, notices.shown.size)
    }

    /** ADR 0113: noting a rescue answers the pending notice; one the person already answered or postponed stays so. */
    @Test fun aRescueAnswersOnlyAPendingLow() {
        val store = MemoryStore(GlucoseAlertData(preferences, emptyList()))
        val notices = Notices()
        val alerts = service(store, notices)
        assertEquals(GlucoseAlertRead.Available(store.data), alerts.rescued(noon))
        alerts.evaluate(noon)
        val id = store.data.episodes.single().id
        alerts.rescued(noon + minute)
        assertEquals(AlertStatus.MONITORING, store.data.episodes.single().status)
        assertEquals(noon + minute, store.data.episodes.single().acknowledgedAtEpochMs)
        assertEquals(listOf(id), notices.withdrawn)
        alerts.rescued(noon + 5 * minute)
        assertEquals(noon + minute, store.data.episodes.single().acknowledgedAtEpochMs)

        val postponed = MemoryStore(GlucoseAlertData(preferences, emptyList()))
        val other = service(postponed, Notices())
        other.evaluate(noon)
        other.act(postponed.data.episodes.single().id, AlertAction.SNOOZE, noon + minute)
        val before = postponed.data
        other.rescued(noon + 2 * minute)
        assertEquals(before, postponed.data)
        postponed.fail = true
        assertTrue(other.rescued(noon + 3 * minute) is GlucoseAlertRead.Failed)
    }

    /** ADR 0113 and 0114: three buttons at most, and why the notice is back in plain words. */
    @Test fun theNoticeOfALowOffersTheRescueAndSaysWhyItIsBack() {
        assertEquals(AlertAction.entries, GlucoseAlertText.noticeActions(rescue = false))
        assertEquals(listOf(AlertAction.ACKNOWLEDGE, AlertAction.SNOOZE), GlucoseAlertText.noticeActions(rescue = true))
        assertEquals("La glucosa está por debajo de 54 mg/dL.", GlucoseAlertText.again(AlertAgainReason.BELOW_LEVEL_2))
        assertEquals("Han pasado 15 minutos y la glucosa sigue por debajo de 70 mg/dL, sin subir.",
            GlucoseAlertText.again(AlertAgainReason.STILL_LOW))
        assertEquals("Habías remontado y la glucosa vuelve a estar por debajo de 70 mg/dL.",
            GlucoseAlertText.again(AlertAgainReason.FELL_AGAIN))
    }

    /** ADR 0091: a pressed button takes its notice away even when the store cannot keep the answer. */
    @Test fun aButtonTakesItsNoticeAwayAlsoWhenTheStoreFails() {
        val store = MemoryStore(GlucoseAlertData(preferences, emptyList()))
        val notices = Notices()
        val alerts = service(store, notices)
        alerts.evaluate(noon)
        val hypo = store.data.episodes.single()
        store.fail = true
        assertTrue(alerts.act(hypo.id, AlertAction.ACKNOWLEDGE, noon + 60_000) is GlucoseAlertRead.Failed)
        assertEquals(listOf(hypo.id), notices.withdrawn)
        // The episode stays as stored: nothing is claimed that was not kept.
        assertEquals(AlertStatus.NOTIFIED, store.data.episodes.single().status)
        // ADR 0122: the answer waits for the next change that is stored, here another button.
        store.fail = false
        alerts.act(hypo.id, AlertAction.ACKNOWLEDGE, noon + 120_000)
        assertEquals(AlertStatus.MONITORING, store.data.episodes.single().status)
        assertEquals(listOf(hypo.id, hypo.id), notices.withdrawn)
        assertEquals(emptySet<String>(), notices.kept)
    }

    /** ADR 0091: an acknowledged episode no longer offers «Entendido» nor any other button; a postponed one, no «30 min». */
    @Test fun anAnsweredEpisodeOffersNoButtonItAlreadyAnswered() {
        assertEquals(AlertAction.entries, GlucoseAlertText.actions(AlertStatus.OPEN))
        assertEquals(AlertAction.entries, GlucoseAlertText.actions(AlertStatus.NOTIFIED))
        assertEquals(listOf(AlertAction.ACKNOWLEDGE, AlertAction.DISMISS), GlucoseAlertText.actions(AlertStatus.SNOOZED))
        for (status in listOf(AlertStatus.MONITORING, AlertStatus.DISMISSED, AlertStatus.RESOLVED, AlertStatus.EXPIRED)) {
            assertTrue(GlucoseAlertText.actions(status).isEmpty())
        }
    }

    @Test fun aFailedStoreShowsNothing() {
        val store = MemoryStore(GlucoseAlertData(preferences, emptyList()), fail = true)
        val notices = Notices()
        assertNull(service(store, notices).evaluate(noon))
        assertTrue(notices.shown.isEmpty())
        assertNull(notices.kept)
    }

    @Test fun turningTheAlertsOffRemovesEveryNotice() {
        val store = MemoryStore(GlucoseAlertData(preferences, emptyList()))
        val notices = Notices()
        val alerts = service(store, notices)
        alerts.evaluate(noon)
        alerts.save(preferences.copy(enabled = false))
        assertEquals(emptySet<String>(), notices.kept)
        assertFalse(alerts.enabled())
    }

    @Test fun theNoticeOfAHighNamesTheActiveInsulinOfItsEvaluationOnly() {
        val store = MemoryStore(GlucoseAlertData(preferences, emptyList()))
        val notices = Notices()
        service(store, notices) { now ->
            AlertInput(now, AlertGlucose.Readings((0..3).map { AlertReading(now - (15 - it * 5) * 60_000L, 200) }),
                AlertIob.Known(1.25), AlertMeals.Known(emptyList()))
        }.evaluate(noon)
        val (episode, iob) = notices.shown.single()
        assertEquals(AlertVariant.HIGH_WAIT_ACTIVE_INSULIN, episode.variant)
        assertTrue(GlucoseAlertText.message(episode, iob).contains("aproximadamente 1,2 U activas"))
        assertFalse(GlucoseAlertText.message(episode, null).contains(" U activas"))
    }

    @Test fun theFormChoosesNothingForTheUser() {
        assertEquals(GlucoseAlertForm(), GlucoseAlertEditing.of(null))
        assertEquals(GlucoseAlertChange.Invalid(GlucoseAlertEditing.ENABLED_MISSING), GlucoseAlertEditing.read(GlucoseAlertForm()))
        val form = GlucoseAlertEditing.of(preferences)
        assertEquals(GlucoseAlertForm(true, AlertMode.BALANCED, "23:00", "07:00", "20", "120"), form)
        assertEquals(GlucoseAlertChange.Valid(preferences), GlucoseAlertEditing.read(form))
        assertEquals(GlucoseAlertChange.Invalid(GlucoseAlertEditing.MODE_MISSING),
            GlucoseAlertEditing.read(form.copy(mode = null)))
        assertEquals(GlucoseAlertChange.Invalid(GlucoseAlertEditing.QUIET_INVALID),
            GlucoseAlertEditing.read(form.copy(quietStart = "24:00")))
        assertEquals(GlucoseAlertChange.Invalid(GlucoseAlertEditing.QUIET_EQUAL),
            GlucoseAlertEditing.read(form.copy(quietEnd = "23:00")))
        for (repeat in listOf("", "0", "-5", "1.5", "abc")) {
            assertEquals(GlucoseAlertChange.Invalid(GlucoseAlertEditing.REPEAT_INVALID),
                GlucoseAlertEditing.read(form.copy(repeatHigh = repeat)))
        }
    }
}
