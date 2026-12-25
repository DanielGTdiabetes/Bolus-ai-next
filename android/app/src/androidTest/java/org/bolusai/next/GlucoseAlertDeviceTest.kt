package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import org.bolusai.next.alerts.SqliteGlucoseAlertStore
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.ui.GlucoseAlertEditing
import org.bolusai.next.ui.GlucoseAlertText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR 0053 on the device: Compañero saves the preferences of the alerts with one «Guardar», chooses nothing for the
 * user, lists an active episode and acts on it. A synthetic store in memory; the app's own file, the alarm and the
 * notices are never touched (GlucoseAlertStorageGuard).
 */
@RunWith(AndroidJUnit4::class)
class GlucoseAlertDeviceTest {
    private val at = 1_791_793_800_000L
    private var store: SqliteGlucoseAlertStore? = null
    @Volatile private var seeded: GlucoseAlertData? = null

    @Before fun isolate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { SqliteClinicalProfileRepository(it, null) }
        GlucoseAlerts.storeFactory = {
            // One in-memory database per test, kept open: closing a call's handle must not lose it.
            val s = store ?: SqliteGlucoseAlertStore(context, null).also { created ->
                seeded?.let { data -> created.update { data } }
                store = created
            }
            object : org.bolusai.next.alerts.GlucoseAlertStore by s { override fun close() = Unit }
        }
        MainActivity.clock = { at }
    }

    @After fun clear() {
        store?.close()
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        GlucoseAlerts.storeFactory = null
        MainActivity.clock = { System.currentTimeMillis() }
    }

    private fun view(activity: MainActivity, tag: String): View? =
        activity.findViewById<View>(R.id.app_shell).findViewWithTag(tag)

    private fun text(activity: MainActivity, tag: String): String? = (view(activity, tag) as? TextView)?.text?.toString()

    private fun await(scenario: ActivityScenario<MainActivity>, what: String, check: (MainActivity) -> Boolean) {
        val until = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < until) {
            var done = false
            scenario.onActivity { done = check(it) }
            if (done) return
            SystemClock.sleep(25)
        }
        fail("Missing alerts state: $what")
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

    @Test fun thePreferencesStartBlankAndAreSavedWithOneSave() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click(scenario, "tab:/notifications")
            await(scenario, "not configured") { text(it, "alerts:state:line") == GlucoseAlertText.NOT_CONFIGURED }
            // Owner decision 2026-12-05: Compañero has no settings and no links; the form is in Ajustes → Avisos.
            scenario.onActivity { activity ->
                assertNull(view(activity, "alerts:form"))
                assertNull(view(activity, "alerts:form:save"))
                listOf("/forecast", "/basal", "/profile", "/supplies").forEach {
                    assertNull(view(activity, "link:$it"))
                }
            }
            click(scenario, "alerts:open_settings")
            await(scenario, "Ajustes → Avisos") { view(it, "settings:ALERTS")?.isSelected == true }
            scenario.onActivity { activity ->
                assertEquals("", (view(activity, "alerts:form:quiet_start") as EditText).text.toString())
                assertEquals(false, view(activity, "alerts:form:enabled:on")?.isSelected)
            }
            click(scenario, "alerts:form:save")
            await(scenario, "rejected") {
                text(it, "alerts:form:rejected") == GlucoseAlertText.rejected(GlucoseAlertEditing.ENABLED_MISSING)
            }
            assertNull(stored().preferences)
            click(scenario, "alerts:form:enabled:on")
            click(scenario, "alerts:form:mode:balanced")
            type(scenario, "alerts:form:quiet_start", "23:00")
            type(scenario, "alerts:form:quiet_end", "07:00")
            type(scenario, "alerts:form:repeat_critical", "20")
            type(scenario, "alerts:form:repeat_high", "120")
            click(scenario, "alerts:form:save")
            await(scenario, "saved") { text(it, "alerts:form:saved") == GlucoseAlertText.SAVED }
            assertEquals(AlertPreferences(true, AlertMode.BALANCED, 23 * 60, 7 * 60, 20, 120), stored().preferences)
            click(scenario, "tab:/notifications")
            await(scenario, "on") { text(it, "alerts:state:line") == "${GlucoseAlertText.ON} · Equilibrado" }
            // ADR 0126: the way to the settings of the alerts is always there.
            scenario.onActivity { assertNotNull(view(it, "alerts:open_settings")) }
        }
    }

    @Test fun anActiveEpisodeIsListedWithItsButtons() {
        val episode = AlertEpisode("e1", "hypo_risk:active", AlertKind.HYPO_RISK, AlertSeverity.CRITICAL,
            AlertStatus.NOTIFIED, AlertVariant.HYPO_RISK, AlertRoute.FORECAST, null, at - 600_000, at - 600_000,
            at - 600_000, null, null, null, null)
        seeded = GlucoseAlertData(AlertPreferences(true, AlertMode.QUIET, 23 * 60, 7 * 60, 20, 120), listOf(episode))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click(scenario, "tab:/notifications")
            await(scenario, "episode") { text(it, "alerts:episode:e1:title") == "Riesgo de hipoglucemia" }
            scenario.onActivity { assertNull(view(it, "alerts:form")) }
            // ADR 0113
            scenario.onActivity { assertEquals("He tomado hidratos", text(it, "alerts:episode:e1:rescue")) }
            click(scenario, "alerts:episode:e1:snooze")
            await(scenario, "snoozed") { text(it, "alerts:episode:e1:since")?.contains("pospuesto") == true }
            assertEquals(AlertStatus.SNOOZED, stored().episodes.single().status)
            assertEquals(at + 30 * 60_000L, stored().episodes.single().snoozedUntilEpochMs)
            // ADR 0091: a postponed episode no longer offers «30 min» again.
            scenario.onActivity { assertNull(view(it, "alerts:episode:e1:snooze")) }
            click(scenario, "alerts:episode:e1:dismiss")
            await(scenario, "dismissed") { view(it, "alerts:none") != null }
            assertEquals(AlertStatus.DISMISSED, stored().episodes.single().status)
        }
    }
}
