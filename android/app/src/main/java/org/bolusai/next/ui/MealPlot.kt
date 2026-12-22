package org.bolusai.next.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import org.bolusai.dexcomg7.PresentGlucoseChart
import org.bolusai.engine.forecast.RateTrace
import org.bolusai.next.R
import org.bolusai.next.application.MealWindow
import org.bolusai.next.application.mealBands
import kotlin.math.roundToInt

internal const val BLUE = 0xff2563eb.toInt()
internal const val GREEN = 0xff07835c.toInt()
internal const val ORANGE = 0xffcb6108.toInt()
internal const val PURPLE = 0xff9446ca.toInt()

/** One shared time axis, separate glucose and relative rate scales. */
internal class MealPlot(context: Context, private val windows: List<MealWindow>,
                        private val rates: List<RateTrace>, private val markers: List<Pair<Float, Int>>,
                        private val learned: Map<Int, Double> = emptyMap(),
                        private val inspect: (Int) -> Unit) : View(context) {
    constructor(context: Context) : this(context, emptyList(), emptyList(), emptyList(), emptyMap(), {})

    private val d = resources.displayMetrics.density
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * d }
    private val span = windows.firstOrNull()?.minutes ?: 240
    private val bands = if (rates.isEmpty() && windows.size > 1) mealBands(windows) else emptyList()
    private val values = windows.flatMap { it.points }.map { it.valueMgDl } + learned.values.map { it.roundToInt() }
    private val bottom = ((values.minOrNull() ?: 0) / 20) * 20
    private val top = ((values.maxOrNull() ?: 0) / 20 + 1) * 20
    private val left = 32 * d
    private val right get() = width - 12 * d
    private var cursor: Int? = null
    private fun x(minute: Number) = left + (minute.toFloat() + 30) / (span + 30) * (right - left)
    private fun y(value: Number) = 24 * d + (top - value.toFloat()) / (top - bottom) * 136 * d

    init {
        isClickable = true
        contentDescription = "Glucosa desde media hora antes de comer. Toca para consultar un instante."
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val ink = context.getColor(R.color.secondary_text)
        fun line(a: Float, b: Float, c: Float, e: Float, color: Int, weight: Float = 1f) {
            pen.color = color
            pen.strokeWidth = d * weight
            canvas.drawLine(a, b, c, e, pen)
        }
        fun label(text: String, a: Float, b: Float) {
            pen.color = ink
            canvas.drawText(text, a, b, pen)
        }
        val floor = if (rates.isEmpty()) 160 * d else 270 * d
        if (values.isNotEmpty()) for (v in listOf(top, (top + bottom) / 2, bottom)) {
            line(left, y(v), right, y(v), 0x30658090)
            label(v.toString(), 2 * d, y(v) + 4 * d)
        }
        label("mg/dL", 0f, 12 * d)
        for (m in 0..span step 60) {
            line(x(m), 19 * d, x(m), floor, if (m == 0) ink else 0x30658090)
            label(if (m == 0) "0" else "${m / 60}h", x(m) - 6 * d, floor + 16 * d)
        }
        label("−30", left - 12 * d, floor + 16 * d)
        bands.forEach { b ->
            if (b.count > 1) line(x(b.minute), y(b.low), x(b.minute), y(b.high), 0x453b82f6,
                (x(5) - x(0)) / d)
        }
        windows.forEachIndexed { index, w ->
            val color = when {
                index == 0 -> BLUE
                windows.size == 2 -> PURPLE
                else -> 0x505675a0
            }
            w.points.zipWithNext().forEach { (a, b) ->
                if (b.measuredAtEpochMs - a.measuredAtEpochMs <= PresentGlucoseChart.GAP_THRESHOLD_MS)
                    line(x(w.minute(a)), y(a.valueMgDl), x(w.minute(b)), y(b.valueMgDl), color, if (index == 0) 2f else 1f)
            }
            pen.color = color
            w.points.forEach { canvas.drawCircle(x(w.minute(it)), y(it.valueMgDl), 1.6f * d, pen) }
        }
        bands.zipWithNext().forEach { (a, b) ->
            if (b.minute - a.minute == 5 && minOf(a.count, b.count) > 1)
                line(x(a.minute), y(a.median), x(b.minute), y(b.median), GREEN, 2.4f)
        }
        for ((minute, value) in learned) {
            val previous = learned[minute - 5] ?: continue
            line(x(minute - 5), y(previous), x(minute), y(value), PURPLE, 2f)
        }
        if (rates.isNotEmpty()) {
            label("100%", 0f, 193 * d)
            line(left, floor, right, floor, 0x50658090)
            markers.forEach { (m, color) -> line(x(m), 164*d, x(m), 178*d, color, 3f) }
            rates.forEachIndexed { i, trace ->
                val color = if (i == 0) ORANGE else GREEN
                trace.values.forEach { (m, value) ->
                    val previous = trace.values[m - 1] ?: return@forEach
                    line(x(m - 1), floor - 80*d*previous.toFloat(), x(m), floor - 80*d*value.toFloat(), color, 2f)
                }
                trace.peak?.let {
                    pen.color = color
                    canvas.drawCircle(x(it), floor - 80*d, 4*d, pen)
                }
            }
        }
        cursor?.let { line(x(it), 16*d, x(it), floor, ink) }
    }

    override fun performClick(): Boolean {
        super.performClick()
        inspect(cursor ?: 0)
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_CANCEL) return false
        cursor = (((event.x - left) / (right - left)) * (span + 30) - 30).roundToInt().coerceIn(-30, span)
        if (event.action == MotionEvent.ACTION_UP) performClick() else inspect(checkNotNull(cursor))
        invalidate()
        return true
    }
}
