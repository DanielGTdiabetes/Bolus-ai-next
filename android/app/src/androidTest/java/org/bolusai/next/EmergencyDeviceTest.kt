package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.bolusai.next.doses.SqliteDoseLedger
import org.bolusai.next.meallog.SqliteMealLog
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.ui.EmergencyText
import org.bolusai.profile.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * ADR 0125 on the device: «Calculadora de emergencia» fills its ratios from the settings in use, calculates as the
 * person types and forgets an expired glucose. Synthetic in-memory settings only; the app's own files are never opened.
 */
@RunWith(AndroidJUnit4::class)
class EmergencyDeviceTest {
    private val at = 1_791_793_800_000L
    private val writer = "test/synthetic"

    @Before fun isolate() {
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { context ->
            SqliteClinicalProfileRepository(context, null).also { repository ->
                fun value(text: String) = ProfileValue.Entered(CanonicalDecimal(text))
                // Linear curve with DIA 4 h: a 2 U dose two hours ago leaves exactly 1 U.
                val content = ProfileContent(ProfileCatalog.CURRENT_SCHEMA, Setting.Declared(GlucoseUnit.MG_DL),
                    Setting.Declared(ProfileTimeZone("Europe/Madrid")), listOf(
                        ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, value("10")),
                        ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, value("40")),
                        ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, value("110"))))
                    .withLimit(ProfileLimit.ROUND_STEP, value("0.1"))
                    .withLimit(ProfileLimit.MAX_BOLUS, value("15"))
                    .withLimit(ProfileLimit.MAX_CORRECTION, value("5"))
                    .withLimit(ProfileLimit.MAX_IOB, value("0"))
                    .withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, value("0"))
                    .withLimit(ProfileLimit.INSULIN_DIA, value("4"))
                    .withInsulinCurve(Setting.Declared(InsulinCurveCode.LINEAR))
                assertTrue(repository.save(ProfileWrite(0, content, ProfileOrigin.MANUAL, null), at - 1_000, writer)
                    is ProfileSave.Saved)
                val profiles = ClinicalProfiles(repository, ProfileClock { at }, writer, TimeZoneRules { true })
                val state = profiles.readState() as ProfileGateState.Evaluated
                assertTrue(profiles.record(profiles.confirmRequest(state, OperationId(UUID.randomUUID().toString())))
                    is ConfirmationOutcome.Recorded)
            }
        }
        MainActivity.doseLedgerFactory = { SqliteDoseLedger(it, null) }
        MainActivity.mealLogFactory = { SqliteMealLog(it, null) }
        MainActivity.dualPlanFactory = { org.bolusai.next.doses.SqliteDualPlans(it, null) }
        MainActivity.clock = { at }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.doseLedgerFactory = null
        MainActivity.mealLogFactory = null
        MainActivity.dualPlanFactory = null
        MainActivity.clock = { System.currentTimeMillis() }
    }

    private fun type(scenario: ActivityScenario<MainActivity>, tag: String, value: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { (requireNotNull(view(it, tag)) as android.widget.EditText).setText(value) }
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
        fail("Missing synthetic activity state: $what")
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { assertTrue(requireNotNull(view(it, tag)).performClick()) }
    }

    @Test fun theDoseFollowsWhatIsTypedAndAnExpiredGlucoseIsForgotten() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click(scenario, "tab:/menu")
            click(scenario, "link:/manual")
            await(scenario, "ratio of the settings") { text(it, "emergency:carb_ratio") == "10" }
            scenario.onActivity {
                assertEquals("40", text(it, "emergency:sensitivity"))
                assertEquals("110", text(it, "emergency:target"))
                assertEquals("Falta: Glucosa, Hidratos nuevos, IOB", text(it, "emergency:cause"))
            }
            type(scenario, "emergency:glucose", "190")
            type(scenario, "emergency:carbs", "60")
            scenario.onActivity { assertNull("a blank IOB is not 0", view(it, "emergency:total")) }
            type(scenario, "emergency:iob", "1")
            // 60 / 10 + (190 - 110) / 40 - 1
            scenario.onActivity { assertEquals("7 U", text(it, "emergency:total")) }
            type(scenario, "emergency:carb_ratio", "12")
            scenario.onActivity { assertEquals("6 U", text(it, "emergency:total")) }
            type(scenario, "emergency:glucose", "60")
            scenario.onActivity {
                assertEquals("0 U", text(it, "emergency:total"))
                assertNotNull(view(it, "emergency:rescue"))
            }
            scenario.recreate()
            await(scenario, "typed values after a rotation") { text(it, "emergency:carbs") == "60" }

            MainActivity.clock = { at + 600_001L }
            scenario.recreate()
            await(scenario, "expired glucose") { text(it, "emergency:cause") == EmergencyText.EXPIRED }
            scenario.onActivity {
                listOf("glucose", "carbs", "iob").forEach { field -> assertEquals("", text(it, "emergency:$field")) }
                assertEquals("12", text(it, "emergency:carb_ratio"))
            }
        }
    }
}
