package org.bolusai.next.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import org.bolusai.engine.forecast.ActivityLane
import org.bolusai.engine.forecast.LaneSeries
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealLogRead
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * What the drawn lane needs (ADR 0040): each curve as points in 0..1, [insulin] and [carbs] on their own scale because
 * units and grams are not comparable, null when that series is not drawn. Time runs from now to [timeTicks]' end.
 */
internal data class ActivityLanePlot(val insulin: List<ChartDot>?, val carbs: List<ChartDot>?, val timeTicks: List<ChartTick>)

/** The lane card: [plot] is null when there is nothing to draw; [lines] always say what is shown or why not. */
internal data class ActivityLaneData(val title: String, val plot: ActivityLanePlot?, val lines: List<String>)

/**
 * Pure text and geometry of the lane "Lo que queda por actuar" (ADR 0040, phase 1 of the forecast chart plan). It only
 * places the series the single engine computed: no glucose is derived from them and nothing is rounded except the
 * displayed figures. A blocked series is not drawn and says its real cause, never zero.
 */
internal object ActivityLaneBlock {
    const val TITLE = "Lo que queda por actuar"
    const val ASSUMPTION = "Con las mismas reglas que el IOB y el COB de Inicio, si no se anota nada más."
    private const val INSULIN = "Insulina activa"
    private const val CARBS = "Hidratos por absorber"

    /** Shortest time span drawn, so a curve about to end is not stretched across the card. Presentation constant. */
    const val MIN_SPAN_MS = 3_600_000L

    private val clock = DateTimeFormatter.ofPattern("HH:mm")

    fun view(lane: ActivityLane, doses: LedgerRead?, meals: MealLogRead?, zone: ZoneId): ActivityLaneData {
        val (plot, lines) = compose(lane, zone, { HomeSummaryText.cause(it, doses) }, { HomeSummaryText.cobCause(it, meals) })
        return ActivityLaneData(TITLE, plot, if (plot == null) lines else lines + ASSUMPTION)
    }

    /**
     * The drawing of [lane] and its two lines, insulin first and carbohydrates second, each blocked series with the
     * words [insulinCause] and [carbsCause] give its first cause. Shared with the lanes of ADR 0068.
     */
    fun compose(lane: ActivityLane, zone: ZoneId, insulinCause: (String) -> String, carbsCause: (String) -> String):
        Pair<ActivityLanePlot?, List<String>> {
        val now = lane.calculationAtEpochMs
        val insulin = lane.iob as? LaneSeries.Computed
        val carbs = lane.cob as? LaneSeries.Computed
        val lines = listOf(
            line(INSULIN, lane.iob, zone, "${TestCalculationText.units(insulin?.points?.first()?.value ?: 0.0)} U", "se acaba",
                insulinCause),
            line(CARBS, lane.cob, zone, "${grams(carbs?.points?.first()?.value ?: 0.0)} g", "se acaban", carbsCause),
        )
        val drawn = listOfNotNull(insulin, carbs).filter { it.points.size > 1 }
        if (drawn.isEmpty()) return null to lines
        val end = maxOf(drawn.maxOf { it.exhaustedAtEpochMs }, now + MIN_SPAN_MS)
        val span = (end - now).toFloat()
        fun curve(series: LaneSeries.Computed?): List<ChartDot>? {
            if (series == null || series.points.size < 2) return null
            val top = series.points.maxOf { it.value }
            return series.points.map { ChartDot((it.atEpochMs - now) / span, (it.value / top).toFloat()) }
        }
        val firstHour = Instant.ofEpochMilli(now).atZone(zone).truncatedTo(ChronoUnit.HOURS).plusHours(1)
        val ticks = generateSequence(firstHour) { it.plusHours(1) }
            .map { it.toInstant().toEpochMilli() }
            .takeWhile { it <= end }
            .map { ChartTick((it - now) / span, time(it, zone)) }
            .toList()
        return ActivityLanePlot(curve(insulin), curve(carbs), listOf(ChartTick(0f, "Ahora")) + ticks) to lines
    }

    private fun line(label: String, series: LaneSeries, zone: ZoneId, amount: String, ends: String,
                     cause: (String) -> String): String = when (series) {
        is LaneSeries.Blocked -> "$label: ${HomeSummaryText.NO_DATA} — ${cause(series.causes.first())}"
        is LaneSeries.Computed -> if (series.points.size == 1) "$label: nada"
        else "$label: $amount ahora, $ends hacia las ${time(series.exhaustedAtEpochMs, zone)}"
    }

    /** Whole grams, half to even, as the COB of Inicio. Display only. */
    private fun grams(value: Double) = BigDecimal(value).setScale(0, RoundingMode.HALF_EVEN).toPlainString()

    private fun time(epochMs: Long, zone: ZoneId): String = clock.format(Instant.ofEpochMilli(epochMs).atZone(zone))
}

/** Draws the lane as composed: hour marks and one line per drawn series, each in its own colour. */
internal class ActivityLaneCanvas(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val insulin = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * density }
    private val carbs = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * density }
    private val grid = Paint().apply { strokeWidth = density }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * resources.displayMetrics.scaledDensity }
    private val path = Path()
    private var plot: ActivityLanePlot? = null

    fun show(plot: ActivityLanePlot, insulinColor: Int, carbsColor: Int, gridColor: Int, labelColor: Int) {
        this.plot = plot
        insulin.color = insulinColor
        carbs.color = carbsColor
        grid.color = gridColor
        label.color = labelColor
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val plot = plot ?: return
        val gap = 6f * density
        val left = 8f * density
        val right = width - 8f * density
        val top = 4f * density
        val bottom = height - label.textSize - gap
        if (right <= left || bottom <= top) return
        fun x(position: Float) = left + position * (right - left)
        fun y(position: Float) = bottom - position * (bottom - top)
        canvas.drawLine(left, bottom, right, bottom, grid)
        // A label that would overlap the one before it («Ahora» and an hour just after now) keeps its line, not its text.
        var labelEnd = Float.NEGATIVE_INFINITY
        plot.timeTicks.forEach {
            canvas.drawLine(x(it.position), top, x(it.position), bottom + gap / 2f, grid)
            val width = label.measureText(it.label)
            val start = (x(it.position) - width / 2f).coerceIn(0f, this.width - width)
            if (start >= labelEnd + gap) {
                canvas.drawText(it.label, start, height - gap / 2f, label)
                labelEnd = start + width
            }
        }
        listOf(plot.carbs to carbs, plot.insulin to insulin).forEach { (dots, paint) ->
            if (dots == null) return@forEach
            path.reset()
            dots.forEachIndexed { index, dot ->
                if (index == 0) path.moveTo(x(dot.x), y(dot.y)) else path.lineTo(x(dot.x), y(dot.y))
            }
            canvas.drawPath(path, paint)
        }
    }
}
