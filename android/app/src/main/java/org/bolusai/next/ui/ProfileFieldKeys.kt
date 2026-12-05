package org.bolusai.next.ui

import org.bolusai.profile.ProfileLimit

/**
 * Field keys of the limits of Ajustes → Cálculo. Kept apart from the profile model so pure form rules (ADR 0072) can
 * use them without reaching the model, which only its screen and the activity may use (ADR 0017).
 */
internal object ProfileFieldKeys {
    private const val LIMIT_PREFIX = "limit:"

    fun limitKey(limit: ProfileLimit): String = "$LIMIT_PREFIX${limit.code}"

    fun parseLimitKey(key: String): ProfileLimit? =
        key.takeIf { it.startsWith(LIMIT_PREFIX) }?.let { ProfileLimit.fromCode(it.removePrefix(LIMIT_PREFIX)) }
}
