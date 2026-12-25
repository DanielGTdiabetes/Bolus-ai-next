package org.bolusai.next.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.ViewModel
import org.bolusai.foods.Food
import org.bolusai.foods.FoodCatalog
import org.bolusai.foods.FoodPortions
import org.bolusai.foods.GramsInput
import org.bolusai.next.R
import org.bolusai.scale.ScaleUse

/**
 * State of «Base de alimentos» (ADR 0044): search, category and the food open for grams. Memory only; what is added
 * goes to «Mi plato» (ADR 0121).
 */
internal class FoodCatalogModel : ViewModel() {
    var search: String = ""
    /** Null is «Todos». */
    var category: String? = null
    var openFood: String? = null
    var grams: String = ""
    /** A weight brought from the scale with «Usar peso» (ADR 0075): the grams of the next food chosen. */
    var scaleGrams: String? = null
    /** ADR 0121: the grams are those the connected scale shows, until the person types others. */
    var followScale = false
    /** The grams come from the scale, so the scale is tared once the food is added. */
    var weighed = false
}

/**
 * bolus_ai's food database as a local, offline screen (ADR 0044): search and categories, grams of a food to its
 * carbohydrates and raciones, and «Mi plato» (ADR 0121) above the search. A plate is built ingredient by ingredient
 * without leaving it: choose the food, see its weight, «Añadir al plato», and the search is empty for the next one.
 */
internal class FoodCatalogScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: FoodCatalogModel,
    /** The weight of the connected scale right now, or why there is none; null when no scale is connected. */
    private val weigh: (() -> ScaleUse)? = null,
    private val renderPlate: (LinearLayout) -> Unit,
    /** Adds the food with those grams to the plate; the last value says that they come from the scale. False if it was not stored. */
    private val add: (Food, String, Boolean) -> Boolean,
    private val repaint: () -> Unit,
) {
    private val kit = FormKit(context)
    private val ui = kit.views
    private fun dp(value: Int) = ui.dp(value)
    private fun s(resource: Int, vararg args: Any): String = context.getString(resource, *args)
    private lateinit var plateBox: LinearLayout
    private lateinit var scaleBox: LinearLayout
    private lateinit var results: LinearLayout
    private lateinit var count: TextView
    private lateinit var search: EditText
    private var gramsField: EditText? = null
    private var scaleCause: TextView? = null
    private var settingGrams = false

    fun render() {
        plateBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            content.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        renderPlate(plateBox)
        scaleBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            content.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        scaleWeight()
        searchField()
        categories()
        count = ui.help(content, "", "foods:count")
        ui.help(content, s(R.string.foods_ration_help), "foods:ration")
        results = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            content.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        results()
        ui.help(content, s(R.string.foods_source, FoodCatalog.SOURCE, FoodCatalog.VERSION), "foods:source")
    }

    private fun searchField() {
        EditText(context).apply {
            search = this
            tag = "foods:search"
            setText(model.search)
            setHint(R.string.foods_search_hint)
            contentDescription = s(R.string.foods_search_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setTextColor(context.getColor(R.color.primary_text))
            setHintTextColor(context.getColor(R.color.secondary_text))
            minHeight = dp(52)
            setSingleLine()
            content.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            Surfaces.field(this) // ADR 0103
            // Only the list is rebuilt while typing, so the field keeps its focus and keyboard.
            doAfterTextChanged { model.search = it?.toString().orEmpty(); results() }
        }
    }

    private fun categories() {
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            content.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; scroll.addView(this) }
        val chips = mutableListOf<Pair<String?, Button>>()
        fun paint() = chips.forEach { (category, chip) ->
            val selected = category == model.category
            chip.isSelected = selected
            chip.setTextColor(context.getColor(if (selected) R.color.primary_text else R.color.secondary_text))
            chip.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            chip.background = RippleDrawable(PressFeedback.ripple(context),
                GradientDrawable().apply {
                    setColor(context.getColor(if (selected) R.color.segment_selected else R.color.button_surface))
                    cornerRadius = dp(24).toFloat()
                    setStroke(dp(1), context.getColor(if (selected) R.color.accent else R.color.button_border))
                }, null)
        }
        (listOf<String?>(null) + FoodCatalog.categories).forEach { category ->
            val chip = Button(context).apply {
                text = category ?: s(R.string.foods_all)
                tag = "foods:category:${category ?: "all"}"
                isAllCaps = false
                textSize = 14f
                minHeight = dp(48)
                minimumHeight = dp(48)
                stateListAnimator = null
                setPadding(dp(14), dp(6), dp(14), dp(6))
                setOnClickListener { model.category = category; model.openFood = null; paint(); results() }
                row.addView(this, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
            }
            chips += category to chip
        }
        paint()
    }

    private fun results() {
        results.removeAllViews()
        gramsField = null
        val foods = FoodCatalog.search(model.search, model.category)
        count.text = context.resources.getQuantityString(R.plurals.foods_count, foods.size, foods.size)
        if (foods.isEmpty()) ui.help(results, s(R.string.foods_none), "foods:none")
        else {
            // ADR 0126: one card with a row and a bar per food; the bar is the share of its 100 g that are carbohydrates.
            val card = ui.card(results, "foods:list")
            foods.forEachIndexed { index, food -> if (index > 0) ui.divider(card); food(card, food) }
        }
    }

    private fun food(parent: LinearLayout, food: Food) {
        val open = model.openFood == food.name
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "foods:item:${food.name}"
            setPadding(if (open) dp(14) else 0, dp(8), if (open) dp(14) else 0, dp(8))
            if (open) background = Surfaces.box(context, R.color.field_background, R.color.accent, 16f)
            parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        val head = ui.horizontal(card)
        ui.text(head, food.name, "foods:name:${food.name}", 16f, bold = true).apply {
            setTextIsSelectable(false)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        ui.text(head, s(R.string.foods_carbs, FoodPortions.tenthsText(Math.round(food.carbsPer100g * 10))), size = 16f, bold = true).apply {
            setTextIsSelectable(false)
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) }
        }
        card.addView(LevelBar(context).show(food.carbsPer100g / 100.0, R.color.carbs_fill),
            LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(2); bottomMargin = dp(4) })
        ui.help(card, s(R.string.foods_line, food.category, glycemic(food.glycemicIndex))).setTextIsSelectable(false)
        ui.help(card, s(R.string.foods_measure, food.measure ?: s(R.string.foods_measure_missing))).setTextIsSelectable(false)
        card.isClickable = true
        card.isFocusable = true
        card.foreground = Surfaces.ripple(context, null, radius = 16f)
        card.setOnClickListener {
            model.openFood = if (open) null else food.name
            model.grams = if (open) "" else model.scaleGrams.orEmpty()
            model.followScale = !open && model.scaleGrams == null && weigh != null
            model.weighed = !open && (model.scaleGrams != null || model.followScale)
            results()
        }
        if (!open) return
        val row = kit.columns(card)
        val gramsCell = kit.cell(row)
        val outCell = kit.cell(row)
        val shown = ui.text(outCell, "", "foods:portion", 17f, bold = true, ink = R.color.carbs_text)
        val add = ui.primary(card, s(R.string.foods_add), "foods:add", false) {
            // With a weight on the scale this food is weighed even if its grams were touched up: without a tare that weight
            // would be counted again in the next one.
            val stored = add(food, model.grams, model.weighed || weigh?.invoke() is ScaleUse.Grams)
            if (stored) {
                model.openFood = null
                model.grams = ""
                model.scaleGrams = null
                model.followScale = false
                model.weighed = false
                model.search = ""
                model.category = null
            }
            repaint()
        }
        fun update() {
            when (val input = FoodPortions.grams(model.grams)) {
                GramsInput.Blank -> { shown.text = s(R.string.foods_portion_blank); ui.enable(add, false) }
                GramsInput.Invalid -> { shown.text = s(R.string.foods_grams_invalid); ui.enable(add, false) }
                is GramsInput.Valid -> {
                    shown.text = s(R.string.foods_portion, FoodPortions.tenthsText(FoodPortions.carbsTenths(food, input.grams)),
                        FoodPortions.rations(food, input.grams))
                    ui.enable(add, true)
                }
            }
        }
        gramsField = kit.field(gramsCell, s(R.string.foods_grams), "foods:grams", model.grams) {
            model.grams = it
            if (!settingGrams) { model.followScale = false; model.weighed = false }
            update()
        }.also { if (!model.followScale) it.requestFocus() }
        update()
        // ADR 0075: with the scale connected, the food on it is weighed from here, one ingredient after another.
        if (weigh != null) {
            scaleCause = ui.help(card, "", "foods:scale_cause").apply { visibility = View.GONE }
            ui.secondary(card, s(R.string.foods_use_scale), "foods:use_scale", true) {
                model.followScale = true
                model.weighed = true
                followScale()
            }
            followScale()
        }
    }

    /** ADR 0121: the grams of the open food follow the scale as its weight arrives, without rebuilding the list. */
    fun followScale() {
        val field = gramsField ?: return
        if (!model.followScale || weigh == null) return
        val use = weigh.invoke()
        val grams = (use as? ScaleUse.Grams)?.grams?.toString().orEmpty()
        if (field.text.toString() != grams) {
            settingGrams = true
            field.setText(grams)
            settingGrams = false
        }
        scaleCause?.apply {
            text = (use as? ScaleUse.Unavailable)?.let { ScaleText.cause(it.code) }.orEmpty()
            visibility = if (use is ScaleUse.Unavailable) View.VISIBLE else View.GONE
        }
    }

    /** Puts the cursor in the empty search, for the next ingredient. */
    fun focusSearch() { search.requestFocus() }

    /** The weight brought from Báscula, until a food takes it or the user drops it. */
    private fun scaleWeight() {
        scaleBox.removeAllViews()
        val grams = model.scaleGrams ?: return
        val line = ui.horizontal(scaleBox)
        TextView(context).apply {
            text = s(R.string.foods_scale_weight, grams)
            tag = "foods:scale_weight"
            textSize = 15f
            setTextColor(context.getColor(R.color.primary_text))
            line.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
        ui.inline(line, s(R.string.foods_remove), "foods:scale_weight:remove", true) {
            model.scaleGrams = null
            scaleWeight()
        }
    }

    private fun glycemic(index: Int?): String = when {
        index == null || index == 0 -> s(R.string.foods_gi_missing)
        // bolus_ai's colour bands of the index (FoodDatabasePage.getGIRating): labels only, nothing is calculated.
        index >= 70 -> s(R.string.foods_gi, index, s(R.string.foods_gi_high))
        index >= 55 -> s(R.string.foods_gi, index, s(R.string.foods_gi_medium))
        else -> s(R.string.foods_gi, index, s(R.string.foods_gi_low))
    }
}
