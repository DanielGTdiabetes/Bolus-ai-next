package org.bolusai.next.ui

import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewTreeObserver
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.children
import androidx.core.view.isEmpty
import androidx.core.view.isGone
import androidx.core.view.isVisible
import android.widget.TextView
import androidx.lifecycle.ViewModel
import org.bolusai.engine.candidate.CandidateRequest
import org.bolusai.engine.candidate.CandidateResult
import org.bolusai.engine.candidate.CandidateStep
import org.bolusai.engine.candidate.ExerciseIntensity
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.ProfileSnapshot
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.engine.candidate.Warnings
import org.bolusai.engine.iob.IobOutcome
import org.bolusai.engine.iob.IobRequest
import org.bolusai.engine.iob.IobResult
import org.bolusai.engine.prebolus.PreBolusCodes
import org.bolusai.engine.prebolus.PreBolusOutcome
import org.bolusai.engine.prebolus.PreBolusResult
import org.bolusai.next.application.EntryChecks
import org.bolusai.next.application.FallbackIob
import org.bolusai.next.application.KetoneTest
import org.bolusai.next.R
import org.bolusai.next.rescue.RescueText
import org.bolusai.next.application.AutosensRun
import org.bolusai.engine.candidate.MealAdditionRules
import org.bolusai.next.application.CarbsChoice
import org.bolusai.next.application.GlucoseChoice
import org.bolusai.next.application.TestCalculationDependencies
import org.bolusai.next.application.TestCalculationForm
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * State of the test calculation in Bolo (ADR 0024). The result is kept only in memory: it is never recorded, confirmed
 * or synchronised. Any change of the form discards it, so a result never outlives the inputs it was computed from.
 */
internal class TestCalculationModel : ViewModel() {
    var form = TestCalculationForm()
        private set
    var result: CandidateResult? = null
        private set
    var calculatedAtEpochMs: Long? = null
        private set
    /** The exact request [result] was computed from, kept to build the audit record of a noted dose (ADR 0028). */
    var request: CandidateRequest? = null
        private set
    /** Whether the breakdown under the result is unfolded; kept while the screen repaints, not saved. */
    var detailsOpen: Boolean = false
    /** The candidate IOB the result used, when the form takes the IOB from the dose history (ADR 0028). */
    var iob: IobResult? = null
        private set
    /** The exact request [iob] was computed from; the audit record names its insulin action (ADR 0034). */
    var iobRequest: IobRequest? = null
        private set
    /** The pre-bolus wait notice of [result] (ADR 0069); it never changes the dose. */
    var preBolus: PreBolusResult? = null
        private set
    /** ADR 0074: the Autosens [result] used, with Autosens on; null with it off or unknown. */
    var autosens: AutosensRun? = null
        private set
    var invalidated = false
        private set
    /**
     * The result on screen was computed again by Bolo because a reading, meal, dose or setting it used changed (owner
     * decision 2026-12-05); the screen says so next to the new result.
     */
    var recalculated = false
        private set
    private var dependencies: TestCalculationDependencies? = null
    /** ADR 0064: the coverage of the imported meal the stored result dosed, if any. */
    val coverage: org.bolusai.next.application.MealCoverageState
        get() = dependencies?.coverage ?: org.bolusai.next.application.MealCoverageState.NotApplicable
    /** Whether the user picked the glucose source; from then on Bolo no longer preselects it (ADR 0039). */
    private var glucoseChosen = false
    /** ADR 0088: the IOB typed as a fallback that [result] used, with why the ledger could not compute it. */
    var typedIob: org.bolusai.next.application.FallbackIob.Typed? = null
        private set
    /**
     * ADR 0088: the questions of [result] answered «Sí, es correcto», in the order they were asked. They belong to that
     * result only: a new result, a recalculation included, or any change of the form asks again.
     */
    private val confirmed = mutableListOf<EntryChecks.Question>()
    /** Whether the user picked where the carbohydrates come from; until then Bolo follows the chosen meal. */
    private var carbsChosen = false
    /**
     * Sections of Bolo the user folded or unfolded, by tag; kept while the screen repaints, not saved. A section the
     * user has not touched follows [BolusLayout]'s default for the current form.
     */
    val folds = mutableMapOf<String, Boolean>()

    /**
     * ADR 0039: until the user picks a source or types a manual value, Bolo starts from the Dexcom reading when there is
     * a current one, as bolus_ai takes it by itself. It only preselects a choice: nothing is calculated here and a
     * source that cannot answer still says so. The IOB is not chosen (ADR 0088): it comes from the dose ledger whenever
     * the ledger computes it, and is typed only when it does not.
     */
    fun preselect(dexcomCurrent: Boolean, mealSelected: Boolean? = null) {
        var next = form
        // A chosen meal is what Bolo calculates from, as bolus_ai takes the meal it is given; the user's own pick of a
        // source always wins. [mealSelected] is null while the selection is being read: nothing changes then. A
        // selection that could not be read counts as chosen, so the calculation names it instead of using no meal.
        if (!carbsChosen && mealSelected != null) {
            next = next.copy(carbsChoice = if (mealSelected) CarbsChoice.MEAL_SELECTION else CarbsChoice.MANUAL)
        }
        if (!glucoseChosen && form.glucoseMgDl.isBlank()) {
            next = next.copy(glucoseChoice = if (dexcomCurrent) GlucoseChoice.DEXCOM else GlucoseChoice.MANUAL)
        }
        apply(next)
    }

    /**
     * The user has just used a meal or a dish in Bolo («Usar en el bolo»): from now on the carbohydrates come from that
     * meal, and the hand-typed section folds. Typed amounts stay in the form; the user can switch back to them.
     */
    fun mealPicked() {
        carbsChosen = false
        folds.remove(BolusLayout.CARBS)
        apply(form.copy(carbsChoice = CarbsChoice.MEAL_SELECTION))
    }

    fun update(next: TestCalculationForm) {
        if (next.carbsChoice != form.carbsChoice) carbsChosen = true
        if (next.glucoseChoice != form.glucoseChoice) glucoseChosen = true
        apply(next)
    }

    private fun apply(next: TestCalculationForm) {
        if (next == form) return
        form = next
        if (result != null) invalidated = true
        recalculated = false
        result = null
        request = null
        iob = null
        iobRequest = null
        preBolus = null
        autosens = null
        calculatedAtEpochMs = null
        typedIob = null
        confirmed.clear()
    }

    /** Drops the result after it was noted as an administered dose, so it cannot be noted twice. */
    fun discard() {
        result = null
        request = null
        iob = null
        iobRequest = null
        preBolus = null
        autosens = null
        calculatedAtEpochMs = null
        dependencies = null
        recalculated = false
        typedIob = null
        confirmed.clear()
    }

    /**
     * ADR 0088: the first question of [result] not answered yet, or null when there is none to ask. A glucose question
     * hides the result until it is answered; a dose question stands where the dose would be noted.
     */
    fun pendingQuestion(): EntryChecks.Question? {
        val request = request ?: return null
        val result = result ?: return null
        return EntryChecks.questions(request, result).firstOrNull { it !in confirmed }
    }

    /** «Sí, es correcto»: only the question pending now is confirmed, so a stale button confirms nothing. */
    fun confirm(question: EntryChecks.Question): Boolean {
        if (question != pendingQuestion()) return false
        confirmed += question
        return true
    }

    /**
     * «Corregir»: the result is dropped, nothing is confirmed, and the card of the input to look at is unfolded (the
     * glucose, or the carbohydrates for a high dose, as the question of a high dose is about them). The form keeps what
     * was typed. A stale button does nothing.
     */
    fun correct(question: EntryChecks.Question): Boolean {
        if (question != pendingQuestion()) return false
        discard()
        folds[if (question is EntryChecks.Question.Glucose) BolusLayout.GLUCOSE else BolusLayout.CARBS] = true
        return true
    }

    /** ADR 0088: what the person declared for [result], for its lines and its audit record. */
    fun declared(): EntryChecks.Declared = EntryChecks.Declared(confirmed.toList(), typedIob)

    /**
     * The dose of this calculation was noted (ADR 0082). What was typed for it belonged to that meal and that instant:
     * the next calculation starts from an empty form, and Bolo preselects Dexcom, the dose ledger and the chosen meal
     * again. A typed glucose or a typed IOB left here would be used hours later as if it had just been measured, and
     * the typed IOB would not even hold the dose just noted.
     */
    fun startOver() {
        discard()
        form = TestCalculationForm()
        glucoseChosen = false
        carbsChosen = false
        invalidated = false
        detailsOpen = false
        folds.clear()
    }

    fun store(result: CandidateResult, atEpochMs: Long, dependencies: TestCalculationDependencies, iob: IobResult? = null,
              request: CandidateRequest? = null, iobRequest: IobRequest? = null, recalculated: Boolean = false,
              preBolus: PreBolusResult? = null, autosens: AutosensRun? = null,
              typedIob: org.bolusai.next.application.FallbackIob.Typed? = null) {
        this.recalculated = recalculated
        // ADR 0088: a new result is asked about again, also when Bolo recalculated it with the same values.
        confirmed.clear()
        this.typedIob = typedIob
        this.autosens = autosens
        this.result = result
        this.preBolus = preBolus
        this.request = request
        this.iob = iob
        this.iobRequest = iobRequest
        this.dependencies = dependencies
        calculatedAtEpochMs = atEpochMs
        invalidated = false
    }

    /**
     * Discards the result when a reading, meal, dose or profile it used is no longer the current one, and says whether
     * it did: Bolo then calculates again with the current inputs, so an old dose never stays next to new settings.
     */
    fun invalidateIfChanged(current: TestCalculationDependencies): Boolean {
        if (result == null || current == dependencies) return false
        result = null
        request = null
        iob = null
        iobRequest = null
        preBolus = null
        autosens = null
        calculatedAtEpochMs = null
        dependencies = null
        invalidated = true
        recalculated = false
        typedIob = null
        confirmed.clear()
        return true
    }
}

/** Pure text of a result, testable without views. Labels are Spanish; codes stay visible for traceability. */
internal object TestCalculationText {
    private val steps = mapOf(
        CandidateStep.MEAL to R.string.test_calc_step_meal,
        CandidateStep.EXTENDED to R.string.test_calc_step_extended,
        CandidateStep.CORRECTION to R.string.test_calc_step_correction,
        CandidateStep.CORRECTION_LIMIT to R.string.test_calc_step_correction_limit,
        CandidateStep.IOB to R.string.test_calc_step_iob,
        CandidateStep.IOB_CEILING to R.string.test_calc_step_iob_ceiling,
        CandidateStep.EXERCISE to R.string.test_calc_step_exercise,
        CandidateStep.ROUNDING to R.string.test_calc_step_rounding,
        CandidateStep.MAX_BOLUS to R.string.test_calc_step_max_bolus,
        CandidateStep.HYPO_STOP to R.string.test_calc_step_hypo_stop,
    )

    /**
     * Warnings about the pending validation policy. The engine keeps emitting them and the audit record keeps them;
     * by owner decision of 2026-11-28 (ADR 0024) the screen does not list them.
     */
    private val policyWarnings = setOf(Warnings.TEST_ONLY, Warnings.RULES_NOT_APPROVED, Warnings.FRESHNESS_NOT_APPROVED,
        Warnings.MEASUREMENT_TIME_UNVERIFIED, Warnings.DEXCOM_NOT_ATTRIBUTED)

    private val warnings = mapOf(
        Warnings.MANUAL_IOB to "IOB introducido a mano",
        Warnings.CALCULATED_IOB to "IOB calculado del historial local",
        Warnings.MAX_BOLUS_LIMITED to "Total limitado por el bolo máximo del perfil",
        Warnings.MAX_IOB_LIMITED to "Bolo recortado para no superar el techo de IOB del perfil",
        Warnings.STACKING_BELOW_MIN_INTERVAL to "Apilamiento: el último bolo es más reciente que el intervalo mínimo del " +
            "perfil. La dosis no cambia",
        Warnings.STACKING_LAST_BOLUS_UNKNOWN to "Apilamiento sin comprobar: no se sabe cuándo fue el último bolo",
        Warnings.STACKING_INTERVAL_UNKNOWN to "Apilamiento sin comprobar: el perfil no declara intervalo mínimo entre bolos",
        Warnings.BELOW_HYPO_STOP to "Glucosa por debajo de la parada por glucosa baja (70 mg/dL)",
        Warnings.NO_GLUCOSE_NO_CORRECTION to "SIN GLUCOSA: no se ha calculado corrección ni se ha comprobado si estás " +
            "bajo. El total es solo el de la comida",
        MealAdditionRules.DECLARED to "Añadido a una comida que ya tiene su dosis",
        MealAdditionRules.CORRECTION_WITHHELD to "Añadido a una comida: no se suma corrección por glucosa alta",
    )

    /** ADR 0107: the line of the result card for the correction an addition withheld; null when there is none. */
    fun mealAdditionLine(result: CandidateResult): String? = result.mealAdditionWithheldCorrectionUnits?.let {
        "Corrección no sumada por ser un añadido a una comida: ${units(it)} U"
    }

    fun stepLabel(step: CandidateStep): Int = steps.getValue(step)

    /**
     * ADR 0069: the line of the pre-bolus wait notice. The real cause is always said; the code stays visible for
     * traceability, as the warnings do.
     */
    fun preBolus(outcome: PreBolusOutcome): String = when (outcome) {
        is PreBolusOutcome.Advised -> "Espera antes de comer: ${outcome.minutes} min tras ponerte el bolo (tus ajustes)"
        is PreBolusOutcome.NotAdvised -> "Espera antes de comer: " + when (outcome.code) {
            PreBolusCodes.NOT_CONFIGURED -> "sin configurar en Ajustes → Cálculo"
            PreBolusCodes.GLUCOSE_UNAVAILABLE -> "no se aconseja sin una glucosa utilizable"
            PreBolusCodes.READING_TOO_OLD -> "no se aconseja: la lectura es más antigua que el máximo de tus ajustes"
            PreBolusCodes.READING_IN_THE_FUTURE -> "no se aconseja: la lectura tiene una hora posterior al cálculo"
            PreBolusCodes.GLUCOSE_UNIT_MISMATCH -> "no se aconseja: la glucosa no está en la unidad de tus ajustes"
            PreBolusCodes.GLUCOSE_LOW -> "no se aconseja con la glucosa por debajo del valor de tus ajustes"
            PreBolusCodes.TREND_UNAVAILABLE -> "no se aconseja sin tendencia del sensor"
            PreBolusCodes.TREND_UNKNOWN -> "no se aconseja: el sensor no da la dirección de la tendencia"
            PreBolusCodes.TREND_FALLING -> "no se aconseja con la glucosa bajando"
            PreBolusCodes.DOSE_UNAVAILABLE -> "sin decidir porque el bolo no está calculado"
            PreBolusCodes.NO_IMMEDIATE_DOSE -> "no aplica porque no hay bolo ahora"
            else -> "no se aconseja"
        } + " (${outcome.code})"
    }

    fun warning(code: String): String = (warnings[code] ?: TemporaryModeText.warning(code))?.let { "$it ($code)" } ?: code

    /** The warnings the screen lists: every code of the result except the pending-policy ones. Unknown codes stay. */
    fun shownWarnings(codes: Collection<String>): List<String> =
        // ADR 0074: Autosens has its own lines under the result, with the ratio and why; its code stays in the audit.
        // ADR 0107: the correction an addition withheld has its own line with the figure.
        codes.filterNot { it in policyWarnings || it == Warnings.AUTOSENS_APPLIED || it == MealAdditionRules.CORRECTION_WITHHELD }

    /** Display only: the engine value with at most three decimals, half-even, Spanish comma. Not a clinical rounding. */
    fun units(value: Double): String =
        BigDecimal(value).setScale(3, RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString().replace('.', ',')

    /**
     * Read-only lines with the limits of the profile version used, so the user sees where they come from. They are
     * edited only in the profile; an unconfirmed version is shown but the engine blocks the steps that need it.
     */
    fun limits(profile: Input<ProfileSnapshot>): String = when (profile) {
        is Input.Unavailable -> "Límites del perfil no disponibles (${profile.cause})"
        is Input.Provided -> {
            val snapshot = profile.value
            fun line(name: String, value: Input<Quantity>) = "$name: " + when (value) {
                is Input.Provided -> "${value.value.text.replace('.', ',')} U"
                is Input.Unavailable -> "desconocido (${value.cause})"
            }
            fun rule(name: String, value: Input<Quantity>, unit: String) = "$name: " + when (value) {
                is Input.Provided -> "${value.value.text.replace('.', ',')} $unit" + if (value.value.value == 0.0 && unit == "×") " (regla desactivada)" else ""
                is Input.Unavailable -> "desconocido (${value.cause})"
            }
            fun switch(name: String, value: Input<Quantity>, unit: String, off: String) = "$name: " + when (value) {
                is Input.Provided -> "${value.value.text.replace('.', ',')} $unit" + if (value.value.value == 0.0) " ($off)" else ""
                is Input.Unavailable -> "desconocido (${value.cause})"
            }
            listOf(
                "Perfil v${snapshot.version}" + if (snapshot.dataConfirmed) " confirmado" else " sin confirmar (profile.unconfirmed)",
                line("Paso de redondeo", snapshot.roundStep),
                line("Bolo máximo", snapshot.maxBolus),
                line("Corrección máxima", snapshot.maxCorrection),
                rule("Fibra: factor de descuento", snapshot.nutritionRules.fiberFactor, "×"),
                rule("Fibra: umbral", snapshot.nutritionRules.fiberThresholdG, "g"),
                rule("Warsaw: factor simple", snapshot.nutritionRules.warsawFactorSimple, "×"),
                rule("Warsaw: factor dual", snapshot.nutritionRules.warsawFactorDual, "×"),
                rule("Warsaw: umbral", snapshot.nutritionRules.warsawTriggerKcal, "kcal"),
                switch("Techo de IOB", snapshot.maxIob, "U", "sin límite"),
                switch("Intervalo mínimo entre bolos", snapshot.minBolusIntervalMin, "min", "sin comprobación"),
            ).joinToString("\n")
        }
    }

    /**
     * Breakdown of the candidate IOB the result used: total, every dose with insulin left and its provenance, or the
     * causes that block it. A blocked IOB is never shown as zero.
     */
    fun iob(result: IobResult): List<String> = when (val outcome = result.outcome) {
        is IobOutcome.Blocked -> listOf("IOB del historial: bloqueado (${outcome.causes.joinToString(", ")})")
        is IobOutcome.Computed -> listOf("IOB del historial: ${units(outcome.units)} U · ${outcome.contributions.size} dosis " +
            "en el registro · acción efectiva ${units(outcome.effectiveActionMinutes)} min") +
            outcome.contributions.filter { it.remainingUnits > 0.0 }.map {
                "   ${units(it.units)} U hace ${units(it.elapsedMinutes)} min → quedan ${units(it.remainingUnits)} U"
            }
    } + ("IOB: reglas ${result.ruleSetId} · ref. ${result.legacySha.take(12)} · " +
        "huella ${result.inputFingerprintSha256}")

    /**
     * What really stops a blocked total, in plain words and once each: the causes of the blocked steps without the
     * `depends_on.*` ones, which only say that an earlier step was blocked. A code without its own sentence is shown as
     * it is, never hidden; the full step list stays in the folded breakdown.
     */
    fun blockedCauses(result: CandidateResult): List<String> = result.steps
        .flatMap { (it.outcome as? StepOutcome.Blocked)?.causes.orEmpty() }
        .filterNot { it.startsWith("depends_on.") }.distinct().map(::cause).distinct()

    fun cause(code: String): String = when {
        TemporaryModeText.cause(code) != null -> TemporaryModeText.cause(code)!!
        code == "meal.carbs.missing" -> "La comida elegida no tiene hidratos anotados"
        code == "meal.fiber.missing" -> "La comida elegida no tiene la fibra anotada: edítala y ponla (0 si no tiene)"
        code == "meal.fat.missing" -> "La comida elegida no tiene la grasa anotada: edítala y ponla (0 si no tiene)"
        code == "meal.protein.missing" -> "La comida elegida no tiene la proteína anotada: edítala y ponla (0 si no tiene)"
        code.startsWith("meal.") && code.endsWith(".invalid") -> "Un dato de la comida no es un número válido ($code)"
        code == "meal.selection.missing" -> "No hay ninguna comida elegida"
        code == "meal.selection.obsolete" -> "La comida elegida ha cambiado desde que la elegiste: vuelve a elegirla"
        code.startsWith("meal.selection.") || code == "meal.basis.not_total_grams" -> "La comida elegida no se puede usar ($code)"
        code.startsWith("meal_coverage.") -> MealCoverageText.cause(code)
        code == "glucose.manual.invalid" -> "La glucosa no es un número válido"
        code == "glucose.manual.expired" -> "La glucosa escrita a mano tiene más de 10 minutos"
        code == "glucose.manual.entry_time_unknown" -> "No se sabe cuándo se escribió la glucosa: escríbela otra vez"
        code == "glucose.dexcom_presentation.expired" -> "La lectura de Dexcom tiene más de 10 minutos"
        code.startsWith("glucose.") -> "No hay una lectura de Dexcom utilizable ($code)"
        code == "iob.unknown" -> "Falta el IOB"
        code == "iob.manual.invalid" -> "El IOB no es un número válido"
        code == "iob.history.tracking_not_started" -> "El registro de dosis está sin empezar"
        code == "iob.action.own_peak_incompatible" -> "No se puede calcular el IOB: ${HomeSummaryText.OWN_PEAK}"
        code.startsWith("iob.") -> "No se puede calcular el IOB del registro ($code)"
        code.startsWith("exercise.") -> "Faltan los minutos o la intensidad del ejercicio"
        // ADR 0074: the ratio or ISF divided by the Autosens ratio is not a usable number.
        code == "autosens.carb_ratio_adjusted.invalid_for_candidate" -> "El ratio ajustado por Autosens no es válido"
        code == "autosens.sensitivity_adjusted.invalid_for_candidate" -> "El ISF ajustado por Autosens no es válido"
        code == "meal_time.missing" -> "Falta la hora de la comida (o elige «Ahora»)"
        code == "meal_time.invalid" -> "La hora de la comida no es una hora válida (hh:mm)"
        code == "profile.missing" -> "Faltan los ajustes de cálculo (Ajustes → Cálculo)"
        code == "profile.unconfirmed" -> "Los ajustes de cálculo están sin guardar para su uso"
        code.startsWith("profile.warsaw_strategy.") ->
            "Elige la estrategia Warsaw en Ajustes → Cálculo ($code)"
        code.startsWith("profile.") || code.startsWith("segment.") || code.startsWith("round_step.") ->
            "Falta o no vale un valor de Ajustes → Cálculo ($code)"
        else -> code
    }

    fun outcome(outcome: StepOutcome): String = when (outcome) {
        is StepOutcome.Computed -> units(outcome.units)
        is StepOutcome.Blocked -> outcome.causes.joinToString(", ")
    }
}

/** ADR 0079: what Bolo needs to draw the mode switches; the activity stores them. */
internal class ModesSection(
    val state: org.bolusai.next.application.TemporaryModeRead?,
    val rejection: String?,
    val zone: ZoneId,
    val setSick: (Boolean) -> Unit,
    val setAlcohol: (Boolean) -> Unit,
)

/** Form and result of the test calculation inside Bolo. Builds views only; the activity runs the engine. */
internal class TestCalculationScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: TestCalculationModel,
    private val dexcomShowsValue: Boolean,
    /** The profile version the calculation will use, as the engine receives it; only its limits are shown. */
    private val profile: Input<ProfileSnapshot>,
    private val mealAvailable: Boolean,
    /** Whether the calculation will run with dual delivery: the user's choice or what Bolo preselects (ADR 0038). */
    private val dual: Boolean,
    /** How the stored result is delivered, or null without a computed total. */
    private val delivery: org.bolusai.next.application.BolusDelivery?,
    private val now: () -> Long,
    private val calculate: () -> Unit,
    private val changed: () -> Unit,
    /** ADR 0066: the minute that chooses the segments now, as the request would carry it; for display only. */
    private val segmentMinute: Input<Int>? = null,
    /**
     * ADR 0068: draws «Con este bolo» under the result, inside the same container, so editing a field removes it with
     * the result it was drawn for.
     */
    private val afterResult: ((LinearLayout) -> Unit)? = null,
    /** ADR 0064: «Total / Ya cubiertos / Nuevos» of the chosen imported meal, shown under the carbohydrate source. */
    private val coverageLines: List<String> = emptyList(),
    /**
     * ADR 0077: draws what notes the dose (injection site, amount given, button) right under the total, before the
     * breakdown, inside the same container, so editing a field removes it with the result it was drawn for.
     */
    private val afterTotal: ((LinearLayout) -> Unit)? = null,
    /** ADR 0079: the sick and alcohol switches, which act on the calculation; null draws no card. */
    private val modes: ModesSection? = null,
    /** ADR 0084: the age of the latest Dexcom reading at an instant, so the glucose card says its value and age. */
    private val dexcomAge: (Long) -> org.bolusai.next.application.TestCalculation.DexcomGlucoseAge? = { null },
    /** ADR 0088: whether the dose ledger computes the IOB now; only when it does not is a typed IOB offered. */
    private val iobSource: FallbackIob.Source,
    /**
     * ADR 0087: the safety warnings at an instant for the result on screen, worked out at every repaint (also Bolo's
     * tick); null draws none. They never change nor block the dose.
     */
    private val safety: ((Long) -> org.bolusai.engine.safety.BolusSafetyWarnings)? = null,
    /**
     * ADR 0107: the local minute of the day of a dose noted in the last 90 minutes ([MealAdditionHint]), or null. Only
     * a suggestion to declare the addition; it never declares it.
     */
    private val additionHintMinute: Int? = null,
    /** ADR 0108: from the result to the form, which keeps everything typed. */
    private val backToForm: () -> Unit = {},
    /** ADR 0108: the meal Bolo has chosen, named on the result screen when the calculation used it. */
    private val chosenMeal: org.bolusai.meals.MealRecord? = null,
    /** ADR 0120: the line that says the segments follow another hour than the phone's, or null. For display only. */
    private val zoneLine: String? = null,
    /** ADR 0120: opens the zone in Ajustes → Cálculo; nothing is changed from Bolo. */
    private val openZone: () -> Unit = {},
    /** ADR 0113: opens «He tomado hidratos» from the low-glucose guide; null offers no button. */
    private val rescue: (() -> Unit)? = null,
    /** ADR 0126: the engine's own curve of the insulin still acting, for the drawing of the IOB card; empty draws none. */
    private val insulinLeft: List<ChartDot> = emptyList(),
) {
    private val pieces = Pieces(context)
    private val kit = FormKit(context)
    private fun s(id: Int) = context.getString(id)

    private fun label(parent: LinearLayout, text: String, tag: String? = null, size: Float = 15f, bold: Boolean = false,
                      ink: Int = R.color.primary_text) = kit.views.text(parent, text, tag, size, bold, ink).apply {
        setTextIsSelectable(true)
    }

    private fun option(label: String, tag: String, selected: Boolean, enabled: Boolean = true, next: () -> TestCalculationForm) =
        FormKit.Option(label, tag, selected, enabled) { model.update(next()); changed() }

    private fun field(parent: LinearLayout, hint: Int, tag: String, value: String, result: LinearLayout,
                      update: (String) -> TestCalculationForm) {
        kit.field(parent, s(hint), tag, value) { text ->
            val hadResult = model.result != null
            model.update(update(text))
            if (hadResult) {
                result.removeAllViews()
                label(result, s(R.string.test_calc_invalidated), "test_calc:invalidated")
            }
        }
    }

    private lateinit var inputs: LinearLayout

    private fun fold(title: String, summary: String?, tag: String, default: Boolean): LinearLayout =
        kit.foldRow(inputs, title, summary, null, tag, model.folds[tag] ?: default) { model.folds[tag] = it }

    /** ADR 0126: two inputs side by side as cards, and under them the body of the one that is open. */
    private inner class Tiles {
        private val row = pieces.cells(inputs)
        private val bodies = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            inputs.addView(this, LinearLayout.LayoutParams(-1, -2))
        }

        fun tile(title: String, spoken: String, tag: String, default: Boolean, dashed: Boolean = false,
                 head: (LinearLayout) -> Unit): LinearLayout =
            kit.foldTile(row, bodies, pieces.cell(row, row.isEmpty()), "$title, $spoken", tag,
                model.folds[tag] ?: default, { model.folds[tag] = it }, title, dashed, head)

        /** A small card: the icon, the name of the input and what is chosen now. */
        fun choice(title: String, summary: String, icon: Int, tone: DuoTone, tag: String, default: Boolean): LinearLayout =
            tile(title, summary, tag, default) { header ->
                val line = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    header.addView(this, LinearLayout.LayoutParams(-1, -1))
                }
                line.addView(DuoIcon.plain(context, icon, tone),
                    LinearLayout.LayoutParams(kit.dp(26), kit.dp(26)).apply { marginEnd = kit.dp(12) })
                val words = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    line.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
                }
                kit.views.help(words, title).setPadding(0, 0, 0, 0)
                kit.views.text(words, summary, "$tag:summary", 15f, bold = true).setPadding(0, 0, 0, 0)
            }
    }

    /**
     * The calculation form as folding cards, one per input, each with what is chosen now in its header, and the
     * button and the result under them. A card the current flow does not need starts folded ([BolusLayout]), so the
     * button stays close to the meal. Presentation only: every tag, choice and field is the one the model and the
     * tests know, and a folded card keeps its fields.
     */
    fun render() {
        val form = model.form
        // ADR 0126: on an open foldable the result has its own two columns: the dose and its warnings, then the amount.
        val result = ScreenColumns(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            twoColumns = model.result != null && WideScreen.of(context)
        }
        // ADR 0126: the inputs of the calculation, each in its card; only what needs typing starts open.
        val all = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "test_calc:inputs"
            content.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        kit.choices(all, listOf(
            option(s(R.string.test_calc_carbs_meal), "test_calc:carbs:meal", form.carbsChoice == CarbsChoice.MEAL_SELECTION,
                mealAvailable || form.carbsChoice == CarbsChoice.MEAL_SELECTION) {
                model.form.copy(carbsChoice = CarbsChoice.MEAL_SELECTION)
            },
            option(s(R.string.test_calc_carbs_manual), "test_calc:carbs:manual", form.carbsChoice == CarbsChoice.MANUAL) {
                model.form.copy(carbsChoice = CarbsChoice.MANUAL)
            },
            option(s(R.string.test_calc_carbs_correction), "test_calc:carbs:correction",
                form.carbsChoice == CarbsChoice.CORRECTION) { model.form.copy(carbsChoice = CarbsChoice.CORRECTION) }))
        inputs = kit.group(all, "test_calc:meal_inputs")
        val meal = fold(s(R.string.test_calc_carbs_source), BolusLayout.carbsSummary(form), BolusLayout.CARBS,
            BolusLayout.carbsOpen(form))
        if (form.carbsChoice == CarbsChoice.CORRECTION) {
            kit.views.help(meal, s(R.string.test_calc_correction_help), "test_calc:correction_help")
        }
        // ADR 0107: a declaration of the person, never preselected; a correction bolus has no meal to add to.
        if (form.carbsChoice != CarbsChoice.CORRECTION) {
            kit.choices(meal, listOf(
                option(BolusLayout.ADDITION_WHOLE, "test_calc:addition:off", !form.mealAddition) {
                    model.form.copy(mealAddition = false)
                },
                option(BolusLayout.ADDITION_ADDED, "test_calc:addition:on", form.mealAddition) {
                    model.form.copy(mealAddition = true)
                }))
            if (form.mealAddition) kit.views.help(meal, BolusLayout.ADDITION_HELP, "test_calc:addition:help")
        }
        if (form.carbsChoice == CarbsChoice.MEAL_SELECTION && coverageLines.isNotEmpty()) {
            label(meal, coverageLines.joinToString("\n"), "test_calc:meal_coverage", 14f)
        }
        if (form.carbsChoice == CarbsChoice.MANUAL) {
            kit.views.help(meal, s(R.string.test_calc_unknown_help), "test_calc:blank_help")
            val first = kit.columns(meal)
            field(kit.cell(first), R.string.test_calc_carbs, "test_calc:carbs", form.carbs, result) { model.form.copy(carbs = it) }
            field(kit.cell(first), R.string.test_calc_fiber, "test_calc:fiber", form.fiber, result) { model.form.copy(fiber = it) }
            val second = kit.columns(meal)
            field(kit.cell(second), R.string.test_calc_fat, "test_calc:fat", form.fat, result) { model.form.copy(fat = it) }
            field(kit.cell(second), R.string.test_calc_protein, "test_calc:protein", form.protein, result) {
                model.form.copy(protein = it)
            }
        }

        val glucoseAt = now()
        val age = dexcomAge(glucoseAt)
        inputs = all
        val measures = Tiles()
        val summary = BolusLayout.glucoseSummary(form, glucoseAt, age)
        // ADR 0126: the figure the calculation will use, large; none without one it can use. ADR 0090: its arrow in words.
        val figure = BolusLayout.glucoseFigure(form, glucoseAt, age)
        val glucose = measures.tile(s(R.string.test_calc_glucose_source), BolusLayout.glucoseSummaryDescription(form, age) ?: summary,
            BolusLayout.GLUCOSE, BolusLayout.glucoseOpen(form), dashed = figure == null) { header ->
            kit.views.help(header, s(R.string.test_calc_glucose_source))
            val value = kit.views.text(header, figure ?: context.getString(R.string.no_figure), null, 24f, bold = true,
                ink = if (figure == null) R.color.non_authoritative_text else R.color.primary_text)
            if (figure != null) Pieces.figure(value, 40f, 22f)
            kit.views.help(header, BolusLayout.glucoseFoot(form, glucoseAt, age), "${BolusLayout.GLUCOSE}:summary")
        }
        kit.choices(glucose, listOf(
            option(s(R.string.test_calc_glucose_manual), "test_calc:glucose:manual", form.glucoseChoice == GlucoseChoice.MANUAL) {
                model.form.copy(glucoseChoice = GlucoseChoice.MANUAL)
            },
            option(s(R.string.test_calc_glucose_dexcom), "test_calc:glucose:dexcom", form.glucoseChoice == GlucoseChoice.DEXCOM,
                dexcomShowsValue || form.glucoseChoice == GlucoseChoice.DEXCOM) {
                model.form.copy(glucoseChoice = GlucoseChoice.DEXCOM)
            }))
        if (form.glucoseChoice == GlucoseChoice.MANUAL) {
            field(glucose, R.string.test_calc_glucose, "test_calc:glucose", form.glucoseMgDl, result) {
                model.form.copy(glucoseMgDl = it, glucoseEnteredAtEpochMs = now())
            }
            // ADR 0082: an expired typed glucose is never left looking usable.
            BolusLayout.glucoseExpiredHelp(form, now())?.let { kit.views.help(glucose, it, "test_calc:glucose_expired") }
        }

        renderIob(form, result, measures)
        val plans = Tiles()

        // ADR 0066: the hour the meal is for chooses the segments, as the meal slot of bolus_ai's form. The header and
        // the line under it name the ratio segment in use, so a calculation made before its hour is seen at once.
        val mealTime = plans.choice(BolusLayout.MEAL_TIME_TITLE, BolusLayout.mealTimeSummary(form), R.drawable.ic_clock, DuoTone.BLUE, BolusLayout.MEAL_TIME,
            BolusLayout.mealTimeOpen(form))
        kit.choices(mealTime, listOf(
            option(BolusLayout.MEAL_TIME_NOW, "test_calc:meal_time:now", !form.mealTimeDeclared) {
                model.form.copy(mealTimeDeclared = false)
            },
            option(BolusLayout.MEAL_TIME_OTHER, "test_calc:meal_time:other", form.mealTimeDeclared) {
                model.form.copy(mealTimeDeclared = true)
            }))
        if (form.mealTimeDeclared) {
            kit.field(mealTime, BolusLayout.MEAL_TIME_HINT, "test_calc:meal_time", form.mealTime) { text ->
                val hadResult = model.result != null
                model.update(model.form.copy(mealTime = text))
                if (hadResult) {
                    result.removeAllViews()
                    label(result, s(R.string.test_calc_invalidated), "test_calc:invalidated")
                }
            }.inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
            kit.views.help(mealTime, BolusLayout.MEAL_TIME_HELP, "test_calc:meal_time:help")
        } else if (segmentMinute != null) {
            kit.views.help(mealTime, BolusLayout.ratioSegmentLine(
                org.bolusai.next.application.TestCalculation.ratioSegment(profile, segmentMinute)), "test_calc:meal_time:segment")
        }
        val exercise = plans.choice("Ejercicio", BolusLayout.exerciseSummary(form), R.drawable.ic_exercise, DuoTone.GREEN, BolusLayout.EXERCISE,
            BolusLayout.exerciseOpen(form))
        kit.choices(exercise, listOf(
            option("Sin ejercicio", "test_calc:exercise:none", !form.exercisePlanned) { model.form.copy(exercisePlanned = false) },
            option("Previsto", "test_calc:exercise:planned", form.exercisePlanned) { model.form.copy(exercisePlanned = true) }))
        if (form.exercisePlanned) {
            field(exercise, R.string.test_calc_exercise_minutes, "test_calc:exercise:minutes", form.exerciseMinutes, result) {
                model.form.copy(exerciseMinutes = it)
            }
            kit.choices(exercise, listOf(ExerciseIntensity.LOW to "Baja", ExerciseIntensity.MODERATE to "Moderada",
                ExerciseIntensity.HIGH to "Alta").map { (intensity, name) ->
                option(name, "test_calc:exercise:${intensity.code}", form.exerciseIntensity == intensity) {
                    model.form.copy(exerciseIntensity = intensity)
                }
            })
        }

        // ADR 0120: under the row of the hour and not inside it, so it is seen with the row folded.
        zoneLine?.let { kit.views.inline(inputs, it, "test_calc:zone_difference", true) { openZone() } }

        val ways = Tiles()
        modes?.let { renderModes(it, form, result, ways) }

        // ADR 0038: delivery is a declaration of the user; what Bolo preselects is shown as the selected choice.
        val deliveryCard = ways.choice(DualText.CHOICE_TITLE, if (dual) DualText.CHOICE_DUAL else DualText.CHOICE_SINGLE,
            R.drawable.ic_pen, DuoTone.BLUE, BolusLayout.DELIVERY, false)
        kit.choices(deliveryCard, listOf(
            option(DualText.CHOICE_SINGLE, "test_calc:dual:off", !dual) { model.form.copy(dual = false) },
            option(DualText.CHOICE_DUAL, "test_calc:dual:on", dual) { model.form.copy(dual = true) }))
        kit.views.help(deliveryCard, DualText.CHOICE_HELP)

        // ADR 0107: outside the folded cards, so it is seen with a chosen meal too. A touch only declares the addition.
        additionHintMinute?.let { minute ->
            kit.views.secondary(content, BolusLayout.additionHint(minute), "test_calc:addition:hint", true) {
                model.update(model.form.copy(mealAddition = true))
                changed()
            }
        }
        kit.views.primary(content, s(R.string.test_calc_run), "test_calc:run", true) { calculate() }
        // ADR 0056: a correction bolus in one touch, without unfolding the meal; the header then says so.
        if (form.carbsChoice != CarbsChoice.CORRECTION) {
            kit.views.secondary(content, s(R.string.test_calc_run_correction), "test_calc:run_correction", true) {
                model.update(model.form.copy(carbsChoice = CarbsChoice.CORRECTION))
                calculate()
            }
        }
        content.addView(result, LinearLayout.LayoutParams(-1, -2))
        if (model.result != null) renderUsed(result)
        if (model.invalidated) label(result, s(R.string.test_calc_invalidated), "test_calc:invalidated")
        if (model.recalculated && model.result != null) label(result, s(R.string.test_calc_recalculated), "test_calc:recalculated")
        // ADR 0088: a typed glucose that is hard to believe is asked about before the result is shown.
        val pending = model.pendingQuestion()
        if (pending is EntryChecks.Question.Glucose) renderQuestion(result, pending)
        else model.result?.let { renderResult(result, it) }
        // ADR 0108: with a result, Bolo is the screen to accept it. The form stays behind, not shown, with what was typed.
        if (model.result != null) content.children.filter { it !== result }.forEach { it.isVisible = false }
    }

    /** ADR 0108: what the result was calculated from, at a glance, and the way back to change it. */
    private fun renderUsed(result: LinearLayout) {
        val form = model.form
        val at = now()
        val age = dexcomAge(at)
        val box = kit.views.card(result, "test_calc:used")
        // The way back sits beside the two lines, so the dose and its button stay near the top.
        val row = LinearLayout(context).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        val card = if (pieces.stacks) box else LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }.also {
            box.addView(row, LinearLayout.LayoutParams(-1, -2))
            row.addView(it, LinearLayout.LayoutParams(0, -2, 1f))
        }
        label(card, BolusLayout.usedCarbs(form, chosenMeal), "test_calc:used:carbs", 14f)
        label(card, "Glucosa: " + BolusLayout.glucoseSummary(form, at, age), "test_calc:used:glucose", 14f).apply {
            BolusLayout.glucoseSummaryDescription(form, age)?.let { contentDescription = "Glucosa: $it" }
        }
        kit.views.inline(if (pieces.stacks) box else row, BolusLayout.CHANGE, "test_calc:change", true) { backToForm() }
    }

    /**
     * ADR 0088: the IOB card. With the dose ledger computing the IOB there is nothing to type; without it, the real
     * cause and the fallback field. Blank stays unknown and blocks; nothing is assumed.
     */
    private fun renderIob(form: TestCalculationForm, result: LinearLayout, measures: Tiles) {
        val summary = BolusLayout.iobSummary(iobSource, form)
        val ledger = iobSource as? FallbackIob.Source.Ledger
        val iob = measures.tile("Insulina activa (IOB)", summary, BolusLayout.IOB, BolusLayout.iobOpen(iobSource),
            dashed = ledger == null && form.iobUnits.isBlank()) { header ->
            kit.views.help(header, "IOB")
            val figure = ledger?.let { TestCalculationText.units(it.units) } ?: form.iobUnits.trim().ifEmpty { null }
            val line = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                header.addView(this, LinearLayout.LayoutParams(-1, -2))
            }
            val value = kit.views.text(line, figure?.let { "$it U" } ?: context.getString(R.string.no_figure), null, 24f, bold = true,
                ink = if (figure == null) R.color.non_authoritative_text else R.color.primary_text)
            value.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            // Three decimals need room: the figure shrinks before its card cuts it.
            if (figure != null) Pieces.figure(value, if (figure.length > 4) 28f else 40f, 16f)
            if (ledger != null && insulinLeft.size > 1) line.addView(InsulinLeft(context).show(insulinLeft),
                LinearLayout.LayoutParams(kit.dp(44), kit.dp(30)))
            kit.views.help(header, summary.substringBefore(" · "), "${BolusLayout.IOB}:summary")
        }
        when (val source = iobSource) {
            is FallbackIob.Source.Ledger -> kit.views.help(iob, EntryCheckText.IOB_LEDGER_HELP, "test_calc:iob:ledger")
            is FallbackIob.Source.Unavailable -> {
                label(iob, EntryCheckText.iobUnavailable(source), "test_calc:iob:unavailable", 14f, ink = R.color.error_text)
                field(iob, R.string.test_calc_iob, "test_calc:iob", form.iobUnits, result) { model.form.copy(iobUnits = it) }
                kit.views.help(iob, EntryCheckText.IOB_FALLBACK_HELP, "test_calc:iob:help")
            }
        }
    }

    /**
     * ADR 0088: a question about a value of the calculation, with its two answers. It is drawn from the model on every
     * paint, so Bolo's tick paints the same question again and never closes it; a new result asks its own question.
     */
    private fun renderQuestion(parent: LinearLayout, question: EntryChecks.Question) {
        val kind = if (question is EntryChecks.Question.Glucose) "glucose" else "dose"
        val card = kit.views.card(parent, "test_calc:question:$kind", R.color.accent_surface)
        label(card, EntryCheckText.title(question), "test_calc:question:$kind:title", 17f, true)
        label(card, EntryCheckText.question(question), "test_calc:question:$kind:text")
        // ADR 0087 with 0088: the dose waits for the answer, the safety warnings do not.
        if (question is EntryChecks.Question.Glucose) renderSafety(card, safety?.invoke(now()))
        kit.views.primary(card, EntryCheckText.YES, "test_calc:question:$kind:yes", true) {
            if (model.confirm(question)) changed()
        }
        kit.views.secondary(card, EntryCheckText.FIX, "test_calc:question:$kind:fix", true) {
            if (model.correct(question)) changed()
        }
    }

    /**
     * ADR 0079: the two switches where they act, with what is on in the header. A switch is stored at once; the cause of
     * one that could not be stored is shown right under them. With sick mode on, the ketone field and the advice; with
     * alcohol mode on, until when and its advice. Advice never changes a dose.
     */
    private fun renderModes(section: ModesSection, form: TestCalculationForm, result: LinearLayout, ways: Tiles) {
        val now = now()
        val state = org.bolusai.next.application.TemporaryModeInputs.state(section.state)
        val card = ways.choice(TemporaryModeText.TITLE, TemporaryModeText.summary(section.state, now, section.zone), R.drawable.ic_thermo,
            DuoTone.AMBER, BolusLayout.MODES,
            state?.sickOn == true || state?.alcoholOnAt(now) == true || section.state is org.bolusai.next.application.TemporaryModeRead.Failed)
        val sickOn = state?.sickOn == true
        val alcoholOn = state?.alcoholOnAt(now) == true
        ModeToggles.render(kit, card, "test_calc", state != null, sickOn, alcoholOn, { section.setSick(it) },
            { section.setAlcohol(it) })
        val problem = section.rejection ?: org.bolusai.next.application.TemporaryModeInputs.unknownCause(section.state)
        if (problem != null) {
            label(card, TemporaryModeText.cause(problem) ?: problem, "test_calc:modes:error", 14f, ink = R.color.error_text)
        }
        if (sickOn) {
            label(card, "Modo enfermo desde ${TemporaryModeText.dayTime(state!!.sickSinceEpochMs!!, section.zone)}",
                "test_calc:sick:since", 14f, ink = R.color.secondary_text)
            // ADR 0079: an external test, blood or urine; «Sin medir» by default, never 0.
            kit.choices(card, listOf(
                option(TemporaryModeText.KETONES_NOT_MEASURED, "test_calc:ketones:none",
                    form.ketoneTest == KetoneTest.NOT_MEASURED) { model.form.copy(ketoneTest = KetoneTest.NOT_MEASURED) },
                option(TemporaryModeText.KETONES_BLOOD, "test_calc:ketones:blood", form.ketoneTest == KetoneTest.BLOOD) {
                    model.form.copy(ketoneTest = KetoneTest.BLOOD, ketonesEnteredAtEpochMs = now())
                },
                option(TemporaryModeText.KETONES_URINE, "test_calc:ketones:urine", form.ketoneTest == KetoneTest.URINE) {
                    model.form.copy(ketoneTest = KetoneTest.URINE, ketonesEnteredAtEpochMs = now())
                }))
            if (form.ketoneTest == KetoneTest.BLOOD) {
                kit.field(card, TemporaryModeText.KETONES_HINT, "test_calc:ketones", form.ketones) { text ->
                    val hadResult = model.result != null
                    model.update(model.form.copy(ketones = text, ketonesEnteredAtEpochMs = now()))
                    if (hadResult) {
                        result.removeAllViews()
                        label(result, s(R.string.test_calc_invalidated), "test_calc:invalidated")
                    }
                }.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            }
            if (form.ketoneTest == KetoneTest.URINE) {
                kit.choices(card, TemporaryModeText.URINE_LEVELS.map { (level, text) ->
                    option(text, "test_calc:ketones:urine:${level.code}", form.urineKetones == level) {
                        model.form.copy(urineKetones = level, ketonesEnteredAtEpochMs = now())
                    }
                })
            }
            kit.views.help(card, TemporaryModeText.KETONES_HELP, "test_calc:ketones:help")
            if (form.ketoneTest == KetoneTest.NOT_MEASURED) {
                kit.views.help(card, TemporaryModeText.NO_METER_ADVICE.joinToString("\n") { "• $it" }, "test_calc:sick:no_meter")
            }
            kit.views.help(card, TemporaryModeText.SICK_ADVICE.joinToString("\n") { "• $it" }, "test_calc:sick:advice")
        }
        if (alcoholOn) {
            label(card, "Modo alcohol hasta ${TemporaryModeText.dayTime(state!!.alcoholUntilEpochMs!!, section.zone)}",
                "test_calc:alcohol:until", 14f, ink = R.color.secondary_text)
            kit.views.help(card, TemporaryModeText.ALCOHOL_ADVICE.joinToString("\n") { "• $it" }, "test_calc:alcohol:advice")
        }
    }

    /**
     * ADR 0087: the guide when Bolo stopped for low glucose, level 2 the most prominent, then the rapid fall check in its
     * three states. ADR 0088: also drawn under a pending glucose question, so a real low is never left without its guide
     * while the person answers; they never change nor block the dose.
     */
    private fun renderSafety(card: LinearLayout, warnings: org.bolusai.engine.safety.BolusSafetyWarnings?) {
        warnings?.hypoGuide?.let { guide ->
            val level2 = guide == org.bolusai.engine.safety.HypoGuide.LEVEL_2
            BolusSafetyText.hypoGuide(guide).forEachIndexed { index, line ->
                label(card, line, "test_calc:safety:hypo_guide:$index", if (level2 && index == 0) 18f else 16f,
                    bold = true, ink = R.color.error_text)
            }
            rescue?.let { kit.views.secondary(card, RescueText.TITLE, "test_calc:safety:rescue", true, it) }
        }
        warnings?.rapidFall?.let { check ->
            val urgent = BolusSafetyText.urgent(check)
            label(card, BolusSafetyText.rapidFall(check), "test_calc:safety:rapid_fall", if (urgent) 16f else 14f,
                bold = urgent, ink = if (urgent) R.color.error_text else R.color.secondary_text)
        }
    }

    /**
     * The total, its warnings and the button that notes it are seen together from the top (ADR 0108). The pen is an
     * ornament: when it would push the button out of view it is drawn smaller, or not at all, before the first frame.
     * What is still missing comes from the card of the data used, which scrolls up a little; never from the total.
     */
    private fun yieldToButton(parent: LinearLayout, pen: PenPicture) {
        parent.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            // What is above the button may still settle after the first frame, so it looks again for a moment.
            private val until = android.os.SystemClock.uptimeMillis() + 1_500

            private var placed = 0

            override fun onPreDraw(): Boolean {
                if (!parent.isAttachedToWindow || android.os.SystemClock.uptimeMillis() > until) {
                    parent.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
                val scroll = generateSequence<View>(parent) { it.parent as? View }.firstOrNull { it is ScrollView } ?: return true
                val button = parent.findViewWithTag<View>("doses:register_total") ?: return true
                fun top(view: View) = IntArray(2).also(view::getLocationInWindow)[1]
                val over = top(button) + button.height - top(scroll) + scroll.scrollY - scroll.height
                if (over <= 0 || scroll.scrollY != placed) return true
                if (pen.isGone) {
                    val card = parent.findViewWithTag<View>("test_calc:card:result") ?: return true
                    scroll.scrollTo(0, minOf(over, top(card) - top(scroll) + scroll.scrollY))
                    val moved = scroll.scrollY != placed
                    placed = scroll.scrollY
                    return !moved
                }
                // A little short, the pen gets smaller; only when that is not enough does it go.
                if (!pen.shrink(over)) pen.isGone = true
                return false
            }
        })
    }

    /**
     * ADR 0126: what the total is made of, the meal in amber and the correction in blue, with the engine's own amounts
     * ([DoseParts]). When rounding, exercise or a limit moved the total, a line says it, so the parts never look like it.
     */
    private fun renderOrigin(card: LinearLayout, result: CandidateResult) {
        val parts = DoseParts.of(result) ?: return
        // One part alone needs no bar: its line says it all.
        if (parts.lowered == 0.0 && parts.meal > 0 && parts.correction > 0) pieces.drawing(card, PartsBar(context).show(listOf(Part(parts.meal, R.color.carbs_fill) to false,
            Part(parts.correction, R.color.accent) to false)), 34, 6)
        val names = pieces.cells(card)
        parts.lines().forEachIndexed { index, (text, ink) ->
            label(names, text, "test_calc:part:$index", 15f, true, ink).apply {
                if (names.orientation == LinearLayout.HORIZONTAL) layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                if (index > 0 && names.orientation == LinearLayout.HORIZONTAL) gravity = android.view.Gravity.END
            }
        }
    }

    private fun renderResult(parent: LinearLayout, result: CandidateResult) {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "test_calc:card:result"
            clipChildren = false
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = kit.dp(12) })
        }
        val computed = result.total as? StepOutcome.Computed
        if (computed == null) card.addView(MissingFigure(context),
            LinearLayout.LayoutParams(-1, kit.dp(150)).apply { topMargin = kit.dp(8); bottomMargin = kit.dp(12) })
        // ADR 0126: the dose large, on the pen it is dialled on; blocked, the words and no figure.
        val dual = delivery as? org.bolusai.next.application.BolusDelivery.Dual
        label(card, if (computed != null) context.getString(R.string.test_calc_total, TestCalculationText.units(computed.units))
            else s(R.string.test_calc_total_blocked), "test_calc:total", 26f, true).apply {
            gravity = android.view.Gravity.CENTER
            if (computed != null) {
                contentDescription = context.getString(R.string.test_calc_total_spoken, TestCalculationText.units(computed.units))
                includeFontPadding = false
                Pieces.figure(this, 72f, 30f)
            }
        }
        if (computed != null) {
            yieldToButton(parent, pieces.pen(card, TestCalculationText.units(dual?.nowUnits ?: computed.units), basal = false, tight = true))
            dual?.let {
                val bar = PartsBar(context).show(listOf(Part(it.nowUnits, R.color.accent) to false, Part(it.laterUnits, R.color.accent) to true))
                pieces.drawing(card, bar, 34, 6)
            }
            renderOrigin(card, result)
        }
        // ADR 0066: a dose computed for a declared hour says so, under the total.
        if (model.form.mealTimeDeclared) (model.request?.localMinuteOfDay as? Input.Provided)?.value?.let {
            label(card, BolusLayout.declaredTimeLine(it), "test_calc:meal_time:used", 14f)
        }
        DualText.delivery(delivery).forEachIndexed { index, line ->
            label(card, line, "test_calc:delivery:$index", 17f, true)
        }
        // A blocked total says at once what is missing, once each; the step by step list is in the folded breakdown.
        if (result.total is StepOutcome.Blocked) {
            TestCalculationText.blockedCauses(result).forEachIndexed { index, line ->
                label(card, "• $line", "test_calc:cause:$index", 15f, ink = R.color.error_text)
            }
        }
        // ADR 0087: next to the result, never instead of it: the dose above is the same with or without them.
        val warnings = safety?.invoke(now())
        renderSafety(card, warnings)
        // ADR 0069: one discreet line, the wait or why none is advised; the dose above never depends on it.
        model.preBolus?.let {
            label(card, TestCalculationText.preBolus(it.outcome), "test_calc:pre_bolus", 14f, ink = R.color.secondary_text)
        }
        // ADR 0079: the supplement or why none, and the correction alcohol mode withheld.
        TemporaryModeText.resultLines(result, modes?.zone ?: ZoneId.systemDefault()).forEachIndexed { index, line ->
            label(card, line, "test_calc:modes:$index", 15f, true)
        }
        // ADR 0107: the correction an addition to a meal did not add, with its figure.
        TestCalculationText.mealAdditionLine(result)?.let { label(card, it, "test_calc:addition:withheld", 15f, true) }
        val shown = TestCalculationText.shownWarnings(result.warnings)
        if (shown.isNotEmpty()) label(card, s(R.string.test_calc_warnings), bold = true)
        shown.forEach {
            label(card, "• " + TestCalculationText.warning(it), "test_calc:warning:$it", 14f,
                bold = TemporaryModeText.urgent(it), ink = if (TemporaryModeText.urgent(it)) R.color.error_text else R.color.primary_text)
        }
        // ADR 0088: what the person declared for this result, and a high dose asked about before it can be noted.
        EntryCheckText.declaredLines(model.declared()).forEachIndexed { index, line ->
            label(card, line, "test_calc:declared:$index", 14f, ink = R.color.secondary_text)
        }
        val pending = model.pendingQuestion()
        parent.startRight()
        if (pending is EntryChecks.Question.Dose) renderQuestion(parent, pending) else afterTotal?.invoke(parent)

        // ADR 0108: how the total came out, under the button that notes the dose, so total, warnings and button are seen
        // together; nothing that warns about the dose is here.
        val origin = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        parent.addView(origin, LinearLayout.LayoutParams(-1, -2))
        if (computed != null) DoseParts.of(result)?.notes(computed.units)?.forEachIndexed { index, line ->
            label(origin, line, "test_calc:part:note:$index", 14f, ink = R.color.secondary_text)
        }
        // ADR 0074: with Autosens on, the ratio it applied and why, or the real cause that left it at 1.
        model.autosens?.let { run ->
            AutosensText.bolusLines(run, result).forEachIndexed { index, line ->
                label(origin, line, "test_calc:autosens:$index", 14f, ink = R.color.secondary_text)
            }
        }
        // ADR 0090: when the sensor arrow moved the dose, one short line; why it did or not is in the details.
        TrendRoundingText.resultLine(result)?.let { label(origin, it, "test_calc:trend_rounding", 14f, ink = R.color.secondary_text) }
        model.calculatedAtEpochMs?.let {
            label(origin, context.getString(R.string.test_calc_calculated_at,
                DateTimeFormatter.ofPattern("HH:mm:ss").format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()))),
                size = 12f, ink = R.color.secondary_text)
        }

        val details = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "test_calc:details"
            visibility = if (model.detailsOpen) android.view.View.VISIBLE else android.view.View.GONE
        }
        kit.views.secondary(parent, s(R.string.test_calc_details), "test_calc:details_toggle", true) {
            model.detailsOpen = !model.detailsOpen
            details.visibility = if (model.detailsOpen) android.view.View.VISIBLE else android.view.View.GONE
        }
        parent.addView(details, LinearLayout.LayoutParams(-1, -2))
        val breakdown = kit.views.card(details, "test_calc:card:breakdown")
        result.steps.forEach { step ->
            val name = s(TestCalculationText.stepLabel(step.step))
            label(breakdown, when (val outcome = step.outcome) {
                is StepOutcome.Computed -> context.getString(R.string.test_calc_step_computed, name, TestCalculationText.outcome(outcome))
                is StepOutcome.Blocked -> context.getString(R.string.test_calc_step_blocked, name, TestCalculationText.outcome(outcome))
            }, "test_calc:step:${step.step.code}", bold = true)
            (step.outcome as? StepOutcome.Computed)?.facts?.forEach {
                label(breakdown, context.getString(R.string.test_calc_fact, it.key, TestCalculationText.units(it.value)),
                    size = 13f, ink = R.color.secondary_text)
            }
        }
        TemporaryModeText.tddLine(result)?.let { label(breakdown, it, "test_calc:sick_tdd", 13f, ink = R.color.secondary_text) }
        TrendRoundingText.detailLines(result).forEachIndexed { index, line ->
            label(breakdown, line, "test_calc:trend_rounding_detail:$index", 13f, ink = R.color.secondary_text)
        }
        model.iob?.let { iob -> TestCalculationText.iob(iob).forEachIndexed { index, line ->
            label(breakdown, line, if (index == 0) "test_calc:iob_detail" else null, 13f, ink = R.color.secondary_text)
        } }
        warnings?.let { BolusSafetyText.details(it) }?.forEachIndexed { index, line ->
            label(breakdown, line, "test_calc:safety:detail:$index", 13f, ink = R.color.secondary_text)
        }
        afterResult?.invoke(parent)
    }
}
