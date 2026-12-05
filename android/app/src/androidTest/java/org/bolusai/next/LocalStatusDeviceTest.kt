package org.bolusai.next

import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.status.StatusGroup
import org.bolusai.status.StatusItem
import org.bolusai.status.StatusLevel
import org.bolusai.status.StatusProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR 0065: «Estado» lists every element with its state, cause and code, keeps the link to Diagnóstico and offers the
 * export and the clearing of the technical log as enabled buttons. Synthetic providers only; nothing is exported.
 */
@RunWith(AndroidJUnit4::class)
class LocalStatusDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun provider(item: StatusItem) = object : StatusProvider {
        override val id = item.id
        override val group = item.group
        override val title = item.title
        override fun items(nowEpochMs: Long) = listOf(item)
    }

    private fun launch(): ActivityScenario<MainActivity> {
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { org.bolusai.next.profile.SqliteClinicalProfileRepository(it, null) }
        MainActivity.dexcomLogReader = { emptyDexcomLog }
        MainActivity.statusProvidersFactory = { _ ->
            listOf(
                provider(StatusItem("dexcom", StatusGroup.SOURCES, "Dexcom", StatusLevel.ABSENT,
                    "Todavía no ha llegado ninguna emisión de Dexcom.", "status.dexcom.no_broadcasts")),
                provider(StatusItem("notice.basal_reminder", StatusGroup.NOTICES, "Recordatorio de basal", StatusLevel.ERROR,
                    "Las notificaciones de Next están desactivadas.", "status.notice.notifications_blocked")),
                provider(StatusItem("store.meal-log", StatusGroup.STORES, "Registro de comidas", StatusLevel.OK, "Versión 2 · 12 KB.")),
            )
        }
        return ActivityScenario.launch(MainActivity::class.java)
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.dexcomLogReader = null
        MainActivity.statusProvidersFactory = null
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        instrumentation.waitForIdleSync()
        scenario.onActivity { it.findViewById<View>(R.id.app_shell).findViewWithTag<View>(tag).performClick() }
        instrumentation.waitForIdleSync()
    }

    @Test fun statusShowsEveryElementWithItsCauseAndTheTools() {
        launch().use { scenario ->
            click(scenario, "tab:/menu")
            click(scenario, "link:/status")
            // The read runs off the main thread; wait for the headline instead of the reading line.
            val deadline = System.currentTimeMillis() + 5_000
            var headline: TextView? = null
            while (headline == null && System.currentTimeMillis() < deadline) {
                instrumentation.waitForIdleSync()
                scenario.onActivity { headline = it.findViewById<View>(R.id.app_shell).findViewWithTag("status:headline:text") }
            }
            scenario.onActivity { activity ->
                val root = activity.findViewById<View>(R.id.app_shell)
                assertEquals("1 elemento con error.", headline?.text.toString())
                val cause = root.findViewWithTag<TextView>("status:item:notice.basal_reminder:0")
                assertTrue(cause.text.startsWith("Error · Las notificaciones"))
                assertEquals("Código: status.notice.notifications_blocked",
                    root.findViewWithTag<TextView>("status:item:notice.basal_reminder:1").text.toString())
                assertNotNull(root.findViewWithTag<View>("status:item:store.meal-log:0"))
                listOf("status:export", "status:clear").forEach {
                    assertTrue(it, root.findViewWithTag<Button>(it).isEnabled)
                }
                assertNotNull(root.findViewWithTag<View>("link:native/diagnostics"))
            }
        }
    }
}
