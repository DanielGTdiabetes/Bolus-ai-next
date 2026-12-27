package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.bolusai.insulin.CalculationRecord
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseOrigin
import org.bolusai.meallog.MealEvent
import org.bolusai.next.doses.SqliteDoseLedger
import org.bolusai.next.meallog.SqliteMealLog
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.ui.HistoryText
import org.bolusai.next.ui.title
import org.bolusai.next.ui.HomeSummaryText
import org.bolusai.profile.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * ADR 0036 on the device: Inicio shows the IOB of the single engine and the last bolus of the local dose ledger, and
 * Historial lists that ledger. Synthetic in-memory profile and ledger only; the app's own files are never opened.
 */
@RunWith(AndroidJUnit4::class)
class ActivityDeviceTest {
    private val hour = 3_600_000L
    private val at = 1_791_793_800_000L
    private val writer = "test/synthetic"
    @Volatile private var events: List<DoseEvent> = emptyList()
    @Volatile private var meals: List<MealEvent> = emptyList()
    @Volatile private var plans: List<org.bolusai.insulin.DualPlanEvent> = emptyList()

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
        MainActivity.dualPlanFactory = { context ->
            org.bolusai.next.doses.SqliteDualPlans(context, null).also { store -> plans.forEach { store.append(it) } }
        }
        MainActivity.clock = { at }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.doseLedgerFactory = null
        MainActivity.mealLogFactory = null
        MainActivity.dualPlanFactory = null
        MainActivity.clock = { System.currentTimeMillis() }
        MainActivity.doseEventIds = { UUID.randomUUID().toString() }
        MainActivity.mealEventIds = { UUID.randomUUID().toString() }
    }

    private fun type(scenario: ActivityScenario<MainActivity>, tag: String, value: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { (requireNotNull(view(it, tag)) as android.widget.EditText).setText(value) }
    }

    private fun view(activity: MainActivity, tag: String): View? =
        activity.findViewById<View>(R.id.app_shell).findViewWithTag(tag)

    private fun text(activity: MainActivity, tag: String): String? = (view(activity, tag) as? TextView)?.text?.toString()

    /**
     * Bolo's tick and [View.isShown] answer only while MainActivity is in the foreground: a screen that went off, a lock
     * screen or another window over it pauses it. Waits for it and says so, instead of failing as a Bolo defect.
     */
    private fun awaitForeground(scenario: ActivityScenario<MainActivity>) =
        await(scenario, "MainActivity in the foreground (screen on, unlocked, nothing over it)") {
            it.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        }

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

    @Test fun inicioShowsTheEngineIobAndTheLastBolusAndHistorialListsTheLedger() {
        val record = CalculationRecord("a".repeat(64), "request", "total=2.0\nusable_for_treatment=false\n")
        // Tracking began the day before, so today's header is a whole day in any zone (ADR 0045 §6).
        events = listOf(DoseEvent.TrackingStarted("t1", at - 30 * hour, writer),
            DoseEvent.Dose("d1", at - 3 * hour, writer, "1.5", DoseOrigin.USER_NOTE, null),
            DoseEvent.Dose("d2", at - 2 * hour, writer, "2", DoseOrigin.TEST_CALCULATION, record),
            DoseEvent.Dose("d3", at - hour, writer, "4", DoseOrigin.USER_NOTE, null),
            DoseEvent.Void("v1", at - hour + 1, writer, "d3"))
        // ADR 0037: 60 g ninety minutes ago leave 37.5 g, shown as 38 g; a voided meal counts nowhere.
        meals = listOf(MealEvent.TrackingStarted("t1", at - 5 * hour, writer),
            MealEvent.Meal("m1", at - 90 * 60_000, writer, "60", "6", null, null, "Arroz", "d2"),
            MealEvent.Meal("m2", at - 30 * 60_000, writer, "25", null, null, null, null, null),
            MealEvent.Void("mv1", at - 29 * 60_000, writer, "m2"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // The profile read is asynchronous: until it ends the IOB has no value, then the engine's.
            await(scenario, "IOB from the engine") { text(it, "home:iob") == "1,375 U" }
            scenario.onActivity { activity ->
                assertEquals("2 U", text(activity, "home:last_bolus"))
                assertEquals("hace 2 h 0 min", text(activity, "home:last_bolus:detail"))
                assertEquals("38 g", text(activity, "home:cob"))
                // Every value is known: no cause is listed.
                assertNull(view(activity, "home:note:0"))
                assertTrue(requireNotNull(text(activity, "home:recent:0")).endsWith("60 g HC · fibra 6 g · Arroz"))
                assertTrue(requireNotNull(text(activity, "home:recent:1")).endsWith("2 U · calculada"))
                // Voided doses and meals are not recent activity.
                assertTrue(requireNotNull(text(activity, "home:recent:2")).endsWith("1,5 U · anotada a mano"))
            }
            click(scenario, "link:/history")
            await(scenario, "Historial") { view(it, "history:period") != null }
            scenario.onActivity { activity ->
                assertEquals("Desde el inicio del registro: 3,5 U en 2 dosis", text(activity, "history:period"))
                assertEquals("Desde el inicio del registro de comidas: 60 g HC en 1 comida · fibra 6 g · " +
                    "grasa sin dato en alguna comida · proteína sin dato en alguna comida", text(activity, "history:meals"))
                assertEquals("Hoy · 2 dosis · 3,5 U · 60 g HC", text(activity, "history:day:0"))
                assertTrue(requireNotNull(text(activity, "history:entry:m1")).endsWith("Comida · 60 g HC · fibra 6 g · Arroz"))
                assertTrue(requireNotNull(text(activity, "history:entry:m2")).endsWith("Comida · 25 g HC · ${HistoryText.VOIDED}"))
                assertTrue(requireNotNull(text(activity, "history:entry:d3")).endsWith("4 U · anotada a mano · ${HistoryText.VOIDED}"))
                assertTrue(requireNotNull(text(activity, "history:entry:d1")).endsWith("1,5 U · anotada a mano"))
                // The stored calculation is folded until asked for, and only the calculated dose has one.
                assertFalse(requireNotNull(view(activity, "history:calc:d2")).isVisible)
                assertNull(view(activity, "history:calc:d1"))
                assertNull(view(activity, "history:more"))
                // ADR 0047: Historial notes new doses and meals (folded once started) and edits and voids the rest.
                assertNotNull(view(activity, "doses:note"))
                assertNotNull(view(activity, "meals_log:note"))
                assertFalse(requireNotNull(view(activity, "doses:card:body")).isVisible)
                assertNull(view(activity, "doses:void:d1"))
            }
            // ADR 0128: «Cómo fue» only for a meal in force with its bolus, folded until asked for.
            scenario.onActivity { activity ->
                assertNull(view(activity, "history:review_toggle:m2"))
                assertFalse(requireNotNull(view(activity, "history:review:m1")).isVisible)
            }
            click(scenario, "history:review_toggle:m1")
            scenario.onActivity { activity ->
                assertTrue(requireNotNull(view(activity, "history:review:m1")).isVisible)
                assertTrue(requireNotNull(text(activity, "history:review:m1:pending")).startsWith("Todavía en marcha"))
            }
            click(scenario, "history:calc_toggle:d2")
            scenario.onActivity { activity ->
                assertTrue(requireNotNull(view(activity, "history:calc:d2")).isVisible)
                assertEquals(record.resultText, text(activity, "history:calc:d2"))
            }
        }
    }

    /**
     * ADR 0045: a dose is corrected from Historial with one «Guardar»; the IOB of Inicio follows the correction, the
     * original stays stored, a chosen period lists only its days and a meal opens as a new dish of Mis platos.
     */
    @Test fun historialCorrectsADoseChoosesAPeriodAndTurnsAMealIntoADish() {
        events = listOf(DoseEvent.TrackingStarted("t1", at - 5 * hour, writer),
            DoseEvent.Dose("d1", at - 2 * hour, writer, "2", DoseOrigin.USER_NOTE, null))
        meals = listOf(MealEvent.TrackingStarted("t1", at - 5 * hour, writer),
            MealEvent.Meal("m1", at - 90 * 60_000, writer, "60", null, "12", null, "Lentejas", null))
        MainActivity.doseEventIds = { "c1" }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await(scenario, "IOB before the correction") { text(it, "home:iob") == "1 U" }
            click(scenario, "link:/history")
            click(scenario, "history:edit:d1")
            scenario.onActivity { activity ->
                assertEquals("2", (view(activity, "history:form:units") as android.widget.EditText).text.toString())
                assertEquals("12/10/2026 08:30", (view(activity, "history:form:when") as android.widget.EditText).text.toString())
            }
            // An unreadable time stores nothing and says why.
            type(scenario, "history:form:when", "12/10/2026 7:30")
            click(scenario, "history:form:save")
            await(scenario, "time rejected") { view(it, "history:form:rejected") != null }
            scenario.onActivity { activity ->
                assertEquals(HistoryText.rejected(org.bolusai.next.ui.HistoryEditing.TIME_INVALID),
                    text(activity, "history:form:rejected"))
            }
            type(scenario, "history:form:units", "1")
            click(scenario, "history:form:insulin:novorapid")
            type(scenario, "history:form:when", "12/10/2026 07:30")
            type(scenario, "history:form:note", "olvidé anotarla")
            click(scenario, "history:form:save")
            await(scenario, "corrected dose") { view(it, "history:entry:c1") != null }
            scenario.onActivity { activity ->
                assertEquals("07:30 · 1 U · NovoRapid · anotada a mano · ${HistoryText.CORRECTED} · «olvidé anotarla»",
                    text(activity, "history:entry:c1"))
                assertNull(view(activity, "history:entry:d1"))
                assertNull(view(activity, "history:form"))
                assertEquals("Desde el inicio del registro: 1 U en 1 dosis", text(activity, "history:period"))
            }

            // A chosen period: yesterday alone has nothing, and says so without a zero for days before the log.
            click(scenario, "history:period:dates")
            type(scenario, "history:from", "11/10/2026")
            type(scenario, "history:to", "11/10/2026")
            click(scenario, "history:search")
            await(scenario, "period") { text(it, "history:period")?.startsWith("El 11/10/2026") == true }
            scenario.onActivity { activity ->
                assertEquals("El 11/10/2026: el registro de dosis empezó después (12/10 05:30)", text(activity, "history:period"))
                assertNull(view(activity, "history:entry:c1"))
                assertNotNull(view(activity, "history:empty"))
            }
            click(scenario, "history:period:week")
            click(scenario, "history:edit:m1")
            click(scenario, "history:form:dish")
            await(scenario, "dish form") { view(it, "meal:name") != null }
            scenario.onActivity { activity ->
                assertEquals("Lentejas", (view(activity, "meal:name") as android.widget.EditText).text.toString())
                assertEquals("60", (view(activity, "meal:carbs") as android.widget.EditText).text.toString())
                assertEquals("12", (view(activity, "meal:fat") as android.widget.EditText).text.toString())
                assertEquals("", (view(activity, "meal:protein") as android.widget.EditText).text.toString())
            }
            // The IOB of Inicio is the engine's from the corrected dose: 1 U of NovoRapid three hours ago, by its own
            // exponential curve with peak 75 min (ADR 0130), leaves 0.08 U; the linear one of Ajustes would leave 0.25 U.
            click(scenario, "tab:/")
            await(scenario, "IOB after the correction") { text(it, "home:iob") == "0,081 U" }
        }
    }

    @Test fun aLedgerNotStartedShowsNoValueAndHistorialLeadsToBolo() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await(scenario, "the cause of the missing IOB") {
                text(it, "home:note:0") == "IOB y Último bolo: registro de dosis sin empezar; se empieza en Historial"
            }
            scenario.onActivity { activity ->
                assertEquals(HomeSummaryText.NO_DATA, text(activity, "home:cob"))
                assertEquals("COB: registro de comidas sin empezar; se empieza en Historial", text(activity, "home:note:1"))
            }
            scenario.onActivity { activity ->
                assertEquals(HomeSummaryText.NO_DATA, text(activity, "home:iob"))
                assertEquals(HomeSummaryText.NO_DATA, text(activity, "home:last_bolus"))
                assertEquals("Registro de dosis sin empezar; se empieza en Historial", text(activity, "home:recent:empty"))
            }
            click(scenario, "link:/history")
            await(scenario, "Historial without a ledger") { text(it, "history:state") == HistoryText.NOT_STARTED }
            // ADR 0047: both logs start from Historial, open while not started; Bolo no longer shows them.
            awaitForeground(scenario)
            scenario.onActivity { activity ->
                assertTrue(requireNotNull(view(activity, "doses:start")).isShown)
                assertTrue(requireNotNull(view(activity, "meals_log:start")).isShown)
            }
            click(scenario, "tab:/bolus")
            await(scenario, "Bolo") { view(it, "test_calc:run") != null }
            scenario.onActivity { activity ->
                listOf("doses:start", "meals_log:start", "doses:units", "meals_log:carbs").forEach { assertNull(view(activity, it)) }
            }
        }
    }

    /** ADR 0038: the pending second dose of a dual plan is shown in Inicio until it is given, cancelled or six hours old. */
    @Test fun inicioShowsThePendingSecondDoseOfADualPlan() {
        events = listOf(DoseEvent.TrackingStarted("t1", at - 5 * hour, writer),
            DoseEvent.Dose("d1", at - hour, writer, "5.6", DoseOrigin.USER_NOTE, null))
        plans = listOf(org.bolusai.insulin.DualPlanEvent.Opened("p1", at - hour, writer, "d1", "5.6", "2.4", 120, "8"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await(scenario, "second dose panel") { view(it, "dual:give") != null }
            scenario.onActivity { activity ->
                assertEquals("Faltan 60 min para la segunda dosis", text(activity, "dual:timing"))
                assertEquals("Planificada: 2,4 U", text(activity, "dual:planned"))
                assertEquals("Poner 2,4 U ahora", (view(activity, "dual:give") as android.widget.Button).text.toString())
                assertNotNull(view(activity, "dual:cancel"))
                // ADR 0091: the card offers no new calculation; only the amount, «Poner» and «Cancelar».
                assertNull(view(activity, "dual:recalculate"))
                // The planned dose is not insulin given: the last bolus is still the first part.
                assertEquals("5,6 U", text(activity, "home:last_bolus"))
            }
            click(scenario, "tab:/bolus")
            await(scenario, "Bolo") { view(it, "test_calc:dual:on") != null && view(it, "test_calc:dual:off") != null }
            scenario.onActivity { activity ->
                // ADR 0056: Bolo starts with «Todo ahora» and offers a correction bolus in one touch. ADR 0089: these
                // settings declare no amounts of fat and protein, so nothing preselects the dual bolus.
                assertTrue(requireNotNull(view(activity, "test_calc:dual:off")).isSelected)
                assertFalse(requireNotNull(view(activity, "test_calc:dual:on")).isSelected)
                assertNotNull(view(activity, "test_calc:run_correction"))
            }
        }
    }

    @Test fun aPlanOlderThanSixHoursOrWithoutARecordShowsNoPanel() {
        plans = listOf(org.bolusai.insulin.DualPlanEvent.Opened("p1", at - 6 * hour - 1, writer, "d1", "5.6", "2.4", 120, "8"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await(scenario, "Inicio") { view(it, "home:iob") != null }
            scenario.onActivity { activity ->
                assertNull(view(activity, "dual:give"))
                assertNull(view(activity, "dual:unreadable"))
            }
        }
    }

    /**
     * ADR 0064: the second dose has an amount field prefilled with the planned one; the button follows what is typed.
     * Historial shows the calculated units next to a dose given with another amount.
     */
    @Test fun theSecondDoseTakesTheAmountGivenAndHistorialShowsTheCalculatedOne() {
        events = listOf(DoseEvent.TrackingStarted("t1", at - 5 * hour, writer),
            DoseEvent.Dose("d1", at - hour, writer, "5", DoseOrigin.USER_NOTE, null, calculatedUnitsText = "5.6",
                insulin = org.bolusai.insulin.RapidInsulin.NOVORAPID))
        plans = listOf(org.bolusai.insulin.DualPlanEvent.Opened("p1", at - hour, writer, "d1", "5.6", "2.4", 120, "8"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await(scenario, "second dose panel") { view(it, "dual:given_units") != null }
            scenario.onActivity { activity ->
                assertEquals("2.4", (view(activity, "dual:given_units") as android.widget.EditText).text.toString())
            }
            type(scenario, "dual:given_units", "2")
            scenario.onActivity { activity ->
                assertEquals("Poner 2 U ahora", (view(activity, "dual:give") as android.widget.Button).text.toString())
            }
            click(scenario, "link:/history")
            await(scenario, "dose in Historial") { view(it, "history:entry:d1") != null }
            scenario.onActivity { activity ->
                assertTrue(requireNotNull(text(activity, "history:entry:d1")).contains("5 U · NovoRapid · anotada a mano · calculadas 5,6 U"))
            }
        }
    }

    /**
     * ADR 0064: Bolo proposes the calculated units in «Cantidad puesta (U)»; an amount of 0 is not noted and says why,
     * and the button follows what is typed.
     */
    @Test fun boloTakesTheAmountGivenBeforeNotingTheDose() {
        events = listOf(DoseEvent.TrackingStarted("t1", at - 30 * hour, writer))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click(scenario, "tab:/bolus")
            click(scenario, "test_calc:carbs:manual")
            click(scenario, "test_calc:glucose:manual")
            type(scenario, "test_calc:carbs", "60")
            listOf("fiber", "fat", "protein").forEach { type(scenario, "test_calc:$it", "0") }
            type(scenario, "test_calc:glucose", "190")
            // ADR 0088: the ledger started 30 h ago without doses gives the IOB, 0 U; there is nothing to type.
            await(scenario, "ledger IOB") { view(it, "test_calc:iob:ledger") != null && view(it, "test_calc:iob") == null }
            click(scenario, "test_calc:run")
            await(scenario, "amount field") { view(it, "doses:given_units") != null }
            scenario.onActivity { activity ->
                assertEquals("8", (view(activity, "doses:given_units") as android.widget.EditText).text.toString())
                assertEquals("Calculadas: 8 U", text(activity, "doses:calculated_units"))
                // ADR 0108: the button that notes the dose comes right under the total, then the injection site with its
                // body map open (ADR 0077), all before the breakdown.
                val card = requireNotNull(view(activity, "test_calc:card:result"))
                val result = card.parent as android.widget.LinearLayout
                fun at(tag: String) = result.indexOfChild(requireNotNull(view(activity, tag)))
                assertNotNull(view(activity, "doses:site:picture"))
                assertEquals(at("test_calc:card:result") + 1, at("doses:calculated_units"))
                assertTrue(at("doses:register_total") < at("doses:site"))
                assertTrue(at("doses:site") < at("test_calc:details_toggle"))
            }
            // ADR 0108: the result is a screen of its own; going back, with either way, keeps what was typed.
            for (back in listOf<(MainActivity) -> Unit>({ it.onBackPressedDispatcher.onBackPressed() },
                { assertTrue(requireNotNull(view(it, "test_calc:change")).performClick()) })) {
                scenario.onActivity { activity ->
                    assertEquals(activity.getString(R.string.test_calc_result_title),
                        activity.findViewById<TextView>(R.id.screen_title).text.toString())
                    assertFalse(requireNotNull(view(activity, "test_calc:inputs")).isVisible)
                    assertFalse(requireNotNull(view(activity, "test_calc:run")).isVisible)
                    assertEquals("Hidratos: A mano · 60 g", text(activity, "test_calc:used:carbs"))
                    assertTrue(requireNotNull(text(activity, "test_calc:used:glucose")).startsWith("Glucosa: A mano · 190 mg/dL"))
                    back(activity)
                }
                scenario.onActivity { activity ->
                    assertEquals(activity.getString(org.bolusai.next.navigation.Destination.BOLUS.title),
                        activity.findViewById<TextView>(R.id.screen_title).text.toString())
                    assertNull(view(activity, "test_calc:card:result"))
                    assertNull(view(activity, "doses:register_total"))
                    assertTrue(requireNotNull(view(activity, "test_calc:inputs")).isVisible)
                    assertEquals("60", (view(activity, "test_calc:carbs") as android.widget.EditText).text.toString())
                    assertEquals("190", (view(activity, "test_calc:glucose") as android.widget.EditText).text.toString())
                }
                click(scenario, "test_calc:run")
                await(scenario, "result again") { view(it, "doses:given_units") != null }
            }
            type(scenario, "doses:given_units", "6,5")
            scenario.onActivity { activity ->
                assertEquals("Registrar 6,5 U como bolo puesto ahora",
                    (view(activity, "doses:register_total") as android.widget.Button).text.toString())
            }
            type(scenario, "doses:given_units", "0")
            click(scenario, "doses:register_total")
            await(scenario, "zero rejected") { view(it, "doses:rejected") != null }
            scenario.onActivity { activity ->
                assertEquals(org.bolusai.next.ui.DoseHistoryText.givenCause(org.bolusai.next.ui.GivenDose.ZERO),
                    text(activity, "doses:rejected"))
                // The cause sits by the amount and the button, over the body map.
                val result = requireNotNull(view(activity, "doses:rejected")).parent as android.widget.LinearLayout
                assertTrue(result.indexOfChild(requireNotNull(view(activity, "doses:rejected"))) <
                    result.indexOfChild(requireNotNull(view(activity, "doses:site"))))
            }
        }
    }

    /**
     * ADR 0108, owner report of 2026-12-17: with the notice of the meal gone, Bolo itself offers the meal read from
     * MyFitnessPal today; and calculating right after choosing it brings the total and the button that notes the dose
     * into view. Synthetic meal, profile and ledger.
     */
    @Test fun aMealReadTodayIsOfferedInBoloAndItsResultComesIntoViewAtOnce() {
        events = listOf(DoseEvent.TrackingStarted("t1", at - 30 * hour, writer))
        val day = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        fun save(repository: SqliteMealRepository, id: String, name: String) = repository.save(
            org.bolusai.meals.MealRecord(id, 0, org.bolusai.meals.MealKind.DRAFT, org.bolusai.meals.MealContent(
                org.bolusai.meals.draftField(name), org.bolusai.meals.draftField("60"), org.bolusai.meals.draftField("0"),
                org.bolusai.meals.draftField("0"), org.bolusai.meals.draftField("0"), org.bolusai.meals.DraftField.Missing,
                org.bolusai.meals.NutritionBasis.TOTAL_GRAMS)))
        MainActivity.mealRepositoryFactory = { context -> SqliteMealRepository(context, null).also {
            save(it, "mfp:$day:dinner", "MyFitnessPal · Cena · $day")
            save(it, "mfp:${day.minusDays(1)}:dinner", "MyFitnessPal · Cena · ${day.minusDays(1)}")
        } }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            awaitForeground(scenario)
            click(scenario, "tab:/bolus")
            val use = "pending_meals:use:mfp:$day:dinner"
            await(scenario, "waiting meal") { view(it, use) != null }
            scenario.onActivity { activity ->
                assertEquals("Usar Cena · 60 g de hidratos", text(activity, use))
                assertNull(view(activity, "pending_meals:use:mfp:${day.minusDays(1)}:dinner"))
            }
            click(scenario, use)
            await(scenario, "chosen meal") { view(it, "selection:name") != null && view(it, "pending_meals:card") == null }
            // At once, inside the two seconds in which Bolo shows the meal that has just been chosen.
            click(scenario, "test_calc:run")
            var seen = ""
            val until = SystemClock.uptimeMillis() + 5_000
            var shown = false
            while (!shown && SystemClock.uptimeMillis() < until) {
                scenario.onActivity { activity ->
                    val scroll = activity.findViewById<View>(R.id.screen_scroll)
                    val parent = view(activity, "test_calc:card:result")?.parent as? android.view.ViewGroup ?: return@onActivity
                    fun top(view: View) = IntArray(2).also(view::getLocationInWindow)[1] -
                        IntArray(2).also(scroll::getLocationInWindow)[1]
                    seen = "scroll=${scroll.height} " + (0 until parent.childCount).map(parent::getChildAt)
                        .joinToString { "${it.tag ?: it.javaClass.simpleName}@${top(it)}+${it.height}" }
                    val card = view(activity, "test_calc:card:result")
                    val button = view(activity, "doses:register_total")
                    shown = card != null && button != null && card.height > 0 && top(card) >= 0 &&
                        top(button) + button.height <= scroll.height
                }
                SystemClock.sleep(25)
            }
            assertTrue("The total and its button are not in view together: $seen", shown)
        }
    }

    /** ADR 0129: the insulin is chosen once in Ajustes → Cálculo; Bolo has no selector and names only the unusual one. */
    @Test fun theInsulinInUseIsChosenInAjustesAndNamedInBolo() {
        events = listOf(DoseEvent.TrackingStarted("t1", at - 30 * hour, writer))
        val store = org.bolusai.next.doses.VolatileRapidInsulin()
        MainActivity.rapidInsulinFactory = { store }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                click(scenario, "tab:/menu")
                click(scenario, "link:/settings")
                click(scenario, "settings:CALCULATION")
                await(scenario, "insulin form") { view(it, "insulin_in_use:novorapid") != null }
                click(scenario, "insulin_in_use:novorapid")
                assertEquals(org.bolusai.insulin.RapidInsulin.FIASP, store.read())
                click(scenario, "insulin_in_use:save")
                assertEquals(org.bolusai.insulin.RapidInsulin.NOVORAPID, store.read())
                await(scenario, "saved") { view(it, "insulin_in_use:saved") != null }
                click(scenario, "tab:/bolus")
                click(scenario, "test_calc:carbs:manual")
                click(scenario, "test_calc:glucose:manual")
                type(scenario, "test_calc:carbs", "60")
                listOf("fiber", "fat", "protein").forEach { type(scenario, "test_calc:$it", "0") }
                type(scenario, "test_calc:glucose", "190")
                await(scenario, "ledger IOB") { view(it, "test_calc:iob:ledger") != null }
                click(scenario, "test_calc:run")
                await(scenario, "amount field") { view(it, "doses:given_units") != null }
                scenario.onActivity { assertEquals("Calculadas: 8 U · NovoRapid", text(it, "doses:calculated_units")) }
            }
        } finally {
            MainActivity.rapidInsulinFactory = null
        }
    }
}
