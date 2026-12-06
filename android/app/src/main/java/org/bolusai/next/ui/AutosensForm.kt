package org.bolusai.next.ui

import org.bolusai.next.R
import org.bolusai.profile.AutosensFormStart
import org.bolusai.profile.AutosensSettings
import org.bolusai.profile.ProfileContent
import org.bolusai.profile.ProfileEditor
import org.bolusai.profile.ProfileFailure
import org.bolusai.profile.ProfileLimit
import org.bolusai.profile.SettingRead

/**
 * Pure rules of the Autosens section of Ajustes → Cálculo (ADR 0072), apart from the profile model so they run on
 * the JVM. The shared module owns the coherence rule and the starting values; this only maps them to field keys and
 * texts.
 */
internal object AutosensForm {
    /** The causes this section puts on its fields when «Guardar» is refused; cleared as soon as any field changes. */
    val SAVE_FAILURES: Set<ProfileFailure> = setOf(ProfileFailure.AUTOSENS_SWITCH_INVALID, ProfileFailure.AUTOSENS_REQUIRED,
        ProfileFailure.AUTOSENS_NOT_POSITIVE, ProfileFailure.AUTOSENS_MIN_ABOVE_MAX,
        ProfileFailure.AUTOSENS_BOUNDS_EXCLUDE_ONE)

    /** The numeric fields under the switch, in screen order. */
    val VALUE_FIELDS: List<ProfileLimit> = AutosensSettings.FIELDS - ProfileLimit.AUTOSENS_ENABLED

    fun isAutosensKey(key: String): Boolean = ProfileFieldKeys.parseLimitKey(key) in AutosensSettings.FIELDS

    /** Shown as on only when the version declares `1`; unknown and `0` show it off. */
    fun isOn(content: ProfileContent): Boolean = AutosensSettings.enabled(content) == SettingRead.Provided(true)

    /**
     * Texts to type when the user switches Autosens on: the starting values of [AutosensFormStart] (owner decision of
     * 2026-12-05), only in fields with nothing entered and no text typed. A stored or typed value always wins.
     */
    fun startingTexts(content: ProfileContent, input: (String) -> String): Map<String, String> =
        AutosensFormStart.proposals(content).entries
            .map { (limit, value) -> ProfileFieldKeys.limitKey(limit) to value.text }
            .filter { (key, _) -> input(key).isBlank() }
            .toMap()

    /** Field errors that refuse «Guardar», by field key; empty when the section can be saved. */
    fun saveErrors(editor: ProfileEditor): Map<String, ProfileFailure> =
        editor.autosensProblems.mapKeys { ProfileFieldKeys.limitKey(it.key) }

    /** Readable text of a refusal of this section, or null for any other failure. */
    fun message(failure: ProfileFailure): Int? = when (failure) {
        ProfileFailure.AUTOSENS_SWITCH_INVALID -> R.string.profile_autosens_error_switch
        ProfileFailure.AUTOSENS_REQUIRED -> R.string.profile_autosens_error_required
        ProfileFailure.AUTOSENS_NOT_POSITIVE -> R.string.profile_autosens_error_not_positive
        ProfileFailure.AUTOSENS_MIN_ABOVE_MAX -> R.string.profile_autosens_error_min_above_max
        ProfileFailure.AUTOSENS_BOUNDS_EXCLUDE_ONE -> R.string.profile_autosens_error_bounds_exclude_one
        else -> null
    }
}
