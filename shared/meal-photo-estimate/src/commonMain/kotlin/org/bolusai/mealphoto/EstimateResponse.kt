package org.bolusai.mealphoto

import org.bolusai.mealphoto.EstimatePrompt.Field

/**
 * Reads the model's answer against the contract of [EstimatePrompt.SCHEMA] (ADR 0062). The same reader serves every
 * adapter, whether or not the provider enforced the schema, so a local model is held to the same rules.
 *
 * Unlike Legacy (`services/vision.py::_safe_json_load`, which strips markdown fences and searches for braces), the
 * answer must be exactly one JSON object: text before or after it is a rejection, not something to repair. Unlike
 * Legacy's `FoodItemEstimate`, which defaults fat, protein and fibre to `0.0`, an absent or null value stays unknown.
 */
object EstimateResponse {
    /** Most foods accepted in one answer; a technical bound against a runaway answer, not a nutritional rule. */
    const val MAX_FOODS = 40

    /** Longest name or quantity accepted; technical, as above. */
    const val MAX_TEXT = 200

    private val FOOD_FIELDS = setOf(Field.NAME, Field.QUANTITY, Field.CARBS, Field.FIBER, Field.FAT, Field.PROTEIN)
    private val REFERENCE_FIELDS = setOf(Field.TYPE, Field.CONFIDENCE, Field.PEN_FULLY_VISIBLE)

    private class Rejected(val failure: EstimateFailure, val detail: String) : Exception(detail)

    private fun schema(detail: String): Nothing = throw Rejected(EstimateFailure.SCHEMA, detail)
    private fun incoherent(detail: String): Nothing = throw Rejected(EstimateFailure.INCOHERENT, detail)

    fun read(text: String, provenance: EstimateProvenance): EstimateResult {
        if (text.isBlank()) return EstimateResult.Rejected(EstimateRejection(EstimateFailure.NOT_JSON, detail = "blank"))
        val root = try {
            Json.parse(text)
        } catch (_: JsonSyntaxException) {
            return EstimateResult.Rejected(EstimateRejection(EstimateFailure.NOT_JSON))
        }
        return try {
            EstimateResult.Accepted(estimate(root, provenance))
        } catch (rejected: Rejected) {
            EstimateResult.Rejected(EstimateRejection(rejected.failure, detail = rejected.detail))
        }
    }

    private fun estimate(root: JsonValue, provenance: EstimateProvenance): MealPhotoEstimate {
        val obj = root as? JsonObject ?: schema("root")
        (obj.members.keys - setOf(Field.FOODS, Field.REFERENCE)).firstOrNull()?.let { schema("root.$it") }
        val foods = (obj[Field.FOODS] as? JsonArray ?: schema(Field.FOODS)).items
        if (foods.isEmpty()) throw Rejected(EstimateFailure.EMPTY, Field.FOODS)
        if (foods.size > MAX_FOODS) incoherent("${Field.FOODS}.count")
        val reference = when (val value = obj[Field.REFERENCE]) {
            // The model did not say what it used: unknown, not "none".
            null -> SizeReference.Unknown
            else -> reference(value)
        }
        return MealPhotoEstimate(foods.mapIndexed(::food), reference, provenance)
    }

    private fun food(index: Int, value: JsonValue): EstimatedFood {
        val path = "${Field.FOODS}[$index]"
        val obj = value as? JsonObject ?: schema(path)
        (obj.members.keys - FOOD_FIELDS).firstOrNull()?.let { schema("$path.$it") }
        return EstimatedFood(
            name = text(obj, Field.NAME, path),
            quantity = text(obj, Field.QUANTITY, path),
            carbs = when (val carbs = grams(obj, Field.CARBS, path)) {
                is Grams.Known -> carbs
                Grams.Unknown -> schema("$path.${Field.CARBS}")
            },
            fiber = grams(obj, Field.FIBER, path),
            fat = grams(obj, Field.FAT, path),
            protein = grams(obj, Field.PROTEIN, path),
        )
    }

    private fun text(obj: JsonObject, name: String, path: String): String {
        val value = (obj[name] as? JsonString ?: schema("$path.$name")).value
        val line = value.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim()
        if (line.isEmpty() || line.length > MAX_TEXT) incoherent("$path.$name")
        return line
    }

    /** An absent member or `null` is unknown; a number must be a valid amount; anything else breaks the schema. */
    private fun grams(obj: JsonObject, name: String, path: String): Grams = when (val value = obj[name]) {
        null, JsonNull -> Grams.Unknown
        is JsonNumber -> Grams.Known(Amounts.canonical(value.text) ?: incoherent("$path.$name"))
        else -> schema("$path.$name")
    }

    private fun reference(value: JsonValue): SizeReference {
        val path = Field.REFERENCE
        val obj = value as? JsonObject ?: schema(path)
        (obj.members.keys - REFERENCE_FIELDS).firstOrNull()?.let { schema("$path.$it") }
        val kind = when (val type = obj[Field.TYPE]) {
            null, JsonNull -> ReferenceKind.UNKNOWN
            is JsonString -> ReferenceKind.parse(type.value) ?: schema("$path.${Field.TYPE}")
            else -> schema("$path.${Field.TYPE}")
        }
        val confidence = when (val confidence = obj[Field.CONFIDENCE]) {
            null, JsonNull -> null
            is JsonString -> ReferenceConfidence.parse(confidence.value) ?: schema("$path.${Field.CONFIDENCE}")
            else -> schema("$path.${Field.CONFIDENCE}")
        }
        val penVisible = when (val visible = obj[Field.PEN_FULLY_VISIBLE]) {
            null, JsonNull -> null
            is JsonBoolean -> visible.value
            else -> schema("$path.${Field.PEN_FULLY_VISIBLE}")
        }
        return SizeReference(kind, confidence, penVisible)
    }
}

/** Exact decimal amounts as the meal drafts store them (`MealFoods` in shared/meal-drafts). */
object Amounts {
    /** Largest integer part a meal draft stores (nine digits). */
    private const val MAX_INTEGER_DIGITS = 9

    /** Most fraction digits a meal draft stores. A finer value is rejected, never rounded. */
    private const val MAX_FRACTION_DIGITS = 3

    /**
     * The canonical decimal of a JSON number text: no sign, no exponent, no trailing zeros, at most three fraction
     * digits and nine integer digits. `null` for a negative number or one that cannot be written so without rounding.
     */
    fun canonical(number: String): String? {
        val match = Regex("^(-?)(0|[1-9][0-9]*)(?:\\.([0-9]+))?(?:[eE]([+-]?[0-9]+))?$").matchEntire(number) ?: return null
        val (sign, integer, fraction, exponentText) = match.destructured
        val exponent = if (exponentText.isEmpty()) 0 else exponentText.toIntOrNull()?.takeIf { it in -50..50 } ?: return null
        // All digits and the position of the point inside them.
        val digits = integer + fraction
        var point = integer.length + exponent
        val padded = when {
            point < 0 -> "0".repeat(-point) + digits
            point > digits.length -> digits + "0".repeat(point - digits.length)
            else -> digits
        }
        if (point < 0) point = 0
        val whole = padded.substring(0, point).trimStart('0').ifEmpty { "0" }
        val part = padded.substring(point).trimEnd('0')
        if (sign == "-" && (whole != "0" || part.isNotEmpty())) return null
        if (whole.length > MAX_INTEGER_DIGITS || part.length > MAX_FRACTION_DIGITS) return null
        return if (part.isEmpty()) whole else "$whole.$part"
    }
}
