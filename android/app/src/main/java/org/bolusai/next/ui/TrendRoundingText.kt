package org.bolusai.next.ui

import org.bolusai.engine.candidate.CandidateResult
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.engine.candidate.TrendRoundingCodes
import org.bolusai.engine.candidate.TrendRoundingOutcome

/**
 * What Bolo says about the rounding by the sensor arrow (ADR 0090). Presentation only: the decision is the engine's.
 * When the arrow changed the dose, one short line goes under the result; why it did or did not goes in the folded
 * details. With the rounding off nothing is said anywhere.
 */
internal object TrendRoundingText {
    private fun units(value: Double) = TestCalculationText.units(value)

    /** Under the result, only when the arrow moved the dose and the total was computed. */
    fun resultLine(result: CandidateResult): String? {
        val outcome = result.trendRounding ?: return null
        if (!outcome.applied || result.total !is StepOutcome.Computed) return null
        val trend = outcome.trend ?: return null
        val way = if (outcome.decision == TrendRoundingCodes.APPLIED_UP) "arriba" else "abajo"
        return "Redondeado hacia $way por la flecha ${TrendArrows.glyph(trend)}: " +
            "${units(outcome.appliedUnits)} U en vez de ${units(outcome.nearestUnits)} U"
    }

    /** The folded details: what the arrow decided and why, with its stable code. Empty with the rounding off. */
    fun detailLines(result: CandidateResult): List<String> {
        val outcome = result.trendRounding ?: return emptyList()
        return listOf("Redondeo según la flecha: ${decision(outcome)}", "Código: ${outcome.decision}" +
            (outcome.cause?.let { " · $it" } ?: ""))
    }

    private fun decision(o: TrendRoundingOutcome): String {
        val arrow = o.trend?.let { "${TrendArrows.glyph(it)} (${TrendArrows.words(it)})" }
        return when (o.decision) {
            TrendRoundingCodes.APPLIED_UP -> "hacia arriba por la flecha $arrow, ${units(o.appliedUnits)} U en vez de ${units(o.nearestUnits)} U."
            TrendRoundingCodes.APPLIED_DOWN -> "hacia abajo por la flecha $arrow, ${units(o.appliedUnits)} U en vez de ${units(o.nearestUnits)} U."
            TrendRoundingCodes.SAME_AS_NEAREST -> "la flecha $arrow lleva al mismo paso que el redondeo normal, ${units(o.appliedUnits)} U."
            TrendRoundingCodes.FLAT -> "flecha estable $arrow, redondeo normal."
            TrendRoundingCodes.RISING_BELOW_GUARD -> "flecha $arrow con la glucosa por debajo de 100 mg/dL, redondeo normal."
            TrendRoundingCodes.CHANGE_ABOVE_MAX -> "con la flecha $arrow serían ${o.proposedUnits?.let(::units)} U, más lejos que el cambio " +
                "máximo de ${o.maxChangeUnits?.let(::units)} U; redondeo normal."
            TrendRoundingCodes.ALCOHOL_MODE -> "modo alcohol activo, redondeo normal."
            TrendRoundingCodes.MEAL_ADDITION -> "añadido a una comida, redondeo normal."
            TrendRoundingCodes.TREND_UNAVAILABLE -> "${noArrow(o.cause)}, redondeo normal."
            TrendRoundingCodes.GLUCOSE_UNAVAILABLE -> "sin una glucosa en mg/dL que comprobar, redondeo normal."
            TrendRoundingCodes.SETTINGS_UNAVAILABLE -> "el cambio máximo de Ajustes no está configurado o no es válido, redondeo normal."
            else -> "redondeo normal."
        }
    }

    private fun noArrow(cause: String?): String = when (cause) {
        "trend.manual_entry" -> "glucosa escrita a mano, sin flecha"
        "trend.reading_unavailable" -> "sin lectura del sensor en uso, sin flecha"
        "trend.reading_changed" -> "la lectura del sensor cambió, sin flecha"
        "trend.no_direction" -> "el sensor no da dirección"
        "trend.unrecognized" -> "flecha del sensor no reconocida"
        else -> "sin flecha"
    }
}
