package org.bolusai.next

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.basal.BasalReminderTime
import org.bolusai.basal.MorningEventRule
import org.bolusai.basal.MorningThresholds
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.next.basal.SqliteBasalLog
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.morning.MorningNightWindow
import org.bolusai.next.morning.MorningSummaryCodes
import org.bolusai.next.morning.MorningSummaryNotices
import org.bolusai.next.morning.MorningSummaryRead
import org.bolusai.next.morning.SqliteMorningSummaryStore
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.ui.MorningSummaryText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneId

/**
 * ADR 0061 on the device: «Resumen de la noche» from Compañero with synthetic readings, its notice time saved by one
 * «Guardar», the real cause when the readings cannot be read, and the notice opening the screen. In-memory synthetic
 * databases only; the barrier keeps the real alarm and notice out of reach.
 */
@RunWith(AndroidJUnit4::class)
class MorningSummaryDeviceTest {
    /** 2026-12-05 09:30 UTC. */
    private val at = 1_796_463_000_000L
    private val minute = 60_000L
    private var store: SqliteMorningSummaryStore? = null
    private var basal: SqliteBasalLog? = null

    private fun readings(low: Boolean): (Long, Long) -> GlucoseChartPresentation = { now, window ->
        val night = MorningNightWindow.lastEnded(now, ZoneId.systemDefault())
        val points = generateSequence(night.fromEpochMs) { it + 5 * minute }.takeWhile { it <= now }
            .map { t -> GlucoseChartPoint(t, if (low && (t - night.fromEpochMs) in 100 * minute..105 * minute) 64 else 118) }
            .toList()
        GlucoseChartPresentation.Series(now - window, now, points, emptyList(), 0)
    }

    @Before fun isolate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { SqliteClinicalProfileRepository(it, null) }
        MainActivity.dexcomPresentationReader = { LatestReadingPresentation.NoReading(NoReadingCause.NO_READING_RECORDED, null) }
        MainActivity.basalLogFactory = { basal ?: SqliteBasalLog(context, null).also { basal = it } }
        MainActivity.morningStoreFactory = { store ?: SqliteMorningSummaryStore(context, null).also { store = it } }
        MainActivity.morningReadingsReader = readings(low = true)
        MainActivity.clock = { at }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.dexcomPresentationReader = null
        MainActivity.basalLogFactory = null
        MainActivity.morningStoreFactory = null
        MainActivity.morningReadingsReader = null
        MainActivity.clock = { System.currentTimeMillis() }
    }

    private fun view(activity: MainActivity, tag: String): View? =
        activity.findViewById<View>(R.id.app_shell).findViewWithTag(tag)

    private fun text(activity: MainActivity, tag: String): String? = (view(activity, tag) as? TextView)?.text?.toString()

    private fun lines(activity: MainActivity): List<String> =
        generateSequence(0) { it + 1 }.map { text(activity, "morning:line:$it") }.takeWhile { it != null }.filterNotNull().toList()

    private fun await(scenario: ActivityScenario<MainActivity>, what: String, check: (MainActivity) -> Boolean) {
        val until = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < until) {
            var done = false
            scenario.onActivity { done = check(it) }
            if (done) return
            SystemClock.sleep(25)
        }
        fail("Missing state: $what")
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { activity ->
            val target = requireNotNull(view(activity, tag))
            target.parent.requestChildFocus(target, target)
            assertTrue(target.performClick())
        }
    }

    private fun type(scenario: ActivityScenario<MainActivity>, tag: String, value: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { (requireNotNull(view(it, tag)) as EditText).setText(value) }
    }

    @Test fun theSummaryIsReachedFromCompanionAndTheTimeIsSavedWithOneSave() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click(scenario, "tab:/menu")
            click(scenario, "link:native/morning")
            await(scenario, "summary") { view(it, "morning:summary") != null && view(it, "morning:time") != null }
            scenario.onActivity { activity ->
                val lines = lines(activity)
                assertTrue(lines.toString(), lines.contains("73 lecturas, sin huecos"))
                // No threshold is assumed: without the declared pairs no event is computed, and the cause is said.
                assertTrue(lines.toString(), lines.any { it.startsWith("Hipos: no se calculan") })
                assertTrue(lines.toString(), lines.any { it.startsWith("Hipers: no se calculan") })
                assertTrue(lines.toString(), lines.none { it.startsWith("Hipo detectada") })
                // Without a synthetic basal log entry the waking glucose is not noted; never invented.
                assertTrue(lines.toString(), lines.contains("Glucosa al levantarte: sin anotar en Basal"))
                // No time or threshold is suggested and there is no notice until one is saved.
                for (tag in listOf("morning:time", "morning:hypo_mg_dl", "morning:hypo_readings", "morning:hyper_mg_dl",
                        "morning:hyper_readings")) {
                    assertEquals(tag, "", (view(activity, tag) as EditText).text.toString())
                }
                assertEquals("Sin aviso", text(activity, "morning:state"))
                // The screen offers no action of treatment.
                assertEquals(null, view(activity, "link:/bolus"))
            }
            type(scenario, "morning:time", "05:30")
            click(scenario, "morning:save")
            await(scenario, "rejected") { view(it, "morning:rejected") != null }
            assertEquals(MorningSummaryRead.Available(null), requireNotNull(store).read())
            scenario.onActivity {
                assertTrue(text(it, "morning:rejected").orEmpty().contains(MorningSummaryCodes.TIME_BEFORE_NIGHT_END))
            }
            type(scenario, "morning:time", "8:15")
            type(scenario, "morning:hypo_mg_dl", "70")
            click(scenario, "morning:save")
            await(scenario, "pair rejected") { text(it, "morning:rejected").orEmpty().contains(MorningSummaryText.PAIR_INCOMPLETE) }
            assertEquals(MorningSummaryRead.Available(null), requireNotNull(store).read())
            // Synthetic declared values; the test types them as the user would.
            type(scenario, "morning:hypo_readings", "2")
            click(scenario, "morning:save")
            await(scenario, "saved") { view(it, "morning:saved") != null }
            val declared = MorningThresholds(MorningEventRule(70, 2), null)
            assertEquals(MorningSummaryRead.Available(BasalReminderTime(8 * 60 + 15), declared), requireNotNull(store).read())
            scenario.onActivity { activity ->
                assertEquals("Aviso diario a las 08:15", text(activity, "morning:state"))
                val lines = lines(activity)
                assertTrue(lines.toString(), lines.contains("Hipos: 1 (2 lecturas seguidas por debajo de 70 mg/dL)"))
                assertTrue(lines.toString(), lines.any { it.startsWith("Hipo detectada (64 mg/dL) a las ") })
                assertTrue(lines.toString(), lines.any { it.startsWith("Hipers: no se calculan") })
            }
            // Blank and «Guardar» turns the notice off; the declared rule stays.
            type(scenario, "morning:time", "")
            click(scenario, "morning:save")
            await(scenario, "off") { text(it, "morning:state") == "Sin aviso" }
            assertEquals(MorningSummaryRead.Available(null, declared), requireNotNull(store).read())
        }
    }

    @Test fun unreadableReadingsShowTheirCauseAndNoFigure() {
        MainActivity.morningReadingsReader = { _, _ ->
            GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "dexcom_log.synthetic_failure")
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click(scenario, "tab:/menu")
            click(scenario, "link:native/morning")
            await(scenario, "summary") { view(it, "morning:summary") != null }
            scenario.onActivity { activity ->
                val lines = lines(activity)
                assertEquals("No se pueden leer las lecturas de Dexcom (dexcom_log.synthetic_failure): no hay resumen de la noche.",
                    lines[1])
                assertTrue(lines.toString(), lines.none { it.startsWith("Rango") || it.startsWith("Hipos") })
            }
        }
    }

    @Test fun theNoticeOpensTheSummary() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, MainActivity::class.java).setAction(MorningSummaryNotices.ACTION_OPEN)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            await(scenario, "summary") { view(it, "morning:summary") != null }
            scenario.onActivity { assertEquals("native/morning", it.findViewById<TextView>(R.id.screen_title).tag) }
            // Owner report 2026-12-12: the notice lands on the night; the form of the notice waits folded under it.
            scenario.onActivity { assertEquals(android.view.View.GONE, requireNotNull(view(it, "morning:form:body")).visibility) }
            click(scenario, "morning:form:toggle")
            scenario.onActivity { assertEquals(android.view.View.VISIBLE, requireNotNull(view(it, "morning:form:body")).visibility) }
        }
    }
}
