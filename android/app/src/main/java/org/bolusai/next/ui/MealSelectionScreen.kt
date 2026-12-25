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
    /** Folded state of «Más datos de la comida», kept by Bolo while it repaints. */
    private val folds: MutableMap<String, Boolean> = mutableMapOf(),
    private val edit: (MealRecord) -> Unit,
) {
    private val kit = FormKit(context)
    private val pieces = Pieces(context)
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
        // Without a chosen meal there is nothing to frame but its words.
        box = if (model.selection is MealSelection.Reviewed) LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "selection:card"
            clipChildren = false
            content.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = kit.dp(10) })
        } else kit.views.card(content, "selection:card")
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
                val labels = listOf(R.string.draft_name, R.string.draft_carbs, R.string.draft_fat,
                    R.string.draft_protein, R.string.draft_fiber, R.string.draft_notes)
                val tags = listOf("name", "carbs", "fat", "protein", "fiber", "notes")
                val values = record.content.fields.map { field ->
                    when (field) {
                        DraftField.Missing -> context.getString(R.string.draft_missing)
                        is DraftField.Entered -> field.text
                    }
                }
                // ADR 0126: the plate with what the meal carries, from edge to edge; without the three amounts there is no
                // ring. Under it the exact captured text the calculation will use, as before.
                val amount = (1..3).map { values[it].replace(',', '.').toDoubleOrNull()?.takeIf { value -> value.isFinite() && value >= 0 } }
                val parts = if (amount.any { it == null }) emptyList() else listOf(Part(amount[0]!!, R.color.carbs_fill),
                    Part(amount[2]!!, R.color.tone_teal), Part(amount[1]!!, R.color.tone_violet))
                box.addView(PlatePicture(context).show(parts, context.getString(R.string.draft_name_plate),
                    if (amount[0] == null) values[1] else "${values[1].replace('.', ',')} g", context.getString(R.string.plate_carbs)),
                    LinearLayout.LayoutParams(-1, -2).apply {
                        marginStart = -content.paddingLeft
                        marginEnd = -content.paddingRight
                        topMargin = -content.paddingTop
                    })
                kit.views.title(box, values[0], "selection:name").apply {
                    setTextIsSelectable(true)
                    gravity = android.view.Gravity.CENTER
                }
                val amounts = pieces.cells(box)
                listOf(1 to R.color.carbs_text, 3 to R.color.tone_teal, 2 to R.color.tone_violet, 4 to R.color.glucose_in)
                    .forEach { (index, ink) ->
                        val cell = pieces.stat(amounts, values[index], context.getString(labels[index]), ink, "selection:${tags[index]}")
                        (cell.getChildAt(0) as android.widget.TextView).setTextIsSelectable(true)
                    }
                // ADR 0034: no revision number is shown; a later save of the meal is named as a change.
                val status = if (state.obsolete) {
                    kit.views.text(box, context.getString(R.string.meal_selection_obsolete), "selection:status", 14f,
                        ink = R.color.error_text)
                } else kit.views.help(box, context.getString(R.string.meal_selection_pinned), "selection:status")
                status.gravity = android.view.Gravity.CENTER
                val grams = record.content.basis == NutritionBasis.TOTAL_GRAMS
                // An undeclared basis stops the calculation: a real cause, always visible.
                if (!grams) label(context.getString(R.string.meal_selection_basis_missing), "selection:basis")
                // Owner decision 2026-11-28: the code stays in the view for traceability; only a real cause is visible.
                label(state.blockCode, "selection:block").isVisible = state.obsolete
                val details = android.widget.LinearLayout(context).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    tag = "${BolusLayout.SELECTION_DETAILS}:body"
                    isVisible = folds[BolusLayout.SELECTION_DETAILS] == true
                }
                // Side by side; stacked with large fonts so no label is squeezed.
                val actions = kit.views.horizontal(box).apply {
                    if (context.resources.configuration.fontScale > 1.3f) orientation = android.widget.LinearLayout.VERTICAL
                    gravity = android.view.Gravity.CENTER
                }
                kit.views.inline(actions, context.getString(R.string.meal_selection_edit), "selection:edit", !model.busy) {
                    // The form opens the latest saved record; the pinned snapshot stays unchanged.
                    edit(state.latest)
                }
                kit.views.inline(actions, context.getString(R.string.meal_selection_clear), "selection:clear", !model.busy) {
                    model.clearSelection()
                }
                // Owner request 2026-12-04: where the meal comes from, its basis and its notes are folded here.
                kit.views.inline(actions, context.getString(R.string.meal_selection_details),
                    "${BolusLayout.SELECTION_DETAILS}:toggle", true) {
                    details.isVisible = !details.isVisible
                    folds[BolusLayout.SELECTION_DETAILS] = details.isVisible
                }
                box.addView(details, android.widget.LinearLayout.LayoutParams(-1, -2))
                kit.views.help(details, context.getString(if (record.kind == MealKind.DISH) R.string.dish_library
                    else R.string.draft_library), "selection:identity")
                kit.views.help(details, context.getString(if (record.copiedFrom != null) R.string.meal_selection_copy
                    else R.string.meal_selection_manual), "selection:origin")
                // ADR 0043: the foods the totals add up, as saved, so a correction is visible where the meal is used.
                record.content.foods?.let { foods ->
                    kit.views.help(details, context.getString(R.string.meal_foods_title, foods.size))
                    kit.views.text(details, foods.joinToString("\n") { food ->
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
                if (grams) kit.views.help(details, context.getString(R.string.meal_selection_grams), "selection:basis")
                val notes = values[tags.indexOf("notes")]
                kit.views.help(details, context.getString(R.string.draft_notes))
                // Notes can be long (an imported meal keeps its import record): small and folded to a
                // few lines until asked for. The text itself is never changed.
                val notesView = kit.views.text(details, notes, "selection:notes", 13f, ink = R.color.secondary_text).apply {
                    setTextIsSelectable(true)
                    maxLines = NOTES_FOLDED_LINES
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                if (notes.lines().size > NOTES_FOLDED_LINES || notes.length > NOTES_FOLDED_CHARS) {
                    kit.views.inline(details, context.getString(R.string.meal_selection_notes_toggle),
                        "selection:notes_toggle", true) {
                        val folded = notesView.maxLines == NOTES_FOLDED_LINES
                        notesView.maxLines = if (folded) Int.MAX_VALUE else NOTES_FOLDED_LINES
                        notesView.ellipsize = if (folded) null else android.text.TextUtils.TruncateAt.END
                    }
                }
            }
        }
    }
}
