package org.bolusai.foods

import kotlin.math.floor

/**
 * One food of bolus_ai's catalog (ADR 0041), as bolus_ai ships it: carbohydrate grams per 100 g, glycemic index and
 * habitual measure. An absent index or measure stays absent; nothing here is estimated or completed.
 */
data class Food(
    val category: String,
    val name: String,
    val carbsPer100g: Double,
    val glycemicIndex: Int?,
    val measure: String?,
) {
    init {
        require(category.isNotBlank() && name.isNotBlank())
        require(carbsPer100g >= 0.0 && carbsPer100g.isFinite())
    }
}

/** The catalog, read-only and offline. Search and categories behave as bolus_ai's FoodDatabasePage. */
object FoodCatalog {
    const val LEGACY_SHA: String = FoodCatalogData.LEGACY_SHA
    const val VERSION: String = FoodCatalogData.VERSION
    const val SOURCE: String = FoodCatalogData.SOURCE
    val foods: List<Food> get() = FoodCatalogData.foods

    /** Categories in order of first appearance, as bolus_ai builds its chips from a Set. */
    val categories: List<String> by lazy { foods.map { it.category }.distinct() }

    fun find(name: String): Food? = foods.firstOrNull { it.name == name }

    /**
     * bolus_ai: the lower-cased name contains the lower-cased search text, within [category] when one is given.
     * Lower-casing is locale independent.
     */
    fun search(text: String, category: String? = null): List<Food> {
        val wanted = text.lowercase()
        return foods.filter { (category == null || it.category == category) && it.name.lowercase().contains(wanted) }
    }
}

/** Grams typed for a portion. Only a positive decimal with one optional '.' or ',' is accepted. */
sealed interface GramsInput {
    data object Blank : GramsInput
    data object Invalid : GramsInput
    data class Valid(val grams: Double, val text: String) : GramsInput
}

/**
 * Portion arithmetic of bolus_ai's FoodDatabasePage (`handleAddToCart`, `handleCheckout`, `raciones_calculadas`) at the
 * audited SHA, kept as a traced candidate rule (ADR 0041). Carbohydrates are handled in tenths of a gram so that the
 * total is the sum of the items exactly as shown.
 */
object FoodPortions {
    fun grams(input: String): GramsInput {
        val text = input.trim()
        if (text.isEmpty()) return GramsInput.Blank
        if (text.any { it != '.' && it != ',' && it !in '0'..'9' } || text.count { it == '.' || it == ',' } > 1) {
            return GramsInput.Invalid
        }
        val normal = text.replace(',', '.')
        if (normal.startsWith('.') || normal.endsWith('.') || normal.length > 9) return GramsInput.Invalid
        val grams = normal.toDouble()
        if (grams <= 0.0) return GramsInput.Invalid
        return GramsInput.Valid(grams, normal)
    }

    /** `Math.round(((ch * g) / 100) * 10)`: the carbohydrates of the portion in tenths of a gram. */
    fun carbsTenths(food: Food, grams: Double): Long = jsRound(food.carbsPer100g * grams / 100 * 10)

    /** `(ch * g) / 1000` as bolus_ai shows it: a whole number, or one decimal. Display only (1 ración = 10 g HC). */
    fun rations(food: Food, grams: Double): String {
        val value = food.carbsPer100g * grams / 1000
        return if (value % 1.0 == 0.0) value.toLong().toString() else tenthsText(jsRound(value * 10))
    }

    /** "12" or "12.3": the decimal text of a number of tenths, with '.' as Bolo's fields accept it. */
    fun tenthsText(tenths: Long): String {
        require(tenths >= 0)
        val whole = tenths / 10
        val tenth = tenths % 10
        return if (tenth == 0L) "$whole" else "$whole.$tenth"
    }

    /** JavaScript's Math.round for the non-negative values used here: halves go up. */
    private fun jsRound(value: Double): Long = floor(value + 0.5).toLong()
}

data class PlateItem(val foodName: String, val gramsText: String, val carbsTenths: Long)

/**
 * The plate of the catalog (bolus_ai's cart): foods with their grams, ephemeral and local. Nothing is saved, logged or
 * sent; its total only fills the carbohydrates of Bolo's manual form.
 */
data class FoodPlate(val items: List<PlateItem> = emptyList()) {
    val totalTenths: Long get() = items.sumOf { it.carbsTenths }
    val totalText: String get() = FoodPortions.tenthsText(totalTenths)

    /** Adds [food] with [grams], or returns null when the grams are not a valid positive amount. */
    fun add(food: Food, grams: String): FoodPlate? {
        val input = FoodPortions.grams(grams) as? GramsInput.Valid ?: return null
        return copy(items = items + PlateItem(food.name, input.text, FoodPortions.carbsTenths(food, input.grams)))
    }

    fun remove(index: Int): FoodPlate = if (index in items.indices) copy(items = items.filterIndexed { i, _ -> i != index }) else this
}
