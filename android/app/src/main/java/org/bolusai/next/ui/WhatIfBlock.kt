package org.bolusai.next.ui

import android.content.Context
import android.widget.LinearLayout
import androidx.lifecycle.ViewModel
import org.bolusai.engine.candidate.CandidateRequest
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.forecast.ActivityLane
import org.bolusai.engine.forecast.Hypothetical
import org.bolusai.engine.forecast.HypotheticalActivity
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealLogRead
import org.bolusai.next.R
import org.bolusai.next.application.BolusDelivery
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs
import java.time.ZoneId

/**
 * The form «¿Y si…?» of Predicción (ADR 0068), in memory only. [asked] is what the lane under the form was drawn for:
 * null until the user asks and again after any edit, so a lane never stays next to amounts it was not drawn for.
 * Nothing here is stored, noted as a dose or a meal, or read by any calculation.
 */
internal class WhatIfModel : ViewModel() {
    var carbs: String = ""
    var insulin: String = ""
    var asked: WhatIfAsked? = null

    fun reset() {
        carbs = ""
        insulin = ""
        asked = null
    }
}

/** The typed amounts of one question, as they were when it was asked. */
internal data class WhatIfAsked(val carbs: String, val insulin: String)

/** What the typed amounts of «¿Y si…?» mean. */
internal sealed interface WhatIfInput {
    /** At least one amount above zero; a blank field or a typed zero adds nothing. */
    data class Ready(val activity: HypotheticalActivity) : WhatIfInput

    /** A field is not a usable amount: nothing is drawn and each cause is said. */
    data class Rejected(val causes: List<String>) : WhatIfInput

    /** Both fields are blank or zero: there is nothing to add. */
    data object Empty : WhatIfInput
}

/**
 * Pure text of the two lanes of ADR 0068, testable without views: «Con este bolo» in Bolo and «¿Y si…?» in Predicción.
 * Both are the lane of ADR 0040 with something added at this instant, computed by the single engine. They are insulin
 * and carbohydrates still to act, never a glucose forecast, and they enter no dose.
 */
internal object WhatIfText {
    const val WITH_BOLUS_TITLE = "Con este bolo"
    const val TITLE = "¿Y si…?"
    const val RESULT_TITLE = "Lo que quedaría por actuar"
    const val HELP = "Escribe hidratos, insulina o las dos cosas para ver lo que quedaría por actuar si los añadieras " +
        "ahora a lo ya anotado. Un campo en blanco no añade nada. No se guarda ni se anota nada."
    const val CARBS = "Hidratos (g)"
    const val INSULIN = "Insulina (U)"
    const val SHOW = "Ver cómo quedaría"
    const val NOT_A_FORECAST = "Es la insulina y los hidratos que quedarían por actuar, no una predicción de glucosa."
    const val EMPTY = "Nada que añadir: escribe hidratos, insulina o las dos cosas."
    const val NOTHING_ADDED = "Este cálculo no añade insulina ni hidratos: es lo ya anotado."

    /** The proposed dose has more decimals than a dose can be written with: it is unknown, never rounded here. */
    const val DOSE_NOT_REPRESENTABLE = "lane.hypothetical_dose.not_representable"

    fun parse(carbs: String, insulin: String): WhatIfInput {
        val causes = mutableListOf<String>()
        fun amount(text: String, name: String, plural: Boolean): Hypothetical = when (val parsed = DecimalInputs.parse(text)) {
            DecimalInput.Blank -> Hypothetical.None
            is DecimalInput.Valid -> Hypothetical.Amount(Quantity(parsed.value.text))
            is DecimalInput.Invalid -> {
                val negative = text.trim().let { it.startsWith("-") || it.startsWith("−") }
                causes += if (negative) "$name no ${if (plural) "pueden ser negativos" else "puede ser negativa"}"
                else "$name no ${if (plural) "son" else "es"} un número válido"
                Hypothetical.None
            }
        }
        val grams = amount(carbs, "Los hidratos", true)
        val activity = HypotheticalActivity(amount(insulin, "La insulina", false), grams)
        return when {
            causes.isNotEmpty() -> WhatIfInput.Rejected(causes)
            positive(activity.insulin) == null && positive(activity.carbs) == null -> WhatIfInput.Empty
            else -> WhatIfInput.Ready(activity)
        }
    }

    /**
     * What a calculation of Bolo would add if its dose were given and its meal eaten now. Of a dual delivery only the
     * part given now is insulin given (ADR 0038); the planned second dose enters when it is noted. Carbohydrates the
     * calculation did not know stay unknown, never none.
     */
    fun fromBolus(request: CandidateRequest, delivery: BolusDelivery): HypotheticalActivity {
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
        return HypotheticalActivity(insulin, carbs)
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

    /** The card under the form of «¿Y si…?», for the [lane] of a [WhatIfInput.Ready]. */
    fun whatIf(lane: ActivityLane, doses: LedgerRead?, meals: MealLogRead?, zone: ZoneId): ActivityLaneData =
        card(RESULT_TITLE, lane, doses, meals, zone, added(lane, "", "") ?: EMPTY, null)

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

/**
 * The form «¿Y si…?» and what it was asked. Builds views only: [lane] runs the single engine and [draw] draws the lane
 * card. Editing a field removes the lane drawn for the previous amounts.
 */
internal class WhatIfScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: WhatIfModel,
    private val lane: (HypotheticalActivity) -> ActivityLaneData,
    private val draw: (ActivityLaneData, LinearLayout) -> Unit,
    private val changed: () -> Unit,
) {
    fun render() {
        val kit = FormKit(context)
        val card = kit.card(content, WhatIfText.TITLE, "what_if")
        kit.views.help(card, WhatIfText.HELP, "what_if:help")
        val result = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "what_if:result"
        }
        fun edited() {
            model.asked = null
            result.removeAllViews()
        }
        val row = kit.columns(card)
        kit.field(kit.cell(row), WhatIfText.CARBS, "what_if:carbs", model.carbs) {
            if (it != model.carbs) { model.carbs = it; edited() }
        }
        kit.field(kit.cell(row), WhatIfText.INSULIN, "what_if:insulin", model.insulin) {
            if (it != model.insulin) { model.insulin = it; edited() }
        }
        kit.views.primary(card, WhatIfText.SHOW, "what_if:show", true) {
            model.asked = WhatIfAsked(model.carbs, model.insulin)
            changed()
        }
        content.addView(result, LinearLayout.LayoutParams(-1, -2))
        val asked = model.asked ?: return
        when (val input = WhatIfText.parse(asked.carbs, asked.insulin)) {
            is WhatIfInput.Ready -> draw(lane(input.activity), result)
            is WhatIfInput.Rejected -> kit.views.card(result, "what_if:rejected").also { box ->
                input.causes.forEachIndexed { index, cause ->
                    kit.views.text(box, cause, "what_if:cause:$index", 15f, false, R.color.error_text)
                }
            }
            WhatIfInput.Empty -> kit.views.card(result, "what_if:rejected").also { box ->
                kit.views.text(box, WhatIfText.EMPTY, "what_if:cause:0", 15f, false, R.color.secondary_text)
            }
        }
    }
}
