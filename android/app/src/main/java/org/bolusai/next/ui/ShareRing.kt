package org.bolusai.next.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * The ring of the glucose card of Inicio (ADR 0102): a full track and, over it, a share drawn clockwise from the top.
 * ADR 0106: the share is the time in range of the last 24 h, said in words under it, so the screen reader skips the
 * drawing. Presentation only; nothing is computed here.
 */
internal class ShareRing(context: Context) : View(context) {
    private var share = 0.0
    private val stroke = 6f * resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        strokeCap = Paint.Cap.ROUND
    }
    private val bounds = RectF()
    /** ADR 0103: the sensor arrow of the same reading in the middle of the ring, or null without a direction. */
    private var arrow: String? = null
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 26f * resources.displayMetrics.scaledDensity
        isFakeBoldText = true
        runCatching { typeface = resources.getFont(org.bolusai.next.R.font.inter) }
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /**
     * [share] from 0 to 1; [ink] the colour of the arc, the track the same at a quarter of its opacity; [arrowInk] the
     * colour of the arrow, which is the one of the reading and not of the share.
     */
    fun show(share: Double, ink: Int, arrow: String? = null, arrowInk: Int = ink) {
        this.share = share.coerceIn(0.0, 1.0)
        this.arrow = arrow
        arrowPaint.color = arrowInk
        arc.color = ink
        track.color = (ink and 0x00FFFFFF) or 0x40000000
        tag = "glucose_ring"
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val inset = stroke / 2f
        bounds.set(inset, inset, width - inset, height - inset)
        canvas.drawOval(bounds, track)
        if (share > 0.0) canvas.drawArc(bounds, -90f, (360.0 * share).toFloat(), false, arc)
        arrow?.let { canvas.drawText(it, width / 2f, height / 2f - (arrowPaint.ascent() + arrowPaint.descent()) / 2f, arrowPaint) }
    }
}
