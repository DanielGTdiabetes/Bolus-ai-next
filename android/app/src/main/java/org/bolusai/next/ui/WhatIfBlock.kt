package org.bolusai.next.ui

import org.bolusai.engine.candidate.CandidateRequest
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.forecast.ActivityLane
import org.bolusai.engine.forecast.Hypothetical
import org.bolusai.engine.forecast.HypotheticalActivity
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealLogRead
import org.bolusai.next.application.BolusDelivery
import java.time.ZoneId

/**
 * Pure text of the lane «Con este bolo» of Bolo (ADR 0068), testable without views: the lane of ADR 0040 with the
 * calculation's dose and meal added at this instant, computed by the single engine. «¿Y si…?» is gone (ADR 0080). They are insulin
 * and carbohydrates still to act, never a glucose forecast, and they enter no dose.
 */
internal object WhatIfText {
    const val WITH_BOLUS_TITLE = "Con este bolo"
    const val NOT_A_FORECAST = "Es la insulina y los hidratos que quedarían por actuar, no una predicción de glucosa."
    const val NOTHING_ADDED = "Este cálculo no añade insulina ni hidratos: es lo ya anotado."

    /** The proposed dose has more decimals than a dose can be written with: it is unknown, never rounded here. */
    const val DOSE_NOT_REPRESENTABLE = "lane.hypothetical_dose.not_representable"

    /**
     * What a calculation of Bolo would add if its dose were given and its meal eaten now. Of a dual delivery only the
     * part given now is insulin given (ADR 0038); the planned second dose enters when it is noted. Carbohydrates the
     * calculation did not know stay unknown, never none.
     */
    fun fromBolus(request: CandidateRequest, delivery: BolusDelivery, ownPeakMinutes: Int? = null): HypotheticalActivity {
        val now = when (delivery) {
            is BolusDelivery.Single -> delivery.units
            is BolusDelivery.Dual -> delivery.nowUnits
        }
        val insulin = if (now == 0.0) Hypothetical.Amount(Quantity("0"))
        else DoseHistoryText.totalUnits(now)?.let { Hypothetical.Amount(Quantity(it)) }
            ?: Hypothetical.Unknown(DOSE_NOT_REPRESENTABLE)
        val carbs = when (val value = request.carbs) {
            is Input.Provided -> Hypothetical.Amount(value.value.grams)
            is Input.Unavailable -> Hypothetical.Unknown(value.cause)
        }
        return HypotheticalActivity(insulin, carbs, ownPeakMinutes)
    }

    /** The card «Con este bolo» of Bolo, for the [lane] of [fromBolus]. */
    fun withBolus(lane: ActivityLane, delivery: BolusDelivery, doses: LedgerRead?, meals: MealLogRead?, zone: ZoneId):
        ActivityLaneData {
        val second = (delivery as? BolusDelivery.Dual)?.let {
            "La segunda dosis del bolo dual (${TestCalculationText.units(it.laterUnits)} U a los ${it.afterMinutes} min) no " +
                "está puesta: no se cuenta hasta que se anote."
        }
        return card(WITH_BOLUS_TITLE, lane, doses, meals, zone, added(lane, " de este bolo", " de esta comida") ?: NOTHING_ADDED,
            second)
    }

    private fun card(title: String, lane: ActivityLane, doses: LedgerRead?, meals: MealLogRead?, zone: ZoneId, added: String,
                     second: String?): ActivityLaneData {
        val (plot, lines) = ActivityLaneBlock.compose(lane, zone,
            { if (it == DOSE_NOT_REPRESENTABLE) "la dosis de este cálculo no se puede escribir con tres decimales ($it)"
                else HomeSummaryText.cause(it, doses) },
            { if (it.startsWith("meal.")) TestCalculationText.cause(it).replaceFirstChar { first -> first.lowercase() }
                else HomeSummaryText.cobCause(it, meals) })
        return ActivityLaneData(title, plot, lines + listOfNotNull(added, second, NOT_A_FORECAST))
    }

    /** What the lane adds to the logged history, in words; null when it adds nothing known. */
    private fun added(lane: ActivityLane, insulinOf: String, carbsOf: String): String? {
        val activity = lane.hypothetical ?: return null
        val parts = listOfNotNull(positive(activity.insulin)?.let { "${comma(it)} U$insulinOf" },
            positive(activity.carbs)?.let { "${comma(it)} g$carbsOf" })
        return if (parts.isEmpty()) null else "Lo ya anotado más ${parts.joinToString(" y ")}, contados desde ahora."
    }

    private fun positive(added: Hypothetical): Quantity? = (added as? Hypothetical.Amount)?.quantity?.takeIf { it.value != 0.0 }

    private fun comma(quantity: Quantity) = quantity.text.replace('.', ',')
}
