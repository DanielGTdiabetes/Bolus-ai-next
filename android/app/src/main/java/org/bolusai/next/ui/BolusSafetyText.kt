package org.bolusai.next.ui

import org.bolusai.engine.safety.BolusSafety
import org.bolusai.engine.safety.BolusSafetyCodes
import org.bolusai.engine.safety.BolusSafetyRules
import org.bolusai.engine.safety.BolusSafetyWarnings
import org.bolusai.engine.safety.HypoGuide
import org.bolusai.engine.safety.RapidFallCheck
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Words of Bolo's safety warnings (ADR 0087). Pure, testable without views. Under the result only what the warning
 * says; how it is worked out goes to the folded details. No line changes or blocks the dose.
 */
internal object BolusSafetyText {
    /** The three states of the rapid fall check, each said explicitly: a missing check never reads as «no risk». */
    fun rapidFall(check: RapidFallCheck): String = when (check) {
        is RapidFallCheck.Falling -> "Glucosa bajando rápido: ${rate(-check.slopeMgDlPerMinute)} mg/dL por minuto"
        is RapidFallCheck.Clear -> "Sin bajada rápida de la glucosa"
        is RapidFallCheck.NotCalculable -> "Bajada rápida sin comprobar: ${cause(check.cause)}"
    }

    fun urgent(check: RapidFallCheck): Boolean = check is RapidFallCheck.Falling

    fun cause(code: String): String = when (code) {
        BolusSafetyCodes.NO_READINGS -> "no hay lecturas del sensor en la última hora"
        BolusSafetyCodes.LATEST_EXPIRED -> "la última lectura del sensor tiene más de 10 minutos"
        BolusSafetyCodes.FUTURE_READING -> "hay una lectura con hora posterior a ahora"
        BolusSafetyCodes.DUPLICATE_READING -> "hay dos lecturas con la misma hora"
        BolusSafetyCodes.GAP -> "faltan lecturas en los últimos ${BolusSafety.SLOPE_WINDOW_MINUTES} minutos"
        BolusSafetyCodes.TOO_FEW_READINGS -> "no hay lecturas suficientes en los últimos ${BolusSafety.SLOPE_WINDOW_MINUTES} minutos"
        else -> "no se pueden leer las lecturas del sensor ($code)"
    }

    /** Decision 6: the rule of 15, and at level 2 help or glucagon first. Text only. */
    fun hypoGuide(guide: HypoGuide): List<String> {
        val r = BolusSafetyRules
        val ruleOf15 = "Glucosa baja: toma ${r.HYPO_TREATMENT_CARBS_GRAMS} g de hidratos rápidos y vuelve a medir en " +
            "${r.HYPO_RECHECK_MINUTES} minutos. Si sigues por debajo de ${r.HYPO_LEVEL_1_BELOW_MGDL} mg/dL, repite."
        return when (guide) {
            HypoGuide.LEVEL_1 -> listOf(ruleOf15)
            HypoGuide.LEVEL_2 -> listOf("Glucosa muy baja, menos de ${r.HYPO_LEVEL_2_BELOW_MGDL} mg/dL: pide ayuda. " +
                "Si no puedes tragar, necesitas glucagón.", ruleOf15)
        }
    }

    /** How the warnings were worked out, for the folded details under the result. */
    fun details(warnings: BolusSafetyWarnings): List<String> {
        val slope = when (val check = warnings.rapidFall) {
            is RapidFallCheck.Falling -> "${signed(check.slopeMgDlPerMinute)} mg/dL por minuto"
            is RapidFallCheck.Clear -> "${signed(check.slopeMgDlPerMinute)} mg/dL por minuto"
            is RapidFallCheck.NotCalculable -> "sin calcular (${check.cause})"
        }
        return listOfNotNull(
            "Bajada rápida: pendiente de las lecturas del sensor de los últimos ${BolusSafety.SLOPE_WINDOW_MINUTES} min, " +
                "$slope; aviso desde ${rate(BolusSafetyRules.RAPID_FALL_AT_OR_ABOVE_MGDL_PER_MIN)} mg/dL por minuto de " +
                "bajada (una flecha de bajada del sensor). Solo aviso: la dosis no cambia (${warnings.rapidFall.code})",
            warnings.hypoGuide?.let {
                "Guía de glucosa baja: regla del ${BolusSafetyRules.HYPO_TREATMENT_CARBS_GRAMS}; nivel 2 por debajo de " +
                    "${BolusSafetyRules.HYPO_LEVEL_2_BELOW_MGDL} mg/dL (${it.code})"
            },
            "Hipoglucemia prevista tras la dosis: sin calcular, ningún pronóstico de la app cuenta la dosis propuesta",
            "Avisos: reglas ${warnings.ruleSetId}",
        )
    }

    /** Display only: one decimal, half-even, Spanish comma. Not a clinical rounding. */
    fun rate(value: Double): String = BigDecimal(value).setScale(1, RoundingMode.HALF_EVEN).toPlainString().replace('.', ',')

    private fun signed(value: Double): String = (if (value > 0) "+" else "") + rate(value)
}
