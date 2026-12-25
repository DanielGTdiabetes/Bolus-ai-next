package org.bolusai.next

import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.bolusai.dexcomg7.ApprovedPermissionSet
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.engine.forecast.OutcomeContext
import org.bolusai.engine.forecast.OutcomeSeed
import org.bolusai.engine.forecast.SeedBucket
import org.bolusai.insulin.DoseEvent
import org.bolusai.meallog.MealEvent
import org.bolusai.next.doses.SqliteDoseLedger
import org.bolusai.engine.forecast.MealPathCell
import org.bolusai.engine.forecast.MealPathSeed
import org.bolusai.engine.forecast.MealSlot
import org.bolusai.next.forecast.MealPathSeedIntake
import org.bolusai.next.forecast.MealPathSeedRead
import org.bolusai.next.forecast.SeedIntake
import org.bolusai.next.forecast.SeedRead
import org.bolusai.next.meallog.SqliteMealLog
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.ui.ForecastBandBlock
import org.bolusai.next.ui.ForecastBenchBlock
import org.bolusai.next.ui.OutcomeHistoryRead
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR 0057, 0063 and 0076 on the device: the band «lo que suele pasar» and the trend line on Inicio and Predicción and their
 * bench in Diagnóstico. Injected
 * synthetic readings, seed and in-memory logs only: the app's own readings, seed and logs are never opened.
 */
@RunWith(AndroidJUnit4::class)
class ForecastBandDeviceTest {
    private val at = 1_791_793_800_000L
    private val minute = 60_000L
    private val day = 24 * 60 * minute
    private val writer = "test/synthetic"

    private val reading = LatestReadingPresentation.Reading(120, at - 2 * minute, 2 * minute, at - 2 * minute,
        ApprovedPermissionSet("adr0023-i2b-2026-10-12", "c".repeat(64)), "ab12cd34", "SYNTHETIC_TREND")

    private fun seed(cases: Int) = OutcomeSeed("bolus_ai", "0123456789ab", at - 20 * day, at - day,
        listOf(30, 60, 90, 120).flatMap { h -> (1..cases).map { SeedBucket(OutcomeContext.QUIET, h, it, 1) } })

    /** What the band reads, with no seed of the meal path (ADR 0093) unless one is given. */
    private fun history(series: GlucoseChartPresentation, seed: SeedIntake,
                        mealSeed: MealPathSeedIntake = MealPathSeedIntake(MealPathSeedRead.None)) = OutcomeHistoryRead(series, seed, mealSeed)

    /** Readings every five minutes that end now, rising 1 mg/dL each. */
    private fun series(count: Int) = GlucoseChartPresentation.Series(0, at,
        List(count) { GlucoseChartPoint(at - (count - 1 - it) * 5 * minute, 100 + it) }, emptyList(), 0)

    @Before fun isolate() {
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { SqliteClinicalProfileRepository(it, null) }
        // Both logs open for a month and empty: a quiet stretch, known as such.
        MainActivity.doseLedgerFactory = { context ->
            SqliteDoseLedger(context, null).also { it.append(DoseEvent.TrackingStarted("t1", at - 30 * day, writer)) }
        }
        MainActivity.mealLogFactory = { context ->
            SqliteMealLog(context, null).also { it.append(MealEvent.TrackingStarted("t1", at - 30 * day, writer)) }
        }
        MainActivity.dexcomPresentationReader = { reading }
        MainActivity.dexcomLogReader = { emptyDexcomLog }
        MainActivity.clock = { at }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.doseLedgerFactory = null
        MainActivity.mealLogFactory = null
        MainActivity.dexcomPresentationReader = null
        MainActivity.dexcomLogReader = null
        MainActivity.outcomeHistoryReader = null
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
        fail("Missing band state: $what")
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { assertTrue(requireNotNull(view(it, tag)).performClick()) }
    }

    private fun assertDrawnBand(activity: MainActivity) {
        val plot = requireNotNull(view(activity, "forecast_band_plot"))
        val bitmap = createBitmap(plot.width, plot.height)
        plot.draw(Canvas(bitmap))
        val pixels = IntArray(plot.width * plot.height).also { bitmap.getPixels(it, 0, plot.width, 0, 0, plot.width, plot.height) }
        assertTrue(pixels.any { it != 0 })
        assertTrue(plot.contentDescription.isNotBlank())
        // Changes 1..21 from 120 mg/dL: percentiles 10, 50 and 90 are +3, +11 and +19.
        assertEquals("Lo que suele pasar en un tramo tranquilo, sin dosis ni comidas en 3 h: a las 2 h, entre 123 y 139 mg/dL " +
            "(mediana 131).", text(activity, "forecast_band_line_0"))
        assertTrue(requireNotNull(text(activity, "forecast_band_line_1"))
            .startsWith("Basado en 21 situaciones parecidas, todas de datos importados ("))
        assertEquals(ForecastBandBlock.EXPLANATION, text(activity, "forecast_band_line_2"))
        // ADR 0076: one reading fits no trend line; the band stays and the card says what the line still needs.
        assertEquals("Sin línea de tendencia: se ajusta con 7 días de lecturas de este teléfono y hay 0,0.",
            text(activity, "forecast_band_line_3"))
        assertNull(view(activity, "forecast_band_line_4"))
    }

    /** Half a wave of one hour; the other half mirrors it around 120 mg/dL (the wave of the engine tests, ADR 0076). */
    private val half = intArrayOf(120, 131, 139, 150, 158, 149, 163, 160, 148, 141, 128, 123)

    private fun wave(i: Int): Int = (i % 24).let { if (it < 12) half[it] else 240 - half[it - 12] }

    private fun waves(count: Int) = GlucoseChartPresentation.Series(0, at,
        List(count) { GlucoseChartPoint(at - (count - 1 - it) * 5 * minute, wave(it)) }, emptyList(), 0)

    private fun assertDrawnTrend(activity: MainActivity) {
        val plot = requireNotNull(view(activity, "forecast_band_plot"))
        val bitmap = createBitmap(plot.width, plot.height)
        plot.draw(Canvas(bitmap))
        val pixels = IntArray(plot.width * plot.height).also { bitmap.getPixels(it, 0, plot.width, 0, 0, plot.width, plot.height) }
        assertTrue(pixels.any { it != 0 })
        // The wave ends at 117 after 92 and 91: two hours later it is 117 again, and the fitted line says exactly that.
        assertEquals("Hacia dónde va: a las 2 h, alrededor de 117 mg/dL.",
            text(activity, "forecast_band_line_0"))
        // Owner decision of 2026-12-05: under the plot, the estimate and nothing else.
        assertNull(view(activity, "forecast_band_line_1"))
        val all = requireNotNull(text(activity, "forecast_band_line_0")).lowercase()
        assertFalse("confianza" in all || "predicción ia" in all || "tratamiento" in all)
    }

    @Test fun withAWeekOfReadingsInicioDrawsTheTrendLine() {
        MainActivity.dexcomPresentationReader = {
            LatestReadingPresentation.Reading(117, at, 0, at, ApprovedPermissionSet("adr0023-i2b-2026-10-12", "c".repeat(64)),
                "ab12cd34", "SYNTHETIC_TREND")
        }
        // 3000 readings: the three quarters the bench fits apart are still more than the week a fit needs.
        MainActivity.outcomeHistoryReader = { history(waves(3000), SeedIntake(SeedRead.None)) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await(scenario, "trend line on Inicio") { activity ->
                text(activity, "forecast_band_line_0")?.startsWith("Hacia dónde va") == true &&
                    view(activity, "forecast_band_plot")?.let { it.width > 0 && it.height > 0 } == true
            }
            scenario.onActivity { assertDrawnTrend(it) }
            // Diagnóstico lists the fit term by term and its measure on the quarter of the readings it did not see.
            click(scenario, "tab:/menu")
            click(scenario, "link:native/diagnostics")
            await(scenario, "trend bench") { activity ->
                (0..90).any { text(activity, "forecast_bench_line_$it")?.startsWith("Reglas glucose-trend-v1 · huella ") == true }
            }
            scenario.onActivity { activity ->
                val lines = (0..90).mapNotNull { text(activity, "forecast_bench_line_$it") }
                val first = lines.indexOfFirst { it.startsWith("Línea de tendencia: ") }
                assertTrue(first > 0)
                assertEquals("Tendencia · 30 min: 2988 casos · constante +240,0 · a −2,000 · b 0,000 · c +1,000 · margen 0,0…0,0",
                    lines[first + 2])
                assertTrue(lines[first + 6].startsWith("Tendencia · margen a 120 min por situación: ") &&
                    lines[first + 6].endsWith("tranquilo 0,0…0,0 (2970 casos)"))
                assertEquals("Tendencia medida en el último cuarto del periodo, que su ajuste no ve:", lines[first + 7])
                assertTrue(lines[first + 10].startsWith("Tendencia · 120 min: ") && "error 0,0 (0,0)" in lines[first + 10])
                assertTrue(lines[first + 11].startsWith("Reglas glucose-trend-v1 · huella "))
                // ADR 0093: the path of the meals follows the trend line.
                assertTrue(lines[first + 12].startsWith("Recorrido de la comida: "))
                assertTrue(lines.last().startsWith("Reglas meal-path-v1"))
            }
        }
    }

    @Test fun inicioDrawsTheBandWithItsCasesAndTheWhatIfScreenDoesNotRepeatIt() {
        MainActivity.outcomeHistoryReader = { history(series(1), SeedIntake(SeedRead.Loaded(seed(21), at - day))) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await(scenario, "laid out band on Inicio") { activity ->
                text(activity, "forecast_band_line_3") != null &&
                    view(activity, "forecast_band_plot")?.let { it.width > 0 && it.height > 0 } == true
            }
            scenario.onActivity { activity ->
                assertDrawnBand(activity)
                // The band follows the chart of readings; the lane of what is left to act comes further down (ADR 0126).
                val content = activity.findViewById<android.widget.LinearLayout>(R.id.screen_content)
                val band = content.indexOfChild(requireNotNull(view(activity, "forecast_band")))
                assertEquals(content.indexOfChild(requireNotNull(view(activity, "glucose_chart"))) + 1, band)
                assertTrue(content.indexOfChild(requireNotNull(view(activity, "activity_lane"))) > band)
            }
            scenario.onActivity { activity ->
                // Owner decision 2026-12-05: Inicio draws the band itself and has no link to another screen for it.
                assertNull(view(activity, "link:/forecast"))
                val all = (0..2).mapNotNull { text(activity, "forecast_band_line_$it") }.joinToString(" ").lowercase()
                assertFalse("confianza" in all || "predicción ia" in all || "tratamiento" in all)
            }
            // ADR 0080: «¿Y si…?» is gone; «Más» has no entry for it.
            click(scenario, "tab:/menu")
            await(scenario, "Más") { view(it, "link:/basal") != null }
            scenario.onActivity { activity -> assertNull(view(activity, "link:/forecast")) }
        }
    }

    @Test fun withTooFewCasesThereIsNoBandAndItSaysHowManyAreMissing() {
        // One reading has no later one, so the only cases are the 7 seeded: 13 are missing.
        MainActivity.outcomeHistoryReader = { history(series(1), SeedIntake(SeedRead.Loaded(seed(7), at - day))) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await(scenario, "missing cases") { text(it, "forecast_band_line_1") != null }
            scenario.onActivity { activity ->
                assertNull(view(activity, "forecast_band_plot"))
                assertEquals("Sin banda: faltan 13 situaciones parecidas en un tramo tranquilo, sin dosis ni comidas en 3 h.",
                    text(activity, "forecast_band_line_0"))
                assertEquals("Hay 7 de 20, todas de datos importados.", text(activity, "forecast_band_line_1"))
            }
        }
    }

    @Test fun withoutInjectedHistoryTheRealLogAndSeedAreNeverReadAndTheCardSaysWhy() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await(scenario, "blocked band") { text(it, "forecast_band_line_0")?.startsWith("Sin banda: no se pudo leer") == true }
            scenario.onActivity { activity ->
                assertNull(view(activity, "forecast_band_plot"))
                // Neither the real readings nor the real seed are read; the seed is the first unknown the engine meets.
                assertEquals("Sin banda: no se pudo leer la siembra (forecast_seed.unavailable_in_instrumentation).",
                    text(activity, "forecast_band_line_0"))
            }
        }
    }

    @Test fun diagnosticoShowsTheBenchAndTheSeed() {
        MainActivity.outcomeHistoryReader = { history(series(44), SeedIntake(SeedRead.Loaded(seed(21), at - day))) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click(scenario, "tab:/menu")
            click(scenario, "link:native/diagnostics")
            await(scenario, "bench") { text(it, "forecast_bench_line_18") != null }
            scenario.onActivity { activity ->
                assertNotNull(view(activity, "forecast_bench"))
                val lines = (0..18).map { requireNotNull(text(activity, "forecast_bench_line_$it")) }
                assertTrue(lines[0].startsWith("Siembra: bolus_ai (0123456789ab), "))
                assertEquals("Banda · tranquilo: 41 casos (21 de la siembra, 20 de Next)", lines[3])
                assertTrue(lines[4].startsWith("Banco de medida con los registros de Next ("))
                // Rising 1 mg/dL every five minutes: «stays as it is» misses by 6 at 30 minutes, in every one of the 38 cases.
                assertTrue(lines[5].startsWith("30 min · todo: 38 casos · se queda igual 6,0 · mediana de la banda "))
                assertTrue(lines[18].contains("glucose-outcomes-v1"))
                // ADR 0063: the formula candidates are listed after it. This profile store is empty, so none is measured
                // and the card says why; nothing is filled in.
                assertTrue(requireNotNull(text(activity, "forecast_bench_line_19")).startsWith("Fórmulas candidatas: se miden y no se dibujan."))
                assertEquals("Fórmulas: sin medir — falta o no vale un dato de los ajustes (profile.missing).",
                    text(activity, "forecast_bench_line_20"))
                assertNotNull(view(activity, "forecast_bench_line_21"))
                // ADR 0076: the trend line comes last. 44 readings fit none, and Diagnóstico says how many there are.
                assertTrue(requireNotNull(text(activity, "forecast_bench_line_22")).startsWith("Línea de tendencia: se ajusta con "))
                assertEquals("Tendencia: sin ajustar — hay 14 situaciones de 2016, faltan 2002.",
                    text(activity, "forecast_bench_line_23"))
                assertEquals("Reglas glucose-trend-v1", text(activity, "forecast_bench_line_24"))
                // ADR 0093: then the path of the meals, with its seed.
                assertTrue(requireNotNull(text(activity, "forecast_bench_line_25")).startsWith("Recorrido de la comida: "))
                assertEquals("Siembra del recorrido: no hay. El recorrido usa solo los registros de Next.",
                    text(activity, "forecast_bench_line_26"))
                assertTrue(lines.none { ForecastBenchBlock.TITLE in it })
            }
        }
    }

    @Test fun diagnosticoShowsTheSeedOfTheMealPathAndWhetherItIsAddedNow() {
        // ADR 0093: a synthetic seed of the meal path, injected; the app's own meal-path-seed.db is never opened.
        val cell = MealPathCell(MealSlot.LUNCH, 0, 30, 21, 63, 210.0, 7560.0, 63.0, 126.0, 2520.0, 105840.0, 8820.0, 302400.0,
            2205.0, 4410.0)
        val mealSeed = MealPathSeedIntake(MealPathSeedRead.Loaded(MealPathSeed("synthetic", "synthetic-0001-abcdef", at - 40 * day,
            at - 20 * day, listOf(cell)), at - day))
        MainActivity.outcomeHistoryReader = { history(series(44), SeedIntake(SeedRead.None), mealSeed) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click(scenario, "tab:/menu")
            click(scenario, "link:native/diagnostics")
            await(scenario, "meal path bench") { activity ->
                (0..90).any { text(activity, "forecast_bench_line_$it")?.startsWith("Reglas meal-path-v1") == true }
            }
            scenario.onActivity { activity ->
                val lines = (0..90).mapNotNull { text(activity, "forecast_bench_line_$it") }
                val first = lines.indexOfFirst { it.startsWith("Recorrido de la comida: ") }
                assertTrue(first > 0)
                assertTrue(lines[first + 1].startsWith("Siembra del recorrido: origen synthetic · ref. synthetic-00, "))
                // 44 readings fit no trend line, so there is no line to add the path to, and it says so.
                assertTrue(lines.contains("Recorrido ahora: sin línea de tendencia."))
                val path = lines.drop(first).joinToString(" ")
                assertFalse("bolus_ai" in path || "Legacy" in path || "Hermes" in path || "tratamiento" in path)
            }
        }
    }
}