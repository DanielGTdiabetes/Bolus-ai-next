package org.bolusai.next.ui

import android.content.Context
import android.graphics.Typeface
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.ViewModel
import org.bolusai.insulin.DualPlan
import org.bolusai.insulin.DualPlanRead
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
    const val CHOICE_DUAL = "Bolo dual: una parte ahora y otra después"
    const val PANEL_TITLE = "Segunda dosis del bolo dual"
    const val CANCEL = "Cancelar la segunda dosis"
    const val RECALCULATE = "Recalcular en Bolo"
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

    fun give(plan: DualPlan) = "Poner ${DoseHistoryText.units(plan.opened.laterUnitsText)} U ahora"

    fun giveQuestion(plan: DualPlan) =
        "¿Anotar ${DoseHistoryText.units(plan.opened.laterUnitsText)} U como puestas ahora y cerrar el bolo dual?"

    fun reminderText(laterUnits: String) = "Segunda dosis planificada: ${DoseHistoryText.units(laterUnits)} U. " +
        "Ábrela en Inicio para ponerla, cancelarla o recalcular."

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
    private val give: () -> Unit,
    private val cancel: () -> Unit,
    private val recalculate: () -> Unit,
) {
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun label(text: String, tag: String, size: Float = 15f, bold: Boolean = false, ink: Int = R.color.primary_text) =
        TextView(context).apply {
            this.text = text
            this.tag = tag
            textSize = size
            setTextColor(context.getColor(ink))
            if (bold) setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
            content.addView(this)
        }

    private fun button(text: String, tag: String, run: () -> Unit) = Button(context).apply {
        this.text = text
        this.tag = tag
        isAllCaps = false
        setOnClickListener { run() }
        content.addView(this, LinearLayout.LayoutParams(-1, -2))
    }

    fun render() {
        label(DualText.PANEL_TITLE, "dual:title", 20f, true)
        rejection?.let { label(DualText.rejected(it), "dual:rejected", ink = R.color.error_text) }
        label(DualText.timing(plan, atEpochMs), "dual:timing", 17f, true)
        label(DualText.planned(plan), "dual:planned")
        label(DualText.origin(plan, zone), "dual:origin", 13f, ink = R.color.secondary_text)
        button(DualText.give(plan), "dual:give", give)
        button(DualText.RECALCULATE, "dual:recalculate", recalculate)
        button(DualText.CANCEL, "dual:cancel", cancel)
    }
}
