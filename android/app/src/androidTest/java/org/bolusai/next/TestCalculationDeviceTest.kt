package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.bolusai.dexcomg7.ApprovedPermissionSet
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.ui.DexcomReadingModel
import org.bolusai.profile.*
import org.bolusai.engine.candidate.Warnings
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Pixel calculation smoke tests: synthetic inputs and in-memory repositories only, never the user's profile/log. */
@RunWith(AndroidJUnit4::class)
class TestCalculationDeviceTest {
    private val at = 1_791_793_800_000L
    @Volatile private var reading = LatestReadingPresentation.Reading(190, at - 120_000, 120_000, at - 117_000,
        ApprovedPermissionSet("synthetic-policy", "c".repeat(64)), "ab12cd34", "SYNTHETIC_TREND")

    @Before fun isolate() {
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { context ->
            SqliteClinicalProfileRepository(context, null).also { repository ->
                val content = ProfileContent(ProfileCatalog.CURRENT_SCHEMA, Setting.Declared(GlucoseUnit.MG_DL),
                    Setting.Declared(ProfileTimeZone("Europe/Madrid")), listOf(
                        ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, ProfileValue.Entered(CanonicalDecimal("10"))),
                        ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, ProfileValue.Entered(CanonicalDecimal("40"))),
                        ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, ProfileValue.Entered(CanonicalDecimal("110")))))
                    .withLimit(ProfileLimit.ROUND_STEP, ProfileValue.Entered(CanonicalDecimal("0.1")))
                    .withLimit(ProfileLimit.MAX_BOLUS, ProfileValue.Entered(CanonicalDecimal("15")))
                    .withLimit(ProfileLimit.MAX_CORRECTION, ProfileValue.Entered(CanonicalDecimal("5")))
                    // ADR 0033: the IOB ceiling and the bolus interval declared as 0, switched off.
                    .withLimit(ProfileLimit.MAX_IOB, ProfileValue.Entered(CanonicalDecimal("0")))
                    .withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, ProfileValue.Entered(CanonicalDecimal("0")))
                assertTrue(repository.save(ProfileWrite(0, content, ProfileOrigin.MANUAL, null), at - 1_000,
                    "test/synthetic") is ProfileSave.Saved)
                val profiles = ClinicalProfiles(repository, ProfileClock { at }, "test/synthetic", TimeZoneRules { true })
                val state = profiles.readState() as ProfileGateState.Evaluated
                assertTrue(profiles.record(profiles.confirmRequest(state, OperationId(UUID.randomUUID().toString())))
                    is ConfirmationOutcome.Recorded)
            }
        }
        MainActivity.dexcomPresentationReader = { reading }
        MainActivity.clock = { at }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.dexcomPresentationReader = null
        MainActivity.clock = { System.currentTimeMillis() }
    }

    private fun view(activity: MainActivity, tag: String): View? =
        activity.findViewById<View>(R.id.app_shell).findViewWithTag(tag)

    private fun await(scenario: ActivityScenario<MainActivity>, what: String, check: (MainActivity) -> Boolean) {
        val until = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < until) {
            var done = false
            scenario.onActivity { done = check(it) }
            if (done) return
            SystemClock.sleep(25)
        }
        fail("Missing synthetic calculation UI state: $what")
    }

    /**
     * Bolo's tick and [View.isShown] answer only while MainActivity is in the foreground: a screen that went off, a lock
     * screen or another window over it pauses it. Waits for it and says so, instead of failing as a Bolo defect.
     */
    private fun awaitForeground(scenario: ActivityScenario<MainActivity>) =
        await(scenario, "MainActivity in the foreground (screen on, unlocked, nothing over it)") {
            it.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { assertTrue(requireNotNull(view(it, tag)).performClick()) }
    }

    private fun enter(scenario: ActivityScenario<MainActivity>, tag: String, text: String) {
        scenario.onActivity { (requireNotNull(view(it, "test_calc:$tag")) as EditText).setText(text) }
    }

    private fun openAndFill(scenario: ActivityScenario<MainActivity>) {
        click(scenario, "tab:/bolus")
        await(scenario, "confirmed synthetic profile") {
            val model = ViewModelProvider(it)[org.bolusai.next.ui.ClinicalProfileModel::class.java]
            model.gate is ProfileGateState.Evaluated
        }
        // ADR 0039: with a current Dexcom reading Bolo starts from it; these tests type the glucose by hand.
        click(scenario, "test_calc:glucose:manual")
        await(scenario, "manual glucose field") { view(it, "test_calc:glucose") != null }
        enter(scenario, "carbs", "60")
        // ADR 0029: a manual meal declares its fibre, fat and protein; blank would be unknown and block the meal.
        listOf("fiber", "fat", "protein").forEach { enter(scenario, it, "0") }
        enter(scenario, "glucose", "190")
    }

    @Test fun manualCalculationKeepsUnknownIobBlockedAndDiscardsResultOnEdit() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openAndFill(scenario)
            click(scenario, "test_calc:run")
            scenario.onActivity {
                assertEquals(it.getString(R.string.test_calc_total_blocked), (view(it, "test_calc:total") as TextView).text.toString())
            }
            enter(scenario, "iob", "0") // Explicit synthetic zero, never an absent-value fallback.
            click(scenario, "test_calc:run")
            scenario.onActivity {
                assertEquals(it.getString(R.string.test_calc_total, "8"), (view(it, "test_calc:total") as TextView).text.toString())
                // Owner decision 2026-11-28: the result no longer repeats the pending-policy notices.
                assertNull(view(it, "test_calc:banner"))
                assertNull(view(it, "test_calc:warning:${Warnings.TEST_ONLY}"))
                // ADR 0047: the engine identity and input fingerprint are in Diagnóstico, not in Bolo.
                assertNull(view(it, "test_calc:fingerprint"))
                assertNull(view(it, "test_calc:identity"))
                // ADR 0048: the Warsaw strategy is chosen only in Ajustes → Cálculo, never in Bolo.
                assertNull(view(it, "test_calc:warsaw:auto"))
                assertNull(view(it, "test_calc:warsaw:normal"))
            }
            enter(scenario, "carbs", "61")
            scenario.onActivity {
                assertNull(view(it, "test_calc:total"))
                assertNotNull(view(it, "test_calc:invalidated"))
            }
        }
    }

    /**
     * ADR 0088: without a ledger IOB the card says why and offers the fallback field. A typed glucose outside
     * 40–400 mg/dL is asked about before the result is shown, and a total above 12 U before its dose can be noted; each
     * question has «Sí, es correcto» and «Corregir».
     */
    @Test fun implausibleValuesAreAskedAboutAndTheIobIsTypedOnlyAsAFallback() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openAndFill(scenario)
            scenario.onActivity {
                assertNotNull(view(it, "test_calc:iob:unavailable"))
                assertNull(view(it, "test_calc:iob:manual"))
                assertNull(view(it, "test_calc:iob:history"))
            }
            enter(scenario, "iob", "0")
            enter(scenario, "glucose", "35")
            click(scenario, "test_calc:run")
            await(scenario, "glucose question") { view(it, "test_calc:question:glucose") != null }
            scenario.onActivity {
                assertNull(view(it, "test_calc:total"))
                assertEquals(org.bolusai.next.ui.EntryCheckText.question(
                    org.bolusai.next.application.EntryChecks.Question.Glucose("35", at)),
                    (view(it, "test_calc:question:glucose:text") as TextView).text.toString())
            }
            // «Corregir»: no result, the glucose stays typed to be corrected.
            click(scenario, "test_calc:question:glucose:fix")
            await(scenario, "glucose question gone") { view(it, "test_calc:question:glucose") == null }
            scenario.onActivity {
                assertNull(view(it, "test_calc:total"))
                assertEquals("35", (view(it, "test_calc:glucose") as EditText).text.toString())
            }
            // «Sí, es correcto»: the result of before, with the confirmation said under it.
            click(scenario, "test_calc:run")
            click(scenario, "test_calc:question:glucose:yes")
            await(scenario, "result after the answer") { view(it, "test_calc:total") != null }
            scenario.onActivity { assertNotNull(view(it, "test_calc:declared:0")) }

            // 125 g and 190 mg/dL: 12,5 + 2 = 14,5 U, above 12 U.
            enter(scenario, "glucose", "190")
            enter(scenario, "carbs", "125")
            click(scenario, "test_calc:run")
            await(scenario, "dose question") { view(it, "test_calc:question:dose") != null }
            scenario.onActivity {
                assertEquals(it.getString(R.string.test_calc_total, "14,5"), (view(it, "test_calc:total") as TextView).text.toString())
                assertNull(view(it, "doses:register_total"))
            }
            click(scenario, "test_calc:question:dose:yes")
            await(scenario, "dose question answered") { view(it, "test_calc:question:dose") == null }
            scenario.onActivity { assertNotNull(view(it, "test_calc:declared:0")) }
            click(scenario, "test_calc:run")
            await(scenario, "asked again for a new result") { view(it, "test_calc:question:dose") != null }
            click(scenario, "test_calc:question:dose:fix")
            await(scenario, "result dropped") { view(it, "test_calc:total") == null }
        }
    }

    /**
     * ADR 0066: «Hora de la comida». «Ahora» names the ratio segment in use; «Otra hora» without an hour blocks, and
     * with one the result says which hour chose the segments.
     */
    @Test fun aDeclaredMealHourBlocksWhileBlankAndIsNamedWithTheResult() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openAndFill(scenario)
            enter(scenario, "iob", "0")
            scenario.onActivity {
                assertEquals(org.bolusai.next.ui.BolusLayout.ratioSegmentLine(0 to 1440),
                    (view(it, "test_calc:meal_time:segment") as TextView).text.toString())
                assertNull(view(it, "test_calc:meal_time"))
            }
            click(scenario, "test_calc:meal_time:other")
            await(scenario, "hour field") { view(it, "test_calc:meal_time") != null }
            click(scenario, "test_calc:run")
            scenario.onActivity {
                assertEquals(it.getString(R.string.test_calc_total_blocked), (view(it, "test_calc:total") as TextView).text.toString())
                assertNull(view(it, "test_calc:meal_time:used"))
            }
            enter(scenario, "meal_time", "9:00")
            click(scenario, "test_calc:run")
            scenario.onActivity {
                assertEquals(it.getString(R.string.test_calc_total, "8"), (view(it, "test_calc:total") as TextView).text.toString())
                assertEquals(org.bolusai.next.ui.BolusLayout.declaredTimeLine(540),
                    (view(it, "test_calc:meal_time:used") as TextView).text.toString())
            }
            click(scenario, "test_calc:meal_time:now")
            scenario.onActivity { assertNull(view(it, "test_calc:total")) }
        }
    }

    /**
     * ADR 0079: Inicio shows the mode on and opens Bolo; alcohol mode withholds the positive correction next to the
     * result; switching sick mode on in Bolo stores it and shows the ketone field. Synthetic in-memory store only.
     */
    @Test fun theModesAreSwitchedInBoloShownInInicioAndChangeTheCorrection() {
        val store = org.bolusai.next.application.InMemoryTemporaryModeStore(
            org.bolusai.next.application.TemporaryModeState(null, at - 3_600_000L))
        val previous = MainActivity.temporaryModeStoreFactory
        MainActivity.temporaryModeStoreFactory = { store }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                click(scenario, "tab:/")
                click(scenario, "home:alcohol_mode")
                // ADR 0103: alcohol mode is on, so its one button turns it off.
                await(scenario, "Bolo opened from Inicio") { view(it, "test_calc:alcohol:off") != null }
                openAndFill(scenario)
                enter(scenario, "iob", "0")
                click(scenario, "test_calc:run")
                scenario.onActivity {
                    // 60 g / 10 = 6 U of meal; the 2 U of correction ((190 - 110) / 40) are withheld.
                    assertEquals(it.getString(R.string.test_calc_total, "6"), (view(it, "test_calc:total") as TextView).text.toString())
                    assertTrue((view(it, "test_calc:modes:0") as TextView).text.toString().endsWith(": 2 U"))
                    assertNull(view(it, "test_calc:ketones"))
                }
                click(scenario, "test_calc:sick:on")
                await(scenario, "ketone test choice") { view(it, "test_calc:ketones:none") != null }
                click(scenario, "test_calc:ketones:blood")
                await(scenario, "blood ketone field") { view(it, "test_calc:ketones") != null }
                assertEquals(org.bolusai.next.application.TemporaryModeRead.Available(
                    org.bolusai.next.application.TemporaryModeState(at, at - 3_600_000L)), store.read())
                click(scenario, "test_calc:sick:off")
                await(scenario, "ketone test gone") { view(it, "test_calc:ketones:none") == null }
            }
        } finally {
            MainActivity.temporaryModeStoreFactory = previous
        }
    }

    /**
     * ADR 0080: «Mi perfil» switches the same stored modes that Bolo calculates with. Synthetic in-memory store only.
     */
    @Test fun miPerfilSwitchesTheModesThatBoloUses() {
        val store = org.bolusai.next.application.InMemoryTemporaryModeStore()
        val previous = MainActivity.temporaryModeStoreFactory
        MainActivity.temporaryModeStoreFactory = { store }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                click(scenario, "tab:/menu")
                click(scenario, "link:/profile")
                click(scenario, "profile_modes:sick:on")
                await(scenario, "sick mode stored") { view(it, "profile_modes:sick:since") != null }
                assertEquals(org.bolusai.next.application.TemporaryModeRead.Available(
                    org.bolusai.next.application.TemporaryModeState(at, null)), store.read())
                scenario.onActivity { assertNull(view(it, "profile_modes:alcohol:until")) }
                click(scenario, "tab:/bolus")
                await(scenario, "Bolo shows it on") { view(it, "test_calc:ketones:none") != null }
                click(scenario, "tab:/menu")
                click(scenario, "link:/profile")
                click(scenario, "profile_modes:sick:off")
                await(scenario, "sick mode off") { view(it, "profile_modes:sick:since") == null }
                assertEquals(org.bolusai.next.application.TemporaryModeRead.Available(
                    org.bolusai.next.application.TemporaryModeState(null, null)), store.read())
            }
        } finally {
            MainActivity.temporaryModeStoreFactory = previous
        }
    }

    /**
     * ADR 0087: next to a result stopped for low glucose, the guide (level 2 below 54) and the rapid fall check in its
     * three states, each worked out again by Bolo's tick; the dose is the same in every state. Synthetic readings only.
     */
    @Test fun theSafetyWarningsSitNextToTheResultAndFollowTheTick() {
        fun chart(drop: Int) = org.bolusai.dexcomg7.GlucoseChartPresentation.Series(at - 3_600_000L, at,
            (0..6).map { org.bolusai.dexcomg7.GlucoseChartPoint(at - (30 - it * 5) * 60_000L, 200 - drop * it / 6) },
            emptyList(), 0)
        var readings: org.bolusai.dexcomg7.GlucoseChartPresentation = chart(72)
        MainActivity.bolusSafetyReader = { _, _ -> readings }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openAndFill(scenario)
                enter(scenario, "glucose", "50")
                enter(scenario, "iob", "0")
                click(scenario, "test_calc:run")
                fun text(activity: MainActivity, tag: String) = (requireNotNull(view(activity, tag)) as TextView).text.toString()
                scenario.onActivity {
                    assertEquals(it.getString(R.string.test_calc_total, "0"), text(it, "test_calc:total"))
                    assertEquals(org.bolusai.next.ui.BolusSafetyText.hypoGuide(org.bolusai.engine.safety.HypoGuide.LEVEL_2),
                        listOf(text(it, "test_calc:safety:hypo_guide:0"), text(it, "test_calc:safety:hypo_guide:1")))
                    // ADR 0113: the guide offers to note the carbohydrates taken.
                    assertEquals("He tomado hidratos", text(it, "test_calc:safety:rescue"))
                    assertEquals("Glucosa bajando rápido: 2,4 mg/dL por minuto", text(it, "test_calc:safety:rapid_fall"))
                    // The method is in the folded details, not under the result.
                    assertEquals(View.GONE, requireNotNull(view(it, "test_calc:details")).visibility)
                }
                readings = chart(0)
                awaitForeground(scenario)
                scenario.onActivity {
                    // A field with the keyboard would make the tick wait (ADR 0084); none is being typed in here.
                    it.currentFocus?.clearFocus()
                    assertEquals(org.bolusai.next.ui.BolusRefresh.Tick.REPAINTED, it.tickBolus())
                    assertEquals("Sin bajada rápida de la glucosa", text(it, "test_calc:safety:rapid_fall"))
                    assertEquals(it.getString(R.string.test_calc_total, "0"), text(it, "test_calc:total"))
                }
                readings = org.bolusai.dexcomg7.GlucoseChartPresentation.Unavailable(
                    org.bolusai.dexcomg7.NoReadingCause.LOG_UNREADABLE, null)
                awaitForeground(scenario)
                scenario.onActivity {
                    it.currentFocus?.clearFocus()
                    assertEquals(org.bolusai.next.ui.BolusRefresh.Tick.REPAINTED, it.tickBolus())
                    assertTrue(text(it, "test_calc:safety:rapid_fall").startsWith("Bajada rápida sin comprobar: "))
                    assertEquals(it.getString(R.string.test_calc_total, "0"), text(it, "test_calc:total"))
                }
            }
        } finally {
            MainActivity.bolusSafetyReader = null
        }
    }

    /**
     * ADR 0088 with 0087: a typed 35 mg/dL is asked about before its dose is shown, but its low glucose guide and the
     * rapid fall check are under the question at once, and stay next to the result once it is confirmed.
     */
    @Test fun aLowGlucoseBeingAskedAboutKeepsItsSafetyWarnings() {
        val readings = org.bolusai.dexcomg7.GlucoseChartPresentation.Series(at - 3_600_000L, at,
            (0..6).map { org.bolusai.dexcomg7.GlucoseChartPoint(at - (30 - it * 5) * 60_000L, 200 - 72 * it / 6) },
            emptyList(), 0)
        MainActivity.bolusSafetyReader = { _, _ -> readings }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openAndFill(scenario)
                enter(scenario, "glucose", "35")
                enter(scenario, "iob", "0")
                click(scenario, "test_calc:run")
                await(scenario, "glucose question") { view(it, "test_calc:question:glucose") != null }
                fun text(activity: MainActivity, tag: String) = (requireNotNull(view(activity, tag)) as TextView).text.toString()
                val guide = org.bolusai.next.ui.BolusSafetyText.hypoGuide(org.bolusai.engine.safety.HypoGuide.LEVEL_2)
                awaitForeground(scenario)
                scenario.onActivity {
                    assertNull(view(it, "test_calc:total"))
                    assertEquals(guide, listOf(text(it, "test_calc:safety:hypo_guide:0"), text(it, "test_calc:safety:hypo_guide:1")))
                    assertEquals("Glucosa bajando rápido: 2,4 mg/dL por minuto", text(it, "test_calc:safety:rapid_fall"))
                    // Bolo's tick paints the same question with its warnings, never closes it.
                    it.currentFocus?.clearFocus()
                    assertEquals(org.bolusai.next.ui.BolusRefresh.Tick.REPAINTED, it.tickBolus())
                    assertNotNull(view(it, "test_calc:question:glucose"))
                    assertEquals(guide[0], text(it, "test_calc:safety:hypo_guide:0"))
                }
                click(scenario, "test_calc:question:glucose:yes")
                await(scenario, "result after the answer") { view(it, "test_calc:total") != null }
                scenario.onActivity {
                    assertNull(view(it, "test_calc:question:glucose"))
                    assertEquals(it.getString(R.string.test_calc_total, "0"), text(it, "test_calc:total"))
                    assertEquals(guide, listOf(text(it, "test_calc:safety:hypo_guide:0"), text(it, "test_calc:safety:hypo_guide:1")))
                    assertEquals("Glucosa bajando rápido: 2,4 mg/dL por minuto", text(it, "test_calc:safety:rapid_fall"))
                }
            }
        } finally {
            MainActivity.bolusSafetyReader = null
        }
    }

    /**
     * Owner decision 2026-12-05: a dose whose reading changed is not left on screen nor merely discarded; Bolo
     * calculates again with the current reading and says so.
     */
    @Test fun aChangedSyntheticDexcomReadingRecalculatesTheDisplayedDose() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openAndFill(scenario)
            enter(scenario, "iob", "0")
            await(scenario, "synthetic Dexcom reading") {
                ViewModelProvider(it)[DexcomReadingModel::class.java].state is LatestReadingPresentation.Reading
            }
            click(scenario, "test_calc:glucose:dexcom")
            click(scenario, "test_calc:run")
            scenario.onActivity {
                assertEquals(it.getString(R.string.test_calc_total, "8"), (view(it, "test_calc:total") as TextView).text.toString())
            }
            reading = reading.copy(valueMgDl = 191, measuredAtEpochMs = at - 60_000, ageMs = 60_000, receivedAtEpochMs = at - 57_000)
            scenario.onActivity { ViewModelProvider(it)[DexcomReadingModel::class.java].load() }
            await(scenario, "recalculated") { view(it, "test_calc:recalculated") != null }
            scenario.onActivity {
                assertNull(view(it, "test_calc:invalidated"))
                val model = ViewModelProvider(it)[org.bolusai.next.ui.TestCalculationModel::class.java]
                assertEquals("191", (model.request?.glucose as? org.bolusai.engine.candidate.Input.Provided)?.value?.value?.text)
                assertNotNull(view(it, "test_calc:total"))
            }
        }
    }
}
