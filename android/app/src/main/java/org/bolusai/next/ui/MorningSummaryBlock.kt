package org.bolusai.next.ui

import android.content.Context
import android.text.InputType
import android.widget.LinearLayout
import androidx.lifecycle.ViewModel
import org.bolusai.basal.BasalReminderTime
import org.bolusai.basal.MorningEvent
import org.bolusai.basal.MorningEventKind
import org.bolusai.basal.MorningEventRule
import org.bolusai.basal.MorningNight
import org.bolusai.basal.MorningSummaryRules
import org.bolusai.basal.MorningSummarySchedule
import org.bolusai.basal.MorningThresholds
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

/** What a «Guardar» of the form amounts to: the time (null: no notice) and the declared rules, or why it is not valid. */
internal sealed interface MorningSummaryChange {
    data class Settings(val time: BasalReminderTime?, val thresholds: MorningThresholds) : MorningSummaryChange
    data class Invalid(val code: String) : MorningSummaryChange
}

/** The form as typed: every field is text, blank when nothing is declared. */
internal data class MorningSummaryForm(
    val time: String = "",
    val hypoMgDl: String = "",
    val hypoReadings: String = "",
    val hyperMgDl: String = "",
    val hyperReadings: String = "",
)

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
    const val RULES = "Una hipo son las lecturas seguidas por debajo de la " +
        "glucosa que indicas, y una hiper persistente las seguidas por encima de la tuya. Un hueco sin lecturas corta " +
        "la racha. Lecturas de Dexcom guardadas en el móvil."
    const val HYPO_MG_DL = "Hipo: glucosa por debajo de (mg/dL)"
    const val HYPO_READINGS = "Hipo: lecturas seguidas"
    const val HYPER_MG_DL = "Hiper: glucosa por encima de (mg/dL)"
    const val HYPER_READINGS = "Hiper: lecturas seguidas"
    const val EVENTS_HELP = "Cada evento necesita la glucosa y el número de lecturas seguidas. En blanco, ese evento no " +
        "se calcula; el resto del resumen sale igual."
    const val SAVE = "Guardar"
    const val SAVED = "Guardado."
    const val THRESHOLD_INVALID = "morning_summary.form.threshold_invalid"
    const val PAIR_INCOMPLETE = "morning_summary.form.pair_incomplete"
    private const val HYPO_UNDECLARED = "Hipos: no se calculan, falta indicar su glucosa y sus lecturas seguidas " +
        "en «Aviso del resumen»"
    private const val HYPER_UNDECLARED = "Hipers: no se calculan, falta indicar su glucosa y sus lecturas seguidas " +
        "en «Aviso del resumen»"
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

    /** The counts of the short text; an undeclared kind says so instead of a number. */
    private fun counts(night: MorningNight.Summarized) =
        "Hipos: ${night.hypoEvents ?: "sin umbral"} · Hipers: ${night.hyperEvents ?: "sin umbral"}"

    private fun range(night: MorningNight.Summarized) = "${night.minMgDl}–${night.maxMgDl} mg/dL"

    /** One event as Legacy's highlights: «Hipo detectada (64 mg/dL) a las 02:35», with the declared hyper glucose. */
    fun event(night: MorningNight.Summarized, event: MorningEvent, zone: ZoneId): String = when (event.kind) {
        MorningEventKind.HYPO -> "Hipo detectada (${event.valueMgDl} mg/dL) a las ${clock(event.atEpochMs, zone)}"
        MorningEventKind.HYPER -> "Hiper persistente (> ${night.thresholds.hyper?.mgDl} mg/dL) a las " +
            clock(event.atEpochMs, zone)
    }

    /** The lines of the counts: a declared kind with its rule and number, an undeclared one with the real cause. */
    private fun countLines(night: MorningNight.Summarized): List<String> {
        val lines = mutableListOf<String>()
        val hypo = night.thresholds.hypo
        lines += if (hypo == null) HYPO_UNDECLARED
        else "Hipos: ${night.hypoEvents} (${hypo.readings} ${if (hypo.readings == 1) "lectura" else "lecturas seguidas"} " +
            "por debajo de ${hypo.mgDl} mg/dL)"
        if (hypo != null) lines += "Lecturas por debajo de ${hypo.mgDl}: ${night.readingsBelowHypo}"
        val hyper = night.thresholds.hyper
        lines += if (hyper == null) HYPER_UNDECLARED
        else "Hipers: ${night.hyperEvents} (${hyper.readings} ${if (hyper.readings == 1) "lectura" else "lecturas seguidas"} " +
            "por encima de ${hyper.mgDl} mg/dL)"
        return lines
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
            lines += countLines(night)
            night.events.forEach { lines += event(night, it, zone) }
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
            if (night.thresholds.hypo == null) long += HYPO_UNDECLARED
            if (night.thresholds.hyper == null) long += HYPER_UNDECLARED
            night.events.take(MorningSummaryRules.EVENTS_SHOWN).forEach { long += event(night, it, zone) }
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

    /** The stored settings as text of the form; what is not declared stays blank, nothing is suggested. */
    fun typed(read: MorningSummaryRead?): MorningSummaryForm {
        val available = read as? MorningSummaryRead.Available ?: return MorningSummaryForm()
        val hypo = available.thresholds.hypo
        val hyper = available.thresholds.hyper
        return MorningSummaryForm(available.time?.text.orEmpty(), hypo?.mgDl?.toString().orEmpty(),
            hypo?.readings?.toString().orEmpty(), hyper?.mgDl?.toString().orEmpty(), hyper?.readings?.toString().orEmpty())
    }

    /** A pair of fields: both blank is undeclared, both whole numbers above zero is a rule, anything else is invalid. */
    private fun rule(mgDl: String, readings: String): Result<MorningEventRule?> {
        if (mgDl.isBlank() && readings.isBlank()) return Result.success(null)
        if (mgDl.isBlank() || readings.isBlank()) return Result.failure(IllegalArgumentException(PAIR_INCOMPLETE))
        val rule = MorningEventRule.of(mgDl.trim().toIntOrNull() ?: 0, readings.trim().toIntOrNull() ?: 0)
            ?: return Result.failure(IllegalArgumentException(THRESHOLD_INVALID))
        return Result.success(rule)
    }

    fun read(form: MorningSummaryForm): MorningSummaryChange {
        val time = if (form.time.isBlank()) null
        else BasalReminderTime.parse(form.time) ?: return MorningSummaryChange.Invalid(TIME_INVALID)
        if (time != null && !MorningSummarySchedule.accepts(time)) {
            return MorningSummaryChange.Invalid(MorningSummaryCodes.TIME_BEFORE_NIGHT_END)
        }
        val hypo = rule(form.hypoMgDl, form.hypoReadings)
        val hyper = rule(form.hyperMgDl, form.hyperReadings)
        (hypo.exceptionOrNull() ?: hyper.exceptionOrNull())?.let { return MorningSummaryChange.Invalid(it.message!!) }
        return MorningSummaryChange.Settings(time, MorningThresholds(hypo.getOrNull(), hyper.getOrNull()))
    }

    fun rejected(code: String): String = when (code) {
        TIME_INVALID -> "Escribe la hora como hh:mm, por ejemplo 08:00, o déjala en blanco"
        MorningSummaryCodes.TIME_BEFORE_NIGHT_END -> "La noche termina a las 06:00: escribe una hora de las 06:00 en adelante"
        THRESHOLD_INVALID -> "La glucosa y las lecturas seguidas tienen que ser números enteros mayores que cero"
        PAIR_INCOMPLETE -> "Indica la glucosa y las lecturas seguidas de cada evento, o deja las dos en blanco"
        else -> "No se ha guardado"
    } + " ($code)."
}

/** What the screen keeps while the activity lives: the stored setting, the typed time, the last message and the view. */
internal class MorningSummaryModel(val store: MorningSummaryStore) : ViewModel() {
    var state: MorningSummaryRead? = null
        private set
    var typed: MorningSummaryForm? = null
    var rejection: String? = null
    var saved = false

    /**
     * Owner report 2026-12-12: the screen is the summary; the form of its notice waits folded until it is opened, so
     * the notice of the morning lands on the night and not on its settings. Not saved.
     */
    var formOpen = false

    /** The summary read on entering the screen; read again when the night it shows is no longer the last ended one. */
    var view: MorningSummaryView? = null

    fun load() {
        state = store.read()
    }

    fun reset() {
        typed = null
        rejection = null
        saved = false
        formOpen = false
        view = null
    }

    override fun onCleared() = store.close()
}

/** «Resumen de la noche»: the summary of the last ended night and, folded under it, the form of its notice. Views only. */
internal class MorningSummaryScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: MorningSummaryModel,
    private val view: MorningSummaryView,
    private val zone: ZoneId,
    private val noticesAllowed: Boolean,
    private val save: () -> Unit,
    private val allowNotices: () -> Unit,
    /** ADR 0126: the readings of the night shown; null draws none. */
    private val curve: GlucoseChartPlot? = null,
) {
    private val kit = FormKit(context)
    private val pieces = Pieces(context)

    /**
     * ADR 0126: the night, its curve and its three figures. A figure without a declared rule, or a night without
     * readings, has no number: a dash, and the line under it says the cause.
     */
    private fun head() {
        val night = view.night as? MorningNight.Summarized
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            content.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = kit.dp(8) })
        }
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            row.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
        kit.views.text(words, MorningSummaryText.lines(view, zone).first(), "morning:line:0", 15f, ink = R.color.secondary_text)
        night?.hypoEvents?.let {
            kit.views.text(words, when (it) { 0 -> "Sin hipos"; 1 -> "1 hipo"; else -> "$it hipos" }, "morning:headline", 34f, bold = true)
        }
        row.addView(DuoIcon.plain(context, R.drawable.ic_moon, DuoTone.VIOLET),
            LinearLayout.LayoutParams(kit.dp(84), kit.dp(84)).apply { marginStart = kit.dp(12) })
        curve?.let { plot ->
            content.addView(GlucoseChartCanvas(context).apply {
                show(plot)
                tag = "morning:curve"
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(-1, kit.dp(210)).apply {
                marginStart = -content.paddingLeft
                marginEnd = -content.paddingRight
                bottomMargin = kit.dp(12)
            })
        }
        if (night == null) return
        val cells = pieces.cells(content)
        listOf(Triple(night.hypoEvents?.toString(), "hipos", "hypos"), Triple(night.hyperEvents?.toString(), "hipers", "hypers"),
            Triple(night.minMgDl.toString(), "mínima", "min")).forEachIndexed { index, (value, name, key) ->
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(kit.dp(8), kit.dp(10), kit.dp(8), kit.dp(8))
                background = Surfaces.card(context)
                cells.addView(this, pieces.cell(cells, index == 0))
            }
            pieces.stat(cell, value ?: "—", name, valueTag = "morning:stat:$key")
        }
    }

    fun render() {
        head()
        val box = kit.card(content, null, "morning:summary")
        MorningSummaryText.lines(view, zone).forEachIndexed { index, line ->
            if (index > 0) kit.views.named(kit.views.text(box, line, "morning:line:$index", 15f, false,
                if (view.night is MorningNight.Unread && index == 1) R.color.error_text else R.color.primary_text))
        }
        kit.views.help(box, MorningSummaryText.RULES, "morning:rules")

        val read = model.state
        // Folded, the header says the stored state. What needs an answer opens it: a rejected «Guardar», the «Guardado»
        // of the one just pressed, and a notice that is set but that the phone will not show.
        val unseen = !noticesAllowed && (read as? MorningSummaryRead.Available)?.time != null
        val form = kit.fold(content, MorningSummaryText.FORM_TITLE, MorningSummaryText.state(read), "morning:form",
            model.formOpen || model.rejection != null || model.saved || unseen) { model.formOpen = it }
        kit.foldIcon(content, "morning:form", R.drawable.ic_bell, DuoTone.VIOLET)
        kit.views.text(form, MorningSummaryText.state(read), "morning:state", 15f, false,
            if (read is MorningSummaryRead.Available) R.color.primary_text else R.color.error_text)
        model.rejection?.let {
            kit.views.text(form, MorningSummaryText.rejected(it), "morning:rejected", 14f, false, R.color.error_text)
        }
        if (model.saved) kit.views.text(form, MorningSummaryText.SAVED, "morning:saved", 14f)
        val typed = model.typed ?: MorningSummaryText.typed(read).also { model.typed = it }
        fun edit(change: (MorningSummaryForm) -> MorningSummaryForm) { model.typed = change(model.typed ?: typed) }
        kit.field(form, MorningSummaryText.TIME, "morning:time", typed.time) { v -> edit { it.copy(time = v) } }.inputType =
            InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
        kit.views.help(form, MorningSummaryText.HELP, "morning:help")
        val number = InputType.TYPE_CLASS_NUMBER
        kit.field(form, MorningSummaryText.HYPO_MG_DL, "morning:hypo_mg_dl", typed.hypoMgDl) { v ->
            edit { it.copy(hypoMgDl = v) } }.inputType = number
        kit.field(form, MorningSummaryText.HYPO_READINGS, "morning:hypo_readings", typed.hypoReadings) { v ->
            edit { it.copy(hypoReadings = v) } }.inputType = number
        kit.field(form, MorningSummaryText.HYPER_MG_DL, "morning:hyper_mg_dl", typed.hyperMgDl) { v ->
            edit { it.copy(hyperMgDl = v) } }.inputType = number
        kit.field(form, MorningSummaryText.HYPER_READINGS, "morning:hyper_readings", typed.hyperReadings) { v ->
            edit { it.copy(hyperReadings = v) } }.inputType = number
        kit.views.help(form, MorningSummaryText.EVENTS_HELP, "morning:events_help")
        kit.views.primary(form, MorningSummaryText.SAVE, "morning:save", read is MorningSummaryRead.Available, save)
        if (!noticesAllowed) {
            kit.views.help(form, MorningSummaryText.NOTICES_OFF, "morning:notices_off")
            kit.views.secondary(form, MorningSummaryText.ALLOW_NOTICES, "morning:allow_notices", true, allowNotices)
        }
    }
}
