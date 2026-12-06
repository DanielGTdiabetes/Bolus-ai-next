package org.bolusai.next.ui

import org.bolusai.engine.iob.IobOutcome
import org.bolusai.next.application.EntryChecks
import org.bolusai.next.application.FallbackIob

/**
 * ADR 0088: the words of Bolo's questions about a value that is hard to believe and of the IOB typed as a fallback.
 * Pure text, testable without views; the codes stay visible next to what was declared, as the warnings do.
 */
internal object EntryCheckText {
    const val YES = "Sí, es correcto"
    const val FIX = "Corregir"
    const val GLUCOSE_TITLE = "¿Es correcta la glucosa?"
    const val DOSE_TITLE = "¿Es correcta esta dosis?"

    private fun decimal(text: String) = text.replace('.', ',')

    fun question(question: EntryChecks.Question): String = when (question) {
        is EntryChecks.Question.Glucose -> "Has escrito ${decimal(question.valueText)} mg/dL. El sensor mide de " +
            "${EntryChecks.GLUCOSE_MIN_MG_DL} a ${EntryChecks.GLUCOSE_MAX_MG_DL} mg/dL. ¿Es correcto?"
        is EntryChecks.Question.Dose -> "La dosis calculada es de ${TestCalculationText.units(question.totalUnits)} U, " +
            "más de ${decimal(EntryChecks.DOSE_ABOVE_U.toPlainString())} U. Hidratos: " +
            (question.carbsText?.let { "${decimal(it)} g" } ?: "sin dato") + " · Glucosa: " +
            (question.glucoseText?.let { "${decimal(it)} ${question.glucoseUnit}" } ?: "sin glucosa") +
            ". ¿Es correcto?"
    }

    fun title(question: EntryChecks.Question): String = when (question) {
        is EntryChecks.Question.Glucose -> GLUCOSE_TITLE
        is EntryChecks.Question.Dose -> DOSE_TITLE
    }

    /** Under the total: what the person confirmed and the IOB typed, each with its code. */
    fun declaredLines(declared: EntryChecks.Declared): List<String> = declared.confirmed.map {
        when (it) {
            is EntryChecks.Question.Glucose -> "Glucosa de ${decimal(it.valueText)} mg/dL confirmada como correcta (${it.code})"
            is EntryChecks.Question.Dose -> "Dosis de ${TestCalculationText.units(it.totalUnits)} U confirmada como " +
                "correcta (${it.code})"
        }
    } + listOfNotNull(declared.typedIob?.let {
        "IOB escrito a mano: ${decimal(it.unitsText)} U, porque el registro no lo calcula: " +
            "${TestCalculationText.cause(it.causes.first())} (${FallbackIob.TYPED})"
    })

    /** The header of the IOB card: the ledger value, or what was typed instead of it. */
    fun iobSummary(source: FallbackIob.Source, typed: String): String = when (source) {
        is FallbackIob.Source.Ledger -> "Del registro · " +
            TestCalculationText.units((source.result.outcome as IobOutcome.Computed).units) + " U"
        is FallbackIob.Source.Unavailable -> "A mano · " + if (typed.isBlank()) "en blanco" else "${typed.trim()} U"
    }

    const val IOB_LEDGER_HELP = "Se calcula con las dosis anotadas; no se escribe a mano."

    /** Why the ledger gives no IOB now: the real cause, so the person knows why a field is offered. */
    fun iobUnavailable(source: FallbackIob.Source.Unavailable): String =
        "El registro no puede calcular el IOB: ${TestCalculationText.cause(source.causes.first())}"

    const val IOB_FALLBACK_HELP = "Escribe la insulina activa si la sabes (0 si no tienes). En blanco queda " +
        "desconocida y el bolo no se calcula."
}
