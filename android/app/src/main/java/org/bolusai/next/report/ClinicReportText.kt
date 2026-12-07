package org.bolusai.next.report

import org.bolusai.dexcomg7.GlucoseStatistics
import org.bolusai.dexcomg7.GlucoseStatsCount
import org.bolusai.dexcomg7.GlucoseStatsShare
import org.bolusai.dexcomg7.ComputeGlucoseStatistics
import org.bolusai.dexcomg7.PresentGlucoseChart
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * One figure of the report: [value] in [unit] computed over [base], or null with the [cause] that leaves it without
 * one. The PDF and the CSV say the same figures with the same words (ADR 0099).
 */
internal data class ReportFigure(val key: String, val label: String, val value: String?, val unit: String, val base: String,
                                 val cause: String? = null)

/** Words and numbers of the clinic report, shared by the PDF and the CSV. Spanish; no project names (ADR 0078). */
internal object ClinicReportText {
    const val TITLE = "Informe para la consulta"
    const val SOURCE = "Datos guardados en este móvil: lecturas del sensor Dexcom y registros de insulina y comidas " +
        "anotados por el usuario. Informe descriptivo."
    const val NO_DATA = "sin datos suficientes"
    const val GLUCOSE = "Glucosa"
    const val AGP = "Perfil glucémico ambulatorio (AGP)"
    const val INSULIN = "Insulina por día"
    const val CARBS = "Hidratos por día"
    const val MEALS = "Comidas"
    const val UNNAMED = "Sin nombre"
    const val NOT_STATED = "—"
    const val NOT_STATED_LEGEND = "«—»: no anotado (nunca cuenta como 0)."
    private val DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy")
    private val MOMENT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

    /** Exact decimal with the Spanish comma and no thousands separator: `12,5`, `0`. */
    fun decimal(value: BigDecimal): String =
        if (value.signum() == 0) "0" else value.stripTrailingZeros().toPlainString().replace('.', ',')

    /** A mean, already at one decimal: its decimal is kept, `12,0`. */
    fun mean(value: BigDecimal): String = value.setScale(1, RoundingMode.HALF_EVEN).toPlainString().replace('.', ',')

    /** A share already rounded to a tenth by the shared rule: `65,4`. */
    fun percent(value: Double): String = mean(BigDecimal.valueOf(value))

    fun day(date: LocalDate): String = DAY.format(date)

    fun moment(epochMs: Long, zone: ZoneId): String = MOMENT.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    fun clock(epochMs: Long, zone: ZoneId): String = CLOCK.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    private fun count(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"

    fun readings(n: Int) = count(n, "lectura", "lecturas")

    fun days(n: Int) = count(n, "día", "días")

    fun period(report: ClinicReport): String = report.period.let {
        "Del ${day(it.from)} al ${day(it.to)} (${days(it.days.size)})" +
            if (it.toEpochMs < ReportPeriod.start(it.to.plusDays(1), it.zone)) ", el último hasta las " +
                "${clock(it.toEpochMs, it.zone)}" else ""
    }

    fun generated(report: ClinicReport): String =
        "Generado el ${moment(report.generatedAtEpochMs, report.period.zone)} · zona horaria ${report.period.zone.id}"

    /** What a log that cannot be used is, in plain words, with its stable code. */
    fun problem(code: String): String = when (code) {
        BuildClinicReport.READ_PENDING -> "registro sin leer"
        BuildClinicReport.DOSES_NOT_STARTED -> "registro de dosis sin empezar"
        BuildClinicReport.MEALS_NOT_STARTED -> "registro de comidas sin empezar"
        BuildClinicReport.FUTURE_DOSE -> "hay una dosis rápida con hora posterior a ahora"
        BuildClinicReport.FUTURE_BASAL -> "hay una dosis basal con hora posterior a ahora"
        BuildClinicReport.FUTURE_MEAL -> "hay una comida con hora posterior a ahora"
        else -> "el registro no se puede leer"
    } + " ($code)"

    /** The state of a day of a log with a start: complete, not covered, or which part is known. */
    fun coverage(coverage: DayCoverage?, zone: ZoneId): String = when (coverage) {
        null -> "sin datos"
        DayCoverage.Complete -> "completo"
        DayCoverage.NotTracked -> "sin registrar"
        is DayCoverage.Partial -> listOfNotNull(coverage.startedAtEpochMs?.let { "registro desde las ${clock(it, zone)}" },
            if (coverage.inProgress) "día en curso" else null).joinToString(", ")
    }

    private fun gaps(ms: Long): String {
        val minutes = ms / 60_000L
        return when {
            minutes < 60 -> "$minutes min"
            minutes % 60 == 0L -> "${minutes / 60} h"
            else -> "${minutes / 60} h ${minutes % 60} min"
        }
    }

    /** The glucose figures, each with what it is computed over or why it has no value. */
    fun glucose(report: ClinicReport): List<ReportFigure> {
        val section = report.glucose
        val periodDays = report.period.days.size
        val labels = listOf(
            "readings" to "Lecturas del sensor contadas", "coverage" to "Datos del sensor en el periodo",
            "mean" to "Glucosa media", "gmi" to "GMI (indicador de gestión de la glucosa)",
            "in_range" to "Tiempo en rango", "below" to "Por debajo del rango", "above" to "Por encima del rango",
            "very_high" to "Muy altas", "min" to "Mínima", "max" to "Máxima")
        val units = mapOf("readings" to "lecturas", "coverage" to "%", "gmi" to "%", "in_range" to "%", "below" to "%",
            "above" to "%", "very_high" to "%")
        val stats = when (val s = section.stats) {
            is GlucoseStatistics.Computed -> s
            is GlucoseStatistics.Unavailable -> return labels.map { (key, label) ->
                ReportFigure(key, label, null, units[key] ?: "mg/dL", "", "$NO_DATA: no se pueden leer las lecturas del sensor (" +
                    listOfNotNull(s.cause.code, s.detail).joinToString(" · ") + ")")
            }
            is GlucoseStatistics.NoReadings -> return labels.map { (key, label) ->
                ReportFigure(key, label, null, units[key] ?: "mg/dL", "", "$NO_DATA: sin lecturas del sensor en el periodo")
            }
        }
        val n = stats.readings
        val base = "${readings(n)} en ${section.daysWithReadings} de ${days(periodDays)}"
        val unusable = section.rangeProblem?.let { "los límites guardados en Estadísticas no se pueden usar ($it)" }
        fun share(key: String, label: String, figure: GlucoseStatsCount, above: Boolean, undeclared: String): ReportFigure =
            when (figure) {
                GlucoseStatsCount.NotDeclared -> ReportFigure(key, label, null, "%", base, "$NO_DATA: ${unusable ?: undeclared}")
                is GlucoseStatsCount.Counted -> ReportFigure(key,
                    "$label (${if (above) ">" else "<"} ${figure.thresholdMgDl} mg/dL)",
                    percent(ComputeGlucoseStatistics.percent(figure.count, n)), "%", "${figure.count} de ${readings(n)}")
            }
        val coverage = stats.coverage
        return listOf(
            ReportFigure("readings", labels[0].second, n.toString(), "lecturas",
                "${days(section.daysWithReadings)} con lecturas de ${days(periodDays)}" +
                    if (stats.excludedReadings > 0) "; ${stats.excludedReadings} guardadas no se cuentan (repetidas o en " +
                        "conflicto, fuera del intervalo del sensor o medidas después de recibirse)" else ""),
            ReportFigure("coverage", labels[1].second, percent(coverage.coveredPerMille / 10.0), "%",
                if (coverage.complete) "ningún hueco de más de ${PresentGlucoseChart.GAP_THRESHOLD_MS / 60_000L} min sin lectura"
                else "${coverage.gaps} ${if (coverage.gaps == 1) "hueco" else "huecos"} de más de " +
                    "${PresentGlucoseChart.GAP_THRESHOLD_MS / 60_000L} min sin lectura (${gaps(coverage.gapMs)} en total)"),
            ReportFigure("mean", labels[2].second, stats.meanMgDl.toLong().toString(), "mg/dL", base),
            ReportFigure("gmi", labels[3].second, section.gmi?.let { percent(it.percent) }, "%", base,
                if (section.gmi == null) NO_DATA else null),
            when (val range = stats.inRange) {
                GlucoseStatsShare.NotDeclared -> ReportFigure("in_range", labels[4].second, null, "%", base,
                    "$NO_DATA: ${unusable ?: "sin rango declarado en Estadísticas"}")
                is GlucoseStatsShare.Share -> ReportFigure("in_range",
                    "${labels[4].second} (${range.lowMgDl}–${range.highMgDl} mg/dL)", percent(range.percent), "%",
                    "${range.count} de ${readings(n)}")
            },
            share("below", labels[5].second, stats.belowRange, false, "sin rango declarado en Estadísticas"),
            share("above", labels[6].second, stats.aboveRange, true, "sin rango declarado en Estadísticas"),
            share("very_high", labels[7].second, stats.veryHigh, true, "sin límite de «muy altas» declarado en Estadísticas"),
            ReportFigure("min", labels[8].second, stats.minMgDl.toString(), "mg/dL", base),
            ReportFigure("max", labels[9].second, stats.maxMgDl.toString(), "mg/dL", base),
        )
    }

    /** The daily means of insulin and carbohydrates, each with the days it is over or why there is none. */
    fun means(report: ClinicReport): List<ReportFigure> {
        val insulin = report.insulin
        val periodDays = report.period.days.size
        fun figure(key: String, label: String, unit: String, mean: DailyMean, problem: String?, over: String,
                   none: String): ReportFigure = when {
            problem != null -> ReportFigure(key, label, null, unit, "", "$NO_DATA: ${problem(problem)}")
            mean.mean == null -> ReportFigure(key, label, null, unit, "", "$NO_DATA: $none")
            else -> ReportFigure(key, label, mean(mean.mean), unit,
                "media de ${mean.days} de ${days(periodDays)}: ${if (mean.days == 1) "el día" else "los días"} $over")
        }
        return listOf(
            figure("rapid_mean", "Insulina rápida: media diaria", "U/día", insulin.rapidMean, insulin.rapidProblem,
                "con el registro de dosis completo", "ningún día completo del registro de dosis"),
            figure("basal_mean", "Insulina basal: media diaria", "U/día", insulin.basalMean, insulin.basalProblem,
                "con basal anotada", "ningún día con basal anotada"),
            figure("total_mean", "Insulina total (rápida + basal): media diaria", "U/día", insulin.totalMean,
                insulin.rapidProblem ?: insulin.basalProblem, "con el registro de dosis completo y basal anotada",
                "ningún día con el registro de dosis completo y basal anotada"),
            figure("carbs_mean", "Hidratos: media diaria", "g/día", report.meals.carbsMean, report.meals.problem,
                "con el registro de comidas completo", "ningún día completo del registro de comidas"),
        )
    }
}
