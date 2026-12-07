package org.bolusai.engine.autosens

import org.bolusai.engine.EngineIdentity
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.SensitivityAdjustment
import kotlin.math.max
import kotlin.math.min

/**
 * The hybrid Autosens of bolus_ai (ADR 0071): the TDD ratio times the local ratio, clamped, neutralised by a recent
 * hypo or by a local component that is not available. A candidate rule observed in Legacy
 * `autosens_hybrid.py::combine_hybrid_autosens` and in the block of `bolus_calc_service.py` that calls it (the
 * `[TDD: …]` suffix of the reason and the outer `except` that falls back to 1.0), at [LEGACY_SHA].
 */
public object HybridAutosensRules {
    /** v2 since ADR 0084: bounds that leave out the neutral ratio 1 are refused, as invalid bounds were. */
    public const val ID: String = "legacy-autosens-hybrid-candidate-v2"
    public const val LEGACY_REPOSITORY: String = "DanielGTdiabetes/bolus_ai"
    public const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    public const val LEGACY_SOURCE: String =
        "backend/app/services/autosens_hybrid.py::combine_hybrid_autosens; backend/app/services/bolus_calc_service.py (autosens block)"
    public const val VALIDATION: String = "pending"

    /** Legacy `BLOCKING_AUTOSENS_FLAGS = frozenset({"recent_hypos"})`. */
    public val BLOCKING_FLAGS: Set<String> = setOf(LocalAutosensRules.FLAG_RECENT_HYPOS)

    /** Legacy outer `except`: `autosens_reason = "Error (usando 1.0)"` with the ratio left at 1.0. */
    public const val ERROR_REASON: String = "Error (usando 1.0)"
}

/** Whether a non-neutral ratio is applied and, when it is not, why. */
public enum class HybridAutosensState(public val code: String) {
    /** The combined ratio is not 1.0 and nothing neutralised it. */
    ADJUSTED("autosens.hybrid.adjusted"),

    /** Combined normally; the product happens to be exactly 1.0. */
    NEUTRAL_RATIO("autosens.hybrid.neutral_ratio"),

    /** A blocking flag of the local component (`recent_hypos`) neutralises the whole adjustment. */
    BLOCKED_GUARDRAIL("autosens.hybrid.blocked_guardrail"),

    /** The local component is unavailable: Legacy `local_error`, neutral and blocked. */
    BLOCKED_LOCAL_UNAVAILABLE("autosens.hybrid.blocked_local_unavailable"),

    /** The TDD component or the ratio bounds are unavailable: Legacy's outer `except`, ratio 1.0. */
    ERROR("autosens.hybrid.error"),
}

public data class HybridAutosensRequest(
    public val tdd: DynamicIsfResult,
    public val local: LocalAutosensResult,
    public val minRatio: Input<Double>,
    public val maxRatio: Input<Double>,
)

/**
 * Output of the hybrid combination. [ratio] is what Legacy passes to the bolus as `autosens_ratio` and [reason] its
 * `autosens_reason`. [causes] are the stable causes of [HybridAutosensState.BLOCKED_LOCAL_UNAVAILABLE] and
 * [HybridAutosensState.ERROR]. [usableForTreatment] is always false.
 */
public data class HybridAutosensResult(
    public val engineVersion: String,
    public val ruleSetId: String,
    public val legacySha: String,
    public val inputFingerprintSha256: String,
    public val state: HybridAutosensState,
    public val ratio: Double,
    public val rawRatio: Double?,
    public val blocked: Boolean,
    public val reason: String,
    public val blockingFlags: List<String>,
    public val causes: List<String>,
    public val tddRatio: Double?,
    public val localRatio: Double?,
) {
    public val usableForTreatment: Boolean get() = false
    public val ruleValidation: String get() = HybridAutosensRules.VALIDATION

    /** True only when the bolus would change: [state] is [HybridAutosensState.ADJUSTED]. */
    public val appliesNonNeutralRatio: Boolean get() = state == HybridAutosensState.ADJUSTED

    /** The input of the candidate bolus, as Legacy passes `autosens_ratio` and `autosens_reason` to its core. */
    public fun toSensitivityAdjustment(): SensitivityAdjustment.Applied =
        SensitivityAdjustment.Applied(ratio, reason, inputFingerprintSha256)
}

/** Legacy `HybridAutosensDecision`. */
internal data class LegacyHybridDecision(
    val ratio: Double, val rawRatio: Double, val blocked: Boolean, val reason: String, val blockingFlags: List<String>,
)

public object HybridAutosens {
    public fun combine(request: HybridAutosensRequest): HybridAutosensResult {
        val fingerprint = AutosensCodec.sha256(encode(request))
        val tdd = request.tdd.outcome
        val local = request.local.outcome
        fun error(causes: List<String>) = HybridAutosensResult(EngineIdentity.VERSION, HybridAutosensRules.ID,
            HybridAutosensRules.LEGACY_SHA, fingerprint, HybridAutosensState.ERROR, 1.0, null, false,
            HybridAutosensRules.ERROR_REASON, emptyList(), causes.distinct(), (tdd as? DynamicIsfOutcome.Computed)?.ratio,
            (local as? LocalAutosensOutcome.Computed)?.ratio)

        val causes = mutableListOf<String>()
        if (tdd is DynamicIsfOutcome.Unavailable) causes += tdd.causes
        val bounds = ratioBounds(request.minRatio, request.maxRatio, causes)
        if (causes.isNotEmpty()) return error(causes)
        val computedTdd = tdd as DynamicIsfOutcome.Computed
        val (low, high) = bounds!!

        val decision = when (local) {
            is LocalAutosensOutcome.Unavailable ->
                legacyCombine(computedTdd.ratio, 1.0, low, high, emptyList(), local.causes.joinToString(", "))
            is LocalAutosensOutcome.Computed ->
                legacyCombine(computedTdd.ratio, local.ratio, low, high, local.reasonFlags, null)
        }
        val debug = computedTdd.debug
        val reason = decision.reason + " [TDD: Recent=${PythonText.fixed(debug.recentTdd, 1)}U, " +
            "Base=${PythonText.fixed(debug.baselineTdd, 1)}U, Basal src=${debug.basalSource}]"
        val state = when {
            local is LocalAutosensOutcome.Unavailable -> HybridAutosensState.BLOCKED_LOCAL_UNAVAILABLE
            decision.blocked -> HybridAutosensState.BLOCKED_GUARDRAIL
            decision.ratio == 1.0 -> HybridAutosensState.NEUTRAL_RATIO
            else -> HybridAutosensState.ADJUSTED
        }
        return HybridAutosensResult(EngineIdentity.VERSION, HybridAutosensRules.ID, HybridAutosensRules.LEGACY_SHA,
            fingerprint, state, decision.ratio, decision.rawRatio, decision.blocked, reason, decision.blockingFlags,
            (local as? LocalAutosensOutcome.Unavailable)?.causes ?: emptyList(), computedTdd.ratio,
            (local as? LocalAutosensOutcome.Computed)?.ratio)
    }

    public fun encode(request: HybridAutosensRequest): String = buildString {
        fun line(key: String, value: String) { append(key).append('=').append(value).append('\n') }
        line("codec", "bolus-ai-next/hybrid-autosens-request/v1")
        line("engine", EngineIdentity.VERSION)
        line("rule_set", HybridAutosensRules.ID)
        line("tdd", request.tdd.inputFingerprintSha256)
        line("local", request.local.inputFingerprintSha256)
        line("min_ratio", inputText(request.minRatio, AutosensCodec::double))
        line("max_ratio", inputText(request.maxRatio, AutosensCodec::double))
    }

    /** Legacy `combine_hybrid_autosens`, literally. Invalid bounds throw, as Legacy's `ValueError`. */
    internal fun legacyCombine(
        tddRatio: Double, localRatio: Double, minRatio: Double, maxRatio: Double, localReasonFlags: List<String>,
        localError: String?,
    ): LegacyHybridDecision {
        require(!(minRatio <= 0 || maxRatio <= 0 || minRatio > maxRatio)) { "Invalid Autosens ratio bounds" }
        if (!localError.isNullOrEmpty()) {
            return LegacyHybridDecision(1.0, tddRatio, true,
                "Autosens neutralizado: componente local no disponible ($localError)", emptyList())
        }
        val flags = localReasonFlags.toSet().intersect(HybridAutosensRules.BLOCKING_FLAGS).sorted()
        if (flags.isNotEmpty()) {
            return LegacyHybridDecision(1.0, tddRatio * localRatio, true,
                "Autosens neutralizado por guardrail: ${flags.joinToString(", ")}", flags)
        }
        val raw = tddRatio * localRatio
        val ratio = max(minRatio, min(maxRatio, raw))
        return LegacyHybridDecision(ratio, raw, false,
            "Híbrido: TDD ${PythonText.fixed(tddRatio, 2)}x * Local ${PythonText.fixed(localRatio, 2)}x = " +
                "${PythonText.fixed(ratio, 2)}x", emptyList())
    }
}
