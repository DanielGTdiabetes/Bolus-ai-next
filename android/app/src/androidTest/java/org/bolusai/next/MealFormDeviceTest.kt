package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.meals.*
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.ui.MealDraftModel
import org.bolusai.next.ui.MealDraftScreen
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.util.UUID

/**
 * Dishes and drafts as plain forms (ADR 0034, «Comidas»): tapping a card opens its form ready to edit, one «Guardar»
 * saves, «Descartar cambios» only while there are changes, «Usar en el bolo» only when saved, and no history,
 * restoration or revision number anywhere. Uses isolated synthetic databases; never the app's own files.
 */
@RunWith(AndroidJUnit4::class)
class MealFormDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val name = "synthetic-meal-form-${UUID.randomUUID()}.db"

    @Before fun isolate() {
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, name) }
        MainActivity.profileRepositoryFactory = { org.bolusai.next.profile.SqliteClinicalProfileRepository(it, null) }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        context.deleteDatabase(name)
    }

    private fun s(id: Int, vararg args: Any) = context.getString(id, *args)

    private fun seed(record: MealRecord): MealRecord = SqliteMealRepository(context, name).use {
        (it.save(record) as MealSave.Saved).record
    }

    private fun launch(): ActivityScenario<MainActivity> = ActivityScenario.launch(MainActivity::class.java).also { scenario ->
        scenario.onActivity { activity ->
            // Test window only, as in NavigationDeviceTest; no keyguard or device-setting changes.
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

    private fun awaitView(scenario: ActivityScenario<MainActivity>, tag: String, text: String? = null) {
        val limit = SystemClock.uptimeMillis() + 5_000
        var actual: String? = null
        while (SystemClock.uptimeMillis() < limit) {
            instrumentation.waitForIdleSync()
            var found = false
            scenario.onActivity { activity ->
                val view = viewOrNull(activity, tag)
                actual = (view as? TextView)?.text?.toString()
                found = view != null && (text == null || actual == text)
            }
            if (found) return
            SystemClock.sleep(25)
        }
        fail("Missing synthetic UI state $tag = '$text', got '$actual'")
    }

    private fun openLibrary(scenario: ActivityScenario<MainActivity>, kind: MealKind) {
        scenario.onActivity { it.findViewById<View>(R.id.bottom_navigation).findViewWithTag<View>("tab:/bolus").performClick() }
        awaitView(scenario, if (kind == MealKind.DISH) "link:/favorites" else "link:native/meals")
        scenario.onActivity { view(it, if (kind == MealKind.DISH) "link:/favorites" else "link:native/meals").performClick() }
        awaitView(scenario, "meal:new")
    }

    /** Answers the discard dialog through the accessibility tree of the active window, as ClinicalProfileDeviceTest does. */
    private fun answerDiscardDialog(button: Int) {
        val question = s(R.string.draft_discard_question)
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

    /** Replaces the field's text as typing does, without a literal in setText. */
    private fun EditText.type(value: String) { text.replace(0, text.length, value) }

    private fun descendants(root: View): List<View> = listOf(root) + if (root is ViewGroup)
        (0 until root.childCount).flatMap { descendants(root.getChildAt(it)) } else emptyList()

    /** No history, restoration or revision number is offered or shown anywhere on the screen. */
    private fun assertPlainForm(activity: MainActivity) {
        val views = descendants(activity.findViewById(R.id.screen_content))
        assertTrue(views.none { it.tag?.toString()?.let { tag -> tag.startsWith("history:") || tag.startsWith("restore:") } == true })
        views.filterIsInstance<TextView>().forEach {
            val text = it.text.toString()
            assertFalse("Revision shown: $text", text.contains("Revisión") || text.contains("revisión"))
            assertFalse("History shown: $text", text.contains("Historial") || text.contains("Restaurar"))
        }
    }

    private val complete = MealContent(draftField("Lentejas"), draftField("45"), draftField("8"), draftField("12"),
        draftField("6"), draftField("  nota exacta  "), NutritionBasis.TOTAL_GRAMS)

    /** The active window's dialog: waits for [text] and returns the root that shows it. */
    private fun dialogShowing(text: String): android.view.accessibility.AccessibilityNodeInfo {
        val limit = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < limit) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            if (root != null && root.findAccessibilityNodeInfosByText(text).isNotEmpty()) return root
            SystemClock.sleep(25)
        }
        fail("Dialog with '$text' not shown")
        error("unreachable")
    }

    private fun clickDialogButton(root: android.view.accessibility.AccessibilityNodeInfo, label: String) {
        val target = root.findAccessibilityNodeInfosByText(label)
            .first { it.isClickable && it.text?.toString().equals(label, ignoreCase = true) }
        assertTrue(target.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
    }

    private fun editables(node: android.view.accessibility.AccessibilityNodeInfo): List<android.view.accessibility.AccessibilityNodeInfo> =
        (if (node.isEditable) listOf(node) else emptyList()) +
            (0 until node.childCount).mapNotNull { node.getChild(it) }.flatMap { editables(it) }

    private fun setText(node: android.view.accessibility.AccessibilityNodeInfo, value: String) {
        val arguments = android.os.Bundle().apply {
            putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        assertTrue(node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, arguments))
    }

    private fun fieldText(scenario: ActivityScenario<MainActivity>, tag: String): String {
        var text = ""
        scenario.onActivity { text = (view(it, tag) as TextView).text.toString() }
        return text
    }

    /**
     * ADR 0043: a meal made of foods, as an imported MyFitnessPal meal. A food is removed and another added in the form,
     * the totals follow the foods and are not typed, and only «Guardar» stores the change.
     */
    @Test fun foodsOfAMealAreCorrectedRemovedAndAddedAndTheTotalsFollow() {
        val foods = listOf(MealFood(draftField("Pan"), draftField("1 rebanada"), draftField("12.5"), draftField("1"),
            draftField("2"), draftField("1")), MealFood(draftField("Leche"), draftField("200 ml"), draftField("9.6"),
            draftField("3"), draftField("6.2"), draftField("0")))
        val saved = seed(MealRecord("foods", 0, MealKind.DRAFT,
            MealFoods.withFoods(MealContent(name = draftField("MyFitnessPal · comida"), basis = NutritionBasis.TOTAL_GRAMS), foods)))
        launch().use { scenario ->
            openLibrary(scenario, MealKind.DRAFT)
            awaitView(scenario, "meal:edit:${saved.id}")
            scenario.onActivity { assertTrue(view(it, "meal:edit:${saved.id}").performClick()) }
            awaitView(scenario, "meal:foods:title", s(R.string.meal_foods_title, 2))
            scenario.onActivity { activity ->
                val carbs = view(activity, "meal:carbs") as EditText
                assertEquals("22.1", carbs.text.toString())
                assertFalse(carbs.isEnabled)
                // ADR 0126: the food is a row; a screen reader hears its name, its quantity and its carbohydrates.
                assertEquals(listOf(s(R.string.meal_food_open, "Pan"), "1 rebanada", s(R.string.meal_food_spoken, "12.5 g"))
                    .joinToString(", "), view(activity, "meal:food:0").contentDescription)
                assertTrue(view(activity, "meal:food:0").performClick())
            }
            val remove = s(R.string.meal_food_remove)
            clickDialogButton(dialogShowing(s(R.string.meal_food_edit)), remove)
            clickDialogButton(dialogShowing(s(R.string.meal_food_remove_question, "Pan")), remove)
            awaitView(scenario, "meal:foods:title", s(R.string.meal_foods_title, 1))
            awaitView(scenario, "meal:status", s(R.string.meal_form_dirty))
            assertEquals("9.6", fieldText(scenario, "meal:carbs"))

            scenario.onActivity { assertTrue(view(it, "meal:foods:add").performClick()) }
            val form = dialogShowing(s(R.string.meal_food_new))
            val fields = editables(form)
            assertEquals(6, fields.size)
            setText(fields[2], "x")
            clickDialogButton(form, s(R.string.meal_food_apply))
            dialogShowing(s(R.string.meal_food_name_missing))
            val again = dialogShowing(s(R.string.meal_food_new))
            editables(again).let { setText(it[0], "Fruta"); setText(it[2], "15,5") }
            clickDialogButton(again, s(R.string.meal_food_apply))
            awaitView(scenario, "meal:foods:title", s(R.string.meal_foods_title, 2))
            assertEquals("25.1", fieldText(scenario, "meal:carbs"))
            // Fruta has no fat, so the meal's fat is unknown, never a partial sum.
            assertEquals("", fieldText(scenario, "meal:fat"))

            scenario.onActivity { assertTrue(view(it, "meal:save").performClick()) }
            awaitView(scenario, "meal:status", s(R.string.meal_form_incomplete, s(R.string.draft_fat) + ", " +
                s(R.string.draft_protein) + ", " + s(R.string.draft_fiber)))
        }
        SqliteMealRepository(context, name).use { repository ->
            val record = (repository.read(MealKind.DRAFT) as MealRead.Loaded).records.single()
            assertEquals(listOf("Leche", "Fruta"), record.content.foods!!.map { it.name.editText() })
            assertEquals(draftField("25.1"), record.content.carbs)
            assertEquals(DraftField.Missing, record.content.fat)
            assertEquals(2L, record.revision)
        }
    }

    @Test fun tappingADishCardOpensItsFormReadyToEdit() = tapCardOpensForm(MealKind.DISH)
    @Test fun tappingADraftCardOpensItsFormReadyToEdit() = tapCardOpensForm(MealKind.DRAFT)

    private fun tapCardOpensForm(kind: MealKind) {
        val record = seed(MealRecord("card-$kind", 0, kind, complete))
        val saved = seed(record.copy(content = complete.copy(carbs = draftField("50"))))
        launch().use { scenario ->
            openLibrary(scenario, kind)
            awaitView(scenario, "meal:edit:${saved.id}")
            scenario.onActivity { activity ->
                assertEquals("Lentejas", (view(activity, "meal:card:name:${saved.id}") as TextView).text.toString())
                assertEquals(s(R.string.meal_card_summary, "50", "8", "12", "6"),
                    (view(activity, "meal:card:summary:${saved.id}") as TextView).text.toString())
                assertNull(viewOrNull(activity, "meal:card:incomplete:${saved.id}"))
                assertPlainForm(activity)
                assertTrue(view(activity, "meal:edit:${saved.id}").performClick())
            }
            awaitView(scenario, "meal:status", s(R.string.draft_saved))
            scenario.onActivity { activity ->
                listOf("name" to "Lentejas", "carbs" to "50", "fat" to "8", "protein" to "12", "fiber" to "6",
                    "notes" to "  nota exacta  ").forEach { (field, value) ->
                    val input = view(activity, "meal:$field") as EditText
                    assertTrue(input.isEnabled)
                    assertEquals(value, input.text.toString())
                }
                assertTrue((view(activity, "meal:basis") as android.widget.CheckBox).isChecked)
                assertFalse(view(activity, "meal:save").isEnabled)
                assertFalse(view(activity, "meal:discard").isVisible)
                assertTrue(view(activity, "meal:select").isVisible)
                assertEquals(kind == MealKind.DISH, viewOrNull(activity, "meal:copy")?.isVisible == true)
                assertEquals("meal.draft.not_clinically_validated", (view(activity, "meal:block_code") as TextView).text.toString())
                assertPlainForm(activity)
            }
        }
    }

    @Test fun changesMakeTheFormDirtyDiscardReturnsToTheSavedValuesAndSaveKeepsOnlyTheNewOne() {
        val saved = seed(MealRecord("dirty", 0, MealKind.DISH, complete))
        launch().use { scenario ->
            openLibrary(scenario, MealKind.DISH)
            awaitView(scenario, "meal:edit:dirty")
            scenario.onActivity { view(it, "meal:edit:dirty").performClick() }
            awaitView(scenario, "meal:status", s(R.string.draft_saved))
            scenario.onActivity { activity ->
                (view(activity, "meal:carbs") as EditText).type("60")
                assertEquals(s(R.string.meal_form_dirty), (view(activity, "meal:status") as TextView).text.toString())
                assertTrue(view(activity, "meal:save").isEnabled)
                assertTrue(view(activity, "meal:save:bottom").isEnabled)
                assertTrue(view(activity, "meal:discard").isVisible)
                assertTrue(view(activity, "meal:discard:bottom").isVisible)
                // Only a saved form without changes is used in Bolo or copied.
                assertFalse(view(activity, "meal:select").isVisible)
                assertFalse(view(activity, "meal:copy").isVisible)
                // Typing the saved value back is not a change.
                (view(activity, "meal:carbs") as EditText).type("45")
                assertEquals(s(R.string.draft_saved), (view(activity, "meal:status") as TextView).text.toString())
                assertFalse(view(activity, "meal:discard").isVisible)
                (view(activity, "meal:carbs") as EditText).type("60")
                assertTrue(view(activity, "meal:discard").performClick())
            }
            answerDiscardDialog(R.string.draft_discard)
            awaitView(scenario, "meal:carbs", "45")
            scenario.onActivity { activity ->
                assertEquals(s(R.string.draft_saved), (view(activity, "meal:status") as TextView).text.toString())
                (view(activity, "meal:fiber") as EditText).type("7")
                assertTrue(view(activity, "meal:save:bottom").performClick())
            }
            awaitView(scenario, "meal:status", s(R.string.draft_saved))
            scenario.onActivity { activity ->
                assertEquals("7", (view(activity, "meal:fiber") as EditText).text.toString())
                assertTrue(view(activity, "meal:select").isVisible)
                assertFalse(view(activity, "meal:save").isEnabled)
            }
        }
        SqliteMealRepository(context, name).use {
            val stored = (it.read(MealKind.DISH) as MealRead.Loaded).records.single()
            assertEquals(saved.copy(revision = 2, content = complete.copy(fiber = draftField("7"))), stored)
        }
        android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null,
            android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM meal_revisions", null).use { assertTrue(it.moveToFirst()); assertEquals(1, it.getInt(0)) }
        }
    }

    @Test fun anIncompleteSavedMealSaysWhatIsMissingAndKeepsMissingFieldsEmpty() {
        seed(MealRecord("incomplete", 0, MealKind.DRAFT, MealContent(name = draftField("Sopa"), carbs = draftField("0"))))
        launch().use { scenario ->
            openLibrary(scenario, MealKind.DRAFT)
            awaitView(scenario, "meal:card:incomplete:incomplete", s(R.string.meal_card_incomplete))
            scenario.onActivity { activity ->
                assertEquals(s(R.string.meal_card_summary, "0", s(R.string.draft_missing), s(R.string.draft_missing),
                    s(R.string.draft_missing)), (view(activity, "meal:card:summary:incomplete") as TextView).text.toString())
                view(activity, "meal:edit:incomplete").performClick()
            }
            awaitView(scenario, "meal:status", s(R.string.meal_form_incomplete, listOf(R.string.draft_fat,
                R.string.draft_protein, R.string.draft_fiber, R.string.meal_field_basis).joinToString(", ") { s(it) }))
            scenario.onActivity { activity ->
                val fat = view(activity, "meal:fat") as EditText
                assertEquals("", fat.text.toString())
                assertEquals(s(R.string.draft_missing), fat.hint.toString())
                assertEquals("0", (view(activity, "meal:carbs") as EditText).text.toString())
                // Saved, even incomplete: it can be chosen for Bolo, where the missing values block what needs them.
                assertTrue(view(activity, "meal:select").isVisible)
            }
        }
    }

    @Test fun aNewFormIsNotDirtyUntilTypedAndLeavingAfterTypingAsks() {
        launch().use { scenario ->
            openLibrary(scenario, MealKind.DRAFT)
            scenario.onActivity { view(it, "meal:new").performClick() }
            awaitView(scenario, "meal:status", s(R.string.meal_form_new))
            scenario.onActivity { activity ->
                assertTrue(view(activity, "meal:save").isEnabled)
                assertFalse(view(activity, "meal:discard").isVisible)
                assertFalse(view(activity, "meal:select").isVisible)
                assertNull(viewOrNull(activity, "meal:copy"))
                assertPlainForm(activity)
                // Untouched: back to the list without a question.
                view(activity, "meal:list").performClick()
            }
            awaitView(scenario, "meal:empty")
            scenario.onActivity { view(it, "meal:new").performClick() }
            awaitView(scenario, "meal:name")
            scenario.onActivity { activity ->
                (view(activity, "meal:name") as EditText).type("Tortilla")
                assertEquals(s(R.string.meal_form_dirty), (view(activity, "meal:status") as TextView).text.toString())
                view(activity, "meal:list").performClick()
            }
            answerDiscardDialog(R.string.draft_keep)
            scenario.onActivity { activity ->
                assertEquals("Tortilla", (view(activity, "meal:name") as EditText).text.toString())
                view(activity, "meal:save").performClick()
            }
            awaitView(scenario, "meal:status", s(R.string.meal_form_incomplete, listOf(R.string.draft_carbs,
                R.string.draft_fat, R.string.draft_protein, R.string.draft_fiber, R.string.meal_field_basis).joinToString(", ") { s(it) }))
            scenario.onActivity { view(it, "meal:list").performClick() }
            awaitView(scenario, "meal:card:name:${requireNotNull(currentDraftId())}", "Tortilla")
        }
    }

    private fun currentDraftId(): String? = SqliteMealRepository(context, name).use {
        (it.read(MealKind.DRAFT) as MealRead.Loaded).records.singleOrNull()?.id
    }

    @Test fun copyingASavedDishOpensAnIndependentDraftForm() {
        seed(MealRecord("copy-dish", 0, MealKind.DISH, complete))
        launch().use { scenario ->
            openLibrary(scenario, MealKind.DISH)
            awaitView(scenario, "meal:edit:copy-dish")
            scenario.onActivity { view(it, "meal:edit:copy-dish").performClick() }
            awaitView(scenario, "meal:copy")
            scenario.onActivity { view(it, "meal:copy").performClick() }
            awaitView(scenario, "meal:origin", s(R.string.draft_origin))
            scenario.onActivity { activity ->
                assertEquals(s(R.string.meal_form_new), (view(activity, "meal:status") as TextView).text.toString())
                assertEquals("45", (view(activity, "meal:carbs") as EditText).text.toString())
                view(activity, "meal:save").performClick()
            }
            awaitView(scenario, "meal:status", s(R.string.draft_saved))
        }
        SqliteMealRepository(context, name).use {
            val draft = (it.read(MealKind.DRAFT) as MealRead.Loaded).records.single()
            assertEquals(DishReference("copy-dish", 1), draft.copiedFrom)
            assertEquals(complete, draft.content)
        }
    }

    @Test fun listAndFormFitExpandedLayoutsAtLargeFontInBothThemes() {
        val dish = MealRecord("fit-dish", 1, MealKind.DISH, MealContent(
            name = draftField("Plato sintético con un nombre largo para comprobar el ajuste a pantalla"),
            carbs = draftField("45,5"), protein = draftField("sin validar"), notes = draftField("Notas largas ".repeat(6))))
        val repository = object : MealRepository, MealSelectionRepository {
            override fun read(kind: MealKind) = MealRead.Loaded(listOf(dish).filter { it.kind == kind })
            override fun save(editor: MealRecord) = MealSave.Failed(MealFailure.SAVE_FAILED)
            override fun readSelection() = MealSelection.Missing
            override fun select(record: MealRecord) = MealSelection.Reviewed(record, record)
            override fun clearSelection() = MealSelection.Missing
        }
        lateinit var model: MealDraftModel
        val loaded = java.util.concurrent.CountDownLatch(1)
        instrumentation.runOnMainSync {
            model = MealDraftModel(MealDrafts(repository, MealIds { "fit-new" }), Closeable {}, null,
                org.bolusai.meals.ReviewMealSelection(repository))
            model.changed = { if (model.lists[MealKind.DISH] != null) loaded.countDown() }
            model.load(MealKind.DISH)
        }
        try {
            assertTrue(loaded.await(5, java.util.concurrent.TimeUnit.SECONDS))
            launch().use { scenario ->
                scenario.onActivity { activity ->
                    assertFits(activity, model, "meal:edit:fit-dish")
                    model.edit(dish)
                    assertFits(activity, model, "meal:status")
                    model.update(dish.content.copy(fat = draftField("3")))
                    assertTrue(model.dirty)
                    assertFits(activity, model, "meal:discard:bottom")
                }
            }
        } finally { instrumentation.runOnMainSync { model.dispose() } }
    }

    private fun assertFits(activity: MainActivity, model: MealDraftModel, expectedTag: String) {
        // Representative expanded portrait/landscape viewports and a phone, not a claim about hardware pixels.
        for ((widthDp, heightDp) in listOf(840 to 900, 900 to 840, 411 to 914)) {
            for (scale in listOf(1f, 1.8f)) for (night in listOf(false, true)) {
                val configuration = android.content.res.Configuration(activity.resources.configuration).apply {
                    screenWidthDp = widthDp; screenHeightDp = heightDp; fontScale = scale
                    uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                        if (night) android.content.res.Configuration.UI_MODE_NIGHT_YES
                        else android.content.res.Configuration.UI_MODE_NIGHT_NO
                }
                val themed = android.view.ContextThemeWrapper(activity.createConfigurationContext(configuration),
                    R.style.Theme_BolusAiNext)
                val shell = android.view.LayoutInflater.from(themed).inflate(R.layout.activity_main, null)
                val panel = shell.findViewById<LinearLayout>(R.id.screen_content)
                shell.findViewById<TextView>(R.id.screen_title).setText(R.string.dish_library)
                MealDraftScreen(themed, panel, model) {}.render(MealKind.DISH)
                val density = themed.resources.displayMetrics.density
                val width = (widthDp * density).toInt()
                val height = (heightDp * density).toInt()
                shell.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                shell.layout(0, 0, width, height)
                assertNotNull(expectedTag, panel.findViewWithTag<View>(expectedTag))
                descendants(shell).filterIsInstance<TextView>().filter { it.isVisible }.forEach {
                    assertTrue("No width: ${it.tag}", it.width > 0)
                    assertTrue("Clipped text: ${it.tag} «${it.text}» ${it.layout.height} in ${it.height}", it.layout.height <=
                        it.height - it.compoundPaddingTop - it.compoundPaddingBottom)
                    for (line in 0 until it.layout.lineCount) assertEquals(0, it.layout.getEllipsisCount(line))
                }
            }
        }
    }
}
