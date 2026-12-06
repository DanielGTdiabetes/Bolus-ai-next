package org.bolusai.next.ui

import org.bolusai.next.R
import org.bolusai.profile.DualAutoFormStart
import org.bolusai.profile.DualAutoSettings
import org.bolusai.profile.ProfileContent
import org.bolusai.profile.ProfileEditor
import org.bolusai.profile.ProfileFailure
import org.bolusai.profile.ProfileValue

/**
 * Pure rules of the automatic dual bolus in the «Bolo dual» card of Ajustes → Cálculo (ADR 0089), apart from the profile
 * model so they run on the JVM. The shared module owns the amounts, their coherence and the starting values; this only
 * maps them to field keys and texts. There is no stored switch: the box shows on while an amount is entered.
 */
internal object DualAutoForm {
    /** The cause this section puts on its fields when «Guardar» is refused; cleared as soon as one of them changes. */
    val SAVE_FAILURES: Set<ProfileFailure> = setOf(ProfileFailure.DUAL_AUTO_NOT_POSITIVE)

    fun isDualAutoKey(key: String): Boolean = ProfileFieldKeys.parseLimitKey(key) in DualAutoSettings.FIELDS

    /** On while the form holds an amount of fat or of protein; both empty is off. */
    fun isOn(content: ProfileContent): Boolean = DualAutoSettings.FIELDS.any { content.limit(it) is ProfileValue.Entered }

    /**
     * Texts to type when the user ticks the box: the starting values of [DualAutoFormStart] (owner decision of
     * 2026-12-06), only in fields with nothing entered and no text typed. A stored or typed value always wins, and
     * nothing is stored until «Guardar».
     */
    fun startingTexts(content: ProfileContent, input: (String) -> String): Map<String, String> =
        DualAutoFormStart.proposals(content).entries
            .map { (limit, value) -> ProfileFieldKeys.limitKey(limit) to value.text }
            .filter { (key, _) -> input(key).isBlank() }
            .toMap()

    /** Unticking empties both amounts: the texts to type, by field key. */
    val CLEARED: Map<String, String> = DualAutoSettings.FIELDS.associate { ProfileFieldKeys.limitKey(it) to "" }

    /** Field errors that refuse «Guardar», by field key; empty when the section can be saved. */
    fun saveErrors(editor: ProfileEditor): Map<String, ProfileFailure> =
        editor.dualAutoProblems.mapKeys { ProfileFieldKeys.limitKey(it.key) }

    /** Readable text of a refusal of this section, or null for any other failure. */
    fun message(failure: ProfileFailure): Int? = when (failure) {
        ProfileFailure.DUAL_AUTO_NOT_POSITIVE -> R.string.profile_dual_auto_error_not_positive
        else -> null
    }
}
