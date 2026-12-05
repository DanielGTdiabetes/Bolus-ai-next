package org.bolusai.next.ui

import org.bolusai.engine.coverage.MealNutrients
import org.bolusai.engine.coverage.NutrientGrams
import org.bolusai.next.application.MealCoverage
import org.bolusai.next.application.MealCoverageState
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs

/**
 * ADR 0064: the amount given of a calculated dose, as the bot's «✏️ Cantidad». Only a valid number is accepted, never
 * negative. No maximum is added here: Legacy has none on this path and the profile maximum is an open question.
 */
internal object GivenDose {
    const val MISSING = "dose.given.missing"
    const val INVALID = "dose.given.invalid"
    /** The ledger stores no 0 U dose; Legacy would store one that covers nothing. */
    const val ZERO = "dose.given.zero"

    sealed interface Parsed {
        data class Valid(val unitsText: String) : Parsed
        data class Invalid(val code: String) : Parsed
    }

    /** The canonical units of [typed], ready for the ledger, or the cause it cannot be noted. */
    fun parse(typed: String): Parsed = when (val parsed = DecimalInputs.parse(typed)) {
        DecimalInput.Blank -> Parsed.Invalid(MISSING)
        is DecimalInput.Invalid -> Parsed.Invalid(INVALID)
        is DecimalInput.Valid -> if (parsed.value.text == "0") Parsed.Invalid(ZERO) else Parsed.Valid(parsed.value.text)
    }

    /** What the button says while typing: the canonical amount, or the text as typed. */
    fun shown(typed: String): String = (parse(typed) as? Parsed.Valid)?.unitsText ?: typed.trim()
}

/** Causes shown above the button that registers a calculated dose. */
internal object DoseRegisterText {
    fun cause(code: String): String = when {
        code.startsWith("dose.given.") -> DoseHistoryText.givenCause(code)
        code.startsWith("meal_coverage.") -> MealCoverageText.cause(code)
        else -> DoseHistoryText.rejected(code)
    }
}

/** Pure text of the coverage of an imported meal (ADR 0064), shown in Bolo, the meal form and the import notice. */
internal object MealCoverageText {
    const val NOTHING_NEW = "No hay nada nuevo que cubrir: los hidratos de la comida ya están cubiertos."

    fun cause(code: String): String = when (code) {
        MealCoverage.READ_PENDING -> "Leyendo las dosis anotadas para esta comida"
        MealCoverage.UNREADABLE ->
            "No se pueden leer las dosis anotadas: no se sabe qué parte de la comida está ya cubierta"
        MealCoverage.RECORD_UNREADABLE ->
            "Una dosis anotada para esta comida no se puede leer: no se sabe qué parte está ya cubierta"
        MealCoverage.LINK_AHEAD -> "Una dosis anotada para esta comida es de una versión más nueva que la guardada: " +
            "no se sabe qué parte está ya cubierta"
        MealCoverage.LINK_UNAVAILABLE -> "El cálculo no dice la corrección tras el IOB o el redondeo: no se puede " +
            "anotar la dosis contra la comida. Vuelve a calcular"
        MealCoverage.CHANGED -> "La comida o sus dosis han cambiado desde el cálculo: no se ha anotado. Vuelve a calcular"
        else -> "No se sabe qué parte de la comida está ya cubierta ($code)"
    }

    private fun grams(value: NutrientGrams): String = when (value) {
        is NutrientGrams.Known -> (if (value.tenths % 10 == 0L) "${value.tenths / 10}" else value.text).replace('.', ',')
        is NutrientGrams.Unknown -> "?"
    }

    fun amounts(value: MealNutrients): String = "${grams(value.carbs)} g HC · ${grams(value.fat)} g grasa · " +
        "${grams(value.protein)} g proteína · ${grams(value.fiber)} g fibra"

    /**
     * «Total / Ya cubiertos / Nuevos» once a dose covers part of the meal, with a warning when the meal went below what
     * is covered (no negative insulin is calculated). Nothing for a meal without doses or not imported; the cause for a
     * coverage that is not known.
     */
    fun lines(state: MealCoverageState): List<String> = when (state) {
        MealCoverageState.NotApplicable -> emptyList()
        is MealCoverageState.Unknown -> listOf(cause(state.cause))
        is MealCoverageState.Known -> if (state.doses == 0) emptyList() else buildList {
            val incremental = state.incremental
            add("Total: ${amounts(incremental.current)}")
            add("Ya cubiertos: ${amounts(incremental.covered)}")
            add("Nuevos: ${amounts(incremental.delta)}")
            if (incremental.reduced) {
                add("La comida ha bajado de lo ya cubierto (${amounts(incremental.reductions)} de menos): no se " +
                    "calcula insulina negativa. Vigila la glucosa.")
            }
            val newCarbs = incremental.delta.carbs
            if (newCarbs is NutrientGrams.Known && newCarbs.tenths == 0L) add(NOTHING_NEW)
        }
    }

    /** One line for the notice of a meal read again from MyFitnessPal, or null when nothing is covered yet. */
    fun notice(state: MealCoverageState): String? = when (state) {
        MealCoverageState.NotApplicable -> null
        is MealCoverageState.Unknown -> cause(state.cause)
        is MealCoverageState.Known -> if (state.doses == 0) null else {
            val incremental = state.incremental
            "Ya cubiertos ${grams(incremental.covered.carbs)} g HC · nuevos ${grams(incremental.delta.carbs)} g HC" +
                if (incremental.reduced) " · ha bajado de lo cubierto" else ""
        }
    }
}
