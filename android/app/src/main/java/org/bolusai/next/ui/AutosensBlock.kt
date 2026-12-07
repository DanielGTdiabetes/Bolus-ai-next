package org.bolusai.next.ui

import android.content.Context
import android.widget.LinearLayout
import org.bolusai.engine.autosens.AutosensAdvisorRules
import org.bolusai.engine.autosens.AutosensCauses
import org.bolusai.engine.autosens.DynamicIsfOutcome
import org.bolusai.engine.autosens.DynamicIsfRules
import org.bolusai.engine.autosens.HybridAutosensState
import org.bolusai.engine.autosens.LocalAutosensOutcome
import org.bolusai.engine.autosens.LocalAutosensRules
import org.bolusai.engine.autosens.TddDebug
import org.bolusai.engine.candidate.CandidateResult
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.next.R
import org.bolusai.next.application.AutosensInputs
import org.bolusai.next.application.AutosensRun
import org.bolusai.profile.AutosensProfile
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Pure text of Autosens in Bolo and in Ajustes → Análisis (ADR 0074): the ratio applied with Legacy's reason, or the
 * real cause that left it at 1, in plain Spanish. The stable codes stay in the calculation audit.
 */
internal object AutosensText {
    const val TITLE = "Autosens"
    const val HELP = "Calcula ahora la sensibilidad de las últimas 24 horas y la dosis diaria de los últimos 7 días, como " +
        "lo hará el próximo cálculo de Bolo."
    const val RUN = "Calcular ahora"
    const val OFF = "Autosens está desactivado en Ajustes → Cálculo."
    const val NOT_CHOSEN = "Autosens está sin elegir en Ajustes → Cálculo."

    private val TIME = DateTimeFormatter.ofPattern("HH:mm")

    /** `×0,93`: two decimals, as Legacy's `toFixed(2)`. Display only. */
    fun ratio(value: Double): String =
        "×" + BigDecimal(value).setScale(2, RoundingMode.HALF_EVEN).toPlainString().replace('.', ',')

    private fun units(value: Double): String =
        BigDecimal(value).setScale(1, RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString().replace('.', ',')

    private fun number(value: Double): String =
        BigDecimal(value).setScale(2, RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString().replace('.', ',')

    /** The real cause of a stable code, as a sentence. Codes of other readers keep their own text. */
    fun cause(code: String): String = when {
        code == "autosens.doses.tracking_not_started" -> "El registro de dosis no está empezado (Historial)."
        code == "autosens.meals.tracking_not_started" -> "El registro de comidas no está empezado (Historial)."
        code.startsWith("autosens.doses.") -> "No se puede leer el registro de dosis."
        code.startsWith("autosens.meals.") -> "No se puede leer el registro de comidas."
        code == AutosensInputs.BASAL_READ_PENDING || code == AutosensInputs.BASAL_UNREADABLE ->
            "No se puede leer el registro de basal."
        code == AutosensInputs.GLUCOSE_UNIT_NOT_MG_DL ->
            "Los ajustes están en mmol/L y las lecturas en mg/dL: Autosens no convierte unidades."
        code == AutosensCauses.RATIO_BOUNDS_INVALID -> "Los límites de Autosens no son válidos (Ajustes → Cálculo)."
        code == AutosensCauses.RATIO_BOUNDS_EXCLUDE_NEUTRAL -> "Los límites de Autosens no incluyen el 1 (sin ajuste): " +
            "el mínimo debe ser como mucho 1 y el máximo al menos 1 (Ajustes → Cálculo)."
        code == AutosensCauses.SENSITIVITY_SEGMENTS_INVALID -> "Los tramos del ISF no cubren el día (Ajustes → Cálculo)."
        code == AutosensCauses.SENSITIVITY_NOT_CONFIGURED -> "Falta el ISF de una franja con lecturas (Ajustes → Cálculo)."
        code == AutosensCauses.SENSITIVITY_NOT_POSITIVE -> "El ISF de una franja con lecturas no es mayor que 0."
        code == AutosensCauses.CARB_RATIO_SEGMENTS_INVALID -> "Los tramos del ratio no cubren el día (Ajustes → Cálculo)."
        code == AutosensCauses.CARB_RATIO_NOT_CONFIGURED -> "Falta el ratio de una franja con lecturas (Ajustes → Cálculo)."
        code == AutosensCauses.CARB_RATIO_NOT_POSITIVE -> "El ratio de una franja con lecturas no es mayor que 0."
        code == AutosensCauses.ABSORPTION_NOT_POSITIVE -> "La absorción de hidratos de Autosens no es mayor que 0."
        code == AutosensCauses.TREATMENT_INVALID -> "Una dosis o una comida anotada no tiene una cantidad válida."
        code == AutosensCauses.BOLUS_INVALID -> "Una dosis del registro no tiene una cantidad válida."
        code == AutosensCauses.REAL_BASAL_INVALID -> "Una dosis de basal no tiene una cantidad válida."
        code == AutosensCauses.SCHEDULE_BASAL_INVALID -> "El horario de basal no es válido."
        code == AutosensCauses.TYPICAL_TDD_INVALID -> "La dosis diaria total habitual no es válida (Ajustes → Cálculo)."
        code == AutosensInputs.ISF_NOT_CONFIGURED -> "Falta el ISF de la franja de ahora (Ajustes → Cálculo)."
        code == AutosensAdvisorRules.ISF_NOT_POSITIVE -> "El ISF de la franja de ahora no es mayor que 0."
        code.startsWith("profile.autosens_") || code.startsWith("profile.tdd_typical.") ||
            code.startsWith("profile.carb_absorption.") -> "Revisa la tarjeta Autosens de Ajustes → Cálculo."
        else -> IsfCheckText.cause(code)
    }

    private fun causes(codes: List<String>): String = codes.map(::cause).distinct().joinToString(" ")

    /** Why the TDD part stayed at 1, Legacy's `safety_reason`. */
    fun safety(debug: TddDebug): String? = when (val reason = debug.safetyReason) {
        null -> null
        DynamicIsfRules.SAFETY_NO_HISTORY -> "no hay insulina anotada en los últimos 7 días"
        DynamicIsfRules.SAFETY_BASELINE_TOO_LOW ->
            "la dosis diaria de referencia no pasa de ${units(DynamicIsfRules.MIN_BASELINE_ABOVE_U)} U"
        else -> if (reason.startsWith("deviation_")) "la insulina de las últimas 24 horas se aleja más de un " +
            "${Math.round(DynamicIsfRules.GUARD_DEVIATION_ABOVE * 100)} % de la media de 7 días" else reason
    }

    /** Why the combined ratio is 1: the guardrail, the causes of an unavailable part, or what each part found. */
    fun neutralCause(run: AutosensRun): String {
        val hybrid = run.hybrid
        return when (hybrid.state) {
            HybridAutosensState.BLOCKED_GUARDRAIL ->
                "Ha habido una glucosa por debajo de 70 mg/dL en las últimas ${LocalAutosensRules.RECENT_HYPO_HOURS} horas."
            HybridAutosensState.BLOCKED_LOCAL_UNAVAILABLE, HybridAutosensState.ERROR -> causes(hybrid.causes)
            HybridAutosensState.NEUTRAL_RATIO, HybridAutosensState.ADJUSTED -> {
                val parts = listOfNotNull(
                    (run.local.outcome as? LocalAutosensOutcome.Computed)?.takeIf {
                        LocalAutosensRules.FLAG_INSUFFICIENT_DATA in it.reasonFlags
                    }?.let { "hay pocos datos de glucosa válidos en las últimas 24 horas" },
                    (run.dynamic.outcome as? DynamicIsfOutcome.Computed)?.debug?.let(::safety),
                )
                if (parts.isEmpty()) "No hay desviación de la sensibilidad." else parts.joinToString("; ")
                    .replaceFirstChar { it.uppercase() } + "."
            }
        }
    }

    /** The base and adjusted ratio and ISF the calculation used, from its facts; empty when no step used them. */
    private fun ratios(result: CandidateResult): String? {
        fun fact(key: String): Double? = result.steps.firstNotNullOfOrNull { step ->
            (step.outcome as? StepOutcome.Computed)?.facts?.firstOrNull { it.key == key }?.value
        }
        val parts = listOfNotNull(
            fact("carb_ratio_base_g_per_u")?.let { base -> fact("carb_ratio_g_per_u")?.let { "Ratio ${number(base)} → ${number(it)} g/U" } },
            fact("sensitivity_base_mg_dl_per_u")?.let { base ->
                fact("sensitivity_mg_dl_per_u")?.let { "ISF ${number(base)} → ${number(it)} mg/dL/U" }
            },
        )
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    /**
     * The lines under the result of Bolo. A ratio other than 1 says so with Legacy's reason and the ratio and ISF it
     * turned into; a ratio of 1 says in one line why Autosens changed nothing.
     */
    fun bolusLines(run: AutosensRun, result: CandidateResult): List<String> {
        val hybrid = run.hybrid
        if (hybrid.ratio == 1.0) return listOf("Autosens sin ajuste (×1): ${neutralCause(run)}")
        return listOfNotNull("Autosens ${ratio(hybrid.ratio)} · ${hybrid.reason}", ratios(result))
    }

    /** «Autosens» of Ajustes → Análisis once «Calcular ahora» was pressed: the switch, or the three parts. */
    fun check(settings: AutosensProfile, run: AutosensRun?, zone: ZoneId): List<String> = when (settings) {
        AutosensProfile.Off -> listOf(OFF)
        is AutosensProfile.Unavailable -> listOf(
            if (settings.cause.startsWith("profile.autosens_enabled.")) NOT_CHOSEN else "Autosens no se puede calcular. " + cause(settings.cause))
        is AutosensProfile.On -> if (run == null) listOf(OFF) else listOf(
            "Calculado a las ${TIME.format(Instant.ofEpochMilli(run.atEpochMs).atZone(zone))}",
            "Combinado: " + if (run.hybrid.ratio == 1.0) "×1, sin ajuste. ${neutralCause(run)}"
                else "${ratio(run.hybrid.ratio)} · ${run.hybrid.reason}",
        ) + local(run) + tdd(run)
    }

    private fun local(run: AutosensRun): List<String> = when (val o = run.local.outcome) {
        is LocalAutosensOutcome.Unavailable -> listOf("Sensibilidad (24 h): no disponible. ${causes(o.causes)}")
        is LocalAutosensOutcome.Computed -> listOf("Sensibilidad (24 h): ${ratio(o.ratio)} · ${o.reason}",
            "Lecturas: ${o.inputSummary.numCgmPoints} · desviaciones válidas: ${o.deviations8h} en 8 h, " +
                "${o.deviations24h} en 24 h")
    }

    private fun basalSource(code: String): String = when (code) {
        DynamicIsfRules.SOURCE_REAL -> "dosis anotadas en Basal"
        DynamicIsfRules.SOURCE_SCHEDULE -> "horario de basal"
        DynamicIsfRules.SOURCE_TDD -> "45 % de la dosis diaria habitual"
        DynamicIsfRules.SOURCE_NONE -> "sin basal"
        else -> code
    }

    private fun tdd(run: AutosensRun): List<String> = when (val o = run.dynamic.outcome) {
        is DynamicIsfOutcome.Unavailable -> listOf("Dosis diaria (TDD): no disponible. ${causes(o.causes)}")
        is DynamicIsfOutcome.Computed -> {
            val d = o.debug
            listOfNotNull("Dosis diaria (TDD): ${ratio(o.ratio)}",
                "Últimas 24 h: ${units(d.recentTdd)} U · media de 7 días: ${units(d.weekAvgTdd)} U · referencia: " +
                    "${units(d.baselineTdd)} U · basal: ${basalSource(d.basalSource)}",
                safety(d)?.let { "Sin ajuste por TDD: $it." })
        }
    }
}

/** What «Autosens» of Ajustes → Análisis holds while the activity lives: the last «Calcular ahora», not stored. */
internal class AutosensCheckState {
    var settings: AutosensProfile? = null
    var run: AutosensRun? = null
}

/**
 * Ajustes → Análisis (ADR 0074), Legacy's «Ratio Actual» and the Autosens card of its status page: nothing is computed
 * until «Calcular ahora» is pressed; then the combined ratio, the local part and the TDD part, or the real cause.
 */
internal class AutosensCheckScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val state: AutosensCheckState,
    private val zone: ZoneId,
    private val run: () -> Unit,
) {
    fun render() {
        val kit = FormKit(context)
        val box = kit.card(content, AutosensText.TITLE, "autosens_check")
        kit.views.help(box, AutosensText.HELP)
        kit.views.primary(box, AutosensText.RUN, "autosens_check:run", true, run)
        val settings = state.settings ?: return
        // With a result, the first line is its time and the second the combined ratio.
        val computed = state.run != null
        AutosensText.check(settings, state.run, zone).forEachIndexed { index, line ->
            kit.views.text(box, line, "autosens_check:line:$index", if (computed && index == 1) 16f else 14f,
                computed && index == 1, if (computed && index == 0) R.color.secondary_text else R.color.primary_text)
        }
    }
}
