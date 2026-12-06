package org.bolusai.next.ui

import android.content.Context
import android.text.InputType
import android.widget.LinearLayout
import org.bolusai.next.R
import org.bolusai.next.report.ClinicReportExport
import org.bolusai.next.report.ClinicReportPeriods
import org.bolusai.next.report.ReportFormat
import org.bolusai.next.report.ReportPeriod
import org.bolusai.next.report.ReportPeriodChoice
import java.time.ZoneId

/** What the last action of the report card amounts to. */
internal sealed interface ClinicReportOutcome {
    data class Saved(val format: ReportFormat) : ClinicReportOutcome
    data class Rejected(val code: String) : ClinicReportOutcome
}

/**
 * The report card of «Estadísticas» (ADR 0085): the chosen period, the typed dates and the outcome of the last save.
 * Decisión pendiente 10: it starts from [ClinicReportPeriods.PRESELECTED], which is null, so nothing is chosen.
 */
internal class ClinicReportModel {
    var choice: ReportPeriodChoice? = ClinicReportPeriods.PRESELECTED
    var choosingDates = false
    var fromText = ""
    var toText = ""
    var outcome: ClinicReportOutcome? = null

    /** Reads the typed dates into the choice; false, with the outcome saying why, when they cannot be one. */
    fun chooseDates(): Boolean {
        val (dates, code) = HistoryEditing.dates(fromText, toText)
        outcome = code?.let { ClinicReportOutcome.Rejected(it) }
        choice = dates?.let { ReportPeriodChoice.Dates(it.from, it.to) }
        return dates != null
    }

    fun reset() {
        choice = ClinicReportPeriods.PRESELECTED
        choosingDates = false
        fromText = ""
        toText = ""
        outcome = null
    }
}

/** Pure words of the report card. */
internal object ClinicReportCardText {
    const val TITLE = "Informe para la consulta"
    const val HELP = "PDF o CSV con la glucosa y su perfil por horas, la insulina y las comidas del periodo que " +
        "elijas. Se hace en este móvil y lo guardas o compartes con el selector del sistema; no se envía a ningún sitio."
    const val CHOOSE = "Elige el periodo del informe."
    const val DATES = "Elegir fechas"
    const val FROM = "Desde (dd/mm/aaaa)"
    const val TO = "Hasta (dd/mm/aaaa)"
    const val USE_DATES = "Usar estas fechas"
    const val PDF = "Guardar PDF"
    const val CSV = "Guardar CSV"

    fun option(days: Int) = "$days días"

    /** The chosen period in plain words, or why it cannot be a report. */
    fun period(choice: ReportPeriodChoice, nowEpochMs: Long, zone: ZoneId): Pair<String, Boolean> =
        when (val resolution = ReportPeriod.resolve(choice, nowEpochMs, zone)) {
            is ReportPeriod.Companion.Resolution.Rejected -> rejected(resolution.code) to false
            is ReportPeriod.Companion.Resolution.Resolved -> resolution.period.let {
                val days = it.days.size
                "Del ${HistoryEditing.dayText(it.from)} al ${HistoryEditing.dayText(it.to)} " +
                    "(${if (days == 1) "1 día" else "$days días"}" +
                    (if (choice is ReportPeriodChoice.LastDays) ", hasta ayer" else "") + ")"
            } to true
        }

    fun saved(format: ReportFormat) = "Informe guardado (${format.name})."

    fun rejected(code: String): String = when (code) {
        HistoryEditing.DATES_INVALID -> "Escribe las dos fechas como dd/mm/aaaa"
        HistoryEditing.DATES_REVERSED, ClinicReportPeriods.DATES_REVERSED -> "La fecha «Desde» es posterior a «Hasta»"
        ClinicReportPeriods.FUTURE_DAY -> "El periodo no puede terminar después de hoy"
        ClinicReportPeriods.TOO_LONG -> "El periodo puede tener como mucho ${ClinicReportPeriods.MAX_DAYS} días"
        ClinicReportPeriods.NOT_A_LENGTH -> "Ese periodo no se ofrece"
        ClinicReportExport.PERIOD_LOST -> "El periodo elegido se ha perdido; vuelve a elegirlo"
        ClinicReportExport.WRITE_FAILED, ClinicReportExport.NOT_OPENED -> "No se ha podido escribir el archivo"
        else -> "No se ha guardado el informe"
    } + " ($code)."
}

/** Views of the report card, appended below the figures of «Estadísticas». The activity saves and repaints. */
internal class ClinicReportScreen(
    context: Context,
    private val content: LinearLayout,
    private val model: ClinicReportModel,
    private val nowEpochMs: Long,
    private val zone: ZoneId,
    private val choose: (ReportPeriodChoice?) -> Unit,
    private val openDates: () -> Unit,
    private val useDates: () -> Unit,
    private val save: (ReportFormat) -> Unit,
) {
    private val kit = FormKit(context)

    fun render() {
        val box = kit.card(content, ClinicReportCardText.TITLE, "report:card")
        kit.views.help(box, ClinicReportCardText.HELP, "report:help")
        val choice = model.choice
        kit.choices(box, ClinicReportPeriods.LAST_DAYS.map { days ->
            FormKit.Option(ClinicReportCardText.option(days), "report:days:$days",
                !model.choosingDates && choice == ReportPeriodChoice.LastDays(days)) {
                choose(ReportPeriodChoice.LastDays(days))
            }
        } + FormKit.Option(ClinicReportCardText.DATES, "report:dates", model.choosingDates) { openDates() })
        if (model.choosingDates) {
            val row = kit.columns(box)
            kit.field(kit.cell(row), ClinicReportCardText.FROM, "report:from", model.fromText) { model.fromText = it }
                .inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE
            kit.field(kit.cell(row), ClinicReportCardText.TO, "report:to", model.toText) { model.toText = it }
                .inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE
            kit.views.secondary(box, ClinicReportCardText.USE_DATES, "report:use_dates", true, useDates)
        }
        model.outcome?.let { outcome ->
            when (outcome) {
                is ClinicReportOutcome.Saved ->
                    kit.views.text(box, ClinicReportCardText.saved(outcome.format), "report:saved", 14f)
                is ClinicReportOutcome.Rejected -> kit.views.text(box, ClinicReportCardText.rejected(outcome.code),
                    "report:rejected", 14f, false, R.color.error_text)
            }
        }
        if (choice == null) {
            kit.views.text(box, ClinicReportCardText.CHOOSE, "report:choose", 15f)
            return
        }
        val (text, usable) = ClinicReportCardText.period(choice, nowEpochMs, zone)
        kit.views.text(box, text, "report:period", 15f, false, if (usable) R.color.primary_text else R.color.error_text)
        if (!usable) return
        kit.views.primary(box, ClinicReportCardText.PDF, "report:pdf", true) { save(ReportFormat.PDF) }
        kit.views.secondary(box, ClinicReportCardText.CSV, "report:csv", true) { save(ReportFormat.CSV) }
    }
}
