package org.bolusai.next.ui

import android.content.Context
import android.text.InputType
import android.widget.LinearLayout
import androidx.lifecycle.ViewModel
import org.bolusai.basal.BasalReminderTime
import org.bolusai.basal.MorningEventKind
import org.bolusai.basal.MorningNight
import org.bolusai.basal.MorningSummaryRules
import org.bolusai.basal.MorningSummarySchedule
import org.bolusai.next.R
import org.bolusai.next.morning.MorningSummaryCodes
import org.bolusai.next.morning.MorningSummaryRead
import org.bolusai.next.morning.MorningSummaryStore
import org.bolusai.next.morning.MorningSummaryView
import org.bolusai.next.morning.MorningWake
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What a «Guardar» of the notice time amounts to: a time, no notice, or why it is not valid. */
internal sealed interface MorningSummaryChange {
    data class Time(val time: BasalReminderTime?) : MorningSummaryChange
    data class Invalid(val code: String) : MorningSummaryChange
}

/**
 * Pure text of «Resumen de la noche» (ADR 0061): the night with the words of bolus_ai's `/morning` where it has them,
 * the real state of every datum and the form of the notice. No time is suggested: the field starts blank. Nothing here
 * proposes a dose or any action of treatment.
 */
internal object MorningSummaryText {
    const val TITLE = "Resumen de la noche"
    const val CHANNEL_NAME = "Resumen de la noche"
    const val CHANNEL_ABOUT = "Aviso diario, a la hora que indiques, con la glucosa de la noche de 00:00 a 06:00"
    const val FORM_TITLE = "Aviso del resumen"
    const val TIME = "Hora del aviso (hh:mm)"
    const val HELP = "En blanco no hay aviso. A esa hora, una vez al día, Next muestra una notificación con el resumen " +
        "de la noche de 00:00 a 06:00. Si el móvil se ha reiniciado o no ha podido mostrarla, sale al abrir Next ese " +
        "mismo día. La hora tiene que ser de las 06:00 en adelante, cuando la noche ha terminado."
    const val RULES = "Reglas del resumen de bolus_ai (/morning): hipo con 2 lecturas seguidas por debajo de " +
        "${MorningSummaryRules.HYPO_BELOW_MG_DL} mg/dL; hiper persistente con ${MorningSummaryRules.HYPER_READINGS} " +
        "lecturas seguidas por encima de ${MorningSummaryRules.HYPER_ABOVE_MG_DL} mg/dL. Un hueco sin lecturas corta " +
        "la racha. Lecturas de Dexcom guardadas en el móvil."
    const val SAVE = "Guardar"
    const val SAVED = "Aviso guardado."
    const val OFF = "Sin aviso"
    const val NOTICES_OFF = "Las notificaciones de Next están desactivadas: el aviso no se verá."
    const val ALLOW_NOTICES = "Permitir notificaciones"
    const val TIME_INVALID = "morning_summary.form.time_invalid"

    private val DAY = DateTimeFormatter.ofPattern("EEE dd/MM", Locale("es", "ES"))
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

    private fun clock(epochMs: Long, zone: ZoneId) = CLOCK.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    /** «2 h 5 min», «45 min»; whole minutes, rounded down. */
    fun duration(ms: Long): String {
        val minutes = ms / 60_000L
        return if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min" else "$minutes min"
    }

    private fun span(night: MorningNight, zone: ZoneId) = "${clock(night.fromEpochMs, zone)}–${clock(night.toEpochMs, zone)}"

    private fun readings(count: Int) = "$count ${if (count == 1) "lectura" else "lecturas"}"

    private fun counts(night: MorningNight.Summarized) = "Hipos: ${night.hypoEvents} · Hipers: ${night.hyperEvents}"

    private fun range(night: MorningNight.Summarized) = "${night.minMgDl}–${night.maxMgDl} mg/dL"

    /** One event as Legacy's highlights: «Hipo detectada (64 mg/dL) a las 02:35». */
    fun event(kind: MorningEventKind, atEpochMs: Long, valueMgDl: Int, zone: ZoneId): String = when (kind) {
        MorningEventKind.HYPO -> "Hipo detectada ($valueMgDl mg/dL) a las ${clock(atEpochMs, zone)}"
        MorningEventKind.HYPER -> "Hiper persistente (> ${MorningSummaryRules.HYPER_ABOVE_MG_DL} mg/dL) a las " +
            clock(atEpochMs, zone)
    }

    /** The cause of a night that says nothing, or null when there is a summary. */
    private fun withoutSummary(night: MorningNight, zone: ZoneId): String? = when (night) {
        is MorningNight.Summarized -> null
        is MorningNight.NoReadings -> "Sin lecturas de Dexcom entre las ${span(night, zone).replace("–", " y las ")}."
        is MorningNight.Unread -> "No se pueden leer las lecturas de Dexcom (${night.cause}): no hay resumen de la noche."
        is MorningNight.NotEnded -> "La noche aún no ha terminado: termina a las ${clock(night.toEpochMs, zone)}."
    }

    /** The lines of the screen: the night, its evidence and its real state, then waking glucose and latest reading. */
    fun lines(view: MorningSummaryView, zone: ZoneId): List<String> {
        val night = view.night
        val lines = mutableListOf("Noche del ${DAY.format(LocalDate.parse(night.date))}, de ${span(night, zone).replace("–", " a ")}")
        val cause = withoutSummary(night, zone)
        if (cause != null) lines += cause
        if (night is MorningNight.Summarized) {
            if (night.complete) lines += "${readings(night.readings)}, sin huecos"
            else {
                lines += "Noche incompleta: ${readings(night.readings)}; faltan datos ${duration(night.missingMs)} (" +
                    night.gaps.joinToString(", ") { "${clock(it.fromEpochMs, zone)}–${clock(it.toEpochMs, zone)}" } + ")"
                lines += "Las cifras son solo de las lecturas que hay."
            }
            lines += "Rango: ${range(night)}"
            lines += counts(night)
            lines += "Lecturas por debajo de ${MorningSummaryRules.HYPO_BELOW_MG_DL}: ${night.night.readingsBelow}"
            night.events.forEach { lines += event(it.kind, it.atEpochMs, it.valueMgDl, zone) }
        }
        lines += wake(view.wake, zone)
        lines += latest(view, zone)
        return lines
    }

    fun wake(wake: MorningWake, zone: ZoneId): String = when (wake) {
        is MorningWake.Noted -> "Glucosa al levantarte: ${wake.checkIn.mgDlText.replace('.', ',')} mg/dL a las " +
            clock(wake.checkIn.measuredAtEpochMs, zone)
        MorningWake.NotNoted -> "Glucosa al levantarte: sin anotar en Basal"
        is MorningWake.Unknown -> "Glucosa al levantarte: registro de basal no disponible (${wake.code})"
    }

    /** The latest reading with its time and its age at the moment of the summary; never shown as current. */
    fun latest(view: MorningSummaryView, zone: ZoneId): String {
        val point = view.latest ?: return "Última lectura: ninguna desde las ${clock(view.night.fromEpochMs, zone)}"
        return "Última lectura: ${point.valueMgDl} mg/dL a las ${clock(point.measuredAtEpochMs, zone)} " +
            "(hace ${duration(view.atEpochMs - point.measuredAtEpochMs)})"
    }

    /**
     * The notice: a short line and the long text. As Legacy's message, at most [MorningSummaryRules.EVENTS_SHOWN]
     * events and «… y N más.».
     */
    fun notice(view: MorningSummaryView, zone: ZoneId): Pair<String, String> {
        val night = view.night
        val short = withoutSummary(night, zone) ?: (night as MorningNight.Summarized).let {
            span(it, zone) + (if (it.complete) "" else " incompleta (${readings(it.readings)}, faltan ${duration(it.missingMs)})") +
                " · ${range(it)} · ${counts(it)}"
        }
        val long = mutableListOf(short)
        if (night is MorningNight.Summarized) {
            night.events.take(MorningSummaryRules.EVENTS_SHOWN).forEach { long += event(it.kind, it.atEpochMs, it.valueMgDl, zone) }
            if (night.events.size > MorningSummaryRules.EVENTS_SHOWN) {
                long += "… y ${night.events.size - MorningSummaryRules.EVENTS_SHOWN} más."
            }
        }
        long += wake(view.wake, zone)
        long += latest(view, zone)
        return short to long.joinToString("\n")
    }

    fun state(read: MorningSummaryRead?): String = when (read) {
        null -> unavailable("morning_summary.read_pending")
        is MorningSummaryRead.Failed -> unavailable(read.code)
        is MorningSummaryRead.Available -> read.time?.let { "Aviso diario a las ${it.text}" } ?: OFF
    }

    fun unavailable(code: String) = "Aviso no disponible ($code)"

    fun typed(read: MorningSummaryRead?): String = (read as? MorningSummaryRead.Available)?.time?.text.orEmpty()

    fun read(text: String): MorningSummaryChange {
        if (text.isBlank()) return MorningSummaryChange.Time(null)
        val time = BasalReminderTime.parse(text) ?: return MorningSummaryChange.Invalid(TIME_INVALID)
        return if (MorningSummarySchedule.accepts(time)) MorningSummaryChange.Time(time)
        else MorningSummaryChange.Invalid(MorningSummaryCodes.TIME_BEFORE_NIGHT_END)
    }

    fun rejected(code: String): String = when (code) {
        TIME_INVALID -> "Escribe la hora como hh:mm, por ejemplo 08:00, o déjala en blanco"
        MorningSummaryCodes.TIME_BEFORE_NIGHT_END -> "La noche termina a las 06:00: escribe una hora de las 06:00 en adelante"
        else -> "No se ha guardado"
    } + " ($code)."
}

/** What the screen keeps while the activity lives: the stored setting, the typed time, the last message and the view. */
internal class MorningSummaryModel(val store: MorningSummaryStore) : ViewModel() {
    var state: MorningSummaryRead? = null
        private set
    var typed: String? = null
    var rejection: String? = null
    var saved = false

    /** The summary read on entering the screen; read again when the night it shows is no longer the last ended one. */
    var view: MorningSummaryView? = null

    fun load() {
        state = store.read()
    }

    fun reset() {
        typed = null
        rejection = null
        saved = false
        view = null
    }

    override fun onCleared() = store.close()
}

/** «Resumen de la noche»: the summary of the last ended night and the form of its notice. Views only. */
internal class MorningSummaryScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: MorningSummaryModel,
    private val view: MorningSummaryView,
    private val zone: ZoneId,
    private val noticesAllowed: Boolean,
    private val save: () -> Unit,
    private val allowNotices: () -> Unit,
) {
    private val kit = FormKit(context)

    fun render() {
        val box = kit.card(content, MorningSummaryText.TITLE, "morning:summary")
        MorningSummaryText.lines(view, zone).forEachIndexed { index, line ->
            kit.views.text(box, line, "morning:line:$index", if (index == 0) 16f else 14f, index == 0,
                if (view.night is MorningNight.Unread && index == 1) R.color.error_text else R.color.primary_text)
        }
        kit.views.help(box, MorningSummaryText.RULES, "morning:rules")

        val form = kit.card(content, MorningSummaryText.FORM_TITLE, "morning:form")
        val read = model.state
        kit.views.text(form, MorningSummaryText.state(read), "morning:state", 15f, false,
            if (read is MorningSummaryRead.Available) R.color.primary_text else R.color.error_text)
        model.rejection?.let {
            kit.views.text(form, MorningSummaryText.rejected(it), "morning:rejected", 14f, false, R.color.error_text)
        }
        if (model.saved) kit.views.text(form, MorningSummaryText.SAVED, "morning:saved", 14f)
        val typed = model.typed ?: MorningSummaryText.typed(read).also { model.typed = it }
        kit.field(form, MorningSummaryText.TIME, "morning:time", typed) { model.typed = it }.inputType =
            InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
        kit.views.help(form, MorningSummaryText.HELP, "morning:help")
        kit.views.primary(form, MorningSummaryText.SAVE, "morning:save", read is MorningSummaryRead.Available, save)
        if (!noticesAllowed) {
            kit.views.help(form, MorningSummaryText.NOTICES_OFF, "morning:notices_off")
            kit.views.secondary(form, MorningSummaryText.ALLOW_NOTICES, "morning:allow_notices", true, allowNotices)
        }
    }
}
