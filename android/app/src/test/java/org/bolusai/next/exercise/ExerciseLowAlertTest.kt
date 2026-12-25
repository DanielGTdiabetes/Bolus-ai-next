package org.bolusai.next.exercise

import org.bolusai.engine.alerts.AlertAction
import org.bolusai.engine.alerts.AlertEpisode
import org.bolusai.engine.alerts.AlertGlucose
import org.bolusai.engine.alerts.AlertInput
import org.bolusai.engine.alerts.AlertIob
import org.bolusai.engine.alerts.AlertMeals
import org.bolusai.engine.alerts.AlertMode
import org.bolusai.engine.alerts.AlertPreferences
import org.bolusai.engine.alerts.AlertReading
import org.bolusai.engine.alerts.AlertVariant
import org.bolusai.exercise.ExerciseEvent
import org.bolusai.exercise.ExerciseIntensity
import org.bolusai.exercise.ExerciseLogRead
import org.bolusai.exercise.ExerciseLogState
import org.bolusai.exercise.ExerciseMoment
import org.bolusai.next.alerts.AlertNotices
import org.bolusai.next.alerts.GlucoseAlertData
import org.bolusai.next.alerts.GlucoseAlertRead
import org.bolusai.next.alerts.GlucoseAlertService
import org.bolusai.next.alerts.GlucoseAlertStore
import org.bolusai.next.alerts.HypoFullScreen
import org.bolusai.next.ui.ExerciseText
import org.bolusai.next.ui.GlucoseAlertEditing
import org.bolusai.next.ui.GlucoseAlertForm
import org.bolusai.next.ui.GlucoseAlertText
import org.bolusai.status.StatusLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.ZoneOffset

/** ADR 0115: when noted exercise raises the low limit of the alerts, and what an unknown log does. Synthetic data only. */
class ExerciseLowAlertTest {
    private val minute = 60_000L
    private val hour = 60 * minute
    /** 2026-10-12T08:30:00Z. */
    private val at = 1_791_793_800_000L

    private fun session(started: Long, minutes: Int?) =
        ExerciseEvent.Session("s1", at, "test/synthetic", started, minutes, ExerciseIntensity.MODERATE)

    private fun log(vararg sessions: ExerciseEvent.Session): ExerciseLogRead =
        ExerciseLogRead.Available(ExerciseLogState(sessions.toList()))

    private fun raised(enabled: Boolean, read: ExerciseLogRead) =
        ExerciseLowAlert.raisedLowMgDl(ExerciseLowAlert.of(enabled, at) { read })

    @Test fun offTheLogIsNotEvenReadAndTheLimitIsTodays() {
        val read = ExerciseLowAlert.of(false, at) { fail("read with the switch off"); log() }
        assertEquals(ExerciseLowRead.Off, read)
        assertNull(ExerciseLowAlert.raisedLowMgDl(read))
        assertFalse(VolatileExerciseLowAlertSwitch().enabled)
    }

    @Test fun onTheLimitFollowsTheNotedExercise() {
        assertNull(raised(true, log()))
        assertEquals(100, raised(true, log(session(at - hour, null))))
        assertEquals(100, raised(true, log(session(at - 10 * minute, 30))))
        assertEquals(80, raised(true, log(session(at - 2 * hour, 30))))
        assertNull(raised(true, log(session(at - 17 * hour, 30))))
    }

    @Test fun anUnreadableLogKeepsTodaysLimitAndEstadoSaysWhy() {
        val read = ExerciseLowAlert.of(true, at) { ExerciseLogRead.Failed("exercise_log.corrupt_row") }
        assertEquals(ExerciseLowRead.Failed("exercise_log.corrupt_row"), read)
        assertNull(ExerciseLowAlert.raisedLowMgDl(read))
        val item = ExerciseLowStatus.item(read, true, ZoneOffset.UTC)
        assertEquals(StatusLevel.WARNING, item.level)
        assertEquals("exercise_log.corrupt_row", item.code)
        assertTrue(item.summary, "exercise_log.corrupt_row" in item.summary && "75 mg/dL" in item.summary)
        // The alert of today still sounds.
        assertEquals(AlertVariant.HYPO_RISK, evaluate(ExerciseLowAlert.raisedLowMgDl(read), 75).single().variant)
        assertEquals(emptyList<AlertEpisode>(), evaluate(ExerciseLowAlert.raisedLowMgDl(read), 90))
    }

    @Test fun estadoSaysTheLimitInUse() {
        fun summary(read: ExerciseLowRead, alertsOn: Boolean = true) = ExerciseLowStatus.item(read, alertsOn, ZoneOffset.UTC)
        assertEquals(StatusLevel.OFF, summary(ExerciseLowRead.Off).level)
        assertEquals("Activado. Sin ejercicio en las últimas 15 horas: límite de 75 mg/dL.",
            summary(ExerciseLowRead.On(ExerciseMoment.None)).summary)
        val running = ExerciseLowRead.On(ExerciseMoment.During(session(at, null)))
        assertEquals("Activado. Ejercicio desde el 12/10 08:30, sigue en marcha: límite de 100 mg/dL.", summary(running).summary)
        assertEquals("Activado. Ejercicio terminado: límite de 80 mg/dL hasta el 12/10 23:30.",
            summary(ExerciseLowRead.On(ExerciseMoment.After(session(at, 1), at + 15 * hour))).summary)
        assertEquals(ExerciseLowStatus.ALERTS_OFF, summary(running, alertsOn = false).summary)
        assertEquals(StatusLevel.OFF, summary(running, alertsOn = false).level)
    }

    private class MemoryStore(var data: GlucoseAlertData) : GlucoseAlertStore {
        override fun read(): GlucoseAlertRead = GlucoseAlertRead.Available(data)
        override fun update(change: (GlucoseAlertData) -> GlucoseAlertData?): GlucoseAlertRead {
            change(data)?.let { data = it }
            return GlucoseAlertRead.Available(data)
        }
        override fun close() = Unit
    }

    private val preferences = AlertPreferences(true, AlertMode.QUIET, 23 * 60, 7 * 60, 20, 120)

    private fun service(store: GlucoseAlertStore, shown: MutableList<AlertEpisode>, raised: Int?, mgDl: () -> Int): GlucoseAlertService {
        var id = 0
        return GlucoseAlertService({ store }, { now -> AlertInput(now, AlertGlucose.Readings(listOf(
            AlertReading(now - minute, mgDl()))), AlertIob.Known(0.0), AlertMeals.Known(emptyList()), raised) },
            object : AlertNotices {
                override fun show(episode: AlertEpisode, iob: AlertIob) { shown += episode }
                override fun showSilently(episode: AlertEpisode, iob: AlertIob) = Unit
                override fun keepOnly(keep: Set<String>) = Unit
                override fun withdraw(episodeId: String) = Unit
            }, { ZoneOffset.UTC }) { "e${++id}" }
    }

    private fun evaluate(raised: Int?, mgDl: Int): List<AlertEpisode> {
        val shown = mutableListOf<AlertEpisode>()
        service(MemoryStore(GlucoseAlertData(preferences, emptyList())), shown, raised) { mgDl }.evaluate(at)
        return shown
    }

    @Test fun theNoticeSaysItIsAboutExerciseAndTodaysNoticeFollowsWhateverWasAnswered() {
        val shown = mutableListOf<AlertEpisode>()
        var mgDl = 98
        val service = service(MemoryStore(GlucoseAlertData(preferences, emptyList())), shown, 100) { mgDl }
        service.evaluate(at)
        val early = shown.single()
        assertEquals("🚨 Riesgo de hipoglucemia con ejercicio", GlucoseAlertText.noticeTitle(early))
        assertTrue(GlucoseAlertText.message(early, null).startsWith("Aviso adelantado con ejercicio, con límite de 100 mg/dL."))
        // ADR 0098: it is the same episode, so the full-screen notice applies to it as it is chosen.
        assertTrue(HypoFullScreen.wanted(early, true))
        assertFalse(HypoFullScreen.wanted(early, false))
        service.act(early.id, AlertAction.ACKNOWLEDGE, at + minute)
        mgDl = 74
        service.evaluate(at + 5 * minute)
        assertEquals(listOf(AlertVariant.HYPO_RISK_EXERCISE, AlertVariant.HYPO_RISK), shown.map { it.variant })
        assertEquals("🚨 Riesgo de hipoglucemia", GlucoseAlertText.noticeTitle(shown.last()))
    }

    @Test fun theFormShowsTheSwitchOffUntilItIsChosen() {
        assertFalse(GlucoseAlertForm().exerciseLow)
        assertFalse(GlucoseAlertEditing.of(preferences).exerciseLow)
        assertTrue(GlucoseAlertText.rejected(GlucoseAlertEditing.EXERCISE_NOT_SAVED).startsWith("Los avisos se han guardado"))
        for (figure in listOf("100 mg/dL", "80 mg/dL", "15 horas")) assertTrue(figure, figure in ExerciseText.LOW_ALERT_HELP)
    }
}
