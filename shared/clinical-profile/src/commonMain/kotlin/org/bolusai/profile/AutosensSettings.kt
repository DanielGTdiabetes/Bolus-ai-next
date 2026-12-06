package org.bolusai.profile

/**
 * One profile-wide setting as a consumer reads it: [Provided], or [Unavailable] with a stable cause. It mirrors the
 * engine's `Input` so a use case maps it one to one; nothing unknown is ever turned into a value.
 */
sealed interface SettingRead<out T> {
    data class Provided<T>(val value: T) : SettingRead<T>
    data class Unavailable(val cause: String) : SettingRead<Nothing>
}

/**
 * The Autosens settings of content schema 9 (ADR 0072), as declared by the user. Every reader is pure and adds no
 * default: a version of an earlier schema reads `profile.<code>.not_in_schema`, an empty field
 * `profile.<code>.not_configured` and a value that cannot be what the field means `profile.<code>.invalid`.
 */
object AutosensSettings {
    val FIELDS: List<ProfileLimit> = ProfileLimit.of(ProfileFieldGroup.AUTOSENS)

    /** The fields that must be entered while Autosens is on. The typical daily dose is not one of them. */
    val REQUIRED_WHEN_ON: List<ProfileLimit> =
        listOf(ProfileLimit.AUTOSENS_MIN_RATIO, ProfileLimit.AUTOSENS_MAX_RATIO, ProfileLimit.CARB_ABSORPTION)

    /** `0` is off and `1` is on, as Legacy `AutosensConfig.enabled`; any other value is invalid, never guessed. */
    fun enabled(content: ProfileContent): SettingRead<Boolean> = when (val read = decimal(content, ProfileLimit.AUTOSENS_ENABLED)) {
        is SettingRead.Unavailable -> read
        is SettingRead.Provided -> when (read.value.text) {
            "0" -> SettingRead.Provided(false)
            "1" -> SettingRead.Provided(true)
            else -> invalid(ProfileLimit.AUTOSENS_ENABLED)
        }
    }

    /** Lower bound of the factor (Legacy `AutosensConfig.min_ratio`), `×`. */
    fun minRatio(content: ProfileContent): SettingRead<CanonicalDecimal> = decimal(content, ProfileLimit.AUTOSENS_MIN_RATIO)

    /** Upper bound of the factor (Legacy `AutosensConfig.max_ratio`), `×`. */
    fun maxRatio(content: ProfileContent): SettingRead<CanonicalDecimal> = decimal(content, ProfileLimit.AUTOSENS_MAX_RATIO)

    /**
     * Usual total daily dose in U (Legacy `UserSettings.tdd_u`). Not configured is a legitimate state while Autosens is
     * on: Legacy then takes the average of the last seven days as the baseline; that rule belongs to the engine.
     */
    fun typicalDailyDose(content: ProfileContent): SettingRead<CanonicalDecimal> = decimal(content, ProfileLimit.TDD_TYPICAL)

    /** Carbohydrate absorption Autosens models meals with (Legacy `MealDuration.lunch`), whole minutes. */
    fun carbAbsorptionMinutes(content: ProfileContent): SettingRead<Int> =
        when (val read = decimal(content, ProfileLimit.CARB_ABSORPTION)) {
            is SettingRead.Unavailable -> read
            is SettingRead.Provided -> read.value.text.toIntOrNull()?.let { SettingRead.Provided(it) }
                ?: invalid(ProfileLimit.CARB_ABSORPTION)
        }

    /**
     * The ratio that leaves the carb ratio and the ISF as they are, «sin ajuste». A definition, not a clinical value:
     * the same as the engine's `AutosensCauses.NEUTRAL_RATIO` (ADR 0084).
     */
    val NEUTRAL_RATIO: CanonicalDecimal = CanonicalDecimal("1")

    /**
     * Why these settings cannot be saved as they are, per field; empty when they can. Structure and coherence only, no
     * clinical range: the switch is `0` or `1`; with Autosens on, both ratios and the absorption are entered, every
     * entered value of the group is above `0` and the minimum is not above the maximum (Legacy `autosens_hybrid.py`:
     * `min_ratio <= 0 or max_ratio <= 0 or min_ratio > max_ratio` is invalid). ADR 0084 adds that the bounds hold the
     * neutral ratio, minimum ≤ 1 ≤ maximum, so «no adjustment» is always a value the bounds allow. With Autosens off or
     * unknown nothing else is checked, and a version without the group has nothing to check.
     */
    fun problems(content: ProfileContent): Map<ProfileLimit, ProfileFailure> = buildMap {
        val switch = content.limit(ProfileLimit.AUTOSENS_ENABLED) ?: return@buildMap
        if (switch is ProfileValue.Entered && switch.decimal.text != "0" && switch.decimal.text != "1") {
            put(ProfileLimit.AUTOSENS_ENABLED, ProfileFailure.AUTOSENS_SWITCH_INVALID)
            return@buildMap
        }
        if (enabled(content) != SettingRead.Provided(true)) return@buildMap
        REQUIRED_WHEN_ON.forEach { if (content.limit(it) !is ProfileValue.Entered) put(it, ProfileFailure.AUTOSENS_REQUIRED) }
        (REQUIRED_WHEN_ON + ProfileLimit.TDD_TYPICAL).forEach { limit ->
            val value = content.limit(limit) as? ProfileValue.Entered ?: return@forEach
            if (value.decimal.text == "0") put(limit, ProfileFailure.AUTOSENS_NOT_POSITIVE)
        }
        val min = (content.limit(ProfileLimit.AUTOSENS_MIN_RATIO) as? ProfileValue.Entered)?.decimal
        val max = (content.limit(ProfileLimit.AUTOSENS_MAX_RATIO) as? ProfileValue.Entered)?.decimal
        if (min != null && max != null && ProfileLimit.AUTOSENS_MIN_RATIO !in this && ProfileLimit.AUTOSENS_MAX_RATIO !in this &&
            min.text.toDouble() > max.text.toDouble()) {
            put(ProfileLimit.AUTOSENS_MIN_RATIO, ProfileFailure.AUTOSENS_MIN_ABOVE_MAX)
        }
        val neutral = NEUTRAL_RATIO.text.toDouble()
        if (min != null && ProfileLimit.AUTOSENS_MIN_RATIO !in this && ProfileLimit.AUTOSENS_MAX_RATIO !in this &&
            min.text.toDouble() > neutral) {
            put(ProfileLimit.AUTOSENS_MIN_RATIO, ProfileFailure.AUTOSENS_BOUNDS_EXCLUDE_ONE)
        }
        if (max != null && ProfileLimit.AUTOSENS_MIN_RATIO !in this && ProfileLimit.AUTOSENS_MAX_RATIO !in this &&
            max.text.toDouble() < neutral) {
            put(ProfileLimit.AUTOSENS_MAX_RATIO, ProfileFailure.AUTOSENS_BOUNDS_EXCLUDE_ONE)
        }
    }

    /**
     * Autosens as a whole, for a consumer that needs every setting at once. Bounds that leave out 1
     * ([ProfileFailure.AUTOSENS_BOUNDS_EXCLUDE_ONE]) can only come from a version saved before ADR 0084; they are read
     * as declared, so the single engine refuses them with `autosens.ratio_bounds.exclude_neutral` and Bolo says why
     * Autosens changed nothing, instead of Autosens silently reading as unknown.
     */
    fun read(content: ProfileContent): AutosensProfile {
        when (val switch = enabled(content)) {
            is SettingRead.Unavailable -> return AutosensProfile.Unavailable(switch.cause)
            is SettingRead.Provided -> if (!switch.value) return AutosensProfile.Off
        }
        problems(content).entries.firstOrNull { it.value != ProfileFailure.AUTOSENS_BOUNDS_EXCLUDE_ONE }?.let { (limit, failure) ->
            val missing = decimal(content, limit) as? SettingRead.Unavailable
            return AutosensProfile.Unavailable(
                if (failure == ProfileFailure.AUTOSENS_REQUIRED && missing != null) missing.cause else invalid(limit).cause)
        }
        val min = minRatio(content) as SettingRead.Provided
        val max = maxRatio(content) as SettingRead.Provided
        return when (val absorption = carbAbsorptionMinutes(content)) {
            is SettingRead.Unavailable -> AutosensProfile.Unavailable(absorption.cause)
            is SettingRead.Provided -> AutosensProfile.On(min.value, max.value, typicalDailyDose(content), absorption.value)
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

/** [AutosensSettings.read]: off, on with coherent settings, or unknown with the cause of the first field at fault. */
sealed interface AutosensProfile {
    data object Off : AutosensProfile

    /** [typicalDailyDose] may be unavailable: Legacy then uses the seven-day average (an engine rule, ADR 0072). */
    data class On(
        val minRatio: CanonicalDecimal,
        val maxRatio: CanonicalDecimal,
        val typicalDailyDose: SettingRead<CanonicalDecimal>,
        val carbAbsorptionMinutes: Int,
    ) : AutosensProfile

    data class Unavailable(val cause: String) : AutosensProfile
}

/**
 * Starting values the settings form proposes for Autosens (owner decision of 2026-12-05, ADR 0072: «utiliza como punto
 * de partida los que ya tiene bolus_ai que son los ya probados»). They are form text only: storage, codec,
 * fingerprint and every reader above never use them, and they become profile data only when the user saves them.
 * The switch and the typical daily dose have none (Legacy `tdd_u` has no value). All from `DanielGTdiabetes/bolus_ai`
 * `main` `e48c4ab896751091f323379b17c6211aff793487`.
 */
object AutosensFormStart {
    const val LEGACY_SHA = "e48c4ab896751091f323379b17c6211aff793487"

    /** `backend/app/models/settings.py` `AutosensConfig.min_ratio = 0.7` (also `SettingsPage.jsx` `defaults.autosens`). */
    val MIN_RATIO = CanonicalDecimal("0.7")

    /** `backend/app/models/settings.py` `AutosensConfig.max_ratio = 1.2` (also `SettingsPage.jsx` `defaults.autosens`). */
    val MAX_RATIO = CanonicalDecimal("1.2")

    /** `backend/app/models/settings.py` `MealDuration.lunch = 180`, read by `autosens_service.py` as `absorption.lunch`. */
    val CARB_ABSORPTION_MINUTES = CanonicalDecimal("180")

    val VALUES: Map<ProfileLimit, CanonicalDecimal> = mapOf(
        ProfileLimit.AUTOSENS_MIN_RATIO to MIN_RATIO,
        ProfileLimit.AUTOSENS_MAX_RATIO to MAX_RATIO,
        ProfileLimit.CARB_ABSORPTION to CARB_ABSORPTION_MINUTES,
    )

    /**
     * The proposal for the fields of [content] that hold no entered value; a stored or typed value always wins and is
     * never in the result.
     */
    fun proposals(content: ProfileContent): Map<ProfileLimit, CanonicalDecimal> =
        VALUES.filterKeys { content.limit(it) !is ProfileValue.Entered }
}
