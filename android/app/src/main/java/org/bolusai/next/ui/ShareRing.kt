package org.bolusai.next.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import org.bolusai.engine.candidate.SensorTrend
import org.bolusai.next.R

/**
 * The ring next to the glucose of Inicio (ADR 0102): a full track and, over it, a share drawn clockwise from the top.
 * ADR 0106: the share is the time in range of the last 24 h, said in words under it, so the screen reader skips the
 * drawing. Presentation only; nothing is computed here.
 */
internal class ShareRing(context: Context) : View(context) {
    private var share = 0.0
    private val stroke = 11f * resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        strokeCap = Paint.Cap.ROUND
    }
    private val bounds = RectF()
    /** ADR 0103: the sensor arrow of the same reading in the middle of the ring, or null without a direction. */
    private var arrow: SensorTrend? = null
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** [share] from 0 to 1; [ink] the colour of the arc and the arrow, the track the quiet one of the kit. */
    fun show(share: Double, ink: Int, arrow: SensorTrend? = null) {
        this.share = share.coerceIn(0.0, 1.0)
        this.arrow = arrow
        arrowPaint.color = ink
        arc.color = ink
        track.color = context.getColor(R.color.ring_track)
        tag = "glucose_ring"
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val inset = stroke / 2f
        bounds.set(inset, inset, width - inset, height - inset)
        canvas.drawOval(bounds, track)
        if (share > 0.0) canvas.drawArc(bounds, -90f, (360.0 * share).toFloat(), false, arc)
        arrow?.let { TrendArrows.draw(canvas, it, width / 2f, height / 2f, width * 0.36f, arrowPaint) }
    }
}
