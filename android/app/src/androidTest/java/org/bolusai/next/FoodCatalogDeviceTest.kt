package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.meals.MealKind
import org.bolusai.meals.MealRead
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.ui.MealDraftModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR 0041: «Base de alimentos» and the import of bolus_ai's dishes, on isolated in-memory databases and synthetic
 * dishes only. Nothing reads or writes the app's own meal or profile databases.
 */
@RunWith(AndroidJUnit4::class)
class FoodCatalogDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Before fun isolate() {
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { org.bolusai.next.profile.SqliteClinicalProfileRepository(it, null) }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
    }

    private fun launch(): ActivityScenario<MainActivity> = ActivityScenario.launch(MainActivity::class.java).also { scenario ->
        scenario.onActivity { activity ->
            activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (android.os.Build.VERSION.SDK_INT >= 27) { activity.setShowWhenLocked(true); activity.setTurnScreenOn(true) }
        }
        instrumentation.waitForIdleSync()
    }

    private fun find(activity: MainActivity, tag: String): View? = activity.findViewById<View>(R.id.app_shell).findViewWithTag(tag)

    private fun await(scenario: ActivityScenario<MainActivity>, tag: String, text: String? = null) {
        val limit = SystemClock.uptimeMillis() + 8_000
        var seen: String? = null
        while (SystemClock.uptimeMillis() < limit) {
            instrumentation.waitForIdleSync()
            var found = false
            scenario.onActivity { activity ->
                val view = find(activity, tag)
                seen = (view as? TextView)?.text?.toString()
                found = view != null && (text == null || seen == text)
            }
            if (found) return
            SystemClock.sleep(25)
        }
        fail("Missing $tag ${text ?: ""}, saw '$seen'")
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag)
        scenario.onActivity { activity ->
            val view = requireNotNull(find(activity, tag))
            assertTrue("Disabled $tag", view.isEnabled)
            assertTrue(view.performClick())
        }
        instrumentation.waitForIdleSync()
    }

    private fun type(scenario: ActivityScenario<MainActivity>, tag: String, text: String) {
        await(scenario, tag)
        scenario.onActivity { (requireNotNull(find(it, tag)) as EditText).setText(text) }
        instrumentation.waitForIdleSync()
    }

    @Test fun aPlateOfTheCatalogFillsBoloManualCarbohydrates() {
        launch().use { scenario ->
            click(scenario, "tab:/menu")
            click(scenario, "link:/food-db")
            type(scenario, "foods:search", "cerveza sin")
            await(scenario, "foods:count", context.resources.getQuantityString(R.plurals.foods_count, 1, 1))
            click(scenario, "foods:item:Cerveza sin alcohol")
            type(scenario, "foods:grams", "0")
            await(scenario, "foods:portion", context.getString(R.string.foods_grams_invalid))
            scenario.onActivity { assertTrue(!requireNotNull(find(it, "foods:add")).isEnabled) }
            // 4.0 g HC per 100 g (bolus_ai's catalog at the audited SHA): 330 g -> 13.2 g and 1.3 raciones.
            type(scenario, "foods:grams", "330")
            await(scenario, "foods:portion", context.getString(R.string.foods_portion, "13.2", "1.3"))
            click(scenario, "foods:add")
            await(scenario, "foods:plate:total", context.getString(R.string.foods_plate_total, "13.2"))
            click(scenario, "foods:to_bolus")
            scenario.onActivity { assertEquals("/bolus", it.findViewById<TextView>(R.id.screen_title).tag) }
            await(scenario, "test_calc:carbs", "13.2")
            scenario.onActivity {
                listOf("test_calc:fat", "test_calc:protein", "test_calc:fiber").forEach { tag ->
                    assertEquals(tag, "", (requireNotNull(find(it, tag)) as EditText).text.toString())
                }
            }
        }
    }

    @Test fun importedDishesAppearOnceInMisPlatosAndAreNeverOverwritten() {
        val file = """
            format=bolus-ai-dishes/1
            legacy_sha=0123456789abcdef0123456789abcdef01234567

            legacy_id=synthetic-1
            name=Plato sintético
            carbs=19.3
            fat=0
            protein=20
            fiber=13.8
            notes=línea 1\nlínea 2
        """.trimIndent()
        launch().use { scenario ->
            click(scenario, "tab:/menu")
            click(scenario, "link:/favorites")
            await(scenario, "meal:import", context.getString(R.string.dish_import))
            fun import(text: String) = scenario.onActivity {
                ViewModelProvider(it)[MealDraftModel::class.java].importDishes { text }
            }
            import(file)
            await(scenario, "meal:import:result", context.getString(R.string.dish_import_done, 1, 0))
            await(scenario, "meal:card:name:bolus_ai:synthetic-1", "Plato sintético")
            import(file)
            await(scenario, "meal:import:result", context.getString(R.string.dish_import_done, 0, 1))
            import(file.replace("carbs=19.3", "carbs=19,3"))
            await(scenario, "meal:import:result",
                context.getString(R.string.dish_import_rejected_line, "una cantidad no es un número válido (dish_import.invalid_number)", 4))
            scenario.onActivity {
                val dishes = ViewModelProvider(it)[MealDraftModel::class.java].lists[MealKind.DISH]
                if (dishes is MealRead.Loaded) assertEquals(listOf("bolus_ai:synthetic-1"), dishes.records.map { r -> r.id })
            }
        }
    }
}
