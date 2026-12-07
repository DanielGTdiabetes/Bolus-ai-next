package org.bolusai.next.ui

import org.bolusai.next.R
import org.bolusai.profile.BasalAdjustmentProfile
import org.bolusai.profile.BasalAdjustmentSettings
import org.bolusai.profile.ProfileContent
import org.bolusai.profile.ProfileEditor
import org.bolusai.profile.ProfileFailure

/**
 * Pure rules of the «Sugerir ajuste de la basal» box of Ajustes → Cálculo (ADR 0096), apart from the profile model so
 * they run on the JVM. The shared module owns the coherence rule; this maps it to the field key and its text.
 */
internal object BasalAdjustmentForm {
    /** Shown as ticked only when the version declares `1`; unknown and `0` show it unticked. */
    fun isOn(content: ProfileContent): Boolean = BasalAdjustmentSettings.read(content) == BasalAdjustmentProfile.On

    /** Field errors that refuse «Guardar», by field key; empty when the box can be saved. */
    fun saveErrors(editor: ProfileEditor): Map<String, ProfileFailure> =
        editor.basalAdjustmentProblems.mapKeys { ProfileFieldKeys.limitKey(it.key) }

    /** Readable text of a refusal of this box, or null for any other failure. */
    fun message(failure: ProfileFailure): Int? =
        if (failure == ProfileFailure.BASAL_ADJUSTMENT_SWITCH_INVALID) R.string.profile_basal_adjustment_error_switch else null
}
