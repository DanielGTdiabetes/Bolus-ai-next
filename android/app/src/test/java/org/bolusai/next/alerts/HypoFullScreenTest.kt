package org.bolusai.next.alerts

import org.bolusai.engine.alerts.AlertEpisode
import org.bolusai.engine.alerts.AlertGlucose
import org.bolusai.engine.alerts.AlertInput
import org.bolusai.engine.alerts.AlertIob
import org.bolusai.engine.alerts.AlertKind
import org.bolusai.engine.alerts.AlertMeals
import org.bolusai.engine.alerts.AlertMode
import org.bolusai.engine.alerts.AlertPreferences
import org.bolusai.engine.alerts.AlertReading
import org.bolusai.engine.alerts.AlertRoute
import org.bolusai.engine.alerts.AlertSeverity
import org.bolusai.engine.alerts.AlertStatus
import org.bolusai.engine.alerts.AlertVariant
import org.bolusai.next.ui.GlucoseAlertChange
import org.bolusai.next.ui.GlucoseAlertEditing
import org.bolusai.next.ui.GlucoseAlertForm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/**
 * ADR 0098: the full-screen notice. Only the risk of hypoglycaemia asks for it, only with the switch on; the switch is
 * born off and off when absent; the episodes, the engine and the preferences of the alerts are those of ADR 0053.
 * Synthetic data only.
 */
class HypoFullScreenTest {
    private val at = 1_791_799_200_000L
    private val preferences = AlertPreferences(true, AlertMode.BALANCED, 23 * 60, 7 * 60, 20, 120)

    private fun episode(kind: AlertKind, status: AlertStatus = AlertStatus.NOTIFIED, id: String = "e1") =
        AlertEpisode(id, "${kind.code}:active", kind, AlertSeverity.CRITICAL, status, AlertVariant.HYPO_RISK,
            AlertRoute.FORECAST, null, at, at, at, null, null, null, null)

    /** What the Android notices decide, recorded: the same decision with the switch read at each notice. */
    private class Notices(private val switch: FullScreenAlertSwitch) : AlertNotices {
        val shown = mutableListOf<Pair<AlertEpisode, Boolean>>()
        override fun show(episode: AlertEpisode, iob: AlertIob) { shown += episode to HypoFullScreen.wanted(episode, switch.enabled) }
        override fun showSilently(episode: AlertEpisode, iob: AlertIob) = Unit
        override fun keepOnly(keep: Set<String>) = Unit
        override fun withdraw(episodeId: String) = Unit
    }

    private class MemoryStore(var data: GlucoseAlertData) : GlucoseAlertStore {
        override fun read(): GlucoseAlertRead = GlucoseAlertRead.Available(data)
        override fun update(change: (GlucoseAlertData) -> GlucoseAlertData?): GlucoseAlertRead {
            change(data)?.let { data = it }
            return GlucoseAlertRead.Available(data)
        }
        override fun close() = Unit
    }

    private fun low(now: Long) = AlertInput(now, AlertGlucose.Readings(listOf(AlertReading(now - 60_000, 70))),
        AlertIob.Known(0.0), AlertMeals.Known(emptyList()))

    private fun evaluate(switch: FullScreenAlertSwitch): Pair<MemoryStore, Notices> {
        val store = MemoryStore(GlucoseAlertData(preferences, emptyList()))
        val notices = Notices(switch)
        var next = 0
        GlucoseAlertService({ store }, ::low, notices, { ZoneOffset.UTC }) { "e${++next}" }.evaluate(at)
        return store to notices
    }

    @Test fun theSwitchIsBornOff() {
        assertFalse(VolatileFullScreenAlertSwitch().enabled)
        val switch = VolatileFullScreenAlertSwitch()
        assertTrue(switch.set(true))
        assertTrue(switch.enabled)
        assertTrue(switch.set(false))
        assertFalse(switch.enabled)
    }

    @Test fun onlyTheRiskOfHypoglycaemiaWithTheSwitchOnAsksForTheFullScreen() {
        assertTrue(HypoFullScreen.wanted(episode(AlertKind.HYPO_RISK), switchOn = true))
        assertFalse(HypoFullScreen.wanted(episode(AlertKind.HYPO_RISK), switchOn = false))
        for (kind in AlertKind.entries.filter { it != AlertKind.HYPO_RISK }) {
            assertFalse(kind.code, HypoFullScreen.wanted(episode(kind), switchOn = true))
            assertFalse(kind.code, HypoFullScreen.wanted(episode(kind), switchOn = false))
        }
    }

    @Test fun aLowRaisesTheSameEpisodeWithAndWithoutTheSwitch() {
        val (offStore, off) = evaluate(VolatileFullScreenAlertSwitch())
        val (onStore, on) = evaluate(VolatileFullScreenAlertSwitch(true))
        // The engine decides the same episode and the same notice; only how it looks changes.
        assertEquals(offStore.data, onStore.data)
        assertEquals(off.shown.map { it.first }, on.shown.map { it.first })
        assertEquals(AlertKind.HYPO_RISK, on.shown.single().first.kind)
        assertFalse(off.shown.single().second)
        assertTrue(on.shown.single().second)
    }

    @Test fun theFormShowsTheStoredSwitchAndItDoesNotChangeThePreferences() {
        assertFalse(GlucoseAlertEditing.of(null).fullScreen)
        assertFalse(GlucoseAlertEditing.of(preferences).fullScreen)
        assertTrue(GlucoseAlertEditing.of(preferences, fullScreen = true).fullScreen)
        assertTrue(GlucoseAlertEditing.of(null, fullScreen = true).fullScreen)
        assertEquals(GlucoseAlertChange.Valid(preferences), GlucoseAlertEditing.read(GlucoseAlertEditing.of(preferences, true)))
        assertEquals(GlucoseAlertChange.Invalid(GlucoseAlertEditing.ENABLED_MISSING),
            GlucoseAlertEditing.read(GlucoseAlertForm(fullScreen = true)))
    }

    @Test fun theFullScreenStaysOnlyWhileItsEpisodeIsPending() {
        fun read(vararg episodes: AlertEpisode, enabled: Boolean = true) =
            GlucoseAlertRead.Available(GlucoseAlertData(preferences.copy(enabled = enabled), episodes.toList()))
        assertEquals(true, HypoFullScreen.pending(read(episode(AlertKind.HYPO_RISK)), "e1"))
        assertEquals(true, HypoFullScreen.pending(read(episode(AlertKind.HYPO_RISK, AlertStatus.OPEN)), "e1"))
        for (status in listOf(AlertStatus.SNOOZED, AlertStatus.MONITORING, AlertStatus.DISMISSED, AlertStatus.RESOLVED,
                AlertStatus.EXPIRED)) {
            assertEquals(status.name, false, HypoFullScreen.pending(read(episode(AlertKind.HYPO_RISK, status)), "e1"))
        }
        assertEquals(false, HypoFullScreen.pending(read(episode(AlertKind.HYPO_RISK)), "other"))
        assertEquals(false, HypoFullScreen.pending(read(episode(AlertKind.HYPO_RISK), enabled = false), "e1"))
        assertEquals(false, HypoFullScreen.pending(GlucoseAlertRead.Available(GlucoseAlertData(null, emptyList())), "e1"))
        // A store that cannot be read never hides the notice.
        assertNull(HypoFullScreen.pending(GlucoseAlertRead.Failed(GlucoseAlertCodes.READ_FAILED), "e1"))
    }
}
