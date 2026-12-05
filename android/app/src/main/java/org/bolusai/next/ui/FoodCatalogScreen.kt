package org.bolusai.next.ui

import android.content.Context
import android.content.res.ColorStateList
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
import org.bolusai.foods.FoodPlate
import org.bolusai.foods.FoodPortions
import org.bolusai.foods.GramsInput
import org.bolusai.next.R
import org.bolusai.scale.ScaleUse

/**
 * State of «Base de alimentos» (ADR 0044): search, category, the food open for grams and the plate. Memory only, as
 * bolus_ai's page: nothing is saved, and the plate only fills Bolo's manual carbohydrates.
 */
internal class FoodCatalogModel : ViewModel() {
    var search: String = ""
    /** Null is «Todos». */
    var category: String? = null
    var openFood: String? = null
    var grams: String = ""
    var plate = FoodPlate()
    /** A weight brought from the scale with «Usar peso» (ADR 0075): the grams of the next food chosen. */
    var scaleGrams: String? = null
}

/**
 * bolus_ai's food database as a local, offline screen (ADR 0044): search and categories, grams of a food to its
 * carbohydrates and raciones, and a plate whose total goes to Bolo as the manual carbohydrates. Fat, protein and fiber
 * of the catalog are not known, so Bolo's manual fields for them are left blank, as bolus_ai leaves them.
 */
internal class FoodCatalogScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: FoodCatalogModel,
    /** The weight of the connected scale right now, or why there is none; null when no scale is connected. */
    private val weigh: (() -> ScaleUse)? = null,
    private val sendToBolus: (carbs: String) -> Unit,
) {
    private val kit = FormKit(context)
    private val ui = kit.views
    private fun dp(value: Int) = ui.dp(value)
    private fun s(resource: Int, vararg args: Any): String = context.getString(resource, *args)
    private lateinit var plateBox: LinearLayout
    private lateinit var scaleBox: LinearLayout
    private lateinit var results: LinearLayout
    private lateinit var count: TextView

    fun render() {
        ui.title(content, s(R.string.foods), "foods:title", 20f)
        ui.help(content, s(R.string.foods_ration_help), "foods:ration")
        plateBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            content.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        plate()
        scaleBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            content.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        scaleWeight()
        searchField()
        categories()
        count = ui.help(content, "", "foods:count")
        results = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            content.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        results()
        ui.help(content, s(R.string.foods_source, FoodCatalog.SOURCE, FoodCatalog.VERSION), "foods:source")
    }

    private fun searchField() {
        EditText(context).apply {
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
            chip.setTextColor(context.getColor(if (selected) R.color.accent else R.color.secondary_text))
            chip.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            chip.background = RippleDrawable(ColorStateList.valueOf(context.getColor(R.color.accent_surface)),
                GradientDrawable().apply {
                    setColor(context.getColor(if (selected) R.color.accent_surface else R.color.page_background))
                    cornerRadius = dp(20).toFloat()
                    setStroke(dp(1), context.getColor(R.color.status_border))
                }, null)
        }
        (listOf<String?>(null) + FoodCatalog.categories).forEach { category ->
            val chip = Button(context).apply {
                text = category ?: s(R.string.foods_all)
                tag = "foods:category:${category ?: "all"}"
                isAllCaps = false
                textSize = 14f
                minHeight = dp(44)
                minimumHeight = dp(44)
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
        val foods = FoodCatalog.search(model.search, model.category)
        count.text = context.resources.getQuantityString(R.plurals.foods_count, foods.size, foods.size)
        if (foods.isEmpty()) ui.help(results, s(R.string.foods_none), "foods:none")
        foods.forEach { food(it) }
    }

    private fun food(food: Food) {
        val open = model.openFood == food.name
        val card = ui.card(results, "foods:item:${food.name}")
        ui.text(card, food.name, "foods:name:${food.name}", 16f, bold = true)
        ui.help(card, s(R.string.foods_line, food.category, FoodPortions.tenthsText(Math.round(food.carbsPer100g * 10)),
            glycemic(food.glycemicIndex)))
        ui.help(card, s(R.string.foods_measure, food.measure ?: s(R.string.foods_measure_missing)))
        card.isClickable = true
        card.isFocusable = true
        card.contentDescription = food.name
        card.setOnClickListener {
            model.openFood = if (open) null else food.name
            model.grams = if (open) "" else model.scaleGrams.orEmpty()
            results()
        }
        if (!open) return
        val row = kit.columns(card)
        val gramsCell = kit.cell(row)
        val outCell = kit.cell(row)
        val shown = ui.text(outCell, "", "foods:portion", 15f, bold = true)
        val add = ui.primary(card, s(R.string.foods_add), "foods:add", false) {
            model.plate.add(food, model.grams)?.let {
                model.plate = it
                model.openFood = null
                model.grams = ""
                model.scaleGrams = null
                plate()
                scaleWeight()
                results()
            }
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
        kit.field(gramsCell, s(R.string.foods_grams), "foods:grams", model.grams) { model.grams = it; update() }
            .requestFocus()
        update()
        // ADR 0075: with the scale connected, the food on it is weighed from here, one ingredient after another.
        if (weigh != null) {
            val cause = ui.help(card, "", "foods:scale_cause").apply { visibility = View.GONE }
            ui.secondary(card, s(R.string.foods_use_scale), "foods:use_scale", true) {
                when (val use = weigh.invoke()) {
                    is ScaleUse.Grams -> { model.grams = use.grams.toString(); results() }
                    is ScaleUse.Unavailable -> { cause.text = ScaleText.cause(use.code); cause.visibility = View.VISIBLE }
                }
            }
        }
    }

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

    private fun plate() {
        plateBox.removeAllViews()
        val plate = model.plate
        if (plate.items.isEmpty()) return
        val card = kit.card(plateBox, s(R.string.foods_plate), "foods:plate")
        plate.items.forEachIndexed { index, item ->
            val line = ui.horizontal(card)
            TextView(context).apply {
                text = s(R.string.foods_plate_item, item.foodName, item.gramsText, FoodPortions.tenthsText(item.carbsTenths))
                tag = "foods:plate:item:$index"
                textSize = 15f
                setTextColor(context.getColor(R.color.primary_text))
                line.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
            }
            ui.inline(line, s(R.string.foods_remove), "foods:plate:remove:$index", true) {
                model.plate = model.plate.remove(index)
                plate()
            }
        }
        ui.text(card, s(R.string.foods_plate_total, plate.totalText), "foods:plate:total", 17f, bold = true)
        ui.primary(card, s(R.string.foods_to_bolus), "foods:to_bolus", true) {
            val total = model.plate.totalText
            model.plate = FoodPlate()
            sendToBolus(total)
        }
        ui.secondary(card, s(R.string.foods_clear), "foods:plate:clear", true) {
            model.plate = FoodPlate()
            plate()
        }
    }
}
