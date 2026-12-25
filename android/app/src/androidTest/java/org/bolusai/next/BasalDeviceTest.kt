package org.bolusai.next

import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalLogRead
import org.bolusai.dexcomg7.ApprovedPermissionSet
import org.bolusai.dexcomg7.GlucoseChartGap
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.dexcomg7.PresentGlucoseChart
import org.bolusai.next.basal.SqliteBasalLog
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.ui.BasalEditing
import org.bolusai.next.ui.BasalText
import org.bolusai.next.ui.HistoryEditing
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * ADR 0046 on the device: Basal notes a dose with one «Guardar», lists, corrects and voids it, and draws the last 24 h
 * of injected synthetic readings. The app's own basal log and Dexcom log are never opened.
 */
@RunWith(AndroidJUnit4::class)
class BasalDeviceTest {
    /** 2026-10-12 08:30 UTC; every expected text is composed in the zone of the device. */
    private val at = 1_791_793_800_000L
    private val writer = "test/synthetic"
    private val zone = java.time.ZoneId.systemDefault()
    @Volatile private var seeded: List<BasalEvent> = emptyList()
    /** The one in-memory log of a test, shared by every model the activity builds. */
    private var store: SqliteBasalLog? = null

    @Before fun isolate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { SqliteClinicalProfileRepository(it, null) }
        MainActivity.dexcomPresentationReader = { LatestReadingPresentation.NoReading(NoReadingCause.NO_READING_RECORDED, null) }
        // ADR 0123: a record of zones that starts now, so no night is left out.
        org.bolusai.next.zone.PhoneZones.storeFactory = { org.bolusai.next.zone.SqlitePhoneZoneStore(it, null) }
        MainActivity.basalLogFactory = {
            store ?: SqliteBasalLog(context, null).also { log -> seeded.forEach { log.append(it) }; store = log }
        }
        MainActivity.clock = { at }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.dexcomPresentationReader = null
        MainActivity.dexcomChartReader = null
        MainActivity.basalLogFactory = null
        MainActivity.basalNightsReader = null
        org.bolusai.next.zone.PhoneZones.storeFactory = null
        MainActivity.basalWakeChoiceFactory = null
        MainActivity.basalEventIds = { UUID.randomUUID().toString() }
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
        fail("Missing basal state: $what")
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { assertTrue(requireNotNull(view(it, tag)).performClick()) }
    }

    private fun type(scenario: ActivityScenario<MainActivity>, tag: String, value: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { (requireNotNull(view(it, tag)) as EditText).setText(value) }
    }

    /** The whole view is inside the visible part of the screen, not just built somewhere below it. */
    private fun awaitOnScreen(scenario: ActivityScenario<MainActivity>, tag: String) = await(scenario, "$tag on screen") {
        val shown = android.graphics.Rect()
        val found = view(it, tag)
        found != null && found.height > 0 && found.getGlobalVisibleRect(shown) && shown.height() == found.height
    }

    private fun openBasal(scenario: ActivityScenario<MainActivity>) {
        click(scenario, "tab:/menu")
        click(scenario, "link:/basal")
        await(scenario, "Basal") { view(it, "basal:form") != null && view(it, "basal:latest") != null }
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

    private fun stored() = (requireNotNull(store).read() as BasalLogRead.Available).state

    @Test fun aDoseIsNotedCorrectedAndVoidedFromItsForm() {
        // One id per intent: the first form, the check-in form, the form after saving, the correction of n1, the form
        // of c1, the void.
        val ids = ArrayDeque(listOf("n1", "w1", "n2", "c1", "e2", "v1"))
        MainActivity.basalEventIds = { ids.removeFirst() }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openBasal(scenario)
            scenario.onActivity { activity ->
                assertEquals(BasalText.EMPTY, text(activity, "basal:latest"))
                assertEquals(HistoryEditing.whenText(at, zone), (view(activity, "basal:form:when") as EditText).text.toString())
                assertEquals("", (view(activity, "basal:form:units") as EditText).text.toString())
                // No blocked notice remains on the screen.
                assertNull(view(activity, "blocked:basal"))
            }
            // Blank units store nothing and say why.
            click(scenario, "basal:form:save")
            await(scenario, "units rejected") { text(it, "basal:form:rejected") == BasalText.rejected(BasalEditing.UNITS_INVALID) }
            assertTrue(stored().doses.isEmpty())
            type(scenario, "basal:form:units", "18,5")
            val yesterday = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate().minusDays(1)
            val typed = HistoryEditing.dayText(yesterday) + " 22:15"
            type(scenario, "basal:form:when", typed)
            click(scenario, "basal:form:save")
            await(scenario, "saved dose") { view(it, "basal:entry:n1") != null }
            scenario.onActivity { activity ->
                // ADR 0110: the confirmation takes the place of the form and is on screen.
                assertEquals("✓ ${BasalText.SAVED}", text(activity, "basal:form:saved"))
                assertEquals("18,5 U · $typed", text(activity, "basal:form:saved:line:0"))
                assertNull(view(activity, "basal:form:save"))
                assertEquals("Última basal: 18,5 U · $typed", text(activity, "basal:latest"))
                assertEquals("Ayer · 18,5 U", text(activity, "basal:day:0"))
                assertEquals("22:15 · 18,5 U", text(activity, "basal:entry:n1"))
            }
            awaitOnScreen(scenario, "basal:form:saved")
            assertEquals(yesterday.toString(), stored().doses.single().effectiveDate)
            assertEquals("18.5", stored().doses.single().unitsText)

            click(scenario, "basal:edit:n1")
            type(scenario, "basal:edit_form:units", "17")
            click(scenario, "basal:edit_form:save")
            await(scenario, "corrected dose") { view(it, "basal:entry:c1") != null }
            scenario.onActivity { activity ->
                assertEquals("22:15 · 17 U · ${BasalText.CORRECTED}", text(activity, "basal:entry:c1"))
                assertNull(view(activity, "basal:entry:n1"))
                // The confirmation follows the correction of its dose.
                assertEquals("17 U · $typed", text(activity, "basal:form:saved:line:0"))
            }
            assertEquals(listOf("n1"), stored().replaced.map { it.eventId })

            click(scenario, "basal:edit:c1")
            click(scenario, "basal:edit_form:void")
            answerDialog(BasalText.voidQuestion(stored().doses.single(), zone), BasalText.CONFIRM)
            await(scenario, "voided dose") { text(it, "basal:entry:c1")?.endsWith(BasalText.VOIDED) == true }
            scenario.onActivity { activity ->
                assertEquals(BasalText.EMPTY, text(activity, "basal:latest"))
                assertEquals("Ayer · 0 U", text(activity, "basal:day:0"))
                assertNull(view(activity, "basal:edit:c1"))
                // Nothing is confirmed once voided: the form is back.
                assertNull(view(activity, "basal:form:saved"))
                assertTrue(view(activity, "basal:form:save") != null)
            }
            assertEquals(listOf("c1"), stored().voided.map { it.eventId })
        }
    }

    /**
     * ADR 0077: entering Basal the form proposes the units of the latest dose and says where they come from; «Guardar»
     * notes a new dose with them and its confirmation replaces the form (ADR 0110); the one «Anotar otra» opens is blank.
     */
    @Test fun aNewFormStartsWithTheLatestDoseAndIsBlankAfterSaving() {
        val seed = BasalEvent.Dose("s1", at - 24 * 3_600_000L, writer, "16.5", at - 24 * 3_600_000L,
            java.time.Instant.ofEpochMilli(at - 24 * 3_600_000L).atZone(zone).toLocalDate().toString())
        seeded = listOf(seed)
        val ids = ArrayDeque(listOf("n1", "w1", "n2"))
        MainActivity.basalEventIds = { ids.removeFirst() }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openBasal(scenario)
            scenario.onActivity { activity ->
                assertEquals("16,5", (view(activity, "basal:form:units") as EditText).text.toString())
                assertEquals(BasalText.prefillLine(seed, zone), text(activity, "basal:form:prefill"))
                assertEquals(HistoryEditing.whenText(at, zone), (view(activity, "basal:form:when") as EditText).text.toString())
            }
            assertEquals(listOf("s1"), stored().doses.map { it.eventId })
            click(scenario, "basal:form:save")
            await(scenario, "saved dose") { view(it, "basal:entry:n1") != null }
            scenario.onActivity { activity ->
                assertEquals("16,5 U · ${HistoryEditing.whenText(at, zone)}", text(activity, "basal:form:saved:line:0"))
                // No «Guardar» is left to touch twice.
                assertNull(view(activity, "basal:form:save"))
            }
            awaitOnScreen(scenario, "basal:form:saved")
            click(scenario, "basal:form:again")
            await(scenario, "form again") { view(it, "basal:form:save") != null }
            scenario.onActivity { activity ->
                assertNull(view(activity, "basal:form:saved"))
                // The form that follows is blank: a «Guardar» by mistake notes nothing.
                assertEquals("", (view(activity, "basal:form:units") as EditText).text.toString())
                assertNull(view(activity, "basal:form:prefill"))
            }
            assertEquals(listOf("16.5", "16.5"), stored().doses.map { it.unitsText })
            click(scenario, "basal:form:save")
            await(scenario, "units rejected") { text(it, "basal:form:rejected") == BasalText.rejected(BasalEditing.UNITS_INVALID) }
            assertEquals(2, stored().doses.size)
        }
    }

    /**
     * ADR 0077: a button touched with the finger is thrown away by the repaint its own click causes; the one built in
     * its place shows the press.
     */
    @Test fun aTouchedButtonShowsThePressOnTheScreenBuiltAfterIt() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openBasal(scenario)
            await(scenario, "laid out button") { activity -> view(activity, "basal:form:save")?.let { it.width > 0 } == true }
            scenario.onActivity { activity ->
                val button = requireNotNull(view(activity, "basal:form:save"))
                val now = SystemClock.uptimeMillis()
                listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP).forEach { action ->
                    val event = android.view.MotionEvent.obtain(now, now, action, button.width / 2f, button.height / 2f, 0)
                    button.dispatchTouchEvent(event)
                    event.recycle()
                }
            }
            // Blank units: the click stores nothing and the screen is built again with the cause.
            await(scenario, "units rejected") { text(it, "basal:form:rejected") == BasalText.rejected(BasalEditing.UNITS_INVALID) }
            scenario.onActivity { assertEquals("basal:form:save", org.bolusai.next.ui.PressFeedback.replayedTag) }
        }
    }

    @Test fun theChartDrawsTheLastTwentyFourHoursWithoutTargetLines() {
        val from = at - PresentGlucoseChart.BASAL_WINDOW_MS
        val asked = mutableListOf<Long>()
        MainActivity.dexcomChartReader = { now ->
            asked += now
            GlucoseChartPresentation.Series(from, at, listOf(GlucoseChartPoint(at - 20 * 3_600_000L, 98),
                GlucoseChartPoint(at - 300_000L, 151)), listOf(GlucoseChartGap(at - 20 * 3_600_000L, at - 300_000L)), 0)
        }
        val seed = BasalEvent.Dose("s1", at - 3_600_000L, writer, "16", at - 3_600_000L,
            java.time.Instant.ofEpochMilli(at - 3_600_000L).atZone(zone).toLocalDate().toString())
        seeded = listOf(seed)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openBasal(scenario)
            await(scenario, "laid out plot") { activity -> view(activity, "glucose_chart_plot")?.let { it.width > 0 } == true }
            scenario.onActivity { activity ->
                assertEquals(activity.getString(R.string.glucose_chart_title, 24),
                    (requireNotNull(view(activity, "glucose_chart")) as android.widget.LinearLayout)
                        .getChildAt(0).let { (it as TextView).text.toString() })
                val plot = requireNotNull(view(activity, "glucose_chart_plot"))
                val bitmap = createBitmap(plot.width, plot.height)
                plot.draw(Canvas(bitmap))
                val pixels = IntArray(plot.width * plot.height).also {
                    bitmap.getPixels(it, 0, plot.width, 0, 0, plot.width, plot.height)
                }
                assertTrue(pixels.any { it != 0 })
                assertEquals(BasalText.latest(seed, zone), text(activity, "basal:latest"))
                // The chart sits between the form and the history, as in bolus_ai.
                val content = activity.findViewById<android.widget.LinearLayout>(R.id.screen_content)
                val form = content.indexOfChild(requireNotNull(view(activity, "basal:form")))
                val chart = content.indexOfChild(requireNotNull(view(activity, "glucose_chart")))
                val history = content.indexOfChild(requireNotNull(view(activity, "basal:history")))
                assertTrue(form < chart && chart < history)
            }
        }
        assertTrue(asked.isNotEmpty())
    }

    /** The reading and the 24 h chart are re-read while Basal stays open, never while a field of its form is typed in. */
    @Test fun basalRefreshesTheReadingUnlessAFieldIsBeingTypedIn() {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        MainActivity.dexcomChartReader = { now ->
            asked.incrementAndGet()
            GlucoseChartPresentation.Series(now - PresentGlucoseChart.BASAL_WINDOW_MS, now,
                listOf(GlucoseChartPoint(now - 300_000L, 120)), emptyList(), 0)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openBasal(scenario)
            await(scenario, "first read") { asked.get() > 0 }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            val before = asked.get()
            var started = false
            scenario.onActivity { started = it.refreshDexcomIfShown() }
            assertTrue(started)
            await(scenario, "re-read") { asked.get() > before }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { activity ->
                assertTrue(requireNotNull(view(activity, "basal:form:units")).requestFocus())
                // A tick while typing starts nothing, so no repaint takes the keyboard away.
                assertEquals(false, activity.refreshDexcomIfShown())
            }
            type(scenario, "basal:form:units", "12")
            scenario.onActivity { activity ->
                assertEquals("12", (view(activity, "basal:form:units") as EditText).text.toString())
            }
        }
    }

    private fun day(offset: Long) = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate().plusDays(offset)
    private fun instant(offset: Long, hour: Int) = day(offset).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    /**
     * ADR 0049 on the device: «Glucosa al levantarme» starts from the latest reading and stores it as Dexcom, and
     * «Evaluar (7 días)» compares the days around the change with the injected nights.
     */
    @Test fun aWakeCheckInIsSavedAndTheChangeIsEvaluated() {
        MainActivity.dexcomPresentationReader = {
            LatestReadingPresentation.Reading(112, at - 7 * 60_000L, 7 * 60_000L, at - 7 * 60_000L + 3_000L,
                ApprovedPermissionSet("synthetic-policy", "c".repeat(64)), "ab12cd34", "SYNTHETIC_TREND")
        }
        seeded = listOf(BasalEvent.Dose("d1", instant(-12, 22), writer, "18", instant(-12, 22), day(-12).toString()),
            BasalEvent.Dose("d2", instant(-5, 22), writer, "20", instant(-5, 22), day(-5).toString())) +
            (-12L..-1L).map { offset ->
                BasalEvent.CheckIn("c$offset", instant(offset, 7), writer, if (offset < -5) "150" else "110",
                    instant(offset, 7), day(offset).toString(), BasalEvent.CheckIn.SOURCE_MANUAL)
            }
        val asked = mutableListOf<Pair<Long, Long>>()
        MainActivity.basalNightsReader = { now, window ->
            asked += now to window
            GlucoseChartPresentation.Series(now - window, now, listOf(GlucoseChartPoint(instant(-3, 3), 64)), emptyList(), 0)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openBasal(scenario)
            await(scenario, "prefilled check-in") { (view(it, "basal:wake:value") as? EditText)?.text?.toString() == "112" }
            scenario.onActivity { activity ->
                // ADR 0104: the time starts as now; the reading keeps its own instant when stored.
                assertEquals(HistoryEditing.whenText(at, zone),
                    (view(activity, "basal:wake:when") as EditText).text.toString())
                assertTrue(text(activity, "basal:wake:source").orEmpty().contains("(hace 7 min)"))
            }
            click(scenario, "basal:wake:save")
            await(scenario, "saved check-in") { view(it, "basal:wake:saved") != null }
            awaitOnScreen(scenario, "basal:wake:saved")
            val wake = stored().wakeByDate.getValue(day(0).toString())
            assertEquals(listOf("112", BasalEvent.CheckIn.SOURCE_DEXCOM, (at - 7 * 60_000L).toString()),
                listOf(wake.mgDlText, wake.source, wake.measuredAtEpochMs.toString()))
            scenario.onActivity { activity ->
                assertTrue(text(activity, "basal:wake:saved:line:0").orEmpty().startsWith("112 mg/dL · "))
                assertNull(view(activity, "basal:wake:save"))
            }
            click(scenario, "basal:wake:again")
            await(scenario, "check-in form again") {
                text(it, "basal:wake:latest").orEmpty().startsWith("Último despertar: 112 mg/dL")
            }

            // ADR 0109: a second «Guardar» the same day asks; keeping leaves the first, replacing is explicit.
            fun todays() = stored().checkIns.filter { it.checkInDate == day(0).toString() }.map { it.mgDlText }
            val later = "108"
            scenario.onActivity { (requireNotNull(view(it, "basal:wake:value")) as EditText).setText(later) }
            click(scenario, "basal:wake:save")
            answerDialog("Ese día ya tiene glucosa", org.bolusai.next.ui.BasalText.KEEP_WAKE)
            assertEquals(listOf("112"), todays())
            click(scenario, "basal:wake:save")
            answerDialog("Ese día ya tiene glucosa", org.bolusai.next.ui.BasalText.REPLACE_WAKE)
            await(scenario, "replaced check-in") { todays() == listOf("112", "108") }

            click(scenario, "basal:impact:evaluate:7")
            await(scenario, "evaluated change") { text(it, "basal:impact:line:0") == "Mejoría" }
            scenario.onActivity { activity ->
                assertEquals("Bajó la inestabilidad (1 → 0).", text(activity, "basal:impact:line:1"))
                assertTrue(text(activity, "basal:impact:line:4").orEmpty().endsWith("1 noche con hipo (< 70)"))
                // «Impacto cambios» sits after the chart and before the history.
                val content = activity.findViewById<android.widget.LinearLayout>(R.id.screen_content)
                val wakeCard = content.indexOfChild(requireNotNull(view(activity, "basal:wake")))
                val impact = content.indexOfChild(requireNotNull(view(activity, "basal:impact")))
                val history = content.indexOfChild(requireNotNull(view(activity, "basal:history")))
                assertTrue(wakeCard < impact && impact < history)
            }
        }
        // The nights are read from 00:00 of the first day before the change; the read before it is the one of
        // «Estado basal» and the 14-day history (ADR 0054).
        assertEquals(at to at - day(-12).atStartOfDay(zone).toInstant().toEpochMilli(), asked.last())
        assertEquals(2, asked.size)
    }

    /**
     * ADR 0104 on the device: the box of «Anotar basal» starts unticked; ticked, one «Guardar» notes the dose and the
     * Dexcom reading of its time as the waking glucose, and the box stays as it was left.
     */
    @Test fun oneSaveNotesTheDoseAndTheWakingGlucose() {
        val choice = org.bolusai.next.basal.VolatileBasalWakeChoice()
        MainActivity.basalWakeChoiceFactory = { choice }
        MainActivity.basalNightsReader = { end, window ->
            GlucoseChartPresentation.Series(end - window, end, listOf(GlucoseChartPoint(at - 4 * 60_000L, 112)), emptyList(), 0)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openBasal(scenario)
            scenario.onActivity { activity ->
                assertEquals(false, (view(activity, "basal:form:wake") as android.widget.CheckBox).isChecked)
                assertNull(view(activity, "basal:form:wake:line"))
            }
            // A box has no click listener, so performClick() answers false: tick it as a touch does.
            scenario.onActivity { (view(it, "basal:form:wake") as android.widget.CheckBox).isChecked = true }
            await(scenario, "reading of the dose time") {
                text(it, "basal:form:wake:line") == "Se anotará 112 mg/dL. Lectura Dexcom de las " +
                    "${java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(java.time.Instant.ofEpochMilli(at - 4 * 60_000L).atZone(zone))} (hace 4 min)."
            }
            assertTrue(choice.read())
            type(scenario, "basal:form:units", "18")
            click(scenario, "basal:form:save")
            await(scenario, "saved dose and waking glucose") {
                view(it, "basal:form:saved") != null &&
                    text(it, "basal:form:saved:line:1").orEmpty().startsWith("Glucosa al levantarme guardada: 112 mg/dL")
            }
            assertEquals(listOf("18"), stored().doses.map { it.unitsText })
            val wake = stored().wakeByDate.getValue(day(0).toString())
            assertEquals(listOf("112", BasalEvent.CheckIn.SOURCE_DEXCOM, (at - 4 * 60_000L).toString()),
                listOf(wake.mgDlText, wake.source, wake.measuredAtEpochMs.toString()))
            click(scenario, "basal:form:again")
            await(scenario, "form again") { view(it, "basal:form:wake") != null }
            scenario.onActivity { activity ->
                assertTrue((view(activity, "basal:form:wake") as android.widget.CheckBox).isChecked)
                // The day has its waking glucose now: a second dose would not note another.
                assertEquals("Ese día ya tiene glucosa al levantarme (112 mg/dL): no se anota otra.",
                    text(activity, "basal:form:wake:line"))
            }
        }
    }

    /** Without the local Dexcom log the nights are unknown, so nothing is compared. */
    @Test fun withoutTheDexcomLogTheImpactSaysWhyNotNoHypo() {
        seeded = listOf(BasalEvent.Dose("d1", instant(-12, 22), writer, "18", instant(-12, 22), day(-12).toString()),
            BasalEvent.Dose("d2", instant(-5, 22), writer, "20", instant(-5, 22), day(-5).toString()))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openBasal(scenario)
            click(scenario, "basal:impact:evaluate:14")
            await(scenario, "nights unavailable") {
                text(it, "basal:impact:line:0")?.startsWith("No se pueden leer las noches de Dexcom") == true
            }
        }
    }

    @Test fun withoutAnInjectedLogBasalIsUnknownNotEmpty() {
        MainActivity.basalLogFactory = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click(scenario, "tab:/menu")
            click(scenario, "link:/basal")
            await(scenario, "unavailable log") { view(it, "basal:state") != null }
            scenario.onActivity { activity ->
                assertEquals(BasalText.unavailable("basal_log.unavailable_in_instrumentation"), text(activity, "basal:state"))
                // The chart says why it has nothing: the real Dexcom log is denied during instrumentation.
                assertNull(view(activity, "glucose_chart_plot"))
            }
        }
    }
}
