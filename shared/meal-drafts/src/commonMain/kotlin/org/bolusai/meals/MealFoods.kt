package org.bolusai.meals

import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs

/**
 * One food of a meal (ADR 0043). [name] is always entered; [quantity] is free text that is shown and never
 * interpreted. The four amounts are grams of the food as eaten, in canonical decimal text, or [DraftField.Missing]
 * when unknown: unknown is never `0` (AGENTS.md section 3).
 */
data class MealFood(
    val name: DraftField,
    val quantity: DraftField = DraftField.Missing,
    val carbs: DraftField = DraftField.Missing,
    val fat: DraftField = DraftField.Missing,
    val protein: DraftField = DraftField.Missing,
    val fiber: DraftField = DraftField.Missing,
) {
    init { require(name is DraftField.Entered) { "meal.food.name_missing" } }

    val amounts: List<DraftField> get() = listOf(carbs, fat, protein, fiber)
}

/** A field of the food form that cannot be taken as typed. Stable codes; they never carry values. */
enum class MealFoodProblem(val code: String) {
    NAME_MISSING("meal.food.name_missing"),
    CARBS_INVALID("meal.food.carbs_invalid"),
    FAT_INVALID("meal.food.fat_invalid"),
    PROTEIN_INVALID("meal.food.protein_invalid"),
    FIBER_INVALID("meal.food.fiber_invalid"),
}

sealed interface MealFoodInput {
    data class Valid(val food: MealFood) : MealFoodInput
    data class Invalid(val problems: List<MealFoodProblem>) : MealFoodInput
}

/**
 * The foods of a meal and their totals (ADR 0043). A total is the exact sum of its foods; it is unknown when there are
 * no foods or when any food has that amount unknown, never a partial sum. Nothing is rounded, limited or converted.
 */
object MealFoods {
    /** Format version of [encode]. A change of format is a new version, never a silent change. */
    const val FORMAT = "meal-foods-v1"

    /** The content with [foods] and its four totals recomputed from them. Name, notes and basis are kept. */
    fun withFoods(content: MealContent, foods: List<MealFood>): MealContent = content.copy(
        foods = foods,
        carbs = total(foods.map { it.carbs }),
        fat = total(foods.map { it.fat }),
        protein = total(foods.map { it.protein }),
        fiber = total(foods.map { it.fiber }),
    )

    /**
     * A stored amount: what [read] keeps (canonical, at most six integer digits) or what a MyFitnessPal import writes
     * (exact, trailing zeros removed, at most nine integer and three fractional digits).
     */
    private val STORED = Regex("^(0|[1-9][0-9]{0,8})(\\.[0-9]{0,2}[1-9])?$")

    /** Exact sum of [amounts]; [DraftField.Missing] if the list is empty or any term is missing or unreadable. */
    fun total(amounts: List<DraftField>): DraftField {
        if (amounts.isEmpty()) return DraftField.Missing
        var sum = 0L
        for (amount in amounts) {
            val text = (amount as? DraftField.Entered)?.text ?: return DraftField.Missing
            if (!STORED.matches(text)) return DraftField.Missing
            // Each term is below 10^12 thousandths, so no realistic list overflows a Long.
            sum += thousandths(text)
        }
        return DraftField.Entered(decimal(sum))
    }

    /**
     * Reads the food form. The name is required; an empty amount is unknown and an amount that is not a plain
     * non-negative decimal is rejected, so the form says which field to correct. Amounts are kept in canonical form.
     *
     * An amount left exactly as [original] stores it is kept as it is: a MyFitnessPal value such as `12.125` is exact
     * there, but typed it would be ambiguous in Spanish notation, so only a typed amount goes through the reader.
     */
    fun read(name: String, quantity: String, carbs: String, fat: String, protein: String, fiber: String,
             original: MealFood? = null): MealFoodInput {
        val problems = mutableListOf<MealFoodProblem>()
        if (name.isBlank()) problems += MealFoodProblem.NAME_MISSING
        fun amount(text: String, problem: MealFoodProblem, stored: DraftField?): DraftField =
            if (stored is DraftField.Entered && text == stored.text) stored
            else when (val parsed = DecimalInputs.parse(text)) {
                DecimalInput.Blank -> DraftField.Missing
                is DecimalInput.Valid -> DraftField.Entered(parsed.value.text)
                is DecimalInput.Invalid -> { problems += problem; DraftField.Missing }
            }
        val values = listOf(
            amount(carbs, MealFoodProblem.CARBS_INVALID, original?.carbs),
            amount(fat, MealFoodProblem.FAT_INVALID, original?.fat),
            amount(protein, MealFoodProblem.PROTEIN_INVALID, original?.protein),
            amount(fiber, MealFoodProblem.FIBER_INVALID, original?.fiber))
        if (problems.isNotEmpty()) return MealFoodInput.Invalid(problems)
        return MealFoodInput.Valid(MealFood(draftField(name.trim()), draftField(quantity.trim()),
            values[0], values[1], values[2], values[3]))
    }

    /**
     * Storage text: the format line, then one line per food with its six fields separated by tabs. A missing field is
     * empty (an entered field is never blank); `\`, tab, line feed and carriage return are escaped.
     */
    fun encode(foods: List<MealFood>): String = buildList {
        add(FORMAT)
        foods.forEach { food ->
            add(listOf(food.name, food.quantity, food.carbs, food.fat, food.protein, food.fiber)
                .joinToString("\t") { escape(it.editText()) })
        }
    }.joinToString("\n")

    /** Inverse of [encode]. Throws [IllegalArgumentException] on anything [encode] cannot have written. */
    fun decode(text: String): List<MealFood> {
        val lines = text.split('\n')
        require(lines.first() == FORMAT) { "meal.food.unsupported_format" }
        return lines.drop(1).map { line ->
            val cells = line.split('\t').map(::unescape)
            require(cells.size == 6) { "meal.food.malformed" }
            MealFood(DraftField.Entered(cells[0]), draftField(cells[1]), draftField(cells[2]), draftField(cells[3]),
                draftField(cells[4]), draftField(cells[5]))
        }
    }

    private fun thousandths(canonical: String): Long {
        val integer = canonical.substringBefore('.').toLong()
        val fraction = canonical.substringAfter('.', "").padEnd(3, '0').toLong()
        return integer * 1000L + fraction
    }

    private fun decimal(thousandths: Long): String {
        val fraction = (thousandths % 1000).toString().padStart(3, '0').trimEnd('0')
        val integer = (thousandths / 1000).toString()
        return if (fraction.isEmpty()) integer else "$integer.$fraction"
    }

    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")

    private fun unescape(value: String): String = buildString {
        var index = 0
        while (index < value.length) {
            val char = value[index++]
            if (char != '\\') { append(char); continue }
            require(index < value.length) { "meal.food.malformed" }
            append(when (value[index++]) {
                '\\' -> '\\'
                't' -> '\t'
                'n' -> '\n'
                'r' -> '\r'
                else -> throw IllegalArgumentException("meal.food.malformed")
            })
        }
    }
}
