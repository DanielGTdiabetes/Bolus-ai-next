package org.bolusai.next.ui

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.isVisible
import org.bolusai.meals.DraftField
import org.bolusai.meals.MealFood
import org.bolusai.meals.MealFoodInput
import org.bolusai.meals.MealFoodProblem
import org.bolusai.meals.MealFoods
import org.bolusai.meals.editText
import org.bolusai.next.R

/**
 * ADR 0043: the foods of a meal made of them, as `bolus_ai` lets the user correct a MyFitnessPal meal before using it.
 * Each food opens a small form to correct its name, quantity and grams or to remove it, and «Añadir alimento» adds one.
 * Every change only updates the meal form ([change]); the meal's own «Guardar» saves it, and «Descartar cambios» undoes
 * it. Nothing here calculates: the totals are the shared sum of [MealFoods].
 */
internal class MealFoodsSection(
    private val context: Context,
    private val ui: ProfileViews,
    private val enabled: Boolean,
    private val change: (List<MealFood>) -> Unit,
) {
    private fun s(resource: Int, vararg args: Any): String = context.getString(resource, *args)

    fun render(parent: LinearLayout, foods: List<MealFood>) {
        val card = ui.card(parent, "meal:foods")
        ui.title(card, s(R.string.meal_foods_title, foods.size), "meal:foods:title")
        if (foods.isEmpty()) {
            ui.text(card, s(R.string.meal_foods_empty), "meal:foods:empty", 14f, ink = R.color.non_authoritative_text)
        } else {
            ui.help(card, s(R.string.meal_foods_help), "meal:foods:help")
        }
        foods.forEachIndexed { index, food -> row(card, foods, index, food) }
        ui.secondary(card, s(R.string.meal_food_add), "meal:foods:add", enabled) { dialog(foods, null) }
    }

    private fun row(parent: LinearLayout, foods: List<MealFood>, index: Int, food: MealFood) {
        val name = food.name.editText()
        if (index > 0) ui.divider(parent)
        val pieces = Pieces(context)
        val row = pieces.row(parent, R.drawable.ic_meal, DuoTone.AMBER, name, (food.quantity as? DraftField.Entered)?.text, 40)
        row.tag = "meal:food:$index"
        ui.text(row, shown(food.carbs), size = 16f, bold = true,
            ink = if (food.carbs is DraftField.Entered) R.color.carbs_text else R.color.non_authoritative_text)
            .layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = ui.dp(8) }
        pieces.chevron(row)
        for (i in 0 until Pieces.words(row).childCount) (Pieces.words(row).getChildAt(i) as? TextView)?.setTextIsSelectable(false)
        row.isClickable = enabled
        row.isFocusable = enabled
        row.contentDescription = listOfNotNull(s(R.string.meal_food_open, name), (food.quantity as? DraftField.Entered)?.text,
            s(R.string.meal_food_spoken, shown(food.carbs))).joinToString(", ")
        row.foreground = Surfaces.ripple(context, null, radius = 12f)
        row.setOnClickListener { if (enabled) dialog(foods, index) }
    }

    private fun shown(field: DraftField) = when (field) {
        DraftField.Missing -> s(R.string.draft_missing)
        is DraftField.Entered -> "${field.text} g"
    }

    /** The food form: [index] is the food corrected, or `null` to add one at the end. */
    private fun dialog(foods: List<MealFood>, index: Int?) {
        val food = index?.let { foods[it] }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0)
        }
        fun field(label: String, tag: String, value: DraftField?, numeric: Boolean): EditText {
            val caption = TextView(context).apply {
                text = label
                setTextColor(context.getColor(R.color.secondary_text))
                body.addView(this)
            }
            return EditText(context).apply {
                id = View.generateViewId()
                this.tag = "meal:food:field:$tag"
                inputType = if (numeric) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                    else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                setText(value?.editText().orEmpty())
                setHint(R.string.draft_missing)
                minHeight = ui.dp(48)
                body.addView(this, LinearLayout.LayoutParams(-1, -2))
                Surfaces.field(this) // ADR 0103
                caption.labelFor = id
            }
        }
        val name = field(s(R.string.draft_name), "name", food?.name, false)
        val quantity = field(s(R.string.meal_food_quantity), "quantity", food?.quantity, false)
        val carbs = field(s(R.string.meal_food_grams, s(R.string.draft_carbs)), "carbs", food?.carbs, true)
        val fat = field(s(R.string.meal_food_grams, s(R.string.draft_fat)), "fat", food?.fat, true)
        val protein = field(s(R.string.meal_food_grams, s(R.string.draft_protein)), "protein", food?.protein, true)
        val fiber = field(s(R.string.meal_food_grams, s(R.string.draft_fiber)), "fiber", food?.fiber, true)
        val problem = TextView(context).apply {
            tag = "meal:food:problem"
            setTextColor(context.getColor(R.color.non_authoritative_text))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            isVisible = false
            body.addView(this)
        }
        val builder = AlertDialog.Builder(context)
            .setTitle(if (food == null) R.string.meal_food_new else R.string.meal_food_edit)
            .setView(ScrollView(context).apply { addView(body) })
            .setPositiveButton(R.string.meal_food_apply, null)
            .setNegativeButton(R.string.meal_food_cancel, null)
        if (index != null) builder.setNeutralButton(R.string.meal_food_remove, null)
        val dialog = builder.create()
        dialog.setOnShowListener {
            // Set here so an invalid field keeps the dialog open with its reason.
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                when (val input = MealFoods.read(name.text.toString(), quantity.text.toString(), carbs.text.toString(),
                    fat.text.toString(), protein.text.toString(), fiber.text.toString(), food)) {
                    is MealFoodInput.Invalid -> {
                        problem.text = input.problems.joinToString("\n") { problemText(it) }
                        problem.isVisible = true
                    }
                    is MealFoodInput.Valid -> {
                        dialog.dismiss()
                        change(if (index == null) foods + input.food
                            else foods.mapIndexed { at, old -> if (at == index) input.food else old })
                    }
                }
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                AlertDialog.Builder(context).setMessage(s(R.string.meal_food_remove_question, food!!.name.editText()))
                    .setNegativeButton(R.string.meal_food_cancel, null)
                    .setPositiveButton(R.string.meal_food_remove) { _, _ ->
                        dialog.dismiss()
                        change(foods.filterIndexed { at, _ -> at != index })
                    }.show()
            }
        }
        dialog.show()
    }

    private fun problemText(problem: MealFoodProblem): String = when (problem) {
        MealFoodProblem.NAME_MISSING -> s(R.string.meal_food_name_missing)
        MealFoodProblem.CARBS_INVALID -> s(R.string.meal_food_invalid, s(R.string.draft_carbs))
        MealFoodProblem.FAT_INVALID -> s(R.string.meal_food_invalid, s(R.string.draft_fat))
        MealFoodProblem.PROTEIN_INVALID -> s(R.string.meal_food_invalid, s(R.string.draft_protein))
        MealFoodProblem.FIBER_INVALID -> s(R.string.meal_food_invalid, s(R.string.draft_fiber))
    }
}
