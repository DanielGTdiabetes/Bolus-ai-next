package org.bolusai.next.ui

import android.content.Context
import android.widget.LinearLayout
import androidx.core.view.isVisible
import org.bolusai.meals.*
import org.bolusai.next.R

/** Displays exact captured text. No nutritional interpretation or implied validity. */
internal class MealSelectionScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: MealDraftModel,
    private val edit: (MealRecord) -> Unit,
) {
    private val kit = FormKit(context)
    private lateinit var box: LinearLayout

    private fun label(text: String, tag: String) = kit.views.text(box, text, tag)

    private fun action(resource: Int, tag: String, run: () -> Unit) =
        kit.views.secondary(box, context.getString(resource), tag, !model.busy, run)

    private companion object {
        /** Display sizes of the folded notes; technical, not clinical. */
        const val NOTES_FOLDED_LINES = 3
        const val NOTES_FOLDED_CHARS = 160
    }

    fun render() {
        box = kit.views.card(content, "selection:card")
        when (val state = model.selection) {
            null -> label(context.getString(if (model.busy) R.string.draft_saving
                else R.string.draft_loading), "selection:loading")
            MealSelection.Missing -> label(context.getString(R.string.meal_selection_missing), "selection:status")
            is MealSelection.Failed -> {
                label(context.getString(R.string.meal_selection_failed, state.reason.code), "selection:status")
                action(R.string.draft_retry, "selection:retry") { model.refreshSelection() }
            }
            is MealSelection.Reviewed -> {
                val record = state.snapshot
                // ADR 0034: no revision number is shown; a later save of the meal is named as a change.
                label(context.getString(if (state.obsolete) R.string.meal_selection_obsolete
                    else R.string.meal_selection_pinned), "selection:status")
                kit.views.help(box, context.getString(if (record.kind == MealKind.DISH) R.string.dish_library
                    else R.string.draft_library), "selection:identity")
                kit.views.help(box, context.getString(if (record.copiedFrom != null) R.string.meal_selection_copy
                    else R.string.meal_selection_manual), "selection:origin")
                kit.views.divider(box)
                val labels = listOf(R.string.draft_name, R.string.draft_carbs, R.string.draft_fat,
                    R.string.draft_protein, R.string.draft_fiber, R.string.draft_notes)
                val tags = listOf("name", "carbs", "fat", "protein", "fiber", "notes")
                record.content.fields.forEachIndexed { index, field ->
                    val value = when (field) {
                        DraftField.Missing -> context.getString(R.string.draft_missing)
                        is DraftField.Entered -> field.text
                    }
                    if (tags[index] != "notes") {
                        // Name on the left and the exact captured text on the right.
                        kit.views.row(box, context.getString(labels[index]), value, "selection:${tags[index]}")
                    } else {
                        // Notes can be long (an imported meal keeps its import record): full width,
                        // small, and folded to a few lines until asked for. The text itself is never changed.
                        kit.views.divider(box)
                        kit.views.help(box, context.getString(labels[index]))
                        val notes = kit.views.text(box, value, "selection:notes", 13f, ink = R.color.secondary_text).apply {
                            setTextIsSelectable(true)
                            maxLines = NOTES_FOLDED_LINES
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        }
                        if (value.lines().size > NOTES_FOLDED_LINES || value.length > NOTES_FOLDED_CHARS) {
                            kit.views.inline(box, context.getString(R.string.meal_selection_notes_toggle),
                                "selection:notes_toggle", true) {
                                val folded = notes.maxLines == NOTES_FOLDED_LINES
                                notes.maxLines = if (folded) Int.MAX_VALUE else NOTES_FOLDED_LINES
                                notes.ellipsize = if (folded) null else android.text.TextUtils.TruncateAt.END
                            }
                        }
                    }
                }
                // ADR 0043: the foods the totals add up, as saved, so a correction is visible where the meal is used.
                record.content.foods?.let { foods ->
                    kit.views.divider(box)
                    kit.views.help(box, context.getString(R.string.meal_foods_title, foods.size))
                    kit.views.text(box, foods.joinToString("\n") { food ->
                        val carbs = (food.carbs as? DraftField.Entered)?.let { "${it.text} g" }
                            ?: context.getString(R.string.draft_missing)
                        when (val quantity = food.quantity) {
                            DraftField.Missing -> context.getString(R.string.meal_food_row, food.name.editText(), carbs)
                            is DraftField.Entered -> context.getString(R.string.meal_food_row_quantity,
                                food.name.editText(), quantity.text, carbs)
                        }
                    }.ifEmpty { context.getString(R.string.meal_foods_empty) }, "selection:foods", 13f,
                        ink = R.color.secondary_text)
                }
                label(context.getString(if (record.content.basis == NutritionBasis.TOTAL_GRAMS)
                    R.string.meal_selection_grams else R.string.meal_selection_basis_missing), "selection:basis")
                // Owner decision 2026-11-28: the code stays in the view for traceability; only a real cause is visible.
                label(state.blockCode, "selection:block").isVisible = state.obsolete
                action(R.string.meal_selection_edit, "selection:edit") {
                    // The form opens the latest saved record; the pinned snapshot stays unchanged.
                    edit(state.latest)
                }
                action(R.string.meal_selection_clear, "selection:clear") { model.clearSelection() }
            }
        }
    }
}
