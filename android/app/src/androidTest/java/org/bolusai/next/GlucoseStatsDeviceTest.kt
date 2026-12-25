package org.bolusai.next

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.dexcomg7.GlucoseChartGap
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.GlucoseStatsWindow
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.stats.StatsRangeRead
import org.bolusai.next.stats.StatsRangeValues
import org.bolusai.next.stats.VolatileStatsRange
import org.bolusai.next.ui.RangeBarData
import org.bolusai.next.ui.RangeBarPart
import org.bolusai.next.ui.RangeLook
import org.bolusai.next.ui.RangeShareBar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR 0060 on the device: «Estadísticas» from «Más», with injected readings and a volatile store of the limits. The
 * app's own Dexcom log and stored limits are never opened. ADR 0119: the further figures, the bar and the blocks.
 */
@RunWith(AndroidJUnit4::class)
class GlucoseStatsDeviceTest {
    private val at = java.time.LocalDate.of(2026, 10, 12).atTime(12, 0)
        .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val day = GlucoseStatsWindow.DAY.windowMs
    private val limits = VolatileStatsRange()
    private val asked = mutableListOf<Long>()

    @Before fun isolate() {
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { SqliteClinicalProfileRepository(it, null) }
        MainActivity.dexcomPresentationReader = { LatestReadingPresentation.NoReading(NoReadingCause.NO_READING_RECORDED, null) }
        MainActivity.statsRangeFactory = { limits }
        MainActivity.glucoseStatsReader = { now, window ->
            asked += window
            GlucoseChartPresentation.Series(now - window, now, listOf(GlucoseChartPoint(now - 600_000L, 60),
                GlucoseChartPoint(now - 300_000L, 150), GlucoseChartPoint(now, 260)),
                listOf(GlucoseChartGap(now - window, now - 600_000L)), 1)
        }
        MainActivity.clock = { at }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.dexcomPresentationReader = null
        MainActivity.statsRangeFactory = null
        MainActivity.glucoseStatsReader = null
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
        fail("Missing statistics state: $what")
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { assertTrue(requireNotNull(view(it, tag)).performClick()) }
    }

    private fun type(scenario: ActivityScenario<MainActivity>, tag: String, value: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { (requireNotNull(view(it, tag)) as EditText).setText(value) }
    }

    private fun openStatistics(scenario: ActivityScenario<MainActivity>) {
        click(scenario, "tab:/menu")
        click(scenario, "link:native/stats")
        await(scenario, "Estadísticas") { view(it, "stats:figures") != null && view(it, "stats:form") != null }
    }

    @Test fun theFiguresNeedNoLimitButTheShareWaitsForTheDeclaredRange() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openStatistics(scenario)
            scenario.onActivity { activity ->
                assertEquals("Media: 157 mg/dL", text(activity, "stats:mean"))
                assertEquals("Mínima: 60 mg/dL · Máxima: 260 mg/dL", text(activity, "stats:extremes"))
                assertEquals("Tiempo en rango: sin rango declarado; escríbelo abajo.", text(activity, "stats:in_range"))
                assertTrue(text(activity, "stats:coverage").orEmpty().startsWith("Cobertura: "))
                assertNotNull(view(activity, "stats:excluded"))
                // No default limits in the form.
                listOf("stats:form:low", "stats:form:high", "stats:form:very_high").forEach {
                    assertEquals("", (view(activity, it) as EditText).text.toString())
                }
            }
            type(scenario, "stats:form:low", "70")
            type(scenario, "stats:form:high", "180")
            type(scenario, "stats:form:very_high", "250")
            click(scenario, "stats:form:save")
            await(scenario, "saved") { view(it, "stats:form:saved") != null }
            scenario.onActivity { activity ->
                assertEquals("Tiempo en rango (70–180 mg/dL): 33,3 % (1 de 3 lecturas), sobre las lecturas que hay, no " +
                    "sobre todo el periodo", text(activity, "stats:in_range"))
                assertEquals("Por debajo de 70 mg/dL: 1 lectura", text(activity, "stats:below"))
                assertEquals("Por encima de 250 mg/dL: 1 lectura", text(activity, "stats:very_high"))
            }
            assertEquals(StatsRangeRead.Read(StatsRangeValues(70, 180, 250)), limits.read())
        }
    }

    @Test fun aReversedRangeIsRejectedAndNothingIsStored() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openStatistics(scenario)
            type(scenario, "stats:form:low", "180")
            type(scenario, "stats:form:high", "70")
            click(scenario, "stats:form:save")
            await(scenario, "rejected") { view(it, "stats:form:rejected") != null }
            scenario.onActivity { assertNull(view(it, "stats:form:saved")) }
        }
        assertEquals(StatsRangeRead.Read(StatsRangeValues.NONE), limits.read())
    }

    @Test fun eachPeriodReadsItsOwnReadingsAndAnUnreadableLogShowsItsCause() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openStatistics(scenario)
            click(scenario, "stats:window:WEEK")
            await(scenario, "week") { it.findViewById<View>(R.id.app_shell).findViewWithTag<View>("stats:window:WEEK").isSelected }
        }
        assertEquals(listOf(day, GlucoseStatsWindow.WEEK.windowMs), asked.distinct())
        MainActivity.glucoseStatsReader = { _, _ ->
            GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "dexcom_observation.corrupt_storage")
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openStatistics(scenario)
            scenario.onActivity { activity ->
                assertTrue(text(activity, "stats:unavailable").orEmpty().contains("dexcom_observation.corrupt_storage"))
                assertNull(view(activity, "stats:mean"))
            }
        }
    }

    @Test fun theBarAndTheBlocksFollowTheDeclaredRange() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openStatistics(scenario)
            scenario.onActivity { activity ->
                // 54 mg/dL is a definition: its figure needs no limit, the bar does.
                assertEquals("Por debajo de 54 mg/dL: 0,0 % (0 de 3 lecturas)", text(activity, "stats:below_54"))
                assertNull(view(activity, "stats:bar"))
                assertEquals("En rango y por debajo del rango: sin rango declarado; escríbelo abajo.", text(activity, "stats:blocks:note"))
                assertEquals("Media: 157 mg/dL", text(activity, "stats:block:MORNING:mean"))
                assertNull(view(activity, "stats:block:MORNING:in_range"))
                assertEquals("Sin lecturas de Dexcom.", text(activity, "stats:block:NIGHT:empty"))
                assertNull(view(activity, "stats:block:NIGHT:mean"))
                assertEquals("De 0 a 6 horas", view(activity, "stats:block:NIGHT:title")?.contentDescription)
                assertTrue(text(activity, "stats:gmi").orEmpty().endsWith("este periodo es de 24 h."))
            }
            type(scenario, "stats:form:low", "70")
            type(scenario, "stats:form:high", "180")
            click(scenario, "stats:form:save")
            await(scenario, "the bar laid out") { (view(it, "stats:bar")?.width ?: 0) > 0 }
            scenario.onActivity { activity ->
                assertEquals("Reparto de las lecturas en mg/dL: menos de 54, 0,0 %; de 54 a 69, 33,3 %; de 70 a 180, 33,3 %; " +
                    "más de 180, 33,3 %.", view(activity, "stats:bar")?.contentDescription)
                assertTrue(text(activity, "stats:bar:legend").orEmpty().replace('\u00A0', ' ').contains("70–180: 33,3 %"))
                assertNull(view(activity, "stats:blocks:note"))
                assertEquals("En rango: 33,3 % · Por encima: 33,3 %", text(activity, "stats:block:MORNING:in_range"))
                assertEquals("Por debajo de 70 mg/dL: 33,3 % (1 lectura)", text(activity, "stats:block:MORNING:below"))
                assertNotNull(view(activity, "stats:block:MORNING:bar"))
                assertNull(view(activity, "stats:block:NIGHT:bar"))
            }
        }
    }

    @Test fun theEstimatedHbA1cAppearsWithASufficientFortnight() {
        MainActivity.glucoseStatsReader = { now, window ->
            GlucoseChartPresentation.Series(now - window, now, listOf(GlucoseChartPoint(now - 300_000L, 140),
                GlucoseChartPoint(now, 160)), emptyList(), 0)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openStatistics(scenario)
            click(scenario, "stats:window:TWO_WEEKS")
            await(scenario, "fortnight") { text(it, "stats:gmi") == "HbA1c estimada (GMI): 6,9 %" }
            scenario.onActivity {
                assertEquals("Variabilidad (CV): 9,4 % (referencia: 36 % o menos)", text(it, "stats:variability"))
            }
        }
    }

    @Test fun theBarIsDrawnInTheColoursOfEachTheme() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
            val configuration = Configuration(base.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
            }
            val context: Context = ContextThemeWrapper(base.createConfigurationContext(configuration), R.style.Theme_BolusAiNext)
            val looks = RangeLook.entries
            val bitmap = createBitmap(1_000, 40)
            RangeShareBar(context).apply {
                show(RangeBarData(looks.map { RangeBarPart(it, 1, it.name) }, "synthetic"), spoken = true)
                measure(View.MeasureSpec.makeMeasureSpec(1_000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(40, View.MeasureSpec.EXACTLY))
                layout(0, 0, 1_000, 40)
                draw(Canvas(bitmap))
            }
            looks.forEachIndexed { index, look ->
                // Every pixel of the middle row of the part, away from its rounded ends.
                val row = (index * 200 + 40 until index * 200 + 160).map { bitmap[it, 20] }
                assertTrue("$look has its colour", row.contains(context.getColor(look.ink)))
                assertEquals("$look striped", look.striped, row.contains(context.getColor(R.color.status_background)))
            }
        }
    }
}
