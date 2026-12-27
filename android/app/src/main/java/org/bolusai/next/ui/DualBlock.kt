package org.bolusai.next.ui

import android.content.Context
import android.widget.LinearLayout
import androidx.lifecycle.ViewModel
import org.bolusai.insulin.DualPlan
import org.bolusai.insulin.DualPlanRead
import org.bolusai.insulin.RapidInsulin
import org.bolusai.next.R
import org.bolusai.next.application.BolusDelivery
import org.bolusai.next.doses.ClosableDualPlans
import java.time.ZoneId

/** The local record of dual plans as the activity reads it (ADR 0038). The store is the source of truth. */
internal class DualPlanModel(val store: ClosableDualPlans) : ViewModel() {
    var state: DualPlanRead? = null
        private set
    /** Stable code of the last action that could not be stored, shown until the next one. */
    var rejection: String? = null

    fun load() {
        state = store.read()
    }

    override fun onCleared() = store.close()
}

/** Pure text of dual delivery, testable without views. */
internal object DualText {
    const val CHOICE_TITLE = "Entrega del bolo"
    const val CHOICE_SINGLE = "Todo ahora"
    const val CHOICE_DUAL = "Bolo dual"
    const val CHOICE_HELP = "Bolo dual: una parte ahora y la otra como segunda dosis más tarde."
    const val PANEL_TITLE = "Segunda dosis del bolo dual"
    const val CANCEL = "Cancelar la segunda dosis"
    const val CANCEL_QUESTION = "¿Cancelar la segunda dosis? No se anota ninguna insulina y deja de avisarse."
    const val REMINDER_TITLE = "Hora de la segunda dosis"
    const val CHANNEL_NAME = "Segunda dosis del bolo dual"
    const val CHANNEL_ABOUT = "Aviso cuando llega la hora de la segunda dosis de un bolo dual"

    private fun units(value: Double) = TestCalculationText.units(value)

    /** Lines under the total of a calculation. Empty when everything is given now and nothing was asked. */
    fun delivery(delivery: BolusDelivery?): List<String> = when (delivery) {
        null -> emptyList()
        is BolusDelivery.Single -> delivery.dualUnavailable?.let { listOf("Bolo dual no disponible: ${unavailable(it)}. Todo ahora.") }
            .orEmpty()
        is BolusDelivery.Dual -> listOf("Ahora: ${units(delivery.nowUnits)} U",
            "Después: ${units(delivery.laterUnits)} U a los ${delivery.afterMinutes} min" +
                if (delivery.byPercentage) "" else " (parte de grasa y proteína)")
    }

    /** Why a requested dual delivery could not be planned, in plain words; unknown codes are shown as they are. */
    fun unavailable(code: String): String = when {
        code.endsWith(".not_in_schema") || code.endsWith(".not_configured") || code == "profile.dual.profile_unavailable" ->
            "faltan los ajustes de bolo dual en Ajustes → Cálculo ($code)"
        code == "dual.percent_now.out_of_range" -> "el porcentaje ahora debe estar entre 10 y 90 ($code)"
        code == "dual.after_minutes.out_of_range" -> "los minutos hasta la segunda dosis deben estar entre 15 y 360 ($code)"
        else -> code
    }

    fun registerNote(nowUnits: String, laterUnits: String, afterMinutes: Int) =
        "Bolo dual: se anotan ${DoseHistoryText.units(nowUnits)} U ahora y queda pendiente una segunda dosis de " +
            "${DoseHistoryText.units(laterUnits)} U a los $afterMinutes min."

    fun planned(plan: DualPlan) = "Planificada: ${DoseHistoryText.units(plan.opened.laterUnitsText)} U"

    fun origin(plan: DualPlan, zone: ZoneId) = "Bolo de las ${DoseHistoryText.time(plan.opened.atEpochMs, zone)}: " +
        "${DoseHistoryText.units(plan.opened.upfrontUnitsText)} U puestas, total calculado " +
        "${DoseHistoryText.units(plan.opened.totalUnitsText)} U"

    /** Whole minutes, rounded down, until the planned time or since it. */
    fun timing(plan: DualPlan, atEpochMs: Long): String {
        val remaining = plan.dueAtEpochMs - atEpochMs
        return if (remaining > 0) "Faltan ${(remaining + 59_999) / 60_000} min para la segunda dosis"
        else "Es la hora de la segunda dosis (hace ${-remaining / 60_000} min)"
    }

    fun give(plan: DualPlan) = give(plan.opened.laterUnitsText)

    /** ADR 0064: the button says the amount typed as given, which starts as the planned one. */
    fun give(unitsText: String) = "Poner ${DoseHistoryText.units(unitsText)} U ahora"

    fun giveQuestion(plan: DualPlan) = giveQuestion(plan.opened.laterUnitsText)

    fun giveQuestion(unitsText: String, insulin: RapidInsulin = RapidInsulin.USUAL) =
        "¿Anotar ${DoseHistoryText.units(unitsText)} U de ${InsulinChoice.name(insulin)} como puestas ahora y cerrar el bolo dual?"

    fun rejection(code: String) = if (code.startsWith("dose.given.")) DoseHistoryText.givenCause(code) else rejected(code)

    fun reminderText(laterUnits: String) = "Segunda dosis planificada: ${DoseHistoryText.units(laterUnits)} U. " +
        "Ábrela en Inicio para ponerla o cancelarla."

    fun rejected(code: String) = "No se ha guardado ($code)"

    fun unreadable(code: String) = "Bolos duales no disponibles ($code). Si tenías una segunda dosis pendiente, no se muestra."
}

/** The pending second dose in Inicio (ADR 0038). Builds views only; the activity confirms, notes and closes. */
internal class SecondDoseScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val plan: DualPlan,
    private val atEpochMs: Long,
    private val zone: ZoneId,
    private val rejection: String?,
    /** Receives the amount typed as given (ADR 0064), raw; the activity validates it and confirms. */
    private val give: (String) -> Unit,
    private val cancel: () -> Unit,
    /** The amount typed so far for this plan, or null to start from the planned one. */
    private val typed: String? = null,
    private val typedChanged: (String) -> Unit = {},
    /** ADR 0129: the insulin of the second part, which starts as the one of the first. */
    private val insulin: RapidInsulin = RapidInsulin.USUAL,
    private val insulinChanged: (RapidInsulin) -> Unit = {},
) {
    private val kit = FormKit(context)
    private lateinit var box: LinearLayout

    private fun label(text: String, tag: String, size: Float = 15f, bold: Boolean = false, ink: Int = R.color.primary_text) =
        kit.views.text(box, text, tag, size, bold, ink)

    fun render() {
        val card = Pieces(context).tinted(content, R.color.status_background, R.color.accent, "dual:card")
        // ADR 0126: what is left of the wait as an arc at the side of the words; once it is time, a full one in amber.
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            card.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        val remaining = plan.dueAtEpochMs - atEpochMs
        val whole = plan.opened.afterMinutes * 60_000L
        row.addView(ShareArc(context).show(if (remaining > 0) (remaining.toDouble() / whole).coerceIn(0.0, 1.0) else 1.0,
            if (remaining > 0) R.color.accent else R.color.glucose_near,
            if (remaining > 0) "${(remaining + 59_999) / 60_000}" else "Ya", if (remaining > 0) "min" else null),
            LinearLayout.LayoutParams(kit.dp(88), kit.dp(88)).apply { marginEnd = kit.dp(16) })
        box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            row.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
        kit.views.title(box, DualText.PANEL_TITLE, "dual:title", 16f)
        label(DualText.planned(plan), "dual:planned", 20f, true)
        label(DualText.timing(plan, atEpochMs), "dual:timing", ink = if (remaining > 0) R.color.primary_text else R.color.glucose_near)
        box = card
        rejection?.let { label(DualText.rejection(it), "dual:rejected", ink = R.color.error_text) }
        label(DualText.origin(plan, zone), "dual:origin", 13f, ink = R.color.secondary_text)
        // ADR 0064: what is really given of the second part, prefilled with the planned amount.
        var amount = typed ?: plan.opened.laterUnitsText
        lateinit var button: android.widget.Button
        kit.field(box, DoseHistoryText.GIVEN_HINT, "dual:given_units", amount) { text ->
            amount = text
            typedChanged(text)
            button.text = DualText.give(GivenDose.shown(text))
        }
        InsulinChoice.show(context, box, kit, InsulinChoice.LABEL, null, "dual:insulin", insulin, insulinChanged)
        button = kit.views.primary(box, DualText.give(GivenDose.shown(amount)), "dual:give", true) { give(amount) }
        // ADR 0091: no «Recalcular en Bolo». A new calculation would not know the first part as part of this bolus,
        // and no rule to work the second part out again from current values is approved; the amount is editable above.
        kit.views.danger(box, DualText.CANCEL, "dual:cancel", true, cancel)
    }
}
