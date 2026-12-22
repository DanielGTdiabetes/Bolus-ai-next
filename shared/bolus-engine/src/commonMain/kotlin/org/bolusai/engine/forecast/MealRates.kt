package org.bolusai.engine.forecast

import org.bolusai.engine.candidate.Input
import org.bolusai.engine.cob.CandidateCob
import org.bolusai.engine.cob.CobOutcome
import org.bolusai.engine.cob.CobRequest
import org.bolusai.engine.cob.CobCurves
import org.bolusai.engine.iob.CandidateIob
import org.bolusai.engine.iob.InsulinCurve
import org.bolusai.engine.iob.InsulinCurves
import org.bolusai.engine.iob.IobOutcome
import org.bolusai.engine.iob.IobRequest

/** ADR 0111. Relative intensities only, sampled once a minute with today's profile. */
public data class RateTrace(public val values: Map<Int, Double>, public val cause: String? = null) {
    public val usableForTreatment: Boolean get() = false
    public val peak: Int? get() {
        val high = values.values.maxOrNull() ?: return null
        return values.keys.singleOrNull { high > 0 && values[it] == high }
            ?.takeIf { values.containsKey(it - 1) && values.containsKey(it + 1) }
    }
}

public object MealRates {
    private fun sample(start: Long, now: Long, minutes: Int, rate: (Long) -> Double): RateTrace {
        val raw = (-30..minutes).takeWhile { start + it * 60000L <= now }
            .associateWith { rate(start + it * 60000L) }
        val high = raw.values.maxOrNull()
        if (high == null || high <= 0 || raw.values.any { !it.isFinite() || it < 0 }) {
            return RateTrace(emptyMap(), "trace.no_activity")
        }
        return RateTrace(raw.mapValues { it.value / high })
    }

    public fun insulin(request: IobRequest, start: Long, minutes: Int): RateTrace {
        val result = CandidateIob.calculate(request).outcome
        if (result is IobOutcome.Blocked) return RateTrace(emptyMap(), result.causes.first())
        val action = (request.action as Input.Provided).value
        val history = (request.history as Input.Provided).value
        if (action.curve == InsulinCurve.LINEAR) return RateTrace(emptyMap(), "trace.linear")
        if (history.doses.any { it.extendedMinutes != 0 }) return RateTrace(emptyMap(), "trace.extended")
        val duration = action.diaHours.value * 60
        val peak = (action.peakMinutes as? Input.Provided)?.value?.toDouble()
        if (action.curve.usesPeak && peak == null) return RateTrace(emptyMap(), "trace.peak_missing")
        val span = (result as IobOutcome.Computed).effectiveActionMinutes
        val doses = history.doses.filter { it.administeredAtEpochMs <= start + minutes * 60000L &&
            (start - it.administeredAtEpochMs) / 60000.0 <= span + 30 }
        return sample(start, request.calculationAtEpochMs, minutes) { at ->
            doses.sumOf {
                val t = (at - it.administeredAtEpochMs) / 60000.0
                // The tabulated curves ignore the peak argument.
                if (t < 0 || t >= span) 0.0 else it.units.value *
                    InsulinCurves.activity(action.curve, t, duration, peak ?: Double.NaN)
            }
        }
    }

    public fun absorption(request: CobRequest, id: String, minutes: Int): RateTrace {
        val result = CandidateCob.calculate(request).outcome
        if (result is CobOutcome.Blocked) return RateTrace(emptyMap(), result.causes.first())
        val entry = (result as CobOutcome.Computed).contributions.singleOrNull { it.entryId == id }
            ?: return RateTrace(emptyMap(), "trace.no_carbs")
        val curve = entry.curve ?: return RateTrace(emptyMap(), entry.linearBecause ?: "trace.linear")
        val start = (request.history as Input.Provided).value.entries.single { it.id == id }.eatenAtEpochMs
        return sample(start, request.calculationAtEpochMs, minutes) { at ->
            val t = (at - start) / 60000.0
            if (t < 0 || t >= curve.durationMinutes) 0.0 else CobCurves.rate(t, curve)
        }
    }
}
