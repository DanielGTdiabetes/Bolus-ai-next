package org.bolusai.engine.candidate

/**
 * Exact decimal arithmetic on canonical [Quantity] texts (ADR 0085). A canonical quantity has at most six integer
 * digits and three decimals, so it is a whole number of thousandths that fits a [Long] without loss. Nothing here
 * rounds or tolerates: `floor(7.0 / 0.5)` is 14, never 13 because of a binary representation.
 */
internal object StepArithmetic {
    private const val SCALE = 1000L

    /** The quantity as a whole number of thousandths. */
    fun thousandths(quantity: Quantity): Long {
        val text = quantity.text
        val dot = text.indexOf('.')
        if (dot < 0) return text.toLong() * SCALE
        val fraction = text.substring(dot + 1).padEnd(3, '0')
        return text.substring(0, dot).toLong() * SCALE + fraction.toLong()
    }

    /** Whether [value] is a whole number of [step]s. [step] must be greater than 0. */
    fun isMultiple(value: Quantity, step: Quantity): Boolean {
        val s = thousandths(step)
        require(s > 0) { "engine.step.not_positive" }
        return thousandths(value) % s == 0L
    }

    /**
     * The largest whole number of [step]s that does not exceed [value], as the [Double] nearest to that exact decimal.
     * It is never above [value]: both are exact decimals and the conversion to [Double] keeps their order. When [value]
     * is already a multiple, the result is exactly `value.value`.
     */
    fun floorToStep(value: Quantity, step: Quantity): Double {
        val s = thousandths(step)
        require(s > 0) { "engine.step.not_positive" }
        val floored = thousandths(value) / s * s
        val fraction = (floored % SCALE).toString().padStart(3, '0').trimEnd('0')
        return (if (fraction.isEmpty()) "${floored / SCALE}" else "${floored / SCALE}.$fraction").toDouble()
    }
}
