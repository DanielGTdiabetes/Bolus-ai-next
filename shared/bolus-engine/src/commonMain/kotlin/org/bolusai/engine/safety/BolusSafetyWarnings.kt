package org.bolusai.engine.safety

import org.bolusai.engine.EngineIdentity
import org.bolusai.engine.alerts.AlertReading
import org.bolusai.engine.alerts.CandidateGlucoseAlertRules
import org.bolusai.engine.alerts.CandidateGlucoseAlerts
import org.bolusai.engine.candidate.CandidateRequest
import org.bolusai.engine.candidate.CandidateResult
import org.bolusai.engine.candidate.GlucoseUnitCode
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Warnings

/**
 * Safety warnings shown next to Bolo's result (ADR 0087). Owner decisions of 2026-12-06, numbered as in that ADR; every
 * number below is one of them, with its published source, and none is Next's own. They are warnings only: none enters
 * a dose, a fingerprint or an audit record of the bolus. [VALIDATION] stays pending.
 */
public object BolusSafetyRules {
    public const val ID: String = "bolus-safety-warnings-v1"
    public const val VALIDATION: String = "pending"
    public const val DECISION: String = "owner-2026-12-06"

    /**
     * Decision 4: glucose falling "one arrow or more", 2 mg/dL per minute or faster. Source: the single down arrow of the
     * Dexcom G7 user guide (falling 2–3 mg/dL per minute, 60–90 mg/dL in 30 minutes). Warning only: the dose is unchanged.
     */
    public const val RAPID_FALL_AT_OR_ABOVE_MGDL_PER_MIN: Double = 2.0

    /** Level 1 hypoglycaemia, below 70 mg/dL. Source: ADA Standards of Care 2026, §6, table 6.4; SEEN 2020. */
    public const val HYPO_LEVEL_1_BELOW_MGDL: Int = 70

    /** Level 2 hypoglycaemia, below 54 mg/dL. Same sources as [HYPO_LEVEL_1_BELOW_MGDL]. */
    public const val HYPO_LEVEL_2_BELOW_MGDL: Int = 54

    /** Decision 6, the rule of 15: 15 g of fast carbohydrate, then measure again 15 minutes later (ADA 2026 §6; SEEN 2020). */
    public const val HYPO_TREATMENT_CARBS_GRAMS: Int = 15
    public const val HYPO_RECHECK_MINUTES: Int = 15
}

/** Stable codes of the warnings. A cause of an unavailable source passes through unchanged. */
public object BolusSafetyCodes {
    public const val RAPID_FALL_CLEAR: String = "bolus_safety.rapid_fall.clear"
    public const val RAPID_FALL_WARNING: String = "bolus_safety.rapid_fall.warning"
    /** No stored reading at all. */
    public const val NO_READINGS: String = "bolus_safety.rapid_fall.no_readings"
    /** The latest reading is older than the validity the platform declares for a current reading. */
    public const val LATEST_EXPIRED: String = "bolus_safety.rapid_fall.latest_expired"
    /** A reading is measured after the instant of the check. */
    public const val FUTURE_READING: String = "bolus_safety.rapid_fall.future_reading"
    /** Two readings share their measurement instant: which one is real is not known. */
    public const val DUPLICATE_READING: String = "bolus_safety.rapid_fall.duplicate_reading"
    /** Earlier readings exist, but none in the slope window before the latest one: a gap, never filled. */
    public const val GAP: String = "bolus_safety.rapid_fall.gap"
    /** Too few readings in the slope window, or too close together, for a slope. */
    public const val TOO_FEW_READINGS: String = "bolus_safety.rapid_fall.too_few_readings"

    public const val HYPO_GUIDE_LEVEL_1: String = "bolus_safety.hypo_guide.level_1"
    public const val HYPO_GUIDE_LEVEL_2: String = "bolus_safety.hypo_guide.level_2"
}

/**
 * The rapid fall check: calculated without a warning, calculated with a warning, or not calculable with its cause. Never
 * a silent "no warning" when the readings do not allow the slope.
 */
public sealed interface RapidFallCheck {
    public val code: String

    /** [slopeMgDlPerMinute] is the slope of the alerts; [latestAtEpochMs] the reading it ends at. */
    public data class Clear(public val slopeMgDlPerMinute: Double, public val latestAtEpochMs: Long) : RapidFallCheck {
        override val code: String get() = BolusSafetyCodes.RAPID_FALL_CLEAR
    }

    public data class Falling(public val slopeMgDlPerMinute: Double, public val latestAtEpochMs: Long) : RapidFallCheck {
        override val code: String get() = BolusSafetyCodes.RAPID_FALL_WARNING
    }

    public data class NotCalculable(public val cause: String) : RapidFallCheck {
        init { require(cause.isNotBlank() && '\n' !in cause) { "engine.safety.invalid_cause" } }
        override val code: String get() = cause
    }
}

/** Decision 6: what the result says when Bolo stops for low glucose. Text only, chosen by the platform. */
public enum class HypoGuide(public val code: String) {
    /** Below 70 mg/dL: the rule of 15. */
    LEVEL_1(BolusSafetyCodes.HYPO_GUIDE_LEVEL_1),

    /** Below 54 mg/dL: the rule of 15, and help or glucagon if swallowing is not possible. */
    LEVEL_2(BolusSafetyCodes.HYPO_GUIDE_LEVEL_2),
}

/**
 * What the warnings read. [readings] are the stored readings of the sensor in mg/dL, never converted, or why they cannot
 * be read; [currentMaxAgeMs] is the validity of a current reading the platform applies to the glucose of Bolo (for
 * Dexcom, the owner decision of 2026-11-28): the engine declares none of its own. [nowEpochMs] is injected.
 */
public data class BolusSafetyRequest(
    public val nowEpochMs: Long,
    public val readings: Input<List<AlertReading>>,
    public val currentMaxAgeMs: Long,
) {
    init { require(currentMaxAgeMs > 0) { "engine.safety.max_age_not_positive" } }
}

/**
 * The warnings of one instant. [hypoGuide] is null when the result did not stop for low glucose. The forecast low after
 * the proposed dose (decision 5) is not here: no forecast of the engine can project a dose (ADR 0087, «Parado»).
 */
public data class BolusSafetyWarnings(
    public val engineVersion: String,
    public val ruleSetId: String,
    public val calculationAtEpochMs: Long,
    public val rapidFall: RapidFallCheck,
    public val hypoGuide: HypoGuide?,
) {
    /** Warnings only: they never become an input of a dose. */
    public val usableForTreatment: Boolean get() = false
}

/** Single implementation of the warnings. Pure and deterministic; it reads the result and never changes it. */
public object BolusSafety {
    public fun evaluate(request: BolusSafetyRequest, bolusRequest: CandidateRequest?, result: CandidateResult?): BolusSafetyWarnings =
        BolusSafetyWarnings(EngineIdentity.VERSION, BolusSafetyRules.ID, request.nowEpochMs, rapidFall(request),
            if (bolusRequest != null && result != null) hypoGuide(bolusRequest, result) else null)

    /**
     * Decision 4 with the slope of the alerts ([CandidateGlucoseAlerts.slope]) over their window. Unlike the alerts,
     * readings that do not allow a slope never count as a slope of `0`: the check is then not calculable.
     */
    public fun rapidFall(request: BolusSafetyRequest): RapidFallCheck {
        val readings = when (val r = request.readings) {
            is Input.Unavailable -> return RapidFallCheck.NotCalculable(r.cause)
            is Input.Provided -> r.value
        }
        if (readings.isEmpty()) return RapidFallCheck.NotCalculable(BolusSafetyCodes.NO_READINGS)
        if (readings.any { it.measuredAtEpochMs > request.nowEpochMs }) {
            return RapidFallCheck.NotCalculable(BolusSafetyCodes.FUTURE_READING)
        }
        if (readings.map { it.measuredAtEpochMs }.toSet().size != readings.size) {
            return RapidFallCheck.NotCalculable(BolusSafetyCodes.DUPLICATE_READING)
        }
        val sorted = readings.sortedBy { it.measuredAtEpochMs }
        val latest = sorted.last()
        if (request.nowEpochMs - latest.measuredAtEpochMs > request.currentMaxAgeMs) {
            return RapidFallCheck.NotCalculable(BolusSafetyCodes.LATEST_EXPIRED)
        }
        val usable = CandidateGlucoseAlerts.slopeWindow(sorted)
        val slope = CandidateGlucoseAlerts.slope(usable) ?: return RapidFallCheck.NotCalculable(
            if (usable.size == 1 && sorted.size > 1) BolusSafetyCodes.GAP else BolusSafetyCodes.TOO_FEW_READINGS)
        return if (-slope >= BolusSafetyRules.RAPID_FALL_AT_OR_ABOVE_MGDL_PER_MIN) {
            RapidFallCheck.Falling(slope, latest.measuredAtEpochMs)
        } else {
            RapidFallCheck.Clear(slope, latest.measuredAtEpochMs)
        }
    }

    /**
     * Decision 6: the guide when the result stopped for low glucose, the existing stop of the bolus engine
     * ([Warnings.BELOW_HYPO_STOP]); level 2 below [BolusSafetyRules.HYPO_LEVEL_2_BELOW_MGDL] mg/dL of the glucose that
     * result used. Null when the result did not stop for low glucose.
     */
    public fun hypoGuide(bolusRequest: CandidateRequest, result: CandidateResult): HypoGuide? {
        if (Warnings.BELOW_HYPO_STOP !in result.warnings) return null
        val glucose = (bolusRequest.glucose as? Input.Provided)?.value
        val mgDl = glucose?.takeIf { it.unit == GlucoseUnitCode.MG_DL }?.value?.value
        return if (mgDl != null && mgDl < BolusSafetyRules.HYPO_LEVEL_2_BELOW_MGDL) HypoGuide.LEVEL_2 else HypoGuide.LEVEL_1
    }

    /** The span of the slope, for the folded details: the window of the alerts. */
    public const val SLOPE_WINDOW_MINUTES: Long = CandidateGlucoseAlertRules.SLOPE_SPAN_MS / 60_000L
}
