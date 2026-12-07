package org.bolusai.next.ui

import org.bolusai.engine.cob.CarbContribution
import org.bolusai.engine.cob.CobModel
import org.bolusai.engine.cob.CobOutcome
import org.bolusai.engine.cob.CobResult
import org.bolusai.meallog.MealLogRead
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Diagnóstico lines of the COB (ADR 0095): which model Inicio and the charts use, and per meal still being absorbed
 * its curve, or why it goes on the 4 h line. Technical lines only: Inicio and the chart show the figure.
 */
internal object CobDiagnosticText {
    const val TITLE = "Hidratos por absorber (COB)"
    private val clock = DateTimeFormatter.ofPattern("HH:mm")

    fun lines(result: CobResult, meals: MealLogRead?, zone: ZoneId): List<String> = buildList {
        add(if (result.model == CobModel.CARB_CURVES) "Modelo: curva según la comida (fibra, grasa y proteína)"
            else "Modelo: línea recta de 4 h")
        when (val outcome = result.outcome) {
            is CobOutcome.Blocked -> add("Sin dato: ${HomeSummaryText.cobCause(outcome.causes.first(), meals)}")
            is CobOutcome.Computed -> {
                val active = outcome.contributions.filter { it.remainingGrams > 0.0 }
                if (active.isEmpty()) add("Ninguna comida por absorber")
                active.forEach { add(meal(it, result.model, meals, zone)) }
            }
        }
        add("Reglas ${result.ruleSetId} · ref. ${result.legacySha.take(12)} · huella ${result.inputFingerprintSha256.take(12)}")
    }

    private fun meal(c: CarbContribution, model: CobModel, meals: MealLogRead?, zone: ZoneId): String {
        val head = "${clock.format(Instant.ofEpochMilli(atOf(c, meals) ?: 0L).atZone(zone))} · ${grams(c.grams)} g · " +
            "quedan ${grams(c.remainingGrams)} g"
        val curve = c.curve
        return when {
            curve != null -> "$head · curva: rápida ${decimal(curve.fastFraction * 100)} %, picos " +
                "${decimal(curve.fastPeakMinutes)} y ${decimal(curve.slowPeakMinutes)} min, dura ${decimal(curve.durationMinutes)} min"
            model == CobModel.CARB_CURVES -> "$head · recta de 4 h: sin anotar ${missing(c.entryId, meals)}"
            else -> "$head · recta de 4 h"
        }
    }

    private fun atOf(c: CarbContribution, meals: MealLogRead?): Long? =
        (meals as? MealLogRead.Available)?.state?.meals?.firstOrNull { it.eventId == c.entryId }?.takenAtEpochMs

    /** The nutrients the meal did not note, in words; the engine only knows that one is missing. */
    private fun missing(id: String, meals: MealLogRead?): String {
        val meal = (meals as? MealLogRead.Available)?.state?.meals?.firstOrNull { it.eventId == id }
            ?: return "fibra, grasa o proteína"
        return listOfNotNull("fibra".takeIf { meal.fiberText == null }, "grasa".takeIf { meal.fatText == null },
            "proteína".takeIf { meal.proteinText == null }).joinToString(", ").ifEmpty { "fibra, grasa o proteína" }
    }

    private fun grams(value: Double) = decimal(value)

    private fun decimal(value: Double): String =
        BigDecimal(value).setScale(1, RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString().replace('.', ',')
}
