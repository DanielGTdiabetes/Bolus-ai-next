package org.bolusai.products

/** Solids are labelled per 100 g and drinks per 100 ml. One is never converted into the other: the density is not known. */
enum class ProductBasis(val code: String, val unit: String) {
    GRAMS("100g", "g"), MILLILITRES("100ml", "ml");

    companion object { fun of(code: String): ProductBasis? = entries.firstOrNull { it.code == code } }
}

/** One nutrient per 100 of its basis. Unknown is never `0`, and an impossible value is said, not repaired. */
sealed interface Nutrient {
    /** A canonical decimal of grams, with at most three decimals. */
    data class Known(val text: String) : Nutrient
    data object Missing : Nutrient
    data class Rejected(val cause: String) : Nutrient
}

enum class ProductNotice {
    /** The volunteers entered it per serving and the database worked out the 100. */
    PER_SERVING,

    /** The package is in millilitres and the values say per 100 g. */
    PACKAGE_IN_MILLILITRES,

    /** The database does not say what the values are for. */
    BASIS_UNKNOWN,
}

data class ProductValues(val carbs: Nutrient, val fiber: Nutrient, val fat: Nutrient, val protein: Nutrient)

data class Product(
    val code: ProductCode,
    val name: String?,
    val brands: String?,
    val packageText: String?,
    val basis: ProductBasis,
    val values: ProductValues,
    val notices: List<ProductNotice> = emptyList(),
)

/** What cannot be true of any food, for the values of the database and for those a person types. */
object ProductChecks {
    /**
     * Carbohydrate, fat and protein are parts of the same 100 g. Each may be rounded up by at most 0.5 g on a label
     * (whole grams from 10 g on, guidance of the European Commission on tolerances, 2012), so three make 1.5 g.
     */
    const val SUM_LIMIT_THOUSANDTHS = 101_500L
    private const val HUNDRED = 100_000L

    /** Rejects [values] that contradict each other; fibre is apart because some labels count it in the carbohydrate. */
    fun together(values: ProductValues): ProductValues {
        val sum = listOf(values.carbs, values.fat, values.protein).sumOf { (it as? Nutrient.Known)?.let { v -> thousandths(v.text) } ?: 0 }
        if (sum <= SUM_LIMIT_THOUSANDTHS) return values
        fun reject(value: Nutrient) = if (value is Nutrient.Known) Nutrient.Rejected(ProductCauses.SUM_OVER_100) else value
        return values.copy(carbs = reject(values.carbs), fat = reject(values.fat), protein = reject(values.protein))
    }

    fun one(thousandths: Long): Nutrient = when {
        thousandths < 0 -> Nutrient.Rejected(ProductCauses.NEGATIVE)
        thousandths > HUNDRED -> Nutrient.Rejected(ProductCauses.OVER_100)
        else -> Nutrient.Known(text(thousandths))
    }

    /** A canonical amount typed by a person, or blank for one that the label does not give. */
    fun typed(canonical: String?): Nutrient = when {
        canonical == null -> Nutrient.Missing
        else -> Decimals.thousandths(canonical)?.let(::one) ?: Nutrient.Rejected(ProductCauses.NOT_USABLE)
    }

    private fun thousandths(text: String): Long = checkNotNull(Decimals.thousandths(text))

    private fun text(thousandths: Long): String {
        val decimals = (thousandths % 1000).toString().padStart(3, '0').trimEnd('0')
        return "${thousandths / 1000}" + if (decimals.isEmpty()) "" else ".$decimals"
    }
}

/** Decimal text to thousandths, rounding halves up: the database keeps binary noise such as `0.689999997615814`. */
internal object Decimals {
    private val NUMBER = Regex("(-?)([0-9]{1,18})(?:\\.([0-9]{1,40}))?(?:[eE]([+-]?[0-9]{1,3}))?")

    /** Null when it is not a number, or when it is not `0` and would be rounded to it. */
    fun thousandths(text: String): Long? {
        val match = NUMBER.matchEntire(text) ?: return null
        val (sign, whole, fraction, exponent) = match.destructured
        val digits = (whole + fraction).trimStart('0')
        if (digits.isEmpty()) return 0
        // digits × 10^shift thousandths.
        val shift = (exponent.toIntOrNull() ?: 0) - fraction.length + 3
        val magnitude = when {
            digits.length + shift > MAX_DIGITS -> Long.MAX_VALUE / 100
            shift >= 0 -> digits.toLong() * (1..shift).fold(1L) { value, _ -> value * 10 }
            digits.length < -shift -> 0
            else -> digits.dropLast(-shift).ifEmpty { "0" }.toLong() + if (digits[digits.length + shift] >= '5') 1 else 0
        }
        return if (magnitude == 0L) null else if (sign.isEmpty()) magnitude else -magnitude
    }

    private const val MAX_DIGITS = 15
}
