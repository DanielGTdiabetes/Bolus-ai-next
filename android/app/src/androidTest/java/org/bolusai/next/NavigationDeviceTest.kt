package org.bolusai.next

import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.LayoutInflater
import android.view.WindowManager
import android.view.ViewTreeObserver
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.createBitmap
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.next.application.ReadOverview
import org.bolusai.next.glucose.PendingDexcomSource
import org.bolusai.next.glucose.ReadLocalGlucoseStatus
import org.bolusai.next.navigation.Destination
import org.bolusai.next.ui.ScreenRenderer
import org.bolusai.next.ui.SettingsSection
import org.bolusai.next.meals.SqliteMealRepository
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Only Next's own view tree is read or captured. No device screenshots or logcat. */
@RunWith(AndroidJUnit4::class)
class NavigationDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun launch(): ActivityScenario<MainActivity> {
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        // Settings → Cálculo reads the clinical profile; keep it in memory, never the app's file.
        MainActivity.profileRepositoryFactory = { org.bolusai.next.profile.SqliteClinicalProfileRepository(it, null) }
        // Diagnóstico reads the Dexcom log (ADR 0021); the visit of every destination uses a synthetic one.
        MainActivity.dexcomLogReader = { emptyDexcomLog }
        return ActivityScenario.launch(MainActivity::class.java).also { scenario ->
            scenario.onActivity { activity ->
                // Test window only: no device settings, keyguard dismissal or production behavior change.
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (Build.VERSION.SDK_INT >= 27) {
                    activity.setShowWhenLocked(true)
                    activity.setTurnScreenOn(true)
                }
            }
            awaitLayout(scenario)
        }
    }

    @After fun clearTestStorageFactory() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.dexcomLogReader = null
    }

    private fun views(root: View): List<View> = listOf(root) + if (root is ViewGroup) {
        (0 until root.childCount).flatMap { views(root.getChildAt(it)) }
    } else emptyList()

    private fun awaitLayout(scenario: ActivityScenario<MainActivity>) {
        val drawn = CountDownLatch(1)
        var pendingRoot: View? = null
        var pendingListener: ViewTreeObserver.OnPreDrawListener? = null
        var unstableControls = emptyList<String>()
        var drawnFrames = 0
        scenario.onActivity { activity ->
            activity.findViewById<View>(R.id.app_shell).apply {
                val root = this
                var stableFrames = 0
                val listener = object : ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        drawnFrames++
                        // The test result container intentionally has no children or height before a calculation.
                        // Neither does the place of the folded sections of Bolo, whose children are gone (ADR 0126).
                        // Empty structural containers are not visible controls; all actual controls still need layout.
                        val unstable = views(root).filter { it.isShown && (it !is ViewGroup || it.children.any(View::isShown)) }.filter {
                            !it.isLaidOut || it.isLayoutRequested || it.width <= 0 || it.height <= 0
                        }
                        unstableControls = unstable.map { "${it.javaClass.simpleName}:${it.tag}:${it.width}x${it.height}:requested=${it.isLayoutRequested}" }
                        val ready = unstable.isEmpty()
                        stableFrames = if (ready) stableFrames + 1 else 0
                        if (stableFrames >= 2) {
                            viewTreeObserver.removeOnPreDrawListener(this)
                            // Release after traversal, not from inside a frame that is still drawing.
                            post { drawn.countDown() }
                        } else {
                            postInvalidateOnAnimation()
                        }
                        return true
                    }
                }
                pendingRoot = root
                pendingListener = listener
                viewTreeObserver.addOnPreDrawListener(listener)
                postInvalidateOnAnimation()
            }
        }
        val completed = drawn.await(5, TimeUnit.SECONDS)
        scenario.onActivity { pendingRoot?.viewTreeObserver?.removeOnPreDrawListener(pendingListener) }
        val root = pendingRoot
        assertTrue("Next did not finish laying out and drawing its visible controls: frames=$drawnFrames, " +
            "attached=${root?.isAttachedToWindow}, shown=${root?.isShown}, display=${root?.display?.state}, $unstableControls", completed)
        instrumentation.waitForIdleSync()
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        awaitLayout(scenario)
        scenario.onActivity { activity ->
            val view = activity.findViewById<View>(R.id.app_shell).findViewWithTag<View>(tag)
            assertNotNull("Missing control $tag", view)
            assertTrue("Disabled navigation $tag", view.isEnabled)
            view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height), true)
        }
        awaitLayout(scenario)
        scenario.onActivity { activity ->
            val view = activity.findViewById<View>(R.id.app_shell).findViewWithTag<View>(tag)
            assertTrue("Navigation not visible $tag", view.getGlobalVisibleRect(Rect()))
            assertTrue(view.performClick())
        }
        awaitLayout(scenario)
    }

    private fun assertRoute(scenario: ActivityScenario<MainActivity>, destination: Destination) {
        awaitLayout(scenario)
        scenario.onActivity { activity ->
            assertEquals(destination.route, activity.findViewById<TextView>(R.id.screen_title).tag)
            val root = activity.findViewById<View>(R.id.app_shell)
            val selected = views(activity.findViewById(R.id.bottom_navigation)).filter { it.isSelected }
            assertEquals(listOf("tab:${destination.tab.route}"), selected.map { it.tag })
            views(root).filter { it.tag?.toString()?.startsWith("blocked:") == true }.forEach {
                assertFalse("Operation became enabled: ${it.tag}", it.isEnabled)
                assertFalse("Operation has a click handler: ${it.tag}", it.hasOnClickListeners())
            }
            // ADR 0024 and 0034: the only editable fields of the navigation shell are the test calculation inputs of Bolo,
            // the settings form of Settings → Cálculo, the meal forms of Mis platos and Comidas and the search and grams
            // of Base de alimentos (ADR 0044) and the basal form of Basal (ADR 0046).
            val fields = views(root).filter { it is android.widget.EditText }
            assertTrue("Unexpected editable field in ${destination.route}: ${fields.map { it.tag }}", fields.all {
                val tag = it.tag?.toString().orEmpty()
                (destination == Destination.BOLUS && tag.startsWith("test_calc:")) ||
                    // ADR 0125: the typed numbers of «Calculadora de emergencia».
                    (destination == Destination.MANUAL && tag.startsWith("emergency:")) ||
                    (destination == Destination.SETTINGS && tag.startsWith("profile:")) ||
                    (destination in listOf(Destination.FAVORITES, Destination.MEALS) && tag.startsWith("meal:")) ||
                    (destination == Destination.FOODS && tag.startsWith("foods:")) ||
                    // ADR 0051 and ADR 0052: the reminder time of Basal and the form of Suministros.
                    (destination == Destination.BASAL && (tag.startsWith("basal:") || tag.startsWith("reminder:"))) ||
                    (destination == Destination.SUPPLIES && tag.startsWith("supplies:")) ||
                    // ADR 0053: the preferences of the glucose alerts, in Ajustes → Avisos since 2026-12-05.
                    (destination == Destination.SETTINGS && tag.startsWith("alerts:form:")) ||
                    // ADR 0092: the address and the secret of Ajustes → Nightscout.
                    (destination == Destination.SETTINGS && tag.startsWith("nightscout:")) ||
                    // ADR 0060: the limits of «Estadísticas».
                    (destination == Destination.STATISTICS && tag.startsWith("stats:form:")) ||
                    // ADR 0094: the note that goes with the plate photo of Escanear.
                    (destination == Destination.SCAN && tag == "photo:note") ||
                    // ADR 0117: the number of a barcode typed by hand in Escanear.
                    (destination == Destination.SCAN && tag == "product:number") ||
                    // ADR 0061: the time of the notice and the declared rules of the events of the morning summary.
                    (destination == Destination.MORNING && tag in setOf("morning:time", "morning:hypo_mg_dl",
                        "morning:hypo_readings", "morning:hyper_mg_dl", "morning:hyper_readings"))
            })
        }
    }

    @Test fun everyDestinationIsReachableThroughVisibleControlsAndKeepsSafetyBanner() {
        launch().use { scenario ->
            val queue = ArrayDeque<List<String>>()
            Destination.primary.forEach { queue.add(listOf("tab:${it.route}")) }
            val visited = mutableSetOf<String>()
            while (queue.isNotEmpty()) {
                val path = queue.removeFirst()
                click(scenario, "tab:/")
                path.forEach { click(scenario, it) }
                var route = ""
                var links = emptyList<String>()
                scenario.onActivity { activity ->
                    route = activity.findViewById<TextView>(R.id.screen_title).tag as String
                    links = views(activity.findViewById(R.id.screen_content)).mapNotNull { it.tag as? String }
                        .filter { it.startsWith("link:") }.distinct()
                }
                if (!visited.add(route)) continue
                assertRoute(scenario, Destination.entries.single { it.route == route })
                links.filter { it.removePrefix("link:") !in visited }.forEach { queue.add(path + it) }
            }
            assertEquals(Destination.entries.map { it.route }.toSet(), visited)
        }
    }

    @Test fun bolusAndEmergencyShowNoBlockedButtonsNorBlockingCodes() {
        launch().use { scenario ->
            // ADR 0077: «Sin conexión», a copy of the emergency calculator behind «Centro móvil», is gone.
            val paths = listOf(listOf("tab:/bolus"), listOf("tab:/menu", "link:/manual"))
            paths.forEach { path ->
                path.forEach { click(scenario, it) }
                scenario.onActivity { activity ->
                    val root = activity.findViewById<View>(R.id.app_shell)
                    // Owner decision 2026-12-03: Bolo has no blocked buttons.
                    listOf("blocked:calculate", "blocked:confirm").forEach { assertNull(root.findViewWithTag<View>(it)) }
                }
                // Owner decision 2026-12-05 (ADR 0056): the blocking codes live in Diagnóstico, not in Bolo.
                scenario.onActivity { activity ->
                    val root = activity.findViewById<View>(R.id.app_shell)
                    assertNull(root.findViewWithTag<View>("details"))
                    assertNull(root.findViewWithTag<View>("blocking_codes"))
                }
            }
        }
    }

    @Test fun bolusLinksToSavedDishesAndManualDraftsWithoutEnablingCalculation() {
        launch().use { scenario ->
            click(scenario, "tab:/bolus")
            scenario.onActivity { activity ->
                val root = activity.findViewById<View>(R.id.screen_content)
                assertNotNull(root.findViewWithTag<View>("link:/favorites"))
                assertNotNull(root.findViewWithTag<View>("link:native/meals"))
            }
            click(scenario, "link:/favorites")
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<View>(R.id.screen_content)
                    .findViewWithTag<Button>("meal:new").isEnabled)
            }
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            instrumentation.waitForIdleSync()
            click(scenario, "link:native/meals")
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<View>(R.id.screen_content)
                    .findViewWithTag<Button>("meal:new").isEnabled)
            }
            // ADR 0034: the meal form is editable where it appears, and only its own fields are.
            click(scenario, "meal:new")
            assertRoute(scenario, Destination.MEALS)
            scenario.onActivity { activity ->
                assertNotNull(activity.findViewById<View>(R.id.screen_content).findViewWithTag<View>("meal:carbs"))
            }
        }
    }

    @Test fun recreationPreservesChildSettingsSelectionAndBackReturnsToCaller() {
        launch().use { scenario ->
            click(scenario, "tab:/menu")
            click(scenario, "link:/settings")
            click(scenario, "settings:CALCULATION")
            scenario.recreate()
            instrumentation.waitForIdleSync()
            assertRoute(scenario, Destination.SETTINGS)
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<View>(R.id.app_shell)
                    .findViewWithTag<View>("settings:CALCULATION").isSelected)
                activity.onBackPressedDispatcher.onBackPressed()
            }
            instrumentation.waitForIdleSync()
            assertRoute(scenario, Destination.MORE)
            scenario.onActivity { it.findViewById<Button>(R.id.back_button).performClick() }
            instrumentation.waitForIdleSync()
            assertRoute(scenario, Destination.HOME)
        }
    }

    @Test fun everySettingsSectionShowsExplicitPendingState() {
        launch().use { scenario ->
            click(scenario, "tab:/menu")
            click(scenario, "link:/settings")
            SettingsSection.entries.forEach { section ->
                click(scenario, "settings:${section.name}")
                scenario.onActivity { activity ->
                    val root = activity.findViewById<View>(R.id.app_shell)
                    assertTrue(root.findViewWithTag<View>("settings:${section.name}").isSelected)
                    val generic = views(root).filterIsInstance<TextView>().any {
                        it.text.toString() == activity.getString(R.string.settings_detail)
                    }
                    // Cálculo holds the editable local profile (ADR 0013, section 19): the generic line would be false there.
                    if (section == SettingsSection.CALCULATION) {
                        assertFalse(generic)
                        assertNotNull(root.findViewWithTag<View>("profile:title"))
                    } else if (section == SettingsSection.APPEARANCE) {
                        // ADR 0058: the theme form works; «Guardar» waits for a change.
                        assertFalse(generic)
                        assertTrue(root.findViewWithTag<View>("appearance:${org.bolusai.next.ui.ThemePreference.read(activity).name}").isSelected)
                        assertFalse(root.findViewWithTag<View>("appearance:save").isEnabled)
                    } else if (section == SettingsSection.LOCK_SCREEN) {
                        // ADR 0132: the form of the lock screen works; «Guardar» waits for a change.
                        assertFalse(generic)
                        assertNotNull(root.findViewWithTag<View>("lock_screen:put"))
                        assertFalse(root.findViewWithTag<View>("lock_screen:save").isEnabled)
                    } else if (section == SettingsSection.ANALYSIS) {
                        // ADR 0059: «Comprobar ISF» works there; nothing is run until its button is pressed.
                        assertFalse(generic)
                        assertTrue(root.findViewWithTag<View>("isf_check:run").isEnabled)
                        assertNull(root.findViewWithTag<View>("isf_check:result"))
                    } else if (section == SettingsSection.ALERTS) {
                        // Owner decision 2026-12-05: the form of the glucose alerts lives here, not in Compañero.
                        assertFalse(generic)
                        assertNotNull(root.findViewWithTag<View>("alerts:form:save"))
                    } else if (section == SettingsSection.VISION) {
                        // ADR 0062: the form of the plate photo provider lives here.
                        assertFalse(generic)
                        assertNotNull(root.findViewWithTag<View>("photo:settings:model"))
                    } else if (section == SettingsSection.DATA) {
                        // ADR 0070: the local copy and its restore live here.
                        assertFalse(generic)
                        assertNotNull(root.findViewWithTag<View>("backup:export"))
                    } else if (section == SettingsSection.NIGHTSCOUT) {
                        // ADR 0092: the Nightscout form of the external writes lives here.
                        assertFalse(generic)
                        assertNotNull(root.findViewWithTag<View>("nightscout:about"))
                    } else if (section == SettingsSection.DEXCOM) {
                        // ADR 0092: below the reading state, the notes Next writes in the Dexcom app.
                        assertFalse(generic)
                        assertNotNull(root.findViewWithTag<View>("dexcom_writes:about"))
                    } else {
                        assertTrue(section.name, generic)
                    }
                }
            }
        }
    }

    @Test fun networkLinkIsOffAndColdEntryContainsOnlyUnavailableData() {
        val context = instrumentation.targetContext
        // ADR 0032: the Internet permission exists for the MyFitnessPal link alone, and that link is off here.
        assertEquals(PackageManager.PERMISSION_GRANTED,
            context.packageManager.checkPermission("android.permission.INTERNET", context.packageName))
        assertEquals(false, MainActivity.mfpSwitch(context).enabled)
        launch().use { scenario ->
            assertRoute(scenario, Destination.HOME)
            scenario.onActivity { activity ->
                val strings = views(activity.findViewById(R.id.screen_content)).filterIsInstance<TextView>().map { it.text.toString() }
                assertTrue(strings.contains(activity.getString(R.string.glucose_absent)))
                // ADR 0036: without a readable dose ledger nothing is shown as a value, and never as zero.
                val root = activity.findViewById<View>(R.id.screen_content)
                listOf("home:iob", "home:cob", "home:last_bolus").forEach { tag ->
                    assertEquals(tag, org.bolusai.next.ui.HomeSummaryText.NO_DATA,
                        root.findViewWithTag<TextView>(tag).text.toString())
                }
                assertTrue(strings.any { org.bolusai.insulin.DoseLedgerCodes.UNAVAILABLE_IN_INSTRUMENTATION in it })
                assertFalse(strings.any { it.startsWith("0") })
                assertTrue(strings.contains(activity.getString(R.string.glucose_metadata)))
            }
        }
    }

    @Test fun captureAppOnlyReviewImagesAndVerifyNarrowLargeTextLayout() {
        launch().use { scenario ->
            listOf("home" to "tab:/", "bolus" to "tab:/bolus", "more" to "tab:/menu").forEach { (name, tag) ->
                click(scenario, tag)
                scenario.onActivity { activity ->
                    val root = activity.findViewById<View>(R.id.app_shell)
                    assertTrue(root.width > 0 && root.height > 0)
                    saveImage(root, File(activity.filesDir, "ui-review/$name.png"))
                    // The whole scrolled content, for reviewing the design of a long screen.
                    saveImage(activity.findViewById(R.id.screen_content), File(activity.filesDir, "ui-review/$name-full.png"))
                    val bar = activity.findViewById<LinearLayout>(R.id.bottom_navigation)
                    assertTrue(bar.height > 0)
                    views(bar).filterIsInstance<Button>().forEach {
                        assertTrue("${it.tag}: width=${it.width}, density=${activity.resources.displayMetrics.density}",
                            it.width >= (48 * activity.resources.displayMetrics.density).toInt())
                    }
                }
            }
            scenario.onActivity { activity ->
                val configuration = Configuration(activity.resources.configuration).apply { fontScale = 1.8f }
                val largeContext = activity.createConfigurationContext(configuration)
                val panel = LinearLayout(largeContext).apply { orientation = LinearLayout.VERTICAL }
                ScreenRenderer(largeContext, panel, {}, {}).render(Destination.HOME,
                    ReadOverview(ReadLocalGlucoseStatus(PendingDexcomSource)).execute(), SettingsSection.NIGHTSCOUT)
                val width = (320 * largeContext.resources.displayMetrics.density).toInt()
                panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                panel.layout(0, 0, width, panel.measuredHeight)
                views(panel).filterIsInstance<TextView>().forEach { view ->
                    assertTrue("Text has no width", view.width > 0)
                    val layout = view.layout
                    assertTrue("Text clipped vertically", layout.height <= view.height - view.compoundPaddingTop - view.compoundPaddingBottom)
                    for (line in 0 until layout.lineCount) {
                        assertEquals("Text ellipsized", 0, layout.getEllipsisCount(line))
                    }
                }
                saveImage(panel, File(activity.filesDir, "ui-review/home-large-text.png"))
                // Measure complete shells without changing the phone's font or orientation settings.
                listOf(Triple(320, 640, 1.8f), Triple(640, 360, 1f)).forEach { (widthDp, heightDp, scale) ->
                    val config = Configuration(activity.resources.configuration).apply { fontScale = scale }
                    val shellContext = activity.createConfigurationContext(config)
                    val shell = LayoutInflater.from(shellContext).inflate(R.layout.activity_main, null) as LinearLayout
                    shell.findViewById<TextView>(R.id.screen_title).setText(R.string.home)
                    val shellRenderer = ScreenRenderer(shellContext, shell.findViewById(R.id.screen_content), {}, {})
                    shellRenderer.render(Destination.HOME,
                        ReadOverview(ReadLocalGlucoseStatus(PendingDexcomSource)).execute(), SettingsSection.NIGHTSCOUT)
                    Destination.primary.forEach {
                        shellRenderer.addTab(shell.findViewById(R.id.bottom_navigation), it, it == Destination.HOME) {}
                    }
                    val density = shellContext.resources.displayMetrics.density
                    val shellWidth = (widthDp * density).toInt()
                    val shellHeight = (heightDp * density).toInt()
                    shell.measure(View.MeasureSpec.makeMeasureSpec(shellWidth, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(shellHeight, View.MeasureSpec.EXACTLY))
                    shell.layout(0, 0, shellWidth, shellHeight)
                    assertTrue(shell.findViewById<View>(R.id.screen_scroll).height > 0)
                    val navigation = shell.findViewById<LinearLayout>(R.id.bottom_navigation)
                    assertTrue(navigation.bottom <= shellHeight)
                    views(navigation).filterIsInstance<Button>().forEach { tab ->
                        assertTrue(tab.width >= (48 * density).toInt())
                        assertTrue(tab.layout.height <= tab.height - tab.compoundPaddingTop - tab.compoundPaddingBottom)
                        // ADR 0100: the icon is a drawable over the label, so the label is one line of its own.
                        assertEquals("Navigation labels must not split within a word", 1, tab.layout.lineCount)
                    }
                    saveImage(shell, File(activity.filesDir, "ui-review/shell-$widthDp.png"))
                }
            }
        }
    }

    private fun saveImage(view: View, file: File) {
        val bitmap = createBitmap(view.width, view.height)
        val canvas = Canvas(bitmap)
        canvas.drawColor(view.context.getColor(R.color.page_background))
        view.draw(canvas)
        check(file.parentFile!!.mkdirs() || file.parentFile!!.isDirectory)
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }
}
