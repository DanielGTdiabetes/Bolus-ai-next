package org.bolusai.profile

/**
 * Coherence of the calculation limits when they are saved (ADR 0085, owner decision of 2026-12-06, «Bajar al múltiplo
 * y validar»): the maximum bolus must be a whole number of rounding steps. Checked only when both are entered and the
 * step is greater than 0; nothing is filled in or rounded. A maximum saved before this rule is never refused on read:
 * the engine goes down to the multiple and says so in its facts.
 */
object CalculationLimits {
    private const val SCALE = 1000L

    /** Why the calculation limits of [content] cannot be saved, per field; empty when they can. */
    fun problems(content: ProfileContent): Map<ProfileLimit, ProfileFailure> {
        val step = (content.limit(ProfileLimit.ROUND_STEP) as? ProfileValue.Entered)?.decimal ?: return emptyMap()
        val maximum = (content.limit(ProfileLimit.MAX_BOLUS) as? ProfileValue.Entered)?.decimal ?: return emptyMap()
        val s = thousandths(step)
        if (s <= 0L) return emptyMap()
        return if (thousandths(maximum) % s == 0L) emptyMap()
        else mapOf(ProfileLimit.MAX_BOLUS to ProfileFailure.MAX_BOLUS_NOT_ON_STEP)
    }

    /** A canonical decimal (at most three decimals) as an exact whole number of thousandths. */
    internal fun thousandths(decimal: CanonicalDecimal): Long {
        val text = decimal.text
        val dot = text.indexOf('.')
        if (dot < 0) return text.toLong() * SCALE
        return text.substring(0, dot).toLong() * SCALE + text.substring(dot + 1).padEnd(3, '0').toLong()
    }
}
