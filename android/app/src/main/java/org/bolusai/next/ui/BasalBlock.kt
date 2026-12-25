package org.bolusai.next.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.ViewModel
import org.bolusai.basal.BasalAppendOutcome
import org.bolusai.basal.BasalChangeEvaluation
import org.bolusai.basal.BasalChangeRules
import org.bolusai.basal.BasalChangeSearch
import org.bolusai.basal.BasalChangeVerdict
import org.bolusai.basal.BasalDoseLog
import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalEvents
import org.bolusai.basal.BasalInsufficientReason
import org.bolusai.basal.BasalLogCodes
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalNight
import org.bolusai.basal.BasalVerdictReason
import org.bolusai.basal.BasalWindowStats
import org.bolusai.basal.EvaluateBasalChange
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.next.R
import org.bolusai.next.basal.ClosableBasalLog
import org.bolusai.next.basal.NightZoneText
import org.bolusai.next.basal.NightZones
import org.bolusai.next.zone.PhoneZoneRead
import org.bolusai.profile.CanonicalDecimal
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

/**
 * The form of Basal (ADR 0046): a new dose when [targetId] is null, else the correction of that dose. The texts are
 * what the user sees and types; [eventId] is the idempotency key, chosen when the form opens and kept across retries.
 * [prefill] is the dose whose units a new form started with (ADR 0077), or null when it started blank.
 */
internal data class BasalForm(
    val targetId: String?,
    val eventId: String,
    val units: String = "",
    val whenText: String,
    val note: String = "",
    val prefill: BasalEvent.Dose? = null,
    /** ADR 0104: «Guardar» also notes the Dexcom reading of the time of the dose as the waking glucose. */
    val withWake: Boolean = false,
)

/** What a «Guardar» of the form amounts to. Nothing is stored when a correction still shows the dose as it is. */
internal sealed interface BasalChange {
    data object Unchanged : BasalChange
    data class Invalid(val code: String) : BasalChange
    data class Dose(val unitsText: String, val takenAtEpochMs: Long, val effectiveDate: String, val note: String?) :
        BasalChange
}

/**
 * Pure rules of the Basal form (ADR 0046). A new dose starts with the date and time of now. Owner decision of
 * 2026-12-06 (ADR 0077): its units start as those of the latest dose in force, when there is one, instead of blank
 * as in bolus_ai's form; nothing is stored until «Guardar». It never invents a value: without a dose in the log the
 * units are blank, blank or zero units are rejected, a time that the zone of the phone skips or repeats is rejected,
 * and the day of the dose is the local day of the typed time.
 */
internal object BasalEditing {
    const val UNITS_INVALID = "basal.form.units_missing_or_invalid"
    const val NOTE_INVALID = "basal.form.note_invalid"

    fun new(eventId: String, nowEpochMs: Long, zone: ZoneId, latest: BasalEvent.Dose? = null,
            withWake: Boolean = false) = BasalForm(null, eventId,
        units = latest?.let { DoseHistoryText.units(it.unitsText) }.orEmpty(),
        whenText = HistoryEditing.whenText(nowEpochMs, zone), prefill = latest, withWake = withWake)

    /** Whether the form still shows the units it started with from the latest dose. */
    fun showsPrefill(form: BasalForm): Boolean =
        form.prefill != null && form.units.trim() == DoseHistoryText.units(form.prefill.unitsText)

    fun edit(dose: BasalEvent.Dose, eventId: String, zone: ZoneId) = BasalForm(dose.eventId, eventId,
        units = DoseHistoryText.units(dose.unitsText), whenText = HistoryEditing.whenText(dose.takenAtEpochMs, zone),
        note = dose.note.orEmpty())

    private val WHEN = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm").withResolverStyle(ResolverStyle.STRICT)

    fun read(form: BasalForm, original: BasalEvent.Dose?, zone: ZoneId): BasalChange {
        // Units still shown as they were stored (a correction, or the prefill of a new dose) keep their stored text.
        val stored = original?.unitsText ?: form.prefill?.unitsText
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

/**
 * The Dexcom reading a check-in form starts from: its value and when it was measured. [askedWhenText] is the time
 * the user asked for when the reading was looked up for it (ADR 0104); while the form still shows that time, the
 * check-in keeps the instant of the reading.
 */
internal data class CheckInPrefill(val mgDlText: String, val measuredAtEpochMs: Long, val askedWhenText: String? = null)

/** What the local Dexcom log holds for a moment (ADR 0104). */
internal sealed interface WakeLookup {
    data class Found(val prefill: CheckInPrefill) : WakeLookup

    /** The day of that moment has no stored reading up to it. */
    data object NoReading : WakeLookup

    /** The log cannot be read: unknown, not "no reading". */
    data class Unreadable(val detail: String) : WakeLookup
}

/** What ticking «Anotar también la glucosa al levantarme» amounts to for the time of the dose (ADR 0104). */
internal sealed interface WakeWithDose {
    data class Reading(val prefill: CheckInPrefill) : WakeWithDose

    /** The day already has a waking glucose: the dose never replaces it. */
    data class AlreadyNoted(val checkIn: BasalEvent.CheckIn) : WakeWithDose
    data object NoReading : WakeWithDose
    data class Unreadable(val detail: String) : WakeWithDose

    /** The time of the form cannot be read yet. */
    data object TimeUnread : WakeWithDose
}

/**
 * «Glucosa al levantarme» (ADR 0049), bolus_ai's «Al Levantarme»: the value and its time start as the latest local
 * Dexcom reading when there is one, else blank and now. [eventId] is chosen when the form opens.
 */
internal data class CheckInForm(val eventId: String, val value: String, val whenText: String, val prefill: CheckInPrefill?,
                                /** ADR 0104: why the time that was asked for left the value blank; null when it was not asked. */
                                val lookup: WakeLookup? = null)

internal sealed interface CheckInChange {
    data class Invalid(val code: String) : CheckInChange
    data class CheckIn(val mgDlText: String, val measuredAtEpochMs: Long, val checkInDate: String, val source: String) :
        CheckInChange
}

/**
 * Pure rules of the check-in form. The source is Dexcom only while the form still shows the reading as it came
 * (value and time); anything typed is manual. The day is the local day of the time, as Legacy's date of the reading.
 */
internal object BasalCheckIns {
    const val VALUE_INVALID = "basal.check_in.value_missing_or_invalid"

    fun prefill(reading: LatestReadingPresentation?): CheckInPrefill? =
        (reading as? LatestReadingPresentation.Reading)?.let { CheckInPrefill(it.valueMgDl.toString(), it.measuredAtEpochMs) }

    /**
     * Owner decision of 2026-12-12 (ADR 0104): the time of a new form is now, not the time of the reading. The value
     * is the latest reading when it is of today, kept with its own instant while the form still shows that time; a
     * reading of another day is not offered, as in [readingAt].
     */
    fun new(eventId: String, reading: LatestReadingPresentation?, nowEpochMs: Long, zone: ZoneId): CheckInForm {
        val whenText = HistoryEditing.whenText(nowEpochMs, zone)
        fun day(epochMs: Long) = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()
        val latest = prefill(reading)
        val prefill = latest?.takeIf { day(it.measuredAtEpochMs) == day(nowEpochMs) }?.copy(askedWhenText = whenText)
        return CheckInForm(eventId, prefill?.mgDlText.orEmpty(), whenText, prefill,
            if (latest != null && prefill == null) WakeLookup.NoReading else null)
    }

    /**
     * ADR 0104: the reading the local Dexcom log holds for the minute of [atEpochMs]: the last one stored up to the
     * end of that minute, on the same local day. It is what the form would have started with at that moment. No
     * closeness is required, because no approved figure exists: the time of the reading is always shown. A reading of
     * another day is never taken, so a check-in cannot land on a day that was not asked for. [readings] gives the
     * stored readings of a window that ends at its first argument and spans its second.
     */
    fun readingAt(atEpochMs: Long, whenText: String, zone: ZoneId,
                  readings: (Long, Long) -> GlucoseChartPresentation): WakeLookup {
        val through = atEpochMs + 59_999L
        val dayStart = Instant.ofEpochMilli(atEpochMs).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        return when (val chart = readings(through, maxOf(1L, through - dayStart))) {
            is GlucoseChartPresentation.Unavailable -> WakeLookup.Unreadable(chart.detail ?: chart.cause.name)
            is GlucoseChartPresentation.Series -> chart.points.lastOrNull { it.measuredAtEpochMs in dayStart..through }
                ?.let { WakeLookup.Found(CheckInPrefill(it.valueMgDl.toString(), it.measuredAtEpochMs, whenText.trim())) }
                ?: WakeLookup.NoReading
        }
    }

    /**
     * ADR 0104: the form after its time changed to [whenText]. While the value is blank or still the reading the form
     * put there, it becomes the reading of that time, or blank with the cause when there is none. A typed value is
     * never replaced, and a time that cannot be read yet changes nothing else.
     */
    fun retimed(form: CheckInForm, whenText: String, zone: ZoneId,
                readings: (Long, Long) -> GlucoseChartPresentation): CheckInForm {
        val next = form.copy(whenText = whenText)
        if (form.value.isNotBlank() && form.value.trim() != form.prefill?.mgDlText) return next
        val at = HistoryEditing.instant(whenText, zone, null).first ?: return next
        return when (val found = readingAt(at, whenText, zone, readings)) {
            is WakeLookup.Found -> next.copy(value = found.prefill.mgDlText, prefill = found.prefill, lookup = null)
            else -> next.copy(value = "", prefill = null, lookup = found)
        }
    }

    /**
     * ADR 0104: what «Guardar» of «Anotar basal» would note as the waking glucose for a dose at [whenText]. A day
     * that already has one is left as it is; without a reading nothing is noted, never a guessed value.
     */
    fun withDose(whenText: String, zone: ZoneId, read: BasalLogRead?,
                 readings: (Long, Long) -> GlucoseChartPresentation): WakeWithDose {
        val at = HistoryEditing.instant(whenText, zone, null).first ?: return WakeWithDose.TimeUnread
        val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate().toString()
        (read as? BasalLogRead.Available)?.state?.wakeByDate?.get(day)?.let { return WakeWithDose.AlreadyNoted(it) }
        return when (val found = readingAt(at, whenText, zone, readings)) {
            is WakeLookup.Found -> WakeWithDose.Reading(found.prefill)
            WakeLookup.NoReading -> WakeWithDose.NoReading
            is WakeLookup.Unreadable -> WakeWithDose.Unreadable(found.detail)
        }
    }

    fun read(form: CheckInForm, zone: ZoneId): CheckInChange {
        val value = (DecimalInputs.parse(form.value) as? DecimalInput.Valid)?.value?.text?.takeIf { it != "0" }
            ?: return CheckInChange.Invalid(VALUE_INVALID)
        // ADR 0104: a reading looked up for the time still shown keeps its own instant.
        val asked = form.prefill?.takeIf { it.askedWhenText != null && form.whenText.trim() == it.askedWhenText }
        val (at, timeCode) = if (asked != null) asked.measuredAtEpochMs to null
        else HistoryEditing.instant(form.whenText, zone, form.prefill?.measuredAtEpochMs)
        if (at == null) return CheckInChange.Invalid(checkNotNull(timeCode))
        val source = if (form.prefill != null && value == form.prefill.mgDlText && at == form.prefill.measuredAtEpochMs) {
            BasalEvent.CheckIn.SOURCE_DEXCOM
        } else BasalEvent.CheckIn.SOURCE_MANUAL
        return CheckInChange.CheckIn(value, at, Instant.ofEpochMilli(at).atZone(zone).toLocalDate().toString(), source)
    }
}

/** What «Impacto cambios» shows after an «Evaluar» (ADR 0049). */
internal sealed interface BasalImpact {
    data class Done(val result: BasalChangeEvaluation, val days: Int) : BasalImpact

    /** The basal log is unknown: nothing is compared. */
    data class LogUnavailable(val code: String) : BasalImpact

    /** The nights cannot be read from the local Dexcom log: an unread night is not a night without hypo. */
    data class NightsUnavailable(val detail: String) : BasalImpact

    /** A night compared was spent in another time zone or touches the change (ADR 0123): nothing is compared. */
    data class ZoneChanged(val change: org.bolusai.basal.BasalChange) : BasalImpact

    /** The record of the zones of the phone is unknown: it is never «no change» (ADR 0123). */
    data class ZonesUnavailable(val code: String) : BasalImpact
}

/**
 * Runs the comparison of ADR 0049 on the phone: the change from the log, the nights of the span from the local
 * Dexcom readings between 00:00 and 06:00 of each day in [zone] (both ends included, as Legacy's `$gte`/`$lte`), and
 * the check-ins. Only nights that have ended are read. [readings] gives the stored readings of a window that ends at
 * its first argument and spans its second. [zones] is the record of the zones of the phone, already with the one of now:
 * the comparison reads every night of the span, and one left out would count as a night without hypo (ADR 0123).
 */
internal object BasalImpactReader {
    fun evaluate(read: BasalLogRead?, days: Int, nowEpochMs: Long, zone: ZoneId, zones: PhoneZoneRead,
                 readings: (Long, Long) -> GlucoseChartPresentation): BasalImpact {
        val state = when (read) {
            null -> return BasalImpact.LogUnavailable("basal_log.read_pending")
            is BasalLogRead.Failed -> return BasalImpact.LogUnavailable(read.code)
            is BasalLogRead.Available -> read.state
        }
        val change = when (val search = EvaluateBasalChange.findChange(EvaluateBasalChange.dailyTotals(state.doses))) {
            is BasalChangeSearch.Found -> search.change
            else -> return BasalImpact.Done(EvaluateBasalChange.evaluate(state, days, emptyList()), days)
        }
        val (first, last) = EvaluateBasalChange.span(change, days)
        val from = LocalDate.parse(first).atStartOfDay(zone).toInstant().toEpochMilli()
        val nights = when (val chart = readings(nowEpochMs, maxOf(1L, nowEpochMs - from))) {
            is GlucoseChartPresentation.Unavailable -> return BasalImpact.NightsUnavailable(chart.detail ?: chart.cause.name)
            is GlucoseChartPresentation.Series -> nights(first, last, chart.points, nowEpochMs, zone)
        }
        val result = EvaluateBasalChange.evaluate(state, days, nights)
        // Too few waking values is the cause whatever the nights are.
        if (result is BasalChangeEvaluation.Evaluated) when (zones) {
            is PhoneZoneRead.Failed -> return BasalImpact.ZonesUnavailable(zones.code)
            is PhoneZoneRead.Available ->
                if (NightZones.uncounted(nights, zone, zones).isNotEmpty()) return BasalImpact.ZoneChanged(change)
        }
        return BasalImpact.Done(result, days)
    }

    fun nights(first: String, last: String, points: List<GlucoseChartPoint>, nowEpochMs: Long, zone: ZoneId):
        List<BasalNight> {
        val nights = mutableListOf<BasalNight>()
        var date = LocalDate.parse(first)
        val end = LocalDate.parse(last)
        while (!date.isAfter(end)) {
            val from = date.atTime(LocalTime.of(BasalChangeRules.NIGHT_FROM_HOUR, 0)).atZone(zone).toInstant().toEpochMilli()
            val to = date.atTime(LocalTime.of(BasalChangeRules.NIGHT_TO_HOUR, 0)).atZone(zone).toInstant().toEpochMilli()
            if (to <= nowEpochMs) {
                EvaluateBasalChange.night(date.toString(),
                    points.filter { it.measuredAtEpochMs in from..to }.map { it.valueMgDl })?.let(nights::add)
            }
            date = date.plusDays(1)
        }
        return nights
    }
}

internal data class BasalEntry(val eventId: String, val line: String, val voided: Boolean, val editable: Boolean)

internal data class BasalDay(val header: String, val entries: List<BasalEntry>)

internal sealed interface BasalView {
    /** The log is unread or unreadable: unknown, not empty. */
    data class Unavailable(val line: String) : BasalView
    /**
     * [period] names the dates searched, or is null for the default list of the [RecentList.SIZE] newest entries;
     * only a search pages with «Ver más antiguas» (ADR 0081).
     */
    data class Loaded(val latest: String, val days: List<BasalDay>, val shown: Int, val total: Int,
                      val period: String? = null) : BasalView {
        val pages: Boolean get() = period != null
    }
}

/**
 * Pure text of Basal (ADR 0046): the latest dose in force and the log by day, newest first, as bolus_ai's history of
 * basal. Day totals are exact sums of the doses in force of that day. No hourly rate, remainder or advice is derived:
 * they have no approved rule. «Impacto cambios» shows the candidate rule of ADR 0049 with its evidence.
 */
internal object BasalText {
    /** Entries per page of a search by dates; a display size, not a clinical window (ADR 0081). */
    const val PAGE = RecentList.SIZE
    const val FORM_TITLE = "Anotar basal"
    const val UNITS = "Dosis (U)"
    const val WHEN = "Fecha y hora (dd/mm/aaaa hh:mm)"
    const val NOTE = "Nota"
    const val CALENDAR = "Calendario"
    const val SAVE = "Guardar"
    const val CANCEL = "Cancelar"
    const val EDIT = "Editar"
    const val VOID = "Anular registro"
    const val SAVED = "Basal anotada"
    const val AGAIN = "Anotar otra"
    const val HISTORY = "Historial de basal"
    const val EMPTY = "Sin basal anotada"
    const val MORE = "Ver más antiguas"
    const val RECENT = "Más recientes"
    const val CHOOSE_DATES = "Elegir fechas"
    const val FROM = "Desde (dd/mm/aaaa)"
    const val TO = "Hasta (dd/mm/aaaa)"
    const val SEARCH = "Buscar"
    const val FIND_OTHERS = "Para ver otras, elige fechas."
    const val NONE_IN_PERIOD = "Sin basal anotada en esas fechas"
    const val VOIDED = "anulada"
    const val CORRECTED = "corregida"
    const val LOCAL = "Se guarda en este móvil: no entra en el IOB ni en el cálculo del bolo. Solo se anota en " +
        "Dexcom si lo activas en Ajustes → Dexcom; nunca va a Nightscout."
    const val EDIT_HELP = "Guardar deja esta dosis corregida: la anterior se conserva en el registro y deja de contar."
    const val CONFIRM = "Confirmar"

    /** Where the units of a new form come from, with the day and time of that dose (ADR 0077). */
    fun prefillLine(dose: BasalEvent.Dose, zone: ZoneId) =
        "Rellenada con la última basal, del ${HistoryEditing.whenText(dose.takenAtEpochMs, zone)}. Cámbiala si hoy es otra."

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")
    private val DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy")

    fun unavailable(code: String) = "Registro de basal no disponible ($code)"

    const val WAKE_TITLE = "Glucosa al levantarme"
    const val WAKE_VALUE = "Glucosa (mg/dL)"
    const val WAKE_SAVED = "Glucosa al levantarme guardada"
    const val REPLACE_WAKE = "Sustituir"
    const val KEEP_WAKE = "Dejar la que hay"

    /** ADR 0109: asked before the waking glucose of a day takes the place of the one already noted for it. */
    fun replaceWakeQuestion(noted: BasalEvent.CheckIn, change: CheckInChange.CheckIn, zone: ZoneId): String {
        fun said(mgDlText: String, atEpochMs: Long) =
            "${mgDl(mgDlText)} mg/dL de las ${CLOCK.format(Instant.ofEpochMilli(atEpochMs).atZone(zone))}"
        return "Ese día ya tiene glucosa al levantarte: ${said(noted.mgDlText, noted.measuredAtEpochMs)}. " +
            "¿La sustituyes por ${said(change.mgDlText, change.measuredAtEpochMs)}? La dosis de basal se guarda aparte, en «$FORM_TITLE»."
    }
    const val WAKE_HELP = "Cuenta la última anotada de cada día para comparar los cambios de dosis. " +
        "Si cambias la hora, se rellena con la lectura Dexcom de esa hora."
    const val WITH_WAKE = "Anotar también la glucosa al levantarme"
    const val IMPACT_TITLE = "Impacto cambios"
    const val IMPACT_HELP = "Compara los días antes y después del último cambio de dosis: " +
        "glucosa al levantarse y noches de 00:00 a 06:00 de Dexcom. El cambio cuenta desde el primer día de la dosis nueva."

    fun evaluateButton(days: Int) = "Evaluar ($days días)"

    private fun mgDl(text: String) = text.replace('.', ',')

    private fun moment(atEpochMs: Long, zone: ZoneId) =
        Instant.ofEpochMilli(atEpochMs).atZone(zone).let { "${DATE.format(it.toLocalDate())} ${CLOCK.format(it)}" }

    /** ADR 0110: what the confirmation says was stored, read back from the log. */
    fun savedLine(dose: BasalEvent.Dose, zone: ZoneId) =
        "${DoseHistoryText.units(dose.unitsText)} U · ${moment(dose.takenAtEpochMs, zone)}"

    fun savedLine(checkIn: BasalEvent.CheckIn, zone: ZoneId) =
        "${mgDl(checkIn.mgDlText)} mg/dL · ${moment(checkIn.measuredAtEpochMs, zone)}"

    /** The latest check-in that counts, or that there is none. */
    fun latestWake(state: org.bolusai.basal.BasalLogState, zone: ZoneId): String =
        state.wakeByDate.values.maxByOrNull { it.checkInDate }?.let {
            "Último despertar: ${mgDl(it.mgDlText)} mg/dL · ${DATE.format(LocalDate.parse(it.checkInDate))} " +
                CLOCK.format(Instant.ofEpochMilli(it.measuredAtEpochMs).atZone(zone)) +
                if (it.source == BasalEvent.CheckIn.SOURCE_MANUAL) " · manual" else ""
        } ?: "Sin glucosa al levantarse anotada"

    /** Where the value of the form comes from, with the age of the reading: an old value never shows without it. */
    fun prefillLine(prefill: CheckInPrefill?, nowEpochMs: Long, zone: ZoneId, lookup: WakeLookup? = null): String =
        if (prefill == null) when (lookup) {
            WakeLookup.NoReading -> "Sin lectura Dexcom de ese día hasta esa hora: escribe la glucosa."
            is WakeLookup.Unreadable -> "No se puede leer Dexcom (${lookup.detail}): escribe la glucosa."
            else -> "Sin lectura Dexcom: escribe la glucosa."
        } else "${reading(prefill, nowEpochMs, zone)}. Si la cambias, se guarda como manual."

    /** A reading with its time and its age: an old value never shows without it. */
    private fun reading(prefill: CheckInPrefill, nowEpochMs: Long, zone: ZoneId): String {
        val minutes = maxOf(0L, (nowEpochMs - prefill.measuredAtEpochMs) / 60_000L)
        val age = if (minutes < 60) "hace $minutes min" else "hace ${minutes / 60} h ${minutes % 60} min"
        return "Lectura Dexcom de las ${CLOCK.format(Instant.ofEpochMilli(prefill.measuredAtEpochMs).atZone(zone))} ($age)"
    }

    /** ADR 0104: under the ticked box, what «Guardar» will note as the waking glucose; null while the time is unread. */
    fun withDoseLine(wake: WakeWithDose, nowEpochMs: Long, zone: ZoneId): String? = when (wake) {
        is WakeWithDose.Reading -> "Se anotará ${mgDl(wake.prefill.mgDlText)} mg/dL. ${reading(wake.prefill, nowEpochMs, zone)}."
        is WakeWithDose.AlreadyNoted ->
            "Ese día ya tiene glucosa al levantarme (${mgDl(wake.checkIn.mgDlText)} mg/dL): no se anota otra."
        WakeWithDose.NoReading -> "Sin lectura Dexcom de ese día hasta esa hora: solo se guardará la dosis."
        is WakeWithDose.Unreadable -> "No se puede leer Dexcom (${wake.detail}): solo se guardará la dosis."
        WakeWithDose.TimeUnread -> null
    }

    /** ADR 0104: after «Guardar», what happened to the waking glucose; [rejected] is the code of a refused check-in. */
    fun withDoseSaved(wake: WakeWithDose, rejected: String?, zone: ZoneId): String? = when (wake) {
        is WakeWithDose.Reading -> if (rejected != null) "La glucosa al levantarme no se ha guardado ($rejected)." else
            "Glucosa al levantarme guardada: ${mgDl(wake.prefill.mgDlText)} mg/dL, lectura Dexcom de las " +
                "${CLOCK.format(Instant.ofEpochMilli(wake.prefill.measuredAtEpochMs).atZone(zone))}."
        is WakeWithDose.AlreadyNoted -> "Ese día ya tenía glucosa al levantarme: no se ha anotado otra."
        WakeWithDose.NoReading -> "Sin lectura Dexcom de ese día hasta esa hora: anota la glucosa al levantarme abajo."
        is WakeWithDose.Unreadable -> "No se puede leer Dexcom (${wake.detail}): anota la glucosa al levantarme abajo."
        WakeWithDose.TimeUnread -> null
    }

    fun checkInRejected(code: String): String = when (code) {
        BasalCheckIns.VALUE_INVALID -> "Escribe la glucosa, mayor que cero"
        HistoryEditing.TIME_INVALID -> "Escribe la fecha y hora como dd/mm/aaaa hh:mm"
        HistoryEditing.TIME_AMBIGUOUS -> "Esa hora no existe o se repite por el cambio de hora; elige otra"
        BasalLogCodes.OCCURRED_AFTER_NOTE -> "La hora no puede ser posterior a ahora"
        BasalLogCodes.GLUCOSE_NOT_CANONICAL -> "La glucosa tiene demasiadas cifras"
        else -> "No se ha guardado"
    } + " ($code)."

    private fun number(value: Double): String =
        BigDecimal.valueOf(value).setScale(2, java.math.RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString()
            .replace('.', ',')

    private fun percent(fraction: Double): String = "${number(fraction * 100)} %"

    private fun window(label: String, stats: BasalWindowStats): String =
        "$label: ${stats.checkIns} despertares, media ${number(stats.meanWakeMgDl)} mg/dL, " +
            "${percent(stats.fractionAbove130)} por encima de 130, ${percent(stats.fractionBelow80)} por debajo de 80, " +
            "${stats.nightHypos} ${if (stats.nightHypos == 1) "noche" else "noches"} con hipo (< 70)"

    /** The lines of «Impacto cambios»: a headline, why, and the evidence of both windows. */
    fun impact(impact: BasalImpact?): List<String> = when (impact) {
        null -> emptyList()
        is BasalImpact.LogUnavailable -> listOf(unavailable(impact.code))
        is BasalImpact.NightsUnavailable ->
            listOf("No se pueden leer las noches de Dexcom (${impact.detail}): no se compara sin ellas.")
        is BasalImpact.ZoneChanged -> listOf(NightZoneText.TITLE, NightZoneText.WHY, changeLine(impact.change))
        is BasalImpact.ZonesUnavailable -> listOf(NightZoneText.unreadable(impact.code))
        is BasalImpact.Done -> when (val result = impact.result) {
            is BasalChangeEvaluation.Insufficient -> listOfNotNull("Insuficiente", when (result.reason) {
                BasalInsufficientReason.NOT_ENOUGH_DAYS -> "Hacen falta dosis anotadas en al menos dos días."
                BasalInsufficientReason.STABLE_DOSE -> "Dosis estable, sin cambios recientes."
                BasalInsufficientReason.FEW_BEFORE ->
                    "Faltan despertares antes del cambio (${result.checkIns} de ${BasalChangeRules.MIN_CHECK_INS})."
                BasalInsufficientReason.NONE_AFTER -> "Faltan despertares después del cambio."
                BasalInsufficientReason.FEW_AFTER ->
                    "Faltan despertares después del cambio (${result.checkIns} de ${BasalChangeRules.MIN_CHECK_INS})."
            }, result.change?.let(::changeLine))
            is BasalChangeEvaluation.Evaluated -> listOf(
                when (result.verdict) {
                    BasalChangeVerdict.IMPROVED -> "Mejoría"
                    BasalChangeVerdict.WORSE -> "Empeoramiento"
                    BasalChangeVerdict.NO_CHANGE -> "Sin cambios significativos"
                },
                when (result.reason) {
                    BasalVerdictReason.SCORE_DOWN -> "Bajó la inestabilidad (${number(result.scoreBefore)} → ${number(result.scoreAfter)})."
                    BasalVerdictReason.SCORE_UP -> "Aumentó la inestabilidad (${number(result.scoreBefore)} → ${number(result.scoreAfter)})."
                    BasalVerdictReason.MEAN_WAKE_DOWN -> "Bajó la media al despertar " +
                        "(${result.before.meanWakeMgDl.toInt()} → ${result.after.meanWakeMgDl.toInt()} mg/dL)."
                    BasalVerdictReason.MEAN_WAKE_DOWN_MORE_NIGHT_HYPOS -> "Bajó la media al despertar pero aumentaron las hipos nocturnas."
                    BasalVerdictReason.NOT_SIGNIFICANT -> "La inestabilidad y la media al despertar apenas cambian " +
                        "(${number(result.scoreBefore)} → ${number(result.scoreAfter)})."
                },
                changeLine(result.change),
                window("Antes (${result.days} días)", result.before),
                window("Después (${result.days} días)", result.after),
            )
        }
    }

    private fun changeLine(change: org.bolusai.basal.BasalChange) =
        "Cambio: ${number(change.fromTotalU)} → ${number(change.toTotalU)} U al día desde el " +
            DATE.format(LocalDate.parse(change.day))

    fun page(shown: Int, total: Int) = "Se muestran las $shown anotaciones más recientes de $total."

    /** The dates searched, named as in Historial. */
    fun period(dates: HistoryPeriod.Dates): String =
        if (dates.from == dates.to) "El ${DATE.format(dates.from)}" else "Del ${DATE.format(dates.from)} al ${DATE.format(dates.to)}"

    fun voidQuestion(dose: BasalEvent.Dose, zone: ZoneId) =
        "¿Anular la basal de ${DoseHistoryText.units(dose.unitsText)} U del " +
            "${HistoryEditing.whenText(dose.takenAtEpochMs, zone)}? Queda en el registro marcada como anulada."

    /** Why an action did nothing, in plain words, with its stable code. */
    fun rejected(code: String): String = when (code) {
        BasalEditing.UNITS_INVALID -> "Escribe la dosis, mayor que cero"
        BasalEditing.NOTE_INVALID, BasalLogCodes.INVALID_NOTE -> "La nota es demasiado larga o tiene saltos de línea"
        HistoryEditing.TIME_INVALID -> "Escribe la fecha y hora como dd/mm/aaaa hh:mm"
        HistoryEditing.TIME_AMBIGUOUS -> "Esa hora no existe o se repite por el cambio de hora; elige otra"
        HistoryEditing.DATES_INVALID -> "Escribe las dos fechas como dd/mm/aaaa"
        HistoryEditing.DATES_REVERSED -> "La fecha «Desde» es posterior a «Hasta»"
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

    /**
     * The log by day, newest first. Without [dates] only the [RecentList.SIZE] newest entries are listed; with them,
     * the doses of those days (by the day they count for), [limit] at a time (ADR 0081). Day totals always count every
     * dose in force of the day.
     */
    fun view(read: BasalLogRead?, zone: ZoneId, atEpochMs: Long, limit: Int,
             dates: HistoryPeriod.Dates? = null): BasalView = when (read) {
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
                .filter { (dose, _) ->
                    dates == null || LocalDate.parse(dose.effectiveDate).let { !it.isBefore(dates.from) && !it.isAfter(dates.to) }
                }
            val shown = minOf(if (dates != null) limit else minOf(limit, RecentList.SIZE), items.size)
            val counted = state.doses.groupBy { it.effectiveDate }
            val days = items.take(shown).groupBy { it.first.effectiveDate }.map { (date, entries) ->
                val inForce = counted[date].orEmpty()
                BasalDay("${day(LocalDate.parse(date), today)} · ${total(inForce)} U", entries.map { (dose, voided) ->
                    BasalEntry(dose.eventId, "${CLOCK.format(Instant.ofEpochMilli(dose.takenAtEpochMs).atZone(zone))} · " +
                        "${DoseHistoryText.units(dose.unitsText)} U" + marks(dose, voided), voided, !voided)
                })
            }
            BasalView.Loaded(latest(state.latest, zone), days, shown, items.size, dates?.let(::period))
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
    /** ADR 0081: the dates searched in the history of basal; null lists the newest entries. */
    var dates: HistoryPeriod.Dates? = null
    /** Whether the two date fields of the search are shown, with what is typed in them. */
    var choosingDates = false
    var fromText = ""
    var toText = ""
    /** The stable code of the last rejected search, shown with its sentence until the next action. */
    var searchRejection: String? = null
    /** The stable code of the last rejected action, shown with its sentence until the next action. */
    var rejection: String? = null
    /** ADR 0110: the dose the last «Guardar» stored; while set, its confirmation takes the place of the form. */
    var savedDoseId: String? = null
    /** ADR 0104: what the same «Guardar» did with the waking glucose; shown in that confirmation. */
    var wakeNote: String? = null
    /** «Glucosa al levantarme»; null until the screen opens it from the latest reading (ADR 0049). */
    var checkIn: CheckInForm? = null
    var checkInRejection: String? = null
    /** ADR 0110: as [savedDoseId], for the waking glucose. */
    var savedCheckInId: String? = null
    /** The last «Evaluar» of «Impacto cambios»; it is not stored. */
    var impact: BasalImpact? = null
    /** ADR 0126: which cards under the form are open; the screen starts with them folded. */
    val folds = mutableMapOf<String, Boolean>()
    /** ADR 0054: the nights read for «Estado basal» and the history, and the late-dose form. */
    val status = BasalStatusModel()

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
        dates = null
        choosingDates = false
        fromText = ""
        toText = ""
        searchRejection = null
        rejection = null
        savedDoseId = null
        wakeNote = null
        checkIn = null
        checkInRejection = null
        savedCheckInId = null
        impact = null
        folds.clear()
        status.reset()
    }

    override fun onCleared() = store.close()
}

/** Which part of Basal to draw: the chart of the last 24 h sits between the forms and «Impacto cambios» (ADR 0046). */
/** ADR 0054 adds the late-dose calculation, «Estado basal» and the 14-day history, drawn by [BasalStatusScreen]. */
internal enum class BasalPart { FORM, LATE, WAKE, STATUS, IMPACT, TIMELINE, HISTORY }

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
    private val saveCheckIn: () -> Unit = {},
    private val evaluate: (Int) -> Unit = {},
    private val nowEpochMs: Long = 0L,
    /** ADR 0050: the injection site of the new dose, drawn inside the form before «Guardar». */
    private val beforeSave: ((LinearLayout) -> Unit)? = null,
    /** ADR 0081: back to the newest entries, open the two dates, and search them. */
    private val recent: () -> Unit = {},
    private val chooseDates: () -> Unit = {},
    private val search: () -> Unit = {},
    /** ADR 0092: where an entry went (Dexcom), drawn under it; nothing without external writes. */
    private val sync: ((BasalEntry, LinearLayout) -> Unit)? = null,
    /** ADR 0104: the stored Dexcom readings of a window (end, span); null looks nothing up. */
    private val readings: ((Long, Long) -> GlucoseChartPresentation)? = null,
    /** ADR 0104: the box of the form changed; the activity remembers it. */
    private val rememberWake: (Boolean) -> Unit = {},
    /** ADR 0110: «Anotar otra» of each confirmation brings its form back. */
    private val another: () -> Unit = {},
    private val anotherCheckIn: () -> Unit = {},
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
        BasalPart.WAKE -> wake()
        BasalPart.IMPACT -> impact()
        BasalPart.HISTORY -> history()
        BasalPart.LATE, BasalPart.STATUS, BasalPart.TIMELINE -> Unit
    }

    /** A card under the form: its header says what it holds and it opens on a touch, or when it needs an answer. */
    private fun card(title: String, summary: String?, tag: String, icon: Int, tone: DuoTone, needed: Boolean = false): LinearLayout =
        kit.fold(content, title, summary, tag, model.folds[tag] == true || needed) { model.folds[tag] = it }
            .also { kit.foldIcon(content, tag, icon, tone) }

    private companion object { const val IMPACT_DETAIL = "Compara antes y después" }

    /** «Glucosa al levantarme»: the latest reading, or a typed value, with its time; one «Guardar». */
    private fun wake() {
        val form = model.checkIn ?: return
        model.savedCheckInId?.let { id ->
            val stored = (model.state as? BasalLogRead.Available)?.state?.checkIns?.firstOrNull { it.eventId == id }
            kit.saved(content, BasalText.WAKE_SAVED, listOfNotNull(stored?.let { BasalText.savedLine(it, zone) }),
                "basal:wake", BasalText.AGAIN, anotherCheckIn)
            return
        }
        val latest = (model.state as? BasalLogRead.Available)?.let { BasalText.latestWake(it.state, zone) }
        val box = card(BasalText.WAKE_TITLE, latest, "basal:wake", R.drawable.ic_sun, DuoTone.AMBER, model.checkInRejection != null)
        latest?.let { label(it, "basal:wake:latest", parent = box) }
        model.checkInRejection?.let { label(BasalText.checkInRejected(it), "basal:wake:rejected", ink = R.color.error_text, parent = box) }
        val source = label(BasalText.prefillLine(form.prefill, nowEpochMs, zone, form.lookup), "basal:wake:source", 13f,
            ink = R.color.secondary_text, parent = box)
        fun update(change: (CheckInForm) -> CheckInForm) { model.checkIn = model.checkIn?.let(change) }
        val value = kit.field(box, BasalText.WAKE_VALUE, "basal:wake:value", form.value) { v -> update { it.copy(value = v) } }
        // ADR 0104: a new time brings the reading of that time, in place, so the field keeps its focus and caret.
        fun retime(text: String) {
            val before = model.checkIn ?: return
            val after = readings?.let { BasalCheckIns.retimed(before, text, zone, it) } ?: before.copy(whenText = text)
            model.checkIn = after
            if (after.value != before.value) value.setText(after.value)
            source.text = BasalText.prefillLine(after.prefill, nowEpochMs, zone, after.lookup)
        }
        kit.field(box, BasalText.WHEN, "basal:wake:when", form.whenText, ::retime)
            .asText(InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_NORMAL)
        kit.views.inline(box, BasalText.CALENDAR, "basal:wake:when:pick", true) { pickWhen(form.whenText, ::retime) }
        kit.views.primary(box, BasalText.SAVE, "basal:wake:save", true, saveCheckIn)
        kit.views.help(box, BasalText.WAKE_HELP, "basal:wake:help")
    }

    /** «Impacto cambios»: two buttons, as bolus_ai, and the last result with its evidence. */
    private fun impact() {
        val box = card(BasalText.IMPACT_TITLE, IMPACT_DETAIL, "basal:impact", R.drawable.ic_chart, DuoTone.VIOLET, model.impact != null)
        BasalText.impact(model.impact).forEachIndexed { index, line ->
            label(line, "basal:impact:line:$index", if (index == 0) 16f else 14f, bold = index == 0, parent = box)
        }
        for (days in BasalChangeRules.WINDOW_DAYS) {
            kit.views.secondary(box, BasalText.evaluateButton(days), "basal:impact:evaluate:$days", true) { evaluate(days) }
        }
        kit.views.help(box, BasalText.IMPACT_HELP, "basal:impact:help")
    }

    /** «Anotar basal» as bolus_ai's form: dose, date and time, one «Guardar». */
    private fun form() {
        val form = model.form ?: return
        // ADR 0110: after «Guardar» the form gives its place to what was stored, so the touch cannot go unnoticed.
        model.savedDoseId?.let { id ->
            val stored = (model.state as? BasalLogRead.Available)?.state?.doses?.firstOrNull { it.eventId == id }
            kit.saved(content, BasalText.SAVED, listOfNotNull(stored?.let { BasalText.savedLine(it, zone) }, model.wakeNote),
                "basal:form", BasalText.AGAIN, another)
            return
        }
        // ADR 0126: the pen shows the dose typed; nothing on it when it is blank or not a number.
        fun dose(typed: String) = typed.trim().takeIf { text -> text.replace(',', '.').toDoubleOrNull()?.let { it > 0 } == true }
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "basal:form"
            content.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
        }
        val pen = Pieces(context).pen(content, dose(form.units), basal = true)
        content.removeView(pen)
        content.addView(pen, content.indexOfChild(box))
        fun update(change: (BasalForm) -> BasalForm) { model.form = model.form?.let(change) }
        AmountStepper.field(context, box, kit, BasalText.UNITS, "basal:form:units", form.units, "1") { v ->
            update { it.copy(units = v) }
            pen.show(dose(v))
        }.textSize = 30f
        if (BasalEditing.showsPrefill(form)) form.prefill?.let {
            kit.views.help(box, BasalText.prefillLine(it, zone), "basal:form:prefill")
        }
        // ADR 0104: the line under the box says what «Guardar» will note; a typed time updates it in place.
        var wakeLine: TextView? = null
        fun wakeText(whenText: String) = readings?.let {
            BasalText.withDoseLine(BasalCheckIns.withDose(whenText, zone, model.state, it), nowEpochMs, zone)
        }.orEmpty()
        kit.field(box, BasalText.WHEN, "basal:form:when", form.whenText) { v ->
            update { it.copy(whenText = v) }
            wakeLine?.text = wakeText(v)
        }.asText(InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_NORMAL)
        kit.views.inline(box, BasalText.CALENDAR, "basal:form:when:pick", true) {
            pickWhen(form.whenText) { text -> update { it.copy(whenText = text) } }
        }
        kit.field(box, BasalText.NOTE, "basal:form:note", form.note) { v -> update { it.copy(note = v) } }.asText()
        CheckBox(context).apply {
            text = BasalText.WITH_WAKE
            tag = "basal:form:wake"
            isChecked = form.withWake
            textSize = 15f
            minHeight = dp(48)
            setTextColor(context.getColor(R.color.primary_text))
            Surfaces.switch(this)
            setOnCheckedChangeListener { _, ticked ->
                update { it.copy(withWake = ticked) }
                rememberWake(ticked)
                refresh()
            }
            box.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        if (form.withWake) wakeLine = label(wakeText(form.whenText), "basal:form:wake:line", 13f,
            ink = R.color.secondary_text, parent = box)
        beforeSave?.invoke(box)
        // ADR 0077: why «Guardar» stored nothing is said by the button, under the body map, where it is in view.
        if (model.edit == null) {
            model.rejection?.let { label(BasalText.rejected(it), "basal:form:rejected", ink = R.color.error_text, parent = box) }
        }
        kit.views.primary(box, BasalText.SAVE, "basal:form:save", true, save)
        kit.views.help(box, BasalText.LOCAL, "basal:form:local")
    }

    private fun history() {
        val asked = model.edit != null || view is BasalView.Loaded && (view.pages || model.choosingDates)
        val host = card(BasalText.HISTORY, (view as? BasalView.Loaded)?.latest, "basal:history", R.drawable.ic_clock, DuoTone.VIOLET,
            asked || view is BasalView.Unavailable)
        when (view) {
            is BasalView.Unavailable -> label(view.line, "basal:state", ink = R.color.error_text, parent = host)
            is BasalView.Loaded -> {
                label(view.latest, "basal:latest", bold = true, parent = host)
                // ADR 0081: the search appears once the log holds more than the list draws.
                if (view.pages || model.choosingDates || view.total > RecentList.SIZE) searchChooser(host)
                view.period?.let { label(it, "basal:period", bold = true) }
                if (view.pages && view.total == 0) {
                    label(BasalText.NONE_IN_PERIOD, "basal:period:empty", 13f, ink = R.color.secondary_text, parent = host)
                }
                view.days.forEachIndexed { index, day ->
                    label(day.header, "basal:day:$index", 14f, bold = true, ink = R.color.secondary_text, parent = host).apply {
                        (layoutParams as LinearLayout.LayoutParams).apply { topMargin = dp(10); bottomMargin = dp(8) }
                    }
                    // ADR 0103: one card per dose, as in Historial.
                    day.entries.forEach { entry ->
                        val card = EntryCards.card(context, host, "basal:card:${entry.eventId}", R.drawable.ic_pen,
                            DuoTone.GREEN, entry.line, "basal:entry:${entry.eventId}", entry.voided)
                        sync?.invoke(entry, card)
                        val editing = model.edit
                        if (editing != null && editing.targetId == entry.eventId) editForm(editing, card)
                        else if (entry.editable) kit.views.inline(EntryCards.actions(context, card), BasalText.EDIT,
                            "basal:edit:${entry.eventId}", true) { edit(entry) }
                    }
                }
                if (view.shown < view.total) {
                    label(BasalText.page(view.shown, view.total), "basal:page", 13f, ink = R.color.secondary_text, parent = host)
                    // ADR 0081: only a search by dates pages; the newest entries send to it for the rest.
                    if (!view.pages) label(BasalText.FIND_OTHERS, "basal:find", 13f, ink = R.color.secondary_text, parent = host)
                    else Button(context).apply {
                        text = BasalText.MORE
                        tag = "basal:more"
                        isAllCaps = false
                        setOnClickListener { more() }
                        host.addView(this, LinearLayout.LayoutParams(-1, -2))
                        Surfaces.button(this) // ADR 0103
                    }
                }
            }
        }
    }

    /** «Más recientes» or two dates, as the period of Historial (ADR 0081). */
    private fun searchChooser(host: LinearLayout) {
        val newest = model.dates == null && !model.choosingDates
        kit.choices(host, listOf(FormKit.Option(BasalText.RECENT, "basal:search:recent", newest, run = recent),
            FormKit.Option(BasalText.CHOOSE_DATES, "basal:search:dates", !newest, run = chooseDates)))
        if (!model.choosingDates) return
        val dates = kit.columns(host)
        val from = kit.cell(dates)
        val to = kit.cell(dates)
        val kind = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE
        kit.field(from, BasalText.FROM, "basal:search:from", model.fromText) { model.fromText = it }.asText(kind)
        kit.views.inline(from, BasalText.CALENDAR, "basal:search:from:pick", true) { pickDay(model.fromText) { model.fromText = it } }
        kit.field(to, BasalText.TO, "basal:search:to", model.toText) { model.toText = it }.asText(kind)
        kit.views.inline(to, BasalText.CALENDAR, "basal:search:to:pick", true) { pickDay(model.toText) { model.toText = it } }
        model.searchRejection?.let { label(BasalText.rejected(it), "basal:search:rejected", ink = R.color.error_text, parent = host) }
        kit.views.primary(host, BasalText.SEARCH, "basal:search", true, search)
    }

    /** The system date picker, opened on the typed day when it can be read, else on today. */
    private fun pickDay(typed: String, set: (String) -> Unit) {
        val start = runCatching { LocalDate.parse(typed.trim(), DateTimeFormatter.ofPattern("dd/MM/uuuu")) }.getOrNull()
            ?: LocalDate.now(zone)
        DatePickerDialog(context, { _, year, month, dayOfMonth ->
            set(HistoryEditing.dayText(LocalDate.of(year, month + 1, dayOfMonth)))
            refresh()
        }, start.year, start.monthValue - 1, start.dayOfMonth).show()
    }

    /** The correction of one dose, under it, as every form of Next: tap, change, one «Guardar». */
    private fun editForm(edit: BasalForm, parent: LinearLayout) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "basal:edit_form"
            parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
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
        kit.views.danger(box, BasalText.VOID, "basal:edit_form:void", true, void)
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
