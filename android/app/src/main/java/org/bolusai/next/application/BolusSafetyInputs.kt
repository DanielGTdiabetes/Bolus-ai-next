package org.bolusai.next.application

import org.bolusai.dexcomg7.DexcomReadingValidity
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.engine.alerts.AlertGlucose
import org.bolusai.engine.alerts.AlertReading
import org.bolusai.engine.alerts.CandidateGlucoseAlertRules
import org.bolusai.engine.candidate.CandidateRequest
import org.bolusai.engine.candidate.CandidateResult
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.safety.BolusSafety
import org.bolusai.engine.safety.BolusSafetyRequest
import org.bolusai.engine.safety.BolusSafetyWarnings
import org.bolusai.next.alerts.GlucoseAlertInputs

/**
 * What Bolo's safety warnings read (ADR 0087): the stored Dexcom readings as the glucose alerts read them, and the
 * approved validity of a current Dexcom reading. Nothing is filled in; the engine decides and states every cause.
 */
internal object BolusSafetyInputs {
    /**
     * The readings read for the warnings: the window the glucose alerts read. Longer than the 30 minutes of the slope, so
     * a gap before the latest reading is told apart from having no readings at all. Technical, not clinical.
     */
    const val READINGS_WINDOW_MS: Long = CandidateGlucoseAlertRules.WINDOW_MS

    /** The readings of [chart] as the alerts take them, or the cause they cannot be read. */
    fun readings(chart: GlucoseChartPresentation): Input<List<AlertReading>> =
        when (val glucose = GlucoseAlertInputs.glucose(chart)) {
            is AlertGlucose.Unavailable -> Input.Unavailable(glucose.cause)
            is AlertGlucose.Readings -> Input.Provided(glucose.readings)
        }

    /**
     * The warnings at [nowEpochMs] for the result on screen ([request] and [result], null without one). Called on every
     * repaint of Bolo, also from its tick (ADR 0084), so they always belong to the instant painted.
     */
    fun evaluate(nowEpochMs: Long, chart: GlucoseChartPresentation, request: CandidateRequest?, result: CandidateResult?):
        BolusSafetyWarnings = BolusSafety.evaluate(
            BolusSafetyRequest(nowEpochMs, readings(chart), DexcomReadingValidity.MAX_AGE_MS), request, result)
}
