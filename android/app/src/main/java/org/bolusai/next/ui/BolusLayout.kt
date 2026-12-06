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
    /** ADR 0079: the sick and alcohol switches. */
    const val MODES = "test_calc:card:modes"
    const val MEAL_TIME = "test_calc:card:meal_time"
    const val SELECTION_DETAILS = "selection:details"

    /** Typing by hand needs the fields; a chosen meal (MyFitnessPal, Mis platos, Comidas) does not. */
    fun carbsOpen(form: TestCalculationForm) = form.carbsChoice == CarbsChoice.MANUAL
    fun glucoseOpen(form: TestCalculationForm) = form.glucoseChoice == GlucoseChoice.MANUAL
    fun iobOpen(form: TestCalculationForm) = form.iobChoice == IobChoice.MANUAL
    fun exerciseOpen(form: TestCalculationForm) = form.exercisePlanned
    /** ADR 0066: the hour needs typing only when it is not the hour of the calculation. */
    fun mealTimeOpen(form: TestCalculationForm) = form.mealTimeDeclared

    const val MEAL_TIME_TITLE = "Hora de la comida"
    const val MEAL_TIME_NOW = "Ahora"
    const val MEAL_TIME_OTHER = "Otra hora"
    const val MEAL_TIME_HINT = "Hora (hh:mm)"
    const val MEAL_TIME_HELP = "El ratio, la sensibilidad y el objetivo se toman de la franja de esa hora. " +
        "El IOB y la glucosa son siempre los de ahora."

    private fun clock(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)

    fun mealTimeSummary(form: TestCalculationForm): String = if (!form.mealTimeDeclared) MEAL_TIME_NOW else
        form.mealTime.trim().ifEmpty { "sin hora" }

    /** Which ratio segment the calculation will use, or that none can be named yet. */
    fun ratioSegmentLine(segment: Pair<Int, Int>?): String = if (segment == null) "Franja del ratio: no se puede saber todavía"
        else "Franja del ratio: ${clock(segment.first)}–${if (segment.second == 1440) "24:00" else clock(segment.second)}"

    /** Next to a result computed for a declared hour, so the dose is never read as one for now. */
    fun declaredTimeLine(minute: Int): String = "Calculado con las franjas de las ${clock(minute)}, no con las de la hora actual"

    private fun typed(value: String, unit: String) = if (value.isBlank()) "en blanco" else "${value.trim()} $unit"

    fun carbsSummary(form: TestCalculationForm): String = when (form.carbsChoice) {
        CarbsChoice.MEAL_SELECTION -> "De la comida elegida"
        CarbsChoice.MANUAL -> "A mano · ${typed(form.carbs, "g")}"
        CarbsChoice.CORRECTION -> "Solo corrección · sin hidratos"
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
