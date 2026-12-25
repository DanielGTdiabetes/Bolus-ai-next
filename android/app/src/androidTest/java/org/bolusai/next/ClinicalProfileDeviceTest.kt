package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.AndroidTimeZoneRules
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.ui.ClinicalProfileModel
import org.bolusai.next.ui.ClinicalProfileScreen
import org.bolusai.profile.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Clinical profile capture and segment editing UI (ADR 0012, 0013 and 0034). Settings → Cálculo is a plain form that opens
 * on the stored settings; «Guardar» saves them and puts complete settings in use. Synthetic isolated databases; the app's
 * own files are never opened.
 */
@RunWith(AndroidJUnit4::class)
class ClinicalProfileDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val name = "synthetic-profile-ui-${UUID.randomUUID()}.db"
    private val mgdl: Setting<GlucoseUnit> = Setting.Declared(GlucoseUnit.MG_DL)
    private val mmol: Setting<GlucoseUnit> = Setting.Declared(GlucoseUnit.MMOL_L)
    private val madrid: Setting<ProfileTimeZone> = Setting.Declared(ProfileTimeZone("Europe/Madrid"))

    @Before fun isolate() {
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { SqliteClinicalProfileRepository(it, name) }
        MainActivity.profileClock = ProfileClock { 1_790_000_000_000 }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.profileClock = null
        context.deleteDatabase(name)
    }

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))
    private fun content(unit: Setting<GlucoseUnit> = mgdl, ratio: ProfileValue = entered("10"),
                        sensitivity: ProfileValue = entered("40"), target: ProfileValue = entered("110")) =
        ProfileContent(1, unit, madrid, listOf(
            ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, ratio),
            ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, sensitivity),
            ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, target)))

    private fun seed(vararg writes: ProfileWrite): List<ProfileVersion> = SqliteClinicalProfileRepository(context, name).use { repo ->
        writes.map { (repo.save(it, 1_780_000_000_000, "test/seed") as ProfileSave.Saved).version }
    }

    private fun stored(): List<ProfileVersion> = SqliteClinicalProfileRepository(context, name).use {
        (it.readVersions() as ProfileRead.Loaded).versions.sortedBy { v -> v.version }
    }

    private fun events(): List<ConfirmationEvent> = SqliteClinicalProfileRepository(context, name).use {
        (it.readRecord() as ProfileRecordRead.Loaded).record.events
    }

    /** A confirmation recorded outside the screen, as another writer would. */
    private fun externalConfirm(): ConfirmationEvent = SqliteClinicalProfileRepository(context, name).use { repo ->
        val profiles = ClinicalProfiles(repo, ProfileClock { 1_780_000_000_000 }, "test/seed", AndroidTimeZoneRules)
        val state = profiles.readState() as ProfileGateState.Evaluated
        (profiles.record(profiles.confirmRequest(state, OperationId(UUID.randomUUID().toString()))) as ConfirmationOutcome.Recorded).event
    }

    private fun launch(): ActivityScenario<MainActivity> =
        ActivityScenario.launch(MainActivity::class.java).also { scenario ->
            scenario.onActivity { activity ->
                activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (android.os.Build.VERSION.SDK_INT >= 27) {
                    activity.setShowWhenLocked(true)
                    activity.setTurnScreenOn(true)
                }
            }
        }

    private fun viewOrNull(activity: MainActivity, tag: String): View? =
        activity.findViewById<View>(R.id.screen_content).findViewWithTag(tag)
    private fun view(activity: MainActivity, tag: String): View = requireNotNull(viewOrNull(activity, tag)) { tag }
    private fun text(activity: MainActivity, tag: String) = (view(activity, tag) as TextView).text.toString()
    private fun type(activity: MainActivity, tag: String, value: String) = (view(activity, tag) as EditText).setText(value)
    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) = scenario.onActivity { view(it, tag).performClick() }

    private fun awaitView(scenario: ActivityScenario<MainActivity>, tag: String, expected: String? = null) {
        val limit = SystemClock.uptimeMillis() + 5_000
        var actual: String? = null
        while (SystemClock.uptimeMillis() < limit) {
            var found = false
            scenario.onActivity { activity ->
                val view = viewOrNull(activity, tag)
                actual = (view as? TextView)?.text?.toString()
                found = view != null && (expected == null || actual == expected)
            }
            if (found) return
            SystemClock.sleep(25)
        }
        fail("Missing synthetic UI state: $tag, expected '$expected', got '$actual'")
    }

    private fun openProfile(scenario: ActivityScenario<MainActivity>) {
        scenario.onActivity { it.findViewById<View>(R.id.bottom_navigation).findViewWithTag<View>("tab:/menu").performClick() }
        click(scenario, "link:/settings")
        click(scenario, "settings:CALCULATION")
        awaitView(scenario, "profile:title")
    }

    private fun s(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun gate(scenario: ActivityScenario<MainActivity>, state: Int, vararg args: Any) =
        awaitView(scenario, "profile:gate", s(state, *args))

    /**
     * Answers the discard dialog through the accessibility tree of the active window (no extra test library). Waits until
     * the dialog's question is on screen, so the click can only reach the dialog's own button.
     */
    private fun answerDiscardDialog(button: Int) {
        val question = s(R.string.profile_discard_question)
        val label = s(button)
        val limit = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < limit) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            if (root != null && root.findAccessibilityNodeInfosByText(question).isNotEmpty()) {
                // The platform dialog may show its button labels in capitals ("SEGUIR EDITANDO").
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
        fail("Discard dialog with '$label' not shown")
    }

    @Test fun createFirstVersionKeepsZeroDistinctFromAbsentAndSurvivesRecreation() {
        launch().use { scenario ->
            openProfile(scenario)
            // Nothing stored: the empty form opens by itself.
            gate(scenario, R.string.profile_form_empty)
            scenario.onActivity {
                assertNull(viewOrNull(it, "profile:block"))
                assertFalse(isShown(it, "profile:discard"))
                // Nothing is configured and nothing can be saved yet.
                assertEquals("", text(it, "profile:value:carb_ratio@0-1440"))
                assertFalse(view(it, "profile:save").isEnabled)
                assertTrue((view(it, "profile:unit:none") as RadioButton).isChecked)
                assertFalse(view(it, "profile:value:glucose_target@0-1440").isEnabled)
                type(it, "profile:value:carb_ratio@0-1440", "0")
                assertEquals(s(R.string.profile_preview_value, "0 g/U"), text(it, "profile:preview:carb_ratio@0-1440"))
                view(it, "profile:unit:mg_dl").performClick()
            }
            awaitView(scenario, "profile:value:glucose_target@0-1440")
            scenario.onActivity {
                assertTrue(view(it, "profile:value:glucose_target@0-1440").isEnabled)
                assertEquals("0", text(it, "profile:value:carb_ratio@0-1440"))
                type(it, "profile:value:glucose_target@0-1440", "1.000")
                assertEquals(s(R.string.profile_preview_error, ProfileFailure.AMBIGUOUS_DECIMAL.code),
                    text(it, "profile:preview:glucose_target@0-1440"))
                assertFalse(view(it, "profile:save").isEnabled)
                type(it, "profile:value:glucose_target@0-1440", "110,50")
                assertEquals(s(R.string.profile_preview_value, "110.5 mg/dL"), text(it, "profile:preview:glucose_target@0-1440"))
                assertEquals(s(R.string.profile_preview_missing), text(it, "profile:preview:insulin_sensitivity@0-1440"))
                type(it, "profile:time_zone", "Europe/Madrid")
                assertTrue(view(it, "profile:save").isEnabled)
            }
            // Unsaved editor survives recreation with the same text and previews.
            scenario.recreate()
            awaitView(scenario, "profile:value:glucose_target@0-1440")
            scenario.onActivity {
                assertEquals("110,50", text(it, "profile:value:glucose_target@0-1440"))
                assertEquals("0", text(it, "profile:value:carb_ratio@0-1440"))
                assertTrue((view(it, "profile:unit:mg_dl") as RadioButton).isChecked)
            }
            assertEquals(emptyList<ProfileVersion>(), stored())
            click(scenario, "profile:save")
            // Saved, but the sensitivity is missing: never put in use.
            gate(scenario, R.string.profile_form_incomplete)
            scenario.onActivity {
                // The form reopens on what was stored, in canonical form.
                assertEquals("0", text(it, "profile:value:carb_ratio@0-1440"))
                assertEquals("", text(it, "profile:value:insulin_sensitivity@0-1440"))
                assertEquals("110.5", text(it, "profile:value:glucose_target@0-1440"))
            }
            scenario.recreate()
            gate(scenario, R.string.profile_form_incomplete)
            awaitView(scenario, "profile:value:glucose_target@0-1440", "110.5")
        }
        assertTrue(events().isEmpty())
        val v1 = stored().single()
        assertEquals(ProfileValue.Entered(CanonicalDecimal("0")), v1.content.schedule(ProfileParameter.CARB_RATIO).segments.single().value)
        assertEquals(ProfileValue.NotConfigured, v1.content.schedule(ProfileParameter.INSULIN_SENSITIVITY).segments.single().value)
        assertEquals(1_790_000_000_000, v1.createdAtEpochMs)
        assertTrue(v1.writer.startsWith("android/"))
    }

    /**
     * Owner report of 2026-12-06: the clock face would not take 16:00 for a time slot. Every time picker of Next is a
     * wheel of hours 00–23 and minutes, set once in the theme; an afternoon hour is the hour it shows.
     */
    @Test fun theTimePickerIsAWheelOfTwentyFourHours() {
        launch().use { scenario ->
            scenario.onActivity { activity ->
                val dialog = android.app.TimePickerDialog(activity, null, 16, 0, true)
                dialog.show()
                val pickers = ArrayList<android.widget.NumberPicker>()
                fun collect(view: View) {
                    if (view is android.widget.NumberPicker && view.isShown) pickers += view
                    if (view is android.view.ViewGroup) (0 until view.childCount).forEach { collect(view.getChildAt(it)) }
                }
                collect(dialog.window!!.decorView)
                val hours = pickers.firstOrNull { it.maxValue == 23 }
                assertNotNull("a wheel of hours 0–23, not a clock face", hours)
                assertEquals(0, hours!!.minValue)
                assertEquals(16, hours.value)
                assertTrue(pickers.any { it.maxValue == 59 })
                dialog.dismiss()
            }
        }
    }

    @Test fun limitsAreTypedOnceSavedInANewVersionAndOlderVersionsStayUnknown() {
        seed(ProfileWrite(0, content(), ProfileOrigin.MANUAL, null))
        launch().use { scenario ->
            openProfile(scenario)
            gate(scenario, R.string.profile_form_not_in_use)
            scenario.onActivity {
                assertNotNull(viewOrNull(it, "profile:limits:not_in_schema"))
                // The Autosens switch (ADR 0072) and the box of the rounding by the arrow (ADR 0090) are checkboxes whose
                // text is their label: both start unchecked.
                val switches = setOf(ProfileLimit.AUTOSENS_ENABLED, ProfileLimit.TREND_ROUNDING_ENABLED) +
                    ProfileLimit.entries.filter { limit -> view(it, "profile:limit:${limit.code}") is android.widget.CheckBox }
                ProfileLimit.entries.filter { limit -> limit !in switches }
                    .forEach { limit -> assertEquals("", text(it, "profile:limit:${limit.code}")) }
                switches.forEach { limit ->
                    assertFalse((view(it, "profile:limit:${limit.code}") as android.widget.CheckBox).isChecked)
                }
                assertEquals(s(R.string.profile_preview_unknown), text(it, "profile:preview:limit:round_step"))
                // Untouched values do not repeat themselves.
                assertFalse(isShown(it, "profile:preview:limit:round_step"))
                // Complete stored settings not in use: «Guardar» would put them in use.
                assertTrue(view(it, "profile:save").isEnabled)
                type(it, "profile:limit:round_step", "0,5")
                assertEquals(s(R.string.profile_preview_value, "0.5 U"), text(it, "profile:preview:limit:round_step"))
                assertTrue(isShown(it, "profile:preview:limit:round_step"))
                // The other limits of the new schema start not configured, never copied or suggested.
                assertEquals(s(R.string.profile_preview_missing), text(it, "profile:preview:limit:max_bolus"))
                type(it, "profile:limit:max_bolus", "1.234,5")
                assertEquals(s(R.string.profile_preview_error, ProfileFailure.AMBIGUOUS_DECIMAL.code),
                    text(it, "profile:preview:limit:max_bolus"))
                assertFalse(view(it, "profile:save").isEnabled)
                type(it, "profile:limit:max_bolus", "8")
            }
            scenario.recreate()
            awaitView(scenario, "profile:limit:max_bolus")
            scenario.onActivity {
                assertEquals("0,5", text(it, "profile:limit:round_step"))
                assertEquals("8", text(it, "profile:limit:max_bolus"))
                assertTrue(view(it, "profile:save").isEnabled)
            }
            click(scenario, "profile:save")
            gate(scenario, R.string.profile_form_in_use)
            // The form reopens on the stored limits: nothing has to be typed for the next version.
            scenario.onActivity {
                assertEquals("0.5", text(it, "profile:limit:round_step"))
                assertEquals("8", text(it, "profile:limit:max_bolus"))
                assertEquals("", text(it, "profile:limit:max_correction"))
                assertNull(viewOrNull(it, "profile:limits:not_in_schema"))
            }
        }
        // ADR 0034: only the saved settings are kept; the earlier copy went with the save.
        val v2 = stored().single()
        assertEquals(2L, v2.version)
        assertEquals(2, v2.content.schemaVersion)
        assertEquals(ProfileValue.Entered(CanonicalDecimal("0.5")), v2.content.limit(ProfileLimit.ROUND_STEP))
        assertEquals(ProfileValue.Entered(CanonicalDecimal("8")), v2.content.limit(ProfileLimit.MAX_BOLUS))
        assertEquals(ProfileValue.NotConfigured, v2.content.limit(ProfileLimit.MAX_CORRECTION))
    }

    @Test fun insulinActionIsDeclaredOnceWithoutDefaultsAndOlderVersionsStayUnknown() {
        // ADR 0027: a schema 2 version has no insulin action; it stays unknown until the user declares it.
        val limited = content().withLimit(ProfileLimit.ROUND_STEP, ProfileValue.Entered(CanonicalDecimal("0.5")))
        seed(ProfileWrite(0, limited, ProfileOrigin.MANUAL, null))
        launch().use { scenario ->
            openProfile(scenario)
            gate(scenario, R.string.profile_form_not_in_use)
            scenario.onActivity {
                assertNotNull(viewOrNull(it, "profile:action:explanation"))
                assertNotNull(viewOrNull(it, "profile:action:not_in_schema"))
                assertTrue((view(it, "profile:curve:none") as android.widget.RadioButton).isChecked)
                assertEquals(s(R.string.profile_action_preview_unknown), text(it, "profile:preview:limit:insulin_dia"))
                type(it, "profile:limit:insulin_dia", "4,5")
                assertEquals(s(R.string.profile_preview_value, "4.5 h"), text(it, "profile:preview:limit:insulin_dia"))
                // The peak of the new schema starts not configured; a fraction is rejected, never rounded.
                assertEquals(s(R.string.profile_preview_missing), text(it, "profile:preview:limit:insulin_peak"))
                type(it, "profile:limit:insulin_peak", "75,5")
                assertEquals(s(R.string.profile_preview_error, ProfileFailure.NOT_WHOLE_NUMBER.code),
                    text(it, "profile:preview:limit:insulin_peak"))
                assertFalse(view(it, "profile:save").isEnabled)
                type(it, "profile:limit:insulin_peak", "75")
                view(it, "profile:curve:walsh").performClick()
            }
            scenario.recreate()
            awaitView(scenario, "profile:limit:insulin_peak")
            scenario.onActivity {
                assertEquals("4,5", text(it, "profile:limit:insulin_dia"))
                assertEquals("75", text(it, "profile:limit:insulin_peak"))
                assertTrue((view(it, "profile:curve:walsh") as android.widget.RadioButton).isChecked)
                assertTrue(view(it, "profile:save").isEnabled)
            }
            click(scenario, "profile:save")
            gate(scenario, R.string.profile_form_in_use)
            scenario.onActivity {
                assertTrue((view(it, "profile:curve:walsh") as android.widget.RadioButton).isChecked)
                assertEquals("4.5", text(it, "profile:limit:insulin_dia"))
                assertNull(viewOrNull(it, "profile:action:not_in_schema"))
            }
        }
        // ADR 0034: only the saved settings are kept; the earlier copy went with the save.
        val v2 = stored().single()
        assertEquals(2L, v2.version)
        assertEquals(3, v2.content.schemaVersion)
        assertEquals(Setting.Declared(InsulinCurveCode.WALSH), v2.content.insulinCurve)
        assertEquals(ProfileValue.Entered(CanonicalDecimal("4.5")), v2.content.limit(ProfileLimit.INSULIN_DIA))
        assertEquals(ProfileValue.Entered(CanonicalDecimal("75")), v2.content.limit(ProfileLimit.INSULIN_PEAK))
        // Earlier values are carried, nothing else is filled in.
        assertEquals(ProfileValue.Entered(CanonicalDecimal("0.5")), v2.content.limit(ProfileLimit.ROUND_STEP))
        assertEquals(ProfileValue.NotConfigured, v2.content.limit(ProfileLimit.MAX_BOLUS))
    }

    @Test fun warsawStrategyIsChosenInAjustesWithoutDefaultAndOlderVersionsStayUnknown() {
        // ADR 0048: a version saved before content schema 7 has no strategy; nothing is preselected.
        val limited = content().withLimit(ProfileLimit.ROUND_STEP, ProfileValue.Entered(CanonicalDecimal("0.5")))
        seed(ProfileWrite(0, limited, ProfileOrigin.MANUAL, null))
        launch().use { scenario ->
            openProfile(scenario)
            gate(scenario, R.string.profile_form_not_in_use)
            scenario.onActivity {
                assertNotNull(viewOrNull(it, "profile:warsaw_strategy:not_in_schema"))
                assertTrue((view(it, "profile:warsaw_strategy:none") as android.widget.RadioButton).isChecked)
                assertFalse((view(it, "profile:warsaw_strategy:auto") as android.widget.RadioButton).isChecked)
                assertFalse((view(it, "profile:warsaw_strategy:normal") as android.widget.RadioButton).isChecked)
                view(it, "profile:warsaw_strategy:normal").performClick()
            }
            scenario.recreate()
            awaitView(scenario, "profile:warsaw_strategy:normal")
            scenario.onActivity {
                assertTrue((view(it, "profile:warsaw_strategy:normal") as android.widget.RadioButton).isChecked)
                assertTrue(view(it, "profile:save").isEnabled)
            }
            click(scenario, "profile:save")
            gate(scenario, R.string.profile_form_in_use)
            scenario.onActivity {
                assertTrue((view(it, "profile:warsaw_strategy:normal") as android.widget.RadioButton).isChecked)
                assertNull(viewOrNull(it, "profile:warsaw_strategy:not_in_schema"))
            }
        }
        val v2 = stored().single()
        assertEquals(7, v2.content.schemaVersion)
        assertEquals(Setting.Declared(WarsawStrategyCode.NORMAL), v2.content.warsawStrategy)
        // Earlier values are carried, nothing else is filled in.
        assertEquals(ProfileValue.Entered(CanonicalDecimal("0.5")), v2.content.limit(ProfileLimit.ROUND_STEP))
        assertEquals(Setting.NotConfigured, v2.content.insulinCurve)
        assertEquals(ProfileValue.NotConfigured, v2.content.limit(ProfileLimit.WARSAW_TRIGGER))
    }

    /**
     * ADR 0089: the box of the automatic dual bolus proposes 15 g and 20 g (owner decision of 2026-12-06) only as typed
     * text; nothing is stored until «Guardar», and the amounts can be raised first.
     */
    @Test fun dualAutoProposesItsAmountsOnlyAsTextAndStoresThemWithGuardar() {
        val limited = content().withLimit(ProfileLimit.ROUND_STEP, ProfileValue.Entered(CanonicalDecimal("0.5")))
        seed(ProfileWrite(0, limited, ProfileOrigin.MANUAL, null))
        launch().use { scenario ->
            openProfile(scenario)
            gate(scenario, R.string.profile_form_not_in_use)
            scenario.onActivity {
                assertFalse((view(it, "profile:dual_auto") as android.widget.CheckBox).isChecked)
                assertEquals("", text(it, "profile:limit:dual_auto_fat"))
                assertEquals("", text(it, "profile:limit:dual_auto_protein"))
                view(it, "profile:dual_auto").performClick()
            }
            awaitView(scenario, "profile:limit:dual_auto_fat", "15")
            awaitView(scenario, "profile:limit:dual_auto_protein", "20")
            // Proposed, not stored.
            assertEquals(listOf(1L), stored().map { it.version })
            assertNull(stored().single().content.limit(ProfileLimit.DUAL_AUTO_FAT))
            scenario.onActivity {
                assertTrue((view(it, "profile:dual_auto") as android.widget.CheckBox).isChecked)
                type(it, "profile:limit:dual_auto_fat", "30")
            }
            click(scenario, "profile:save")
            gate(scenario, R.string.profile_form_in_use)
        }
        val v2 = stored().single()
        assertEquals(10, v2.content.schemaVersion)
        assertEquals(ProfileValue.Entered(CanonicalDecimal("30")), v2.content.limit(ProfileLimit.DUAL_AUTO_FAT))
        assertEquals(ProfileValue.Entered(CanonicalDecimal("20")), v2.content.limit(ProfileLimit.DUAL_AUTO_PROTEIN))
        // Nothing else is filled in.
        assertEquals(ProfileValue.NotConfigured, v2.content.limit(ProfileLimit.DUAL_DEFAULT))
        assertEquals(ProfileValue.Entered(CanonicalDecimal("0.5")), v2.content.limit(ProfileLimit.ROUND_STEP))
    }

    /**
     * ADR 0090: the box «Redondeo según la flecha» proposes 0,5 U of maximum change only as typed text; nothing is stored
     * until «Guardar», and the maximum can be changed first.
     */
    @Test fun trendRoundingProposesItsMaximumOnlyAsTextAndStoresItWithGuardar() {
        val limited = content().withLimit(ProfileLimit.ROUND_STEP, ProfileValue.Entered(CanonicalDecimal("0.5")))
        seed(ProfileWrite(0, limited, ProfileOrigin.MANUAL, null))
        val box = "profile:limit:${ProfileLimit.TREND_ROUNDING_ENABLED.code}"
        val max = "profile:limit:${ProfileLimit.TREND_ROUNDING_MAX_CHANGE.code}"
        launch().use { scenario ->
            openProfile(scenario)
            gate(scenario, R.string.profile_form_not_in_use)
            scenario.onActivity {
                assertFalse((view(it, box) as android.widget.CheckBox).isChecked)
                assertEquals("", text(it, max))
                view(it, box).performClick()
            }
            awaitView(scenario, max, "0.5")
            // Proposed, not stored.
            assertEquals(listOf(1L), stored().map { it.version })
            assertNull(stored().single().content.limit(ProfileLimit.TREND_ROUNDING_MAX_CHANGE))
            scenario.onActivity {
                assertTrue((view(it, box) as android.widget.CheckBox).isChecked)
                type(it, max, "1")
            }
            click(scenario, "profile:save")
            gate(scenario, R.string.profile_form_in_use)
        }
        val v2 = stored().single()
        assertEquals(11, v2.content.schemaVersion)
        assertEquals(ProfileValue.Entered(CanonicalDecimal("1")), v2.content.limit(ProfileLimit.TREND_ROUNDING_ENABLED))
        assertEquals(ProfileValue.Entered(CanonicalDecimal("1")), v2.content.limit(ProfileLimit.TREND_ROUNDING_MAX_CHANGE))
        // Nothing else is filled in.
        assertEquals(ProfileValue.NotConfigured, v2.content.limit(ProfileLimit.DUAL_AUTO_FAT))
        assertEquals(ProfileValue.Entered(CanonicalDecimal("0.5")), v2.content.limit(ProfileLimit.ROUND_STEP))
    }

    @Test fun unitChangeIsSavedAloneAndOlderValuesKeepTheirOriginalUnit() {
        val (v1) = seed(ProfileWrite(0, content(), ProfileOrigin.MANUAL, null))
        launch().use { scenario ->
            openProfile(scenario)
            awaitView(scenario, "profile:unit:mmol_l")
            click(scenario, "profile:unit:mmol_l")
            awaitView(scenario, "profile:unit_lock", s(R.string.profile_unit_lock, 1, 1))
            scenario.onActivity {
                // Values typed under mg/dL are gone and cannot be typed again in this version.
                assertEquals("", text(it, "profile:value:glucose_target@0-1440"))
                assertEquals("", text(it, "profile:value:insulin_sensitivity@0-1440"))
                assertFalse(view(it, "profile:value:glucose_target@0-1440").isEnabled)
                assertEquals("10", text(it, "profile:value:carb_ratio@0-1440"))
            }
            // Switching back does not restore the numbers.
            click(scenario, "profile:unit:mg_dl")
            awaitView(scenario, "profile:value:glucose_target@0-1440")
            scenario.onActivity {
                assertNull(viewOrNull(it, "profile:unit_lock"))
                assertEquals("", text(it, "profile:value:glucose_target@0-1440"))
                view(it, "profile:unit:mmol_l").performClick()
            }
            awaitView(scenario, "profile:unit_lock")
            scenario.recreate()
            awaitView(scenario, "profile:unit_lock")
            scenario.onActivity { assertTrue(view(it, "profile:save").isEnabled) }
            click(scenario, "profile:save")
            // The new unit has no values yet: saved, not in use.
            gate(scenario, R.string.profile_form_incomplete)
            scenario.onActivity {
                assertTrue((view(it, "profile:unit:mmol_l") as RadioButton).isChecked)
                assertNull(viewOrNull(it, "profile:unit_lock"))
                assertTrue(view(it, "profile:value:glucose_target@0-1440").isEnabled)
                type(it, "profile:value:glucose_target@0-1440", "6,1")
                assertEquals(s(R.string.profile_preview_value, "6.1 mmol/L"), text(it, "profile:preview:glucose_target@0-1440"))
            }
            click(scenario, "profile:save")
            gate(scenario, R.string.profile_form_incomplete)
            awaitView(scenario, "profile:value:glucose_target@0-1440", "6.1")
        }
        // ADR 0034: only the last save is kept. It holds the values typed in its own unit; none was converted.
        val latest = stored().single()
        assertEquals(3L, latest.version)
        assertNotEquals(v1.contentSha256, latest.contentSha256)
        assertEquals(mmol, latest.content.glucoseUnit)
        assertEquals(entered("6.1"), latest.content.schedule(ProfileParameter.GLUCOSE_TARGET).segments.single().value)
        assertEquals(ProfileValue.NotConfigured,
            latest.content.schedule(ProfileParameter.INSULIN_SENSITIVITY).segments.single().value)
        assertTrue(events().isEmpty())
    }

    @Test fun concurrentWriteIsAVisibleConflictAndNothingIsOverwritten() {
        seed(ProfileWrite(0, content(), ProfileOrigin.MANUAL, null))
        lateinit var external: ProfileVersion
        launch().use { scenario ->
            openProfile(scenario)
            awaitView(scenario, "profile:value:carb_ratio@0-1440")
            scenario.onActivity { type(it, "profile:value:carb_ratio@0-1440", "12") }
            external = seed(ProfileWrite(1, content(ratio = entered("15")), ProfileOrigin.MANUAL, null)).single()
            click(scenario, "profile:save")
            gate(scenario, R.string.profile_status_conflict, ProfileFailure.CONFLICT.code)
            scenario.onActivity { assertEquals("12", text(it, "profile:value:carb_ratio@0-1440")) }
        }
        assertEquals(listOf(external), stored())
        // Nothing was put in use: neither the refused values nor the other writer's version.
        assertTrue(events().isEmpty())
    }

    /** ADR 0034: one «Guardar» saves the typed value and puts exactly that stored version in use. */
    @Test fun typedValueIsSavedAndPutInUseByOneGuardar() {
        seed(ProfileWrite(0, content(), ProfileOrigin.MANUAL, null))
        launch().use { scenario ->
            openProfile(scenario)
            gate(scenario, R.string.profile_form_not_in_use)
            scenario.onActivity {
                assertFalse(isShown(it, "profile:discard"))
                assertFalse(isShown(it, "profile:discard:bottom"))
                assertNull(viewOrNull(it, "profile:confirmation:notice"))
                type(it, "profile:value:carb_ratio@0-1440", "12")
                assertEquals(s(R.string.profile_form_dirty), text(it, "profile:gate"))
                assertTrue(isShown(it, "profile:discard"))
                assertTrue(view(it, "profile:save").isEnabled)
                assertTrue(view(it, "profile:save:bottom").isEnabled)
            }
            assertTrue(events().isEmpty())
            click(scenario, "profile:save")
            gate(scenario, R.string.profile_form_in_use)
            scenario.onActivity {
                assertEquals(s(R.string.profile_form_saved_in_use), text(it, "profile:confirmation:notice"))
                assertEquals("12", text(it, "profile:value:carb_ratio@0-1440"))
                // In use and unchanged: nothing left to save or discard.
                assertFalse(view(it, "profile:save").isEnabled)
                assertFalse(isShown(it, "profile:discard"))
                // No gaps are listed for settings in use.
                assertNull(viewOrNull(it, "profile:gate:gaps:0"))
            }
            // Recreation shows the stored state again and never records a second confirmation.
            scenario.recreate()
            gate(scenario, R.string.profile_form_in_use)
        }
        // ADR 0034: the saved settings replace the earlier copy, which is not kept.
        val v2 = stored().single()
        assertEquals(2L, v2.version)
        assertEquals(entered("12"), v2.content.schedule(ProfileParameter.CARB_RATIO).segments.single().value)
        val confirmation = events().single()
        assertEquals(ConfirmationEventKind.CONFIRM, confirmation.kind)
        assertEquals(2L, confirmation.profileVersion)
        assertEquals(v2.contentSha256, confirmation.contentSha256)
        SqliteClinicalProfileRepository(context, name).use {
            val state = ClinicalProfiles(it, ProfileClock { 0 }, "test/check", AndroidTimeZoneRules).readState()
            assertEquals(confirmation, (state as ProfileGateState.Evaluated).activeConfirmation)
        }
    }

    /** Incomplete settings are saved as typed but never put in use; every gap is listed (fail closed). */
    @Test fun incompleteSettingsAreSavedButNotPutInUse() {
        seed(ProfileWrite(0, content(), ProfileOrigin.MANUAL, null))
        launch().use { scenario ->
            openProfile(scenario)
            gate(scenario, R.string.profile_form_not_in_use)
            scenario.onActivity {
                type(it, "profile:value:insulin_sensitivity@0-1440", "")
                assertEquals(s(R.string.profile_preview_missing), text(it, "profile:preview:insulin_sensitivity@0-1440"))
                assertTrue(isShown(it, "profile:preview:insulin_sensitivity@0-1440"))
            }
            click(scenario, "profile:save")
            gate(scenario, R.string.profile_form_incomplete)
            scenario.onActivity {
                assertEquals("• " + s(R.string.profile_gap_value, s(R.string.profile_param_insulin_sensitivity),
                    s(R.string.profile_segment_range, "00:00", "24:00")), text(it, "profile:gate:gaps:0"))
                assertTrue(view(it, "profile:gate:gaps:0").isShown)
                assertNull(viewOrNull(it, "profile:gate:gaps:1"))
                assertNull(viewOrNull(it, "profile:confirmation:notice"))
                // Nothing to save and nothing that can be put in use; a forced click records nothing.
                assertFalse(view(it, "profile:save").isEnabled)
                view(it, "profile:save").performClick()
                assertEquals(s(R.string.profile_form_incomplete), text(it, "profile:gate"))
                // Typing hides the gaps of the stored settings until the form is saved or discarded.
                type(it, "profile:value:insulin_sensitivity@0-1440", "4")
                assertFalse(view(it, "profile:gate:gaps:0").isShown)
                type(it, "profile:value:insulin_sensitivity@0-1440", "")
                assertTrue(view(it, "profile:gate:gaps:0").isShown)
            }
        }
        val saved = stored().single()
        assertEquals(2L, saved.version)
        assertEquals(ProfileValue.NotConfigured, saved.content.schedule(ProfileParameter.INSULIN_SENSITIVITY).segments.single().value)
        assertTrue(events().isEmpty())
    }

    /** «Descartar cambios» asks first; keeping edits changes nothing, discarding reopens the stored values and state. */
    @Test fun discardThroughTheDialogRestoresStoredValuesAndState() {
        seed(ProfileWrite(0, content(), ProfileOrigin.MANUAL, null))
        externalConfirm()
        launch().use { scenario ->
            openProfile(scenario)
            gate(scenario, R.string.profile_form_in_use)
            scenario.onActivity {
                type(it, "profile:value:carb_ratio@0-1440", "14")
                type(it, "profile:value:glucose_target@0-1440", "1.000")
                assertEquals(s(R.string.profile_form_dirty), text(it, "profile:gate"))
                assertTrue(isShown(it, "profile:discard:bottom"))
            }
            click(scenario, "profile:discard")
            answerDiscardDialog(R.string.draft_keep)
            scenario.onActivity {
                assertEquals("14", text(it, "profile:value:carb_ratio@0-1440"))
                assertEquals("1.000", text(it, "profile:value:glucose_target@0-1440"))
                assertEquals(s(R.string.profile_form_dirty), text(it, "profile:gate"))
            }
            click(scenario, "profile:discard:bottom")
            answerDiscardDialog(R.string.draft_discard)
            gate(scenario, R.string.profile_form_in_use)
            scenario.onActivity {
                assertEquals("10", text(it, "profile:value:carb_ratio@0-1440"))
                assertEquals("110", text(it, "profile:value:glucose_target@0-1440"))
                assertFalse(isShown(it, "profile:preview:glucose_target@0-1440"))
                assertFalse(isShown(it, "profile:discard"))
                assertFalse(view(it, "profile:save").isEnabled)
            }
        }
        assertEquals(1, stored().size)
        assertEquals(1, events().size)
    }

    @Test fun recreatedFormCannotSaveOrPutInUseWhenTheStoredHistoryFailsToRead() {
        seed(ProfileWrite(0, content(), ProfileOrigin.MANUAL, null), ProfileWrite(1, content(ratio = entered("12")), ProfileOrigin.MANUAL, null))
        lateinit var snapshot: android.os.Bundle
        val first = SqliteClinicalProfileRepository(context, name)
        lateinit var model: ClinicalProfileModel
        instrumentation.runOnMainSync {
            model = ClinicalProfileModel(ClinicalProfiles(first, ProfileClock { 0 }, "test/restore", AndroidTimeZoneRules), first, null)
            model.ensureLoaded()
        }
        awaitHistory(model)
        instrumentation.runOnMainSync {
            // The form opens on the stored settings without any edit action.
            assertNotNull(model.editor)
            model.setInput(ClinicalProfileModel.valueKey(ProfileParameter.CARB_RATIO, SegmentRef(0, 1440)), "13")
            assertTrue(model.canSave)
            snapshot = model.snapshot()
            model.dispose()
        }
        // Damage the stored version (the only one kept, ADR 0034), then recreate the editor from saved state as after
        // process death. The trigger is recreated with its exact frozen text so the schema stays valid and the row
        // validation is what fails.
        android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null,
            android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("DROP TRIGGER profile_segments_immutable_update")
            db.execSQL("UPDATE profile_segments SET value = '9' WHERE version = 2 AND parameter = 'carb_ratio'")
            db.execSQL(org.bolusai.next.profile.ClinicalProfileSchema.SCHEMA_V6.single {
                it.startsWith("CREATE TRIGGER profile_segments_immutable_update ")
            })
        }
        val second = SqliteClinicalProfileRepository(context, name)
        lateinit var restored: ClinicalProfileModel
        instrumentation.runOnMainSync {
            restored = ClinicalProfileModel(ClinicalProfiles(second, ProfileClock { 0 }, "test/restore", AndroidTimeZoneRules),
                second, snapshot)
            assertNotNull(restored.editor)
            // Nothing is proven yet: no save while the read is pending.
            assertFalse(restored.canSave)
            assertFalse(restored.canUseStored)
            restored.ensureLoaded()
        }
        val limit = SystemClock.uptimeMillis() + 5_000
        var state: ProfileHistory? = null
        while (state == null && SystemClock.uptimeMillis() < limit) {
            instrumentation.runOnMainSync { state = restored.history }
            if (state == null) SystemClock.sleep(20)
        }
        try {
            assertEquals(ProfileHistory.Failed(ProfileFailure.INVALID_RECORD), state)
            instrumentation.runOnMainSync {
                assertFalse(restored.canSave)
                assertFalse(restored.canUseStored)
                restored.save()
                restored.saveAndUse()
                assertFalse(restored.busy)
            }
            // Even bypassing the model, storage refuses to append to the damaged history.
            val editor = restored.editor!!
            assertEquals(ProfileSave.Failed(ProfileFailure.INVALID_RECORD),
                ClinicalProfiles(second, ProfileClock { 0 }, "test/restore", AndroidTimeZoneRules).save(editor))
        } finally { instrumentation.runOnMainSync { restored.dispose() } }
        assertEquals(1L, storedVersionCount(name))
    }

    private fun storedVersionCount(file: String): Long =
        android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath(file).path, null,
            android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use {
            android.database.DatabaseUtils.longForQuery(it, "SELECT count(*) FROM profile_versions", null)
        }

    // ADR 0013: segment editor.

    private fun seg(start: Int, end: Int, value: ProfileValue = ProfileValue.NotConfigured) = TimeSegment(start, end, value)
    private fun key(parameter: ProfileParameter, start: Int, end: Int) = "${parameter.code}@$start-$end"
    private fun ProfileContent.with(parameter: ProfileParameter, vararg segments: TimeSegment) =
        copy(schedules = schedules.map { if (it.parameter == parameter) ParameterSchedule(parameter, segments.toList()) else it })
    private val ratio = ProfileParameter.CARB_RATIO
    private val isf = ProfileParameter.INSULIN_SENSITIVITY
    private val target = ProfileParameter.GLUCOSE_TARGET

    private fun isShown(activity: MainActivity, tag: String) = viewOrNull(activity, tag)?.visibility == View.VISIBLE

    /** The form opens on the stored settings by itself (ADR 0034). */
    private fun editLatest(scenario: ActivityScenario<MainActivity>) {
        openProfile(scenario)
        awaitView(scenario, "profile:save")
    }

    private fun panelAction(scenario: ActivityScenario<MainActivity>, opener: String, time: String?) {
        click(scenario, opener)
        awaitView(scenario, "profile:panel:apply")
        if (time != null) scenario.onActivity { type(it, "profile:panel:time", time) }
        scenario.onActivity { assertTrue(opener, view(it, "profile:panel:apply").isEnabled) }
        click(scenario, "profile:panel:apply")
        scenario.onActivity { assertNull(viewOrNull(it, "profile:panel:apply")) }
    }

    @Test fun addMoveRemoveAndValuesAreExplicitEditsSavedExactly() {
        seed(ProfileWrite(0, content(), ProfileOrigin.MANUAL, null))
        launch().use { scenario ->
            editLatest(scenario)
            scenario.onActivity {
                assertFalse(isShown(it, "profile:modified:${key(ratio, 0, 1440)}"))
                assertNull(viewOrNull(it, "profile:move_start:${key(ratio, 0, 1440)}"))
                // A single segment cannot be removed: the day must stay covered.
                assertNull(viewOrNull(it, "profile:remove:${key(ratio, 0, 1440)}"))
            }
            // Add: 24:00 is not a time and 00:00 is already a start; nothing is applied until "Añadir la franja".
            click(scenario, "profile:add:${ratio.code}")
            awaitView(scenario, "profile:panel:time")
            scenario.onActivity {
                type(it, "profile:panel:time", "24:00")
                assertEquals(s(R.string.profile_preview_error, ProfileFailure.INVALID_TIME.code), text(it, "profile:panel:result"))
                assertFalse(view(it, "profile:panel:apply").isEnabled)
                type(it, "profile:panel:time", "00:00")
                assertEquals(s(R.string.profile_preview_error, ProfileFailure.SPLIT_OUT_OF_RANGE.code), text(it, "profile:panel:result"))
                assertFalse(view(it, "profile:save").isEnabled)
                type(it, "profile:panel:time", "6:00")
                assertTrue(text(it, "profile:panel:result").contains(s(R.string.profile_segment, "00:00", "06:00", "10 g/U")))
                // Double tap on apply: the second click finds no open panel and changes nothing.
                val apply = view(it, "profile:panel:apply")
                apply.performClick(); apply.performClick()
            }
            awaitView(scenario, "profile:segment:${key(ratio, 360, 1440)}", s(R.string.profile_segment_row, "06:00", "24:00"))
            scenario.onActivity {
                assertNull(viewOrNull(it, "profile:segment:${key(ratio, 360, 1080)}"))
                assertEquals("10", text(it, "profile:value:${key(ratio, 0, 360)}"))
                assertEquals("10", text(it, "profile:value:${key(ratio, 360, 1440)}"))
                assertTrue(isShown(it, "profile:modified:${key(ratio, 0, 360)}"))
                assertTrue(isShown(it, "profile:modified:${key(ratio, 360, 1440)}"))
                // Equal neighbours stay two segments: nothing is joined automatically. Either can be removed.
                assertNotNull(viewOrNull(it, "profile:remove:${key(ratio, 0, 360)}"))
                assertNotNull(viewOrNull(it, "profile:remove:${key(ratio, 360, 1440)}"))
                assertNull(viewOrNull(it, "profile:move_start:${key(ratio, 0, 360)}"))
            }
            // Moving the start of a segment moves the end of the one before it; values stay.
            panelAction(scenario, "profile:move_start:${key(ratio, 360, 1440)}", "07:00")
            awaitView(scenario, "profile:segment:${key(ratio, 420, 1440)}", s(R.string.profile_segment_row, "07:00", "24:00"))
            scenario.onActivity {
                type(it, "profile:value:${key(ratio, 420, 1440)}", "12")
            }
            // Removing a segment shows what is discarded and what the neighbour becomes before anything changes.
            click(scenario, "profile:remove:${key(ratio, 420, 1440)}")
            awaitView(scenario, "profile:panel:apply")
            scenario.onActivity {
                assertNull(viewOrNull(it, "profile:panel:time"))
                assertEquals(s(R.string.profile_panel_remove, "07:00–24:00", "12 g/U", "00:00–07:00", "00:00–24:00", "10 g/U"),
                    text(it, "profile:panel:text"))
                assertTrue(text(it, "profile:panel:result").contains(s(R.string.profile_segment, "00:00", "24:00", "10 g/U")))
                assertFalse(view(it, "profile:save").isEnabled)
            }
            click(scenario, "profile:panel:cancel")
            scenario.onActivity { assertNotNull(viewOrNull(it, "profile:segment:${key(ratio, 420, 1440)}")) }
            panelAction(scenario, "profile:remove:${key(ratio, 420, 1440)}", null)
            awaitView(scenario, "profile:segment:${key(ratio, 0, 1440)}", s(R.string.profile_segment_row, "00:00", "24:00"))
            scenario.onActivity {
                // Back to the starting interval and value: not modified, nothing to discard.
                assertFalse(isShown(it, "profile:modified:${key(ratio, 0, 1440)}"))
                assertFalse(isShown(it, "profile:discard"))
                assertEquals(s(R.string.profile_form_not_in_use), text(it, "profile:gate"))
            }
            panelAction(scenario, "profile:add:${ratio.code}", "12:07")
            awaitView(scenario, "profile:value:${key(ratio, 727, 1440)}")
            scenario.onActivity {
                type(it, "profile:value:${key(ratio, 0, 727)}", "")
                type(it, "profile:value:${key(ratio, 727, 1440)}", "0")
                assertEquals(s(R.string.profile_preview_value, "0 g/U"), text(it, "profile:preview:${key(ratio, 727, 1440)}"))
                assertEquals(s(R.string.profile_preview_missing), text(it, "profile:preview:${key(ratio, 0, 727)}"))
            }
            click(scenario, "profile:save")
            // A segment without value: saved, never put in use.
            gate(scenario, R.string.profile_form_incomplete)
            scenario.onActivity {
                assertEquals("", text(it, "profile:value:${key(ratio, 0, 727)}"))
                assertEquals("0", text(it, "profile:value:${key(ratio, 727, 1440)}"))
                assertEquals("• " + s(R.string.profile_gap_value, s(R.string.profile_param_carb_ratio),
                    s(R.string.profile_segment_range, "00:00", "12:07")), text(it, "profile:gate:gaps:0"))
            }
        }
        assertTrue(events().isEmpty())
        assertEquals(listOf(seg(0, 727), seg(727, 1440, entered("0"))), stored().last().content.schedule(ratio).segments)
        assertEquals(content().schedule(isf), stored().last().content.schedule(isf))
    }

    /** PR #30 review: a value made invalid after a panel opened blocks Apply; a stale parsed value is never used. */
    @Test fun invalidValueTypedWhileAPanelIsOpenBlocksApplying() {
        seed(ProfileWrite(0, content(), ProfileOrigin.MANUAL, null))
        launch().use { scenario ->
            editLatest(scenario)
            panelAction(scenario, "profile:add:${ratio.code}", "06:00")
            awaitView(scenario, "profile:value:${key(ratio, 360, 1440)}")
            click(scenario, "profile:move_start:${key(ratio, 360, 1440)}")
            awaitView(scenario, "profile:panel:time")
            scenario.onActivity {
                type(it, "profile:panel:time", "07:00")
                assertTrue(view(it, "profile:panel:apply").isEnabled)
                type(it, "profile:value:${key(ratio, 360, 1440)}", "1.000")
                assertFalse(view(it, "profile:panel:apply").isEnabled)
                assertEquals(s(R.string.profile_preview_error, ProfileFailure.AMBIGUOUS_DECIMAL.code), text(it, "profile:panel:result"))
                // Even a forced click applies nothing.
                view(it, "profile:panel:apply").performClick()
            }
            awaitView(scenario, "profile:edit_failure", s(R.string.profile_edit_failed, ProfileFailure.AMBIGUOUS_DECIMAL.code))
            scenario.onActivity {
                assertNotNull(viewOrNull(it, "profile:segment:${key(ratio, 360, 1440)}"))
                assertNull(viewOrNull(it, "profile:segment:${key(ratio, 420, 1440)}"))
                assertEquals("1.000", text(it, "profile:value:${key(ratio, 360, 1440)}"))
                assertFalse(view(it, "profile:save").isEnabled)
                type(it, "profile:value:${key(ratio, 360, 1440)}", "12")
                assertTrue(view(it, "profile:panel:apply").isEnabled)
            }
            click(scenario, "profile:panel:apply")
            awaitView(scenario, "profile:value:${key(ratio, 420, 1440)}", "12")
            click(scenario, "profile:save")
            gate(scenario, R.string.profile_form_in_use)
        }
        assertEquals(listOf(seg(0, 420, entered("10")), seg(420, 1440, entered("12"))), stored().last().content.schedule(ratio).segments)
    }

    @Test fun adjacentEqualSegmentsAreKeptAndAStructureOnlyChangeIsANewVersion() {
        seed(ProfileWrite(0, content(), ProfileOrigin.MANUAL, null))
        launch().use { scenario ->
            editLatest(scenario)
            panelAction(scenario, "profile:add:${ratio.code}", "06:00")
            awaitView(scenario, "profile:save")
            scenario.onActivity { assertTrue(view(it, "profile:save").isEnabled) }
            click(scenario, "profile:save")
            gate(scenario, R.string.profile_form_in_use)
            scenario.recreate()
            gate(scenario, R.string.profile_form_in_use)
            scenario.onActivity {
                assertEquals("10", text(it, "profile:value:${key(ratio, 0, 360)}"))
                assertEquals("10", text(it, "profile:value:${key(ratio, 360, 1440)}"))
            }
        }
        val saved = stored().single()
        assertEquals(2L, saved.version)
        assertEquals(listOf(seg(0, 360, entered("10")), seg(360, 1440, entered("10"))), saved.content.schedule(ratio).segments)
        assertNotEquals(ProfileCodec.sha256(content()), saved.contentSha256)
    }

    @Test fun unitChangeKeepsEveryBoundaryClearsValuesAndMergesNothing() {
        val first = content()
            .with(isf, seg(0, 360, entered("40")), seg(360, 720, entered("45")), seg(720, 1440, entered("50")))
        val (v1) = seed(ProfileWrite(0, first, ProfileOrigin.MANUAL, null))
        launch().use { scenario ->
            editLatest(scenario)
            click(scenario, "profile:unit:mmol_l")
            awaitView(scenario, "profile:unit_lock", s(R.string.profile_unit_lock, 3, 1))
            scenario.onActivity { activity ->
                listOf(0 to 360, 360 to 720, 720 to 1440).forEach { (start, end) ->
                    assertEquals("", text(activity, "profile:value:${key(isf, start, end)}"))
                    assertFalse(view(activity, "profile:value:${key(isf, start, end)}").isEnabled)
                    assertNull(viewOrNull(activity, "profile:add:${isf.code}"))
                    assertNull(viewOrNull(activity, "profile:remove:${key(isf, start, end)}"))
                    assertNull(viewOrNull(activity, "profile:move_start:${key(isf, start, end)}"))
                    assertTrue(isShown(activity, "profile:modified:${key(isf, start, end)}"))
                }
                // The carb ratio keeps its structure actions.
                assertNotNull(viewOrNull(activity, "profile:add:${ratio.code}"))
            }
            scenario.recreate()
            awaitView(scenario, "profile:unit_lock", s(R.string.profile_unit_lock, 3, 1))
            click(scenario, "profile:save")
            gate(scenario, R.string.profile_form_incomplete)
            scenario.onActivity {
                assertNull(viewOrNull(it, "profile:unit_lock"))
                // Same boundaries, all "Sin configurar": equal neighbours were not joined.
                assertNotNull(viewOrNull(it, "profile:remove:${key(isf, 0, 360)}"))
                assertNotNull(viewOrNull(it, "profile:remove:${key(isf, 360, 720)}"))
                assertNotNull(viewOrNull(it, "profile:segment:${key(isf, 720, 1440)}"))
            }
        }
        val saved = stored().single()
        assertEquals(v1.version + 1, saved.version)
        assertEquals(mmol, saved.content.glucoseUnit)
        assertEquals(listOf(seg(0, 360), seg(360, 720), seg(720, 1440)), saved.content.schedule(isf).segments)
        assertEquals(listOf(seg(0, 1440)), saved.content.schedule(target).segments)
        assertEquals(first.schedule(ratio), saved.content.schedule(ratio))
    }

    @Test fun recreationKeepsSegmentsPendingTextAndOpenPanel() {
        seed(ProfileWrite(0, content(), ProfileOrigin.MANUAL, null))
        launch().use { scenario ->
            editLatest(scenario)
            panelAction(scenario, "profile:add:${ratio.code}", "06:00")
            awaitView(scenario, "profile:value:${key(ratio, 0, 360)}")
            scenario.onActivity { type(it, "profile:value:${key(ratio, 0, 360)}", "0") }
            click(scenario, "profile:add:${ratio.code}")
            awaitView(scenario, "profile:panel:time")
            scenario.onActivity { type(it, "profile:panel:time", "9:3") }
            scenario.recreate()
            awaitView(scenario, "profile:panel:time", "9:3")
            scenario.onActivity {
                assertEquals(s(R.string.profile_preview_error, ProfileFailure.INVALID_TIME.code), text(it, "profile:panel:result"))
                assertEquals("0", text(it, "profile:value:${key(ratio, 0, 360)}"))
                assertEquals("10", text(it, "profile:value:${key(ratio, 360, 1440)}"))
                assertTrue(isShown(it, "profile:modified:${key(ratio, 0, 360)}"))
                assertFalse(view(it, "profile:save").isEnabled)
                type(it, "profile:panel:time", "9:30")
            }
            click(scenario, "profile:panel:apply")
            awaitView(scenario, "profile:segment:${key(ratio, 570, 1440)}", s(R.string.profile_segment_row, "09:30", "24:00"))
            click(scenario, "profile:save")
            gate(scenario, R.string.profile_form_in_use)
        }
        assertEquals(listOf(seg(0, 360, entered("0")), seg(360, 570, entered("10")), seg(570, 1440, entered("10"))),
            stored().last().content.schedule(ratio).segments)
    }

    @Test fun savedStateIsRevalidatedAndNeverRepairedSilently() {
        seed(ProfileWrite(0, content(), ProfileOrigin.MANUAL, null))
        val repository = SqliteClinicalProfileRepository(context, name)
        fun model(state: android.os.Bundle?) = ClinicalProfileModel(
            ClinicalProfiles(repository, ProfileClock { 0 }, "test/state", AndroidTimeZoneRules), repository, state)
        lateinit var first: ClinicalProfileModel
        lateinit var snapshot: android.os.Bundle
        instrumentation.runOnMainSync { first = model(null); first.ensureLoaded() }
        awaitHistory(first)
        try {
            instrumentation.runOnMainSync {
                assertNotNull(first.editor)
                first.openPanel(ClinicalProfileModel.PanelKind.ADD, ratio, SegmentRef(0, 1440))
                first.setPanelText("06:00"); first.applyPanel()
                first.setInput(ClinicalProfileModel.valueKey(ratio, SegmentRef(360, 1440)), "10")
                first.openPanel(ClinicalProfileModel.PanelKind.REMOVE, ratio, SegmentRef(360, 1440))
                snapshot = first.snapshot()
                val sha = ProfileCodec.sha256(first.editor!!.content)
                // Exact content, adjacent equal segments included, survives a round trip.
                val again = model(snapshot)
                assertEquals(sha, ProfileCodec.sha256(again.editor!!.content))
                assertEquals(first.panel, again.panel)
                assertTrue(again.editor!!.isModified(ratio, TimeSegment(0, 360, entered("10"))))
                again.dispose()
                // A panel naming an interval that no longer exists is closed visibly.
                val stale = android.os.Bundle(snapshot).apply { putString("panelSegment", "300-1440") }
                val closed = model(stale)
                assertNull(closed.panel)
                assertEquals(ProfileFailure.STALE_SEGMENT, closed.editFailure)
                assertNotNull(closed.editor)
                closed.dispose()
                // Undecodable content discards the editor with a visible reason.
                val broken = android.os.Bundle(snapshot).apply { putString("content", "not a profile") }
                val discarded = model(broken)
                assertNull(discarded.editor)
                assertEquals(ProfileFailure.INVALID_RECORD, discarded.recoveryFailure)
                discarded.dispose()
            }
        } finally { instrumentation.runOnMainSync { first.dispose() } }
    }

    @Test fun conflictKeepsEverySegmentInTheEditor() {
        seed(ProfileWrite(0, content(), ProfileOrigin.MANUAL, null))
        launch().use { scenario ->
            editLatest(scenario)
            panelAction(scenario, "profile:add:${ratio.code}", "06:00")
            seed(ProfileWrite(1, content(ratio = entered("15")), ProfileOrigin.MANUAL, null))
            click(scenario, "profile:save")
            gate(scenario, R.string.profile_status_conflict, ProfileFailure.CONFLICT.code)
            scenario.onActivity {
                assertEquals("10", text(it, "profile:value:${key(ratio, 0, 360)}"))
                assertEquals("10", text(it, "profile:value:${key(ratio, 360, 1440)}"))
            }
        }
        assertEquals(listOf(2L), stored().map { it.version })
        assertEquals(listOf(seg(0, 1440, entered("15"))), stored().last().content.schedule(ratio).segments)
        assertTrue(events().isEmpty())
    }

    @Test fun splitLimitOnlyBlocksSplittingAndNeverForcesAReduction() {
        val many = (0 until 60).map { seg(it * 24, (it + 1) * 24, entered("${it + 1}")) }
        seed(ProfileWrite(0, content().with(ratio, *many.toTypedArray()), ProfileOrigin.MANUAL, null))
        launch().use { scenario ->
            editLatest(scenario)
            scenario.onActivity {
                assertNotNull(viewOrNull(it, "profile:segment_limit:carb_ratio"))
                assertNull(viewOrNull(it, "profile:add:${ratio.code}"))
                // Nothing has to be removed: every segment keeps its value and stays editable.
                assertNotNull(viewOrNull(it, "profile:remove:${key(ratio, 0, 24)}"))
                assertNotNull(viewOrNull(it, "profile:add:${isf.code}"))
                type(it, "profile:value:${key(ratio, 24, 48)}", "99")
            }
            panelAction(scenario, "profile:move_start:${key(ratio, 48, 72)}", "00:50")
            awaitView(scenario, "profile:segment:${key(ratio, 24, 50)}")
            click(scenario, "profile:save")
            gate(scenario, R.string.profile_form_in_use)
        }
        val saved = stored().last().content.schedule(ratio).segments
        assertEquals(60, saved.size)
        assertEquals(seg(24, 50, entered("99")), saved[1])
    }

    @Test fun bolusStaysBlockedAndDoesNotUseTheSavedProfile() {
        seed(ProfileWrite(0, content(), ProfileOrigin.MANUAL, null))
        launch().use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.bottom_navigation).findViewWithTag<View>("tab:/bolus").performClick() }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                val views = mutableListOf<View>()
                fun walk(root: View) {
                    views.add(root)
                    if (root is android.view.ViewGroup) (0 until root.childCount).forEach { walk(root.getChildAt(it)) }
                }
                walk(activity.findViewById(R.id.screen_content))
                // Bolo renders nothing from the saved version; its block codes are in Diagnóstico only (ADR 0056).
                assertFalse(views.any { (it.tag as? String)?.startsWith("profile:") == true })
                assertFalse(views.any { it.tag == "blocking_codes" })
            }
        }
    }

    private fun assertFits(activity: MainActivity, model: ClinicalProfileModel, expectedTag: String) {
        // ADR 0126: every folded group open, so its fields are measured too.
        model.openGroups += listOf("nutrition", "stacking", "dual", "pre_bolus", "autosens", "basal_adjustment").map { "profile:$it" }
        fun descendants(root: View): List<View> = listOf(root) + if (root is android.view.ViewGroup)
            (0 until root.childCount).flatMap { descendants(root.getChildAt(it)) } else emptyList()
        // Representative expanded portrait/landscape viewports, not a claim about hardware pixels.
        for ((widthDp, heightDp) in listOf(840 to 900, 900 to 840, 411 to 914)) {
            for (scale in listOf(1f, 1.8f)) for (night in listOf(false, true)) {
                val configuration = android.content.res.Configuration(activity.resources.configuration).apply {
                    screenWidthDp = widthDp; screenHeightDp = heightDp; fontScale = scale
                    uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                        if (night) android.content.res.Configuration.UI_MODE_NIGHT_YES
                        else android.content.res.Configuration.UI_MODE_NIGHT_NO
                }
                val themed = activity.createConfigurationContext(configuration)
                val shell = android.view.LayoutInflater.from(themed).inflate(R.layout.activity_main, null)
                val panel = shell.findViewById<android.widget.LinearLayout>(R.id.screen_content)
                shell.findViewById<TextView>(R.id.screen_title).setText(R.string.settings)
                ClinicalProfileScreen(themed, panel, model, "Europe/Madrid").render()
                val density = themed.resources.displayMetrics.density
                val width = (widthDp * density).toInt()
                val height = (heightDp * density).toInt()
                shell.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                shell.layout(0, 0, width, height)
                assertNotNull(expectedTag, panel.findViewWithTag<View>(expectedTag))
                descendants(shell).filterIsInstance<TextView>().filter { it.isVisible }.forEach {
                    assertTrue("No width: ${it.tag}", it.width > 0)
                    assertTrue("Clipped text: ${it.tag}", it.layout.height <=
                        it.height - it.compoundPaddingTop - it.compoundPaddingBottom)
                    for (line in 0 until it.layout.lineCount) assertEquals(0, it.layout.getEllipsisCount(line))
                }
            }
        }
    }

    private fun awaitHistory(model: ClinicalProfileModel) {
        val limit = SystemClock.uptimeMillis() + 5_000
        var loaded = false
        while (!loaded && SystemClock.uptimeMillis() < limit) {
            instrumentation.runOnMainSync { loaded = model.history is ProfileHistory.Loaded }
            if (!loaded) SystemClock.sleep(20)
        }
        assertTrue(loaded)
    }

    @Test fun formFitsExpandedLayoutsAtLargeFontInBothThemes() {
        seed(ProfileWrite(0, content(), ProfileOrigin.MANUAL, null),
            ProfileWrite(1, content(unit = mmol, sensitivity = ProfileValue.NotConfigured, target = ProfileValue.NotConfigured),
                ProfileOrigin.MANUAL, null))
        val repository = SqliteClinicalProfileRepository(context, name)
        lateinit var model: ClinicalProfileModel
        instrumentation.runOnMainSync {
            model = ClinicalProfileModel(ClinicalProfiles(repository, ProfileClock { 0 }, "test/layout", AndroidTimeZoneRules),
                repository, null)
            model.ensureLoaded()
        }
        try {
            awaitHistory(model)
            launch().use { scenario ->
                scenario.onActivity {
                    // The stored settings are incomplete: the state line lists every gap.
                    assertFits(it, model, "profile:gate:gaps:1")
                    assertFits(it, model, "profile:save:bottom")
                    // Unit-change notice open (latest is mmol/L, switching back to mg/dL) with the discard buttons.
                    model.setUnit(mgdl)
                    assertTrue(model.editor!!.glucoseDependentValuesLocked)
                    assertTrue(model.dirty)
                    assertFits(it, model, "profile:unit_lock")
                    assertFits(it, model, "profile:discard:bottom")
                    // Discarding reopens the stored settings.
                    model.closeEditor()
                    assertFalse(model.dirty)
                    assertFits(it, model, "profile:gate")
                }
            }
        } finally { instrumentation.runOnMainSync { model.dispose() } }
    }

    @Test fun segmentEditorFitsExpandedLayoutsWithEightSegmentsAtLargeFont() {
        fun eight(value: (Int) -> ProfileValue) =
            (0 until 8).map { seg(it * 180, (it + 1) * 180, value(it)) }.toTypedArray()
        val multi = content().with(ratio, *eight { entered("${10 + it}") })
            .with(isf, *eight { entered("40") }).with(target, *eight { if (it % 2 == 0) entered("0") else ProfileValue.NotConfigured })
        seed(ProfileWrite(0, multi, ProfileOrigin.MANUAL, null))
        val repository = SqliteClinicalProfileRepository(context, name)
        lateinit var model: ClinicalProfileModel
        instrumentation.runOnMainSync {
            model = ClinicalProfileModel(ClinicalProfiles(repository, ProfileClock { 0 }, "test/layout", AndroidTimeZoneRules),
                repository, null)
            model.ensureLoaded()
        }
        try {
            awaitHistory(model)
            launch().use { scenario ->
                scenario.onActivity {
                    assertNotNull(model.editor)
                    model.openPanel(ClinicalProfileModel.PanelKind.MOVE_START, ratio, SegmentRef(360, 540))
                    model.setPanelText("04:30")
                    assertFits(it, model, "profile:panel:result")
                    model.cancelPanel()
                    model.openPanel(ClinicalProfileModel.PanelKind.REMOVE, isf, SegmentRef(180, 360))
                    assertFits(it, model, "profile:panel:apply")
                    model.cancelPanel()
                    model.openPanel(ClinicalProfileModel.PanelKind.ADD, target, SegmentRef(1260, 1440))
                    model.setPanelText("13:10")
                    assertFits(it, model, "profile:panel:result")
                    model.cancelPanel()
                    model.setUnit(mmol)
                    assertFits(it, model, "profile:unit_lock")
                }
            }
        } finally { instrumentation.runOnMainSync { model.dispose() } }
    }
}
