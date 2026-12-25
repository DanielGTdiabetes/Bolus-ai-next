package org.bolusai.next

import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.AndroidTimeZoneRules
import org.bolusai.next.profile.ControlledProfileRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.ui.ClinicalProfileModel
import org.bolusai.next.ui.ClinicalProfileModel.ConfirmationNotice
import org.bolusai.next.ui.ClinicalProfileScreen
import org.bolusai.profile.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * ADR 0014 and ADR 0034: putting the saved settings in use through the single «Guardar» of the settings form. The
 * safety properties of ADR 0014 sections 9 and 10 still hold for that one action: one identity per intention, an
 * operation in flight blocks the form and survives recreation, a commit is never repeated, an unproven read claims
 * nothing, failures record nothing and changes by another writer are visible. Revocation has no screen any more and
 * stays tested at repository and use-case level (androidTest/.../profile). Synthetic, isolated database files only; the
 * app's own clinical-profile.db is never opened, nothing touches the network and calculation stays blocked.
 */
@RunWith(AndroidJUnit4::class)
class ClinicalProfileConfirmationUiDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val name = "synthetic-profile-confirmation-ui-${UUID.randomUUID()}.db"
    private val mgdl: Setting<GlucoseUnit> = Setting.Declared(GlucoseUnit.MG_DL)
    private val madrid: Setting<ProfileTimeZone> = Setting.Declared(ProfileTimeZone("Europe/Madrid"))
    private val ratio = ProfileParameter.CARB_RATIO
    private val isf = ProfileParameter.INSULIN_SENSITIVITY
    private val target = ProfileParameter.GLUCOSE_TARGET

    /** Zones the synthetic platform no longer recognizes (E11). */
    @Volatile private var retired = emptySet<String>()
    private val zones = TimeZoneRules { it !in retired && AndroidTimeZoneRules.exists(it) }
    private val issued = CopyOnWriteArrayList<OperationId>()
    private val ids = OperationIds { OperationId(UUID.randomUUID().toString()).also { issued.add(it) } }
    private val repositories = CopyOnWriteArrayList<ControlledProfileRepository>()

    @Before fun isolate() {
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { controlled() }
        MainActivity.profileClock = ProfileClock { 1_790_000_000_000 }
        MainActivity.profileTimeZoneRules = zones
        MainActivity.profileOperationIds = ids
    }

    @After fun clear() {
        repositories.forEach { repository ->
            repository.holdBeforeRead?.countDown()
            repository.holdBeforeWrite?.countDown()
            repository.holdAfterCommit?.countDown()
        }
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.profileClock = null
        MainActivity.profileTimeZoneRules = null
        MainActivity.profileOperationIds = null
        context.deleteDatabase(name)
    }

    private fun controlled() = ControlledProfileRepository(SqliteClinicalProfileRepository(context, name)).also { repositories.add(it) }
    private fun screenRepository() = repositories.last()

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))
    private fun seg(start: Int, end: Int, value: ProfileValue) = TimeSegment(start, end, value)
    private fun content(ratioValue: ProfileValue = entered("10"), sensitivity: ProfileValue = entered("40"),
                        targetValue: ProfileValue = entered("110")) =
        ProfileContent(1, mgdl, madrid, listOf(
            ParameterSchedule.allDay(ratio, ratioValue),
            ParameterSchedule.allDay(isf, sensitivity),
            ParameterSchedule.allDay(target, targetValue)))

    private fun <T> useCases(run: (ClinicalProfiles) -> T): T = SqliteClinicalProfileRepository(context, name).use {
        run(ClinicalProfiles(it, ProfileClock { 1_780_000_000_000 }, "test/seed", zones))
    }

    private fun save(base: Long, body: ProfileContent): ProfileVersion = SqliteClinicalProfileRepository(context, name).use {
        (it.save(ProfileWrite(base, body, ProfileOrigin.MANUAL, null), 1_780_000_000_000, "test/seed") as ProfileSave.Saved).version
    }

    private fun stored(): List<ProfileVersion> = SqliteClinicalProfileRepository(context, name).use {
        (it.readVersions() as ProfileRead.Loaded).versions.sortedBy { v -> v.version }
    }

    /** Another writer: the screen never sees these operations being decided. */
    private fun externalConfirm(): ConfirmationEvent = useCases { profiles ->
        val state = profiles.readState() as ProfileGateState.Evaluated
        (profiles.record(profiles.confirmRequest(state, OperationId(UUID.randomUUID().toString()))) as ConfirmationOutcome.Recorded).event
    }

    private fun externalRevoke(): ConfirmationEvent = useCases { profiles ->
        val state = profiles.readState() as ProfileGateState.Evaluated
        (profiles.record(profiles.revokeRequest(state, OperationId(UUID.randomUUID().toString()))!!) as ConfirmationOutcome.Recorded).event
    }

    private fun events(): List<ConfirmationEvent> = SqliteClinicalProfileRepository(context, name).use {
        (it.readRecord() as ProfileRecordRead.Loaded).record.events
    }

    private fun rawEventCount(): Long = android.database.sqlite.SQLiteDatabase.openDatabase(
        context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use {
        android.database.DatabaseUtils.longForQuery(it, "SELECT count(*) FROM profile_confirmation_events", null)
    }

    private fun withDatabase(sql: String) = android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath(name).path,
        null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { it.execSQL(sql) }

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
    /**
     * Waits for asynchronous reads to render the control enabled before clicking it; a control that never becomes
     * enabled fails the test instead of being clicked.
     */
    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        val limit = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < limit) {
            var clicked = false
            scenario.onActivity {
                val target = viewOrNull(it, tag)
                if (target != null && target.isEnabled) {
                    target.performClick()
                    clicked = true
                }
            }
            if (clicked) return
            SystemClock.sleep(25)
        }
        fail("Missing or disabled: $tag")
    }

    private fun awaitView(scenario: ActivityScenario<MainActivity>, tag: String, expected: String? = null) {
        val limit = SystemClock.uptimeMillis() + 8_000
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

    private fun texts(root: View): List<String> = descendants(root).filterIsInstance<TextView>().filter { it.isVisible }
        .map { it.text.toString() }

    private fun descendants(root: View): List<View> = listOf(root) + if (root is android.view.ViewGroup)
        (0 until root.childCount).flatMap { descendants(root.getChildAt(it)) } else emptyList()

    /** Texts that state what the stored settings are. None of them may be shown without a proven read. */
    private fun stateClaims(): List<String> = listOf(s(R.string.profile_form_in_use), s(R.string.profile_form_not_in_use),
        s(R.string.profile_form_incomplete), s(R.string.profile_form_saved_in_use),
        s(R.string.profile_form_zone_unrecognized, "Europe/Madrid"))

    /**
     * ADR 0014, section 9.1: nothing claims approval. Since the owner decision of 2026-11-28 the status lines no longer
     * repeat that the calculation is blocked.
     */
    private fun assertNeverApproved(activity: MainActivity) {
        val all = texts(activity.findViewById(R.id.screen_content))
        assertFalse(all.any { it.contains("Cálculo todavía bloqueado") })
        listOf("perfil válido", "perfil aprobado", "apto para dosificar", "listo para calcular", "perfil activo").forEach { forbidden ->
            assertFalse(forbidden, all.any { it.contains(forbidden, ignoreCase = true) })
        }
        // Owner decision 2026-12-04: the standing policy code is not on the form; the gate keeps it.
        assertNull(viewOrNull(activity, "profile:block"))
        assertFalse(all.any { it.contains(ProfileVersion.NOT_APPROVED_CODE) })
    }

    private fun gateIs(scenario: ActivityScenario<MainActivity>, expected: String) {
        awaitView(scenario, "profile:gate", expected)
        scenario.onActivity { assertNeverApproved(it) }
    }

    private fun saveEnabled(activity: MainActivity): Boolean {
        val top = view(activity, "profile:save").isEnabled
        assertEquals("Both «Guardar» buttons agree", top, view(activity, "profile:save:bottom").isEnabled)
        return top
    }

    // States E5 to E11 as one line at the top of the form.

    @Test fun everyStateHasItsOwnLineAndGuardarIsOfferedOnlyWhenItCanAct() {
        launch().use { scenario ->
            openProfile(scenario)
            gateIs(scenario, s(R.string.profile_form_empty))
            scenario.onActivity { assertFalse(saveEnabled(it)) }
        }
        // E6: every missing value is listed and nothing can be put in use.
        save(0, content(sensitivity = ProfileValue.NotConfigured).copy(schedules = listOf(
            ParameterSchedule.allDay(ratio, entered("10")),
            ParameterSchedule(isf, listOf(seg(0, 360, entered("40")), seg(360, 720, ProfileValue.NotConfigured),
                seg(720, 1440, entered("45")))),
            ParameterSchedule.allDay(target, ProfileValue.NotConfigured))))
        launch().use { scenario ->
            openProfile(scenario)
            gateIs(scenario, s(R.string.profile_form_incomplete))
            scenario.onActivity {
                assertEquals("• " + s(R.string.profile_gap_value, s(R.string.profile_param_insulin_sensitivity),
                    s(R.string.profile_segment_range, "06:00", "12:00")), text(it, "profile:gate:gaps:0"))
                assertEquals("• " + s(R.string.profile_gap_value, s(R.string.profile_param_glucose_target),
                    s(R.string.profile_segment_range, "00:00", "24:00")), text(it, "profile:gate:gaps:1"))
                assertNull(viewOrNull(it, "profile:gate:gaps:2"))
                assertFalse(saveEnabled(it))
            }
        }
        // E7, then E9, E10 and E8 through the same screen after each external fact.
        save(1, content())
        launch().use { scenario ->
            openProfile(scenario)
            gateIs(scenario, s(R.string.profile_form_not_in_use))
            scenario.onActivity {
                assertTrue(saveEnabled(it))
                assertNull(viewOrNull(it, "profile:gate:gaps:0"))
            }
        }
        externalConfirm()
        launch().use { scenario ->
            openProfile(scenario)
            gateIs(scenario, s(R.string.profile_form_in_use))
            scenario.onActivity { assertFalse(saveEnabled(it)) }
        }
        externalRevoke()
        launch().use { scenario ->
            openProfile(scenario)
            gateIs(scenario, s(R.string.profile_form_not_in_use))
            scenario.onActivity { assertTrue(saveEnabled(it)) }
        }
        // A confirmation of an older version never puts the newer one in use.
        externalConfirm()
        save(2, content(ratioValue = entered("12")))
        launch().use { scenario ->
            openProfile(scenario)
            gateIs(scenario, s(R.string.profile_form_not_in_use))
            scenario.onActivity { assertTrue(saveEnabled(it)) }
        }
        // Opening the screen never recorded anything by itself.
        assertTrue(issued.isEmpty())
    }

    @Test fun retiredTimeZoneWithAnActiveConfirmationShowsItsLineAndOnlyARecognizedZoneIsPutInUse() {
        save(0, content())
        externalConfirm()
        retired = setOf("Europe/Madrid")
        launch().use { scenario ->
            openProfile(scenario)
            gateIs(scenario, s(R.string.profile_form_zone_unrecognized, "Europe/Madrid"))
            scenario.onActivity {
                // In use: no gap list, nothing to put in use again.
                assertNull(viewOrNull(it, "profile:gate:gaps:0"))
                assertFalse(saveEnabled(it))
                // The same zone typed again is refused, never accepted on trust.
                type(it, "profile:time_zone", "Europe/Madrid")
                assertEquals(s(R.string.profile_preview_error, ProfileFailure.INVALID_TIME_ZONE.code),
                    text(it, "profile:preview:time_zone"))
                assertFalse(saveEnabled(it))
                type(it, "profile:time_zone", "Europe/Paris")
                assertTrue(saveEnabled(it))
            }
            click(scenario, "profile:save")
            gateIs(scenario, s(R.string.profile_form_in_use))
        }
        assertEquals(Setting.Declared(ProfileTimeZone("Europe/Paris")), stored().last().content.timeZone)
        // ADR 0034: the use of version 1 went with it when version 2 was saved; event numbers continue after it.
        assertEquals(listOf(Triple(2L, 2L, ConfirmationEventKind.CONFIRM)),
            events().map { Triple(it.seq, it.profileVersion, it.kind) })
        assertEquals(issued.single(), events().last().operationId)
    }

    // Identity, double tap and operations in flight.

    @Test fun doubleTapOnGuardarRecordsOneConfirmationWithOneIdentity() {
        save(0, content())
        launch().use { scenario ->
            openProfile(scenario)
            gateIs(scenario, s(R.string.profile_form_not_in_use))
            scenario.onActivity {
                val button = view(it, "profile:save")
                button.performClick()
                button.performClick()
                // In flight: the stale reference is ignored and the new form blocks «Guardar».
                assertEquals(s(R.string.profile_form_saving), text(it, "profile:gate"))
                assertFalse(saveEnabled(it))
            }
            awaitView(scenario, "profile:confirmation:notice", s(R.string.profile_form_saved_in_use))
            gateIs(scenario, s(R.string.profile_form_in_use))
            assertEquals(1, screenRepository().requests.size)
            // A changed value: one double tap saves one version and puts it in use once.
            scenario.onActivity {
                type(it, "profile:value:carb_ratio@0-1440", "12")
                val button = view(it, "profile:save:bottom")
                button.performClick()
                button.performClick()
                assertFalse(saveEnabled(it))
            }
            gateIs(scenario, s(R.string.profile_form_in_use))
            assertEquals(1, screenRepository().saves.get())
        }
        // ADR 0034: only the saved settings and their use are kept.
        assertEquals(listOf(2L), stored().map { it.version })
        val recorded = events()
        assertEquals(listOf(2L), recorded.map { it.profileVersion })
        assertEquals(listOf(issued.last()), recorded.map { it.operationId })
        assertEquals(2, issued.size)
        assertEquals(issued.toList(), screenRepository().requests.map { it.operationId })
    }

    @Test fun operationInFlightBlocksGuardarAndSurvivesRecreation() {
        save(0, content())
        launch().use { scenario ->
            openProfile(scenario)
            gateIs(scenario, s(R.string.profile_form_not_in_use))
            val hold = CountDownLatch(1)
            screenRepository().holdBeforeWrite = hold
            click(scenario, "profile:save")
            awaitView(scenario, "profile:gate", s(R.string.profile_form_saving))
            scenario.recreate()
            awaitView(scenario, "profile:gate", s(R.string.profile_form_saving))
            scenario.onActivity {
                // The expected result is never shown before it is recorded, and nothing can be changed meanwhile.
                assertFalse(saveEnabled(it))
                assertNull(viewOrNull(it, "profile:confirmation:notice"))
                assertFalse(view(it, "profile:value:carb_ratio@0-1440").isEnabled)
                assertFalse(view(it, "profile:unit:mmol_l").isEnabled)
                assertFalse(view(it, "profile:discard").isVisible)
                assertFalse(texts(it.findViewById(R.id.screen_content)).contains(s(R.string.profile_form_in_use)))
            }
            hold.countDown()
            awaitView(scenario, "profile:confirmation:notice", s(R.string.profile_form_saved_in_use))
            gateIs(scenario, s(R.string.profile_form_in_use))
        }
        assertEquals(1, events().size)
        assertEquals(1, issued.size)
        assertEquals(issued.single(), events().single().operationId)
    }

    // Recreation from saved state (process death): ADR 0014, section 9.3.

    private fun model(repository: ControlledProfileRepository, state: Bundle?): ClinicalProfileModel {
        lateinit var model: ClinicalProfileModel
        instrumentation.runOnMainSync {
            model = ClinicalProfileModel(ClinicalProfiles(repository, ProfileClock { 1_790_000_000_000 }, "test/ui", zones),
                repository, state, ids)
            model.ensureLoaded()
        }
        return model
    }

    private fun awaitModel(model: ClinicalProfileModel, condition: (ClinicalProfileModel) -> Boolean) {
        val limit = SystemClock.uptimeMillis() + 8_000
        var done = false
        while (!done && SystemClock.uptimeMillis() < limit) {
            instrumentation.runOnMainSync { done = condition(model) }
            if (!done) SystemClock.sleep(20)
        }
        assertTrue("Model condition not reached", done)
    }

    /** Presses «Guardar» on the stored complete settings of [model]; returns the saved state taken while the write is in flight. */
    private fun useInFlight(model: ClinicalProfileModel): Bundle {
        awaitModel(model) { it.evaluated != null && it.editor != null }
        instrumentation.runOnMainSync {
            assertTrue(model.canUseStored)
            model.saveAndUse()
        }
        awaitModel(model) { it.recording != null }
        lateinit var state: Bundle
        instrumentation.runOnMainSync { state = model.snapshot() }
        return state
    }

    private fun rendered(model: ClinicalProfileModel): LinearLayout {
        lateinit var panel: LinearLayout
        instrumentation.runOnMainSync {
            panel = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            ClinicalProfileScreen(context, panel, model, null).render()
        }
        return panel
    }

    private fun shown(panel: View, tag: String): String = (panel.findViewWithTag<TextView>(tag)!!).text.toString()
    private fun enabled(panel: View, tag: String): Boolean = panel.findViewWithTag<View>(tag)?.isEnabled == true

    @Test fun commitFinishedBeforeRecreationIsShownAsRecordedNeverAsConflictOrReconfirmation() {
        save(0, content())
        val first = controlled()
        val hold = CountDownLatch(1)
        first.holdAfterCommit = hold
        val a = model(first, null)
        val state = useInFlight(a)
        assertTrue(first.committed.await(8, TimeUnit.SECONDS))
        val confirmation = events().single()
        // B: same operation stored, nothing else changed.
        val bRepository = controlled()
        val b = model(bRepository, Bundle(state))
        awaitModel(b) { it.notice != null }
        instrumentation.runOnMainSync {
            assertEquals(ConfirmationNotice.Recorded(ConfirmationEventKind.CONFIRM, 1, confirmation.seq, true), b.notice)
            assertNull(b.pending)
            assertFalse(b.canUseStored)
        }
        rendered(b).let {
            assertEquals(s(R.string.profile_form_saved_in_use), shown(it, "profile:confirmation:notice"))
            assertEquals(s(R.string.profile_form_in_use), shown(it, "profile:gate"))
            assertFalse(enabled(it, "profile:save"))
        }
        // C: another connection revoked after the commit, so the observed event is behind. The current state is shown
        // and the operation is never reactivated or retried.
        externalRevoke()
        val cRepository = controlled()
        val c = model(cRepository, Bundle(state))
        awaitModel(c) { it.notice != null }
        instrumentation.runOnMainSync { assertNull(c.pending) }
        rendered(c).let { assertEquals(s(R.string.profile_form_not_in_use), shown(it, "profile:gate")) }
        hold.countDown()
        awaitModel(a) { it.recording == null }
        instrumentation.runOnMainSync {
            assertEquals(ConfirmationNotice.Recorded(ConfirmationEventKind.CONFIRM, 1, confirmation.seq, false), a.notice)
            listOf(a, b, c).forEach { it.dispose() }
        }
        assertTrue(bRepository.requests.isEmpty())
        assertTrue(cRepository.requests.isEmpty())
        assertEquals(listOf(ConfirmationEventKind.CONFIRM, ConfirmationEventKind.REVOKE), events().map { it.kind })
        assertEquals(1, issued.size)
    }

    @Test fun unprovenReadKeepsTheOperationAndGuardarRetriesWithTheSameIdentity() {
        save(0, content())
        val first = controlled()
        val hold = CountDownLatch(1)
        first.holdBeforeWrite = hold
        val a = model(first, null)
        val state = useInFlight(a)
        val failing = controlled().apply { readFailure = ProfileFailure.READ_FAILED }
        val b = model(failing, Bundle(state))
        awaitModel(b) { it.undetermined != null }
        instrumentation.runOnMainSync {
            assertEquals(ProfileFailure.READ_FAILED, b.undetermined)
            assertNotNull(b.pending)
            assertNull(b.notice)
            assertFalse(b.canSave)
            assertFalse(b.canUseStored)
            // Still kept for a later recreation.
            assertEquals(state.getString("pendingId"), b.snapshot().getString("pendingId"))
        }
        rendered(b).let {
            assertEquals(s(R.string.profile_form_use_undetermined, ProfileFailure.READ_FAILED.code), shown(it, "profile:undetermined"))
            assertFalse(enabled(it, "profile:save"))
            assertFalse(enabled(it, "profile:save:bottom"))
            assertTrue(texts(it).none { t -> t in stateClaims() })
        }
        // A proven read finds nothing stored and nothing changed: «Guardar» retries the same request.
        failing.readFailure = null
        instrumentation.runOnMainSync { b.retry() }
        awaitModel(b) { it.evaluated != null }
        instrumentation.runOnMainSync {
            assertNull(b.undetermined)
            assertNull(b.notice)
            assertTrue(b.canUseStored)
        }
        assertTrue(enabled(rendered(b), "profile:save"))
        instrumentation.runOnMainSync { b.saveAndUse() }
        awaitModel(b) { it.notice != null }
        val recorded = events().single()
        assertEquals(issued.single(), recorded.operationId)
        assertEquals(issued.single(), failing.requests.single().operationId)
        // The first write finally runs and finds its own operation: a replay, nothing inserted.
        hold.countDown()
        awaitModel(a) { it.recording == null }
        instrumentation.runOnMainSync {
            assertEquals(ConfirmationNotice.Recorded(ConfirmationEventKind.CONFIRM, 1, recorded.seq, true), a.notice)
            a.dispose(); b.dispose()
        }
        assertEquals(1, events().size)
    }

    @Test fun onlyAnOperationThatIsNotStoredIsClosedAsStaleOrChanged() {
        save(0, content())
        val first = controlled()
        first.holdBeforeWrite = CountDownLatch(1)
        first.writeFailure = ProfileFailure.SAVE_FAILED
        val a = model(first, null)
        val state = useInFlight(a)
        // Another connection confirmed and revoked: same version, other events.
        externalConfirm()
        externalRevoke()
        val b = model(controlled(), Bundle(state))
        awaitModel(b) { it.notice != null }
        instrumentation.runOnMainSync { assertNull(b.pending) }
        rendered(b).let {
            assertEquals(s(R.string.profile_form_use_failed, ProfileFailure.CONFIRMATION_STATE_CHANGED.code),
                shown(it, "profile:confirmation:notice"))
            assertEquals(s(R.string.profile_form_not_in_use), shown(it, "profile:gate"))
        }
        // A newer version saved meanwhile removed version 1 and its events (ADR 0034). Whether the operation was stored
        // can no longer be proven and no longer matters: it is discarded, neither success nor failure is claimed, and
        // the current settings are never shown as in use.
        save(1, content(ratioValue = entered("11")))
        val c = model(controlled(), Bundle(state))
        awaitModel(c) { it.evaluated != null && it.pending == null }
        instrumentation.runOnMainSync { assertNull(c.notice) }
        rendered(c).let {
            assertNull(it.findViewWithTag<View>("profile:confirmation:notice"))
            assertNotEquals(s(R.string.profile_form_in_use), shown(it, "profile:gate"))
        }
        instrumentation.runOnMainSync { a.dispose(); b.dispose(); c.dispose() }
        assertTrue(events().isEmpty())
    }

    /**
     * Regression: write failure, saved state, recreation, read failure and recovery. The failure notice saved with the
     * state must not stay on screen while the read is pending or unproven, and the retry keeps the operation identity.
     */
    @Test fun failedWriteThenUnprovenReadKeepsTheIdentityWithoutStaleOutcomes() {
        save(0, content())
        val first = controlled().apply { writeFailure = ProfileFailure.SAVE_FAILED }
        val a = model(first, null)
        awaitModel(a) { it.evaluated != null && it.editor != null }
        instrumentation.runOnMainSync { a.saveAndUse() }
        awaitModel(a) { it.recording == null && it.notice != null }
        lateinit var saved: Bundle
        lateinit var request: ConfirmationRequest
        instrumentation.runOnMainSync {
            assertEquals(ConfirmationNotice.Failed(ConfirmationEventKind.CONFIRM, 1, ProfileFailure.SAVE_FAILED), a.notice)
            request = a.pending!!.request
            saved = a.snapshot()
            a.dispose()
        }
        // The saved state carries the failed attempt's notice and the complete request.
        assertEquals(request.operationId.value, saved.getString("pendingId"))
        assertNotNull(saved.getString("noticeKind"))
        assertTrue(events().isEmpty())

        fun assertNoOutcomeOrState(panel: View) {
            assertNull(panel.findViewWithTag<View>("profile:confirmation:notice"))
            val all = texts(panel)
            assertFalse(all.contains(s(R.string.profile_form_use_failed, ProfileFailure.SAVE_FAILED.code)))
            assertTrue(all.none { it in stateClaims() })
            assertFalse(enabled(panel, "profile:save"))
            assertFalse(enabled(panel, "profile:save:bottom"))
        }

        // Recreation: the read is first pending, then fails.
        val hold = CountDownLatch(1)
        val second = controlled().apply { readFailure = ProfileFailure.READ_FAILED; holdBeforeRead = hold }
        val b = model(second, Bundle(saved))
        assertTrue(second.readStarted.await(8, TimeUnit.SECONDS))
        instrumentation.runOnMainSync {
            assertNull(b.gate)
            assertNull(b.notice)
            assertEquals(request, b.pending!!.request)
        }
        rendered(b).let {
            assertNoOutcomeOrState(it)
            assertNull(it.findViewWithTag<View>("profile:undetermined"))
        }
        hold.countDown()
        awaitModel(b) { it.undetermined != null }
        instrumentation.runOnMainSync {
            assertEquals(ProfileFailure.READ_FAILED, b.undetermined)
            assertNull(b.notice)
            assertEquals(request, b.pending!!.request)
            // Saved again while unproven: same request and identity, no stale outcome.
            val again = b.snapshot()
            assertEquals(request.operationId.value, again.getString("pendingId"))
            assertNull(again.getString("noticeKind"))
        }
        rendered(b).let {
            assertNoOutcomeOrState(it)
            assertEquals(s(R.string.profile_form_use_undetermined, ProfileFailure.READ_FAILED.code), shown(it, "profile:undetermined"))
        }
        assertTrue(events().isEmpty())

        // Recovery: nothing was stored and nothing changed, so «Guardar» retries with the same identity.
        second.holdBeforeRead = null
        second.readFailure = null
        instrumentation.runOnMainSync { b.retry() }
        awaitModel(b) { it.evaluated != null }
        instrumentation.runOnMainSync {
            assertNull(b.undetermined)
            assertNull(b.notice)
            assertEquals(request, b.pending!!.request)
        }
        rendered(b).let {
            assertNull(it.findViewWithTag<View>("profile:confirmation:notice"))
            assertTrue(enabled(it, "profile:save"))
        }
        instrumentation.runOnMainSync { b.saveAndUse() }
        awaitModel(b) { it.recording == null && it.notice != null }
        instrumentation.runOnMainSync {
            assertEquals(ConfirmationNotice.Recorded(ConfirmationEventKind.CONFIRM, 1, 1, false), b.notice)
            b.dispose()
        }
        assertEquals(request, second.requests.single())
        assertEquals(1, issued.size)
        assertEquals(issued.single(), events().single().operationId)
    }

    // Failures.

    @Test fun failedWritesConfirmNothingAndTheSameIntentionSucceedsThroughGuardar() {
        save(0, content())
        launch().use { scenario ->
            openProfile(scenario)
            gateIs(scenario, s(R.string.profile_form_not_in_use))
            withDatabase("CREATE TRIGGER synthetic_failure AFTER INSERT ON profile_confirmation_events " +
                "BEGIN SELECT RAISE(ABORT, 'synthetic'); END")
            click(scenario, "profile:save")
            awaitView(scenario, "profile:confirmation:notice", s(R.string.profile_form_use_failed, ProfileFailure.SAVE_FAILED.code))
            scenario.onActivity {
                // Nothing is claimed and «Guardar» stays available for the same intention.
                assertEquals(s(R.string.profile_form_not_in_use), text(it, "profile:gate"))
                assertTrue(saveEnabled(it))
            }
            // The synthetic trigger is not part of the frozen schema, so count the rows directly.
            assertEquals(0L, rawEventCount())
            withDatabase("DROP TRIGGER synthetic_failure")
            click(scenario, "profile:save")
            awaitView(scenario, "profile:confirmation:notice", s(R.string.profile_form_saved_in_use))
            gateIs(scenario, s(R.string.profile_form_in_use))
            assertEquals(1, issued.size)
            // A changed value is saved even when putting it in use fails; the retry reuses that use's identity.
            screenRepository().writeFailure = ProfileFailure.SAVE_FAILED
            scenario.onActivity { type(it, "profile:value:carb_ratio@0-1440", "12") }
            click(scenario, "profile:save")
            awaitView(scenario, "profile:confirmation:notice", s(R.string.profile_form_use_failed, ProfileFailure.SAVE_FAILED.code))
            gateIs(scenario, s(R.string.profile_form_not_in_use))
            scenario.onActivity { assertEquals("12", text(it, "profile:value:carb_ratio@0-1440")) }
            // ADR 0034: the save kept only version 2; version 1 and its use went with it.
            assertEquals(listOf(2L), stored().map { it.version })
            assertTrue(events().isEmpty())
            screenRepository().writeFailure = null
            click(scenario, "profile:save")
            awaitView(scenario, "profile:confirmation:notice", s(R.string.profile_form_saved_in_use))
            gateIs(scenario, s(R.string.profile_form_in_use))
        }
        assertEquals(listOf(2L), stored().map { it.version })
        val recorded = events()
        assertEquals(listOf(2L), recorded.map { it.profileVersion })
        // Numbers are never reused: the use of version 2 comes after the removed use of version 1.
        assertEquals(listOf(2L), recorded.map { it.seq })
        // One identity per intention, reused by its retry.
        assertEquals(listOf(issued[1]), recorded.map { it.operationId })
        assertEquals(listOf(issued[0], issued[0], issued[1], issued[1]), screenRepository().requests.map { it.operationId })
    }

    @Test fun readFailuresAreNeverShownAsNotInUse() {
        save(0, content())
        for (reason in listOf(ProfileFailure.READ_FAILED, ProfileFailure.INVALID_RECORD, ProfileFailure.UNSUPPORTED_SCHEMA,
            ProfileFailure.CORRUPT_STORAGE)) {
            MainActivity.profileRepositoryFactory = { controlled().apply { readFailure = reason } }
            launch().use { scenario ->
                openProfile(scenario)
                awaitView(scenario, "profile:status", s(R.string.profile_read_failed, reason.code))
                scenario.onActivity {
                    // The failure says so explicitly; no form, no state line and nothing to save or put in use.
                    assertNull(viewOrNull(it, "profile:gate"))
                    assertNull(viewOrNull(it, "profile:save"))
                    assertTrue(view(it, "profile:retry").isEnabled)
                    assertTrue(texts(it.findViewById(R.id.screen_content)).none { t -> t in stateClaims() })
                    assertNeverApproved(it)
                }
            }
        }
        MainActivity.profileRepositoryFactory = { controlled() }
        // After process death the form comes back from the saved state; a failed read still claims nothing.
        val a = model(controlled(), null)
        awaitModel(a) { it.evaluated != null && it.editor != null }
        lateinit var state: Bundle
        instrumentation.runOnMainSync { state = a.snapshot(); a.dispose() }
        val b = model(controlled().apply { readFailure = ProfileFailure.READ_FAILED }, state)
        awaitModel(b) { it.gate is ProfileGateState.Unreadable }
        instrumentation.runOnMainSync {
            assertFalse(b.canSave)
            assertFalse(b.canUseStored)
        }
        rendered(b).let {
            assertTrue(texts(it).none { t -> t in stateClaims() })
            assertFalse(enabled(it, "profile:save"))
            assertFalse(enabled(it, "profile:save:bottom"))
        }
        instrumentation.runOnMainSync { b.dispose() }
        assertTrue(events().isEmpty())
    }

    // Another writer changed the stored state under the form.

    @Test fun changesByAnotherWriterUnderTheFormAreVisibleAndRecordNothingOfTheirOwn() {
        save(0, content())
        launch().use { scenario ->
            openProfile(scenario)
            gateIs(scenario, s(R.string.profile_form_not_in_use))
            // A newer version saved elsewhere: the form's settings are no longer the latest.
            save(1, content(ratioValue = entered("11")))
            click(scenario, "profile:save")
            awaitView(scenario, "profile:confirmation:notice",
                s(R.string.profile_form_use_failed, ProfileFailure.CONFIRMATION_STALE_VERSION.code))
            assertTrue(events().isEmpty())
            scenario.onActivity { assertNotEquals(s(R.string.profile_form_in_use), text(it, "profile:gate")) }
            // Saving the older form over it is a visible conflict and overwrites nothing.
            click(scenario, "profile:save")
            gateIs(scenario, s(R.string.profile_status_conflict, ProfileFailure.CONFLICT.code))
            scenario.onActivity { assertEquals("10", text(it, "profile:value:carb_ratio@0-1440")) }
        }
        assertEquals(listOf(2L), stored().map { it.version })
        assertTrue(events().isEmpty())
        launch().use { scenario ->
            openProfile(scenario)
            gateIs(scenario, s(R.string.profile_form_not_in_use))
            // Put in use elsewhere while the form shows it as not in use: refused, then the stored state is shown.
            externalConfirm()
            click(scenario, "profile:save")
            awaitView(scenario, "profile:confirmation:notice",
                s(R.string.profile_form_use_failed, ProfileFailure.CONFIRMATION_STATE_CHANGED.code))
            gateIs(scenario, s(R.string.profile_form_in_use))
            scenario.onActivity { assertFalse(saveEnabled(it)) }
        }
        // Only the other writer's confirmation is stored; the refused intentions left nothing behind.
        assertEquals(1, events().size)
        assertFalse(events().single().operationId in issued)
    }

    // Bolo.

    @Test fun bolusShowsNoProfileNorItsLimits() {
        save(0, content())
        externalConfirm()
        launch().use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.bottom_navigation).findViewWithTag<View>("tab:/bolus").performClick() }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                val all = texts(activity.findViewById(R.id.screen_content))
                // Owner decision 2026-11-28: no «Perfil · no se usa para calcular» notice.
                assertFalse(all.any { it.contains("no se usa para calcular") })
                // ADR 0047: the limits of the version Bolo uses (ADR 0025) are in Diagnóstico, not in Bolo
                // (checked in BolusProfileDetailsDeviceTest, which isolates the Dexcom log of Diagnóstico).
                assertNull(activity.findViewById<View>(R.id.screen_content).findViewWithTag<View>("test_calc:limits"))
                assertFalse(descendants(activity.findViewById(R.id.screen_content))
                    .any { (it.tag as? String)?.startsWith("profile:") == true })
            }
        }
        // Bolo reads the profile only for its blocking details (ADR 0017) and never writes to it.
        val limit = SystemClock.uptimeMillis() + 8_000
        while (repositories.sumOf { it.reads.get() } == 0 && SystemClock.uptimeMillis() < limit) SystemClock.sleep(20)
        assertEquals(1, repositories.sumOf { it.reads.get() })
        assertEquals(0, repositories.sumOf { it.saves.get() + it.requests.size })
    }

    // Layouts.

    private fun assertFits(activity: MainActivity, model: ClinicalProfileModel, expectedTag: String) {
        // ADR 0126: every folded group open, so its fields are measured too.
        model.openGroups += listOf("nutrition", "stacking", "dual", "pre_bolus", "autosens", "basal_adjustment").map { "profile:$it" }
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
                val panel = shell.findViewById<LinearLayout>(R.id.screen_content)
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
                descendants(panel).filterIsInstance<Button>().filter { it.isVisible }.forEach {
                    assertTrue("Small target: ${it.tag}", it.height >= (48 * density).toInt())
                }
            }
        }
    }

    @Test fun formStatesFitExpandedLayoutsAtLargeFontInBothThemes() {
        fun eight(value: (Int) -> ProfileValue) = (0 until 8).map { seg(it * 180, (it + 1) * 180, value(it)) }
        save(0, ProfileContent(1, mgdl, madrid, listOf(ParameterSchedule(ratio, eight { entered("${10 + it}") }),
            ParameterSchedule(isf, eight { if (it % 2 == 0) entered("0") else entered("40") }),
            ParameterSchedule(target, eight { entered("110") }))))
        launch().use { scenario ->
            fun fits(model: ClinicalProfileModel, tag: String) = scenario.onActivity { assertFits(it, model, tag) }
            val model = model(controlled(), null)
            try {
                awaitModel(model) { it.evaluated != null && it.editor != null }
                fits(model, "profile:value:insulin_sensitivity@0-180")
                fits(model, "profile:save:bottom")
                instrumentation.runOnMainSync { model.saveAndUse() }
                awaitModel(model) { it.recording == null && it.notice != null }
                fits(model, "profile:confirmation:notice")
                retired = setOf("Europe/Madrid")
                instrumentation.runOnMainSync { model.retry() }
                awaitModel(model) { it.evaluated != null }
                fits(model, "profile:gate")
                // Unsaved changes with an invalid value: the discard buttons and the field error.
                instrumentation.runOnMainSync {
                    model.setInput(ClinicalProfileModel.valueKey(ratio, SegmentRef(0, 180)), "1.000")
                    assertTrue(model.dirty)
                }
                fits(model, "profile:discard:bottom")
            } finally { instrumentation.runOnMainSync { model.dispose() } }
            // Incomplete settings with their gaps.
            retired = emptySet()
            save(1, content(sensitivity = ProfileValue.NotConfigured, targetValue = ProfileValue.NotConfigured))
            val incomplete = model(controlled(), null)
            try {
                awaitModel(incomplete) { it.evaluated != null && it.editor != null }
                fits(incomplete, "profile:gate:gaps:1")
            } finally { instrumentation.runOnMainSync { incomplete.dispose() } }
            // An operation in flight, an undetermined pending operation and a write failure.
            save(2, content())
            val holder = controlled().apply { holdBeforeWrite = CountDownLatch(1); writeFailure = ProfileFailure.SAVE_FAILED }
            val a = model(holder, null)
            val state = useInFlight(a)
            val b = model(controlled().apply { readFailure = ProfileFailure.READ_FAILED }, Bundle(state))
            try {
                fits(a, "profile:gate")
                awaitModel(b) { it.undetermined != null }
                fits(b, "profile:undetermined")
                holder.holdBeforeWrite!!.countDown()
                awaitModel(a) { it.recording == null && it.notice != null }
                fits(a, "profile:confirmation:notice")
            } finally { instrumentation.runOnMainSync { a.dispose(); b.dispose() } }
        }
    }
}
