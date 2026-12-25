package org.bolusai.next.ui

import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.iob.CandidateIob
import org.bolusai.engine.iob.DoseHistory
import org.bolusai.engine.iob.InsulinDose
import org.bolusai.engine.iob.IobOutcome
import org.bolusai.engine.iob.IobRequest
import org.bolusai.next.application.TestCalculation
import org.bolusai.profile.ProfileGateState

/**
 * ADR 0126: the shape of the saved insulin action for the drawing of Ajustes → Cálculo. It asks the one IOB engine what
 * is left of a dose of one unit along its own duration; nothing is worked out here, nothing is stored and no figure of
 * it is shown. Without a valid action there is no curve.
 */
internal object ActionCurve {
    private const val STEPS = 60
    private const val HOUR_MS = 3_600_000.0

    fun of(profile: ProfileGateState?): List<ChartDot> {
        val action = TestCalculation.insulinAction(profile)
        val hours = (action as? Input.Provided)?.value?.diaHours?.text?.toDoubleOrNull() ?: return emptyList()
        val span = (hours * HOUR_MS).toLong()
        if (span <= 0) return emptyList()
        val start = span
        val history = Input.Provided(DoseHistory("action-curve", 0, start + span, 0, listOf(InsulinDose("one", start, Quantity("1"), 0))))
        return (0..STEPS).map { step ->
            val at = start + span * step / STEPS
            val outcome = CandidateIob.calculate(IobRequest(at, action, history)).outcome as? IobOutcome.Computed ?: return emptyList()
            ChartDot(step / STEPS.toFloat(), outcome.units.toFloat())
        }
    }
}
