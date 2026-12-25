package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.exercise.ExerciseIntensity
import org.bolusai.exercise.ExerciseLogRead
import org.bolusai.next.alerts.GlucoseAlertStore
import org.bolusai.next.alerts.GlucoseAlerts
import org.bolusai.next.alerts.SqliteGlucoseAlertStore
import org.bolusai.next.doses.SqliteDoseLedger
import org.bolusai.next.exercise.ClosableExerciseLog
import org.bolusai.next.exercise.ExerciseLogs
import org.bolusai.next.exercise.ExerciseLowAlert
import org.bolusai.next.exercise.SqliteExerciseLog
import org.bolusai.next.exercise.VolatileExerciseLowAlertSwitch
import org.bolusai.next.meallog.SqliteMealLog
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.ui.ExerciseEditing
import org.bolusai.next.ui.GlucoseAlertText
import org.bolusai.next.ui.HistoryText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR 0115 on the device: exercise is noted and edited in Historial, a running one is ended from Compañero and the
 * earlier low warning is a switch of Ajustes → Avisos. Synthetic stores in memory; the app's own files stay closed.
 */
@RunWith(AndroidJUnit4::class)
class ExerciseDeviceTest {
    private val minute = 60_000L
    private val at = 1_791_793_800_000L
    @Volatile private var now = at
    private lateinit var log: SqliteExerciseLog
    private lateinit var alerts: SqliteGlucoseAlertStore
    private val switch = VolatileExerciseLowAlertSwitch()

    @Before fun isolate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        log = SqliteExerciseLog(context, null)
        alerts = SqliteGlucoseAlertStore(context, null)
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { SqliteClinicalProfileRepository(it, null) }
        MainActivity.doseLedgerFactory = { SqliteDoseLedger(it, null) }
        MainActivity.mealLogFactory = { SqliteMealLog(it, null) }
        // One in-memory database per test, kept open: closing a caller's handle must not lose it.
        GlucoseAlerts.storeFactory = { object : GlucoseAlertStore by alerts { override fun close() = Unit } }
        ExerciseLogs.factory = {
            object : ClosableExerciseLog {
                override fun read() = log.read()
                override fun append(event: org.bolusai.exercise.ExerciseEvent) = log.append(event)
                override fun close() = Unit
            }
        }
        ExerciseLowAlert.switchFactory = { switch }
        MainActivity.clock = { now }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.doseLedgerFactory = null
        MainActivity.mealLogFactory = null
        GlucoseAlerts.storeFactory = null
        ExerciseLogs.factory = null
        ExerciseLowAlert.switchFactory = null
        MainActivity.clock = { System.currentTimeMillis() }
        log.close()
        alerts.close()
    }

    private fun sessions() = (log.read() as ExerciseLogRead.Available).state.sessions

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
        fail("Missing exercise state: $what")
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { assertTrue(requireNotNull(view(it, tag)).performClick()) }
    }

    private fun type(scenario: ActivityScenario<MainActivity>, tag: String, value: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { (requireNotNull(view(it, tag)) as EditText).setText(value) }
    }

    @Test fun historialNotesListsAndCorrectsAnExercise() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click(scenario, "link:/history")
            click(scenario, "exercise:card:toggle")
            type(scenario, "exercise:minutes", "45")
            click(scenario, "exercise:save")
            await(scenario, "the missing intensity") {
                text(it, "exercise:rejected") == HistoryText.rejected(ExerciseEditing.INTENSITY_MISSING)
            }
            assertTrue(sessions().isEmpty())
            click(scenario, "exercise:intensity:moderate")
            click(scenario, "exercise:save")
            await(scenario, "saved") { text(it, "exercise:saved")?.endsWith("45 min · intensidad moderada.") == true }
            val noted = sessions().single()
            assertEquals(listOf(at, 45L), listOf(noted.startedAtEpochMs, noted.durationMinutes?.toLong()))
            await(scenario, "listed") {
                text(it, "history:entry:${noted.eventId}")?.endsWith("Ejercicio · 45 min · intensidad moderada") == true
            }
            // Never sent and never a dish: the entry only offers its editing.
            click(scenario, "history:edit:${noted.eventId}")
            type(scenario, "history:form:minutes", "30")
            click(scenario, "history:form:intensity:high")
            click(scenario, "history:form:save")
            await(scenario, "corrected") { sessions().single().replacesEventId == noted.eventId }
            assertEquals(30, sessions().single().durationMinutes)
            assertEquals(ExerciseIntensity.HIGH, sessions().single().intensity)
        }
    }

    @Test fun aRunningExerciseIsEndedFromTheCompanion() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click(scenario, "tab:/notifications")
            await(scenario, "Compañero") { view(it, "alerts:state:line") != null }
            scenario.onActivity { assertNull(view(it, "exercise:companion")) }
            click(scenario, "tab:/")
            click(scenario, "link:/history")
            click(scenario, "exercise:card:toggle")
            click(scenario, "exercise:intensity:low")
            click(scenario, "exercise:start_now")
            await(scenario, "running") { view(it, "exercise:running") != null }
            scenario.onActivity { assertNull(view(it, "exercise:start_now")) }
            now = at + 40 * minute
            click(scenario, "tab:/notifications")
            await(scenario, "still running since") {
                text(it, "exercise:companion:since")?.endsWith("intensidad baja") == true
            }
            click(scenario, "exercise:companion:finish")
            await(scenario, "ended") { text(it, "exercise:companion:saved")?.contains("40 min") == true }
            assertEquals(40, sessions().single().durationMinutes)
        }
    }

    @Test fun theEarlierWarningIsSavedWithTheFormOfTheAlerts() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click(scenario, "tab:/notifications")
            click(scenario, "alerts:open_settings")
            await(scenario, "off at first") { view(it, "alerts:form:exercise_low:off")?.isSelected == true }
            click(scenario, "alerts:form:enabled:on")
            click(scenario, "alerts:form:mode:balanced")
            type(scenario, "alerts:form:quiet_start", "23:00")
            type(scenario, "alerts:form:quiet_end", "07:00")
            type(scenario, "alerts:form:repeat_critical", "20")
            type(scenario, "alerts:form:repeat_high", "120")
            click(scenario, "alerts:form:exercise_low:on")
            scenario.onActivity { assertNotNull(view(it, "alerts:form:exercise_low:help")) }
            assertFalse("Nothing is stored before «Guardar»", switch.enabled)
            click(scenario, "alerts:form:save")
            await(scenario, "saved") { text(it, "alerts:form:saved") == GlucoseAlertText.SAVED }
            assertTrue(switch.enabled)
        }
    }
}
