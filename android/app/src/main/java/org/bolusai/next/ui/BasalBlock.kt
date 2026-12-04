package org.bolusai.next.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.ViewModel
import org.bolusai.basal.BasalAppendOutcome
import org.bolusai.basal.BasalDoseLog
import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalEvents
import org.bolusai.basal.BasalLogCodes
import org.bolusai.basal.BasalLogRead
import org.bolusai.next.R
import org.bolusai.next.basal.ClosableBasalLog
import org.bolusai.profile.CanonicalDecimal
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

/**
 * The form of Basal (ADR 0046): a new dose when [targetId] is null, else the correction of that dose. The texts are
 * what the user sees and types; [eventId] is the idempotency key, chosen when the form opens and kept across retries.
 */
internal data class BasalForm(
    val targetId: String?,
    val eventId: String,
    val units: String = "",
    val whenText: String,
    val note: String = "",
)

/** What a «Guardar» of the form amounts to. Nothing is stored when a correction still shows the dose as it is. */
internal sealed interface BasalChange {
    data object Unchanged : BasalChange
    data class Invalid(val code: String) : BasalChange
    data class Dose(val unitsText: String, val takenAtEpochMs: Long, val effectiveDate: String, val note: String?) :
        BasalChange
}

/**
 * Pure rules of the Basal form (ADR 0046). As bolus_ai's form, a new dose starts with the date and time of now and no
 * units: the user types the dose. It never invents a value: blank or zero units are rejected, a time that the zone of
 * the phone skips or repeats is rejected, and the day of the dose is the local day of the typed time.
 */
internal object BasalEditing {
    const val UNITS_INVALID = "basal.form.units_missing_or_invalid"
    const val NOTE_INVALID = "basal.form.note_invalid"

    fun new(eventId: String, nowEpochMs: Long, zone: ZoneId) =
        BasalForm(null, eventId, whenText = HistoryEditing.whenText(nowEpochMs, zone))

    fun edit(dose: BasalEvent.Dose, eventId: String, zone: ZoneId) = BasalForm(dose.eventId, eventId,
        units = DoseHistoryText.units(dose.unitsText), whenText = HistoryEditing.whenText(dose.takenAtEpochMs, zone),
        note = dose.note.orEmpty())

    private val WHEN = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm").withResolverStyle(ResolverStyle.STRICT)

    fun read(form: BasalForm, original: BasalEvent.Dose?, zone: ZoneId): BasalChange {
        val stored = original?.unitsText
        val parsed = if (stored != null && form.units.trim() == DoseHistoryText.units(stored)) {
            DecimalInput.Valid(CanonicalDecimal(stored))
        } else DecimalInputs.parse(form.units)
        val units = (parsed as? DecimalInput.Valid)?.value?.text?.takeIf { it != "0" }
            ?: return BasalChange.Invalid(UNITS_INVALID)
        val (at, timeCode) = HistoryEditing.instant(form.whenText, zone, original?.takenAtEpochMs)
        if (at == null) return BasalChange.Invalid(checkNotNull(timeCode))
        // The stored day stays when the time still shows the stored instant; otherwise it is the typed local day.
        val day = if (original != null && at == original.takenAtEpochMs) original.effectiveDate
        else LocalDateTime.parse(form.whenText.trim(), WHEN).toLocalDate().toString()
        val note = form.note.trim().ifEmpty { null }
        if (note != null && !BasalEvents.isNote(note)) return BasalChange.Invalid(NOTE_INVALID)
        if (original != null && units == original.unitsText && at == original.takenAtEpochMs &&
            day == original.effectiveDate && note == original.note) return BasalChange.Unchanged
        return BasalChange.Dose(units, at, day, note)
    }
}

internal data class BasalEntry(val eventId: String, val line: String, val voided: Boolean, val editable: Boolean)

internal data class BasalDay(val header: String, val entries: List<BasalEntry>)

internal sealed interface BasalView {
    /** The log is unread or unreadable: unknown, not empty. */
    data class Unavailable(val line: String) : BasalView
    data class Loaded(val latest: String, val days: List<BasalDay>, val shown: Int, val total: Int) : BasalView
}

/**
 * Pure text of Basal (ADR 0046): the latest dose in force and the log by day, newest first, as bolus_ai's history of
 * basal. Day totals are exact sums of the doses in force of that day. No hourly rate, remainder, advice or evaluation
 * is derived: they have no approved rule.
 */
internal object BasalText {
    /** Entries per page; a display size, not a clinical window. */
    const val PAGE = 30
    const val FORM_TITLE = "Anotar basal"
    const val UNITS = "Dosis (U)"
    const val WHEN = "Fecha y hora (dd/mm/aaaa hh:mm)"
    const val NOTE = "Nota"
    const val CALENDAR = "Calendario"
    const val SAVE = "Guardar"
    const val CANCEL = "Cancelar"
    const val EDIT = "Editar"
    const val VOID = "Anular registro"
    const val SAVED = "Dosis guardada."
    const val HISTORY = "Historial de basal"
    const val EMPTY = "Sin basal anotada"
    const val MORE = "Ver más antiguas"
    const val VOIDED = "anulada"
    const val CORRECTED = "corregida"
    const val LOCAL = "Se guarda solo en este móvil: no entra en el IOB ni en el cálculo del bolo, no se sincroniza " +
        "y no llega a bolus_ai."
    const val EDIT_HELP = "Guardar deja esta dosis corregida: la anterior se conserva en el registro y deja de contar."
    const val CONFIRM = "Confirmar"
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")
    private val DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy")

    fun unavailable(code: String) = "Registro de basal no disponible ($code)"

    fun page(shown: Int, total: Int) = "Se muestran las $shown anotaciones más recientes de $total."

    fun voidQuestion(dose: BasalEvent.Dose, zone: ZoneId) =
        "¿Anular la basal de ${DoseHistoryText.units(dose.unitsText)} U del " +
            "${HistoryEditing.whenText(dose.takenAtEpochMs, zone)}? Queda en el registro marcada como anulada."

    /** Why an action did nothing, in plain words, with its stable code. */
    fun rejected(code: String): String = when (code) {
        BasalEditing.UNITS_INVALID -> "Escribe la dosis, mayor que cero"
        BasalEditing.NOTE_INVALID, BasalLogCodes.INVALID_NOTE -> "La nota es demasiado larga o tiene saltos de línea"
        HistoryEditing.TIME_INVALID -> "Escribe la fecha y hora como dd/mm/aaaa hh:mm"
        HistoryEditing.TIME_AMBIGUOUS -> "Esa hora no existe o se repite por el cambio de hora; elige otra"
        BasalLogCodes.OCCURRED_AFTER_NOTE -> "La hora no puede ser posterior a ahora"
        BasalLogCodes.UNITS_NOT_CANONICAL -> "La dosis tiene demasiadas cifras"
        else -> "No se ha guardado"
    } + " ($code)."

    /** Exact sum of canonical decimal texts, with the Spanish comma. */
    fun total(doses: List<BasalEvent.Dose>): String =
        doses.fold(BigDecimal.ZERO) { sum, dose -> sum + BigDecimal(dose.unitsText) }.let {
            if (it.signum() == 0) "0" else it.stripTrailingZeros().toPlainString().replace('.', ',')
        }

    private fun day(date: LocalDate, today: LocalDate): String = when (date) {
        today -> "Hoy"
        today.minusDays(1) -> "Ayer"
        else -> DATE.format(date)
    }

    /** The latest dose in force with its day and time, or that there is none. Never a rate. */
    fun latest(dose: BasalEvent.Dose?, zone: ZoneId): String = if (dose == null) EMPTY else
        "Última basal: ${DoseHistoryText.units(dose.unitsText)} U · ${DATE.format(LocalDate.parse(dose.effectiveDate))} " +
            CLOCK.format(Instant.ofEpochMilli(dose.takenAtEpochMs).atZone(zone))

    fun view(read: BasalLogRead?, zone: ZoneId, atEpochMs: Long, limit: Int): BasalView = when (read) {
        null -> BasalView.Unavailable(unavailable("basal_log.read_pending"))
        is BasalLogRead.Failed -> BasalView.Unavailable(unavailable(read.code))
        is BasalLogRead.Available -> {
            val state = read.state
            val today = Instant.ofEpochMilli(atEpochMs).atZone(zone).toLocalDate()
            fun marks(dose: BasalEvent.Dose, voided: Boolean) = listOfNotNull(dose.replacesEventId?.let { CORRECTED },
                dose.note?.let { "«$it»" }, if (voided) VOIDED else null).joinToString("") { " · $it" }
            val items = (state.doses.map { it to false } + state.voided.map { it to true })
                .sortedWith(compareByDescending<Pair<BasalEvent.Dose, Boolean>> { it.first.effectiveDate }
                    .thenByDescending { it.first.takenAtEpochMs })
            val counted = state.doses.groupBy { it.effectiveDate }
            val days = items.take(limit).groupBy { it.first.effectiveDate }.map { (date, entries) ->
                val inForce = counted[date].orEmpty()
                BasalDay("${day(LocalDate.parse(date), today)} · ${total(inForce)} U", entries.map { (dose, voided) ->
                    BasalEntry(dose.eventId, "${CLOCK.format(Instant.ofEpochMilli(dose.takenAtEpochMs).atZone(zone))} · " +
                        "${DoseHistoryText.units(dose.unitsText)} U" + marks(dose, voided), voided, !voided)
                })
            }
            BasalView.Loaded(latest(state.latest, zone), days, minOf(limit, items.size), items.size)
        }
    }
}

/**
 * What Basal keeps while the activity lives (ADR 0046): the log, the new-dose form, the correction being edited, the
 * page and the last message. Only appends reach the disk, through [log].
 */
internal class BasalModel(private val store: ClosableBasalLog, val log: BasalDoseLog) : ViewModel() {
    var state: BasalLogRead? = null
        private set
    /** The new-dose form; null until the screen opens it with the instant of now. */
    var form: BasalForm? = null
    var edit: BasalForm? = null
    var shown = BasalText.PAGE
    /** The stable code of the last rejected action, shown with its sentence until the next action. */
    var rejection: String? = null
    /** «Dosis guardada.» after a stored new dose, until the next action. */
    var saved = false

    fun load() {
        state = log.read()
    }

    /** Applies the outcome of an append and reads the log again. Returns whether the event is stored. */
    fun applied(outcome: BasalAppendOutcome): Boolean {
        rejection = (outcome as? BasalAppendOutcome.Rejected)?.code
        load()
        return outcome !is BasalAppendOutcome.Rejected
    }

    /** Leaving the screen forgets the forms; a new entry starts again at that instant. */
    fun reset() {
        form = null
        edit = null
        shown = BasalText.PAGE
        rejection = null
        saved = false
    }

    override fun onCleared() = store.close()
}

/** Which part of Basal to draw: the chart of the last 24 h sits between them (ADR 0046). */
internal enum class BasalPart { FORM, HISTORY }

/**
 * Views of Basal. It builds views from a composed [BasalView] and the [model]; the activity stores, confirms and
 * repaints. Typing only updates the model, so a field keeps its focus and caret.
 */
internal class BasalScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val view: BasalView,
    private val model: BasalModel,
    private val zone: ZoneId,
    private val save: () -> Unit,
    private val edit: (BasalEntry) -> Unit,
    private val saveEdit: () -> Unit,
    private val cancel: () -> Unit,
    private val void: () -> Unit,
    private val more: () -> Unit,
    /** Repaints after a picker filled a field. */
    private val refresh: () -> Unit,
    /** ADR 0050: the injection site of the new dose, drawn inside the form before «Guardar». */
    private val beforeSave: ((LinearLayout) -> Unit)? = null,
) {
    private val kit = FormKit(context)

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun label(text: String, tag: String, size: Float = 15f, bold: Boolean = false,
                      ink: Int = R.color.primary_text, parent: LinearLayout = content) = TextView(context).apply {
        this.text = text
        this.tag = tag
        textSize = size
        setTextColor(context.getColor(ink))
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setTextIsSelectable(true)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
        parent.addView(this)
    }

    private fun EditText.asText(kind: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) = apply {
        inputType = kind
    }

    fun render(part: BasalPart) = when (part) {
        BasalPart.FORM -> form()
        BasalPart.HISTORY -> history()
    }

    /** «Anotar basal» as bolus_ai's form: dose, date and time, one «Guardar». */
    private fun form() {
        val form = model.form ?: return
        val box = kit.card(content, BasalText.FORM_TITLE, "basal:form")
        if (model.edit == null) {
            model.rejection?.let { label(BasalText.rejected(it), "basal:form:rejected", ink = R.color.error_text, parent = box) }
            if (model.saved) label(BasalText.SAVED, "basal:form:saved", parent = box)
        }
        fun update(change: (BasalForm) -> BasalForm) { model.form = model.form?.let(change) }
        kit.field(box, BasalText.UNITS, "basal:form:units", form.units) { v -> update { it.copy(units = v) } }
        kit.field(box, BasalText.WHEN, "basal:form:when", form.whenText) { v -> update { it.copy(whenText = v) } }
            .asText(InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_NORMAL)
        kit.views.inline(box, BasalText.CALENDAR, "basal:form:when:pick", true) {
            pickWhen(form.whenText) { text -> update { it.copy(whenText = text) } }
        }
        kit.field(box, BasalText.NOTE, "basal:form:note", form.note) { v -> update { it.copy(note = v) } }.asText()
        beforeSave?.invoke(box)
        kit.views.primary(box, BasalText.SAVE, "basal:form:save", true, save)
        kit.views.help(box, BasalText.LOCAL, "basal:form:local")
    }

    private fun history() {
        label(BasalText.HISTORY, "basal:history", 17f, bold = true)
        when (view) {
            is BasalView.Unavailable -> label(view.line, "basal:state", ink = R.color.error_text)
            is BasalView.Loaded -> {
                label(view.latest, "basal:latest", bold = true)
                view.days.forEachIndexed { index, day ->
                    label(day.header, "basal:day:$index", 16f, bold = true)
                    day.entries.forEach { entry ->
                        label(entry.line, "basal:entry:${entry.eventId}",
                            ink = if (entry.voided) R.color.secondary_text else R.color.primary_text)
                        val editing = model.edit
                        if (editing != null && editing.targetId == entry.eventId) editForm(editing)
                        else if (entry.editable) kit.views.inline(content, BasalText.EDIT, "basal:edit:${entry.eventId}", true) {
                            edit(entry)
                        }
                    }
                }
                if (view.shown < view.total) {
                    label(BasalText.page(view.shown, view.total), "basal:page", 13f, ink = R.color.secondary_text)
                    Button(context).apply {
                        text = BasalText.MORE
                        tag = "basal:more"
                        isAllCaps = false
                        setOnClickListener { more() }
                        content.addView(this, LinearLayout.LayoutParams(-1, -2))
                    }
                }
            }
        }
    }

    /** The correction of one dose, under it, as every form of Next: tap, change, one «Guardar». */
    private fun editForm(edit: BasalForm) {
        val box = kit.card(content, null, "basal:edit_form")
        kit.views.help(box, BasalText.EDIT_HELP, "basal:edit_form:help")
        model.rejection?.let { label(BasalText.rejected(it), "basal:edit_form:rejected", ink = R.color.error_text, parent = box) }
        fun update(change: (BasalForm) -> BasalForm) { model.edit = model.edit?.let(change) }
        kit.field(box, BasalText.UNITS, "basal:edit_form:units", edit.units) { v -> update { it.copy(units = v) } }
        kit.field(box, BasalText.WHEN, "basal:edit_form:when", edit.whenText) { v -> update { it.copy(whenText = v) } }
            .asText(InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_NORMAL)
        kit.views.inline(box, BasalText.CALENDAR, "basal:edit_form:when:pick", true) {
            pickWhen(edit.whenText) { text -> update { it.copy(whenText = text) } }
        }
        kit.field(box, BasalText.NOTE, "basal:edit_form:note", edit.note) { v -> update { it.copy(note = v) } }.asText()
        kit.views.primary(box, BasalText.SAVE, "basal:edit_form:save", true, saveEdit)
        kit.views.secondary(box, BasalText.CANCEL, "basal:edit_form:cancel", true, cancel)
        kit.views.secondary(box, BasalText.VOID, "basal:edit_form:void", true, void)
    }

    /** Date and then time pickers; the result is the same text the field accepts. */
    private fun pickWhen(typed: String, set: (String) -> Unit) {
        val pattern = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm")
        val start = runCatching { LocalDateTime.parse(typed.trim(), pattern) }.getOrNull() ?: LocalDateTime.now(zone)
        DatePickerDialog(context, { _, year, month, dayOfMonth ->
            TimePickerDialog(context, { _, hour, minute ->
                set(pattern.format(LocalDateTime.of(year, month + 1, dayOfMonth, hour, minute)))
                refresh()
            }, start.hour, start.minute, true).show()
        }, start.year, start.monthValue - 1, start.dayOfMonth).show()
    }
}
