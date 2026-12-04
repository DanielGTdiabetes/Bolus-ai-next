package org.bolusai.next.ui

import org.bolusai.engine.candidate.ExerciseIntensity
import org.bolusai.next.application.CarbsChoice
import org.bolusai.next.application.GlucoseChoice
import org.bolusai.next.application.IobChoice
import org.bolusai.next.application.TestCalculationForm

/**
 * Layout of Bolo as folding sections (owner request of 2026-12-04): which sections start open for the current form
 * and the one-line summary each header shows while folded. Presentation only: no value is computed, read or changed
 * here, and a summary only repeats what the form already holds.
 */
internal object BolusLayout {
    const val CARBS = "test_calc:card:meal"
    const val GLUCOSE = "test_calc:card:glucose"
    const val IOB = "test_calc:card:iob"
    const val EXERCISE = "test_calc:card:exercise"
    const val DELIVERY = "test_calc:card:delivery"
    const val LIMITS = "test_calc:card:limits"
    const val SELECTION_DETAILS = "selection:details"
    const val DOSES = "doses:card"
    const val MEAL_LOG = "meals_log:card"

    /** Typing by hand needs the fields; a chosen meal (MyFitnessPal, Mis platos, Comidas) does not. */
    fun carbsOpen(form: TestCalculationForm) = form.carbsChoice == CarbsChoice.MANUAL
    fun glucoseOpen(form: TestCalculationForm) = form.glucoseChoice == GlucoseChoice.MANUAL
    fun iobOpen(form: TestCalculationForm) = form.iobChoice == IobChoice.MANUAL
    fun exerciseOpen(form: TestCalculationForm) = form.exercisePlanned
    /** The ledger opens once there is a total to note; otherwise it stays folded under the result. */
    fun dosesOpen(hasTotal: Boolean) = hasTotal

    private fun typed(value: String, unit: String) = if (value.isBlank()) "en blanco" else "${value.trim()} $unit"

    fun carbsSummary(form: TestCalculationForm): String = when (form.carbsChoice) {
        CarbsChoice.MEAL_SELECTION -> "De la comida elegida"
        CarbsChoice.MANUAL -> "A mano · ${typed(form.carbs, "g")}"
    }

    fun glucoseSummary(form: TestCalculationForm): String = when (form.glucoseChoice) {
        GlucoseChoice.DEXCOM -> "Dexcom"
        GlucoseChoice.MANUAL -> "A mano · ${typed(form.glucoseMgDl, "mg/dL")}"
    }

    fun iobSummary(form: TestCalculationForm): String = when (form.iobChoice) {
        IobChoice.DOSE_HISTORY -> "Del registro"
        IobChoice.MANUAL -> "A mano · ${typed(form.iobUnits, "U")}"
    }

    fun exerciseSummary(form: TestCalculationForm): String = if (!form.exercisePlanned) "Sin ejercicio" else
        listOfNotNull("Previsto", form.exerciseMinutes.trim().takeIf { it.isNotEmpty() }?.let { "$it min" },
            when (form.exerciseIntensity) {
                ExerciseIntensity.LOW -> "baja"
                ExerciseIntensity.MODERATE -> "moderada"
                ExerciseIntensity.HIGH -> "alta"
                null -> null
            }).joinToString(" · ")
}
