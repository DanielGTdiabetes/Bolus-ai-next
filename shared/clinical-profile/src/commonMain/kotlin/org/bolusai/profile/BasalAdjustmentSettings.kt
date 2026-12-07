package org.bolusai.profile

/**
 * The switch «Sugerir ajuste de la basal» of content schema 13 (ADR 0096), as declared by the user. The reader is pure
 * and adds no default: a version of an earlier schema or an empty switch suggests nothing, exactly as a profile saved
 * before ADR 0096; `1` is the suggestion; any other value is a switch that cannot be read, with its cause.
 */
object BasalAdjustmentSettings {
    val FIELDS: List<ProfileLimit> = ProfileLimit.of(ProfileFieldGroup.BASAL_ADJUSTMENT)

    /** Why the switch of [content] cannot be saved: only `0` or `1`. Structure only; empty when it can. */
    fun problems(content: ProfileContent): Map<ProfileLimit, ProfileFailure> = buildMap {
        val switch = content.limit(ProfileLimit.BASAL_ADJUSTMENT_ENABLED)
        if (switch is ProfileValue.Entered && switch.decimal.text != "0" && switch.decimal.text != "1") {
            put(ProfileLimit.BASAL_ADJUSTMENT_ENABLED, ProfileFailure.BASAL_ADJUSTMENT_SWITCH_INVALID)
        }
    }

    fun read(content: ProfileContent): BasalAdjustmentProfile =
        when (val switch = content.limit(ProfileLimit.BASAL_ADJUSTMENT_ENABLED)) {
            null, ProfileValue.NotConfigured -> BasalAdjustmentProfile.Off
            is ProfileValue.Entered -> when (switch.decimal.text) {
                "0" -> BasalAdjustmentProfile.Off
                "1" -> BasalAdjustmentProfile.On
                else -> BasalAdjustmentProfile.Unavailable("profile.${ProfileLimit.BASAL_ADJUSTMENT_ENABLED.code}.invalid")
            }
        }
}

/** [BasalAdjustmentSettings.read]: no suggestion, the suggestion, or a switch that cannot be read, with the cause. */
sealed interface BasalAdjustmentProfile {
    data object Off : BasalAdjustmentProfile

    data object On : BasalAdjustmentProfile

    data class Unavailable(val cause: String) : BasalAdjustmentProfile
}
