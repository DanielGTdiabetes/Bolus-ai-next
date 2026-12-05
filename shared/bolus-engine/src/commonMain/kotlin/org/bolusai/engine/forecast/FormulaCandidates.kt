package org.bolusai.engine.forecast

import org.bolusai.engine.candidate.GlucoseUnitCode
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.ProfileSnapshot
import org.bolusai.engine.candidate.SegmentValue
import org.bolusai.engine.cob.CandidateCob
import org.bolusai.engine.cob.CandidateCobRules
import org.bolusai.engine.cob.CarbEntry
import org.bolusai.engine.cob.CarbHistory
import org.bolusai.engine.cob.CobOutcome
import org.bolusai.engine.cob.CobRequest
import org.bolusai.engine.iob.CandidateIob
import org.bolusai.engine.iob.DoseHistory
import org.bolusai.engine.iob.InsulinAction
import org.bolusai.engine.iob.InsulinCurve
import org.bolusai.engine.iob.InsulinDose
import org.bolusai.engine.iob.IobOutcome
import org.bolusai.engine.iob.IobRequest

/**
 * Formula candidates of the glucose forecast (ADR 0063, phase 4 of `docs/FORECAST_CHART_PLAN.md`). They exist to be
 * measured by the bench of [GlucoseOutcomes]; none is drawn and none enters a dose. The arithmetic is the core observed
 * in Legacy's forecast (`docs/audit/legacy-forecast-review-2026-12-03-e48c4ab8.md`, §7): the glucose of the anchor, minus
 * the sensitivity times the insulin that acts until the horizon, plus sensitivity over ratio times the carbohydrates
 * absorbed until the horizon. The insulin and the carbohydrates are differences of the single candidate IOB and COB.
 * Observed, not approved: [VALIDATION] stays pending.
 */
public object FormulaCandidateRules {
    public const val ID: String = "forecast-formula-candidates-v1"
    public const val LEGACY_REPOSITORY: String = "DanielGTdiabetes/bolus_ai"
    public const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    public const val LEGACY_SOURCE: String = "backend/app/services/forecast_engine.py (core terms only; see the review, §7)"
    public const val VALIDATION: String = "pending"

    /** A formula in mmol/L has no traced rule: the candidate states nothing rather than convert. */
    public const val UNIT_NOT_TRACED: String = "formula.glucose_unit.not_traced"
    public const val SENSITIVITY_INVALID: String = "formula.sensitivity.invalid"
    public const val CARB_RATIO_INVALID: String = "formula.carb_ratio.invalid"
}

/** Which terms a formula candidate has. */
public enum class FormulaTerms(public val code: String) {
    INSULIN_AND_CARBS("formula"),

    /** The insulin term alone: it shows how much of the error of the whole formula comes from each term. */
    INSULIN_ONLY("formula_insulin_only"),
}

/**
 * What the formula candidates read. [doses] and [carbs] are the local histories as the IOB and the COB of Inicio get
 * them; [profile] is the current version and [localMinuteAt] the local minute of an instant in its time zone, resolved
 * by the platform. Historic profile versions are not kept (ADR 0034): every anchor is measured with the current
 * sensitivity, ratio and insulin action, and the bench says so.
 */
public class FormulaInputs(
    public val action: Input<InsulinAction>,
    public val doses: Input<DoseHistory>,
    public val carbs: Input<CarbHistory>,
    public val profile: Input<ProfileSnapshot>,
    public val localMinuteAt: (Long) -> Input<Int>,
)

/**
 * One formula candidate. [blocked] are the stable causes it can state nothing at all for any anchor (no insulin
 * action, a curve that needs a peak the profile does not have, an unreadable history); empty when it can be measured.
 * An anchor it cannot state for on its own (a profile segment not configured, say) counts as unpredicted in the bench.
 */
public class FormulaCandidate(
    public val terms: FormulaTerms,
    public val curve: InsulinCurve,
    public val profileCurve: Boolean,
    public val blocked: List<String>,
    public val candidate: ForecastCandidate,
) {
    public val usableForTreatment: Boolean get() = false
}

/** Builds the formula candidates. Pure and deterministic; each candidate memoizes what it computed per instant. */
public object FormulaCandidates {
    public fun id(terms: FormulaTerms, curve: InsulinCurve): String = "${terms.code}:${curve.code}"

    /**
     * The whole formula with the curve of the profile first, then the insulin term alone with that curve, then the
     * whole formula with every other curve, so that the curves can be compared on the same cases. Without an insulin
     * action there is no curve to name: the list is empty and [unavailable] says why.
     */
    public fun build(inputs: FormulaInputs): List<FormulaCandidate> {
        val action = (inputs.action as? Input.Provided)?.value ?: return emptyList()
        val carbs = CarbsBefore(inputs.carbs)
        fun one(terms: FormulaTerms, curve: InsulinCurve): FormulaCandidate {
            val insulin = InsulinBefore(action.copy(curve = curve), inputs.doses)
            val blocked = (insulin.blocked + (if (terms == FormulaTerms.INSULIN_AND_CARBS) carbs.blocked else emptyList())).distinct()
            return FormulaCandidate(terms, curve, curve == action.curve, blocked, ForecastCandidate(id(terms, curve)) { anchor, horizon ->
                if (blocked.isNotEmpty()) null else predict(inputs, terms, insulin, carbs, anchor.sample, horizon)
            })
        }
        return listOf(one(FormulaTerms.INSULIN_AND_CARBS, action.curve), one(FormulaTerms.INSULIN_ONLY, action.curve)) +
            InsulinCurve.entries.filter { it != action.curve }.map { one(FormulaTerms.INSULIN_AND_CARBS, it) }
    }

    /** Why [build] returns no candidate, or null when it returns some. */
    public fun unavailable(inputs: FormulaInputs): String? = (inputs.action as? Input.Unavailable)?.cause

    private fun predict(inputs: FormulaInputs, terms: FormulaTerms, insulin: InsulinBefore, carbs: CarbsBefore,
                        anchor: GlucoseSample, horizonMinutes: Int): Double? {
        val later = anchor.atEpochMs + horizonMinutes * 60_000L
        val sensitivity = parameter(inputs, anchor.atEpochMs) { it.sensitivity } ?: return null
        val acted = (insulin.at(anchor.atEpochMs, anchor.atEpochMs) ?: return null) - (insulin.at(anchor.atEpochMs, later) ?: return null)
        var predicted = anchor.mgDl - sensitivity * acted
        if (terms == FormulaTerms.INSULIN_AND_CARBS) {
            val ratio = parameter(inputs, anchor.atEpochMs) { it.carbRatio } ?: return null
            val absorbed = (carbs.at(anchor.atEpochMs, anchor.atEpochMs) ?: return null) - (carbs.at(anchor.atEpochMs, later) ?: return null)
            predicted += sensitivity / ratio * absorbed
        }
        return predicted
    }

    /**
     * The value of a profile parameter at the local minute of [atEpochMs], under the conditions of the bolus engine
     * (`CandidateEngine`): a confirmed version, segments that cover the day, a configured positive value. The formula is
     * traced in mg/dL only. Null when any of it is missing: the candidate states nothing for that anchor.
     */
    private fun parameter(inputs: FormulaInputs, atEpochMs: Long, segments: (ProfileSnapshot) -> List<SegmentValue>): Double? {
        val profile = (inputs.profile as? Input.Provided)?.value ?: return null
        if (!profile.dataConfirmed) return null
        if ((profile.glucoseUnit as? Input.Provided)?.value != GlucoseUnitCode.MG_DL) return null
        val minute = (inputs.localMinuteAt(atEpochMs) as? Input.Provided)?.value ?: return null
        val list = segments(profile)
        val covers = list.isNotEmpty() && list.first().startMinute == 0 && list.last().endMinute == MINUTES_PER_DAY &&
            list.all { it.endMinute > it.startMinute } && list.zipWithNext().all { (a, b) -> a.endMinute == b.startMinute }
        if (!covers || minute !in 0 until MINUTES_PER_DAY) return null
        val value = (list.first { minute >= it.startMinute && minute < it.endMinute }.value as? Input.Provided)?.value?.value
        return value?.takeIf { it > 0.0 }
    }

    /**
     * Why the profile gives the formula nothing at [atEpochMs], or null when it does. For the line of the bench that
     * explains unpredicted anchors; it never carries a value.
     */
    public fun profileCause(inputs: FormulaInputs, atEpochMs: Long): String? {
        val profile = when (val p = inputs.profile) {
            is Input.Unavailable -> return p.cause
            is Input.Provided -> p.value
        }
        if (!profile.dataConfirmed) return "profile.unconfirmed"
        when (val unit = profile.glucoseUnit) {
            is Input.Unavailable -> return unit.cause
            is Input.Provided -> if (unit.value != GlucoseUnitCode.MG_DL) return FormulaCandidateRules.UNIT_NOT_TRACED
        }
        (inputs.localMinuteAt(atEpochMs) as? Input.Unavailable)?.let { return it.cause }
        if (parameter(inputs, atEpochMs) { it.sensitivity } == null) return FormulaCandidateRules.SENSITIVITY_INVALID
        if (parameter(inputs, atEpochMs) { it.carbRatio } == null) return FormulaCandidateRules.CARB_RATIO_INVALID
        return null
    }

    private const val MINUTES_PER_DAY = 24 * 60

    /**
     * The candidate IOB at an instant, counting only the doses noted up to the anchor: what a forecast made at the
     * anchor could know. The history is cut to the doses that can still act, which changes no value; the instant of
     * coverage is extended to the instant asked, as the lane does (ADR 0040).
     */
    private class InsulinBefore(private val action: InsulinAction, history: Input<DoseHistory>) {
        private val provided = (history as? Input.Provided)?.value
        private val sorted: List<InsulinDose> = provided?.doses.orEmpty().sortedBy { it.administeredAtEpochMs }
        private val times = LongArray(sorted.size) { sorted[it].administeredAtEpochMs }
        private val lookbackMs: Long
        val blocked: List<String>
        private var anchorAt = Long.MIN_VALUE
        private var anchorDoses: List<InsulinDose> = emptyList()
        private val memo = HashMap<Long, Double?>()

        init {
            var lookback = 0L
            blocked = when (history) {
                is Input.Unavailable -> listOf(history.cause)
                is Input.Provided -> {
                    // One calculation with no dose at the start of the coverage: it tells whether the action is usable
                    // and how far back a dose can still act, both by the calculator itself.
                    val at = history.value.coveredFromEpochMs
                    val probe = CandidateIob.calculate(IobRequest(at, Input.Provided(action),
                        Input.Provided(history.value.copy(coveredUntilEpochMs = at, doses = emptyList()))))
                    when (val outcome = probe.outcome) {
                        is IobOutcome.Blocked -> outcome.causes
                        is IobOutcome.Computed -> { lookback = at - outcome.requiredCoverageFromEpochMs; emptyList() }
                    }
                }
            }
            lookbackMs = lookback
        }

        fun at(anchorEpochMs: Long, atEpochMs: Long): Double? {
            val history = provided ?: return null
            if (anchorEpochMs != anchorAt) {
                anchorAt = anchorEpochMs
                anchorDoses = sorted.subList(lowerBound(times, anchorEpochMs - lookbackMs), lowerBound(times, anchorEpochMs + 1))
                memo.clear()
            }
            return memo.getOrPut(atEpochMs) {
                if (history.coveredFromEpochMs > atEpochMs) return@getOrPut null
                // No dose that can still act: the calculator's own sum over no dose.
                if (anchorDoses.isEmpty()) return@getOrPut 0.0
                val request = IobRequest(atEpochMs, Input.Provided(action),
                    Input.Provided(history.copy(coveredUntilEpochMs = atEpochMs, doses = anchorDoses)))
                (CandidateIob.calculate(request).outcome as? IobOutcome.Computed)?.units
            }
        }
    }

    /** The candidate COB at an instant, counting only the meals noted up to the anchor. As [InsulinBefore]. */
    private class CarbsBefore(history: Input<CarbHistory>) {
        private val provided = (history as? Input.Provided)?.value
        private val sorted: List<CarbEntry> = provided?.entries.orEmpty().sortedBy { it.eatenAtEpochMs }
        private val times = LongArray(sorted.size) { sorted[it].eatenAtEpochMs }
        val blocked: List<String> = when (history) {
            is Input.Unavailable -> listOf(history.cause)
            is Input.Provided -> {
                val at = history.value.coveredFromEpochMs
                val probe = CandidateCob.calculate(CobRequest(at,
                    Input.Provided(history.value.copy(coveredUntilEpochMs = at, entries = emptyList()))))
                (probe.outcome as? CobOutcome.Blocked)?.causes.orEmpty()
            }
        }
        private var anchorAt = Long.MIN_VALUE
        private var anchorEntries: List<CarbEntry> = emptyList()
        private val memo = HashMap<Long, Double?>()

        fun at(anchorEpochMs: Long, atEpochMs: Long): Double? {
            val history = provided ?: return null
            if (anchorEpochMs != anchorAt) {
                anchorAt = anchorEpochMs
                anchorEntries = sorted.subList(lowerBound(times, anchorEpochMs - CandidateCobRules.LEGACY_DURATION_MS),
                    lowerBound(times, anchorEpochMs + 1))
                memo.clear()
            }
            return memo.getOrPut(atEpochMs) {
                if (history.coveredFromEpochMs > atEpochMs) return@getOrPut null
                if (anchorEntries.isEmpty()) return@getOrPut 0.0
                val request = CobRequest(atEpochMs, Input.Provided(history.copy(coveredUntilEpochMs = atEpochMs, entries = anchorEntries)))
                (CandidateCob.calculate(request).outcome as? CobOutcome.Computed)?.grams
            }
        }
    }

    /** First index whose value is at least [value]. */
    private fun lowerBound(sorted: LongArray, value: Long): Int {
        var low = 0
        var high = sorted.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (sorted[middle] < value) low = middle + 1 else high = middle
        }
        return low
    }
}
