package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseOrigin
import org.bolusai.meallog.MealEvent
import org.bolusai.next.doses.SqliteDoseLedger
import org.bolusai.next.meallog.SqliteMealLog
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.ui.WhatIfText
import org.bolusai.profile.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * ADR 0068 on the device: «¿Y si…?» in Predicción and «Con este bolo» in Bolo. Synthetic in-memory profile, ledger and
 * meal log only; the app's own files are never opened, and nothing the screens draw is stored.
 */
@RunWith(AndroidJUnit4::class)
class WhatIfDeviceTest {
    private val hour = 3_600_000L
    private val at = 1_791_793_800_000L
    private val writer = "test/synthetic"
    @Volatile private var events: List<DoseEvent> = emptyList()
    @Volatile private var meals: List<MealEvent> = emptyList()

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
        MainActivity.doseLedgerFactory = { context ->
            SqliteDoseLedger(context, null).also { ledger -> events.forEach { ledger.append(it) } }
        }
        MainActivity.mealLogFactory = { context ->
            SqliteMealLog(context, null).also { log -> meals.forEach { log.append(it) } }
        }
        MainActivity.dualPlanFactory = { context -> org.bolusai.next.doses.SqliteDualPlans(context, null) }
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
        fail("Missing what-if state: $what")
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { assertTrue(requireNotNull(view(it, tag)).performClick()) }
    }

    private fun type(scenario: ActivityScenario<MainActivity>, tag: String, value: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { (requireNotNull(view(it, tag)) as EditText).setText(value) }
    }

    @Test fun prediccionDrawsWhatWouldBeLeftToActAndStoresNothing() {
        events = listOf(DoseEvent.TrackingStarted("t1", at - 30 * hour, writer),
            DoseEvent.Dose("d1", at - 2 * hour, writer, "2", DoseOrigin.USER_NOTE, null))
        meals = listOf(MealEvent.TrackingStarted("t1", at - 30 * hour, writer),
            MealEvent.Meal("m1", at - 2 * hour, writer, "60", null, null, null, null, null))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await(scenario, "IOB from the engine") { text(it, "home:iob") == "1 U" }
            // «Más» opens «¿Y si…?»: Inicio has no link to it (owner decision of 2026-12-05).
            click(scenario, "tab:/menu")
            click(scenario, "link:/forecast")
            await(scenario, "the form") { view(it, "what_if:show") != null }
            scenario.onActivity { activity ->
                assertEquals(WhatIfText.HELP, text(activity, "what_if:help"))
                // ADR 0077: the chart of readings and «Glucosa futura» are on Inicio only.
                assertNull(view(activity, "glucose_chart"))
                assertNull(view(activity, "forecast_band"))
                // The form sits under the lane of what is logged, and draws nothing until asked.
                val content = activity.findViewById<LinearLayout>(R.id.screen_content)
                assertTrue(content.indexOfChild(requireNotNull(view(activity, "activity_lane"))) <
                    content.indexOfChild(requireNotNull(view(activity, "what_if"))))
                assertNull(view(activity, "what_if_lane"))
                assertTrue(requireNotNull(view(activity, "what_if:show")).isEnabled)
            }
            type(scenario, "what_if:carbs", "20")
            type(scenario, "what_if:insulin", "3")
            click(scenario, "what_if:show")
            await(scenario, "the hypothetical lane") { view(it, "what_if_lane_line_3") != null }
            scenario.onActivity { activity ->
                // 1 U left plus 3 U; 30 g left plus 20 g. The end time is in the zone of the device.
                assertTrue(requireNotNull(text(activity, "what_if_lane_line_0")).startsWith("Insulina activa: 4 U ahora, se acaba"))
                assertTrue(requireNotNull(text(activity, "what_if_lane_line_1"))
                    .startsWith("Hidratos por absorber: 50 g ahora, se acaban"))
                assertEquals("Lo ya anotado más 3 U y 20 g, contados desde ahora.", text(activity, "what_if_lane_line_2"))
                assertEquals(WhatIfText.NOT_A_FORECAST, text(activity, "what_if_lane_line_3"))
                assertNull(view(activity, "what_if_lane_line_4"))
                assertNotNull(view(activity, "what_if_lane_plot"))
                // The lane of what is really logged is untouched, and the typed amounts are still in the form.
                assertTrue(requireNotNull(text(activity, "activity_lane_line_0")).startsWith("Insulina activa: 1 U ahora"))
                assertEquals("20", (view(activity, "what_if:carbs") as EditText).text.toString())
            }
            // Editing an amount removes the lane drawn for the previous ones; a value that is no number says so.
            type(scenario, "what_if:insulin", "3..5")
            scenario.onActivity { assertNull(view(it, "what_if_lane")) }
            click(scenario, "what_if:show")
            await(scenario, "the cause") { view(it, "what_if:cause:0") != null }
            scenario.onActivity { activity ->
                assertEquals("La insulina no es un número válido", text(activity, "what_if:cause:0"))
                assertNull(view(activity, "what_if_lane"))
            }
            // Nothing was noted: the IOB and the COB of Inicio are those of the logs, and the form starts empty again.
            click(scenario, "tab:/")
            await(scenario, "Inicio") { text(it, "home:iob") == "1 U" }
            scenario.onActivity { assertEquals("30 g", text(it, "home:cob")) }
            click(scenario, "tab:/menu")
            click(scenario, "link:/forecast")
            await(scenario, "the form again") { view(it, "what_if:carbs") != null }
            scenario.onActivity { activity ->
                assertEquals("", (view(activity, "what_if:carbs") as EditText).text.toString())
                assertNull(view(activity, "what_if:cause:0"))
            }
        }
    }

    @Test fun boloShowsTheLaneWithTheProposedDoseAndTheMealUnderTheResult() {
        // Both logs started and empty: nothing is active, so the lane is the dose and the meal of the calculation.
        events = listOf(DoseEvent.TrackingStarted("t1", at - 30 * hour, writer))
        meals = listOf(MealEvent.TrackingStarted("t1", at - 30 * hour, writer))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await(scenario, "IOB from the engine") { text(it, "home:iob")?.endsWith(" U") == true }
            click(scenario, "tab:/bolus")
            await(scenario, "Bolo") { view(it, "test_calc:run") != null }
            scenario.onActivity { assertNull(view(it, "with_bolus")) }
            type(scenario, "test_calc:carbs", "45")
            click(scenario, "test_calc:run")
            await(scenario, "the lane with this bolus") { view(it, "with_bolus_line_3") != null }
            scenario.onActivity { activity ->
                assertTrue(requireNotNull(text(activity, "with_bolus_line_0")).startsWith("Insulina activa: "))
                assertTrue(requireNotNull(text(activity, "with_bolus_line_0")).contains(" U ahora, se acaba"))
                assertTrue(requireNotNull(text(activity, "with_bolus_line_1"))
                    .startsWith("Hidratos por absorber: 45 g ahora, se acaban"))
                assertTrue(Regex("Lo ya anotado más [0-9,]+ U de este bolo y 45 g de esta comida, contados desde ahora\\.")
                    .matches(requireNotNull(text(activity, "with_bolus_line_2"))))
                assertEquals(WhatIfText.NOT_A_FORECAST, text(activity, "with_bolus_line_3"))
                assertNotNull(view(activity, "with_bolus_plot"))
                // Under the result of the calculation, in the same container.
                val card = requireNotNull(view(activity, "with_bolus"))
                val container = card.parent as LinearLayout
                val result = requireNotNull(view(activity, "test_calc:card:result"))
                assertTrue(result.parent === container)
                assertTrue(container.indexOfChild(result) < container.indexOfChild(card))
            }
            // Editing the form discards the result and its lane with it, at once.
            type(scenario, "test_calc:carbs", "50")
            scenario.onActivity { activity ->
                assertNull(view(activity, "with_bolus"))
                assertNull(view(activity, "test_calc:total"))
            }
        }
    }
}
