package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealLogCodes
import org.bolusai.meallog.MealLogRead
import org.bolusai.next.meallog.ClosableMealLog
import org.bolusai.next.meallog.SqliteMealLog
import org.bolusai.next.rescue.HypoRescueNotices
import org.bolusai.next.rescue.RescueActivity
import org.bolusai.next.rescue.RescueEditing
import org.bolusai.next.rescue.RescueText
import org.bolusai.next.ui.HistoryEditing
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneId
import java.util.UUID

/**
 * ADR 0113 on the device: the form «He tomado hidratos» proposes 15 g and now, stores nothing until «Guardar», notes one
 * rescue also after a rotation or a retry, and says why it could not. A synthetic meal log in memory; the app's own
 * files, alarm and notices are never touched.
 */
@RunWith(AndroidJUnit4::class)
class RescueDeviceTest {
    private val at = 1_791_793_800_000L
    private val zone = ZoneId.systemDefault()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var log: SqliteMealLog

    @Before fun isolate() {
        log = SqliteMealLog(context, null)
        // One in-memory log per test, kept open: closing a call's handle must not lose it.
        MainActivity.mealLogFactory = { object : ClosableMealLog, org.bolusai.meallog.MealLog by log { override fun close() = Unit } }
        MainActivity.clock = { at }
        var next = 0
        MainActivity.mealEventIds = { "rescue-${++next}" }
        HypoRescueNotices.takeSaved()
    }

    @After fun clear() {
        log.close()
        MainActivity.mealLogFactory = null
        MainActivity.clock = { System.currentTimeMillis() }
        MainActivity.mealEventIds = { UUID.randomUUID().toString() }
        HypoRescueNotices.takeSaved()
    }

    private fun startLog() { log.append(MealEvent.TrackingStarted("t1", at - 3_600_000, "test/synthetic")) }
    private fun meals() = (log.read() as MealLogRead.Available).state.meals

    private fun launch(): ActivityScenario<RescueActivity> =
        ActivityScenario.launch(RescueActivity.intent(context, "synthetic-episode"))

    private fun view(scenario: ActivityScenario<RescueActivity>, tag: String): View? {
        var found: View? = null
        scenario.onActivity { found = it.findViewById<ViewGroup>(android.R.id.content).findViewWithTag(tag) }
        return found
    }

    private fun text(scenario: ActivityScenario<RescueActivity>, tag: String) =
        (view(scenario, tag) as? TextView)?.text?.toString()

    private fun type(scenario: ActivityScenario<RescueActivity>, tag: String, value: String) {
        scenario.onActivity { (it.findViewById<ViewGroup>(android.R.id.content).findViewWithTag<EditText>(tag)).setText(value) }
    }

    private fun click(scenario: ActivityScenario<RescueActivity>, tag: String) {
        scenario.onActivity {
            assertTrue(it.findViewById<ViewGroup>(android.R.id.content).findViewWithTag<View>(tag).performClick())
        }
    }

    private fun closed(scenario: ActivityScenario<RescueActivity>) {
        val until = SystemClock.uptimeMillis() + 8_000
        while (scenario.state != Lifecycle.State.DESTROYED) {
            if (SystemClock.uptimeMillis() > until) fail("The form is still open")
            SystemClock.sleep(25)
        }
    }

    @Test fun oneSaveNotesTheRescueAndTheConfirmationTakesThePlaceOfTheForm() {
        startLog()
        launch().use { scenario ->
            assertEquals("15", text(scenario, "rescue:carbs"))
            assertEquals(HistoryEditing.whenText(at, zone), text(scenario, "rescue:when"))
            assertEquals(emptyList<MealEvent.Meal>(), meals())
            type(scenario, "rescue:carbs", "20")
            // A rotated screen keeps what was typed and its one identity.
            scenario.recreate()
            assertEquals("20", text(scenario, "rescue:carbs"))
            click(scenario, "rescue:save")
            val meal = meals().single()
            assertEquals("rescue-1", meal.eventId)
            assertEquals(listOf<Any?>(true, "20", at, null, null, null, null, null), listOf(meal.rescue, meal.carbsText,
                meal.takenAtEpochMs, meal.doseEventId, meal.fiberText, meal.fatText, meal.proteinText, meal.name))
            assertEquals("✓ ${RescueText.SAVED}", text(scenario, "rescue:saved"))
            assertTrue(text(scenario, "rescue:saved:line:0").orEmpty().startsWith("20 g de hidratos a las "))
            assertNull(view(scenario, "rescue:save"))
            scenario.recreate()
            assertEquals("✓ ${RescueText.SAVED}", text(scenario, "rescue:saved"))
            assertEquals(1, meals().size)
            click(scenario, "rescue:again")
            closed(scenario)
        }
        assertTrue(HypoRescueNotices.takeSaved())
    }

    @Test fun leavingWithoutSavingNotesNothing() {
        startLog()
        launch().use { scenario ->
            click(scenario, "rescue:cancel")
            closed(scenario)
        }
        assertEquals(emptyList<MealEvent.Meal>(), meals())
        assertFalse(HypoRescueNotices.takeSaved())
    }

    @Test fun whatCannotBeSavedSaysItsCauseAndKeepsTheForm() {
        launch().use { scenario ->
            type(scenario, "rescue:carbs", "")
            click(scenario, "rescue:save")
            assertEquals(RescueText.rejected(RescueEditing.CARBS_INVALID), text(scenario, "rescue:rejected"))
            type(scenario, "rescue:carbs", "10")
            click(scenario, "rescue:save")
            assertEquals(RescueText.rejected(MealLogCodes.TRACKING_NOT_STARTED), text(scenario, "rescue:rejected"))
            assertEquals("10", text(scenario, "rescue:carbs"))
            startLog()
            type(scenario, "rescue:when", HistoryEditing.whenText(at + 3_600_000, zone))
            click(scenario, "rescue:save")
            assertEquals(RescueText.rejected(MealLogCodes.OCCURRED_AFTER_NOTE), text(scenario, "rescue:rejected"))
            assertEquals(emptyList<MealEvent.Meal>(), meals())
            type(scenario, "rescue:when", HistoryEditing.whenText(at, zone))
            click(scenario, "rescue:save")
            assertNull(view(scenario, "rescue:rejected"))
            assertEquals(listOf("10"), meals().map { it.carbsText })
        }
    }

    @Suppress("DEPRECATION")
    @Test fun onlyNextOpensTheForm() {
        val info = context.packageManager.getActivityInfo(
            android.content.ComponentName(context, RescueActivity::class.java), 0)
        assertFalse(info.exported)
    }
}
