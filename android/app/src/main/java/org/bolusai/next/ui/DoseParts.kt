package org.bolusai.next.ui

import org.bolusai.engine.candidate.CandidateResult
import org.bolusai.engine.candidate.CandidateStep
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.next.R
import kotlin.math.abs

/**
 * ADR 0126: the two parts of a total as the engine left them in its steps, for the bar of the result. It adds nothing:
 * [meal] is the meal step, [correction] what the IOB step kept of the correction, [offsetByIob] what the IOB took from it
 * and [lowered] what a low glucose takes from the meal (zero or less). Null when a step it needs is blocked.
 */
internal data class DoseParts(val meal: Double, val correction: Double, val offsetByIob: Double, val lowered: Double) {
    /** Each part with its amount; a part of zero is not listed. */
    fun lines(): List<Pair<String, Int>> = listOfNotNull(
        meal.takeIf { it > 0 }?.let { "${TestCalculationText.units(it)} U por la comida" to R.color.carbs_text },
        correction.takeIf { it > 0 }?.let { "${TestCalculationText.units(it)} U por la glucosa" to R.color.accent },
        lowered.takeIf { it < 0 }?.let { "−${TestCalculationText.units(-it)} U por la glucosa" to R.color.accent })

    fun notes(total: Double): List<String> = listOfNotNull(
        offsetByIob.takeIf { it > 0 }?.let {
            "Corrección de ${TestCalculationText.units(correction + it)} U menos ${TestCalculationText.units(it)} U de IOB."
        },
        // The rounding step, the exercise or a limit came after: the breakdown says which.
        "El total ya lleva el redondeo, el ejercicio y los límites de tus ajustes.".takeIf { abs(meal + correction + lowered - total) > 1e-6 })

    companion object {
        fun of(result: CandidateResult): DoseParts? {
            fun step(step: CandidateStep) = result.steps.firstOrNull { it.step == step }?.outcome as? StepOutcome.Computed
            val meal = step(CandidateStep.MEAL) ?: return null
            val iob = step(CandidateStep.IOB) ?: return null
            fun fact(key: String) = iob.facts.firstOrNull { it.key == key }?.value
            // With the fat and protein of a dual bolus the total has a third part, told in the delivery lines.
            if ((step(CandidateStep.EXTENDED)?.units ?: 0.0) > 0.0) return null
            return DoseParts(meal.units, fact("correction_after_iob_u") ?: return null,
                fact("iob_applied_to_correction_u") ?: return null, fact("low_glucose_adjustment_u") ?: return null)
        }
    }
}
