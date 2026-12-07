package org.bolusai.profile

/**
 * The switch «Curva de absorción según la comida» of content schema 12 (ADR 0095), as declared by the user. The reader
 * is pure and adds no default: a version of an earlier schema or an empty switch is the linear COB of before, exactly
 * as a profile saved before ADR 0095; `1` is the curve; any other value is a switch that cannot be read, with its cause.
 */
object CarbCurveSettings {
    val FIELDS: List<ProfileLimit> = ProfileLimit.of(ProfileFieldGroup.CARB_CURVE)

    /** Why the switch of [content] cannot be saved: only `0` or `1`. Structure only; empty when it can. */
    fun problems(content: ProfileContent): Map<ProfileLimit, ProfileFailure> = buildMap {
        val switch = content.limit(ProfileLimit.CARB_CURVE_ENABLED)
        if (switch is ProfileValue.Entered && switch.decimal.text != "0" && switch.decimal.text != "1") {
            put(ProfileLimit.CARB_CURVE_ENABLED, ProfileFailure.CARB_CURVE_SWITCH_INVALID)
        }
    }

    fun read(content: ProfileContent): CarbCurveProfile = when (val switch = content.limit(ProfileLimit.CARB_CURVE_ENABLED)) {
        null, ProfileValue.NotConfigured -> CarbCurveProfile.Off
        is ProfileValue.Entered -> when (switch.decimal.text) {
            "0" -> CarbCurveProfile.Off
            "1" -> CarbCurveProfile.On
            else -> CarbCurveProfile.Unavailable("profile.${ProfileLimit.CARB_CURVE_ENABLED.code}.invalid")
        }
    }
}

/** [CarbCurveSettings.read]: the linear COB, the carb curve, or a switch that cannot be read, with the cause. */
sealed interface CarbCurveProfile {
    data object Off : CarbCurveProfile

    data object On : CarbCurveProfile

    data class Unavailable(val cause: String) : CarbCurveProfile
}
