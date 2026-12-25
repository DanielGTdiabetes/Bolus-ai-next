package org.bolusai.next.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import org.bolusai.meals.DraftField
import org.bolusai.next.R

/**
 * ADR 0126: the ring of a meal or a dish, shared out between its carbohydrates, protein and fat. It only draws the three
 * amounts as they were typed: with one of them missing or not a number there are no parts, never a share made with 0.
 */
internal object MealFigures {
    fun parts(carbs: DraftField, protein: DraftField, fat: DraftField): List<Part> {
        val amounts = listOf(carbs, protein, fat).map(::amount)
        if (amounts.any { it == null }) return emptyList()
        return listOf(R.color.carbs_fill, R.color.tone_teal, R.color.tone_violet).mapIndexed { index, ink -> Part(amounts[index]!!, ink) }
    }

    fun amount(field: DraftField): Double? = (field as? DraftField.Entered)?.text?.trim()?.replace(',', '.')?.toDoubleOrNull()
        ?.takeIf { it.isFinite() && it >= 0 }

    /** The ring with the carbohydrates in its centre, or the tile of a meal when there is nothing to share out. */
    fun ring(context: Context, parts: List<Part>, carbs: DraftField, unit: String? = null): View =
        if (parts.sumOf { it.size } <= 0.0) DuoIcon.tile(context, R.drawable.ic_meal, DuoTone.AMBER, 56)
        else PartsRing(context, if (unit == null) 7f else 12f).show(parts, amount(carbs)?.let {
            java.math.BigDecimal(it.toString()).stripTrailingZeros().toPlainString().replace('.', ',') }, unit)

    /** What each colour of the rings is. */
    fun legend(parent: LinearLayout) {
        val context = parent.context
        val ui = ProfileViews(context)
        val row = LinearLayout(context).apply {
            orientation = if (Pieces(context).stacks) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(8) })
        }
        listOf(R.string.legend_carbs to R.color.carbs_fill, R.string.legend_protein to R.color.tone_teal,
            R.string.legend_fat to R.color.tone_violet).forEach { (name, ink) ->
            val item = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; row.addView(this) }
            item.addView(View(context).apply { background = Surfaces.box(context, ink, null, 5f) },
                LinearLayout.LayoutParams(ui.dp(10), ui.dp(10)).apply { marginEnd = ui.dp(6) })
            ui.text(item, context.getString(name), size = 13f, ink = R.color.secondary_text).layoutParams =
                LinearLayout.LayoutParams(-2, -2).apply { marginEnd = ui.dp(16) }
        }
    }
}
