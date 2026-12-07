package org.bolusai.next.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * The ring of the glucose card of Inicio (ADR 0102): a full track and, over it, the share of the approved validity of
 * the reading still left, drawn clockwise from the top. Decorative: the age is said in words on the card, so the
 * screen reader skips it. Presentation only; whether the reading is current is decided elsewhere.
 */
internal class FreshnessRing(context: Context) : View(context) {
    private var remaining = 0.0
    private val stroke = 6f * resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        strokeCap = Paint.Cap.ROUND
    }
    private val bounds = RectF()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** [remaining] from 0 to 1; [ink] the colour of the arc, the track the same at a quarter of its opacity. */
    fun show(remaining: Double, ink: Int) {
        this.remaining = remaining.coerceIn(0.0, 1.0)
        arc.color = ink
        track.color = (ink and 0x00FFFFFF) or 0x40000000
        tag = "glucose_ring"
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val inset = stroke / 2f
        bounds.set(inset, inset, width - inset, height - inset)
        canvas.drawOval(bounds, track)
        if (remaining > 0.0) canvas.drawArc(bounds, -90f, (360.0 * remaining).toFloat(), false, arc)
    }
}
