package org.bolusai.engine.coverage

/**
 * What a dose noted for an imported meal stores of its calculation (ADR 0064): the meal as it was ([mealTotal]), what
 * was covered before ([coveredBefore]), what the calculation dosed ([delta]) and the three numbers of the dose the
 * allocation needs. The units the user gave are the dose's own, so a correction of the dose re-allocates it.
 */
public data class CoverageRecord(
    public val mealTotal: MealNutrients,
    public val coveredBefore: MealNutrients,
    public val delta: MealNutrients,
    public val recommendedUpfrontUnits: Double,
    public val positiveCorrectionUnits: Double,
    public val roundStepUnits: Double,
) {
    init {
        require(listOf(recommendedUpfrontUnits, positiveCorrectionUnits, roundStepUnits).all { it.isFinite() && it >= 0.0 }) {
            "engine.coverage.invalid_units"
        }
    }

    public fun dose(acceptedUnits: Double): CoverageDose =
        CoverageDose(delta, acceptedUnits, recommendedUpfrontUnits, positiveCorrectionUnits, roundStepUnits)
}

/**
 * Canonical one-line text of a [CoverageRecord], stored verbatim by the dose ledger. Grams are tenths with one decimal
 * or `?` with the cause of an unknown amount; units are the exact bits of the double, so the record reads back as
 * the very numbers that were allocated.
 */
public object CoverageRecordCodec {
    public const val VERSION: String = "meal-coverage-v1"
    private val BITS = Regex("[0-9a-f]{16}")
    private val TENTHS = Regex("(0|[1-9][0-9]{0,8})\\.[0-9]")

    public fun encode(record: CoverageRecord): String = listOf(
        VERSION,
        "rules=${CandidateMealCoverageRules.ID}",
        "total=${nutrients(record.mealTotal)}",
        "covered=${nutrients(record.coveredBefore)}",
        "delta=${nutrients(record.delta)}",
        "recommended=${bits(record.recommendedUpfrontUnits)}",
        "correction=${bits(record.positiveCorrectionUnits)}",
        "step=${bits(record.roundStepUnits)}",
    ).joinToString(";")

    /** The record, or null when the text is not exactly one written by [encode]. */
    public fun decode(text: String): CoverageRecord? = try {
        val parts = text.split(';')
        if (parts.size != 8 || parts[0] != VERSION || parts[1] != "rules=${CandidateMealCoverageRules.ID}") null
        else {
            fun field(index: Int, name: String) = parts[index].takeIf { it.startsWith("$name=") }?.substringAfter('=')
            val record = CoverageRecord(
                nutrients(field(2, "total") ?: return null) ?: return null,
                nutrients(field(3, "covered") ?: return null) ?: return null,
                nutrients(field(4, "delta") ?: return null) ?: return null,
                double(field(5, "recommended") ?: return null) ?: return null,
                double(field(6, "correction") ?: return null) ?: return null,
                double(field(7, "step") ?: return null) ?: return null)
            record.takeIf { encode(it) == text }
        }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun nutrients(value: MealNutrients) = value.all.joinToString(",") {
        when (it) {
            is NutrientGrams.Known -> it.text
            is NutrientGrams.Unknown -> "?${it.cause}"
        }
    }

    private fun nutrients(text: String): MealNutrients? {
        val values = text.split(',').map { part ->
            when {
                part.startsWith("?") -> NutrientGrams.Unknown(part.substring(1))
                TENTHS.matches(part) -> NutrientGrams.Known(part.replace(".", "").toLong())
                else -> return null
            }
        }
        return if (values.size == 4) MealNutrients(values[0], values[1], values[2], values[3]) else null
    }

    private fun bits(value: Double) = value.toRawBits().toULong().toString(16).padStart(16, '0')

    private fun double(text: String): Double? =
        if (BITS.matches(text)) Double.fromBits(text.toULong(16).toLong()) else null
}
