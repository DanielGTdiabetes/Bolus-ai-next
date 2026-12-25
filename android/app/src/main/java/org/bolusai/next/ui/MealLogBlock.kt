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
import org.bolusai.next.rescue.RescueText
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs
import java.time.ZoneId

/**
 * State of the local meal log noted in Historial (ADR 0037, ADR 0047). It reads on demand and after every append; the log is the
 * source of truth, this model only caches the last read and the text being typed.
 */
internal class MealLogModel(
    private val store: ClosableMealLog,
    val log: MealHistoryLog,
    /** ADR 0086: told after every read, which follows every append, so the missed-bolus reminder looks again. */
    private val loaded: () -> Unit = {},
) : ViewModel() {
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
        loaded()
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
    const val TITLE = "Anotar comida"
    /** Fold of the meal notes in Historial. */
    const val FOLD = "meals_log:card"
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
    /** Shown next to the button that notes a calculated total, so the user knows what will be stored with it. */
    const val WITH_DOSE = "Al registrar el bolo se anota también la comida del cálculo."
    const val WITH_DOSE_NOT_STARTED = "La comida del cálculo no se anotará: el registro de comidas está sin empezar."
    const val INVALID = "meal_log.quantity_missing_or_invalid"

    fun failed(code: String) = "Registro de comidas no disponible ($code). Los hidratos activos quedan bloqueados."

    fun rejected(code: String) = "No se ha guardado ($code)"

    fun grams(text: String) = text.replace('.', ',')

    /** What was stated about a meal, without its time: carbohydrates always, the rest only when it was stated. */
    fun content(meal: MealEvent.Meal): String = (listOf("${grams(meal.carbsText)} g HC") +
        listOfNotNull(meal.fiberText?.let { "fibra ${grams(it)} g" }, meal.fatText?.let { "grasa ${grams(it)} g" },
            meal.proteinText?.let { "proteína ${grams(it)} g" }, meal.name)).joinToString(" · ")

    /** ADR 0113: how an entry is named; the name typed by the person never decides it. */
    fun kind(meal: MealEvent.Meal): String = if (meal.rescue) RescueText.NAME else "Comida"

    fun meal(meal: MealEvent.Meal, zone: ZoneId) = "${DoseHistoryText.time(meal.takenAtEpochMs, zone)} · " +
        (if (meal.rescue) "${kind(meal)} · " else "") + content(meal)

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

/**
 * The meal log in Historial (ADR 0047): start it, or note a meal taken now. The meals themselves are listed, edited and
 * voided by Historial. Builds views only; the activity confirms and appends.
 */
internal class MealNotesScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: MealLogModel,
    private val start: () -> Unit,
    private val note: () -> Unit,
    private val folds: MutableMap<String, Boolean>,
) {
    private val kit = FormKit(context)

    fun render() {
        val read = model.state
        val started = (read as? MealLogRead.Available)?.state?.trackingSinceEpochMs != null
        val box = kit.fold(content, MealLogText.TITLE, null, MealLogText.FOLD, folds[MealLogText.FOLD] ?: !started) {
            folds[MealLogText.FOLD] = it
        }
        fun label(text: String, tag: String, ink: Int = R.color.primary_text) =
            kit.views.text(box, text, tag, 15f, false, ink).apply { setTextIsSelectable(true) }
        model.rejection?.let { label(MealLogText.rejected(it), "meals_log:rejected", R.color.error_text) }
        when (read) {
            null -> label(MealLogText.failed("cob.history.read_pending"), "meals_log:state", R.color.error_text)
            is MealLogRead.Failed -> label(MealLogText.failed(read.code), "meals_log:state", R.color.error_text)
            is MealLogRead.Available -> if (!started) {
                label(MealLogText.NOT_STARTED, "meals_log:state")
                kit.views.secondary(box, MealLogText.START, "meals_log:start", true, start)
            } else {
                val first = kit.columns(box)
                kit.field(kit.cell(first), MealLogText.CARBS_HINT, "meals_log:carbs", model.typedCarbs) { model.typedCarbs = it }
        kit.foldIcon(content, MealLogText.FOLD, R.drawable.ic_meal, DuoTone.CARBS)
                kit.field(kit.cell(first), MealLogText.FIBER_HINT, "meals_log:fiber", model.typedFiber) { model.typedFiber = it }
                val second = kit.columns(box)
                kit.field(kit.cell(second), MealLogText.FAT_HINT, "meals_log:fat", model.typedFat) { model.typedFat = it }
                kit.field(kit.cell(second), MealLogText.PROTEIN_HINT, "meals_log:protein", model.typedProtein) {
                    model.typedProtein = it
                }
                kit.views.secondary(box, MealLogText.NOTE, "meals_log:note", true, note)
            }
        }
    }
}
