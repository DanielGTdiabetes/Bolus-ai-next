package org.bolusai.next

import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.bolusai.dexcomg7.GlucoseChartGap
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The chart of Inicio on the device, with injected synthetic readings only: the app's own log is never read. */
@RunWith(AndroidJUnit4::class)
class GlucoseChartDeviceTest {
    private val at = 1_791_793_800_000L

    @Before fun isolate() {
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { SqliteClinicalProfileRepository(it, null) }
        MainActivity.dexcomPresentationReader = {
            LatestReadingPresentation.NoReading(NoReadingCause.NO_READING_RECORDED, null)
        }
        MainActivity.clock = { at }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.dexcomPresentationReader = null
        MainActivity.dexcomChartReader = null
        MainActivity.clock = { System.currentTimeMillis() }
    }

    private fun view(activity: MainActivity, tag: String): View? =
        activity.findViewById<View>(R.id.screen_content).findViewWithTag(tag)

    private fun await(scenario: ActivityScenario<MainActivity>, what: String, check: (MainActivity) -> Boolean) {
        val until = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < until) {
            var done = false
            scenario.onActivity { done = check(it) }
            if (done) return
            SystemClock.sleep(25)
        }
        fail("Missing chart state: $what")
    }

    @Test fun inicioDrawsTheInjectedReadingsUnderCurrentGlucose() {
        val from = at - 10_800_000L
        MainActivity.dexcomChartReader = {
            GlucoseChartPresentation.Series(from, at, listOf(
                GlucoseChartPoint(at - 900_000L, 141), GlucoseChartPoint(at - 600_000L, 137),
                GlucoseChartPoint(at - 300_000L, 133)), listOf(GlucoseChartGap(from, at - 900_000L)), 1)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await(scenario, "laid out plot") { activity -> view(activity, "glucose_chart_plot")?.let { it.width > 0 && it.height > 0 } == true }
            scenario.onActivity { activity ->
                val plot = requireNotNull(view(activity, "glucose_chart_plot"))
                // Drawing it must not fail and must leave something on the canvas.
                val bitmap = createBitmap(plot.width, plot.height)
                plot.draw(Canvas(bitmap))
                val pixels = IntArray(plot.width * plot.height).also { bitmap.getPixels(it, 0, plot.width, 0, 0, plot.width, plot.height) }
                assertTrue(pixels.any { it != 0 })
                assertTrue((view(activity, "glucose_chart_line_0") as TextView).text.contains("3"))
                assertNotNull(view(activity, "glucose_chart_line_1"))
                assertEquals(activity.getString(R.string.glucose_chart_excluded, 1),
                    (view(activity, "glucose_chart_line_2") as TextView).text.toString())
                assertTrue(plot.contentDescription.isNotBlank())
                // The chart sits right under the card of the current glucose.
                val card = requireNotNull(view(activity, "glucose_chart"))
                val content = activity.findViewById<android.widget.LinearLayout>(R.id.screen_content)
                // ADR 0102: the texts sit in a row with the ring inside the card; the card is the child of the screen.
                val glucoseCard = generateSequence(requireNotNull(view(activity, "glucose_status")) as View) { it.parent as? View }
                    .first { it.parent === content }
                assertEquals(content.indexOfChild(glucoseCard) + 1, content.indexOfChild(card))
            }
        }
    }

    @Test fun withoutALogTheChartSaysWhyAndDrawsNothing() {
        // No chart injected: as in production during instrumentation, the real log is denied.
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await(scenario, "chart card") { view(it, "glucose_chart_line_1") != null }
            scenario.onActivity { activity ->
                assertNull(view(activity, "glucose_chart_plot"))
                assertEquals(activity.getString(R.string.glucose_chart_unavailable),
                    (view(activity, "glucose_chart_line_0") as TextView).text.toString())
                assertEquals(activity.getString(R.string.dexcom_reading_code, "dexcom_presentation.log_unreadable"),
                    (view(activity, "glucose_chart_line_1") as TextView).text.toString())
            }
        }
    }
}
