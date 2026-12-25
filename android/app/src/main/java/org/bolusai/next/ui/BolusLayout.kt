package org.bolusai.next.ui

import org.bolusai.engine.candidate.ExerciseIntensity
import org.bolusai.next.application.CarbsChoice
import org.bolusai.next.application.GlucoseChoice
import org.bolusai.next.application.FallbackIob
import org.bolusai.next.application.TestCalculation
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
    fun carbsOpen(form: TestCalculationForm) = form.carbsChoice == CarbsChoice.MANUAL ||
        // ADR 0107: a declared addition stays in view with its explanation.
        TestCalculation.mealAddition(form)
    fun glucoseOpen(form: TestCalculationForm) = form.glucoseChoice == GlucoseChoice.MANUAL
    /** ADR 0088: the IOB needs typing only when the ledger cannot compute it. */
    fun iobOpen(source: FallbackIob.Source) = source is FallbackIob.Source.Unavailable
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
    } + if (TestCalculation.mealAddition(form)) " · añadido" else ""

    /** ADR 0108: the way back from the result to the form. */
    const val CHANGE = "Cambiar datos"

    /** ADR 0108: the carbohydrates of the result in one line; the chosen meal by its name and amount, as saved. */
    fun usedCarbs(form: TestCalculationForm, meal: org.bolusai.meals.MealRecord?): String {
        if (form.carbsChoice != CarbsChoice.MEAL_SELECTION || meal == null) return "Hidratos: ${carbsSummary(form)}"
        val carbs = (meal.content.carbs as? org.bolusai.meals.DraftField.Entered)?.let { "${it.text.replace('.', ',')} g" } ?: "sin dato"
        val name = (meal.content.name as? org.bolusai.meals.DraftField.Entered)?.text?.let { "$it · " }.orEmpty()
        return "Hidratos: $name$carbs" + if (TestCalculation.mealAddition(form)) " · añadido" else ""
    }

    /** ADR 0107: what is dosed now is a whole meal, or is added to one that already has its dose. */
    const val ADDITION_WHOLE = "Comida completa"
    const val ADDITION_ADDED = "Añadido a una comida"
    /** ADR 0107: the suggestion shown with a dose noted in the last 90 minutes; a touch declares the addition. */
    fun additionHint(doseMinuteOfDay: Int): String =
        "Hay una dosis anotada a las ${clock(doseMinuteOfDay)}. Si esto es lo que comes de más en esa comida, toca aquí " +
            "para marcarlo como añadido"
    const val ADDITION_HELP = "Para lo que comes de más en una comida que ya tiene su dosis: se calcula solo lo que " +
        "indicas aquí y no se suma corrección por glucosa alta. Una glucosa baja sigue reduciendo o parando la dosis."

    /**
     * ADR 0082: a typed glucose always carries how long ago it was typed, and says so once it is no longer used.
     * ADR 0084: the Dexcom reading too, «Dexcom · 123 mg/dL · hace 3 min», and once expired its age without the number,
     * as the «Glucosa actual» card. [dexcom] is [TestCalculation.dexcomGlucoseAge] at the same instant; null (no
     * reading yet, withheld or none) names the source only, and the Dexcom block above says why.
     */
    fun glucoseSummary(form: TestCalculationForm, nowEpochMs: Long? = null,
                       dexcom: TestCalculation.DexcomGlucoseAge? = null): String = when (form.glucoseChoice) {
        // ADR 0090: a current reading carries its sensor arrow after the value; an expired one shows neither.
        GlucoseChoice.DEXCOM -> listOfNotNull("Dexcom", dexcom?.let {
            if (it.current) "${TrendArrows.withValue("${it.valueMgDl} mg/dL", it.trend)} · ${age(it.ageMs)}"
            else "caducada · ${age(it.ageMs)}"
        }).joinToString(" · ")
        GlucoseChoice.MANUAL -> listOfNotNull("A mano", typed(form.glucoseMgDl, "mg/dL"),
            nowEpochMs?.let { TestCalculation.manualGlucoseAge(form, it) }?.let {
                if (it.usable) age(it.ageMs) else "caducada · ${age(it.ageMs)}"
            }).joinToString(" · ")
    }

    /** ADR 0126: under the figure of the glucose card: [glucoseSummary] without the value, which is the figure itself. */
    fun glucoseFoot(form: TestCalculationForm, nowEpochMs: Long, dexcom: TestCalculation.DexcomGlucoseAge?): String =
        when (form.glucoseChoice) {
            GlucoseChoice.DEXCOM -> dexcom?.takeIf { it.current }?.let { "Dexcom · ${age(it.ageMs)}" }
            GlucoseChoice.MANUAL -> TestCalculation.manualGlucoseAge(form, nowEpochMs)?.takeIf { it.usable }?.let { "A mano · ${age(it.ageMs)}" }
        } ?: glucoseSummary(form, nowEpochMs, dexcom)

    /**
     * ADR 0126: the figure of the glucose card, only of a glucose the calculation can use now: a current Dexcom reading
     * with its arrow, or a typed one still in time. Null otherwise, and the card then says there is none.
     */
    fun glucoseFigure(form: TestCalculationForm, nowEpochMs: Long, dexcom: TestCalculation.DexcomGlucoseAge?): String? =
        when (form.glucoseChoice) {
            GlucoseChoice.DEXCOM -> dexcom?.takeIf { it.current }?.let { TrendArrows.withValue("${it.valueMgDl}", it.trend) }
            GlucoseChoice.MANUAL -> form.glucoseMgDl.trim().takeIf {
                it.isNotEmpty() && TestCalculation.manualGlucoseAge(form, nowEpochMs)?.usable != false
            }
        }

    /**
     * What a screen reader says instead of [glucoseSummary] when it shows an arrow (ADR 0090): the arrow in words,
     * «Dexcom, 142 mg/dL, bajando despacio, hace 3 min». Null when there is no arrow, and the summary is read as it is.
     */
    fun glucoseSummaryDescription(form: TestCalculationForm, dexcom: TestCalculation.DexcomGlucoseAge?): String? {
        if (form.glucoseChoice != GlucoseChoice.DEXCOM || dexcom == null || !dexcom.current || dexcom.trend == null) return null
        return "Dexcom, ${TrendArrows.described("${dexcom.valueMgDl} mg/dL", dexcom.trend)}, ${age(dexcom.ageMs)}"
    }

    /** Under the typed glucose once it has expired: why it is not used and what to do. Null while it is usable. */
    fun glucoseExpiredHelp(form: TestCalculationForm, nowEpochMs: Long): String? =
        TestCalculation.manualGlucoseAge(form, nowEpochMs)?.takeIf { !it.usable }?.let {
            "Escrita ${age(it.ageMs)}: una glucosa escrita a mano vale " +
                "${TestCalculation.MANUAL_GLUCOSE_MAX_AGE_MS / 60_000} minutos y esta ya no se usa. Escríbela otra vez."
        }

    /** «ahora mismo», «hace 7 min», «hace 2 h 5 min»; a glucose dated after now says so instead of a negative age. */
    fun age(ageMs: Long): String {
        if (ageMs < 0) return "con hora posterior a la actual"
        val minutes = ageMs / 60_000
        return when {
            minutes < 1 -> "ahora mismo"
            minutes < 60 -> "hace $minutes min"
            minutes % 60 == 0L -> "hace ${minutes / 60} h"
            else -> "hace ${minutes / 60} h ${minutes % 60} min"
        }
    }

    fun iobSummary(source: FallbackIob.Source, form: TestCalculationForm): String = EntryCheckText.iobSummary(source, form.iobUnits)

    fun exerciseSummary(form: TestCalculationForm): String = if (!form.exercisePlanned) "Sin ejercicio" else
        listOfNotNull("Previsto", form.exerciseMinutes.trim().takeIf { it.isNotEmpty() }?.let { "$it min" },
            when (form.exerciseIntensity) {
                ExerciseIntensity.LOW -> "baja"
                ExerciseIntensity.MODERATE -> "moderada"
                ExerciseIntensity.HIGH -> "alta"
                null -> null
            }).joinToString(" · ")
}

/**
 * Owner report 2026-12-12: what Bolo does once the dose is noted. Navigation only; nothing is calculated or stored.
 */
internal object AfterDose {
    /**
     * Whether Bolo is left for Inicio: only when every note that goes with the dose (the dose, its site, its needle,
     * its meal and the plan of a second dose) was stored. One rejection keeps Bolo open, where its cause is shown.
     */
    fun leavesBolus(vararg rejections: String?): Boolean = rejections.all { it == null }
}
