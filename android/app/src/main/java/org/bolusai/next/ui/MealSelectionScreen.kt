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
                label(context.getString(if (record.kind == MealKind.DISH) R.string.dish_library else R.string.draft_library),
                    "selection:identity")
                label(context.getString(if (record.copiedFrom != null) R.string.meal_selection_copy
                    else R.string.meal_selection_manual), "selection:origin")
                val labels = listOf(R.string.draft_name, R.string.draft_carbs, R.string.draft_fat,
                    R.string.draft_protein, R.string.draft_fiber, R.string.draft_notes)
                val tags = listOf("name", "carbs", "fat", "protein", "fiber", "notes")
                record.content.fields.forEachIndexed { index, field ->
                    // Name on the left and the exact captured text on the right.
                    kit.views.row(box, context.getString(labels[index]), when (field) {
                        DraftField.Missing -> context.getString(R.string.draft_missing)
                        is DraftField.Entered -> field.text
                    }, "selection:${tags[index]}")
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
