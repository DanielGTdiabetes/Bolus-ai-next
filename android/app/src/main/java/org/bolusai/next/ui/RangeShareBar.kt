package org.bolusai.next.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.view.View
import androidx.core.graphics.withClip
import org.bolusai.next.R

/**
 * How a part of the bar looks, from low to high. The two extremes keep the colour of their side and are striped, so
 * they are told apart without the colour.
 */
internal enum class RangeLook(val ink: Int, val striped: Boolean) {
    VERY_LOW(R.color.glucose_out, true),
    LOW(R.color.glucose_out, false),
    IN_RANGE(R.color.glucose_in, false),
    HIGH(R.color.glucose_near, false),
    VERY_HIGH(R.color.glucose_near, true),
}

/** One part of the bar: how it looks, how many readings it holds and its figure in words for the legend. */
internal data class RangeBarPart(val look: RangeLook, val count: Int, val label: String)

/** What the bar needs: its parts from low to high and the same figures as a screen reader says them. */
internal data class RangeBarData(val parts: List<RangeBarPart>, val description: String)

/** Pure widths of the parts of a stacked bar. */
internal object RangeBarLayout {
    /**
     * A width per count: 0 for an empty part; the rest share [width], less one [gap] between neighbours, in proportion
     * to their count, but none is thinner than [min], so a few readings in a month are still seen.
     */
    fun widths(counts: List<Int>, width: Float, gap: Float, min: Float): List<Float> {
        val shown = counts.count { it > 0 }
        if (shown == 0) return counts.map { 0f }
        val available = (width - gap * (shown - 1)).coerceAtLeast(0f)
        if (available <= min * shown) return counts.map { if (it > 0) available / shown else 0f }
        var thin = emptySet<Int>()
        while (true) {
            val rest = available - min * thin.size
            val total = counts.filterIndexed { i, _ -> i !in thin }.sumOf { it.toLong() }.toFloat()
            fun share(count: Int) = rest * count / total
            val more = counts.indices.filter { it !in thin && counts[it] > 0 && share(counts[it]) < min }
            if (more.isEmpty()) return counts.mapIndexed { i, count -> if (i in thin) min else share(count) }
            thin = thin + more
        }
    }
}

/** Draws one part: a rounded block of its colour, with stripes of the card's colour when it is an extreme. */
private class RangeInk(context: Context) {
    private val density = context.resources.displayMetrics.density
    private val inks = RangeLook.entries.associateWith { look ->
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(look.ink) }
    }
    private val stripe = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.status_background)
        strokeWidth = 1.5f * density
    }

    /** [square] for a caller that has already clipped the shape. */
    fun draw(canvas: Canvas, box: RectF, look: RangeLook, square: Boolean = false) {
        val radius = if (square) 0f else minOf(4f * density, box.width() / 2f, box.height() / 2f)
        canvas.drawRoundRect(box, radius, radius, inks.getValue(look))
        if (!look.striped) return
        // Worked out before the clip: inside it `density` would be the one of the canvas, which is 0 on the screen.
        val height = box.height()
        val step = 5f * density
        val first = box.left - height + 2f * density
        val stripes = ((box.right - first) / step).toInt() + 1
        canvas.withClip(box) {
            repeat(stripes) { index ->
                val x = first + index * step
                drawLine(x, box.bottom, x + height, box.top, stripe)
            }
        }
    }
}

/**
 * The stacked bar of the ranges of «Estadísticas» (ADR 0119), from low to high. Drawing only: every figure is also
 * text on the screen, and [show] says whether the screen reader hears it from the bar or from that text.
 */
@SuppressLint("ViewConstructor") // Made in code only.
internal class RangeShareBar(context: Context, private val ring: Boolean = false) : View(context) {
    private val density = resources.displayMetrics.density
    private val ink = RangeInk(context)
    private val box = RectF()
    private var data: RangeBarData? = null

    fun show(data: RangeBarData, spoken: Boolean) {
        this.data = data
        contentDescription = if (spoken) data.description else null
        importantForAccessibility = if (spoken) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val parts = data?.parts ?: return
        if (ring) return drawRing(canvas, parts)
        val gap = 2f * density
        var left = 0f
        RangeBarLayout.widths(parts.map { it.count }, width.toFloat(), gap, 4f * density).forEachIndexed { index, part ->
            if (part <= 0f) return@forEachIndexed
            box.set(left, 0f, left + part, height.toFloat())
            ink.draw(canvas, box, parts[index].look)
            left += part + gap
        }
    }

    /** ADR 0126: the same parts around a ring, from the top and clockwise, with [centre] and its [caption] inside. */
    private fun drawRing(canvas: Canvas, parts: List<RangeBarPart>) {
        val side = minOf(width, height).toFloat()
        val thick = 26f * density
        val outer = RectF((width - side) / 2f, (height - side) / 2f, (width + side) / 2f, (height + side) / 2f)
        val inner = RectF(outer).apply { inset(thick, thick) }
        val gap = 2.5f
        var from = -90f
        RangeBarLayout.widths(parts.map { it.count }, 360f, gap, 3f).forEachIndexed { index, sweep ->
            if (sweep <= 0f) return@forEachIndexed
            path.reset()
            if (sweep >= 359f) {
                path.addOval(outer, android.graphics.Path.Direction.CW)
                path.addOval(inner, android.graphics.Path.Direction.CCW)
            } else {
                path.arcTo(outer, from, sweep, true)
                path.arcTo(inner, from + sweep, -sweep)
                path.close()
            }
            canvas.withClip(path) { ink.draw(this, outer, parts[index].look, square = true) }
            from += sweep + gap
        }
        val middle = centre ?: return
        val scale = density * minOf(resources.configuration.fontScale, 1.25f)
        figure.textSize = 44f * scale
        val room = inner.width() - 24f * density
        if (figure.measureText(middle) > room) figure.textSize *= room / figure.measureText(middle)
        words.textSize = 14f * scale
        canvas.drawText(middle, width / 2f, height / 2f + figure.textSize * 0.25f, figure)
        canvas.drawText(caption, width / 2f, height / 2f + figure.textSize * 0.25f + words.textSize * 1.6f, words)
    }

    private val path = android.graphics.Path()
    private val figure = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.primary_text)
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create(runCatching { resources.getFont(R.font.inter) }.getOrNull(),
            android.graphics.Typeface.BOLD)
    }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.secondary_text)
        textAlign = Paint.Align.CENTER
        typeface = runCatching { resources.getFont(R.font.inter) }.getOrNull()
    }
    private var centre: String? = null
    private var caption = ""

    /** The figure the ring is read by, already written on the screen; null leaves the centre empty. */
    fun centre(value: String?, caption: String) {
        centre = value
        this.caption = caption
        invalidate()
    }
}

/** The legend of a bar: the figure of each part after a small sample of how it is drawn. */
internal object RangeBarLegend {
    fun of(context: Context, data: RangeBarData): CharSequence {
        val ink = RangeInk(context)
        val density = context.resources.displayMetrics.density
        return SpannableStringBuilder().apply {
            data.parts.forEachIndexed { index, part ->
                if (index > 0) append("\n")
                append("■", Sample(ink, part.look, density), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                // The words of one part stay on one line.
                append("\u00A0" + part.label.replace(' ', '\u00A0'))
            }
        }
    }

    /** A square as high as the capitals of the text it goes with. */
    private class Sample(private val ink: RangeInk, private val look: RangeLook, private val density: Float) : ReplacementSpan() {
        private val box = RectF()

        private fun side(paint: Paint) = paint.textSize * 0.8f

        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, metrics: Paint.FontMetricsInt?): Int {
            // An empty change keeps the line as high as its text.
            metrics?.let { paint.getFontMetricsInt(it) }
            return (side(paint) + density).toInt()
        }

        override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val side = side(paint)
            box.set(x, y - side, x + side, y.toFloat())
            ink.draw(canvas, box, look)
        }
    }
}
