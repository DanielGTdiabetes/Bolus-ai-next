package org.bolusai.next.alerts

import org.bolusai.engine.alerts.AlertAction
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
        override fun show(episode: AlertEpisode, iob: AlertIob) { shown += episode to iob }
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
