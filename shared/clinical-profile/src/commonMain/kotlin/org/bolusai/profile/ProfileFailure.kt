package org.bolusai.profile

/** Stable codes. Storage failures are never presented as a missing profile. */
enum class ProfileFailure(val code: String) {
    READ_FAILED("profile.storage.read_failed"),
    SAVE_FAILED("profile.storage.save_failed"),
    CONFLICT("profile.storage.revision_conflict"),
    INVALID_RECORD("profile.storage.invalid_record"),
    UNSUPPORTED_SCHEMA("profile.storage.unsupported_schema"),
    CORRUPT_STORAGE("profile.storage.corrupt"),
    UNCHANGED("profile.edit.unchanged"),
    INVALID_SEGMENTS("profile.edit.invalid_segments"),
    INVALID_PARAMETERS("profile.edit.invalid_parameters"),
    INVALID_VALUE("profile.edit.invalid_value"),
    AMBIGUOUS_DECIMAL("profile.edit.ambiguous_decimal"),
    VALUE_NOT_REPRESENTABLE("profile.edit.value_not_representable"),
    INVALID_TIME_ZONE("profile.edit.invalid_time_zone"),
    UNIT_REQUIRED("profile.edit.unit_required"),
    UNIT_CHANGE_WITH_VALUES("profile.edit.unit_change_with_values"),
    INVALID_ORIGIN("profile.edit.invalid_origin"),
    ORIGIN_NOT_ENABLED("profile.origin.not_enabled"),
    /** A manual version may not use an older content schema than the version it started from (ADR 0025). */
    SCHEMA_DOWNGRADE("profile.edit.schema_downgrade"),
    /** A whole-number field (the insulin peak, in minutes) received a fractional value (ADR 0027). */
    NOT_WHOLE_NUMBER("profile.edit.not_whole_number"),
    /** Autosens (ADR 0072): the switch is only `0` or `1`. */
    AUTOSENS_SWITCH_INVALID("profile.edit.autosens_switch_invalid"),
    /** Autosens on (ADR 0072): the minimum and maximum ratio and the carbohydrate absorption must be entered. */
    AUTOSENS_REQUIRED("profile.edit.autosens_required"),
    /** Autosens on (ADR 0072): a ratio, the absorption or an entered daily dose of `0` (Legacy `<= 0` is invalid). */
    AUTOSENS_NOT_POSITIVE("profile.edit.autosens_not_positive"),
    /** Autosens on (ADR 0072): the minimum ratio above the maximum (Legacy `min_ratio > max_ratio` is invalid). */
    AUTOSENS_MIN_ABOVE_MAX("profile.edit.autosens_min_above_max"),
    /**
     * Autosens on (ADR 0084): the bounds leave out the neutral ratio 1, the minimum above 1 or the maximum below 1.
     * Not a Legacy rule; refused when saving, and the engine refuses such bounds read from an older version.
     */
    AUTOSENS_BOUNDS_EXCLUDE_ONE("profile.edit.autosens_bounds_exclude_one"),
    /** Automatic dual bolus (ADR 0089): an amount of fat or protein of `0`; empty is the rule off, `0` means nothing. */
    DUAL_AUTO_NOT_POSITIVE("profile.edit.dual_auto_not_positive"),
    /** Rounding by the sensor arrow (ADR 0090): the switch is only `0` or `1`. */
    TREND_ROUNDING_SWITCH_INVALID("profile.edit.trend_rounding_switch_invalid"),
    /** Rounding by the sensor arrow on (ADR 0090): the maximum change must be entered. */
    TREND_ROUNDING_REQUIRED("profile.edit.trend_rounding_required"),
    /** Rounding by the sensor arrow on (ADR 0090): a maximum change of `0` would never let the arrow round. */
    TREND_ROUNDING_NOT_POSITIVE("profile.edit.trend_rounding_not_positive"),
    /** Carb curve of the COB (ADR 0095): the switch is only `0` or `1`. */
    CARB_CURVE_SWITCH_INVALID("profile.edit.carb_curve_switch_invalid"),
    /** Suggestion of a basal change (ADR 0096): the switch is only `0` or `1`. */
    BASAL_ADJUSTMENT_SWITCH_INVALID("profile.edit.basal_adjustment_switch_invalid"),
    /** Reserved (ADR 0012 P5, superseded by ADR 0013). Never produced again and never reused. */
    SEGMENTS_UI_UNAVAILABLE("profile.edit.segments_ui_unavailable"),
    SPLIT_OUT_OF_RANGE("profile.edit.split_out_of_range"),
    BOUNDARY_OUT_OF_RANGE("profile.edit.boundary_out_of_range"),
    MERGE_VALUES_DIFFER("profile.edit.merge_values_differ"),
    STALE_SEGMENT("profile.edit.stale_segment"),
    INVALID_TIME("profile.edit.invalid_time"),
    SEGMENT_LIMIT_REACHED("profile.edit.segment_limit_reached"),
    SCHEDULE_LOCKED("profile.edit.schedule_locked"),
    /** Operation errors of data confirmation (ADR 0014, section 7.1). Returned to the caller; never an input state. */
    CONFIRMATION_OPERATION_MISMATCH("profile.confirmation.operation_mismatch"),
    CONFIRMATION_STATE_CHANGED("profile.confirmation.state_changed"),
    CONFIRMATION_STALE_VERSION("profile.confirmation.stale_version"),
    CONFIRMATION_INCOMPLETE("profile.confirmation.incomplete"),
    CONFIRMATION_ALREADY_ACTIVE("profile.confirmation.already_active"),
    CONFIRMATION_NOT_ACTIVE("profile.confirmation.not_active"),
    /** The maximum bolus is not a whole number of rounding steps (ADR 0085, owner decision of 2026-12-06). */
    MAX_BOLUS_NOT_ON_STEP("profile.edit.max_bolus_not_on_step"),
}
