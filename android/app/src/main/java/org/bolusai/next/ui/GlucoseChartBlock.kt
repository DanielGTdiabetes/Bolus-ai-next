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
)

/** A stretch of the value scale, in 0..1. */
internal data class ChartBand(val low: Float, val high: Float)

/** The chart card of Inicio. [plot] is null when there is nothing to draw; [lines] always say what is shown or why not. */
internal data class GlucoseChartData(val title: UiText, val plot: GlucoseChartPlot?, val lines: List<UiText>)

/**
 * Pure composition of the glucose chart of Inicio from [GlucoseChartPresentation]: one dot per real reading, at its
 * measurement time and its producer value in mg/dL. Nothing is joined, interpolated, predicted or converted, and no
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
        )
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
 * Draws the plot it was given as it is: scale lines with their labels and one dot per reading, in the colour of its
 * heading. It joins nothing.
 */
internal class GlucoseChartCanvas(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val nearDot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outDot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val doseMark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1.5f * density
        textSize = 11f * resources.displayMetrics.scaledDensity
    }
    private val mealMark = Paint(doseMark)
    private val exerciseMark = Paint(doseMark)
    private val grid = Paint().apply { strokeWidth = density }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * resources.displayMetrics.scaledDensity }
    private val bandFill = Paint()
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density }

    init {
        // ADR 0102: the chart speaks the app's typeface, with figures of one width.
        val inter = runCatching { resources.getFont(org.bolusai.next.R.font.inter) }.getOrNull()
        listOf(label, doseMark, mealMark, exerciseMark).forEach {
            if (inter != null) it.typeface = inter
            it.fontFeatureSettings = "tnum"
        }
    }
    private var plot: GlucoseChartPlot? = null
    /** ADR 0103: the dot the finger is on, or null; always a real reading, never a point between two. */
    private var touched: Int? = null
    private val cursor = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.5f * density }
    private val bubble = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13f * resources.displayMetrics.scaledDensity
        isFakeBoldText = true
    }
    private val bubbleBox = android.graphics.RectF()

    fun show(plot: GlucoseChartPlot, dotColor: Int, gridColor: Int, labelColor: Int, doseColor: Int = dotColor,
             mealColor: Int = dotColor, nearColor: Int = dotColor, outColor: Int = dotColor, exerciseColor: Int = dotColor) {
        this.plot = plot
        nearDot.color = nearColor
        outDot.color = outColor
        doseMark.color = doseColor
        mealMark.color = mealColor
        exerciseMark.color = exerciseColor
        dot.color = dotColor
        grid.color = gridColor
        label.color = labelColor
        bandFill.color = (dotColor and 0x00FFFFFF) or 0x1A000000
        cursor.color = labelColor
        bubble.color = context.getColor(org.bolusai.next.R.color.primary_text)
        bubbleText.color = context.getColor(org.bolusai.next.R.color.page_background)
        bubbleText.typeface = label.typeface
        bubbleText.fontFeatureSettings = "tnum"
        touched = null
        ring.color = context.getColor(org.bolusai.next.R.color.status_background)
        invalidate()
    }

    /**
     * ADR 0103: a touch, and a finger that moves along, marks the real reading nearest in time; it stays marked when the
     * finger lifts, until the next touch. The page does not scroll while the finger is on the chart.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        val plot = plot ?: return false
        if (plot.dots.isEmpty() || plot.readouts.size != plot.dots.size) return false
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val left = (plot.valueTicks.maxOfOrNull { label.measureText(it.label) } ?: 0f) + 6f * density
                val right = width - 8f * density
                if (right <= left) return false
                val position = ((event.x - left) / (right - left)).coerceIn(0f, 1f)
                val nearest = plot.dots.indices.minByOrNull { kotlin.math.abs(plot.dots[it].x - position) }
                if (nearest != touched) {
                    touched = nearest
                    nearest?.let { announceForAccessibility(plot.readouts[it]) }
                    invalidate()
                }
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val plot = plot ?: return
        val gap = 6f * density
        val left = (plot.valueTicks.maxOfOrNull { label.measureText(it.label) } ?: 0f) + gap
        val right = width - 8f * density
        // Two label rows above the plot when there are marks: doses on the first, meals on the second. ADR 0115: a third
        // one only while an exercise is marked.
        val exercised = plot.markers.any { it.kind == ChartMarker.Kind.EXERCISE }
        val top = label.textSize * (if (plot.markers.isEmpty()) 1f else if (exercised) 4f else 3f)
        val bottom = height - label.textSize - gap
        if (right <= left || bottom <= top) return
        fun x(position: Float) = left + position * (right - left)
        fun y(position: Float) = bottom - position * (bottom - top)
        plot.band?.let { canvas.drawRect(left, y(it.high), right, y(it.low), bandFill) }
        plot.valueTicks.forEach {
            canvas.drawLine(left, y(it.position), right, y(it.position), grid)
            canvas.drawText(it.label, left - gap - label.measureText(it.label), y(it.position) + label.textSize / 3f, label)
        }
        plot.timeTicks.forEach {
            canvas.drawLine(x(it.position), bottom, x(it.position), bottom + gap / 2f, grid)
            val width = label.measureText(it.label)
            canvas.drawText(it.label, (x(it.position) - width / 2f).coerceIn(left, right - width), height - gap / 2f, label)
        }
        plot.markers.forEach {
            val (paint, row) = when (it.kind) {
                ChartMarker.Kind.DOSE -> doseMark to 1f
                ChartMarker.Kind.MEAL -> mealMark to 2f
                ChartMarker.Kind.EXERCISE -> exerciseMark to 3f
            }
            canvas.drawLine(x(it.x), top - label.textSize * 0.6f, x(it.x), bottom, paint)
            // ADR 0102: a small knob where the mark meets the plot, so a dose or a meal reads at a glance.
            canvas.drawCircle(x(it.x), bottom, 3f * density, paint)
            val width = paint.measureText(it.label)
            canvas.drawText(it.label, (x(it.x) - width / 2f).coerceIn(left, right - width), label.textSize * row, paint)
        }
        plot.dots.forEach {
            val paint = when (it.heading) {
                GlucoseHeading.IN_RANGE -> dot
                GlucoseHeading.NEAR_LIMIT -> nearDot
                GlucoseHeading.OUT_OF_RANGE -> outDot
            }
            canvas.drawCircle(x(it.x), y(it.y), 2.5f * density, paint)
        }
        // ADR 0102: the latest reading stands out: larger, with a soft halo and a ring of the card's colour.
        plot.dots.maxByOrNull { it.x }?.let {
            val paint = when (it.heading) {
                GlucoseHeading.IN_RANGE -> dot
                GlucoseHeading.NEAR_LIMIT -> nearDot
                GlucoseHeading.OUT_OF_RANGE -> outDot
            }
            halo.color = (paint.color and 0x00FFFFFF) or 0x33000000
            canvas.drawCircle(x(it.x), y(it.y), 9f * density, halo)
            canvas.drawCircle(x(it.x), y(it.y), 5f * density, paint)
            canvas.drawCircle(x(it.x), y(it.y), 5f * density, ring)
        }
        // ADR 0103: the reading under the finger: a line down to the time axis, the dot ringed, and its value and time.
        val index = touched ?: return
        val dot = plot.dots.getOrNull(index) ?: return
        val readout = plot.readouts.getOrNull(index) ?: return
        val cx = x(dot.x)
        val cy = y(dot.y)
        canvas.drawLine(cx, top, cx, bottom, cursor)
        canvas.drawCircle(cx, cy, 6f * density, ring)
        val pad = 8f * density
        val textWidth = bubbleText.measureText(readout)
        val boxLeft = (cx - textWidth / 2f - pad).coerceIn(left, right - textWidth - 2f * pad)
        // At the top of the chart, or at its foot when the reading is high, so the label stays clear of the dot it reads.
        val boxHeight = bubbleText.textSize + 2f * pad
        val boxTop = if (cy < top + (bottom - top) / 3f) bottom - boxHeight else 0f
        bubbleBox.set(boxLeft, boxTop, boxLeft + textWidth + 2f * pad, boxTop + boxHeight)
        canvas.drawRoundRect(bubbleBox, 8f * density, 8f * density, bubble)
        canvas.drawText(readout, boxLeft + pad, bubbleBox.bottom - pad - bubbleText.descent() / 2f, bubbleText)
    }
}
