package org.bolusai.engine.coverage

import org.bolusai.engine.candidate.CandidateResult
import org.bolusai.engine.candidate.CandidateStep
import org.bolusai.engine.candidate.StepOutcome
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Provenance of the meal coverage rule (ADR 0064): what of an imported meal is already covered by the doses noted for
 * it, so a meal that changes after its bolus is dosed only for what is new. Observed in Legacy, not approved:
 * [VALIDATION] stays pending and nothing here grants treatment authority.
 */
public object CandidateMealCoverageRules {
    public const val ID: String = "legacy-meal-coverage-candidate-v1"
    public const val LEGACY_REPOSITORY: String = "DanielGTdiabetes/bolus_ai"
    public const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    public const val LEGACY_SOURCE: String = "backend/app/services/meal_coverage_service.py::" +
        "calculate_incremental_nutrition, covered_after_confirmation"
    public const val VALIDATION: String = "pending"

    /** Legacy `tolerance = max(0.001, round_step_u / 2)`: the floor of the tolerance, in insulin units. */
    public const val LEGACY_MIN_TOLERANCE_UNITS: Double = 0.001
}

/**
 * Grams of one nutrient as the coverage rule holds them: tenths, quantized half up as Legacy `normalize_nutrition`.
 * An unknown amount stays [Unknown] with its cause; it is never zero.
 */
public sealed interface NutrientGrams {
    public data class Known(public val tenths: Long) : NutrientGrams {
        init { require(tenths >= 0) { "engine.coverage.negative_grams" } }

        /** One decimal, dot separator: `45.3`, `0.0`. */
        public val text: String get() = "${tenths / 10}.${tenths % 10}"
        public val grams: Double get() = tenths / 10.0
    }

    public data class Unknown(public val cause: String) : NutrientGrams {
        init { require(CAUSE.matches(cause)) { "engine.coverage.malformed_cause" } }
    }

    public companion object {
        private val CAUSE = Regex("[a-z0-9_]+(\\.[a-z0-9_]+){1,5}")
        private val DECIMAL = Regex("^(0|[1-9][0-9]{0,6})(\\.[0-9]{1,3})?$")
        public val ZERO: Known = Known(0)

        /** A plain non-negative decimal with at most three decimals, quantized half up to tenths; null otherwise. */
        public fun parse(text: String): Known? {
            if (!DECIMAL.matches(text)) return null
            val whole = text.substringBefore('.').toLong()
            val fraction = text.substringAfter('.', "").padEnd(3, '0')
            val thousandths = whole * 1000 + fraction.toLong()
            return Known((thousandths + 50) / 100)
        }
    }
}

/** Carbohydrates, fat, protein and fibre of a meal, in the order Legacy `NUTRIENTS` lists them. */
public data class MealNutrients(
    public val carbs: NutrientGrams,
    public val fat: NutrientGrams,
    public val protein: NutrientGrams,
    public val fiber: NutrientGrams,
) {
    public val all: List<NutrientGrams> get() = listOf(carbs, fat, protein, fiber)

    internal fun map(transform: (NutrientGrams) -> NutrientGrams): MealNutrients =
        MealNutrients(transform(carbs), transform(fat), transform(protein), transform(fiber))

    internal fun zip(other: MealNutrients, transform: (NutrientGrams, NutrientGrams) -> NutrientGrams): MealNutrients =
        MealNutrients(transform(carbs, other.carbs), transform(fat, other.fat), transform(protein, other.protein),
            transform(fiber, other.fiber))

    public companion object {
        public val NONE: MealNutrients = MealNutrients(NutrientGrams.ZERO, NutrientGrams.ZERO, NutrientGrams.ZERO,
            NutrientGrams.ZERO)
    }
}

/**
 * Legacy `IncrementalNutrition`: the meal now ([current]), what is covered ([covered]), what is new ([delta],
 * never negative) and how much the meal went below what is covered ([reductions]). A nutrient unknown on either side
 * is unknown in [delta] and [reductions]. A test value: [usableForTreatment] is always false.
 */
public data class IncrementalNutrition(
    public val current: MealNutrients,
    public val covered: MealNutrients,
    public val delta: MealNutrients,
    public val reductions: MealNutrients,
) {
    public val usableForTreatment: Boolean get() = false
    public val ruleValidation: String get() = CandidateMealCoverageRules.VALIDATION

    /** Legacy `is_update`: something of the meal is already covered. */
    public val isUpdate: Boolean get() = covered.all.any { it is NutrientGrams.Known && it.tenths > 0 }

    /** The meal is below what is covered in some nutrient: no negative insulin is calculated for it. */
    public val reduced: Boolean get() = reductions.all.any { it is NutrientGrams.Known && it.tenths > 0 }
}

/** Legacy `covered_after_confirmation` result. [fraction] is the part of [CoverageDose.delta] the dose covered. */
public data class Allocation(
    public val coveredAfter: MealNutrients,
    public val fraction: Double,
    public val foodAllocatedUnits: Double,
    public val correctionAllocatedUnits: Double,
) {
    public val usableForTreatment: Boolean get() = false
}

/**
 * One dose noted for a meal, as its coverage needs it: the [delta] it was calculated for, the units the user says
 * were given ([acceptedUnits]) and, from the calculation, the dose recommended now, the positive correction left
 * after the IOB and the rounding step of the profile version used.
 */
public data class CoverageDose(
    public val delta: MealNutrients,
    public val acceptedUnits: Double,
    public val recommendedUpfrontUnits: Double,
    public val positiveCorrectionUnits: Double,
    public val roundStepUnits: Double,
) {
    init {
        require(listOf(acceptedUnits, recommendedUpfrontUnits, positiveCorrectionUnits, roundStepUnits)
            .all { it.isFinite() && it >= 0.0 }) { "engine.coverage.invalid_units" }
    }
}

/**
 * The single implementation of the meal coverage rule (ADR 0064), pure and deterministic. It mirrors Legacy decimal
 * arithmetic exactly: grams in tenths, `Decimal(str(fraction))` for the proportional advance and half-up quantization.
 */
public object CandidateMealCoverage {
    /** Legacy `calculate_incremental_nutrition`. */
    public fun incremental(current: MealNutrients, covered: MealNutrients): IncrementalNutrition =
        IncrementalNutrition(current, covered,
            current.zip(covered) { now, done -> known(now, done) { a, b -> max(0L, a - b) } },
            current.zip(covered) { now, done -> known(now, done) { a, b -> max(0L, b - a) } })

    /**
     * Legacy `covered_after_confirmation`: the meal part of the dose is allocated first and correction insulin never
     * covers food. A dose at least the recommended one, within half a rounding step, covers the whole [delta]; a lower
     * one advances the coverage in proportion and never beyond it.
     */
    public fun allocate(coveredBefore: MealNutrients, dose: CoverageDose): Allocation {
        val accepted = dose.acceptedUnits
        val recommended = dose.recommendedUpfrontUnits
        val correction = min(recommended, dose.positiveCorrectionUnits)
        val nutritionRequired = max(0.0, recommended - correction)
        val tolerance = max(CandidateMealCoverageRules.LEGACY_MIN_TOLERANCE_UNITS, dose.roundStepUnits / 2.0)
        val fraction: Double
        val food: Double
        val correctionAllocated: Double
        if (recommended > 0 && accepted + tolerance >= recommended) {
            fraction = 1.0
            food = nutritionRequired
            correctionAllocated = correction
        } else if (nutritionRequired > 0) {
            food = min(accepted, nutritionRequired)
            correctionAllocated = min(correction, max(0.0, accepted - food))
            fraction = min(1.0, food / nutritionRequired)
        } else {
            food = 0.0
            correctionAllocated = min(correction, accepted)
            fraction = 0.0
        }
        val after = coveredBefore.zip(dose.delta) { before, delta ->
            known(before, delta) { b, d -> b + ShortestDecimal.timesHalfUp(d, fraction) }
        }
        return Allocation(after, fraction, food, correctionAllocated)
    }

    /**
     * What the doses in force for one meal cover, in the order they were noted: each one advances the coverage left by
     * the previous ones, as Legacy does at each confirmation. A voided dose is simply not passed, so its coverage is
     * undone; a corrected one is passed with its corrected units.
     */
    public fun covered(doses: List<CoverageDose>): MealNutrients =
        doses.fold(MealNutrients.NONE) { covered, dose -> allocate(covered, dose).coveredAfter }

    /**
     * Legacy `max(0, correction_u - iob_applied_to_correction_u)`, both rounded to hundredths as its response carries
     * them: the positive correction left after the IOB, read from the steps of [result]. Null while those steps are
     * blocked.
     */
    public fun positiveCorrectionAfterIob(result: CandidateResult): Double? {
        val correction = result.step(CandidateStep.CORRECTION_LIMIT) as? StepOutcome.Computed ?: return null
        val iob = result.step(CandidateStep.IOB) as? StepOutcome.Computed ?: return null
        val applied = iob.facts.firstOrNull { it.key == "iob_applied_to_correction_u" }?.value ?: return null
        return max(0.0, hundredths(correction.units) - hundredths(applied))
    }

    private fun hundredths(value: Double): Double = round(value * 100.0) / 100.0

    private inline fun known(a: NutrientGrams, b: NutrientGrams, combine: (Long, Long) -> Long): NutrientGrams = when {
        a is NutrientGrams.Unknown -> a
        b is NutrientGrams.Unknown -> b
        else -> NutrientGrams.Known(combine((a as NutrientGrams.Known).tenths, (b as NutrientGrams.Known).tenths))
    }
}

/**
 * Exact decimal arithmetic for Legacy `Decimal(delta) * Decimal(str(fraction))`. Python's `str` of a float is the
 * shortest decimal that reads back as the same float; Kotlin's `Double.toString` gives the same digits on the JVM
 * (JDK 19 and later), Android and Kotlin/Native, which the vectors check. The product is exact, then quantized to
 * tenths half up.
 */
internal object ShortestDecimal {
    /** [tenths] × [fraction], in tenths, rounded half up. [fraction] is finite and non-negative. */
    fun timesHalfUp(tenths: Long, fraction: Double): Long {
        require(fraction.isFinite() && fraction >= 0.0 && tenths >= 0) { "engine.coverage.invalid_fraction" }
        val (digits, exponent) = decimal(fraction)
        val product = multiply(tenths.toString(), digits)
        if (exponent >= 0) return (product + "0".repeat(exponent)).toLong()
        val dropped = -exponent
        val padded = product.padStart(dropped + 1, '0')
        val kept = padded.substring(0, padded.length - dropped).toLong()
        return if (padded[padded.length - dropped] >= '5') kept + 1 else kept
    }

    /** The shortest decimal of [value] as digits and a power of ten: `0.15` is `("15", -2)`. */
    fun decimal(value: Double): Pair<String, Int> {
        val text = value.toString()
        val mantissa = text.substringBefore('E').substringBefore('e')
        val power = if (text.contains('E') || text.contains('e')) text.substring(mantissa.length + 1).toInt() else 0
        val whole = mantissa.substringBefore('.')
        val fraction = mantissa.substringAfter('.', "")
        val digits = (whole + fraction).trimStart('0').ifEmpty { "0" }
        check(digits.all { it in '0'..'9' }) { "engine.coverage.unreadable_fraction" }
        return digits to power - fraction.length
    }

    /** Product of two non-negative integers written in decimal. */
    fun multiply(a: String, b: String): String {
        val result = IntArray(a.length + b.length)
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
            val sum = (a[i] - '0') * (b[j] - '0') + result[i + j + 1]
            result[i + j + 1] = sum % 10
            result[i + j] += sum / 10
        }
        return result.joinToString("").trimStart('0').ifEmpty { "0" }
    }
}
