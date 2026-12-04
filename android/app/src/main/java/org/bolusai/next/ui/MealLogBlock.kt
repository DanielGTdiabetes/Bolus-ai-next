package org.bolusai.next.ui

import android.content.Context
import android.widget.LinearLayout
import androidx.lifecycle.ViewModel
import org.bolusai.meallog.MealAppendOutcome
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealHistoryLog
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealNote
import org.bolusai.next.R
import org.bolusai.next.meallog.ClosableMealLog
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs
import java.time.ZoneId

/**
 * State of the local meal log shown in Bolo (ADR 0037). It reads on demand and after every append; the log is the
 * source of truth, this model only caches the last read and the text being typed.
 */
internal class MealLogModel(private val store: ClosableMealLog, val log: MealHistoryLog) : ViewModel() {
    var state: MealLogRead? = null
        private set
    /** Stable code of the last rejected append, shown until the next action. */
    var rejection: String? = null
        private set
    var typedCarbs: String = ""
    var typedFiber: String = ""
    var typedFat: String = ""
    var typedProtein: String = ""

    fun load() {
        state = log.read()
    }

    /** Applies the outcome of an append and reads the log again. Returns whether the event is stored. */
    fun applied(outcome: MealAppendOutcome): Boolean {
        rejection = (outcome as? MealAppendOutcome.Rejected)?.code
        load()
        return outcome !is MealAppendOutcome.Rejected
    }

    fun clearTyped() {
        typedCarbs = ""
        typedFiber = ""
        typedFat = ""
        typedProtein = ""
    }

    override fun onCleared() = store.close()
}

/** Pure text of the meal log, testable without views. */
internal object MealLogText {
    const val TITLE = "Registro de comidas (local)"
    const val NOT_STARTED = "Registro sin empezar. Desde que lo empieces, anota aquí todo lo que comas con hidratos: " +
        "los hidratos activos (COB) se bloquean hasta que el registro cubra las últimas 4 horas."
    const val START = "Empezar el registro de comidas ahora"
    const val START_QUESTION = "¿Empezar el registro ahora? A partir de este momento declaras que todo lo que comas " +
        "con hidratos quedará anotado aquí. No se puede deshacer."
    const val CARBS_HINT = "Hidratos (g)"
    const val FIBER_HINT = "Fibra (g)"
    const val FAT_HINT = "Grasa (g)"
    const val PROTEIN_HINT = "Proteína (g)"
    const val NOTE = "Anotar esta comida como tomada ahora"
    const val VOID = "Anular"
    const val EMPTY = "Sin comidas anotadas"
    /** Shown next to the button that notes a calculated total, so the user knows what will be stored with it. */
    const val WITH_DOSE = "Al registrar el bolo se anota también la comida del cálculo."
    const val WITH_DOSE_NOT_STARTED = "La comida del cálculo no se anotará: el registro de comidas está sin empezar."
    /** Display page of the meal list; a technical constant. */
    const val PAGE = 10
    const val INVALID = "meal_log.quantity_missing_or_invalid"

    fun since(epochMs: Long, zone: ZoneId) = "Registro completo declarado desde ${DoseHistoryText.time(epochMs, zone)}"

    fun failed(code: String) = "Registro de comidas no disponible ($code). Los hidratos activos quedan bloqueados."

    fun rejected(code: String) = "No se ha guardado ($code)"

    fun grams(text: String) = text.replace('.', ',')

    /** What was stated about a meal, without its time: carbohydrates always, the rest only when it was stated. */
    fun content(meal: MealEvent.Meal): String = (listOf("${grams(meal.carbsText)} g HC") +
        listOfNotNull(meal.fiberText?.let { "fibra ${grams(it)} g" }, meal.fatText?.let { "grasa ${grams(it)} g" },
            meal.proteinText?.let { "proteína ${grams(it)} g" }, meal.name)).joinToString(" · ")

    fun meal(meal: MealEvent.Meal, zone: ZoneId) = "${DoseHistoryText.time(meal.takenAtEpochMs, zone)} · ${content(meal)}"

    fun page(total: Int) = "Se muestran las $PAGE comidas más recientes de $total; todas cuentan para el COB."

    fun voided(count: Int) = "Comidas anuladas (se conservan en el registro): $count"

    fun noteQuestion(note: MealNote) = "¿Anotar ${grams(note.carbsText)} g de hidratos como tomados ahora?"

    fun voidQuestion(meal: MealEvent.Meal, zone: ZoneId) =
        "¿Anular la comida ${meal(meal, zone)}? Dejará de contar en los hidratos activos."

    /**
     * The typed meal as a note, or null when the carbohydrates are blank or any typed amount is not a valid decimal. A
     * blank optional nutrient is unknown, never zero.
     */
    fun note(carbs: String, fiber: String, fat: String, protein: String): MealNote? {
        fun parse(text: String, required: Boolean): Pair<Boolean, String?> = when (val parsed = DecimalInputs.parse(text)) {
            DecimalInput.Blank -> !required to null
            is DecimalInput.Invalid -> false to null
            is DecimalInput.Valid -> true to parsed.value.text
        }
        val values = listOf(parse(carbs, true), parse(fiber, false), parse(fat, false), parse(protein, false))
        if (values.any { !it.first }) return null
        return MealNote(checkNotNull(values[0].second), values[1].second, values[2].second, values[3].second)
    }
}

/** Views of the meal log inside Bolo. Builds views only; the activity confirms and appends. */
internal class MealLogScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: MealLogModel,
    private val zone: ZoneId,
    private val start: () -> Unit,
    private val note: () -> Unit,
    private val void: (MealEvent.Meal) -> Unit,
    /** Folded sections of Bolo, or null to draw a plain card. */
    private val folds: MutableMap<String, Boolean>? = null,
    /** Whether the section starts open while the user has not folded or unfolded it. */
    private val open: Boolean = true,
) {
    private val kit = FormKit(context)
    private lateinit var box: LinearLayout

    private fun label(text: String, tag: String? = null, size: Float = 15f, bold: Boolean = false,
                      ink: Int = R.color.primary_text) = kit.views.text(box, text, tag, size, bold, ink).apply {
        setTextIsSelectable(true)
    }

    private fun button(text: String, tag: String, run: () -> Unit) = kit.views.secondary(box, text, tag, true, run)

    fun render() {
        // In Bolo the section folds (owner request 2026-12-04); [folds] keeps what the user chose while it repaints.
        box = folds?.let { kept -> kit.fold(content, MealLogText.TITLE, null, BolusLayout.MEAL_LOG, kept[BolusLayout.MEAL_LOG] ?: open) {
            kept[BolusLayout.MEAL_LOG] = it } } ?: kit.card(content, MealLogText.TITLE, "meals_log:card")
        model.rejection?.let { label(MealLogText.rejected(it), "meals_log:rejected", ink = R.color.error_text) }
        when (val read = model.state) {
            null -> label(MealLogText.failed("cob.history.read_pending"), "meals_log:state")
            is MealLogRead.Failed -> label(MealLogText.failed(read.code), "meals_log:state")
            is MealLogRead.Available -> {
                val since = read.state.trackingSinceEpochMs
                if (since == null) {
                    label(MealLogText.NOT_STARTED, "meals_log:state")
                    button(MealLogText.START, "meals_log:start", start)
                    return
                }
                label(MealLogText.since(since, zone), "meals_log:state")
                val first = kit.columns(box)
                kit.field(kit.cell(first), MealLogText.CARBS_HINT, "meals_log:carbs", model.typedCarbs) { model.typedCarbs = it }
                kit.field(kit.cell(first), MealLogText.FIBER_HINT, "meals_log:fiber", model.typedFiber) { model.typedFiber = it }
                val second = kit.columns(box)
                kit.field(kit.cell(second), MealLogText.FAT_HINT, "meals_log:fat", model.typedFat) { model.typedFat = it }
                kit.field(kit.cell(second), MealLogText.PROTEIN_HINT, "meals_log:protein", model.typedProtein) {
                    model.typedProtein = it
                }
                button(MealLogText.NOTE, "meals_log:note", note)
                if (read.state.meals.isEmpty()) label(MealLogText.EMPTY, "meals_log:empty", 13f)
                // Newest first. A display page: every stored meal still enters the COB whether or not it is listed.
                if (read.state.meals.size > MealLogText.PAGE) {
                    label(MealLogText.page(read.state.meals.size), "meals_log:page", 13f, ink = R.color.secondary_text)
                }
                read.state.meals.sortedByDescending { it.takenAtEpochMs }.take(MealLogText.PAGE).forEach { meal ->
                    kit.views.divider(box)
                    label(MealLogText.meal(meal, zone), "meals_log:meal:${meal.eventId}", 14f)
                    kit.views.inline(box, MealLogText.VOID, "meals_log:void:${meal.eventId}", true) { void(meal) }
                }
                if (read.state.voided.isNotEmpty()) {
                    label(MealLogText.voided(read.state.voided.size), "meals_log:voided", 13f, ink = R.color.secondary_text)
                }
            }
        }
    }
}
