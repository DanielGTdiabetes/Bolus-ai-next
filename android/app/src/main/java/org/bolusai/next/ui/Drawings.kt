package org.bolusai.next.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import androidx.core.graphics.withClip
import org.bolusai.next.R
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The drawings of the redesign (ADR 0126). Each one draws the figures it is given and computes nothing clinical; without
 * a figure the screen leaves the drawing out instead of showing an empty or a full one. The figure is always written
 * next to its drawing, so the screen reader skips every one of them.
 */
internal abstract class Drawing(context: Context) : View(context) {
    protected val density = resources.displayMetrics.density
    /** Text inside a drawing grows with the system font up to where the drawing still holds it. */
    protected val textScale = density * min(resources.configuration.fontScale, 1.3f)
    protected fun ink(id: Int) = context.getColor(id)
    protected fun paint(id: Int, style: Paint.Style = Paint.Style.FILL, strokeDp: Float = 0f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink(id)
        this.style = style
        strokeWidth = strokeDp * density
    }
    protected fun words(id: Int, sizeSp: Float, bold: Boolean = false) = paint(id).apply {
        textSize = sizeSp * textScale
        textAlign = Paint.Align.CENTER
        typeface = runCatching { resources.getFont(R.font.inter) }.getOrNull()
            ?.let { if (bold) Typeface.create(it, Typeface.BOLD) else it } ?: typeface
        fontFeatureSettings = "tnum"
    }

    private val fade = Paint()

    /** Melts the top and the foot of a picture into the page, so it has no edge. */
    protected fun melt(canvas: Canvas, topDp: Float, footDp: Float) {
        val page = ink(R.color.page_background)
        val none = page and 0x00FFFFFF
        fun band(from: Float, to: Float) {
            fade.shader = android.graphics.LinearGradient(0f, from, 0f, to, page, none, android.graphics.Shader.TileMode.CLAMP)
            canvas.drawRect(0f, min(from, to), width.toFloat(), maxOf(from, to), fade)
        }
        band(0f, topDp * density)
        band(height.toFloat(), height - footDp * density)
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
}

/** One part of a [PartsRing] or a [PartsBar]: its size in its own unit and its colour. */
internal data class Part(val size: Double, val color: Int)

/** A ring shared out between its parts, clockwise from the top with a gap between them, and a short text in its centre. */
@SuppressLint("ViewConstructor") // Made in code only.
internal class PartsRing(context: Context, private val strokeDp: Float = 7f) : Drawing(context) {
    private var parts: List<Part> = emptyList()
    private var centre: String? = null
    private var unit: String? = null
    private val arc = paint(R.color.accent, Paint.Style.STROKE, strokeDp)
    private val track = paint(R.color.ring_track, Paint.Style.STROKE, strokeDp)
    private val figure = words(R.color.primary_text, 18f, true)
    private val small = words(R.color.secondary_text, 11f)
    private val bounds = RectF()

    fun show(parts: List<Part>, centre: String? = null, unit: String? = null): PartsRing = apply {
        this.parts = parts.filter { it.size > 0 }
        this.centre = centre
        this.unit = unit
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val side = min(width, height).toFloat()
        val inset = strokeDp * density / 2f
        bounds.set(width / 2f - side / 2f + inset, height / 2f - side / 2f + inset, width / 2f + side / 2f - inset,
            height / 2f + side / 2f - inset)
        val total = parts.sumOf { it.size }
        if (total <= 0.0) canvas.drawOval(bounds, track)
        val gap = if (parts.size > 1) GAP_DEGREES else 0f
        var from = -90f
        parts.forEach { part ->
            val sweep = (360.0 * part.size / total).toFloat()
            arc.color = ink(part.color)
            // A part smaller than the gap keeps a sliver, so it is never drawn as if it were not there.
            canvas.drawArc(bounds, from + gap / 2f, (sweep - gap).coerceAtLeast(1.5f), false, arc)
            from += sweep
        }
        centre?.let { text ->
            val room = side - 4f * inset - 6f * density
            figure.textSize = 18f * textScale
            if (figure.measureText(text) > room) figure.textSize *= room / figure.measureText(text)
            val lift = if (unit == null) 0f else small.textSize * 0.55f
            canvas.drawText(text, width / 2f, height / 2f - (figure.ascent() + figure.descent()) / 2f - lift, figure)
            unit?.let { canvas.drawText(it, width / 2f, height / 2f + figure.textSize * 0.5f + small.textSize * 0.45f, small) }
        }
    }

    private companion object { const val GAP_DEGREES = 5f }
}

/** A share of a whole, or a time left, as a ring drawn clockwise from the top. */
@SuppressLint("ViewConstructor") // Made in code only.
internal class ShareArc(context: Context, private val strokeDp: Float = 9f) : Drawing(context) {
    private var share = 0f
    private val track = paint(R.color.ring_track, Paint.Style.STROKE, strokeDp)
    private val arc = paint(R.color.accent, Paint.Style.STROKE, strokeDp).apply { strokeCap = Paint.Cap.ROUND }
    private val figure = words(R.color.primary_text, 24f, true)
    private val small = words(R.color.secondary_text, 12f)
    private var centre: String? = null
    private var unit: String? = null
    private val bounds = RectF()

    fun show(share: Double, color: Int, centre: String? = null, unit: String? = null, centreSp: Float = 24f): ShareArc = apply {
        this.share = share.coerceIn(0.0, 1.0).toFloat()
        arc.color = ink(color)
        this.centre = centre
        this.unit = unit
        figure.textSize = centreSp * textScale
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val side = min(width, height).toFloat()
        val inset = strokeDp * density / 2f
        bounds.set(width / 2f - side / 2f + inset, height / 2f - side / 2f + inset, width / 2f + side / 2f - inset,
            height / 2f + side / 2f - inset)
        canvas.drawOval(bounds, track)
        if (share > 0f) canvas.drawArc(bounds, -90f, 360f * share, false, arc)
        centre?.let { text ->
            val room = side - 4f * inset - 6f * density
            if (figure.measureText(text) > room) figure.textSize *= room / figure.measureText(text)
            val lift = if (unit == null) 0f else small.textSize * 0.6f
            canvas.drawText(text, width / 2f, height / 2f - (figure.ascent() + figure.descent()) / 2f - lift, figure)
            unit?.let { canvas.drawText(it, width / 2f, height / 2f + figure.textSize * 0.5f + small.textSize * 0.4f, small) }
        }
    }
}

/** An open ring with a dash in its centre: there is no figure to show. */
internal class MissingFigure(context: Context) : Drawing(context) {
    private val track = paint(R.color.non_authoritative_background, Paint.Style.STROKE, 12f)
    private val arc = paint(R.color.carbs_fill, Paint.Style.STROKE, 12f).apply { strokeCap = Paint.Cap.ROUND }
    private val dash = paint(R.color.primary_text, Paint.Style.STROKE, 9f).apply { strokeCap = Paint.Cap.ROUND }
    private val bounds = RectF()

    override fun onDraw(canvas: Canvas) {
        val radius = min(width, height) / 2f - 8f * density
        val cx = width / 2f
        val cy = height / 2f
        bounds.set(cx - radius, cy - radius, cx + radius, cy + radius)
        canvas.drawOval(bounds, track)
        canvas.drawArc(bounds, -90f, 240f, false, arc)
        canvas.drawLine(cx - radius * 0.3f, cy, cx + radius * 0.3f, cy, dash)
    }
}

/** Parts side by side in one bar; a [dashed] part is only outlined, for what is still to come. */
@SuppressLint("ViewConstructor") // Made in code only.
internal class PartsBar(context: Context, private val radiusDp: Float = 14f) : Drawing(context) {
    private var parts: List<Pair<Part, Boolean>> = emptyList()
    private val fill = paint(R.color.accent)
    private val line = paint(R.color.accent, Paint.Style.STROKE, 2f).apply {
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    }
    private val box = RectF()
    private val path = Path()
    private val corners = FloatArray(8)

    fun show(parts: List<Pair<Part, Boolean>>): PartsBar = apply {
        this.parts = parts.filter { it.first.size > 0 }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val total = parts.sumOf { it.first.size }
        if (total <= 0.0) return
        val gap = 4f * density
        val least = 8f * density
        val room = width - gap * (parts.size - 1)
        var left = 0f
        val sizes = parts.map { maxOf(least, (room * it.first.size / total).toFloat()) }
        val shrink = room / sizes.sum()
        parts.forEachIndexed { index, (part, dashed) ->
            val right = left + sizes[index] * shrink
            box.set(left, 0f, right, height.toFloat())
            val outer = radiusDp * density
            val inner = 3f * density
            val a = if (index == 0) outer else inner
            val b = if (index == parts.lastIndex) outer else inner
            path.reset()
            if (dashed) box.inset(density, density)
            corners[0] = a; corners[1] = a; corners[6] = a; corners[7] = a
            for (corner in 2..5) corners[corner] = b
            path.addRoundRect(box, corners, Path.Direction.CW)
            if (dashed) {
                line.color = ink(part.color)
                canvas.drawPath(path, line)
            } else {
                fill.color = ink(part.color)
                canvas.drawPath(path, fill)
            }
            left = right + gap
        }
    }
}

/** The insulin still acting: the engine's own curve from now on, with the line of now at its start. */
internal class InsulinLeft(context: Context) : Drawing(context) {
    private var points: List<ChartDot> = emptyList()
    private val fill = paint(R.color.segment_selected)
    private val line = paint(R.color.accent, Paint.Style.STROKE, 2f)
    private val now = paint(R.color.primary_text, Paint.Style.STROKE, 2f).apply { strokeCap = Paint.Cap.ROUND }
    private val path = Path()

    fun show(points: List<ChartDot>): InsulinLeft = apply { this.points = points; invalidate() }

    override fun onDraw(canvas: Canvas) {
        if (points.size < 2) return
        val left = 4f * density
        val right = width - 2f * density
        val top = 4f * density
        val bottom = height - 3f * density
        fun x(p: ChartDot) = left + p.x * (right - left)
        fun y(p: ChartDot) = bottom - p.y * (bottom - top) * 0.92f
        path.reset()
        points.forEachIndexed { i, p -> if (i == 0) path.moveTo(x(p), y(p)) else path.lineTo(x(p), y(p)) }
        canvas.drawPath(path, line)
        path.lineTo(x(points.last()), bottom)
        path.lineTo(x(points.first()), bottom)
        path.close()
        canvas.drawPath(path, fill)
        canvas.drawLine(0f, bottom, width.toFloat(), bottom, line)
        canvas.drawLine(left, top, left, bottom, now)
    }
}

/** A bowl filled to [share] of the carbohydrates noted that are still to be absorbed. */
internal class CarbBowl(context: Context) : Drawing(context) {
    private var share = 0f
    private val line = paint(R.color.carbs_fill, Paint.Style.STROKE, 2.4f).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = paint(R.color.carbs_fill)
    private val inside = paint(R.color.tile_carbs)
    private val path = Path()

    fun show(share: Double): CarbBowl = apply { this.share = share.coerceIn(0.0, 1.0).toFloat(); invalidate() }

    override fun onDraw(canvas: Canvas) {
        val w = min(width.toFloat(), height * 1.65f) - 4f * density
        val h = height - 8f * density
        val left = (width - w) / 2f
        val top = 2f * density
        path.reset()
        path.moveTo(left, top)
        path.cubicTo(left, top + h * 0.6f, left + w * 0.22f, top + h, left + w * 0.38f, top + h)
        path.lineTo(left + w * 0.62f, top + h)
        path.cubicTo(left + w * 0.78f, top + h, left + w, top + h * 0.6f, left + w, top)
        path.close()
        canvas.drawPath(path, inside)
        canvas.withClip(path) { drawRect(left, top + h * (1f - share), left + w, top + h, fill) }
        canvas.drawPath(path, line)
        canvas.drawLine(left + w * 0.36f, top + h + 4f * density, left + w * 0.64f, top + h + 4f * density, line)
    }
}

/** A twelve-hour clock: the time of the last bolus to now, shaded, with the hands at now. */
internal class SinceClock(context: Context) : Drawing(context) {
    private var fromMinute = 0
    private var toMinute = 0
    private val line = paint(R.color.accent, Paint.Style.STROKE, 2.4f)
    private val shade = paint(R.color.segment_selected)
    private val face = paint(R.color.field_background)
    private val hand = paint(R.color.primary_text, Paint.Style.STROKE, 2.6f).apply { strokeCap = Paint.Cap.ROUND }
    private val bounds = RectF()

    /** Minutes of the local day; [elapsed] minutes back from [nowMinute], a full face from twelve hours on. */
    fun show(nowMinute: Int, elapsed: Int): SinceClock = apply {
        toMinute = nowMinute
        fromMinute = nowMinute - min(elapsed, 720)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val radius = min(width, height) / 2f - 2f * density
        val cx = width / 2f
        val cy = height / 2f
        bounds.set(cx - radius, cy - radius, cx + radius, cy + radius)
        canvas.drawOval(bounds, face)
        canvas.drawArc(bounds, fromMinute / 2f - 90f, (toMinute - fromMinute) / 2f, true, shade)
        canvas.drawOval(bounds, line)
        fun hand(degrees: Float, share: Float) {
            val angle = Math.toRadians(degrees - 90.0)
            canvas.drawLine(cx, cy, cx + (radius * share * cos(angle)).toFloat(), cy + (radius * share * sin(angle)).toFloat(), hand)
        }
        hand(toMinute / 2f, 0.5f)
        hand(toMinute % 60 * 6f, 0.78f)
    }
}

/** The pen of the redesign with [dose] written in its window, or the window left empty without one; [tight] shows less page around it. */
@SuppressLint("ViewConstructor") // Made in code only.
internal class PenPicture(context: Context, basal: Boolean, private val tight: Boolean = false) : Drawing(context) {
    private val cropTop = if (tight) 50f else 20f
    private val cropHeight = if (tight) 88f else 150f
    private val picture = BitmapFactory.decodeResource(resources, if (basal) R.drawable.pen_basal else R.drawable.pen_rapid,
        BitmapFactory.Options().apply { inScaled = false })
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    // The window of the photographed pen is a pale screen in both themes.
    private val figure = words(R.color.primary_text, 13f, true).apply { color = WINDOW_INK }
    private var dose: String? = null
    private val target = RectF()

    private var share = 1f

    fun show(dose: String?): PenPicture = apply { this.dose = dose; invalidate() }

    /** Gives up [over] pixels of its height by drawing the whole pen smaller; false when it would be too small to see. */
    fun shrink(over: Int): Boolean {
        val next = share * (height - over - 1) / height.coerceAtLeast(1)
        if (next < SMALLEST) return false
        share = next
        requestLayout()
        return true
    }

    private fun shown(wide: Int) = min(wide.toFloat(), MAX_WIDTH_DP * density) * share

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wide = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(wide, (shown(wide) * cropHeight / DESIGN_WIDTH).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val shown = shown(width)
        val unit = shown / DESIGN_WIDTH
        val left = (width - shown) / 2f
        // The picture fades into the page at its top and foot, so only the empty margins are cut away.
        val top = -cropTop * unit
        target.set(left, top, left + shown, top + shown * DESIGN_HEIGHT / DESIGN_WIDTH)
        canvas.withClip(0f, 0f, width.toFloat(), height.toFloat()) { drawBitmap(picture, null, target, brush) }
        if (tight) melt(canvas, 14f, 16f) else melt(canvas, 26f, 34f)
        dose?.let {
            figure.textSize = 14f * unit
            val room = 32f * unit
            if (figure.measureText(it) > room) figure.textSize *= room / figure.measureText(it)
            canvas.drawText(it, left + 282f * unit, top + 94f * unit - (figure.ascent() + figure.descent()) / 2f, figure)
        }
    }

    private companion object {
        const val DESIGN_WIDTH = 390f
        const val DESIGN_HEIGHT = 200f
        const val MAX_WIDTH_DP = 460f
        const val WINDOW_INK = 0xFF16202E.toInt()
        const val SMALLEST = 0.6f
    }
}

/** The plate of Bolo: the picture and, over it, the ring of what the meal carries, with its figure in the centre. */
internal class PlatePicture(context: Context) : Drawing(context) {
    private val picture = BitmapFactory.decodeResource(resources, R.drawable.plate, BitmapFactory.Options().apply { inScaled = false })
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val arc = paint(R.color.accent, Paint.Style.STROKE)
    private val figure = words(R.color.primary_text, 72f, true).apply { letterSpacing = -0.04f }
    private val above = words(R.color.secondary_text, 15f)
    private val below = words(R.color.carbs_text, 16f, true)
    private var parts: List<Part> = emptyList()
    private var title = ""
    private var amount = ""
    private var foot = ""
    private val target = RectF()

    /** [parts] empty leaves the ring out: a meal with a figure missing has no share to draw. */
    fun show(parts: List<Part>, title: String, amount: String, foot: String): PlatePicture = apply {
        this.parts = parts.filter { it.size > 0 }
        this.title = title
        this.amount = amount
        this.foot = foot
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wide = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(wide, (min(wide.toFloat(), MAX_WIDTH_DP * density) * DESIGN_HEIGHT / DESIGN_WIDTH).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val shown = min(width.toFloat(), MAX_WIDTH_DP * density)
        val unit = shown / DESIGN_WIDTH
        val left = (width - shown) / 2f
        target.set(left, 0f, left + shown, height.toFloat())
        canvas.drawBitmap(picture, null, target, brush)
        melt(canvas, 28f, 40f)
        val cx = left + 195f * unit
        val cy = 167f * unit
        val radius = 112f * unit
        target.set(cx - radius, cy - radius, cx + radius, cy + radius)
        arc.strokeWidth = 20f * unit
        val total = parts.sumOf { it.size }
        val gap = if (parts.size > 1) 3f else 0f
        var from = -90f
        parts.forEach { part ->
            val sweep = (360.0 * part.size / total).toFloat()
            arc.color = ink(part.color)
            canvas.drawArc(target, from + gap / 2f, (sweep - gap).coerceAtLeast(1f), false, arc)
            from += sweep
        }
        val room = 180f * unit
        figure.textSize = (if (parts.isEmpty() && amount.length > 6) 34f else 66f) * unit
        if (figure.measureText(amount) > room) figure.textSize *= room / figure.measureText(amount)
        above.textSize = 15f * unit
        below.textSize = 16f * unit
        if (below.measureText(foot) > room) below.textSize *= room / below.measureText(foot)
        canvas.drawText(title, cx, cy - 46f * unit, above)
        canvas.drawText(amount, cx, cy - (figure.ascent() + figure.descent()) / 2f - 4f * unit, figure)
        canvas.drawText(foot, cx, cy + 52f * unit, below)
    }

    private companion object {
        const val DESIGN_WIDTH = 390f
        const val DESIGN_HEIGHT = 334f
        const val MAX_WIDTH_DP = 460f
    }
}

/** Bars side by side, each with its value over it and its label under it; a missing value is a dash, never a zero bar. */
internal class ColumnBars(context: Context) : Drawing(context) {
    data class Bar(val value: Double?, val label: String, val color: Int, val text: String? = null)

    private var bars: List<Bar> = emptyList()
    private val fill = paint(R.color.accent)
    private val over = words(R.color.primary_text, 12f, true)
    private val under = words(R.color.secondary_text, 11f)
    private val box = RectF()

    fun show(bars: List<Bar>): ColumnBars = apply { this.bars = bars; invalidate() }

    override fun onDraw(canvas: Canvas) {
        if (bars.isEmpty()) return
        val top = over.textSize * 1.5f
        val bottom = height - under.textSize * 1.6f
        val most = bars.mapNotNull { it.value }.maxOrNull()?.takeIf { it > 0 }
        val slot = width.toFloat() / bars.size
        val half = min(slot * 0.36f, 20f * density)
        bars.forEachIndexed { index, bar ->
            val cx = slot * (index + 0.5f)
            if (bar.value == null || most == null) canvas.drawText("—", cx, bottom - 4f * density, under)
            else {
                val y = bottom - ((bottom - top) * bar.value / most).toFloat().coerceAtLeast(3f * density)
                box.set(cx - half, y, cx + half, bottom)
                fill.color = ink(bar.color)
                canvas.drawRoundRect(box, 6f * density, 6f * density, fill)
                bar.text?.takeIf { over.measureText(it) <= slot }?.let { canvas.drawText(it, cx, y - 5f * density, over) }
            }
            if (under.measureText(bar.label) <= slot) canvas.drawText(bar.label, cx, height - under.textSize * 0.35f, under)
        }
    }
}

/** One value on its whole scale: a track, the part filled up to it, and marks where the scale has them. */
internal class LevelBar(context: Context) : Drawing(context) {
    private var share = 0f
    private val track = paint(R.color.ring_track)
    private val fill = paint(R.color.accent)
    private val box = RectF()

    fun show(share: Double, color: Int): LevelBar = apply {
        this.share = share.coerceIn(0.0, 1.0).toFloat()
        fill.color = ink(color)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val radius = height / 2f
        box.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(box, radius, radius, track)
        if (share > 0f) {
            box.set(0f, 0f, maxOf(height.toFloat(), width * share), height.toFloat())
            canvas.drawRoundRect(box, radius, radius, fill)
        }
    }
}

/**
 * The needles in boxes of a hundred, or the sensors one by one, as many as are typed. A count that does not fit ends in
 * «+N»; without a count, or with none left, nothing is drawn. The figure is always in the field above.
 */
@SuppressLint("ViewConstructor") // Made in code only.
internal class StockPicture(context: Context, private val item: org.bolusai.supplies.SupplyItem) : Drawing(context) {
    private var count = 0
    private var low = false
    private val fill = paint(R.color.accent)
    private val edge = paint(R.color.accent, Paint.Style.STROKE, 1.6f).apply { alpha = 150 }
    private val oval = paint(R.color.sensor)
    private val dot = paint(R.color.secondary_text)
    private val more = words(R.color.secondary_text, 14f, true).apply { textAlign = Paint.Align.LEFT }
    private val box = RectF()
    private val needles = item == org.bolusai.supplies.SupplyItem.NEEDLES

    fun show(count: Int?, low: Boolean): StockPicture = apply {
        this.count = maxOf(0, count ?: 0)
        this.low = low
        fill.color = ink(if (low) R.color.notice_fill else R.color.accent)
        requestLayout()
        invalidate()
    }

    private val rows get() = if (needles) 1 else (minOf(count, SENSORS) + PER_ROW - 1) / PER_ROW

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val high = if (count == 0) 0f else if (!needles) rows * 34f else if (count <= BOX) 52f else 72f
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (high * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (count == 0) return
        if (needles) boxes(canvas) else sensors(canvas)
    }

    private fun boxes(canvas: Canvas) {
        val inset = 5f * density
        val round = 9f * density
        if (count <= BOX) {
            box.set(density, density, width - density, height - density)
            canvas.drawRoundRect(box, round * 1.5f, round * 1.5f, edge)
            box.inset(inset, inset)
            box.right = box.left + maxOf(8f * density, box.width() * count / BOX)
            canvas.drawRoundRect(box, round, round, fill)
            return
        }
        val total = (count + BOX - 1) / BOX
        val shown = if (total <= BOXES) total else BOXES - 1
        val slot = minOf(width.toFloat() / BOXES, 58f * density)
        repeat(shown) { index ->
            val left = index * slot + density
            val right = left + slot - 8f * density
            box.set(left, 0f, right, 13f * density)
            canvas.drawRoundRect(box, 3f * density, 3f * density, fill)
            box.set(left + 2f * density, 14f * density, right - 2f * density, height - density)
            canvas.drawRoundRect(box, 4f * density, 4f * density, edge)
            box.inset(inset, inset)
            // The last box is the one in use; the others are full.
            val inside = if (index < total - 1) BOX else count - (total - 1) * BOX
            box.top = box.bottom - maxOf(3f * density, box.height() * inside / BOX)
            canvas.drawRoundRect(box, 2f * density, 2f * density, fill)
        }
        if (shown < total) canvas.drawText("+${count - shown * BOX}", shown * slot + 4f * density, height * 0.62f, more)
    }

    private fun sensors(canvas: Canvas) {
        val slot = minOf(width.toFloat() / PER_ROW, 42f * density)
        val shown = if (count <= SENSORS) count else SENSORS - 1
        fun left(index: Int) = index % PER_ROW * slot
        fun top(index: Int) = index / PER_ROW * 34f * density
        repeat(shown) { index ->
            box.set(left(index), top(index) + 2f * density, left(index) + slot - 5f * density, top(index) + 29f * density)
            canvas.drawOval(box, oval)
            canvas.drawCircle(box.right - box.width() * 0.24f, box.centerY(), 2.2f * density, dot)
        }
        if (shown < count) canvas.drawText("+${count - shown}", left(shown), top(shown) + 21f * density, more)
    }

    private companion object {
        const val BOX = 100
        const val BOXES = 6
        const val PER_ROW = 9
        const val SENSORS = 18
    }
}

/** The dial of the scale: as many marks lit as the share of its range the weight takes; none without a weight. */
internal class ScaleDial(context: Context) : Drawing(context) {
    private var share = 0f
    private val mark = paint(R.color.accent, Paint.Style.STROKE, 5f).apply { strokeCap = Paint.Cap.ROUND }

    fun show(share: Double?) {
        this.share = share?.coerceIn(0.0, 1.0)?.toFloat() ?: 0f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val outer = min(width, height) / 2f - 4f * density
        val lit = kotlin.math.ceil(share * MARKS).toInt()
        for (index in 0 until MARKS) {
            val angle = Math.toRadians(135.0 + 270.0 * index / (MARKS - 1))
            val inner = outer - (if (index % 5 == 0) 16f else 11f) * density
            mark.color = ink(if (index < lit) R.color.accent else R.color.ring_track)
            canvas.drawLine(width / 2f + inner * cos(angle).toFloat(), height / 2f + inner * sin(angle).toFloat(),
                width / 2f + outer * cos(angle).toFloat(), height / 2f + outer * sin(angle).toFloat(), mark)
        }
    }

    private companion object { const val MARKS = 31 }
}

/** The viewfinder of Escanear: the photo to send, or the empty plate until there is one, with the corners of the frame. */
@SuppressLint("ViewConstructor") // Made in code only.
internal class Viewfinder(context: Context, private val photo: android.graphics.Bitmap?) : Drawing(context) {
    private val picture = photo ?: BitmapFactory.decodeResource(resources, R.drawable.plate, BitmapFactory.Options().apply { inScaled = false })
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val corner = paint(R.color.viewfinder, Paint.Style.STROKE, 5f).apply { strokeCap = Paint.Cap.ROUND }
    private val source = android.graphics.Rect()
    private val target = RectF()
    private val outline = Path()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wide = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(wide, min(wide * 0.86f, 360f * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        target.set(0f, 0f, width.toFloat(), height.toFloat())
        outline.reset()
        outline.addRoundRect(target, 26f * density, 26f * density, Path.Direction.CW)
        // The picture fills the frame without being stretched: what does not fit is left out evenly on both sides.
        val scale = maxOf(width.toFloat() / picture.width, height.toFloat() / picture.height)
        val wide = (width / scale).toInt()
        val high = (height / scale).toInt()
        source.set((picture.width - wide) / 2, (picture.height - high) / 2, (picture.width + wide) / 2, (picture.height + high) / 2)
        canvas.withClip(outline) { drawBitmap(picture, source, target, brush) }
        if (photo != null) return
        val inset = 24f * density
        val arm = 40f * density
        val round = 18f * density
        for (right in listOf(false, true)) for (bottom in listOf(false, true)) {
            val x = if (right) width - inset else inset
            val y = if (bottom) height - inset else inset
            val sx = if (right) -1 else 1
            val sy = if (bottom) -1 else 1
            outline.reset()
            outline.moveTo(x, y + sy * arm)
            outline.lineTo(x, y + sy * round)
            outline.quadTo(x, y, x + sx * round, y)
            outline.lineTo(x + sx * arm, y)
            canvas.drawPath(outline, corner)
        }
    }
}

/** The hours of rest over the 24 of the day. Two hours that cannot be read, or that are the same, draw no rest. */
internal class RestStrip(context: Context) : Drawing(context) {
    private var rest: Pair<Int, Int>? = null
    private val track = paint(R.color.ring_track)
    private val fill = paint(R.color.tone_violet)
    private val hours = words(R.color.secondary_text, 12f)
    private val box = RectF()

    fun show(from: String, until: String): RestStrip = apply {
        val start = minute(from)
        val end = minute(until)
        rest = if (start == null || end == null || start == end) null else start to end
        invalidate()
    }

    private fun minute(text: String): Int? = HOUR.matchEntire(text.trim())?.let { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }
        ?.takeIf { it < DAY }

    override fun onDraw(canvas: Canvas) {
        val high = 14f * density
        fun bar(from: Int, until: Int, brush: Paint) {
            box.set(width * from / DAY.toFloat(), 0f, width * until / DAY.toFloat(), high)
            canvas.drawRoundRect(box, high / 2f, high / 2f, brush)
        }
        bar(0, DAY, track)
        rest?.let { (from, until) ->
            if (from < until) bar(from, until, fill) else { bar(from, DAY, fill); if (until > 0) bar(0, until, fill) }
        }
        val base = high + hours.textSize * 1.5f
        listOf(0 to Paint.Align.LEFT, 12 to Paint.Align.CENTER, 24 to Paint.Align.RIGHT).forEach { (hour, align) ->
            hours.textAlign = align
            canvas.drawText("%02d:00".format(java.util.Locale.ROOT, hour), width * hour / 24f, base, hours)
        }
    }

    private companion object {
        const val DAY = 1440
        val HOUR = Regex("([0-9]{1,2}):([0-5][0-9])")
    }
}

/** A change around zero: the band in which it is none and the point where it falls, held at the ends when it is larger. */
internal class ChangeTrack(context: Context) : Drawing(context) {
    private var change = 0.0
    private var band = 0.0
    private val track = paint(R.color.ring_track)
    private val still = paint(R.color.ok_border)
    private val dot = paint(R.color.accent)
    private val box = RectF()

    fun show(change: Double, band: Double, color: Int): ChangeTrack = apply {
        this.change = change
        this.band = band
        dot.color = ink(color)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val radius = 8f * density
        val left = radius
        val room = width - 2f * radius
        val middle = height / 2f
        // Four bands from side to side, so the quiet one is seen in the middle with room around it.
        fun x(value: Double) = left + room * (0.5 + value / (band * 4)).coerceIn(0.0, 1.0).toFloat()
        box.set(0f, middle - 3f * density, width.toFloat(), middle + 3f * density)
        canvas.drawRoundRect(box, 3f * density, 3f * density, track)
        box.set(x(-band), middle - 3f * density, x(band), middle + 3f * density)
        canvas.drawRect(box, still)
        canvas.drawCircle(x(change), middle, radius, dot)
    }
}

/** A small screen in the colours of a theme; «Sistema» shows half of each. It carries no figure. */
@SuppressLint("ViewConstructor") // Made in code only.
internal class ThemePicture(context: Context, private val choice: ThemeChoice) : Drawing(context) {
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val path = Path()
    private val half = Path()

    private fun themed(night: Boolean) = context.createConfigurationContext(android.content.res.Configuration(resources.configuration).apply {
        uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
            if (night) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO
    })
    private val light = themed(false)
    private val dark = themed(true)

    override fun onDraw(canvas: Canvas) {
        when (choice) {
            ThemeChoice.LIGHT -> screen(canvas, light)
            ThemeChoice.DARK -> screen(canvas, dark)
            ThemeChoice.SYSTEM -> {
                screen(canvas, dark)
                half.reset()
                half.moveTo(0f, 0f)
                half.lineTo(width.toFloat(), 0f)
                half.lineTo(0f, height.toFloat())
                half.close()
                // The outline is used again by the drawing inside.
                canvas.withClip(half) { screen(this, light) }
            }
        }
    }

    private fun screen(canvas: Canvas, theme: Context) {
        val w = width.toFloat()
        val h = height.toFloat()
        fun block(left: Float, top: Float, right: Float, bottom: Float, radius: Float, color: Int) {
            brush.style = Paint.Style.FILL
            brush.color = theme.getColor(color)
            box.set(w * left, h * top, w * right, h * bottom)
            canvas.drawRoundRect(box, radius * density, radius * density, brush)
        }
        block(0f, 0f, 1f, 1f, 12f, R.color.page_background)
        brush.style = Paint.Style.STROKE
        brush.strokeWidth = 1.5f * density
        brush.color = theme.getColor(R.color.button_border)
        box.inset(density, density)
        canvas.drawRoundRect(box, 12f * density, 12f * density, brush)
        block(0.14f, 0.12f, 0.6f, 0.2f, 3f, R.color.primary_text)
        brush.style = Paint.Style.STROKE
        brush.strokeWidth = 3f * density
        brush.strokeCap = Paint.Cap.ROUND
        brush.color = theme.getColor(R.color.glucose_in)
        path.reset()
        path.moveTo(w * 0.14f, h * 0.46f)
        path.cubicTo(w * 0.35f, h * 0.2f, w * 0.55f, h * 0.62f, w * 0.86f, h * 0.36f)
        canvas.drawPath(path, brush)
        block(0.12f, 0.58f, 0.47f, 0.74f, 5f, R.color.status_background)
        block(0.53f, 0.58f, 0.88f, 0.74f, 5f, R.color.status_background)
        block(0.12f, 0.8f, 0.88f, 0.91f, 5f, R.color.accent)
    }
}
