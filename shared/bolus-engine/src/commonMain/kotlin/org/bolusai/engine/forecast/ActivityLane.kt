package org.bolusai.engine.forecast

import org.bolusai.engine.EngineIdentity
import org.bolusai.engine.cob.CandidateCob
import org.bolusai.engine.cob.CobOutcome
import org.bolusai.engine.cob.CobRequest
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.cob.CarbEntry
import org.bolusai.engine.iob.CandidateIob
import org.bolusai.engine.iob.InsulinDose
import org.bolusai.engine.iob.IobOutcome
import org.bolusai.engine.iob.IobRequest

/**
 * The "what is still to act" lane of the forecast chart (ADR 0040, phase 1 of `docs/FORECAST_CHART_PLAN.md`). It is
 * not a glucose forecast: it is the candidate IOB and the candidate COB evaluated at later instants with the same
 * single implementation, assuming nothing more is logged from now on. No new clinical formula, literal or default.
 */
public object ActivityLaneRules {
    public const val ID: String = "activity-lane-v1"

    /** Spacing of the points. Technical drawing resolution, not a clinical parameter. */
    public const val STEP_MINUTES: Int = 5
    public const val STEP_MS: Long = STEP_MINUTES * 60_000L

    /**
     * Most points a series may have (24 h). Technical guard against an unbounded loop, not a clinical limit: a
     * series that does not reach zero within it blocks with [ActivityLaneCauses.HORIZON_EXCEEDED].
     */
    public const val MAX_POINTS: Int = 24 * 60 / STEP_MINUTES + 1

    /**
     * Identities of the hypothetical entries of a "what if" lane (ADR 0068). They are in the input fingerprint, so a
     * lane with something added never shares a fingerprint with the IOB or the COB of what is really logged.
     */
    public const val HYPOTHETICAL_DOSE_ID: String = "hypothetical-dose"
    public const val HYPOTHETICAL_CARBS_ID: String = "hypothetical-carbs"
}

/** Stable causes of the lane itself. Causes of the IOB and the COB pass through unchanged. */
public object ActivityLaneCauses {
    public const val HORIZON_EXCEEDED: String = "lane.horizon_exceeded"
}

/**
 * One amount the caller asks to see added at the calculation instant (ADR 0068): units of insulin or grams of
 * carbohydrate. It is a question, never a fact of the history: nothing is stored and it enters no dose.
 */
public sealed interface Hypothetical {
    /** Nothing is added. */
    public data object None : Hypothetical

    /** [quantity] is added at the calculation instant. Zero is a stated "none" and adds no entry. */
    public data class Amount(public val quantity: Quantity) : Hypothetical

    /** The amount that would be added is not known: that series blocks with [cause], never as if nothing were added. */
    public data class Unknown(public val cause: String) : Hypothetical {
        init { require(cause.isNotBlank() && '\n' !in cause) { "engine.lane.hypothetical_without_cause" } }
    }
}

/** What a "what if" lane adds to the logged history: an ordinary bolus given now and carbohydrates eaten now. */
public data class HypotheticalActivity(
    public val insulin: Hypothetical,
    public val carbs: Hypothetical,
    /** ADR 0130: as `InsulinDose.ownPeakMinutes`, for the bolus given now. */
    public val ownPeakMinutes: Int? = null,
)

/** The value of a series at [atEpochMs]: units of insulin or grams of carbohydrate, as the engine computed it. */
public data class LanePoint(public val atEpochMs: Long, public val value: Double)

public sealed interface LaneSeries {
    /**
     * [points] start at the calculation instant and follow every [ActivityLaneRules.STEP_MS] until the first point whose
     * value is exactly zero, [exhaustedAtEpochMs], which is the last one. Nothing is rounded.
     */
    public data class Computed(public val points: List<LanePoint>) : LaneSeries {
        init { require(points.isNotEmpty() && points.last().value == 0.0) { "engine.lane.series_not_exhausted" } }

        public val exhaustedAtEpochMs: Long get() = points.last().atEpochMs
    }

    /** Stable causes, never a value: an unknown IOB or COB has no curve and is never drawn as zero. */
    public data class Blocked(public val causes: List<String>) : LaneSeries {
        init { require(causes.isNotEmpty()) { "engine.blocked_without_cause" } }
    }
}

/**
 * Output of the lane. Each series keeps the input fingerprint of its calculation at [calculationAtEpochMs], so it can
 * be matched with the IOB and COB of Inicio. [usableForTreatment] is always false: the lane is informative and enters
 * no dose.
 */
public data class ActivityLane(
    public val engineVersion: String,
    public val ruleSetId: String,
    public val calculationAtEpochMs: Long,
    public val iob: LaneSeries,
    public val iobFingerprintSha256: String,
    public val cob: LaneSeries,
    public val cobFingerprintSha256: String,
    /** What was added to the logged history for this lane (ADR 0068); null when it is the lane of the history alone. */
    public val hypothetical: HypotheticalActivity? = null,
) {
    public val usableForTreatment: Boolean get() = false
}

/**
 * Single implementation of the lane. Deterministic and pure: it only calls [CandidateIob] and [CandidateCob].
 *
 * The request at the calculation instant is validated as it is; if it blocks, that series blocks with the same causes.
 * Later points ask the same calculator at a later instant with the same entries and the coverage extended to that
 * instant: that is the stated assumption of the lane ("if nothing more is logged"), never a claim about the future.
 */
public object CandidateActivityLane {
    public fun calculate(iob: IobRequest, cob: CobRequest): ActivityLane = lane(iob, cob, null)

    /**
     * The lane as it would be if [hypothetical] were given and eaten at the calculation instant (ADR 0068): the same
     * requests with one more ordinary bolus and one more carbohydrate entry at that instant, asked to the same
     * calculators. It is therefore, bit for bit, the lane of a history where they are logged. A history that is
     * unavailable stays unavailable: the hypothetical amount never stands alone as if nothing else were active.
     */
    public fun calculate(iob: IobRequest, cob: CobRequest, hypothetical: HypotheticalActivity): ActivityLane =
        lane(iob, cob, hypothetical)

    private fun lane(baseIob: IobRequest, baseCob: CobRequest, hypothetical: HypotheticalActivity?): ActivityLane {
        require(baseIob.calculationAtEpochMs == baseCob.calculationAtEpochMs) { "engine.lane.instants_differ" }
        val now = baseIob.calculationAtEpochMs
        val iob = withDose(baseIob, hypothetical?.insulin, hypothetical?.ownPeakMinutes)
        val cob = withCarbs(baseCob, hypothetical?.carbs)
        val iobNow = CandidateIob.calculate(iob)
        val cobNow = CandidateCob.calculate(cob)
        // An amount that is not known blocks its own series: it is never drawn as if nothing were added.
        fun unknown(added: Hypothetical?) = (added as? Hypothetical.Unknown)?.let { LaneSeries.Blocked(listOf(it.cause)) }
        val iobSeries = unknown(hypothetical?.insulin) ?: when (val o = iobNow.outcome) {
            is IobOutcome.Blocked -> LaneSeries.Blocked(o.causes)
            is IobOutcome.Computed -> series(now, o.units) { at ->
                when (val later = CandidateIob.calculate(iobAt(iob, at)).outcome) {
                    is IobOutcome.Computed -> later.units
                    is IobOutcome.Blocked -> error("engine.lane.iob_blocked_later:${later.causes.first()}")
                }
            }
        }
        val cobSeries = unknown(hypothetical?.carbs) ?: when (val o = cobNow.outcome) {
            is CobOutcome.Blocked -> LaneSeries.Blocked(o.causes)
            is CobOutcome.Computed -> series(now, o.grams) { at ->
                when (val later = CandidateCob.calculate(cobAt(cob, at)).outcome) {
                    is CobOutcome.Computed -> later.grams
                    is CobOutcome.Blocked -> error("engine.lane.cob_blocked_later:${later.causes.first()}")
                }
            }
        }
        return ActivityLane(
            engineVersion = EngineIdentity.VERSION,
            ruleSetId = ActivityLaneRules.ID,
            calculationAtEpochMs = now,
            iob = iobSeries,
            iobFingerprintSha256 = iobNow.inputFingerprintSha256,
            cob = cobSeries,
            cobFingerprintSha256 = cobNow.inputFingerprintSha256,
            hypothetical = hypothetical,
        )
    }

    /** The request with one more ordinary bolus at its instant, last in the list as a dose noted now would be. */
    private fun withDose(request: IobRequest, added: Hypothetical?, ownPeakMinutes: Int?): IobRequest {
        val quantity = (added as? Hypothetical.Amount)?.quantity?.takeIf { it.value != 0.0 } ?: return request
        val history = (request.history as? Input.Provided)?.value ?: return request
        return request.copy(history = Input.Provided(history.copy(doses = history.doses +
            InsulinDose(ActivityLaneRules.HYPOTHETICAL_DOSE_ID, request.calculationAtEpochMs, quantity, 0, ownPeakMinutes))))
    }

    /** The request with one more carbohydrate entry at its instant, last in the list as a meal noted now would be. */
    private fun withCarbs(request: CobRequest, added: Hypothetical?): CobRequest {
        val quantity = (added as? Hypothetical.Amount)?.quantity?.takeIf { it.value != 0.0 } ?: return request
        val history = (request.history as? Input.Provided)?.value ?: return request
        return request.copy(history = Input.Provided(history.copy(entries = history.entries +
            CarbEntry(ActivityLaneRules.HYPOTHETICAL_CARBS_ID, request.calculationAtEpochMs, quantity))))
    }

    private fun series(now: Long, first: Double, valueAt: (Long) -> Double): LaneSeries {
        val points = mutableListOf(LanePoint(now, first))
        while (points.last().value != 0.0) {
            if (points.size == ActivityLaneRules.MAX_POINTS) {
                return LaneSeries.Blocked(listOf(ActivityLaneCauses.HORIZON_EXCEEDED))
            }
            val at = now + points.size * ActivityLaneRules.STEP_MS
            points += LanePoint(at, valueAt(at))
        }
        return LaneSeries.Computed(points)
    }

    private fun iobAt(request: IobRequest, at: Long): IobRequest {
        val history = when (val h = request.history) {
            is Input.Provided -> Input.Provided(h.value.copy(coveredUntilEpochMs = maxOf(h.value.coveredUntilEpochMs, at)))
            is Input.Unavailable -> h
        }
        return request.copy(calculationAtEpochMs = at, history = history)
    }

    private fun cobAt(request: CobRequest, at: Long): CobRequest {
        val history = when (val h = request.history) {
            is Input.Provided -> Input.Provided(h.value.copy(coveredUntilEpochMs = maxOf(h.value.coveredUntilEpochMs, at)))
            is Input.Unavailable -> h
        }
        return request.copy(calculationAtEpochMs = at, history = history)
    }
}
