package org.bolusai.next.lockscreen

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.PresentGlucoseChart
import org.bolusai.next.ui.GlucoseHeading
import kotlin.math.ceil
import kotlin.math.hypot

/** Draws a [LockView] on black (ADR 0132). */
internal class LockPainter(private val density: Float) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)

    /** [elapsedMs] is the moment of [animation], which starts from [insulinBefore]; without it the final state is drawn. */
    fun draw(canvas: Canvas, width: Int, height: Int, view: LockView, hideNumber: Boolean,
             animation: PushAnimation? = null, elapsedMs: Long = 0, insulinBefore: Double? = null) {
        canvas.drawColor(Color.BLACK)
        val place = Place(view, width * 0.07f, width * 0.90f, height * CHART_TOP, height * CHART_BOTTOM)
        chart(canvas, view, place, animation, elapsedMs, width / 2f, height * 0.97f)

        val left = width * 0.07f
        val pushed = animation?.pushed(elapsedMs) ?: 1.0
        // The number takes its colour when it stops on the real reading: while it counts it is no reading.
        text.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        text.textSize = HEADLINE_SIZE * density
        text.color = view.valueMgDl?.takeIf { pushed >= 1.0 }?.let { color(view.heading(it.toDouble())) } ?: Color.WHITE
        canvas.drawText(view.headline(hideNumber, animation?.countedMgDl(elapsedMs)), left,
            height * CHART_TOP - HEADLINE_ABOVE * density, text)
        text.typeface = Typeface.DEFAULT
        text.textSize = 14f * density
        text.color = DETAIL
        val units = view.insulinUnits
        val counted = if (units == null || insulinBefore == null) units else insulinBefore + (units - insulinBefore) * pushed
        val detail = view.detail(hideNumber, counted)
        // A long cause is written smaller rather than cut.
        val room = width - 2 * left
        text.measureText(detail).let { if (it > room) text.textSize *= room / it }
        canvas.drawText(detail, left, height * CHART_TOP - 13f * density, text)
    }

    private class Place(private val view: LockView, val left: Float, val right: Float, val top: Float, val bottom: Float) {
        fun x(atMs: Double): Float =
            left + ((atMs - (view.nowMs - PresentGlucoseChart.WINDOW_MS)) / PresentGlucoseChart.WINDOW_MS * (right - left)).toFloat()

        fun y(mgDl: Double): Float =
            bottom - ((mgDl - view.scale.first) / (view.scale.last - view.scale.first) * (bottom - top)).toFloat()
    }

    private fun chart(canvas: Canvas, view: LockView, place: Place, animation: PushAnimation?, elapsedMs: Long,
                      startX: Float, startY: Float) {
        val stroke = 2.2f * density
        val radius = DOT_RADIUS * density
        val points = view.points
        if (points.isEmpty()) return
        val tip = animation?.tipAtMs(elapsedMs) ?: points.last().measuredAtEpochMs
        val tipValue = valueAt(points, tip)
        val tipX = place.x(tip.toDouble())
        val swing = WAVE_HEIGHT * (place.bottom - place.top)
        fun lift(x: Float): Float = if (animation == null) 0f else
            (animation.wave(elapsedMs, ((tipX - x) / (place.right - place.left)).toDouble()) * swing).toFloat()

        line.strokeWidth = stroke
        view.runs.forEach { run ->
            // A reading alone between two gaps is a mark, not a line.
            if (run.first == run.last && points[run.first].measuredAtEpochMs <= tip) {
                val alone = points[run.first]
                dot.color = color(view.heading(alone.valueMgDl.toDouble()))
                canvas.drawCircle(place.x(alone.measuredAtEpochMs.toDouble()), place.y(alone.valueMgDl.toDouble()), stroke, dot)
            }
            for (index in run.first until run.last) {
                val a = points[index]
                val b = points[index + 1]
                if (a.measuredAtEpochMs >= tip) break
                val end = ((tip - a.measuredAtEpochMs).toDouble() / (b.measuredAtEpochMs - a.measuredAtEpochMs)).coerceAtMost(1.0)
                view.pieces(a, b).filter { it.from < end }.forEach { piece ->
                    line.color = color(piece.heading)
                    stretch(canvas, place, a, b, piece.from, minOf(piece.to, end), if (animation == null) null else ::lift)
                }
            }
        }

        val endY = place.y(tipValue)
        val tone = color(view.heading(if (animation == null) tipValue else points.last().valueMgDl.toDouble()))
        if (animation != null && animation.rising(elapsedMs)) {
            val rise = animation.rise(elapsedMs).toFloat()
            // Mostly upwards, turning to the end of the line on the way.
            disc(canvas, startX + (tipX - startX) * rise * rise, startY + (endY - startY) * rise, radius, tone)
        } else {
            disc(canvas, tipX, endY, radius, tone)
        }
    }

    private fun stretch(canvas: Canvas, place: Place, a: GlucoseChartPoint, b: GlucoseChartPoint, from: Double, to: Double, lift: ((Float) -> Float)?) {
        fun x(t: Double) = place.x(a.measuredAtEpochMs + (b.measuredAtEpochMs - a.measuredAtEpochMs) * t)
        fun y(t: Double) = place.y(a.valueMgDl + (b.valueMgDl - a.valueMgDl) * t)
        val steps = if (lift == null) 1 else
            ceil(hypot(x(to) - x(from), y(to) - y(from)) / (3f * density)).toInt().coerceAtLeast(1)
        repeat(steps) { step ->
            val s = from + (to - from) * step / steps
            val e = from + (to - from) * (step + 1) / steps
            canvas.drawLine(x(s), y(s) - (lift?.invoke(x(s)) ?: 0f), x(e), y(e) - (lift?.invoke(x(e)) ?: 0f), line)
        }
    }

    private fun disc(canvas: Canvas, x: Float, y: Float, radius: Float, tone: Int) {
        dot.color = (tone and 0x00FFFFFF) or 0x40000000
        canvas.drawCircle(x, y, radius * 2f, dot)
        dot.color = tone
        canvas.drawCircle(x, y, radius, dot)
    }

    /** Where the moving end passes between two readings; only the moving dot uses it, no point is added. */
    private fun valueAt(points: List<GlucoseChartPoint>, atMs: Long): Double {
        val next = points.indexOfFirst { it.measuredAtEpochMs >= atMs }
        if (next <= 0) return points[maxOf(next, 0)].valueMgDl.toDouble()
        val a = points[next - 1]
        val b = points[next]
        return a.valueMgDl + (b.valueMgDl - a.valueMgDl) * (atMs - a.measuredAtEpochMs).toDouble() / (b.measuredAtEpochMs - a.measuredAtEpochMs)
    }

    companion object {
        /**
         * The strip of the chart. With its text it fills the band this phone leaves free in every lock screen: without
         * notifications the large clock and the date end at 0.693 of the height (measured on a photo), and the
         * padlock starts at 0.874.
         */
        const val CHART_TOP = 0.766f
        const val CHART_BOTTOM = 0.857f
        /** Size of the headline and its baseline above the chart, in dp. */
        const val HEADLINE_SIZE = 30f
        const val HEADLINE_ABOVE = 32f
        const val DOT_RADIUS = 5.5f
        private const val WAVE_HEIGHT = 0.22f
        private val DETAIL = Color.rgb(0xB8, 0xBE, 0xC8)
        private val NEUTRAL = Color.rgb(0xE6, 0xEA, 0xF0)
        private val NOT_CURRENT = Color.rgb(0x7A, 0x80, 0x8A)

        /**
         * Purer than the night colours of the screens (`glucose_near`, `glucose_out`): on plain black and in a thin
         * line their coral red looked orange (owner report 2026-12-27). The limits are the same.
         */
        private val NEAR = Color.rgb(0xFF, 0xB0, 0x20)
        private val OUT = Color.rgb(0xFF, 0x2D, 0x2D)
    }

    /** In range the line stays neutral; without a current reading everything is grey. */
    private fun color(heading: GlucoseHeading?): Int = when (heading) {
        null -> NOT_CURRENT
        GlucoseHeading.IN_RANGE -> NEUTRAL
        GlucoseHeading.NEAR_LIMIT -> NEAR
        GlucoseHeading.OUT_OF_RANGE -> OUT
    }
}
