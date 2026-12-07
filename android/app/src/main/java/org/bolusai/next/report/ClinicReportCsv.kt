package org.bolusai.next.report

import org.bolusai.dexcomg7.AmbulatoryGlucoseProfile
import org.bolusai.dexcomg7.HourProfile
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * The clinic report as CSV (ADR 0099), for a spreadsheet in Spanish:
 *
 * - UTF-8 with a byte order mark, so Excel reads the accents; lines end in CRLF (RFC 4180);
 * - separator `;` and decimal comma, no thousands separator; numbers are plain, units are in the headers;
 * - instants in ISO 8601 with the offset of the zone (`2026-12-05T13:05:00+01:00`), days as `2026-12-05` in the zone
 *   the report states;
 * - a cell with `;`, `"`, a line break or spaces at its ends is quoted and its quotes doubled; free text that starts as
 *   a formula (`=`, `+`, `-`, `@`, tab) gets a leading `'`, so a spreadsheet shows it and never runs it;
 * - an empty cell is a value that is not known or not stated, never 0;
 * - sections one after another: a title row, a header row, the rows, an empty row.
 */
internal object ClinicReportCsv {
    const val MIME = "text/csv"
    const val SEPARATOR = ';'
    const val BOM = "\uFEFF"
    private const val EOL = "\r\n"
    private val INSTANT = DateTimeFormatter.ISO_OFFSET_DATE_TIME
    private val HOUR = DateTimeFormatter.ofPattern("HH:mm")

    /** One cell, quoted when it needs it. */
    fun cell(value: String): String = if (value.any { it == SEPARATOR || it == '"' || it == '\n' || it == '\r' } ||
        value != value.trim()) "\"" + value.replace("\"", "\"\"") + "\"" else value

    /** A cell of free text typed by the user: never read as a formula by a spreadsheet. */
    fun text(value: String): String = cell(if (value.isNotEmpty() && value[0] in "=+-@\t\r") "'$value" else value)

    private fun row(vararg cells: String): String = cells.joinToString(SEPARATOR.toString()) + EOL

    private fun number(value: BigDecimal?): String = value?.let(ClinicReportText::decimal).orEmpty()

    private fun instant(report: ClinicReport, epochMs: Long): String =
        INSTANT.format(Instant.ofEpochMilli(epochMs).atZone(report.period.zone).truncatedTo(ChronoUnit.SECONDS))

    private fun date(date: LocalDate): String = date.toString()

    fun write(report: ClinicReport): String = buildString {
        append(BOM)
        append(row(cell(ClinicReportText.TITLE)))
        append(row("Dato", "Valor"))
        append(row("Periodo desde", instant(report, report.period.fromEpochMs)))
        append(row("Periodo hasta (sin incluir)", instant(report, report.period.toEpochMs)))
        append(row("Días del periodo", report.period.days.size.toString()))
        append(row("Generado", instant(report, report.generatedAtEpochMs)))
        append(row("Zona horaria", cell(report.period.zone.id)))
        append(row("Formato", cell("UTF-8; separador punto y coma; decimales con coma; fechas ISO 8601 con desfase; " +
            "celda vacía = sin dato (nunca 0)")))
        append(row("Fuente", cell(ClinicReportText.SOURCE)))
        append(EOL)

        append(row(cell(ClinicReportText.GLUCOSE)))
        append(figures(ClinicReportText.glucose(report)))
        append(EOL)

        append(row(cell(ClinicReportText.AGP)))
        append(row("Hora", "Lecturas", "P5 (mg/dL)", "P25 (mg/dL)", "Mediana (mg/dL)", "P75 (mg/dL)", "P95 (mg/dL)"))
        when (val profile = report.glucose.profile) {
            is AmbulatoryGlucoseProfile.Computed -> profile.hours.forEach { hour ->
                val label = HOUR.format(java.time.LocalTime.of(hour.hour, 0))
                when (hour) {
                    is HourProfile.NoReadings -> append(row(label, "0", "", "", "", "", ""))
                    is HourProfile.Computed -> append(row(label, hour.readings.toString(),
                        *hour.percentiles.map { number(BigDecimal.valueOf(it.hundredthsMgDl, 2)) }.toTypedArray()))
                }
            }
            else -> append(row("Sin dato porque", cell(ClinicReportText.glucose(report).first().cause.orEmpty())))
        }
        append(EOL)

        append(row("Medias diarias"))
        append(figures(ClinicReportText.means(report)))
        append(EOL)

        append(row(cell(ClinicReportText.INSULIN)))
        append(row("Fecha", "Insulina rápida (U)", "Dosis rápidas", "Registro de dosis", "Insulina basal (U)",
            "Dosis basales", "Insulina total (U)"))
        val insulin = report.insulin
        insulin.days.forEach { day ->
            append(row(date(day.date), number(day.rapid?.total), day.rapid?.entries?.toString().orEmpty(),
                cell(insulin.rapidProblem?.let(ClinicReportText::problem)
                    ?: ClinicReportText.coverage(day.rapidCoverage, report.period.zone)),
                number(day.basal?.total), day.basal?.entries?.toString().orEmpty(), number(day.total)))
        }
        insulin.basalProblem?.let { append(row("Basal", cell(ClinicReportText.problem(it)))) }
        append(EOL)

        append(row(cell(ClinicReportText.CARBS)))
        append(row("Fecha", "Hidratos (g)", "Comidas", "Registro de comidas"))
        val meals = report.meals
        if (meals.problem != null) append(row("Sin dato porque", cell(ClinicReportText.problem(meals.problem))))
        meals.days.forEach { day ->
            append(row(date(day.date), number(day.carbs?.total), day.carbs?.entries?.toString().orEmpty(),
                cell(ClinicReportText.coverage(day.coverage, report.period.zone))))
        }
        append(EOL)

        append(row(cell(ClinicReportText.MEALS)))
        append(row("Fecha y hora", "Nombre", "Hidratos (g)", "Fibra (g)", "Grasa (g)", "Proteína (g)"))
        meals.meals.forEach { meal ->
            append(row(instant(report, meal.takenAtEpochMs), text(meal.name.orEmpty()), number(meal.carbs),
                number(meal.fiber), number(meal.fat), number(meal.protein)))
        }
    }

    private fun figures(figures: List<ReportFigure>): String = buildString {
        append(row("Métrica", "Valor", "Unidad", "Calculado sobre", "Sin dato porque"))
        figures.forEach { append(row(cell(it.label), it.value.orEmpty(), cell(it.unit), cell(it.base), cell(it.cause.orEmpty()))) }
    }

    /** UTF-8 bytes of [text], the BOM included. */
    fun bytes(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)
}
