package org.bolusai.next.ui

import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.widget.LinearLayout
import androidx.core.view.isVisible
import android.widget.TextView
import org.bolusai.basal.AssessBasalStatus
import org.bolusai.basal.BasalLateDose
import org.bolusai.basal.BasalLateDoses
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalNight
import org.bolusai.basal.BasalStatus
import org.bolusai.basal.BasalStatusConfidence
import org.bolusai.basal.BasalStatusFinding
import org.bolusai.basal.BasalStatusRules
import org.bolusai.basal.BasalChangeRules
import org.bolusai.basal.BasalTimeline
import org.bolusai.basal.BasalTimelines
import org.bolusai.basal.BasalWakeSignal
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.next.R
import org.bolusai.next.basal.NightZoneText
import org.bolusai.next.basal.NightZones
import org.bolusai.next.zone.PhoneZoneRead
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The nights of the history as read from the local Dexcom log (ADR 0054). */
internal sealed interface BasalNightsRead {
    /**
     * [nights] are the ended nights that had readings. For «Estado basal» only (ADR 0123): [uncounted] are the dates of
     * those that do not count after a change of time zone, and [zonesUnread] why that cannot be known.
     */
    data class Read(val nights: List<BasalNight>, val uncounted: Set<String> = emptySet(), val zonesUnread: String? = null) :
        BasalNightsRead

    /** The log could not be read: an unread night is never a night without hypo. */
    data class Unavailable(val detail: String) : BasalNightsRead
}

/**
 * Reads the nights of the last [BasalStatusRules.TIMELINE_DAYS] days from the local Dexcom readings, with the same
 * rule as «Impacto cambios» (ADR 0049): 00:00 to 06:00 of each day in [zone], only nights that have ended.
 * [readings] gives the stored readings of a window that ends at its first argument and spans its second.
 */
internal object BasalStatusReader {
    fun nights(nowEpochMs: Long, zone: ZoneId, readings: (Long, Long) -> GlucoseChartPresentation): BasalNightsRead {
        val today = Instant.ofEpochMilli(nowEpochMs).atZone(zone).toLocalDate()
        val first = today.minusDays(BasalStatusRules.TIMELINE_DAYS - 1L)
        val from = first.atStartOfDay(zone).toInstant().toEpochMilli()
        return when (val chart = readings(nowEpochMs, maxOf(1L, nowEpochMs - from))) {
            is GlucoseChartPresentation.Unavailable -> BasalNightsRead.Unavailable(chart.detail ?: chart.cause.name)
            is GlucoseChartPresentation.Series ->
                BasalNightsRead.Read(BasalImpactReader.nights(first.toString(), today.toString(), chart.points, nowEpochMs, zone))
        }
    }

    /** [read] with the nights that do not count; [zones] already holds the zone of now (ADR 0123). */
    fun counted(read: BasalNightsRead, zone: ZoneId, zones: PhoneZoneRead): BasalNightsRead = when (read) {
        is BasalNightsRead.Unavailable -> read
        is BasalNightsRead.Read -> when (zones) {
            is PhoneZoneRead.Failed -> read.copy(zonesUnread = zones.code)
            is PhoneZoneRead.Available -> read.copy(uncounted = NightZones.uncounted(read.nights, zone, zones))
        }
    }

    /** Changes when the nights must be read again: a new day, the night of today has ended, or another time zone. */
    fun key(nowEpochMs: Long, zone: ZoneId): String {
        val now = Instant.ofEpochMilli(nowEpochMs).atZone(zone)
        return "${now.toLocalDate()}|${now.hour >= BasalChangeRules.NIGHT_TO_HOUR}|${zone.id}"
    }
}

/** The form of the late-dose calculation: what the user typed and the last result. Nothing is stored. */
internal data class BasalLateForm(val usualTime: String = "", val usualDose: String = "", val result: BasalLateResult? = null)

internal sealed interface BasalLateResult {
    data class Invalid(val code: String) : BasalLateResult

    /** [unitsText] is the canonical text of the result when there is one to use. */
    data class Done(val dose: BasalLateDose, val usualTime: LocalTime, val unitsText: String?) : BasalLateResult
}

/**
 * Pure rules of the late-dose form (ADR 0054). No default time or dose: both are typed. The delay runs from the
 * usual time of today in the zone of the phone, as the bot of bolus_ai counts it.
 */
internal object BasalLateEditing {
    const val TIME_INVALID = "basal.late.usual_time_missing_or_invalid"
    const val DOSE_INVALID = "basal.late.usual_dose_missing_or_invalid"
    private val TIME = Regex("^([01]?[0-9]|2[0-3]):([0-5][0-9])$")

    fun read(form: BasalLateForm, nowEpochMs: Long, zone: ZoneId): BasalLateResult {
        val match = TIME.matchEntire(form.usualTime.trim()) ?: return BasalLateResult.Invalid(TIME_INVALID)
        val time = LocalTime.of(match.groupValues[1].toInt(), match.groupValues[2].toInt())
        val units = (DecimalInputs.parse(form.usualDose) as? DecimalInput.Valid)?.value?.text?.takeIf { it != "0" }
            ?: return BasalLateResult.Invalid(DOSE_INVALID)
        val today = Instant.ofEpochMilli(nowEpochMs).atZone(zone).toLocalDate()
        val usual = today.atTime(time).atZone(zone).toInstant().toEpochMilli()
        val dose = BasalLateDoses.calculate(nowEpochMs, usual, units.toDouble())
        val text = (dose as? BasalLateDose.Calculated)?.let {
            if (it.unchanged) units else BigDecimal.valueOf(it.adjustedU).stripTrailingZeros().toPlainString()
        }?.takeIf { BigDecimal(it).signum() > 0 }
        return BasalLateResult.Done(dose, time, text)
    }
}

/** Pure text of «Estado basal», the 14-day history and the late-dose calculation (ADR 0054). */
internal object BasalStatusText {
    const val STATUS_TITLE = "Estado basal"
    const val TIMELINE_TITLE = "Historial (14 días)"
    /** Days of the 14-day history in view before «Ver los 14 días»; a display size, not a clinical window. */
    const val TIMELINE_SHOWN = 3
    const val TIMELINE_ALL = "Ver los 14 días"
    const val TIMELINE_LESS = "Ver menos"
    const val LATE_OPEN = "¿Llegas tarde? Calcular ajuste"
    const val LATE_TITLE = "Calculadora de retraso"
    const val LATE_TIME = "Hora habitual (hh:mm)"
    const val LATE_DOSE = "Dosis habitual (U)"
    const val LATE_CALCULATE = "Calcular ajuste"
    const val LATE_USE = "Usar esta dosis"
    const val LATE_CLOSE = "Cerrar"
    const val LATE_HELP = "Sin cambio hasta 2 h de retraso; después, 5 % menos por cada hora " +
        "que pase de esas 2, como máximo la mitad, en unidades enteras. «Usar esta dosis» solo rellena el formulario."
    const val STATUS_HELP = "Sobre los últimos 3 días: glucosa al levantarte y noches de 00:00 a 06:00 de Dexcom."
    const val SIGNAL = "Glucosa al levantarte por encima de 130 mg/dL hoy y los dos días anteriores. Considera " +
        "revisarlo con tu endocrino."
    private val DAY = DateTimeFormatter.ofPattern("EEE dd/MM", Locale("es", "ES"))
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

    private fun number(value: Double, scale: Int = 2): String =
        BigDecimal.valueOf(value).setScale(scale, RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString()
            .replace('.', ',')

    private fun today(nowEpochMs: Long, zone: ZoneId) = Instant.ofEpochMilli(nowEpochMs).atZone(zone).toLocalDate().toString()

    private fun nightsUnread(detail: String) = "No se pueden leer las noches de Dexcom ($detail)"

    /** The lines of «Estado basal»: a headline and its evidence, or the real cause of not having one. */
    fun status(read: BasalLogRead?, nights: BasalNightsRead?, nowEpochMs: Long, zone: ZoneId): List<String> {
        val state = when (read) {
            null -> return listOf(BasalText.unavailable("basal_log.read_pending"))
            is BasalLogRead.Failed -> return listOf(BasalText.unavailable(read.code))
            is BasalLogRead.Available -> read.state
        }
        val known = when (nights) {
            null -> return listOf(nightsUnread("basal.nights.read_pending") + ": no se valora el estado sin ellas.")
            is BasalNightsRead.Unavailable -> return listOf(nightsUnread(nights.detail) + ": no se valora el estado sin ellas.")
            is BasalNightsRead.Read -> nights
        }
        known.zonesUnread?.let { return listOf(NightZoneText.unreadable(it)) }
        val timeline = BasalTimelines.build(today(nowEpochMs, zone), BasalStatusRules.STATUS_DAYS, state, known.nights)
        return when (val status = AssessBasalStatus.assess(timeline, known.uncounted)) {
            BasalStatus.ZoneChanged -> listOf(NightZoneText.TITLE, NightZoneText.WHY)
            BasalStatus.NoData -> listOf("Sin datos",
                "No hay glucosa al levantarte ni noches de Dexcom en los últimos ${BasalStatusRules.STATUS_DAYS} días.")
            is BasalStatus.Assessed -> listOfNotNull(
                when (status.finding) {
                    BasalStatusFinding.OK -> "Basal OK"
                    BasalStatusFinding.SEVERAL_NIGHT_HYPOS ->
                        "Revisa tu basal: hipoglucemias nocturnas en ${status.nightHypos} noches."
                    BasalStatusFinding.ONE_NIGHT_HYPO -> "Revisa tu basal: una noche con hipoglucemia."
                    BasalStatusFinding.WAKE_MEAN_HIGH -> "Revisa tu basal: glucosa al levantarte alta (media por encima de 130 mg/dL)."
                    BasalStatusFinding.WAKE_MEAN_LOW -> "Revisa tu basal: glucosa al levantarte baja (media por debajo de 80 mg/dL)."
                },
                "Confianza: " + when (status.confidence) {
                    BasalStatusConfidence.HIGH -> "alta"
                    BasalStatusConfidence.MEDIUM -> "media"
                    BasalStatusConfidence.LOW -> "baja"
                } + " · ${status.checkIns} ${if (status.checkIns == 1) "despertar" else "despertares"} y " +
                    "${status.nights} ${if (status.nights == 1) "noche" else "noches"} de los últimos " +
                    "${BasalStatusRules.STATUS_DAYS} días",
                status.meanWakeMgDl?.let { "Media al levantarte: ${number(it, 1)} mg/dL" },
            )
        }
    }

    /** The notice of three high waking values in a row, or null. An unknown log raises nothing. */
    fun signal(read: BasalLogRead?, nowEpochMs: Long, zone: ZoneId): String? {
        val state = (read as? BasalLogRead.Available)?.state ?: return null
        val wakes = state.wakeByDate.mapValues { it.value.mgDlText.toDouble() }
        return if (BasalWakeSignal.raised(wakes, today(nowEpochMs, zone))) SIGNAL else null
    }

    /** The history of 14 days, or null when the basal log is unknown (its cause shows in «Historial de basal»). */
    fun timeline(read: BasalLogRead?, nights: BasalNightsRead?, nowEpochMs: Long, zone: ZoneId): BasalTimeline? {
        val state = (read as? BasalLogRead.Available)?.state ?: return null
        return BasalTimelines.build(today(nowEpochMs, zone), BasalStatusRules.TIMELINE_DAYS, state,
            (nights as? BasalNightsRead.Read)?.nights.orEmpty())
    }

    /** How many days of the history have each datum; nights are not counted when they could not be read. */
    fun counters(timeline: BasalTimeline, nights: BasalNightsRead?): String =
        "Días con dato: basal ${timeline.doseDays} · despertar ${timeline.wakeDays} · noche " +
            if (nights is BasalNightsRead.Read) "${timeline.nightDays}" else "sin leer"

    /** One line per day, newest first: dose, waking glucose and night, each with its real state. */
    fun rows(timeline: BasalTimeline, nights: BasalNightsRead?, nowEpochMs: Long, zone: ZoneId): List<String> =
        timeline.days.map { day ->
            val date = LocalDate.parse(day.date)
            val nightEnd = date.atTime(LocalTime.of(BasalChangeRules.NIGHT_TO_HOUR, 0)).atZone(zone).toInstant().toEpochMilli()
            val night = day.night
            val nightText = when {
                nights !is BasalNightsRead.Read -> "noche no leída"
                night == null -> if (nightEnd > nowEpochMs) "noche sin terminar" else "noche sin lecturas"
                night.hadHypo -> "noche con hipo: ${night.readingsBelow} " +
                    "${if (night.readingsBelow == 1) "lectura" else "lecturas"} < 70 (mín. ${night.minMgDl})"
                else -> "noche OK (mín. ${night.minMgDl})"
            }
            DAY.format(date) + " · " + (day.doseTotalU?.let { "${number(it, 3)} U" } ?: "sin basal") + " · " +
                (day.wakeMgDl?.let { "despertar ${number(it, 1)} mg/dL" } ?: "sin despertar") + " · " + nightText
        }

    private fun delay(hours: Double): String {
        val minutes = (hours * 60).toLong()
        return "${minutes / 60} h ${minutes % 60} min"
    }

    /** The lines of the late-dose result: the headline with the dose, then how it was reached. */
    fun late(result: BasalLateResult?): List<String> = when (result) {
        null -> emptyList()
        is BasalLateResult.Invalid -> listOf(when (result.code) {
            BasalLateEditing.TIME_INVALID -> "Escribe la hora habitual como hh:mm"
            else -> "Escribe la dosis habitual, mayor que cero"
        } + " (${result.code}).")
        is BasalLateResult.Done -> when (val dose = result.dose) {
            BasalLateDose.BeforeUsualTime -> listOf("Sin ajuste que calcular",
                "Aún no son las ${CLOCK.format(result.usualTime)} de hoy. El retraso se cuenta desde la hora habitual " +
                    "del mismo día; pasada la medianoche no se calcula.")
            is BasalLateDose.Calculated -> if (dose.unchanged) listOf("${number(dose.adjustedU, 3)} U",
                "Retraso de ${delay(dose.hoursLate)}: la dosis habitual, sin cambio.")
            else listOf("${number(dose.adjustedU, 3)} U",
                "Retraso de ${delay(dose.hoursLate)}: ${number(dose.scheduledU, 3)} U menos el " +
                    "${number((1.0 - dose.adjustedU / dose.scheduledU) * 100, 1)} % tras redondear a unidades enteras.")
        }
    }
}

/** What the new parts of Basal keep while the activity lives: the nights read and the late-dose form. */
internal class BasalStatusModel {
    var nights: BasalNightsRead? = null
        private set
    private var nightsKey: String? = null
    var lateOpen = false
    /** ADR 0103: the 14-day history shows its newest days until asked for all of them. */
    var timelineOpen = false
    var late = BasalLateForm()

    /** Reads the nights once per screen visit, and again when the day changes or the night of today ends. */
    fun nights(nowEpochMs: Long, zone: ZoneId, readings: (Long, Long) -> GlucoseChartPresentation): BasalNightsRead {
        val key = BasalStatusReader.key(nowEpochMs, zone)
        val read = nights?.takeIf { key == nightsKey } ?: BasalStatusReader.nights(nowEpochMs, zone, readings)
        nights = read
        nightsKey = key
        return read
    }

    fun reset() {
        nights = null
        nightsKey = null
        lateOpen = false
        timelineOpen = false
        late = BasalLateForm()
    }
}

/** Views of «Estado basal», the 14-day history and the late-dose calculation (ADR 0054). */
internal class BasalStatusScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: BasalModel,
    private val zone: ZoneId,
    private val nowEpochMs: Long,
    private val readings: (Long, Long) -> GlucoseChartPresentation,
    private val repaint: () -> Unit,
    /** ADR 0123: notes the zone of now and gives the zones of the phone. */
    private val phoneZones: () -> PhoneZoneRead,
    /** ADR 0096: the switch «Sugerir ajuste de la basal»; off, Basal is as before. */
    private val adjustment: org.bolusai.profile.BasalAdjustmentProfile = org.bolusai.profile.BasalAdjustmentProfile.Off,
) {
    private val kit = FormKit(context)
    private val status get() = model.status

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun label(text: String, tag: String, parent: LinearLayout, size: Float = 14f, bold: Boolean = false,
                      ink: Int = R.color.primary_text) = TextView(context).apply {
        this.text = text
        this.tag = tag
        textSize = size
        setTextColor(context.getColor(ink))
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setTextIsSelectable(true)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
        parent.addView(this)
    }

    fun render(part: BasalPart) = when (part) {
        BasalPart.LATE -> late()
        BasalPart.STATUS -> status()
        BasalPart.TIMELINE -> timeline()
        else -> Unit
    }

    private fun nights() = status.nights(nowEpochMs, zone, readings)

    private val zones by lazy { phoneZones() }

    private fun status() {
        val box = kit.card(content, BasalStatusText.STATUS_TITLE, "basal:status")
        wakes(box)
        BasalStatusText.status(model.state, BasalStatusReader.counted(nights(), zone, zones), nowEpochMs, zone).forEachIndexed { index, line ->
            label(line, "basal:status:line:$index", box, if (index == 0) 16f else 14f, bold = index == 0)
        }
        BasalStatusText.signal(model.state, nowEpochMs, zone)?.let { label(it, "basal:status:signal", box) }
        kit.views.help(box, BasalStatusText.STATUS_HELP, "basal:status:help")
        adjustment()
    }

    /** ADR 0126: the noted waking glucose of the last days; a day without one has a dash. Nothing without any. */
    private fun wakes(box: LinearLayout) {
        val noted = (model.state as? org.bolusai.basal.BasalLogRead.Available)?.state?.checkIns.orEmpty()
            .groupBy { it.checkInDate }.mapValues { (_, all) -> all.maxBy { it.atEpochMs } }
        val today = java.time.Instant.ofEpochMilli(nowEpochMs).atZone(zone).toLocalDate()
        val days = (WAKE_DAYS - 1 downTo 0).map { today.minusDays(it.toLong()) }
        if (days.none { it.toString() in noted }) return
        val names = java.util.Locale.forLanguageTag("es-ES")
        val bars = days.map { day ->
            val value = noted[day.toString()]?.mgDlText?.toDoubleOrNull()
            ColumnBars.Bar(value, day.dayOfWeek.getDisplayName(java.time.format.TextStyle.NARROW, names),
                value?.let { GlucoseHeading.of(it).ink } ?: R.color.glucose_in, value?.let { Math.round(it).toString() })
        }
        Pieces(context).drawing(box, ColumnBars(context).show(bars), 150).apply {
            tag = "basal:status:wakes"
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "Glucosa al levantarte. " + days.zip(bars).joinToString(", ") { (day, bar) ->
                "${day.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, names)}: ${bar.text?.let { "$it mg/dL" } ?: "sin anotar"}"
            }
        }
    }

    private companion object {
        /** Days drawn; presentation only, no rule reads it. */
        const val WAKE_DAYS = 7
    }

    /** ADR 0096: the suggestion of a basal change, only with the switch on; text only, it fills nothing in. */
    private fun adjustment() {
        val lines = when (val settings = adjustment) {
            org.bolusai.profile.BasalAdjustmentProfile.Off -> return
            is org.bolusai.profile.BasalAdjustmentProfile.Unavailable ->
                org.bolusai.next.basal.BasalAdjustmentText.unavailable(settings.cause)
            org.bolusai.profile.BasalAdjustmentProfile.On -> {
                val read = model.state ?: return
                val chart = try {
                    readings(nowEpochMs, maxOf(1L, nowEpochMs -
                        org.bolusai.next.basal.BasalAdjustmentInputs.windowStart(nowEpochMs, zone)))
                } catch (_: RuntimeException) {
                    GlucoseChartPresentation.Unavailable(org.bolusai.dexcomg7.NoReadingCause.LOG_UNREADABLE, null)
                }
                org.bolusai.next.basal.BasalAdjustmentText.lines(
                    org.bolusai.next.basal.BasalAdjustmentInputs.suggest(nowEpochMs, zone, read, chart, zones))
            }
        }
        val box = kit.card(content, org.bolusai.next.basal.BasalAdjustmentText.TITLE, "basal:adjustment")
        lines.forEachIndexed { index, line ->
            label(line, "basal:adjustment:line:$index", box, if (index == 0) 16f else 14f, bold = index == 0)
        }
        kit.views.help(box, org.bolusai.next.basal.BasalAdjustmentText.HELP, "basal:adjustment:help")
    }

    private fun timeline() {
        val nights = nights()
        val timeline = BasalStatusText.timeline(model.state, nights, nowEpochMs, zone) ?: return
        val counters = BasalStatusText.counters(timeline, nights)
        val box = kit.fold(content, BasalStatusText.TIMELINE_TITLE, counters, "basal:timeline",
            model.folds["basal:timeline"] == true) { model.folds["basal:timeline"] = it }
        kit.foldIcon(content, "basal:timeline", R.drawable.ic_moon, DuoTone.VIOLET)
        label(counters, "basal:timeline:counters", box, 13f, ink = R.color.secondary_text)
        (nights as? BasalNightsRead.Unavailable)?.let {
            label("No se pueden leer las noches de Dexcom (${it.detail}).", "basal:timeline:nights", box,
                ink = R.color.error_text)
        }
        // ADR 0103: the newest days in view, the rest folded behind one link; every row is built, only hidden.
        val rows = BasalStatusText.rows(timeline, nights, nowEpochMs, zone).mapIndexed { index, row ->
            label(row, "basal:timeline:row:$index", box, 13f).apply {
                isVisible = status.timelineOpen || index < BasalStatusText.TIMELINE_SHOWN
            }
        }
        if (rows.size > BasalStatusText.TIMELINE_SHOWN) {
            kit.views.inline(box, if (status.timelineOpen) BasalStatusText.TIMELINE_LESS else BasalStatusText.TIMELINE_ALL,
                "basal:timeline:toggle", true) {
                status.timelineOpen = !status.timelineOpen
                repaint()
            }
        }
    }

    /** bolus_ai's «¿Llegas tarde?»: closed until asked for; the result fills the dose of «Anotar basal» on request. */
    private fun late() {
        if (!status.lateOpen) {
            kit.opener(content, R.drawable.ic_clock, DuoTone.AMBER, BasalStatusText.LATE_OPEN, null, "basal:late:open") {
                status.lateOpen = true
                repaint()
            }
            return
        }
        val box = kit.card(content, BasalStatusText.LATE_TITLE, "basal:late")
        val form = status.late
        kit.field(box, BasalStatusText.LATE_TIME, "basal:late:time", form.usualTime) { v ->
            status.late = status.late.copy(usualTime = v)
        }.apply { inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME }
        kit.field(box, BasalStatusText.LATE_DOSE, "basal:late:dose", form.usualDose) { v ->
            status.late = status.late.copy(usualDose = v)
        }
        kit.views.primary(box, BasalStatusText.LATE_CALCULATE, "basal:late:calculate", true) {
            status.late = status.late.copy(result = BasalLateEditing.read(status.late, nowEpochMs, zone))
            repaint()
        }
        val result = form.result
        BasalStatusText.late(result).forEachIndexed { index, line ->
            label(line, "basal:late:line:$index", box, if (index == 0) 18f else 14f, bold = index == 0,
                ink = if (result is BasalLateResult.Invalid) R.color.error_text else R.color.primary_text)
        }
        (result as? BasalLateResult.Done)?.unitsText?.let { units ->
            kit.views.secondary(box, BasalStatusText.LATE_USE, "basal:late:use", true) {
                model.form = model.form?.copy(units = DoseHistoryText.units(units))
                model.savedDoseId = null
                model.rejection = null
                status.lateOpen = false
                status.late = BasalLateForm()
                repaint()
            }
        }
        kit.views.secondary(box, BasalStatusText.LATE_CLOSE, "basal:late:close", true) {
            status.lateOpen = false
            status.late = BasalLateForm()
            repaint()
        }
        kit.views.help(box, BasalStatusText.LATE_HELP, "basal:late:help")
    }
}
