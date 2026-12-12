package org.bolusai.engine.candidate

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.round

/**
 * The seven directions of a sensor trend arrow (ADR 0090), as Legacy names them after its normalisation
 * (`backend/app/models/enums.py::Trend`, `backend/app/api/integrations.py::DEXCOM_TO_NIGHTSCOUT_TREND`). A trend without
 * a direction (`NOT COMPUTABLE`, `RATE OUT OF RANGE`, `NONE`) or with a name outside the table is not one of these: it
 * is [Input.Unavailable] with its cause, never a direction.
 */
public enum class SensorTrend(public val code: String, public val legacyName: String) {
    DOUBLE_UP("double_up", "DoubleUp"),
    SINGLE_UP("single_up", "SingleUp"),
    FORTY_FIVE_UP("forty_five_up", "FortyFiveUp"),
    FLAT("flat", "Flat"),
    FORTY_FIVE_DOWN("forty_five_down", "FortyFiveDown"),
    SINGLE_DOWN("single_down", "SingleDown"),
    DOUBLE_DOWN("double_down", "DoubleDown"),
    ;

    /** Legacy `_smart_round`: `up_trends = [Trend.DOUBLE_UP, Trend.SINGLE_UP, Trend.FORTY_FIVE_UP]`. */
    public val rising: Boolean get() = this == DOUBLE_UP || this == SINGLE_UP || this == FORTY_FIVE_UP

    /** Legacy `_smart_round`: `down_trends = [Trend.DOUBLE_DOWN, Trend.SINGLE_DOWN, Trend.FORTY_FIVE_DOWN]`. */
    public val falling: Boolean get() = this == DOUBLE_DOWN || this == SINGLE_DOWN || this == FORTY_FIVE_DOWN
}

/**
 * Normalisation of the literal trend of a sensor reading at the boundary (ADR 0090). The only mapping of the project:
 * the pre-bolus notice (ADR 0069), the directed rounding and every screen read it from here. It is Legacy's
 * `_nightscout_direction` (`backend/app/api/integrations.py:626-659` at `e48c4ab`): strip, upper case, `-` and space to
 * `_`, then its table. Nothing is guessed: a literal outside the table is unrecognised.
 */
public object SensorTrends {
    /** The trend carries no direction: Legacy `NOT COMPUTABLE`, `RATE OUT OF RANGE` or `NONE`. */
    public const val NO_DIRECTION: String = "trend.no_direction"

    /** The literal is not one of the names Legacy's table knows. */
    public const val UNRECOGNIZED: String = "trend.unrecognized"

    private val TABLE: Map<String, SensorTrend> = mapOf(
        "DOUBLEUP" to SensorTrend.DOUBLE_UP, "DOUBLE_UP" to SensorTrend.DOUBLE_UP,
        "SINGLEUP" to SensorTrend.SINGLE_UP, "SINGLE_UP" to SensorTrend.SINGLE_UP,
        "FORTYFIVEUP" to SensorTrend.FORTY_FIVE_UP, "FORTY_FIVE_UP" to SensorTrend.FORTY_FIVE_UP,
        "SLIGHTUP" to SensorTrend.FORTY_FIVE_UP, "RISING_SLOWLY" to SensorTrend.FORTY_FIVE_UP,
        "RISING" to SensorTrend.SINGLE_UP, "RISING_QUICKLY" to SensorTrend.DOUBLE_UP,
        "FLAT" to SensorTrend.FLAT, "STEADY" to SensorTrend.FLAT,
        "FORTYFIVEDOWN" to SensorTrend.FORTY_FIVE_DOWN, "FORTY_FIVE_DOWN" to SensorTrend.FORTY_FIVE_DOWN,
        "SLIGHTDOWN" to SensorTrend.FORTY_FIVE_DOWN, "FALLING_SLOWLY" to SensorTrend.FORTY_FIVE_DOWN,
        "FALLING" to SensorTrend.SINGLE_DOWN, "FALLING_QUICKLY" to SensorTrend.DOUBLE_DOWN,
        "SINGLEDOWN" to SensorTrend.SINGLE_DOWN, "SINGLE_DOWN" to SensorTrend.SINGLE_DOWN,
        "DOUBLEDOWN" to SensorTrend.DOUBLE_DOWN, "DOUBLE_DOWN" to SensorTrend.DOUBLE_DOWN,
    )

    private val WITHOUT_DIRECTION: Set<String> =
        setOf("NOTCOMPUTABLE", "NOT_COMPUTABLE", "RATEOUTOFRANGE", "RATE_OUT_OF_RANGE", "NONE")

    public fun fromLiteral(literal: String): Input<SensorTrend> {
        val normalized = literal.trim().uppercase().replace('-', '_').replace(' ', '_')
        TABLE[normalized]?.let { return Input.Provided(it) }
        return Input.Unavailable(if (normalized in WITHOUT_DIRECTION) NO_DIRECTION else UNRECOGNIZED)
    }
}

/**
 * The directed rounding of this calculation (ADR 0090), Legacy «Redondeo Inteligente (Techne)»: `techne_enabled`,
 * `techne_max_step` and `bg_trend` of `_calculate_core`. [Off] is the switch off or not chosen: the calculation, its
 * facts, its fingerprint and its audit are exactly those of before. [On] carries the maximum change the profile declares
 * and the trend of the very reading the glucose came from; an absent trend is unavailable with its cause and the
 * rounding is then the ordinary one. [SettingsUnavailable] is a switch on whose settings cannot be read: ordinary
 * rounding with that cause, never a value filled in.
 */
public sealed interface TrendRounding {
    public data object Off : TrendRounding

    public data class On(public val maxChange: Quantity, public val trend: Input<SensorTrend>) : TrendRounding

    public data class SettingsUnavailable(public val cause: String) : TrendRounding {
        init { Input.Unavailable(cause) }
    }
}

/**
 * Provenance of the directed rounding (ADR 0090). Observed in Legacy, not approved: every result stays a test result.
 * `DanielGTdiabetes/bolus_ai` `main` `e48c4ab896751091f323379b17c6211aff793487`,
 * `backend/app/services/bolus_engine.py::_smart_round` (lines 74-136) and its call in `_calculate_core` (353-359).
 */
public object TrendRoundingRules {
    public const val ID: String = "legacy-techne-rounding-candidate-v1"
    public const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    public const val LEGACY_SOURCE: String = "backend/app/services/bolus_engine.py::_smart_round"
    public const val VALIDATION: String = "pending"

    /**
     * `bolus_engine.py:114`: `if bg is not None and bg < 100 and mode == "up"`: below this glucose (mg/dL) a rising
     * arrow never rounds up. A literal of Legacy, traced, not a value of Next.
     */
    public const val LEGACY_RISING_GUARD_BELOW_MG_DL: Double = 100.0

    /**
     * `bolus_engine.py:128`: `if abs(proposed - value) > max_change + 0.001`. The tolerance Legacy adds to the maximum
     * change, in U. Kept as Legacy has it: the unrounded value is a binary result of the calculation, not a canonical
     * quantity, so no exact decimal can replace it without changing results at the border.
     */
    public const val LEGACY_MAX_CHANGE_TOLERANCE_U: Double = 0.001
}

/** Stable codes of what the directed rounding decided. They never carry values. */
public object TrendRoundingCodes {
    /** A rising arrow rounded the upfront part up to the step. */
    public const val APPLIED_UP: String = "trend_rounding.applied_up"

    /** A falling arrow rounded the upfront part down to the step. */
    public const val APPLIED_DOWN: String = "trend_rounding.applied_down"

    /** The arrow pointed one way, and rounding that way gives the same multiple as the nearest one. */
    public const val SAME_AS_NEAREST: String = "trend_rounding.same_as_nearest"

    /** A flat arrow: ordinary rounding, as Legacy's `neutral` mode. */
    public const val FLAT: String = "trend_rounding.flat"

    /** Legacy safety: glucose below 100 mg/dL with a rising arrow keeps the ordinary rounding. */
    public const val RISING_BELOW_GUARD: String = "trend_rounding.rising_with_glucose_below_100"

    /** Legacy safety: the directed value would move more than the maximum change away from the unrounded one. */
    public const val CHANGE_ABOVE_MAX: String = "trend_rounding.change_above_max"

    /** Legacy: `not inp.alcohol_mode`. With the alcohol mode on the rounding is the ordinary one. */
    public const val ALCOHOL_MODE: String = "trend_rounding.alcohol_mode"

    /** ADR 0107: an addition to a meal already dosed keeps the ordinary rounding, whatever the arrow. */
    public const val MEAL_ADDITION: String = "trend_rounding.meal_addition"

    /** No arrow for this glucose (typed by hand, no reading, an expired or changed one, or one without direction). */
    public const val TREND_UNAVAILABLE: String = "trend_rounding.trend_unavailable"

    /** An arrow without a glucose in mg/dL to check against the 100 mg/dL guard: ordinary rounding. */
    public const val GLUCOSE_UNAVAILABLE: String = "trend_rounding.glucose_unavailable"

    /** The switch is on but its settings cannot be read: ordinary rounding. */
    public const val SETTINGS_UNAVAILABLE: String = "trend_rounding.settings_unavailable"

    /** Decisions where the arrow changed the upfront part. */
    public val APPLIED: Set<String> = setOf(APPLIED_UP, APPLIED_DOWN)
}

/**
 * What the directed rounding decided for one calculation (ADR 0090); null in the result while it is [TrendRounding.Off].
 * [decision] is one of [TrendRoundingCodes]. [cause] is the producer's cause of an absent trend, glucose or setting.
 * [nearestUnits] is the ordinary rounding of the upfront part, [proposedUnits] the directed one when it was computed and
 * [appliedUnits] the one the calculation used.
 */
public data class TrendRoundingOutcome(
    public val decision: String,
    public val trend: SensorTrend?,
    public val cause: String?,
    public val maxChangeUnits: Double?,
    public val unroundedUnits: Double,
    public val nearestUnits: Double,
    public val proposedUnits: Double?,
    public val appliedUnits: Double,
) {
    public val applied: Boolean get() = decision in TrendRoundingCodes.APPLIED
    public val ruleSetId: String get() = TrendRoundingRules.ID
    public val ruleValidation: String get() = TrendRoundingRules.VALIDATION
}

/** The rule itself, apart from the engine so each branch is tested on its own. Pure. */
internal object DirectedRounding {
    /**
     * Legacy `_smart_round` with its order: a rising arrow below 100 mg/dL and a flat one keep the nearest multiple;
     * otherwise up (`ceil`) or down (`floor`) to the step, unless that moves more than the maximum change (plus the
     * Legacy tolerance) away from [value]. Legacy then keeps the nearest multiple when `abs(proposed - standard) <=
     * 0.001`; here the two multiples are compared as whole numbers of steps, the exact form of that test (ADR 0090).
     * Before it, what Next adds: the switch on without readable settings, the alcohol mode, an addition to a meal already
     * dosed (ADR 0107), an absent trend and an
     * absent glucose in mg/dL keep the nearest multiple with their cause.
     */
    fun decide(value: Double, step: Double, rounding: TrendRounding, alcohol: Boolean, glucoseMgDl: Input<Double>,
               mealAddition: Boolean = false): TrendRoundingOutcome {
        val nearestSteps = round(value / step)
        val nearest = nearestSteps * step
        fun keep(decision: String, trend: SensorTrend? = null, cause: String? = null, max: Double? = null,
                 proposed: Double? = null) = TrendRoundingOutcome(decision, trend, cause, max, value, nearest, proposed, nearest)
        val on = when (rounding) {
            TrendRounding.Off -> error("engine.trend_rounding.off_is_not_decided")
            is TrendRounding.SettingsUnavailable -> return keep(TrendRoundingCodes.SETTINGS_UNAVAILABLE, cause = rounding.cause)
            is TrendRounding.On -> rounding
        }
        val max = on.maxChange.value
        if (alcohol) return keep(TrendRoundingCodes.ALCOHOL_MODE, max = max)
        if (mealAddition) return keep(TrendRoundingCodes.MEAL_ADDITION, max = max)
        val trend = when (val t = on.trend) {
            is Input.Unavailable -> return keep(TrendRoundingCodes.TREND_UNAVAILABLE, cause = t.cause, max = max)
            is Input.Provided -> t.value
        }
        if (!trend.rising && !trend.falling) return keep(TrendRoundingCodes.FLAT, trend, max = max)
        val bg = when (glucoseMgDl) {
            is Input.Unavailable -> return keep(TrendRoundingCodes.GLUCOSE_UNAVAILABLE, trend, glucoseMgDl.cause, max)
            is Input.Provided -> glucoseMgDl.value
        }
        if (trend.rising && bg < TrendRoundingRules.LEGACY_RISING_GUARD_BELOW_MG_DL) {
            return keep(TrendRoundingCodes.RISING_BELOW_GUARD, trend, max = max)
        }
        val proposedSteps = if (trend.rising) ceil(value / step) else floor(value / step)
        val proposed = proposedSteps * step
        if (abs(proposed - value) > max + TrendRoundingRules.LEGACY_MAX_CHANGE_TOLERANCE_U) {
            return keep(TrendRoundingCodes.CHANGE_ABOVE_MAX, trend, max = max, proposed = proposed)
        }
        if (proposedSteps == nearestSteps) return keep(TrendRoundingCodes.SAME_AS_NEAREST, trend, max = max, proposed = proposed)
        return TrendRoundingOutcome(if (trend.rising) TrendRoundingCodes.APPLIED_UP else TrendRoundingCodes.APPLIED_DOWN,
            trend, null, max, value, nearest, proposed, proposed)
    }
}
