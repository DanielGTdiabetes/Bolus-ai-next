package org.bolusai.engine.autosens

import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.SegmentValue
import org.bolusai.engine.iob.InsulinAction
import org.bolusai.engine.iob.InsulinCurve
import org.bolusai.engine.iob.InsulinCurves

/** Causes shared by the rules of this package (ADR 0071). Inputs absent upstream keep the producer's own cause. */
public object AutosensCauses {
    /** `min_ratio` or `max_ratio` not finite, not positive, or the minimum above the maximum (Legacy `ValueError`). */
    public const val RATIO_BOUNDS_INVALID: String = "autosens.ratio_bounds.invalid"

    /**
     * ADR 0084: valid bounds that leave out the neutral ratio 1 (minimum above 1 or maximum below 1). Not a Legacy
     * rule: Legacy clamps into such bounds and reports a neutralised ratio of 1 outside them. Next leaves Autosens
     * without adjustment with this cause instead of applying a factor the user's bounds never allowed for «no change».
     */
    public const val RATIO_BOUNDS_EXCLUDE_NEUTRAL: String = "autosens.ratio_bounds.exclude_neutral"

    /**
     * The ratio that changes nothing: dividing the carb ratio and the ISF by 1 leaves them as they are. A definition,
     * not a clinical value (ADR 0084).
     */
    public const val NEUTRAL_RATIO: Double = 1.0
    public const val PROFILE_UNCONFIRMED: String = "profile.unconfirmed"
    public const val DIA_NOT_POSITIVE: String = "iob.action.dia_not_positive"
    public const val PEAK_NOT_POSITIVE: String = "iob.action.peak_not_positive"
    public const val PEAK_NOT_BEFORE_END: String = "iob.action.peak_not_before_end"
    public const val WALSH_PEAK_INCOMPATIBLE: String = "iob.action.walsh_peak_incompatible"
    public const val SENSITIVITY_SEGMENTS_INVALID: String = "autosens.sensitivity.segments_invalid"
    public const val SENSITIVITY_NOT_CONFIGURED: String = "autosens.sensitivity.not_configured"
    public const val SENSITIVITY_NOT_POSITIVE: String = "autosens.sensitivity.not_positive"
    public const val CARB_RATIO_SEGMENTS_INVALID: String = "autosens.carb_ratio.segments_invalid"
    public const val CARB_RATIO_NOT_CONFIGURED: String = "autosens.carb_ratio.not_configured"
    public const val CARB_RATIO_NOT_POSITIVE: String = "autosens.carb_ratio.not_positive"
    public const val ABSORPTION_NOT_POSITIVE: String = "autosens.absorption.not_positive"
    public const val TREATMENT_INVALID: String = "autosens.treatments.invalid_amount"
    public const val BOLUS_INVALID: String = "dynamic_isf.boluses.invalid_units"
    public const val REAL_BASAL_INVALID: String = "dynamic_isf.real_basal.invalid"
    public const val SCHEDULE_BASAL_INVALID: String = "dynamic_isf.schedule_basal.invalid"
    public const val TYPICAL_TDD_INVALID: String = "dynamic_isf.typical_tdd.invalid"
}

internal fun <T> Input<T>.orCause(causes: MutableList<String>): T? = when (this) {
    is Input.Unavailable -> { causes += cause; null }
    is Input.Provided -> value
}

/**
 * Both bounds or null. Legacy `combine_hybrid_autosens` rejects the same invalid values with `ValueError`
 * ([AutosensCauses.RATIO_BOUNDS_INVALID]). ADR 0084 adds one guard of Next on top: bounds must hold the neutral ratio,
 * `min ≤ 1 ≤ max`, or every Autosens rule is unavailable with [AutosensCauses.RATIO_BOUNDS_EXCLUDE_NEUTRAL]. Nothing
 * is clamped or corrected: the bounds are the user's and are only accepted or refused.
 */
internal fun ratioBounds(min: Input<Double>, max: Input<Double>, causes: MutableList<String>): Pair<Double, Double>? {
    val low = min.orCause(causes)
    val high = max.orCause(causes)
    if (low == null || high == null) return null
    if (!low.isFinite() || !high.isFinite() || low <= 0 || high <= 0 || low > high) {
        causes += AutosensCauses.RATIO_BOUNDS_INVALID
        return null
    }
    if (low > AutosensCauses.NEUTRAL_RATIO || high < AutosensCauses.NEUTRAL_RATIO) {
        causes += AutosensCauses.RATIO_BOUNDS_EXCLUDE_NEUTRAL
        return null
    }
    return low to high
}

/** The duration in minutes and the peak (0 when the curve reads none) of a confirmed, coherent action, or null. */
internal fun activityAction(action: Input<InsulinAction>, causes: MutableList<String>): Pair<Double, Double>? {
    val a = action.orCause(causes) ?: return null
    val before = causes.size
    if (!a.dataConfirmed) causes += AutosensCauses.PROFILE_UNCONFIRMED
    val duration = a.diaHours.value * 60
    if (duration <= 0.0) causes += AutosensCauses.DIA_NOT_POSITIVE
    // Legacy `get_activity` reads the peak for walsh, bilinear and, through its `else`, linear.
    val needsPeak = a.curve == InsulinCurve.WALSH || a.curve == InsulinCurve.BILINEAR || a.curve == InsulinCurve.LINEAR
    var peak = 0.0
    if (needsPeak) {
        when (val p = a.peakMinutes) {
            is Input.Unavailable -> causes += p.cause
            is Input.Provided -> {
                peak = p.value.toDouble()
                when {
                    p.value <= 0 -> causes += AutosensCauses.PEAK_NOT_POSITIVE
                    duration > 0.0 && peak >= duration -> causes += AutosensCauses.PEAK_NOT_BEFORE_END
                    a.curve == InsulinCurve.WALSH && duration > 0.0 &&
                        (InsulinCurves.walshTau(peak, duration) <= 0.0 || InsulinCurves.walshArea(peak, duration) == 0.0) ->
                        causes += AutosensCauses.WALSH_PEAK_INCOMPATIBLE
                }
            }
        }
    }
    return if (causes.size == before) duration to peak else null
}

/** Profile segments in order, contiguous and covering the whole local day. */
internal fun coversDay(segments: List<SegmentValue>): Boolean =
    segments.isNotEmpty() && segments.first().startMinute == 0 && segments.last().endMinute == MINUTES_PER_DAY &&
        segments.all { it.endMinute > it.startMinute } &&
        segments.zipWithNext().all { (a, b) -> a.endMinute == b.startMinute }

internal const val MINUTES_PER_DAY: Int = 1440
internal const val MS_PER_MINUTE: Long = 60_000L
internal const val MS_PER_HOUR: Long = 3_600_000L
internal const val MS_PER_DAY: Long = 86_400_000L

internal fun actionText(action: InsulinAction): String =
    "v${action.profileVersion}:${action.profileFingerprintSha256}:confirmed=${action.dataConfirmed}:${action.curve.code}:" +
        "${action.diaHours.text}:" + when (val p = action.peakMinutes) {
            is Input.Unavailable -> "~${p.cause}"
            is Input.Provided -> p.value.toString()
        }

internal fun <T> inputText(input: Input<T>, render: (T) -> String): String = when (input) {
    is Input.Unavailable -> "~${input.cause}"
    is Input.Provided -> render(input.value)
}
