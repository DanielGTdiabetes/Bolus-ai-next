package org.bolusai.next.ui

import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.widget.LinearLayout
import androidx.lifecycle.ViewModel
import org.bolusai.engine.candidate.CandidateResult
import org.bolusai.engine.candidate.CandidateStep
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.engine.safety.HypoGuide
import org.bolusai.next.R
import org.bolusai.next.application.EmergencyCalculation
import org.bolusai.next.application.EmergencyField
import org.bolusai.next.application.EmergencyOutcome
import org.bolusai.next.application.EntryChecks
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.rescue.RescueText

/**
 * What was typed in «Calculadora de emergencia» (ADR 0125). In memory only. Glucose, carbohydrates and IOB belong to
 * one moment: they are dropped together when the glucose expires, so an old IOB never meets a new glucose.
 */
internal class EmergencyModel : ViewModel() {
    private val typed = mutableMapOf<EmergencyField, String>()
    var glucoseEnteredAtEpochMs: Long? = null
        private set
    /** The typed values were dropped because the glucose expired; said until something is typed again. */
    var expired = false
        private set

    fun type(field: EmergencyField, text: String, atEpochMs: Long) {
        typed[field] = text
        if (field == EmergencyField.GLUCOSE) glucoseEnteredAtEpochMs = atEpochMs.takeIf { text.isNotBlank() }
        expired = false
    }

    /** The text of each field: what was typed, also blank, or else what the settings propose. */
    fun values(proposed: Map<EmergencyField, String>): Map<EmergencyField, String> =
        EmergencyField.entries.associateWith { typed[it] ?: proposed[it].orEmpty() }

    /** «Limpiar datos»: the ratios and limits stay, as in `bolus_ai`. */
    fun clear() {
        EmergencyField.entries.filterNot { it.fromSettings }.forEach(typed::remove)
        glucoseEnteredAtEpochMs = null
        expired = false
    }

    fun dropExpired(atEpochMs: Long): Boolean {
        val enteredAt = glucoseEnteredAtEpochMs ?: return false
        if (!EmergencyCalculation.glucoseExpired(enteredAt, atEpochMs)) return false
        clear()
        expired = true
        return true
    }
}

/** Words of the emergency calculator, testable without views. */
internal object EmergencyText {
    fun name(field: EmergencyField): String = when (field) {
        EmergencyField.GLUCOSE -> "Glucosa (mg/dL)"
        EmergencyField.CARBS -> "Hidratos nuevos (g)"
        EmergencyField.IOB -> "IOB (U)"
        EmergencyField.CARB_RATIO -> "Ratio (g/U)"
        EmergencyField.SENSITIVITY -> "ISF (mg/dL por U)"
        EmergencyField.TARGET -> "Objetivo (mg/dL)"
        EmergencyField.MAX_BOLUS -> "Bolo máximo (U)"
        EmergencyField.ROUND_STEP -> "Redondeo (U)"
        EmergencyField.MAX_CORRECTION -> "Corrección máxima (U)"
        EmergencyField.MAX_IOB -> "IOB máximo (U, 0 sin límite)"
    }

    private fun short(field: EmergencyField) = name(field).substringBefore(" (")

    const val EXPIRED = "La glucosa se escribió hace más de 10 minutos. Vuelve a escribir glucosa, hidratos e IOB."

    /** Why there is no total; null when there is one. */
    fun cause(outcome: EmergencyOutcome): String? = when (outcome) {
        is EmergencyOutcome.Incomplete -> "Falta: ${outcome.missing.joinToString(", ") { short(it) }}"
        is EmergencyOutcome.Invalid -> outcome.fields.joinToString("\n") { field ->
            val min = field.min
            val max = field.max
            if (min == null || max == null) "${short(field)}: no es un número válido"
            else "${short(field)}: tiene que ser un número entre ${number(min)} y ${number(max)}"
        }
        EmergencyOutcome.GlucoseExpired -> EXPIRED
        is EmergencyOutcome.Calculated -> (outcome.result.total as? StepOutcome.Blocked)?.let {
            TestCalculationText.blockedCauses(outcome.result).joinToString("\n")
        }
    }

    private fun number(value: java.math.BigDecimal) = value.toPlainString().replace('.', ',')

    fun total(result: CandidateResult): String? =
        (result.total as? StepOutcome.Computed)?.let { "${TestCalculationText.units(it.units)} U" }

    private fun fact(result: CandidateResult, step: CandidateStep, key: String): Double? =
        (result.step(step) as? StepOutcome.Computed)?.facts?.firstOrNull { it.key == key }?.value

    /** The breakdown of the engine as name and value; no figure is worked out here. */
    fun breakdown(result: CandidateResult): List<Pair<String, String>> {
        fun units(value: Double?) = value?.let { "${TestCalculationText.units(it)} U" }
        return listOf(
            "Comida" to units((result.step(CandidateStep.MEAL) as? StepOutcome.Computed)?.units),
            "Corrección" to units((result.step(CandidateStep.CORRECTION) as? StepOutcome.Computed)?.units),
            "IOB restado a la corrección" to units(fact(result, CandidateStep.IOB, "iob_applied_to_correction_u")),
            "Antes de redondear" to units(fact(result, CandidateStep.ROUNDING, "unrounded_u")),
        ).mapNotNull { (name, value) -> value?.let { name to it } }
    }

    /** What cut the total or needs a second look. */
    fun notices(outcome: EmergencyOutcome.Calculated): List<String> {
        val result = outcome.result
        fun limited(step: CandidateStep) = fact(result, step, "limited") == 1.0
        return listOfNotNull(
            "Sin insulina: la glucosa está por debajo de 70 mg/dL".takeIf {
                fact(result, CandidateStep.HYPO_STOP, "applied") == 1.0 },
            "Corrección limitada por la corrección máxima".takeIf { limited(CandidateStep.CORRECTION_LIMIT) },
            "Limitado por el IOB máximo".takeIf { limited(CandidateStep.IOB_CEILING) },
            "Limitado por el bolo máximo".takeIf { limited(CandidateStep.MAX_BOLUS) },
            EntryChecks.doseQuestion(outcome.request, result)?.let {
                "Son más de ${EntryChecks.DOSE_ABOVE_U.toPlainString()} U: comprueba lo que has escrito" },
        )
    }
}

/**
 * «Calculadora de emergencia» (ADR 0125): the result follows what is typed, as in `bolus_ai`, with no button to press.
 * Nothing is stored, noted or sent. Builds views only; the single engine does the calculation.
 */
internal class EmergencyScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: EmergencyModel,
    proposed: Map<EmergencyField, String>,
    private val now: () -> Long,
    private val changed: () -> Unit,
    private val rescue: () -> Unit,
) {
    private val kit = FormKit(context)
    private val views = kit.views
    private val pieces = Pieces(context)
    init { model.dropExpired(now()) }
    /** The texts on screen: the calculation reads these, never settings that changed behind them. */
    private val shown = model.values(proposed).toMutableMap()
    private lateinit var result: LinearLayout

    fun render() {
        views.help(content, context.getString(R.string.manual_detail), "emergency:help")
        val now = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "emergency:now"
            content.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(4); bottomMargin = kit.dp(10) })
        }
        row(now, EmergencyField.GLUCOSE, EmergencyField.CARBS)
        field(now, EmergencyField.IOB)
        views.help(now, context.getString(R.string.emergency_iob_help))
        // Right under what is typed each time; the ratios, already filled as a rule, go below.
        result = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "emergency:result"
            content.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        val settings = kit.card(content, context.getString(R.string.emergency_settings), "emergency:settings")
        row(settings, EmergencyField.CARB_RATIO, EmergencyField.SENSITIVITY)
        row(settings, EmergencyField.TARGET, EmergencyField.ROUND_STEP)
        row(settings, EmergencyField.MAX_BOLUS, EmergencyField.MAX_CORRECTION)
        field(settings, EmergencyField.MAX_IOB)
        views.secondary(content, context.getString(R.string.emergency_clear), "emergency:clear", true) {
            model.clear()
            changed()
        }
        refresh()
    }

    private fun row(parent: LinearLayout, first: EmergencyField, second: EmergencyField) {
        val columns = kit.columns(parent)
        field(kit.cell(columns), first)
        field(kit.cell(columns), second)
    }

    private fun field(parent: LinearLayout, field: EmergencyField) {
        kit.field(parent, EmergencyText.name(field), "emergency:${field.code}", shown[field].orEmpty()) { text ->
            shown[field] = text
            model.type(field, text, now())
            refresh()
        }.apply {
            // ADR 0126: the three figures typed each time are larger than the ones already filled.
            if (!field.fromSettings) {
                textSize = 22f
                setTypeface(typeface, Typeface.BOLD)
                minimumHeight = kit.dp(60)
            }
        }
    }

    /** Only the result is drawn again, so the field being typed keeps its focus. */
    private fun refresh() {
        result.removeCallbacks(expiry)
        result.removeAllViews()
        val at = now()
        val outcome = EmergencyCalculation.evaluate(at, shown, model.glucoseEnteredAtEpochMs)
        val calculated = outcome as? EmergencyOutcome.Calculated
        val total = calculated?.let { EmergencyText.total(it.result) }
        val guide = EmergencyCalculation.hypoGuide(shown[EmergencyField.GLUCOSE].orEmpty(), outcome is EmergencyOutcome.Incomplete)
        // ADR 0126: red with a low glucose, amber while there is no total; the words say it in every case.
        val card = when {
            guide != null -> pieces.tinted(result, R.color.danger_surface, R.color.danger_border, "emergency:total_card")
            total == null -> pieces.tinted(result, R.color.non_authoritative_background, R.color.notice_border, "emergency:total_card")
            else -> pieces.tinted(result, R.color.status_background, R.color.accent, "emergency:total_card")
        }
        if (calculated != null && total != null) {
            val head = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                card.addView(this, LinearLayout.LayoutParams(-1, -2))
            }
            val figure = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                head.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
            }
            views.help(figure, context.getString(R.string.emergency_total))
            views.text(figure, total, "emergency:total", 34f, bold = true).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                Pieces.figure(this, 60f, 24f)
            }
            head.addView(DuoIcon.tile(context, if (guide != null) R.drawable.ic_thermo else R.drawable.ic_calculator,
                if (guide != null) DuoTone.RED else DuoTone.BLUE, 56), LinearLayout.LayoutParams(kit.dp(56), kit.dp(56)))
            DoseParts.of(calculated.result)?.takeIf { it.lowered == 0.0 && it.meal + it.correction > 0 }?.let { parts ->
                pieces.drawing(card, PartsBar(context, 8f).show(listOf(Part(parts.meal, R.color.carbs_fill) to false,
                    Part(parts.correction, R.color.accent) to false)), 18)
            }
            EmergencyText.notices(calculated).forEachIndexed { index, line ->
                views.text(card, line, "emergency:notice:$index", 16f, bold = true).accessibilityLiveRegion =
                    View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            EmergencyText.breakdown(calculated.result).forEachIndexed { index, (name, value) ->
                if (index > 0) views.divider(card)
                views.row(card, name, value)
            }
        } else {
            val cause = if (model.expired) EmergencyText.EXPIRED else checkNotNull(EmergencyText.cause(outcome))
            views.text(card, cause, "emergency:cause", 17f, bold = true, ink = R.color.non_authoritative_text)
        }
        guide?.let {
            BolusSafetyText.hypoGuide(it).forEachIndexed { index, line ->
                val first = it == HypoGuide.LEVEL_2 && index == 0
                views.text(card, line, "emergency:hypo_guide:$index", if (first) 18f else 16f, bold = first)
            }
            views.primary(card, RescueText.TITLE, "emergency:rescue", true, rescue)
        }
        model.glucoseEnteredAtEpochMs?.let {
            result.postDelayed(expiry, (it + TestCalculation.MANUAL_GLUCOSE_MAX_AGE_MS - at + 1).coerceAtLeast(1_000L))
        }
    }

    /** A dose left on screen goes away when its glucose expires, without waiting for a touch. */
    private val expiry = Runnable {
        val enteredAt = model.glucoseEnteredAtEpochMs
        if (result.isAttachedToWindow && enteredAt != null) {
            if (EmergencyCalculation.glucoseExpired(enteredAt, now())) changed() else refresh()
        }
    }
}
