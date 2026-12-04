package org.bolusai.meals

/**
 * Import of bolus_ai's saved dishes (`favorite_foods`) into Mis platos (ADR 0041).
 *
 * The file is text in blocks separated by a blank line, one `key=value` per line. The first block is the header
 * (`format`, `legacy_sha`, `exported_at`); every other block is one dish with `legacy_id`, `name`, `carbs`, `fat`,
 * `protein`, `fiber` and `notes`. A value escapes `\` as `\\` and line breaks as `\n`. A key left out or empty is a
 * value bolus_ai did not store and becomes «Sin dato»; a stored number, zero included, is kept as the text bolus_ai
 * stored. The whole file is rejected on any malformed line, unknown key, repeated dish or invalid number: nothing is
 * half imported.
 */
object LegacyDishFile {
    const val FORMAT = "bolus-ai-dishes/1"
    const val ID_PREFIX = "bolus_ai:"
    private val dishKeys = setOf("legacy_id", "name", "carbs", "fat", "protein", "fiber", "notes")
    private val headerKeys = setOf("format", "legacy_sha", "exported_at")
    private val number = Regex("^[0-9]{1,6}(\\.[0-9]{1,6})?$")

    sealed interface Parse {
        data class Parsed(val legacySha: String, val dishes: List<LegacyDish>) : Parse
        data class Rejected(val code: String, val line: Int? = null) : Parse
    }

    fun parse(text: String): Parse {
        val lines = text.removePrefix("﻿").replace("\r\n", "\n").split('\n')
        val blocks = mutableListOf<List<Pair<Int, String>>>()
        var current = mutableListOf<Pair<Int, String>>()
        lines.forEachIndexed { index, line ->
            if (line.isBlank()) { if (current.isNotEmpty()) blocks += current; current = mutableListOf() }
            else current += (index + 1) to line
        }
        if (current.isNotEmpty()) blocks += current
        if (blocks.isEmpty()) return Parse.Rejected("dish_import.empty")

        val parsed = blocks.map { block ->
            val map = linkedMapOf<String, String>()
            for ((lineNumber, line) in block) {
                val at = line.indexOf('=')
                if (at <= 0) return Parse.Rejected("dish_import.malformed_line", lineNumber)
                val key = line.substring(0, at)
                if (map.containsKey(key)) return Parse.Rejected("dish_import.repeated_key", lineNumber)
                map[key] = unescape(line.substring(at + 1)) ?: return Parse.Rejected("dish_import.bad_escape", lineNumber)
            }
            block.first().first to map
        }
        val (headerLine, header) = parsed.first()
        if (header["format"] != FORMAT) return Parse.Rejected("dish_import.unknown_format", headerLine)
        if (header.keys.any { it !in headerKeys }) return Parse.Rejected("dish_import.unknown_key", headerLine)
        val sha = header["legacy_sha"].orEmpty()
        if (!Regex("^[0-9a-f]{40}$").matches(sha)) return Parse.Rejected("dish_import.missing_legacy_sha", headerLine)

        val seen = mutableSetOf<String>()
        val dishes = parsed.drop(1).map { (line, dish) ->
            if (dish.keys.any { it !in dishKeys }) return Parse.Rejected("dish_import.unknown_key", line)
            val id = dish["legacy_id"].orEmpty().trim()
            if (id.isEmpty() || id.any { it.isWhitespace() }) return Parse.Rejected("dish_import.missing_id", line)
            if (!seen.add(id)) return Parse.Rejected("dish_import.repeated_dish", line)
            val name = dish["name"].orEmpty().trim()
            if (name.isEmpty()) return Parse.Rejected("dish_import.missing_name", line)
            fun amount(key: String): DraftField {
                val value = dish[key].orEmpty().trim()
                if (value.isEmpty()) return DraftField.Missing
                if (!number.matches(value)) throw IllegalArgumentException(key)
                return DraftField.Entered(value)
            }
            val content = try {
                MealContent(
                    name = DraftField.Entered(name),
                    carbs = amount("carbs"), fat = amount("fat"), protein = amount("protein"), fiber = amount("fiber"),
                    notes = draftField(dish["notes"].orEmpty().trim()),
                    // bolus_ai's dish amounts are the grams of the whole dish: Bolo takes them as the meal's (ADR 0041).
                    basis = NutritionBasis.TOTAL_GRAMS,
                )
            } catch (_: IllegalArgumentException) {
                return Parse.Rejected("dish_import.invalid_number", line)
            }
            LegacyDish(id, content)
        }
        if (dishes.isEmpty()) return Parse.Rejected("dish_import.no_dishes")
        return Parse.Parsed(sha, dishes)
    }

    /** The inverse of [unescape], for the exporter and the tests. */
    fun escape(value: String): String = buildString {
        value.replace("\r\n", "\n").forEach {
            when (it) {
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\n")
                else -> append(it)
            }
        }
    }

    private fun unescape(value: String): String? {
        val out = StringBuilder()
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c != '\\') { out.append(c); i++; continue }
            if (i + 1 >= value.length) return null
            when (value[i + 1]) {
                '\\' -> out.append('\\')
                'n' -> out.append('\n')
                else -> return null
            }
            i += 2
        }
        return out.toString()
    }
}

/** One dish of bolus_ai. Its Next id is derived from the Legacy id, so importing the same file again adds nothing. */
data class LegacyDish(val legacyId: String, val content: MealContent) {
    val mealId: String get() = LegacyDishFile.ID_PREFIX + legacyId
    fun record(): MealRecord = MealRecord(mealId, 0, MealKind.DISH, content)
}

/** What an import did: dishes added, dishes already in Mis platos (never overwritten) and dishes that failed. */
data class DishImportReport(val added: Int, val alreadyPresent: Int, val failed: List<MealFailure>) {
    val total: Int get() = added + alreadyPresent + failed.size
}

/**
 * Saves each dish of a parsed file as a new dish of Mis platos through the normal save port. A dish whose id is already
 * stored is left as it is, edited or not: the save of revision zero conflicts and nothing is overwritten. Identical
 * content already stored at revision one is the save port's idempotent retry and counts as already present too.
 */
class ImportLegacyDishes(private val save: (MealRecord) -> MealSave, private val existing: () -> MealRead) {
    fun run(file: LegacyDishFile.Parse.Parsed): DishImportReport {
        val stored = (existing() as? MealRead.Loaded)?.records?.map { it.id }?.toSet().orEmpty()
        var added = 0
        var present = 0
        val failed = mutableListOf<MealFailure>()
        for (dish in file.dishes) {
            if (dish.mealId in stored) { present++; continue }
            when (val result = save(dish.record())) {
                is MealSave.Saved -> added++
                is MealSave.Failed -> if (result.reason == MealFailure.CONFLICT) present++ else failed += result.reason
            }
        }
        return DishImportReport(added, present, failed)
    }
}
