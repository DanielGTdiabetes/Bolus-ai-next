package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.engine.alerts.AlertAction
import org.bolusai.engine.alerts.AlertEpisode
import org.bolusai.engine.alerts.AlertKind
import org.bolusai.engine.alerts.AlertMode
import org.bolusai.engine.alerts.AlertPreferences
import org.bolusai.engine.alerts.AlertRoute
import org.bolusai.engine.alerts.AlertSeverity
import org.bolusai.engine.alerts.AlertStatus
import org.bolusai.engine.alerts.AlertVariant
import org.bolusai.next.alerts.GlucoseAlertData
import org.bolusai.next.alerts.GlucoseAlertRead
import org.bolusai.next.alerts.GlucoseAlerts
import org.bolusai.next.alerts.HypoAlertActivity
import org.bolusai.next.alerts.SqliteGlucoseAlertStore
import org.bolusai.next.alerts.VolatileFullScreenAlertSwitch
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.ui.GlucoseAlertText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections

/**
 * ADR 0098 on the device: the switch «Aviso a pantalla completa» is born off and goes with the one «Guardar» of Ajustes
 * → Avisos, and the full screen shows the notice and its three buttons, which go the way of the notice's own and close
 * it. A synthetic store and switch in memory; the app's own files, notices and switch are never touched.
 */
@RunWith(AndroidJUnit4::class)
class HypoFullScreenDeviceTest {
    private val at = 1_791_793_800_000L
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private var store: SqliteGlucoseAlertStore? = null
    @Volatile private var seeded: GlucoseAlertData? = null
    private val switch = VolatileFullScreenAlertSwitch()
    private val pressed: MutableList<Pair<String, AlertAction>> = Collections.synchronizedList(mutableListOf())

    @Before fun isolate() {
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { SqliteClinicalProfileRepository(it, null) }
        GlucoseAlerts.storeFactory = {
            val s = store ?: SqliteGlucoseAlertStore(context, null).also { created ->
                seeded?.let { data -> created.update { data } }
                store = created
            }
            object : org.bolusai.next.alerts.GlucoseAlertStore by s { override fun close() = Unit }
        }
        GlucoseAlerts.fullScreenSwitchFactory = { switch }
        HypoAlertActivity.actions = { _, id, action -> pressed += id to action }
        MainActivity.clock = { at }
    }

    @After fun clear() {
        store?.close()
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        GlucoseAlerts.storeFactory = null
        GlucoseAlerts.fullScreenSwitchFactory = null
        HypoAlertActivity.actions = null
        MainActivity.clock = { System.currentTimeMillis() }
    }

    private fun view(activity: MainActivity, tag: String): View? =
        activity.findViewById<View>(R.id.app_shell).findViewWithTag(tag)

    private fun text(activity: MainActivity, tag: String): String? = (view(activity, tag) as? TextView)?.text?.toString()

    private fun until(what: String, check: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < end) {
            if (check()) return
            SystemClock.sleep(25)
        }
        fail("Missing state: $what")
    }

    private fun await(scenario: ActivityScenario<MainActivity>, what: String, check: (MainActivity) -> Boolean) = until(what) {
        var done = false
        scenario.onActivity { done = check(it) }
        done
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { assertTrue(requireNotNull(view(it, tag)).performClick()) }
    }

    private fun type(scenario: ActivityScenario<MainActivity>, tag: String, value: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { (requireNotNull(view(it, tag)) as EditText).setText(value) }
    }

    private fun stored() = (requireNotNull(store).read() as GlucoseAlertRead.Available).data

    @Test fun theSwitchIsBornOffAndIsSavedWithTheOneSave() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click(scenario, "tab:/notifications")
            click(scenario, "alerts:open_settings")
            await(scenario, "Ajustes → Avisos") { view(it, "settings:ALERTS")?.isSelected == true }
            scenario.onActivity { activity ->
                assertEquals(true, view(activity, "alerts:form:full_screen:off")?.isSelected)
                assertEquals(false, view(activity, "alerts:form:full_screen:on")?.isSelected)
                assertEquals(GlucoseAlertText.FULL_SCREEN_HELP, text(activity, "alerts:form:full_screen:help"))
            }
            click(scenario, "alerts:form:full_screen:on")
            await(scenario, "chosen") { view(it, "alerts:form:full_screen:on")?.isSelected == true }
            // An invalid form saves nothing, not even the switch.
            click(scenario, "alerts:form:save")
            await(scenario, "rejected") { view(it, "alerts:form:rejected") != null }
            assertFalse(switch.enabled)
            assertNull(stored().preferences)
            click(scenario, "alerts:form:enabled:on")
            click(scenario, "alerts:form:mode:quiet")
            type(scenario, "alerts:form:quiet_start", "23:00")
            type(scenario, "alerts:form:quiet_end", "07:00")
            type(scenario, "alerts:form:repeat_critical", "20")
            type(scenario, "alerts:form:repeat_high", "120")
            click(scenario, "alerts:form:save")
            await(scenario, "saved") { text(it, "alerts:form:saved") == GlucoseAlertText.SAVED }
            assertTrue(switch.enabled)
            assertEquals(AlertPreferences(true, AlertMode.QUIET, 23 * 60, 7 * 60, 20, 120), stored().preferences)
            click(scenario, "alerts:form:full_screen:off")
            click(scenario, "alerts:form:save")
            await(scenario, "off") { !switch.enabled }
        }
    }

    private fun episode(status: AlertStatus) = AlertEpisode("e1", "hypo_risk:active", AlertKind.HYPO_RISK,
        AlertSeverity.CRITICAL, status, AlertVariant.HYPO_RISK, AlertRoute.FORECAST, null, at - 600_000, at - 600_000,
        at - 600_000, null, if (status == AlertStatus.SNOOZED) at + 1_800_000 else null, null, null)

    /** The screen checks, back in front, that its episode is still pending: these tests keep one pending. */
    private fun seedPending() {
        seeded = GlucoseAlertData(AlertPreferences(true, AlertMode.QUIET, 23 * 60, 7 * 60, 20, 120),
            listOf(episode(AlertStatus.NOTIFIED)))
    }

    private fun launchHypo(id: String = "e1"): ActivityScenario<HypoAlertActivity> = ActivityScenario.launch(
        HypoAlertActivity.intent(context, id, "🚨 Riesgo de hipoglucemia", "Comprueba la lectura."))

    private fun screen(scenario: ActivityScenario<HypoAlertActivity>, tag: String): View? {
        var found: View? = null
        scenario.onActivity { found = it.window.decorView.findViewWithTag(tag) }
        return found
    }

    @Test fun theFullScreenShowsTheNoticeAndEachButtonActsAndCloses() {
        seedPending()
        for (action in AlertAction.entries) {
            pressed.clear()
            launchHypo().use { scenario ->
                until("title") { (screen(scenario, HypoAlertActivity.TAG_TITLE) as? TextView)?.text == "🚨 Riesgo de hipoglucemia" }
                assertEquals("Comprueba la lectura.", (screen(scenario, HypoAlertActivity.TAG_TEXT) as TextView).text)
                // Without a reading the screen says the cause, never a number.
                until("glucose status") {
                    (screen(scenario, HypoAlertActivity.TAG_GLUCOSE_STATUS) as? TextView)?.text?.toString()
                        ?.let { it.isNotEmpty() && it != GlucoseAlertText.FULL_SCREEN_READING } == true
                }
                assertEquals(View.GONE, screen(scenario, HypoAlertActivity.TAG_GLUCOSE)?.visibility)
                val tag = HypoAlertActivity.TAG_ACTION + action.code
                assertEquals(GlucoseAlertText.action(action), (screen(scenario, tag) as TextView).text)
                scenario.onActivity { assertTrue(requireNotNull(it.window.decorView.findViewWithTag<View>(tag)).performClick()) }
                until("closed after ${action.code}") { scenario.state == Lifecycle.State.DESTROYED }
                assertEquals(listOf("e1" to action), pressed.toList())
            }
        }
    }

    /** ADR 0113: «He tomado hidratos» opens its form and answers nothing by itself. */
    @Test fun theFullScreenOpensTheRescueWithoutAnsweringTheEpisode() {
        seedPending()
        val opened: MutableList<String> = Collections.synchronizedList(mutableListOf())
        HypoAlertActivity.rescue = { _, id -> opened += id }
        try {
            launchHypo().use { scenario ->
                until("rescue") { screen(scenario, HypoAlertActivity.TAG_RESCUE) != null }
                assertEquals(org.bolusai.next.rescue.RescueText.TITLE,
                    (screen(scenario, HypoAlertActivity.TAG_RESCUE) as TextView).text)
                scenario.onActivity {
                    assertTrue(requireNotNull(it.window.decorView.findViewWithTag<View>(HypoAlertActivity.TAG_RESCUE)).performClick())
                }
                until("closed") { scenario.state == Lifecycle.State.DESTROYED }
            }
        } finally {
            HypoAlertActivity.rescue = null
        }
        assertEquals(listOf("e1"), opened.toList())
        assertTrue(pressed.isEmpty())
    }

    @Test fun theFullScreenClosesWhenItsNoticeIsWithdrawn() {
        seedPending()
        launchHypo().use { scenario ->
            until("shown") { screen(scenario, HypoAlertActivity.TAG_TITLE) != null }
            HypoAlertActivity.close("other")
            SystemClock.sleep(200)
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            HypoAlertActivity.closeUnless(setOf("e1"))
            SystemClock.sleep(200)
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            HypoAlertActivity.close("e1")
            until("closed") { scenario.state == Lifecycle.State.DESTROYED }
        }
        assertTrue(pressed.isEmpty())
    }

    @Test fun theFullScreenClosesWhenItsEpisodeIsNoLongerPending() {
        seeded = GlucoseAlertData(AlertPreferences(true, AlertMode.QUIET, 23 * 60, 7 * 60, 20, 120),
            listOf(episode(AlertStatus.SNOOZED)))
        launchHypo().use { scenario ->
            until("closed") { scenario.state == Lifecycle.State.DESTROYED }
        }
        assertTrue(pressed.isEmpty())
    }
}
