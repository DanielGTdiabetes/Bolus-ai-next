package org.bolusai.next.ui

import org.bolusai.next.R
import org.bolusai.profile.ProfileContent
import org.bolusai.profile.ProfileEditor
import org.bolusai.profile.ProfileFailure
import org.bolusai.profile.ProfileLimit
import org.bolusai.profile.SettingRead
import org.bolusai.profile.TrendRoundingFormStart
import org.bolusai.profile.TrendRoundingSettings

/**
 * Pure rules of the «Redondeo según la flecha» box of Ajustes → Cálculo (ADR 0090), apart from the profile model so they
 * run on the JVM. The shared module owns the coherence rule and the starting value; this only maps them to field keys
 * and texts.
 */
internal object TrendRoundingForm {
    /** The causes this box puts on its fields when «Guardar» is refused; cleared as soon as either field changes. */
    val SAVE_FAILURES: Set<ProfileFailure> = setOf(ProfileFailure.TREND_ROUNDING_SWITCH_INVALID,
        ProfileFailure.TREND_ROUNDING_REQUIRED, ProfileFailure.TREND_ROUNDING_NOT_POSITIVE)

    fun isTrendRoundingKey(key: String): Boolean = ProfileFieldKeys.parseLimitKey(key) in TrendRoundingSettings.FIELDS

    /** Shown as ticked only when the version declares `1`; unknown and `0` show it unticked. */
    fun isOn(content: ProfileContent): Boolean = TrendRoundingSettings.enabled(content) == SettingRead.Provided(true)

    /**
     * Texts to type when the user ticks the box: the 0,5 U of [TrendRoundingFormStart], only when the maximum change
     * holds nothing entered and no text is typed. A stored or typed value always wins; nothing is stored until «Guardar».
     */
    fun startingTexts(content: ProfileContent, input: (String) -> String): Map<String, String> =
        TrendRoundingFormStart.proposals(content).entries
            .map { (limit, value) -> ProfileFieldKeys.limitKey(limit) to value.text }
            .filter { (key, _) -> input(key).isBlank() }
            .toMap()

    /** Field errors that refuse «Guardar», by field key; empty when the box can be saved. */
    fun saveErrors(editor: ProfileEditor): Map<String, ProfileFailure> =
        editor.trendRoundingProblems.mapKeys { ProfileFieldKeys.limitKey(it.key) }

    /** Readable text of a refusal of this box, or null for any other failure. */
    fun message(failure: ProfileFailure): Int? = when (failure) {
        ProfileFailure.TREND_ROUNDING_SWITCH_INVALID -> R.string.profile_trend_rounding_error_switch
        ProfileFailure.TREND_ROUNDING_REQUIRED -> R.string.profile_trend_rounding_error_required
        ProfileFailure.TREND_ROUNDING_NOT_POSITIVE -> R.string.profile_trend_rounding_error_not_positive
        else -> null
    }

    /** The field under the box. */
    val MAX_CHANGE: ProfileLimit = ProfileLimit.TREND_ROUNDING_MAX_CHANGE
}
