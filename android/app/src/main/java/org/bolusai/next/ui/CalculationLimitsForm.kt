package org.bolusai.next.ui

import org.bolusai.next.R
import org.bolusai.profile.ProfileEditor
import org.bolusai.profile.ProfileFailure
import org.bolusai.profile.ProfileLimit

/**
 * Pure rules of the «Límites del cálculo» section of Ajustes → Cálculo (ADR 0085), apart from the profile model so they
 * run on the JVM. The shared module owns the rule (the maximum bolus is a whole number of rounding steps); this only
 * maps it to field keys and texts.
 */
internal object CalculationLimitsForm {
    /** The causes this section puts on its fields when «Guardar» is refused; cleared as soon as either field changes. */
    val SAVE_FAILURES: Set<ProfileFailure> = setOf(ProfileFailure.MAX_BOLUS_NOT_ON_STEP)

    /** The fields the rule reads: changing either judges it again on the next «Guardar». */
    private val FIELDS = setOf(ProfileLimit.ROUND_STEP, ProfileLimit.MAX_BOLUS)

    fun isRuleKey(key: String): Boolean = ProfileFieldKeys.parseLimitKey(key) in FIELDS

    /** Field errors that refuse «Guardar», by field key; empty when the section can be saved. */
    fun saveErrors(editor: ProfileEditor): Map<String, ProfileFailure> =
        editor.limitsProblems.mapKeys { ProfileFieldKeys.limitKey(it.key) }

    /** Readable text of a refusal of this section, or null for any other failure. */
    fun message(failure: ProfileFailure): Int? = when (failure) {
        ProfileFailure.MAX_BOLUS_NOT_ON_STEP -> R.string.profile_limit_error_max_bolus_not_on_step
        else -> null
    }
}
