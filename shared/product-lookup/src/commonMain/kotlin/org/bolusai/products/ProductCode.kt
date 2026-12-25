package org.bolusai.products

/** The number under a barcode, as the lookup needs it: 13 digits, or 8 for an EAN-8. */
@ConsistentCopyVisibility
data class ProductCode internal constructor(val text: String) {
    /** GS1 keeps these prefixes for the shop: its weighed food, its own labels. The same number is another food elsewhere. */
    val inStore: Boolean get() = text.length == 13 && (text.startsWith("02") || text.startsWith("04") || text[0] == '2')

    /** An EAN-8 a chain gives itself; two chains may use the same. */
    val chainOwn: Boolean get() = text.length == 8 && text[0] in "02"
}

sealed interface CodeRead {
    data class Valid(val code: ProductCode) : CodeRead
    data class Invalid(val cause: String) : CodeRead
}

object ProductCodes {
    /**
     * What a person types from the package. Eight digits can check out both as a UPC-E and as an EAN-8: with a leading
     * 0, which no EAN-8 of a maker has, it is the UPC-E.
     */
    fun typed(text: String): CodeRead {
        val digits = text.filterNot { it == ' ' || it == '-' || it == '\u00a0' }
        if (digits.isEmpty()) return CodeRead.Invalid(ProductCauses.CODE_BLANK)
        if (digits.any { it !in '0'..'9' }) return CodeRead.Invalid(ProductCauses.CODE_NOT_DIGITS)
        val full = when (digits.length) {
            13 -> digits.takeIf(::checks)
            12 -> "0$digits".takeIf(::checks)
            8 -> if (digits[0] == '0') upcE(digits) ?: digits.takeIf(::checks) else digits.takeIf(::checks) ?: upcE(digits)
            else -> return CodeRead.Invalid(ProductCauses.CODE_LENGTH)
        }
        return full?.let { CodeRead.Valid(ProductCode(it)) } ?: CodeRead.Invalid(ProductCauses.CODE_CHECK_DIGIT)
    }

    /** What the camera read. [upcE] says that the reader recognised that symbology, whose 8 digits are a short UPC-A. */
    fun scanned(text: String, upcE: Boolean): CodeRead =
        if (!upcE) typed(text) else upcE(text)?.let { CodeRead.Valid(ProductCode(it)) } ?: CodeRead.Invalid(ProductCauses.CODE_CHECK_DIGIT)

    /** Both are the same product: databases write a UPC-A with or without its leading zeros. */
    fun same(first: String, second: String): Boolean =
        first.isNotEmpty() && first.all { it in '0'..'9' } && second.all { it in '0'..'9' } &&
            first.trimStart('0') == second.trimStart('0')

    /** Modulo 10 with weights 3 and 1 from the right, the last digit being the check digit (GS1). */
    private fun checks(digits: String): Boolean =
        digits.reversed().mapIndexed { i, c -> (c - '0') * if (i % 2 == 1) 3 else 1 }.sum() % 10 == 0

    private fun upcE(text: String): String? {
        if (text.length != 8 || text.any { it !in '0'..'9' } || text[0] !in "01") return null
        val d = text.substring(1, 7)
        val body = when (d[5]) {
            '0', '1', '2' -> d.substring(0, 2) + d[5] + "0000" + d.substring(2, 5)
            '3' -> d.substring(0, 3) + "00000" + d.substring(3, 5)
            '4' -> d.substring(0, 4) + "00000" + d[4]
            else -> d.substring(0, 5) + "0000" + d[5]
        }
        return "0${text[0]}$body${text[7]}".takeIf(::checks)
    }
}

/** A code is taken when two consecutive frames that had one read the same: a single frame can misread. */
class ScanAgreement {
    private var last: ProductCode? = null

    fun offer(read: CodeRead): ProductCode? {
        val code = (read as? CodeRead.Valid)?.code ?: return null
        val agreed = code.takeIf { it == last }
        last = code
        return agreed
    }
}

/** Stable causes. The Spanish text of each is the app's. */
object ProductCauses {
    const val CODE_BLANK = "product.code.blank"
    const val CODE_NOT_DIGITS = "product.code.not_digits"
    const val CODE_LENGTH = "product.code.length"
    const val CODE_CHECK_DIGIT = "product.code.check_digit"
    const val CODE_IN_STORE = "product.code.in_store"

    const val UNKNOWN = "product.lookup.unknown"
    const val RATE_LIMITED = "product.lookup.rate_limited"
    const val SERVER_ERROR = "product.lookup.server_error"
    const val UNEXPECTED_STATUS = "product.lookup.unexpected_status"
    const val NOT_JSON = "product.lookup.not_json"
    const val UNEXPECTED_ANSWER = "product.lookup.unexpected_answer"
    const val OTHER_PRODUCT = "product.lookup.other_product"
    const val OFFLINE = "product.lookup.offline"
    const val TIMED_OUT = "product.lookup.timed_out"
    const val TOO_LARGE = "product.lookup.too_large"
    const val CONNECTION_FAILED = "product.lookup.connection_failed"

    const val NEGATIVE = "product.nutrient.negative"
    const val OVER_100 = "product.nutrient.over_100"
    const val WRONG_UNIT = "product.nutrient.wrong_unit"
    const val NOT_USABLE = "product.nutrient.not_usable"
    const val SUM_OVER_100 = "product.nutrient.sum_over_100"
}
