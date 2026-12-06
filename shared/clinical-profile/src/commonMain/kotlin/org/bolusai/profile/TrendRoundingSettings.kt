package org.bolusai.profile

/**
 * The rounding by the sensor arrow of content schema 11 (ADR 0090): the switch and the maximum change in U, as declared
 * by the user. Every reader is pure and adds no default: a version of an earlier schema reads
 * `profile.<code>.not_in_schema`, an empty field `profile.<code>.not_configured` and a value that cannot be what the
 * field means `profile.<code>.invalid`. A switch that is not `1` is the ordinary rounding.
 */
object TrendRoundingSettings {
    val FIELDS: List<ProfileLimit> = ProfileLimit.of(ProfileFieldGroup.TREND_ROUNDING)

    /** `0` is off and `1` is on, as Legacy `TechneRoundingConfig.enabled`; any other value is invalid, never guessed. */
    fun enabled(content: ProfileContent): SettingRead<Boolean> =
        when (val read = decimal(content, ProfileLimit.TREND_ROUNDING_ENABLED)) {
            is SettingRead.Unavailable -> read
            is SettingRead.Provided -> when (read.value.text) {
                "0" -> SettingRead.Provided(false)
                "1" -> SettingRead.Provided(true)
                else -> invalid(ProfileLimit.TREND_ROUNDING_ENABLED)
            }
        }

    /** Largest change from the nearest step the arrow may make (Legacy `TechneRoundingConfig.max_step_change`), U. */
    fun maxChange(content: ProfileContent): SettingRead<CanonicalDecimal> =
        decimal(content, ProfileLimit.TREND_ROUNDING_MAX_CHANGE)

    /**
     * Why these settings cannot be saved as they are, per field; empty when they can. Structure only, no clinical range:
     * the switch is `0` or `1`; with the switch on, the maximum change is entered and above `0` (the storage already
     * refuses a negative one). With the switch off or unknown nothing else is checked, and a version without the group
     * has nothing to check.
     */
    fun problems(content: ProfileContent): Map<ProfileLimit, ProfileFailure> = buildMap {
        val switch = content.limit(ProfileLimit.TREND_ROUNDING_ENABLED) ?: return@buildMap
        if (switch is ProfileValue.Entered && switch.decimal.text != "0" && switch.decimal.text != "1") {
            put(ProfileLimit.TREND_ROUNDING_ENABLED, ProfileFailure.TREND_ROUNDING_SWITCH_INVALID)
            return@buildMap
        }
        if (enabled(content) != SettingRead.Provided(true)) return@buildMap
        when (val max = content.limit(ProfileLimit.TREND_ROUNDING_MAX_CHANGE)) {
            is ProfileValue.Entered ->
                if (max.decimal.text == "0") put(ProfileLimit.TREND_ROUNDING_MAX_CHANGE, ProfileFailure.TREND_ROUNDING_NOT_POSITIVE)
            else -> put(ProfileLimit.TREND_ROUNDING_MAX_CHANGE, ProfileFailure.TREND_ROUNDING_REQUIRED)
        }
    }

    /**
     * The rounding by the arrow as a whole. Off when the switch is `0`, not configured or not in the schema: a profile
     * saved before ADR 0090 rounds as before. On only with a coherent maximum change; a switch on whose maximum cannot be
     * read is [TrendRoundingProfile.Unavailable] with the cause, so the calculation rounds to the nearest and says why.
     */
    fun read(content: ProfileContent): TrendRoundingProfile {
        when (val switch = enabled(content)) {
            is SettingRead.Unavailable ->
                return if (switch.cause.endsWith(".invalid")) TrendRoundingProfile.Unavailable(switch.cause)
                else TrendRoundingProfile.Off
            is SettingRead.Provided -> if (!switch.value) return TrendRoundingProfile.Off
        }
        return when (val max = maxChange(content)) {
            is SettingRead.Unavailable -> TrendRoundingProfile.Unavailable(max.cause)
            is SettingRead.Provided ->
                if (max.value.text == "0") TrendRoundingProfile.Unavailable(invalid(ProfileLimit.TREND_ROUNDING_MAX_CHANGE).cause)
                else TrendRoundingProfile.On(max.value)
        }
    }

    private fun decimal(content: ProfileContent, limit: ProfileLimit): SettingRead<CanonicalDecimal> =
        when (val value = content.limit(limit)) {
            null -> SettingRead.Unavailable("profile.${limit.code}.not_in_schema")
            ProfileValue.NotConfigured -> SettingRead.Unavailable("profile.${limit.code}.not_configured")
            is ProfileValue.Entered -> SettingRead.Provided(value.decimal)
        }

    private fun invalid(limit: ProfileLimit) = SettingRead.Unavailable("profile.${limit.code}.invalid")
}

/** [TrendRoundingSettings.read]: off, on with its maximum change, or a switch on that cannot be read, with the cause. */
sealed interface TrendRoundingProfile {
    data object Off : TrendRoundingProfile

    data class On(val maxChange: CanonicalDecimal) : TrendRoundingProfile

    data class Unavailable(val cause: String) : TrendRoundingProfile
}

/**
 * Starting value the settings form proposes for the maximum change when the switch is ticked (ADR 0090), as the
 * Autosens ones of ADR 0072. Form text only: storage, codec, fingerprint and every reader above never use it, and it
 * becomes profile data only when the user saves it. The switch has none. From `DanielGTdiabetes/bolus_ai` `main`
 * `e48c4ab896751091f323379b17c6211aff793487`.
 */
object TrendRoundingFormStart {
    const val LEGACY_SHA = "e48c4ab896751091f323379b17c6211aff793487"

    /**
     * `backend/app/models/settings.py:165` `TechneRoundingConfig.max_step_change = 0.5` (also
     * `frontend/src/pages/SettingsPage.jsx:685` `defaults.techne`).
     */
    val MAX_CHANGE = CanonicalDecimal("0.5")

    val VALUES: Map<ProfileLimit, CanonicalDecimal> = mapOf(ProfileLimit.TREND_ROUNDING_MAX_CHANGE to MAX_CHANGE)

    /** The proposal for the fields of [content] that hold no entered value; a stored or typed value always wins. */
    fun proposals(content: ProfileContent): Map<ProfileLimit, CanonicalDecimal> =
        VALUES.filterKeys { content.limit(it) !is ProfileValue.Entered }
}
