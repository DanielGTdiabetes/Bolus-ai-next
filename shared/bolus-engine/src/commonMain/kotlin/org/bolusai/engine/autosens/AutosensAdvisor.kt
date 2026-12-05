package org.bolusai.engine.autosens

import org.bolusai.engine.candidate.Input
import org.bolusai.engine.isfcheck.PythonRound
import kotlin.math.abs

/**
 * The Autosens advisor of bolus_ai (ADR 0071): after a bolus, Legacy runs the LOCAL Autosens (not the hybrid) and, when
 * its ratio leaves the noise band, proposes the current ISF divided by the ratio. Observed in Legacy
 * `api/bolus.py::check_autosens_advisor` at [LEGACY_SHA]. It only evaluates: storing or showing a suggestion and
 * accepting it belong to the caller (ADR 0073). Legacy's `getattr(us.cf, slot, 30.0)` default is not ported.
 */
public object AutosensAdvisorRules {
    public const val ID: String = "legacy-autosens-advisor-candidate-v1"
    public const val LEGACY_REPOSITORY: String = "DanielGTdiabetes/bolus_ai"
    public const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    public const val LEGACY_SOURCE: String = "backend/app/api/bolus.py::check_autosens_advisor"
    public const val VALIDATION: String = "pending"

    /** Legacy `if 0.95 <= ratio <= 1.05: return  # Ruido mínimo`. */
    public const val NOISE_FROM: Double = 0.95
    public const val NOISE_TO: Double = 1.05

    /** Legacy `if abs(current_isf - new_isf) < 0.5: return  # Cambio irrelevante`. */
    public const val MIN_CHANGE: Double = 0.5

    /** Legacy `round(current_isf / ratio, 1)`. */
    public const val SUGGESTED_DECIMALS: Int = 1

    public const val NO_SUGGESTION_WITHIN_NOISE: String = "autosens.advisor.within_noise"
    public const val NO_SUGGESTION_CHANGE_TOO_SMALL: String = "autosens.advisor.change_too_small"
    public const val ISF_NOT_POSITIVE: String = "autosens.advisor.isf_not_positive"
}

public enum class IsfChangeDirection(public val code: String) { DECREASE("decrease"), INCREASE("increase") }

public sealed interface AutosensAdvice {
    /** What Legacy stores as a `ParameterSuggestion` for `isf`; [reason] is its text. */
    public data class Suggestion(
        public val direction: IsfChangeDirection,
        public val currentIsf: Double,
        public val suggestedIsf: Double,
        public val ratio: Double,
        public val reason: String,
    ) : AutosensAdvice

    /** Legacy returns without a suggestion; [code] says which of its two conditions. */
    public data class NoSuggestion(public val code: String) : AutosensAdvice

    public data class Unavailable(public val causes: List<String>) : AutosensAdvice {
        init { require(causes.isNotEmpty()) { "engine.blocked_without_cause" } }
    }
}

public object AutosensAdvisor {
    /**
     * [local] is the LOCAL Autosens result, as Legacy; [currentIsf] the ISF the profile applies now (Legacy: the one
     * of the current meal slot). Usable for treatment: never; the suggestion is something to read.
     */
    public fun evaluate(local: LocalAutosensResult, currentIsf: Input<Double>): AutosensAdvice {
        val outcome = when (val o = local.outcome) {
            is LocalAutosensOutcome.Unavailable -> return AutosensAdvice.Unavailable(o.causes)
            is LocalAutosensOutcome.Computed -> o
        }
        val ratio = outcome.ratio
        if (AutosensAdvisorRules.NOISE_FROM <= ratio && ratio <= AutosensAdvisorRules.NOISE_TO) {
            return AutosensAdvice.NoSuggestion(AutosensAdvisorRules.NO_SUGGESTION_WITHIN_NOISE)
        }
        val current = when (currentIsf) {
            is Input.Unavailable -> return AutosensAdvice.Unavailable(listOf(currentIsf.cause))
            is Input.Provided -> currentIsf.value
        }
        if (!current.isFinite() || current <= 0) return AutosensAdvice.Unavailable(listOf(AutosensAdvisorRules.ISF_NOT_POSITIVE))
        val suggested = PythonRound.round(current / ratio, AutosensAdvisorRules.SUGGESTED_DECIMALS)
        if (abs(current - suggested) < AutosensAdvisorRules.MIN_CHANGE) {
            return AutosensAdvice.NoSuggestion(AutosensAdvisorRules.NO_SUGGESTION_CHANGE_TOO_SMALL)
        }
        val direction = if (suggested < current) IsfChangeDirection.DECREASE else IsfChangeDirection.INCREASE
        return AutosensAdvice.Suggestion(direction, current, suggested, ratio,
            "Autosens: ${outcome.reason} (Ratio ${PythonText.fixed(ratio, 2)})")
    }
}
