package org.bolusai.next.ui

import android.content.Context
import android.text.InputType
import android.widget.LinearLayout
import androidx.lifecycle.ViewModel
import org.bolusai.basal.BasalReminderTime
import org.bolusai.next.R
import org.bolusai.next.basal.BasalReminderStore
import org.bolusai.next.basal.ReminderRead

/** What a «Guardar» of the reminder amounts to: a time, no reminder, or why it is not valid. */
internal sealed interface ReminderChange {
    data class Time(val time: BasalReminderTime?) : ReminderChange
    data class Invalid(val code: String) : ReminderChange
}

/**
 * Pure text of the basal reminder (ADR 0051), with the words of bolus_ai's message and buttons. No time is suggested:
 * the field starts blank until the user declares one.
 */
internal object ReminderText {
    const val TITLE = "Basal"
    const val CHANNEL_NAME = "Recordatorio de basal"
    const val CHANNEL_ABOUT = "Aviso diario a la hora que indiques si la basal del día no está anotada"
    const val SNOOZE = "15 min"
    const val DISMISS = "Omitir hoy"
    const val FORM_TITLE = "Recordatorio de basal"
    const val TIME = "Hora del aviso (hh:mm)"
    const val HELP = "En blanco no hay recordatorio. A esa hora, si la basal del día no está anotada, Next avisa con una " +
        "notificación y vuelve a avisar cada 3 horas hasta medianoche; «15 min» lo pospone y «Omitir hoy» lo calla " +
        "hasta mañana."
    const val SAVE = "Guardar"
    const val SAVED = "Recordatorio guardado."
    const val OFF = "Sin recordatorio"
    const val NOTICES_OFF = "Las notificaciones de Next están desactivadas: el recordatorio no se verá."
    const val ALLOW_NOTICES = "Permitir notificaciones"
    const val TIME_INVALID = "basal_reminder.form.time_invalid"

    /** bolus_ai: «¿Te has puesto la basal de hoy? (X U)», with the last dose noted when there is one. */
    fun notice(lastUnitsText: String?) = "¿Te has puesto la basal de hoy?" +
        (lastUnitsText?.let { " Última anotada: ${DoseHistoryText.units(it)} U." } ?: "")

    fun state(read: ReminderRead?): String = when (read) {
        null -> unavailable("basal_reminder.read_pending")
        is ReminderRead.Failed -> unavailable(read.code)
        is ReminderRead.Available -> read.time?.let { "Aviso diario a las ${it.text}" } ?: OFF
    }

    fun unavailable(code: String) = "Recordatorio no disponible ($code)"

    fun typed(read: ReminderRead?): String = (read as? ReminderRead.Available)?.time?.text.orEmpty()

    fun read(text: String): ReminderChange = if (text.isBlank()) ReminderChange.Time(null)
    else BasalReminderTime.parse(text)?.let { ReminderChange.Time(it) } ?: ReminderChange.Invalid(TIME_INVALID)

    fun rejected(code: String): String = when (code) {
        TIME_INVALID -> "Escribe la hora como hh:mm, por ejemplo 22:00, o déjala en blanco"
        else -> "No se ha guardado"
    } + " ($code)."
}

/** What the reminder keeps while the activity lives: the stored settings, the typed time and the last message. */
internal class ReminderModel(val store: BasalReminderStore) : ViewModel() {
    var state: ReminderRead? = null
        private set
    var typed: String? = null
    var rejection: String? = null
    var saved = false
    /** Whether the card is open; not saved. */
    var open = false

    fun load() {
        state = store.read()
    }

    fun reset() {
        typed = null
        rejection = null
        saved = false
        open = false
    }

    override fun onCleared() = store.close()
}

/** The reminder card of Basal: the time, one «Guardar», and whether notices can be seen. Views only. */
internal class ReminderCard(
    private val context: Context,
    private val content: LinearLayout,
    private val model: ReminderModel,
    private val noticesAllowed: Boolean,
    private val save: () -> Unit,
    private val allowNotices: () -> Unit,
) {
    private val kit = FormKit(context)

    fun render() {
        val read = model.state
        // ADR 0126: folded, its header says the stored state; it opens when it needs an answer.
        val unseen = !noticesAllowed && (read as? ReminderRead.Available)?.time != null
        val box = kit.fold(content, ReminderText.FORM_TITLE, ReminderText.state(read), "reminder:form",
            model.open || model.rejection != null || model.saved || unseen) { model.open = it }
        kit.foldIcon(content, "reminder:form", R.drawable.ic_bell, DuoTone.GREEN)
        kit.views.text(box, ReminderText.state(read), "reminder:state", 15f, false,
            if (read is ReminderRead.Available) R.color.primary_text else R.color.error_text)
        model.rejection?.let { kit.views.text(box, ReminderText.rejected(it), "reminder:rejected", 14f, false, R.color.error_text) }
        if (model.saved) kit.views.text(box, ReminderText.SAVED, "reminder:saved", 14f)
        val typed = model.typed ?: ReminderText.typed(read).also { model.typed = it }
        kit.field(box, ReminderText.TIME, "reminder:time", typed) { model.typed = it }.inputType =
            InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
        kit.views.help(box, ReminderText.HELP, "reminder:help")
        kit.views.primary(box, ReminderText.SAVE, "reminder:save", read is ReminderRead.Available, save)
        if (!noticesAllowed) {
            kit.views.help(box, ReminderText.NOTICES_OFF, "reminder:notices_off")
            kit.views.secondary(box, ReminderText.ALLOW_NOTICES, "reminder:allow_notices", true, allowNotices)
        }
    }
}
