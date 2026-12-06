package org.bolusai.next.report

import org.bolusai.dexcomg7.AmbulatoryGlucoseProfile
import org.bolusai.dexcomg7.GlucoseStatistics
import org.bolusai.dexcomg7.GlucoseStatsShare
import org.bolusai.dexcomg7.HourProfile

/** One drawing instruction of a PDF page, in points from the top left corner of an A4 page. Pure data. */
internal sealed interface DrawOp {
    /** [y] is the baseline. [color] is ARGB. */
    data class Text(val x: Float, val y: Float, val text: String, val size: Float, val bold: Boolean = false,
                    val color: Int = ReportInk.TEXT) : DrawOp

    data class Line(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val width: Float, val color: Int) : DrawOp

    /** A filled polygon: [points] are x, y pairs. */
    data class Fill(val points: List<Pair<Float, Float>>, val color: Int) : DrawOp

    /** An open line through [points]. */
    data class Path(val points: List<Pair<Float, Float>>, val width: Float, val color: Int) : DrawOp
}

internal data class ReportPage(val number: Int, val ops: List<DrawOp>)

/** Colours of the PDF, ARGB. Presentation only. */
internal object ReportInk {
    const val TEXT = 0xFF1A1A1A.toInt()
    const val MUTED = 0xFF5F6368.toInt()
    const val CAUSE = 0xFFB3261E.toInt()
    const val RULE = 0xFFBDBDBD.toInt()
    const val AXIS = 0xFF757575.toInt()
    const val OUTER_BAND = 0xFFC6DAF5.toInt()
    const val INNER_BAND = 0xFF7EA6DE.toInt()
    const val MEDIAN = 0xFF0B3D91.toInt()
    const val RANGE = 0xFF2E7D32.toInt()
}

/**
 * Pure layout of the PDF of the clinic report (ADR 0085): every text, line and filled shape with its position on A4
 * pages (595 × 842 pt), paginated, with the header of a table repeated on each page it continues on. The Android layer
 * only draws these instructions. Text widths are estimated from the font size, so long cells are cut with «…» and long
 * lines wrap on words; the CSV keeps every text whole.
 */
internal object ClinicReportLayout {
    const val WIDTH = 595f
    const val HEIGHT = 842f
    const val MARGIN = 40f
    private const val BOTTOM = HEIGHT - MARGIN - 18f
    /** Estimated mean advance of a character of the default sans-serif font, as a fraction of its size. */
    private const val CHAR_WIDTH = 0.52f
    const val AGP_HEIGHT = 200f
    /** Lowest top of the profile's axis; it grows in steps of [AGP_STEP] to hold the 95th percentile. Presentation. */
    const val AGP_MIN_TOP = 350
    const val AGP_STEP = 50

    private class Cursor {
        val pages = mutableListOf<MutableList<DrawOp>>(mutableListOf())
        var y = MARGIN
        val ops get() = pages.last()

        fun room(height: Float): Boolean = y + height <= BOTTOM

        fun newPage() {
            pages += mutableListOf<DrawOp>()
            y = MARGIN
        }

        fun ensure(height: Float) { if (!room(height)) newPage() }
    }

    fun maxChars(width: Float, size: Float): Int = (width / (size * CHAR_WIDTH)).toInt().coerceAtLeast(1)

    /** [text] cut to [max] characters, the last one «…» when it was longer. */
    fun fit(text: String, max: Int): String = if (text.length <= max) text else text.take(max - 1) + "…"

    /** [text] in lines of at most [max] characters, broken between words; a longer word is cut. */
    fun wrap(text: String, max: Int): List<String> {
        val lines = mutableListOf<String>()
        var line = ""
        text.split(' ').forEach { word ->
            val candidate = if (line.isEmpty()) word else "$line $word"
            if (candidate.length <= max) line = candidate
            else {
                if (line.isNotEmpty()) lines += line
                line = fit(word, max)
            }
        }
        if (line.isNotEmpty() || lines.isEmpty()) lines += line
        return lines
    }

    private fun Cursor.paragraph(text: String, size: Float, bold: Boolean = false, color: Int = ReportInk.TEXT,
                                 indent: Float = 0f) {
        val lead = size * 1.35f
        wrap(text, maxChars(WIDTH - 2 * MARGIN - indent, size)).forEach { line ->
            ensure(lead)
            y += lead
            ops += DrawOp.Text(MARGIN + indent, y - size * 0.3f, line, size, bold, color)
        }
    }

    private fun Cursor.heading(text: String) {
        ensure(40f)
        y += 10f
        paragraph(text, 13f, bold = true)
        y += 3f
        ops += DrawOp.Line(MARGIN, y, WIDTH - MARGIN, y, 0.6f, ReportInk.RULE)
        y += 4f
    }

    private fun Cursor.figure(figure: ReportFigure) {
        val text = if (figure.value != null) "${figure.label}: ${figure.value} ${figure.unit}" +
            (if (figure.base.isEmpty()) "" else " · ${figure.base}") else "${figure.label}: ${figure.cause}"
        paragraph(text, 9.5f, color = if (figure.value == null) ReportInk.CAUSE else ReportInk.TEXT)
    }

    /** A table: [widths] in points; the header is repeated on every page the table continues on. */
    private fun Cursor.table(headers: List<String>, widths: List<Float>, rows: List<List<String>>, size: Float = 8.5f,
                             causes: List<Boolean> = emptyList()) {
        val lead = size * 1.5f
        fun header() {
            ensure(lead * 2)
            y += lead
            var x = MARGIN
            headers.forEachIndexed { i, h ->
                ops += DrawOp.Text(x, y - size * 0.3f, fit(h, maxChars(widths[i] - 4f, size)), size, true, ReportInk.MUTED)
                x += widths[i]
            }
            y += 2f
            ops += DrawOp.Line(MARGIN, y, MARGIN + widths.sum(), y, 0.5f, ReportInk.RULE)
        }
        header()
        rows.forEachIndexed { index, row ->
            if (!room(lead)) {
                newPage()
                header()
            }
            y += lead
            var x = MARGIN
            row.forEachIndexed { i, value ->
                ops += DrawOp.Text(x, y - size * 0.3f, fit(value, maxChars(widths[i] - 4f, size)), size, false,
                    if (causes.getOrElse(index) { false } && i == row.lastIndex) ReportInk.CAUSE else ReportInk.TEXT)
                x += widths[i]
            }
        }
    }

    fun pages(report: ClinicReport): List<ReportPage> {
        val c = Cursor()
        val zone = report.period.zone
        c.paragraph(ClinicReportText.TITLE, 18f, bold = true)
        c.paragraph(ClinicReportText.period(report), 10.5f)
        c.paragraph(ClinicReportText.generated(report), 9f, color = ReportInk.MUTED)
        c.paragraph(ClinicReportText.SOURCE, 9f, color = ReportInk.MUTED)

        c.heading(ClinicReportText.GLUCOSE)
        ClinicReportText.glucose(report).forEach { c.figure(it) }

        c.heading(ClinicReportText.AGP)
        agp(c, report)

        c.heading("Medias diarias")
        ClinicReportText.means(report).forEach { c.figure(it) }

        c.heading(ClinicReportText.INSULIN)
        val insulin = report.insulin
        insulin.rapidProblem?.let { c.paragraph("Insulina rápida: ${ClinicReportText.NO_DATA}: ${ClinicReportText.problem(it)}",
            9.5f, color = ReportInk.CAUSE) }
        insulin.basalProblem?.let { c.paragraph("Insulina basal: ${ClinicReportText.NO_DATA}: ${ClinicReportText.problem(it)}",
            9.5f, color = ReportInk.CAUSE) }
        fun units(value: java.math.BigDecimal?, unknown: String) = value?.let(ClinicReportText::decimal) ?: unknown
        c.table(listOf("Fecha", "Rápida (U)", "Dosis", "Basal (U)", "Total (U)", "Registro de dosis rápidas"),
            listOf(70f, 62f, 40f, 62f, 62f, 219f),
            insulin.days.map { day ->
                listOf(ClinicReportText.day(day.date), units(day.rapid?.total, ClinicReportText.NOT_STATED),
                    day.rapid?.entries?.toString() ?: ClinicReportText.NOT_STATED,
                    units(day.basal?.total, "sin anotar"), units(day.total, ClinicReportText.NOT_STATED),
                    if (insulin.rapidProblem != null) "sin datos" else ClinicReportText.coverage(day.rapidCoverage, zone))
            }, causes = insulin.days.map { it.rapidCoverage != DayCoverage.Complete })
        c.paragraph("El total es rápida + basal solo en los días con el registro de dosis completo y basal anotada. " +
            ClinicReportText.NOT_STATED_LEGEND, 8f, color = ReportInk.MUTED)

        c.heading(ClinicReportText.CARBS)
        val meals = report.meals
        if (meals.problem != null) {
            c.paragraph("${ClinicReportText.NO_DATA}: ${ClinicReportText.problem(meals.problem)}", 9.5f, color = ReportInk.CAUSE)
        } else {
            c.table(listOf("Fecha", "Hidratos (g)", "Comidas", "Registro de comidas"), listOf(70f, 80f, 60f, 305f),
                meals.days.map { day ->
                    listOf(ClinicReportText.day(day.date), day.carbs?.let { ClinicReportText.decimal(it.total) }
                        ?: ClinicReportText.NOT_STATED, day.carbs?.entries?.toString() ?: ClinicReportText.NOT_STATED,
                        ClinicReportText.coverage(day.coverage, zone))
                }, causes = meals.days.map { it.coverage != DayCoverage.Complete })

            c.heading(ClinicReportText.MEALS)
            if (meals.meals.isEmpty()) c.paragraph("Ninguna comida anotada en el periodo.", 9.5f)
            else c.table(listOf("Fecha y hora", "Nombre", "HC (g)", "Fibra (g)", "Grasa (g)", "Prot. (g)"),
                listOf(85f, 210f, 55f, 55f, 55f, 55f),
                meals.meals.map { meal ->
                    fun g(value: java.math.BigDecimal?) = value?.let(ClinicReportText::decimal) ?: ClinicReportText.NOT_STATED
                    listOf(ClinicReportText.moment(meal.takenAtEpochMs, zone), meal.name ?: ClinicReportText.UNNAMED,
                        g(meal.carbs), g(meal.fiber), g(meal.fat), g(meal.protein))
                })
            c.paragraph(ClinicReportText.NOT_STATED_LEGEND, 8f, color = ReportInk.MUTED)
        }

        val total = c.pages.size
        val footer = "${ClinicReportText.TITLE} · ${ClinicReportText.day(report.period.from)}–" +
            ClinicReportText.day(report.period.to)
        return c.pages.mapIndexed { index, ops ->
            ReportPage(index + 1, ops + DrawOp.Text(MARGIN, HEIGHT - MARGIN + 4f,
                "$footer · página ${index + 1} de $total", 7.5f, false, ReportInk.MUTED))
        }
    }

    /** The profile: the 5–95 and 25–75 bands and the median by hour, the declared range and the axes. */
    private fun agp(c: Cursor, report: ClinicReport) {
        val profile = when (val p = report.glucose.profile) {
            is AmbulatoryGlucoseProfile.Computed -> p
            else -> {
                c.paragraph("${ClinicReportText.AGP}: ${ClinicReportText.glucose(report).first().cause}", 9.5f,
                    color = ReportInk.CAUSE)
                return
            }
        }
        c.paragraph("Mediana (línea), percentiles 25–75 (banda oscura) y 5–95 (banda clara) de las lecturas de cada " +
            "hora del día, de todos los días del periodo (${ClinicReportText.readings(profile.readings)}). Una hora sin " +
            "lecturas queda en blanco. Percentiles por interpolación lineal entre rangos (tipo 7).", 8.5f,
            color = ReportInk.MUTED)
        c.ensure(AGP_HEIGHT + 30f)
        val left = MARGIN + 30f
        val right = WIDTH - MARGIN
        val top = c.y + 10f
        val bottom = top + AGP_HEIGHT
        val highest = profile.hours.filterIsInstance<HourProfile.Computed>().maxOf { it.of(95).roundedMgDl }
        val axisTop = maxOf(AGP_MIN_TOP.toLong(), (highest + AGP_STEP - 1) / AGP_STEP * AGP_STEP).toInt()
        fun x(hour: Float) = left + (right - left) * hour / 24f
        fun y(mgDl: Double) = (bottom - (bottom - top) * (mgDl / axisTop)).toFloat()
        for (value in 0..axisTop step AGP_STEP) {
            c.ops += DrawOp.Line(left, y(value.toDouble()), right, y(value.toDouble()), 0.3f, ReportInk.RULE)
            c.ops += DrawOp.Text(MARGIN, y(value.toDouble()) + 3f, value.toString(), 7f, false, ReportInk.MUTED)
        }
        for (hour in 0..24 step 3) {
            c.ops += DrawOp.Line(x(hour.toFloat()), bottom, x(hour.toFloat()), bottom + 3f, 0.5f, ReportInk.AXIS)
            c.ops += DrawOp.Text(x(hour.toFloat()) - 6f, bottom + 12f, "${(hour % 24).toString().padStart(2, '0')} h", 7f, false, ReportInk.MUTED)
        }
        // The declared range of «Estadísticas», when there is one; nothing is drawn without it.
        ((report.glucose.stats as? GlucoseStatistics.Computed)?.inRange as? GlucoseStatsShare.Share)?.let { range ->
            listOf(range.lowMgDl, range.highMgDl).forEach { limit ->
                c.ops += DrawOp.Line(left, y(limit.toDouble()), right, y(limit.toDouble()), 0.8f, ReportInk.RANGE)
            }
        }
        // Runs of consecutive hours with readings; a point sits at the middle of its hour.
        val runs = mutableListOf<MutableList<HourProfile.Computed>>()
        profile.hours.forEach { hour ->
            if (hour is HourProfile.Computed) {
                if (runs.isNotEmpty() && runs.last().last().hour == hour.hour - 1) runs.last() += hour else runs += mutableListOf(hour)
            }
        }
        runs.forEach { run ->
            // A lone hour is drawn half an hour wide so it is visible; a run joins the middles of its hours.
            val xs = if (run.size == 1) listOf(run[0].hour + 0.25f, run[0].hour + 0.75f) else run.map { it.hour + 0.5f }
            val hours = if (run.size == 1) listOf(run[0], run[0]) else run
            fun band(low: Int, high: Int, color: Int) {
                c.ops += DrawOp.Fill(xs.indices.map { x(xs[it]) to y(hours[it].of(high).mgDl) } +
                    xs.indices.reversed().map { x(xs[it]) to y(hours[it].of(low).mgDl) }, color)
            }
            band(5, 95, ReportInk.OUTER_BAND)
            band(25, 75, ReportInk.INNER_BAND)
            c.ops += DrawOp.Path(xs.indices.map { x(xs[it]) to y(hours[it].median.mgDl) }, 1.6f, ReportInk.MEDIAN)
        }
        c.ops += DrawOp.Line(left, bottom, right, bottom, 0.7f, ReportInk.AXIS)
        c.ops += DrawOp.Line(left, top, left, bottom, 0.7f, ReportInk.AXIS)
        c.ops += DrawOp.Text(left + 4f, top - 2f, "mg/dL", 7f, false, ReportInk.MUTED)
        c.y = bottom + 18f
    }
}
