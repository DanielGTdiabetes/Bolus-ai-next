package org.bolusai.next.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.PresentGlucoseChart
import org.bolusai.exercise.ExerciseLogRead
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealLogRead
import org.bolusai.next.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * A real reading placed in the plot: [x] across the window and [y] up the value scale, both in 0..1. [heading] is where
 * the reading stands against the limits of the glucose alerts (ADR 0080), the colour it is drawn in; presentation only.
 */
internal data class ChartDot(val x: Float, val y: Float, val heading: GlucoseHeading = GlucoseHeading.IN_RANGE)

/** A labelled line of a scale at [position], in 0..1. */
internal data class ChartTick(val position: Float, val label: String)

/** A logged dose or meal at [x] across the window, with its short [label] (ADR 0040). */
internal data class ChartMarker(val x: Float, val kind: Kind, val label: String) {
    enum class Kind { DOSE, MEAL, EXERCISE }
}

/** What the drawn view needs. It carries no domain type and no instruction to join or fill anything. */
internal data class GlucoseChartPlot(
    val dots: List<ChartDot>,
    val valueTicks: List<ChartTick>,
    val timeTicks: List<ChartTick>,
    val markers: List<ChartMarker> = emptyList(),
    /**
     * ADR 0102: the stretch between the limits the dots are coloured with (ADR 0080), from [ChartBand.low] to
     * [ChartBand.high] up the scale, cut to it; null when it falls wholly outside. Not a target range.
     */
    val band: ChartBand? = null,
    /** ADR 0103: what a touch on each dot of [dots] reads, in the same order: its value and its measurement time. */
    val readouts: List<String> = emptyList(),
    /**
     * ADR 0126: the stretches of [dots] that follow each other without a gap, as first and last index. A line joins the
     * readings of one stretch; between two stretches nothing is drawn, because nothing was read there.
     */
    val runs: List<IntRange> = emptyList(),
    /** ADR 0126: the glucose and the time the 0..1 of this plot stand for, to share one drawing with another plot. */
    val frame: PlotFrame? = null,
)

/** What the 0..1 of a plot stands for: from [lowMgDl] to [highMgDl] and from [fromEpochMs] to [toEpochMs]. */
internal data class PlotFrame(val lowMgDl: Int, val highMgDl: Int, val fromEpochMs: Long, val toEpochMs: Long)

/** A stretch of the value scale, in 0..1. */
internal data class ChartBand(val low: Float, val high: Float)

/** The chart card of Inicio. [plot] is null when there is nothing to draw; [lines] always say what is shown or why not. */
internal data class GlucoseChartData(val title: UiText, val plot: GlucoseChartPlot?, val lines: List<UiText>)

/**
 * Pure composition of the glucose chart of Inicio from [GlucoseChartPresentation]: one dot per real reading, at its
 * measurement time and its producer value in mg/dL. Nothing is interpolated, predicted or converted: the line of
 * ADR 0126 only joins readings that follow each other without a gap. No
 * target range is drawn: Next has no approved one to show; the faint band is the stretch between the alert limits the
 * dots are already coloured with (ADR 0080, ADR 0102). A reading out of range is drawn in red and one near the
 * limits in orange, with the limits the glucose alerts already use, as «Glucosa futura» and the current value (ADR
 * 0080). The scales are technical presentation choices.
 */
internal object GlucoseChartBlock {
    /** Spacing of the value scale and its minimum span, mg/dL. Technical presentation constants. */
    const val VALUE_STEP = 50
    const val MIN_VALUE_SPAN = 100

    /** Gaps named one by one before the rest are only counted. Technical presentation constant. */
    const val NAMED_GAPS = 3

    /** At most this many hour labels across the window; technical presentation constant (ADR 0046). */
    const val MAX_TIME_TICKS = 8

    private val clock = DateTimeFormatter.ofPattern("HH:mm")

    /**
     * [doses] and [meals] add a mark at the time of each logged dose and meal inside the window (ADR 0040); voided
     * doses are not marked. Without them the chart has only its readings. [exercise] does the same at the start of each
     * session (ADR 0115).
     */
    fun view(presentation: GlucoseChartPresentation?, zone: ZoneId, doses: LedgerRead? = null,
             meals: MealLogRead? = null, windowMs: Long = PresentGlucoseChart.WINDOW_MS,
             exercise: ExerciseLogRead? = null): GlucoseChartData {
        val hours = (windowMs / 3_600_000L).toInt()
        val title = UiText(R.string.glucose_chart_title, listOf(hours))
        return when (presentation) {
            null -> GlucoseChartData(title, null, listOf(UiText(R.string.dexcom_reading_reading)))
            is GlucoseChartPresentation.Unavailable -> GlucoseChartData(title, null, buildList {
                add(UiText(R.string.glucose_chart_unavailable))
                add(UiText(R.string.dexcom_reading_code, listOf(presentation.cause.code)))
                presentation.detail?.let { add(UiText(R.string.dexcom_reading_code, listOf(it))) }
            })
            is GlucoseChartPresentation.Series -> {
                val excluded = if (presentation.excludedReadings > 0) {
                    listOf(UiText(R.string.glucose_chart_excluded, listOf(presentation.excludedReadings)))
                } else emptyList()
                if (presentation.points.isEmpty()) {
                    GlucoseChartData(title, null, listOf(UiText(R.string.glucose_chart_empty, listOf(hours))) + excluded)
                } else {
                    GlucoseChartData(title, plot(presentation, zone, doses, meals, exercise), buildList {
                        add(UiText(R.string.glucose_chart_range, listOf(time(presentation.fromEpochMs, zone),
                            time(presentation.toEpochMs, zone), presentation.points.size)))
                        gaps(presentation, zone)?.let(::add)
                        addAll(excluded)
                    })
                }
            }
        }
    }

    private fun plot(series: GlucoseChartPresentation.Series, zone: ZoneId, doses: LedgerRead?, meals: MealLogRead?,
                     exercise: ExerciseLogRead?): GlucoseChartPlot {
        val low = series.points.minOf { it.valueMgDl } / VALUE_STEP * VALUE_STEP
        val high = maxOf((series.points.maxOf { it.valueMgDl } + VALUE_STEP - 1) / VALUE_STEP * VALUE_STEP,
            low + MIN_VALUE_SPAN)
        val span = (series.toEpochMs - series.fromEpochMs).toFloat()
        fun across(epochMs: Long) = (epochMs - series.fromEpochMs) / span
        val firstHour = Instant.ofEpochMilli(series.fromEpochMs).atZone(zone).truncatedTo(ChronoUnit.HOURS)
        // One label per hour over 3 h; every few hours over 24 h (ADR 0046), on whole local hours.
        val step = maxOf(1L, (series.toEpochMs - series.fromEpochMs) / 3_600_000L / MAX_TIME_TICKS)
        return GlucoseChartPlot(
            dots = series.points.map {
                ChartDot(across(it.measuredAtEpochMs), (it.valueMgDl - low).toFloat() / (high - low),
                    GlucoseHeading.of(it.valueMgDl.toDouble()))
            },
            valueTicks = (low..high step VALUE_STEP).map { ChartTick((it - low).toFloat() / (high - low), it.toString()) },
            timeTicks = generateSequence(firstHour) { it.plusHours(1) }
                .filter { it.hour % step == 0L }
                .map { it.toInstant().toEpochMilli() }
                .dropWhile { it < series.fromEpochMs }
                .takeWhile { it <= series.toEpochMs }
                .map { ChartTick(across(it), time(it, zone)) }
                .toList(),
            markers = markers(series, doses, meals, exercise, ::across),
            band = band(low, high),
            readouts = series.points.map { "${it.valueMgDl} mg/dL · ${time(it.measuredAtEpochMs, zone)}" },
            runs = runs(series),
            frame = PlotFrame(low, high, series.fromEpochMs, series.toEpochMs),
        )
    }

    /** ADR 0126: the stretches of readings with none of the series' own gaps inside. */
    private fun runs(series: GlucoseChartPresentation.Series): List<IntRange> = buildList {
        var first = 0
        series.points.zipWithNext().forEachIndexed { index, (a, b) ->
            if (series.gaps.any { it.fromEpochMs < b.measuredAtEpochMs && it.toEpochMs > a.measuredAtEpochMs }) {
                add(first..index)
                first = index + 1
            }
        }
        if (series.points.isNotEmpty()) add(first..series.points.lastIndex)
    }

    /** ADR 0102: the alert limits of [GlucoseHeading] placed on the scale from [low] to [high], cut to it. */
    private fun band(low: Int, high: Int): ChartBand? {
        val rules = org.bolusai.engine.alerts.CandidateGlucoseAlertRules
        fun at(mgDl: Int) = ((mgDl - low).toFloat() / (high - low)).coerceIn(0f, 1f)
        val bottom = at(rules.PREDICTED_LOW_BELOW_MGDL)
        val top = at(rules.HIGH_AT_OR_ABOVE_MGDL)
        return if (top > bottom) ChartBand(bottom, top) else null
    }

    private fun markers(series: GlucoseChartPresentation.Series, doses: LedgerRead?, meals: MealLogRead?,
                        exercise: ExerciseLogRead?, across: (Long) -> Float): List<ChartMarker> {
        fun inside(epochMs: Long) = epochMs in series.fromEpochMs..series.toEpochMs
        val dose = (doses as? LedgerRead.Available)?.state?.doses.orEmpty().filter { inside(it.takenAtEpochMs) }
            .map { it.takenAtEpochMs to ChartMarker(across(it.takenAtEpochMs), ChartMarker.Kind.DOSE, "${DoseHistoryText.units(it.unitsText)} U") }
        val meal = (meals as? MealLogRead.Available)?.state?.meals.orEmpty().filter { inside(it.takenAtEpochMs) }
            .map { it.takenAtEpochMs to ChartMarker(across(it.takenAtEpochMs), ChartMarker.Kind.MEAL, "${it.carbsText.replace('.', ',')} g") }
        val session = (exercise as? ExerciseLogRead.Available)?.state?.sessions.orEmpty().filter { inside(it.startedAtEpochMs) }
            .map { it.startedAtEpochMs to ChartMarker(across(it.startedAtEpochMs), ChartMarker.Kind.EXERCISE,
                it.durationMinutes?.let { minutes -> "$minutes min" } ?: "en marcha") }
        return (dose + meal + session).sortedBy { it.first }.map { it.second }
    }

    private fun gaps(series: GlucoseChartPresentation.Series, zone: ZoneId): UiText? {
        if (series.gaps.isEmpty()) return null
        val named = series.gaps.take(NAMED_GAPS).joinToString(", ") {
            "${time(it.fromEpochMs, zone)}–${time(it.toEpochMs, zone)}"
        }
        val more = series.gaps.size - NAMED_GAPS
        return if (more > 0) UiText(R.string.glucose_chart_gaps_more, listOf(named, more))
        else UiText(R.string.glucose_chart_gaps, listOf(named))
    }

    private fun time(epochMs: Long, zone: ZoneId): String = clock.format(Instant.ofEpochMilli(epochMs).atZone(zone))
}

/**
 * ADR 0126: one drawing for the readings of [GlucoseChartPlot] and, when there is one, the band of «Glucosa futura»
 * after them, on the same scale of glucose and time. It only moves points already composed to the shared scale: no
 * figure is computed, joined or estimated here.
 */
internal data class GlucoseCurve(
    val dots: List<ChartDot>,
    val runs: List<IntRange>,
    val markers: List<ChartMarker>,
    /** The alert limits the colours follow (ADR 0080), with their figure. */
    val limits: List<ChartTick>,
    /** More marks of the scale above the limits, only when the readings reach that high. */
    val upper: List<ChartTick>,
    val timeTicks: List<ChartTick>,
    /** Where the readings end and the band starts; null without a band. */
    val now: Float?,
    val area: List<ChartDot>,
    val median: List<List<ChartDot>>,
    val cutHigh: Float?,
    val cutLow: Float?,
    /** The highest and the lowest reading, when there is room to name them. */
    val peak: Int?,
    val trough: Int?,
) {
    companion object {
        const val NOW = "Ahora"
        /** The scale always holds both limits with some air; presentation only. */
        const val LEAST_LOW = 50
        const val LEAST_HIGH = 200
        const val UPPER_STEP = 100
        private const val LABEL_ROOM = 0.12f

        fun of(chart: GlucoseChartPlot, band: ForecastBandPlot? = null): GlucoseCurve? {
            val frame = chart.frame ?: return null
            val future = band?.frame
            val low = minOf(frame.lowMgDl, future?.lowMgDl ?: LEAST_LOW, LEAST_LOW)
            val high = maxOf(frame.highMgDl, future?.highMgDl ?: LEAST_HIGH, LEAST_HIGH)
            val from = frame.fromEpochMs
            val span = (maxOf(frame.toEpochMs, future?.toEpochMs ?: 0L) - from).toFloat()
            fun y(own: PlotFrame, position: Float) =
                (own.lowMgDl + position * (own.highMgDl - own.lowMgDl) - low) / (high - low)
            fun x(own: PlotFrame, position: Float) =
                (own.fromEpochMs - from + position.toDouble() * (own.toEpochMs - own.fromEpochMs)).toFloat() / span
            fun level(mgDl: Int) = (mgDl - low).toFloat() / (high - low)
            val dots = chart.dots.map { ChartDot(x(frame, it.x), y(frame, it.y), it.heading) }
            val now = future?.let { x(frame, 1f) }
            val rules = org.bolusai.engine.alerts.CandidateGlucoseAlertRules
            val top = rules.HIGH_AT_OR_ABOVE_MGDL
            val last = dots.lastIndex
            val peak = dots.indices.maxByOrNull { dots[it].y }?.takeIf { dots[last].x - dots[it].x > LABEL_ROOM }
            val trough = dots.indices.minByOrNull { dots[it].y }?.takeIf {
                dots[last].x - dots[it].x > LABEL_ROOM && peak != null && dots[peak].y - dots[it].y > LABEL_ROOM }
            return GlucoseCurve(
                dots = dots,
                runs = chart.runs,
                markers = chart.markers.map { it.copy(x = x(frame, it.x)) },
                limits = listOf(rules.PREDICTED_LOW_BELOW_MGDL, top).map { ChartTick(level(it), it.toString()) },
                upper = generateSequence((top / UPPER_STEP + 1) * UPPER_STEP) { it + UPPER_STEP }
                    .takeWhile { it < high }.filter { it - top >= UPPER_STEP / 2 }.map { ChartTick(level(it), it.toString()) }.toList(),
                timeTicks = chart.timeTicks.map { it.copy(position = x(frame, it.position)) } +
                    listOfNotNull(now?.let { ChartTick(it, NOW) }) +
                    band?.timeTicks.orEmpty().filter { it.position > 0f && it.label.isNotEmpty() && future != null }
                        .map { it.copy(position = x(future!!, it.position)) },
                now = now,
                area = if (future == null) emptyList() else band.area.map { ChartDot(x(future, it.x), y(future, it.y)) },
                median = if (future == null) emptyList() else
                    band.median.map { piece -> piece.map { ChartDot(x(future, it.x), y(future, it.y)) } },
                cutHigh = if (future == null) null else band.cutHigh?.let { y(future, it) },
                cutLow = if (future == null) null else band.cutLow?.let { y(future, it) },
                peak = peak,
                trough = trough,
            )
        }
    }
}

/**
 * Draws a [GlucoseCurve]: the readings of each stretch joined in the colour of their heading (ADR 0080), the limits as
 * dashed lines with their figure, a mark per dose, meal and exercise, and the band after now when there is one.
 */
internal class GlucoseChartCanvas(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val scaled = density * resources.configuration.fontScale.coerceAtMost(1.4f)
    private fun ink(id: Int) = context.getColor(id)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val under = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val between = Paint().apply { color = (ink(R.color.accent) and 0x00FFFFFF) or 0x14000000 }
    private val dashed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = ink(R.color.button_border)
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(4f * density, 4f * density), 0f)
    }
    private val nowLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.5f * density; color = ink(R.color.secondary_text) }
    private val area = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = (ink(R.color.accent) and 0x00FFFFFF) or 0x47000000 }
    private val median = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        strokeCap = Paint.Cap.ROUND
        color = ink(R.color.accent)
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(2f * density, 7f * density), 0f)
    }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2f * density; color = ink(R.color.accent) }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * scaled
        color = ink(R.color.secondary_text)
        typeface = runCatching { resources.getFont(R.font.inter) }.getOrNull() ?: typeface
        fontFeatureSettings = "tnum"
    }
    private val strong = Paint(label).apply { color = ink(R.color.primary_text); isFakeBoldText = true }
    private val stem = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.5f * density }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = ink(R.color.page_background)
    }
    private val bubble = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink(R.color.primary_text) }
    private val bubbleText = Paint(strong).apply { textSize = 13f * scaled; color = ink(R.color.page_background) }
    private val bubbleBox = android.graphics.RectF()
    private val path = android.graphics.Path()
    private val marks = mapOf(
        ChartMarker.Kind.DOSE to (R.color.accent to R.drawable.ic_syringe),
        ChartMarker.Kind.MEAL to (R.color.carbs_fill to R.drawable.ic_meal),
        ChartMarker.Kind.EXERCISE to (R.color.tone_violet to R.drawable.ic_exercise),
    )

    private var curve: GlucoseCurve? = null
    private var readouts: List<String> = emptyList()
    /** ADR 0103: the reading the finger is on, or null; always a real reading, never a point between two. */
    private var touched: Int? = null

    /** Whether the band of «Glucosa futura» is part of this drawing. */
    val showsFuture: Boolean get() = curve?.now != null

    fun show(plot: GlucoseChartPlot, band: ForecastBandPlot? = null) {
        curve = GlucoseCurve.of(plot, band)
        readouts = plot.readouts
        touched = null
        invalidate()
    }

    /**
     * ADR 0103: a touch, and a finger that moves along, marks the real reading nearest in time; it stays marked when the
     * finger lifts, until the next touch. The page does not scroll while the finger is on the chart.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        val curve = curve ?: return false
        if (curve.dots.isEmpty() || readouts.size != curve.dots.size || width == 0) return false
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val position = (event.x / width).coerceIn(0f, 1f)
                val nearest = curve.dots.indices.minByOrNull { kotlin.math.abs(curve.dots[it].x - position) }
                if (nearest != touched) {
                    touched = nearest
                    nearest?.let { announceForAccessibility(readouts[it]) }
                    invalidate()
                }
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    private fun color(heading: GlucoseHeading) = ink(when (heading) {
        GlucoseHeading.IN_RANGE -> R.color.glucose_in
        GlucoseHeading.NEAR_LIMIT -> R.color.glucose_near
        GlucoseHeading.OUT_OF_RANGE -> R.color.glucose_out
    })

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val curve = curve ?: return
        val wide = width.toFloat()
        val radius = 11f * density
        val marked = curve.markers.isNotEmpty()
        val timeRow = label.textSize * 1.9f
        val markRow = if (marked) radius * 2f + label.textSize * 1.5f else 0f
        val top = label.textSize * 1.8f
        val bottom = height - timeRow - markRow
        if (wide <= 0f || bottom <= top) return
        fun x(position: Float) = position * wide
        fun y(position: Float) = bottom - position * (bottom - top)
        val limits = curve.limits
        canvas.drawRect(0f, y(limits.last().position), wide, y(limits.first().position), between)
        (limits + curve.upper).forEach { tick ->
            path.reset()
            path.moveTo(0f, y(tick.position))
            path.lineTo(wide, y(tick.position))
            canvas.drawPath(path, dashed)
        }
        // The band of what usually happens, after now (ADR 0057).
        if (curve.area.isNotEmpty()) {
            trace(curve.area, ::x, ::y)
            path.close()
            canvas.drawPath(path, area)
            curve.median.forEach { piece -> trace(piece, ::x, ::y); canvas.drawPath(path, median) }
            listOfNotNull(curve.cutHigh?.let { it to label.textSize * 1.2f }, curve.cutLow?.let { it to -5f * density })
                .forEach { (position, offset) ->
                    val from = x(curve.now ?: 0f)
                    canvas.drawLine(from, y(position), wide, y(position), edge)
                    canvas.drawText(ForecastBandBlock.CUT_LABEL,
                        wide - label.measureText(ForecastBandBlock.CUT_LABEL) - 6f * density, y(position) + offset, label)
                }
        }
        curve.now?.let { canvas.drawLine(x(it), top, x(it), bottom, nowLine) }
        readings(canvas, curve, ::x, ::y, bottom)
        (limits + curve.upper).forEach { tick ->
            val size = label.measureText(tick.label)
            val base = y(tick.position) - 5f * density
            // The figure of a limit moves to the left end when the curve passes over its place at the right one.
            fun taken(from: Float, to: Float) = curve.dots.any {
                x(it.x) in from..to && y(it.y) in base - label.textSize - 6f * density..base + 6f * density
            }
            val right = wide - size - 6f * density
            val left = 6f * density
            val moved = taken(right - 10f * density, wide) && !taken(0f, left + size + 10f * density)
            canvas.drawText(tick.label, if (moved) left else right, base, label)
        }
        markers(canvas, curve, ::x, ::y, bottom, radius)
        times(canvas, curve, ::x)
        named(canvas, curve, ::x, ::y)
        latest(canvas, curve, ::x, ::y)
        readout(canvas, curve, ::x, ::y, top, bottom)
    }

    private fun trace(points: List<ChartDot>, x: (Float) -> Float, y: (Float) -> Float) {
        path.reset()
        points.forEachIndexed { index, point ->
            if (index == 0) path.moveTo(x(point.x), y(point.y)) else path.lineTo(x(point.x), y(point.y))
        }
    }

    private fun readings(canvas: Canvas, curve: GlucoseCurve, x: (Float) -> Float, y: (Float) -> Float, bottom: Float) {
        curve.runs.forEach { run ->
            val points = curve.dots.subList(run.first, run.last + 1)
            if (points.size == 1) {
                dot.color = color(points[0].heading)
                canvas.drawCircle(x(points[0].x), y(points[0].y), 3f * density, dot)
                return@forEach
            }
            val from = x(points.first().x)
            val to = x(points.last().x)
            if (to <= from) return@forEach
            val stops = FloatArray(points.size) { ((x(points[it].x) - from) / (to - from)).coerceIn(0f, 1f) }
            val inks = IntArray(points.size) { color(points[it].heading) }
            trace(points, x, y)
            path.lineTo(to, bottom)
            path.lineTo(from, bottom)
            path.close()
            under.shader = android.graphics.ComposeShader(
                android.graphics.LinearGradient(from, 0f, to, 0f, inks, stops, android.graphics.Shader.TileMode.CLAMP),
                android.graphics.LinearGradient(0f, y(points.maxOf { it.y }), 0f, bottom, 0x59000000, 0x05000000,
                    android.graphics.Shader.TileMode.CLAMP), android.graphics.PorterDuff.Mode.DST_IN)
            canvas.drawPath(path, under)
            trace(points, x, y)
            line.strokeWidth = (if (curve.dots.size > DENSE) 2.5f else 4f) * density
            line.shader = android.graphics.LinearGradient(from, 0f, to, 0f, inks, stops, android.graphics.Shader.TileMode.CLAMP)
            canvas.drawPath(path, line)
        }
    }

    /** Each dose, meal and exercise under the curve, at its time: its symbol and its amount. Neighbours sit side by side. */
    private fun markers(canvas: Canvas, curve: GlucoseCurve, x: (Float) -> Float, y: (Float) -> Float, bottom: Float, radius: Float) {
        val cy = bottom + radius
        val places = MarkerPlaces.of(curve.markers.map { x(it.x) },
            curve.markers.map { maxOf(radius, label.measureText(it.label) / 2f) }, 5f * density, width.toFloat())
        curve.markers.forEachIndexed { index, marker ->
            val (fill, icon) = marks.getValue(marker.kind)
            val at = x(marker.x)
            val cx = places[index]
            stem.color = ink(fill)
            val near = curve.dots.minByOrNull { kotlin.math.abs(it.x - marker.x) }
            val from = near?.takeIf { kotlin.math.abs(it.x - marker.x) < 0.04f }?.let { y(it.y) } ?: (bottom - radius)
            canvas.drawLine(at, from, cx, cy, stem)
            dot.color = ink(fill)
            canvas.drawCircle(cx, cy, radius, dot)
            // The symbol in one ink over the colour of its kind; a two-ink icon would be lost at this size.
            DuoIcon.drawable(context, icon, DuoTone.BLUE).apply {
                setTint(ink(R.color.on_accent))
                val side = radius * 0.66f
                setBounds((cx - side).toInt(), (cy - side).toInt(), (cx + side).toInt(), (cy + side).toInt())
                draw(canvas)
            }
            canvas.drawText(marker.label, cx - label.measureText(marker.label) / 2f, cy + radius + label.textSize * 1.1f, label)
        }
    }

    private fun times(canvas: Canvas, curve: GlucoseCurve, x: (Float) -> Float) {
        val base = height - label.textSize * 0.5f
        val gap = 8f * density
        fun place(tick: ChartTick, paint: Paint): ClosedFloatingPointRange<Float> {
            val size = paint.measureText(tick.label)
            val start = (x(tick.position) - size / 2f).coerceIn(4f * density, maxOf(4f * density, width - size - 4f * density))
            return start..start + size
        }
        // «Ahora» first; an hour that would run into another label keeps out.
        val placed = ArrayList<ClosedFloatingPointRange<Float>>()
        curve.timeTicks.sortedByDescending { it.label == GlucoseCurve.NOW }.forEach { tick ->
            val paint = if (tick.label == GlucoseCurve.NOW) strong else label
            val room = place(tick, paint)
            if (placed.none { it.start < room.endInclusive + gap && room.start < it.endInclusive + gap }) {
                canvas.drawText(tick.label, room.start, base, paint)
                placed.add(room)
            }
        }
    }

    /** The highest and the lowest reading by their value, in the colour of their heading. */
    private fun named(canvas: Canvas, curve: GlucoseCurve, x: (Float) -> Float, y: (Float) -> Float) {
        listOfNotNull(curve.peak?.let { it to true }, curve.trough?.let { it to false }).forEach { (index, above) ->
            val point = curve.dots[index]
            val text = readouts.getOrNull(index)?.substringBefore(' ') ?: return@forEach
            strong.color = color(point.heading)
            val size = strong.measureText(text)
            canvas.drawText(text, (x(point.x) - size / 2f).coerceIn(4f * density, width - size - 40f * density),
                if (above) y(point.y) - 9f * density else y(point.y) + strong.textSize + 7f * density, strong)
            strong.color = ink(R.color.primary_text)
        }
    }

    /** ADR 0102: the latest reading stands out: larger, with a soft halo and a ring of the page's colour. */
    private fun latest(canvas: Canvas, curve: GlucoseCurve, x: (Float) -> Float, y: (Float) -> Float) {
        val last = curve.dots.maxByOrNull { it.x } ?: return
        dot.color = color(last.heading)
        halo.color = (dot.color and 0x00FFFFFF) or 0x47000000
        val cx = x(last.x).coerceAtMost(width - 8f * density)
        canvas.drawCircle(cx, y(last.y), 13f * density, halo)
        canvas.drawCircle(cx, y(last.y), 8f * density, dot)
        canvas.drawCircle(cx, y(last.y), 8f * density, ring)
    }

    /** ADR 0103: the reading under the finger: a line down, the reading ringed, and its value and time. */
    private fun readout(canvas: Canvas, curve: GlucoseCurve, x: (Float) -> Float, y: (Float) -> Float, top: Float, bottom: Float) {
        val index = touched ?: return
        val point = curve.dots.getOrNull(index) ?: return
        val text = readouts.getOrNull(index) ?: return
        val cx = x(point.x)
        val cy = y(point.y)
        canvas.drawLine(cx, top, cx, bottom, nowLine)
        dot.color = color(point.heading)
        canvas.drawCircle(cx, cy, 7f * density, dot)
        canvas.drawCircle(cx, cy, 7f * density, ring)
        val pad = 8f * density
        val size = bubbleText.measureText(text)
        val left = (cx - size / 2f - pad).coerceIn(0f, maxOf(0f, width - size - 2f * pad))
        // At the top, or at the foot when the reading is high, so the label stays clear of the reading it names.
        val tall = bubbleText.textSize + 2f * pad
        val boxTop = if (cy < top + (bottom - top) / 3f) bottom - tall else 0f
        bubbleBox.set(left, boxTop, left + size + 2f * pad, boxTop + tall)
        canvas.drawRoundRect(bubbleBox, 10f * density, 10f * density, bubble)
        canvas.drawText(text, left + pad, bubbleBox.bottom - pad - bubbleText.descent() / 2f, bubbleText)
    }

    private companion object {
        /** From this many readings on, the line gets thinner. */
        const val DENSE = 80
    }
}

/** Where the symbols under a curve go so that none covers another: each at its time or beside its neighbour. */
internal object MarkerPlaces {
    /** [at] in order of time with half the width of each; the ones that do not fit at the right edge move left. */
    fun of(at: List<Float>, halves: List<Float>, gap: Float, width: Float): List<Float> {
        val places = at.toFloatArray()
        var taken = Float.NEGATIVE_INFINITY
        places.indices.forEach { index ->
            places[index] = maxOf(places[index], halves[index], taken + gap + halves[index])
            taken = places[index] + halves[index]
        }
        var room = width
        places.indices.reversed().forEach { index ->
            places[index] = minOf(places[index], room - halves[index])
            room = places[index] - halves[index] - gap
        }
        return places.toList()
    }
}
