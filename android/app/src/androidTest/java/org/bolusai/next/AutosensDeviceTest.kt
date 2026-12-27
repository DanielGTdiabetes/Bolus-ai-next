package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealEvent
import org.bolusai.next.application.AutosensInputs
import org.bolusai.next.basal.SqliteBasalLog
import org.bolusai.next.doses.SqliteDoseLedger
import org.bolusai.next.meallog.SqliteMealLog
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.suggestions.InMemoryIsfSuggestionStore
import org.bolusai.next.suggestions.IsfSuggestionRead
import org.bolusai.profile.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID

/**
 * ADR 0074 on the device: Autosens in Bolo and in Ajustes → Análisis, with a synthetic in-memory profile, dose ledger,
 * meal log and basal log and injected readings. The app's own files and its Dexcom log are never opened.
 *
 * The registers give a TDD ratio of ×0,70 (one dose of 4 U in the last 24 h, no basal noted, a typical dose of 40 U)
 * and too few readings for the local part (×1), so the hybrid is ×0,70.
 */
@RunWith(AndroidJUnit4::class)
class AutosensDeviceTest {
    private val hour = 3_600_000L
    private val writer = "test/synthetic"

    /** 2026-12-04 21:30 in Madrid, the zone of the synthetic profile. */
    private val at = LocalDateTime.of(2026, 12, 4, 20, 30).toInstant(ZoneOffset.UTC).toEpochMilli()
    @Volatile private var autosensOn = true
    @Volatile private var ledger: SqliteDoseLedger? = null
    private val asked = mutableListOf<Pair<Long, Long>>()
    private val suggestions = InMemoryIsfSuggestionStore()

    @Before fun isolate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { context ->
            SqliteClinicalProfileRepository(context, null).also { repository ->
                fun value(text: String) = ProfileValue.Entered(CanonicalDecimal(text))
                var content = ProfileContent(ProfileCatalog.CURRENT_SCHEMA, Setting.Declared(GlucoseUnit.MG_DL),
                    Setting.Declared(ProfileTimeZone("Europe/Madrid")), listOf(
                        ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, value("10")),
                        ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, value("50")),
                        ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, value("110"))))
                    .withLimit(ProfileLimit.ROUND_STEP, value("0.1"))
                    .withLimit(ProfileLimit.MAX_BOLUS, value("15"))
                    .withLimit(ProfileLimit.MAX_CORRECTION, value("5"))
                    .withLimit(ProfileLimit.MAX_IOB, value("0"))
                    .withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, value("0"))
                    .withLimit(ProfileLimit.INSULIN_DIA, value("4"))
                    .withLimit(ProfileLimit.INSULIN_PEAK, value("75"))
                    .withInsulinCurve(Setting.Declared(InsulinCurveCode.LINEAR))
                    .withLimit(ProfileLimit.AUTOSENS_ENABLED, value(if (autosensOn) "1" else "0"))
                if (autosensOn) {
                    // The values the owner uses in bolus_ai (ADR 0072) and a typical daily dose of 40 U.
                    content = content.withLimit(ProfileLimit.AUTOSENS_MIN_RATIO, value("0.7"))
                        .withLimit(ProfileLimit.AUTOSENS_MAX_RATIO, value("1.2"))
                        .withLimit(ProfileLimit.CARB_ABSORPTION, value("180"))
                        .withLimit(ProfileLimit.TDD_TYPICAL, value("40"))
                }
                assertTrue(repository.save(ProfileWrite(0, content, ProfileOrigin.MANUAL, null), at - 1_000, writer)
                    is ProfileSave.Saved)
                val profiles = ClinicalProfiles(repository, ProfileClock { at }, writer, TimeZoneRules { true })
                val state = profiles.readState() as ProfileGateState.Evaluated
                assertTrue(profiles.record(profiles.confirmRequest(state, OperationId(UUID.randomUUID().toString())))
                    is ConfirmationOutcome.Recorded)
            }
        }
        // One ledger per test, shared by every model the activity builds, so a noted dose can be read back.
        MainActivity.doseLedgerFactory = {
            ledger ?: SqliteDoseLedger(context, null).also { store ->
                store.append(DoseEvent.TrackingStarted("t1", at - 30 * hour, writer))
                store.append(DoseEvent.Dose("d1", at - 5 * hour, writer, "4", DoseOrigin.USER_NOTE, null))
                ledger = store
            }
        }
        MainActivity.mealLogFactory = { context ->
            SqliteMealLog(context, null).also { it.append(MealEvent.TrackingStarted("t1", at - 30 * hour, writer)) }
        }
        MainActivity.basalLogFactory = { SqliteBasalLog(context, null) }
        MainActivity.autosensReader = { now, window ->
            asked += now to window
            GlucoseChartPresentation.Series(now - window, now, emptyList(), emptyList(), 0)
        }
        MainActivity.isfSuggestionStoreFactory = { suggestions }
        MainActivity.isfRunStoreFactory = { org.bolusai.next.ui.VolatileIsfRuns() }
        MainActivity.clock = { at }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.doseLedgerFactory = null
        MainActivity.mealLogFactory = null
        MainActivity.basalLogFactory = null
        MainActivity.autosensReader = null
        MainActivity.isfSuggestionStoreFactory = null
        MainActivity.isfRunStoreFactory = null
        MainActivity.clock = { System.currentTimeMillis() }
        MainActivity.doseEventIds = { UUID.randomUUID().toString() }
        ledger?.close()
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
        fail("Missing Autosens state: $what")
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { assertTrue(requireNotNull(view(it, tag)).performClick()) }
    }

    private fun type(scenario: ActivityScenario<MainActivity>, tag: String, value: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { (requireNotNull(view(it, tag)) as EditText).setText(value) }
    }

    /** Presses a button of the platform dialog through the accessibility tree once its question is on screen. */
    private fun answerDialog(question: String, label: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val limit = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < limit) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            if (root != null && root.findAccessibilityNodeInfosByText(question.take(20)).isNotEmpty()) {
                val target = root.findAccessibilityNodeInfosByText(label)
                    .firstOrNull { it.isClickable && it.text?.toString().equals(label, ignoreCase = true) }
                if (target != null) {
                    assertTrue(target.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
                    instrumentation.waitForIdleSync()
                    return
                }
            }
            SystemClock.sleep(25)
        }
        fail("Dialog '$question' not shown")
    }

    /** 60 g, 190 mg/dL typed by hand and the ledger IOB of 0 U: 7,6 U without Autosens, 5,3 U with ×0,70. */
    private fun calculate(scenario: ActivityScenario<MainActivity>) {
        click(scenario, "tab:/bolus")
        click(scenario, "test_calc:carbs:manual")
        click(scenario, "test_calc:glucose:manual")
        type(scenario, "test_calc:carbs", "60")
        listOf("fiber", "fat", "protein").forEach { type(scenario, "test_calc:$it", "0") }
        type(scenario, "test_calc:glucose", "190")
        // ADR 0088: the IOB is the ledger's, 0 U (the 4 U dose is past its 4 h of action); nothing is typed.
        await(scenario, "ledger IOB") { view(it, "test_calc:iob:ledger") != null && view(it, "test_calc:iob") == null }
        click(scenario, "test_calc:run")
        await(scenario, "amount field") { view(it, "doses:given_units") != null }
    }

    @Test fun boloAppliesTheHybridRatioAndSaysHowAndTheAdvisorRunsAfterTheDose() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            calculate(scenario)
            scenario.onActivity { activity ->
                assertEquals("Calculadas: 5,3 U", text(activity, "doses:calculated_units"))
                val ratio = requireNotNull(text(activity, "test_calc:autosens:0"))
                assertTrue(ratio, ratio.startsWith("Autosens ×0,70 · Híbrido: TDD 0.70x * Local 1.00x = 0.70x"))
                assertEquals("Ratio 10 → 14,29 g/U · ISF 50 → 71,43 mg/dL/U", text(activity, "test_calc:autosens:1"))
                assertTrue(asked.isNotEmpty() && asked.all { it == at to AutosensInputs.READINGS_WINDOW_MS })
            }
            // Noting the dose stores its audit with the Autosens block; the advisor finds the local ratio within the
            // noise (×1, too few readings) and stores no suggestion.
            MainActivity.doseEventIds = { "given" }
            click(scenario, "doses:register_total")
            answerDialog(org.bolusai.next.ui.DoseHistoryText.noteQuestion("5.3"), org.bolusai.next.ui.DoseHistoryText.CONFIRM)
            await(scenario, "dose noted") {
                ((ledger?.read() as? LedgerRead.Available)?.state?.doses?.any { it.eventId == "given" }) == true
            }
            // Owner report 2026-12-12: with the dose noted Bolo is left for Inicio.
            await(scenario, "home after the dose") { it.findViewById<android.widget.TextView>(R.id.screen_title).tag == "/" }
            val given = (ledger?.read() as LedgerRead.Available).state.doses.single { it.eventId == "given" }
            val audit = requireNotNull(ledger?.calculation(given.eventId)).resultText.lines()
            assertEquals("codec=bolus-ai-next/calculation-audit-result/v4", audit.first())
            assertTrue("autosens.ratio=0.7" in audit)
            assertTrue("autosens.state=autosens.hybrid.adjusted" in audit)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertEquals(IsfSuggestionRead.Available(emptyList()), suggestions.read())
        }
    }

    @Test fun withAutosensOffBoloIsAsBefore() {
        autosensOn = false
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            calculate(scenario)
            scenario.onActivity { activity ->
                assertEquals("Calculadas: 7,6 U", text(activity, "doses:calculated_units"))
                assertNull(view(activity, "test_calc:autosens:0"))
                assertTrue(asked.isEmpty())
            }
        }
    }

    @Test fun analysisShowsTheThreePartsOnRequest() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click(scenario, "tab:/menu")
            click(scenario, "link:/settings")
            click(scenario, "settings:ANALYSIS")
            await(scenario, "Autosens card") { view(it, "autosens_check:run") != null }
            scenario.onActivity { assertNull(view(it, "autosens_check:line:0")) }
            // The profile read is asynchronous: press again until the switch is known.
            val until = SystemClock.uptimeMillis() + 8_000
            while (SystemClock.uptimeMillis() < until) {
                click(scenario, "autosens_check:run")
                var answered = false
                scenario.onActivity { answered = text(it, "autosens_check:line:0")?.startsWith("Calculado a las") == true }
                if (answered) break
                SystemClock.sleep(50)
            }
            scenario.onActivity { activity ->
                assertEquals("Calculado a las 21:30", text(activity, "autosens_check:line:0"))
                assertTrue(requireNotNull(text(activity, "autosens_check:line:1")).startsWith("Combinado: ×0,70 · "))
                assertEquals("Sensibilidad (24 h): ×1,00 · Datos insuficientes", text(activity, "autosens_check:line:2"))
                assertEquals("Dosis diaria (TDD): ×0,70", text(activity, "autosens_check:line:4"))
                assertNull(view(activity, "autosens_check:line:6"))
            }
            // Nothing was stored or applied.
            assertEquals(IsfSuggestionRead.Available(emptyList()), suggestions.read())
        }
    }
}
