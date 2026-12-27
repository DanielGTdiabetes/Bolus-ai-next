package org.bolusai.profile

/** A profile-wide declaration. [NotConfigured] is explicit and never replaced by a default. */
sealed interface Setting<out T> {
    data object NotConfigured : Setting<Nothing>
    data class Declared<T>(val value: T) : Setting<T>
}

/** Declared glucose unit. Values are never converted between units. */
enum class GlucoseUnit(val code: String) {
    MG_DL("mg/dL"), MMOL_L("mmol/L");

    companion object {
        fun fromCode(code: String): GlucoseUnit? = entries.firstOrNull { it.code == code }
    }
}

/** IANA region identifier. Existence is checked by the platform before saving; reads check grammar only. */
data class ProfileTimeZone(val id: String) {
    init { require(isWellFormed(id)) { "profile.time_zone.malformed" } }

    companion object {
        private val PATTERN = Regex("^[A-Za-z][A-Za-z0-9_+\\-]*(/[A-Za-z0-9_+\\-]+){0,3}$")
        fun isWellFormed(id: String): Boolean = id.length in 1..64 && PATTERN.matches(id)
    }
}

/** Parameters whose meaning depends on the declared glucose unit are [glucoseDependent]. */
enum class ProfileParameter(val code: String, val glucoseDependent: Boolean) {
    CARB_RATIO("carb_ratio", false),
    INSULIN_SENSITIVITY("insulin_sensitivity", true),
    GLUCOSE_TARGET("glucose_target", true);

    /** Unit label derived from the catalog and the version's own glucose unit; null when it cannot be stated. */
    fun unitLabel(unit: Setting<GlucoseUnit>): String? = when (this) {
        CARB_RATIO -> "g/U"
        INSULIN_SENSITIVITY -> (unit as? Setting.Declared)?.let { "${it.value.code}/U" }
        GLUCOSE_TARGET -> (unit as? Setting.Declared)?.value?.code
    }

    companion object {
        fun fromCode(code: String): ProfileParameter? = entries.firstOrNull { it.code == code }
    }
}

/** What a profile-wide field is for. The UI groups them; storage, codec and confirmation treat them alike. */
enum class ProfileFieldGroup {
    CALCULATION_LIMITS, INSULIN_ACTION, NUTRITION_RULES, STACKING_SAFETY, DUAL_DELIVERY, PRE_BOLUS_WAIT, AUTOSENS,
    DUAL_AUTO, TREND_ROUNDING, CARB_CURVE, BASAL_ADJUSTMENT, PRE_BOLUS_NOVORAPID,
    INSULIN_PEAK_NOVORAPID,
}

/**
 * Profile-wide numeric fields, one value per version, never per time segment. Only a [glucoseDependent] field depends
 * on the glucose unit of its own version (content schema 8): it is never converted, is cleared when the unit changes and
 * cannot be entered without a declared unit. No range is checked here.
 *
 * - Content schema 2 (ADR 0025): the insulin limits of Legacy `UserSettings` (`round_step_u`, `max_bolus_u`,
 *   `max_correction_u`), in U.
 * - Content schema 3 (ADR 0027): the insulin action of Legacy `IOBConfig` (`dia_hours`, `peak_minutes`). Legacy
 *   defaults (4 h, 75 min) are never used. The peak is whole minutes, as Legacy stores it ([wholeNumber]); that is a
 *   representation rule, not a clinical range. The curve is not numeric and lives in [ProfileContent.insulinCurve].
 * - Content schema 4 (ADR 0029): the fibre and Warsaw settings of Legacy `CalculatorConfig` (`fiber_factor`,
 *   `fiber_threshold_g`) and `WarsawConfig` (`safety_factor`, `safety_factor_dual`, `trigger_threshold_kcal`). Legacy
 *   defaults (0.5, 5 g, 0.1, 0.2, 300 kcal) and ranges are never used. Legacy also has two switches
 *   (`subtract_fiber`, `warsaw.enabled`); here a factor of `0` is the switch off, which gives the same result. The
 *   trigger is whole kcal, as the Legacy `int`.
 * - Content schema 5 (ADR 0033): the IOB ceiling and the minimum interval between boluses of Legacy `UserSettings`
 *   (`max_iob_u`, `min_bolus_interval_min`). Legacy reads an absent ceiling as "no limit" and defaults the interval
 *   to `0`; neither default is used here: `0` is a declaration that switches the rule off. The interval is whole
 *   minutes, as the Legacy `int`.
 * - Content schema 6 (ADR 0038): the dual delivery settings of Legacy `DualBolusConfig` (`enabled_default`,
 *   `percent_now`) and one time until the second dose, which replaces its `duration_minutes` and
 *   `later_after_minutes` (owner decision of 2026-12-03). Legacy defaults (off, 70 %, 120 min) are never used. The
 *   switch is `0` or `1`, a declaration like the factors of schema 4; all three are whole numbers.
 * - Content schema 8 (ADR 0069): the pre-bolus wait notice of Legacy's bot meal card. The wait itself is Legacy
 *   `InsulinSettings.pre_bolus_min`; the glucose below which no wait is advised and the maximum age of the reading are
 *   literals of the bot (`bg_val < 90`, `bg_age > 20`). Owner decision of 2026-12-05: all three are declared by the
 *   user; Legacy's 15, 90 and 20 are never used. Both times are whole minutes, as the Legacy `int`; the glucose is in the
 *   version's own unit.
 * - Content schema 9 (ADR 0072): the Autosens settings of Legacy `AutosensConfig` (`enabled`, `min_ratio`,
 *   `max_ratio`), `UserSettings.tdd_u` and the absorption time Autosens models meals with (`MealDuration.lunch`). The
 *   switch is `0` or `1`, a declaration like [DUAL_DEFAULT]; the absorption is whole minutes, as the Legacy `int`.
 *   Nothing is defaulted here (Legacy: off, 0.7, 1.2, none, 180); the coherence of the group is [AutosensSettings].
 * - Content schema 10 (ADR 0089): the grams of fat and of protein from which Bolo preselects the dual bolus, the
 *   amounts of the web of Legacy (`BolusPage.jsx`, `hasMacroTrigger`), declared by the user. Nothing is defaulted
 *   here (Legacy: 15 g and 20 g, literals of the web); the readers and the coherence are [DualAutoSettings].
 * - Content schema 11 (ADR 0090): the rounding by the sensor arrow of Legacy `TechneRoundingConfig` (`enabled`,
 *   `max_step_change`). The switch is `0` or `1`, a declaration like [AUTOSENS_ENABLED]; the maximum change is in U.
 *   Nothing is defaulted here (Legacy: off, 0.5 U); the readers and the coherence are [TrendRoundingSettings].
 * - Content schema 12 (ADR 0095): the switch «Curva de absorción según la comida», Legacy `COB_MODEL=carbcurves`
 *   (an environment variable there, never set in production). `0` or `1`, a declaration like [AUTOSENS_ENABLED];
 *   nothing is defaulted here; the reader and the coherence are [CarbCurveSettings].
 * - Content schema 13 (ADR 0096): the switch «Sugerir ajuste de la basal». `0` or `1`, a declaration like
 *   [AUTOSENS_ENABLED]; nothing is defaulted here; the reader and the coherence are [BasalAdjustmentSettings].
 */
enum class ProfileLimit(
    val code: String,
    private val fixedUnitLabel: String?,
    val group: ProfileFieldGroup,
    val wholeNumber: Boolean,
    val glucoseDependent: Boolean = false,
) {
    ROUND_STEP("round_step", "U", ProfileFieldGroup.CALCULATION_LIMITS, false),
    MAX_BOLUS("max_bolus", "U", ProfileFieldGroup.CALCULATION_LIMITS, false),
    MAX_CORRECTION("max_correction", "U", ProfileFieldGroup.CALCULATION_LIMITS, false),
    INSULIN_DIA("insulin_dia", "h", ProfileFieldGroup.INSULIN_ACTION, false),
    INSULIN_PEAK("insulin_peak", "min", ProfileFieldGroup.INSULIN_ACTION, true),
    FIBER_FACTOR("fiber_factor", "×", ProfileFieldGroup.NUTRITION_RULES, false),
    FIBER_THRESHOLD("fiber_threshold", "g", ProfileFieldGroup.NUTRITION_RULES, false),
    WARSAW_FACTOR_SIMPLE("warsaw_factor_simple", "×", ProfileFieldGroup.NUTRITION_RULES, false),
    WARSAW_FACTOR_DUAL("warsaw_factor_dual", "×", ProfileFieldGroup.NUTRITION_RULES, false),
    WARSAW_TRIGGER("warsaw_trigger", "kcal", ProfileFieldGroup.NUTRITION_RULES, true),
    MAX_IOB("max_iob", "U", ProfileFieldGroup.STACKING_SAFETY, false),
    MIN_BOLUS_INTERVAL("min_bolus_interval", "min", ProfileFieldGroup.STACKING_SAFETY, true),
    DUAL_DEFAULT("dual_default", "0/1", ProfileFieldGroup.DUAL_DELIVERY, true),
    DUAL_PERCENT_NOW("dual_percent_now", "%", ProfileFieldGroup.DUAL_DELIVERY, true),
    DUAL_SECOND_DOSE_AFTER("dual_second_dose_after", "min", ProfileFieldGroup.DUAL_DELIVERY, true),
    PRE_BOLUS_WAIT("pre_bolus_wait", "min", ProfileFieldGroup.PRE_BOLUS_WAIT, true),
    PRE_BOLUS_LOW_GLUCOSE("pre_bolus_low_glucose", null, ProfileFieldGroup.PRE_BOLUS_WAIT, false, glucoseDependent = true),
    PRE_BOLUS_MAX_READING_AGE("pre_bolus_max_reading_age", "min", ProfileFieldGroup.PRE_BOLUS_WAIT, true),
    AUTOSENS_ENABLED("autosens_enabled", "0/1", ProfileFieldGroup.AUTOSENS, true),
    AUTOSENS_MIN_RATIO("autosens_min_ratio", "×", ProfileFieldGroup.AUTOSENS, false),
    AUTOSENS_MAX_RATIO("autosens_max_ratio", "×", ProfileFieldGroup.AUTOSENS, false),
    TDD_TYPICAL("tdd_typical", "U", ProfileFieldGroup.AUTOSENS, false),
    CARB_ABSORPTION("carb_absorption", "min", ProfileFieldGroup.AUTOSENS, true),
    DUAL_AUTO_FAT("dual_auto_fat", "g", ProfileFieldGroup.DUAL_AUTO, false),
    DUAL_AUTO_PROTEIN("dual_auto_protein", "g", ProfileFieldGroup.DUAL_AUTO, false),
    TREND_ROUNDING_ENABLED("trend_rounding_enabled", "0/1", ProfileFieldGroup.TREND_ROUNDING, true),
    TREND_ROUNDING_MAX_CHANGE("trend_rounding_max_change", "U", ProfileFieldGroup.TREND_ROUNDING, false),
    CARB_CURVE_ENABLED("carb_curve_enabled", "0/1", ProfileFieldGroup.CARB_CURVE, true),
    BASAL_ADJUSTMENT_ENABLED("basal_adjustment_enabled", "0/1", ProfileFieldGroup.BASAL_ADJUSTMENT, true),
    PRE_BOLUS_WAIT_NOVORAPID("pre_bolus_wait_novorapid", "min", ProfileFieldGroup.PRE_BOLUS_NOVORAPID, true),
    INSULIN_PEAK_NOVORAPID("insulin_peak_novorapid", "min", ProfileFieldGroup.INSULIN_PEAK_NOVORAPID, true),
    ;

    /** Unit label; a [glucoseDependent] field takes the version's own unit and has none while it is not declared. */
    fun unitLabel(unit: Setting<GlucoseUnit>): String? =
        if (glucoseDependent) (unit as? Setting.Declared)?.value?.code else fixedUnitLabel

    /** Representation check only: a [wholeNumber] field rejects a fractional value. */
    fun accepts(value: ProfileValue): Boolean =
        !wholeNumber || value !is ProfileValue.Entered || '.' !in value.decimal.text

    companion object {
        fun fromCode(code: String): ProfileLimit? = entries.firstOrNull { it.code == code }

        fun of(group: ProfileFieldGroup): List<ProfileLimit> = entries.filter { it.group == group }
    }
}

/**
 * Insulin action curve of content schema 3 (ADR 0027), with the names Legacy `IOBConfig.curve` accepts. [usesPeak]
 * mirrors the engine: the tabulated curves and the linear one ignore the peak. Choosing a curve is a user
 * declaration, never a default.
 */
enum class InsulinCurveCode(val code: String, val usesPeak: Boolean) {
    WALSH("walsh", true),
    BILINEAR("bilinear", true),
    FIASP("fiasp", false),
    NOVORAPID("novorapid", false),
    LINEAR("linear", false),
    ;

    companion object {
        fun fromCode(code: String): InsulinCurveCode? = entries.firstOrNull { it.code == code }
    }
}

/**
 * Warsaw strategy of content schema 7 (ADR 0048), with the names of Legacy `BolusRequestV2.strategy`: `auto` lets the
 * Warsaw trigger select the dual factor, `normal` never does. In Legacy it is a field of each request whose default is
 * `auto`; here it is a declaration of the user in Ajustes, never a default. Earlier schemas do not have it.
 */
enum class WarsawStrategyCode(val code: String) {
    AUTO("auto"),
    NORMAL("normal"),
    ;

    companion object {
        fun fromCode(code: String): WarsawStrategyCode? = entries.firstOrNull { it.code == code }
    }
}

/**
 * Content schema catalogs. A new parameter or field is a new content schema, never a change to an earlier one:
 * schema 1 has no limits, schemas 1 and 2 have no insulin action, schemas 1 to 3 have no nutrition rules and schemas
 * 1 to 4 have no IOB ceiling or bolus interval, schemas 1 to 5 have no dual delivery settings and schemas 1 to 6
 * have no Warsaw strategy, so those versions keep them unknown forever and are never filled in. Schema 7 (ADR 0048)
 * adds no limit: only the Warsaw strategy. Schema 8 (ADR 0069) adds the three pre-bolus wait settings; schemas 1 to 7
 * keep them unknown. Schema 9 (ADR 0072) adds the five Autosens settings; schemas 1 to 8 keep them unknown. Schema 10
 * (ADR 0089) adds the two amounts of the automatic dual bolus; schemas 1 to 9 keep them unknown. Schema 11 (ADR 0090)
 * adds the switch and the maximum change of the rounding by the sensor arrow; schemas 1 to 10 keep them unknown.
 * Schema 12 (ADR 0095) adds the switch of the carb curve; schemas 1 to 11 keep it unknown. Schema 13 (ADR 0096) adds
 * the switch of the basal adjustment suggestion; schemas 1 to 12 keep it unknown. Schema 14 (ADR 0129) adds the wait with
 * NovoRapid, next to the one of schema 8, which is the wait with Fiasp; schemas 1 to 13 keep it unknown.
 * Schema 15 (ADR 0130) adds the peak of the doses of NovoRapid; schemas 1 to 14 keep it unknown.
 */
object ProfileCatalog {
    const val CURRENT_SCHEMA = 15
    const val MINUTES_PER_DAY = 1440
    private val schema1 = listOf(ProfileParameter.CARB_RATIO, ProfileParameter.INSULIN_SENSITIVITY,
        ProfileParameter.GLUCOSE_TARGET)
    private val limits2 = listOf(ProfileLimit.ROUND_STEP, ProfileLimit.MAX_BOLUS, ProfileLimit.MAX_CORRECTION)
    private val limits3 = limits2 + listOf(ProfileLimit.INSULIN_DIA, ProfileLimit.INSULIN_PEAK)
    private val limits4 = limits3 + ProfileLimit.of(ProfileFieldGroup.NUTRITION_RULES)
    private val limits5 = limits4 + ProfileLimit.of(ProfileFieldGroup.STACKING_SAFETY)
    private val limits6 = limits5 + ProfileLimit.of(ProfileFieldGroup.DUAL_DELIVERY)
    private val limits8 = limits6 + ProfileLimit.of(ProfileFieldGroup.PRE_BOLUS_WAIT)
    private val limits9 = limits8 + ProfileLimit.of(ProfileFieldGroup.AUTOSENS)
    private val limits10 = limits9 + ProfileLimit.of(ProfileFieldGroup.DUAL_AUTO)
    private val limits11 = limits10 + ProfileLimit.of(ProfileFieldGroup.TREND_ROUNDING)
    private val limits12 = limits11 + ProfileLimit.of(ProfileFieldGroup.CARB_CURVE)
    private val limits13 = limits12 + ProfileLimit.of(ProfileFieldGroup.BASAL_ADJUSTMENT)
    private val limits14 = limits13 + ProfileLimit.of(ProfileFieldGroup.PRE_BOLUS_NOVORAPID)
    private val limits15 = limits14 + ProfileLimit.of(ProfileFieldGroup.INSULIN_PEAK_NOVORAPID)

    fun parameters(schemaVersion: Int): List<ProfileParameter>? = if (schemaVersion in 1..CURRENT_SCHEMA) schema1 else null

    fun limits(schemaVersion: Int): List<ProfileLimit>? = when (schemaVersion) {
        1 -> emptyList()
        2 -> limits2
        3 -> limits3
        4 -> limits4
        5 -> limits5
        6, 7 -> limits6
        8 -> limits8
        9 -> limits9
        10 -> limits10
        11 -> limits11
        12 -> limits12
        13 -> limits13
        14 -> limits14
        15 -> limits15
        else -> null
    }

    /** Whether [schemaVersion] declares the insulin curve (ADR 0027). */
    fun hasInsulinCurve(schemaVersion: Int): Boolean = schemaVersion >= 3

    /** Whether [schemaVersion] declares the Warsaw strategy (ADR 0048). */
    fun hasWarsawStrategy(schemaVersion: Int): Boolean = schemaVersion >= 7

    /** Smallest known schema, at least [from], that holds [limit]; null when none does. */
    fun firstSchemaWith(limit: ProfileLimit, from: Int): Int? =
        (from..CURRENT_SCHEMA).firstOrNull { limit in limits(it).orEmpty() }

    /** Every limit of [schemaVersion] explicitly not configured; empty for a schema without limits. */
    fun unconfiguredLimits(schemaVersion: Int): Map<ProfileLimit, ProfileValue> =
        limits(schemaVersion).orEmpty().associateWith { ProfileValue.NotConfigured }
}

sealed interface ProfileValue {
    data object NotConfigured : ProfileValue
    data class Entered(val decimal: CanonicalDecimal) : ProfileValue
}

/** Local wall-clock interval [startMinute, endMinute) in the version's time zone. Never crosses midnight. */
data class TimeSegment(val startMinute: Int, val endMinute: Int, val value: ProfileValue) {
    init {
        require(startMinute in 0 until ProfileCatalog.MINUTES_PER_DAY) { "profile.segment.start" }
        require(endMinute in 1..ProfileCatalog.MINUTES_PER_DAY && endMinute > startMinute) { "profile.segment.end" }
    }
    val coversWholeDay: Boolean get() = startMinute == 0 && endMinute == ProfileCatalog.MINUTES_PER_DAY
}

data class ParameterSchedule(val parameter: ProfileParameter, val segments: List<TimeSegment>) {
    val singleAllDay: TimeSegment? get() = segments.singleOrNull()?.takeIf { it.coversWholeDay }
    val hasEnteredValue: Boolean get() = segments.any { it.value is ProfileValue.Entered }

    companion object {
        fun allDay(parameter: ProfileParameter, value: ProfileValue = ProfileValue.NotConfigured) =
            ParameterSchedule(parameter, listOf(TimeSegment(0, ProfileCatalog.MINUTES_PER_DAY, value)))
    }
}

/**
 * Content of one profile version. Construction enforces the structural invariants of ADR 0012:
 * catalog complete and ordered, full-day contiguous segments, and no unit-dependent value without a unit.
 * [limits] holds exactly the profile-wide fields of the schema (none in schema 1); the default marks them not
 * configured. [insulinCurve] is null when the schema has no curve (schemas 1 and 2), which means unknown, and so is
 * [warsawStrategy] before schema 7 (ADR 0048).
 * No clinical range is checked.
 */
data class ProfileContent(
    val schemaVersion: Int,
    val glucoseUnit: Setting<GlucoseUnit>,
    val timeZone: Setting<ProfileTimeZone>,
    val schedules: List<ParameterSchedule>,
    val limits: Map<ProfileLimit, ProfileValue> = ProfileCatalog.unconfiguredLimits(schemaVersion),
    val insulinCurve: Setting<InsulinCurveCode>? =
        if (ProfileCatalog.hasInsulinCurve(schemaVersion)) Setting.NotConfigured else null,
    val warsawStrategy: Setting<WarsawStrategyCode>? =
        if (ProfileCatalog.hasWarsawStrategy(schemaVersion)) Setting.NotConfigured else null,
) {
    init {
        val problem = problem(schemaVersion, glucoseUnit, schedules)
        require(problem == null) { problem?.code ?: "" }
        require(limits.keys == ProfileCatalog.limits(schemaVersion).orEmpty().toSet()) {
            ProfileFailure.INVALID_PARAMETERS.code
        }
        require((insulinCurve != null) == ProfileCatalog.hasInsulinCurve(schemaVersion)) {
            ProfileFailure.INVALID_PARAMETERS.code
        }
        require((warsawStrategy != null) == ProfileCatalog.hasWarsawStrategy(schemaVersion)) {
            ProfileFailure.INVALID_PARAMETERS.code
        }
        require(limits.all { (limit, value) -> limit.accepts(value) }) { ProfileFailure.NOT_WHOLE_NUMBER.code }
        require(glucoseUnit is Setting.Declared ||
            limits.none { (limit, value) -> limit.glucoseDependent && value is ProfileValue.Entered }) {
            ProfileFailure.UNIT_REQUIRED.code
        }
    }

    fun schedule(parameter: ProfileParameter): ParameterSchedule = schedules.first { it.parameter == parameter }

    /** The stored value of [limit]; null when this version's schema has no such field, so it is unknown. */
    fun limit(limit: ProfileLimit): ProfileValue? = limits[limit]

    /**
     * Sets one profile-wide field. When this schema has no such field, entering a value moves the content to the
     * smallest schema that has it: its own values are kept and every new field starts not configured, nothing is
     * copied from elsewhere. Clearing a field the schema does not have changes nothing.
     */
    fun withLimit(limit: ProfileLimit, value: ProfileValue): ProfileContent = when {
        limit in limits -> copy(limits = limits + (limit to value))
        value is ProfileValue.NotConfigured -> this
        else -> upgradedTo(requireNotNull(ProfileCatalog.firstSchemaWith(limit, schemaVersion + 1)))
            .withLimit(limit, value)
    }

    /** Declares the insulin curve (ADR 0027). A schema without a curve moves to the first schema that has one. */
    fun withInsulinCurve(curve: Setting<InsulinCurveCode>): ProfileContent = when {
        insulinCurve != null -> copy(insulinCurve = curve)
        curve is Setting.NotConfigured -> this
        else -> upgradedTo((schemaVersion + 1..ProfileCatalog.CURRENT_SCHEMA).first { ProfileCatalog.hasInsulinCurve(it) })
            .withInsulinCurve(curve)
    }

    /**
     * Declares the Warsaw strategy (ADR 0048). A schema without it moves to the first schema that has one, with every
     * new field not configured; nothing is copied from Legacy or elsewhere.
     */
    fun withWarsawStrategy(strategy: Setting<WarsawStrategyCode>): ProfileContent = when {
        warsawStrategy != null -> copy(warsawStrategy = strategy)
        strategy is Setting.NotConfigured -> this
        else -> upgradedTo((schemaVersion + 1..ProfileCatalog.CURRENT_SCHEMA).first { ProfileCatalog.hasWarsawStrategy(it) })
            .withWarsawStrategy(strategy)
    }

    private fun upgradedTo(schema: Int): ProfileContent = ProfileContent(schema, glucoseUnit, timeZone, schedules,
        ProfileCatalog.unconfiguredLimits(schema) + limits,
        insulinCurve ?: if (ProfileCatalog.hasInsulinCurve(schema)) Setting.NotConfigured else null,
        warsawStrategy ?: if (ProfileCatalog.hasWarsawStrategy(schema)) Setting.NotConfigured else null)

    /**
     * The same content in the smallest schema, at least [minimum], that keeps every configured value; this content
     * when no smaller schema does. Lets an editor drop a schema it only entered to type a value that was then cleared.
     */
    fun compactedTo(minimum: Int): ProfileContent {
        for (schema in minimum until schemaVersion) {
            val catalog = ProfileCatalog.limits(schema) ?: continue
            val dropsValue = limits.any { (limit, value) -> limit !in catalog && value is ProfileValue.Entered }
            val dropsCurve = !ProfileCatalog.hasInsulinCurve(schema) && insulinCurve is Setting.Declared
            val dropsStrategy = !ProfileCatalog.hasWarsawStrategy(schema) && warsawStrategy is Setting.Declared
            if (!dropsValue && !dropsCurve && !dropsStrategy) {
                return ProfileContent(schema, glucoseUnit, timeZone, schedules, limits.filterKeys { it in catalog },
                    if (ProfileCatalog.hasInsulinCurve(schema)) insulinCurve else null,
                    if (ProfileCatalog.hasWarsawStrategy(schema)) warsawStrategy else null)
            }
        }
        return this
    }

    val hasGlucoseDependentValues: Boolean
        get() = schedules.any { it.parameter.glucoseDependent && it.hasEnteredValue } ||
            limits.any { (limit, value) -> limit.glucoseDependent && value is ProfileValue.Entered }

    /**
     * Declares a unit. When it differs from the current one, every segment of every glucose-dependent schedule becomes
     * not configured while its boundaries stay exactly as they are (ADR 0013, section 6), and so does every
     * glucose-dependent limit (ADR 0069). Values typed under one unit are never kept under another, nothing is converted
     * and no segment is merged, even when all end up equal.
     */
    fun withGlucoseUnit(unit: Setting<GlucoseUnit>): ProfileContent =
        if (unit == glucoseUnit) this
        else copy(glucoseUnit = unit, schedules = schedules.map { schedule ->
            if (!schedule.parameter.glucoseDependent) schedule
            else schedule.copy(segments = schedule.segments.map { it.copy(value = ProfileValue.NotConfigured) })
        }, limits = limits.mapValues { (limit, value) -> if (limit.glucoseDependent) ProfileValue.NotConfigured else value })

    fun withTimeZone(zone: Setting<ProfileTimeZone>): ProfileContent = copy(timeZone = zone)

    companion object {
        /** A new profile: every value and declaration not configured, one full-day segment per parameter. */
        fun empty(): ProfileContent = ProfileContent(ProfileCatalog.CURRENT_SCHEMA, Setting.NotConfigured,
            Setting.NotConfigured, ProfileCatalog.parameters(ProfileCatalog.CURRENT_SCHEMA)!!.map {
                ParameterSchedule.allDay(it)
            })

        fun problem(schemaVersion: Int, unit: Setting<GlucoseUnit>, schedules: List<ParameterSchedule>): ProfileFailure? {
            val catalog = ProfileCatalog.parameters(schemaVersion) ?: return ProfileFailure.INVALID_PARAMETERS
            if (schedules.map { it.parameter } != catalog) return ProfileFailure.INVALID_PARAMETERS
            for (schedule in schedules) {
                val segments = schedule.segments
                if (segments.isEmpty() || segments.first().startMinute != 0 ||
                    segments.last().endMinute != ProfileCatalog.MINUTES_PER_DAY ||
                    segments.zipWithNext().any { (a, b) -> a.endMinute != b.startMinute }) {
                    return ProfileFailure.INVALID_SEGMENTS
                }
            }
            if (unit !is Setting.Declared && schedules.any { it.parameter.glucoseDependent && it.hasEnteredValue }) {
                return ProfileFailure.UNIT_REQUIRED
            }
            return null
        }
    }
}

sealed interface ProfileEdit {
    data class Changed(val content: ProfileContent) : ProfileEdit
    data class Rejected(val reason: ProfileFailure) : ProfileEdit
}
