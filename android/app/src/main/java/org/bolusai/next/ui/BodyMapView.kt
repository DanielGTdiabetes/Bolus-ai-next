package org.bolusai.next.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import org.bolusai.injection.InjectionSite
import org.bolusai.injection.InjectionZones
import org.bolusai.injection.InsulinKind
import org.bolusai.next.R
import kotlin.math.hypot

/** Where one point is drawn, as fractions 0..1 of the square picture. */
internal data class MapSpot(val siteId: String, val x: Float, val y: Float)

/** How a point is drawn: bolus_ai's colours for the last site (red), the suggestion (green) and the choice (blue). */
internal enum class SpotMark { PLAIN, LAST, NEXT, CHOSEN }

/**
 * Geometry of the body map pictures (ADR 0050). The pictures are bolus_ai's own (`frontend/public/body_abdomen.png`
 * and `body_legs.png`, 682×1024) shown, as there, as the centred square of the picture. The points keep bolus_ai's ids,
 * order and sides, but they are placed inside the area each one names: the abdomen rows go between the ribs and the
 * waistband and the inner points keep away from the navel, and the glute points sit on the upper outer buttock. The thigh
 * points stay on the side of the thigh, as in bolus_ai, where the owner injects, just inside the outline so the whole
 * point is on the skin. In bolus_ai the top abdomen row fell on the ribs. This is a
 * drawing, not a clinical rule: the rotation and the sites themselves are the shared module's.
 */
internal object BodyMapGeometry {
    /** Size of bolus_ai's pictures, in pixels; the square shown is the centred [WIDTH]×[WIDTH] crop. */
    const val WIDTH = 682
    const val HEIGHT = 1024
    val CROP_TOP = (HEIGHT - WIDTH) / 2

    /** Pixel positions in the square crop, measured on the pictures. Point 1 is the closest to the midline. */
    private const val MIDLINE = 341f
    private val ABDOMEN_OFFSETS = listOf(65f, 105f, 145f)
    private val ABDOMEN_ROWS = mapOf("top" to 370f, "mid" to 445f, "bot" to 520f)
    private val LEGS = mapOf(
        "glute_left" to (175f to 215f),
        "glute_right" to (505f to 215f),
        // On the side of the thigh, where the owner injects, at bolus_ai's height, just inside the outline.
        "leg_left" to (107f to 409f),
        "leg_right" to (575f to 409f),
    )

    fun picture(kind: InsulinKind) = when (kind) {
        InsulinKind.RAPID -> R.drawable.body_abdomen
        InsulinKind.BASAL -> R.drawable.body_legs
    }

    /**
     * The spots of [kind]. The abdomen is seen from the front, so the user's left («_l_») is on the right of the
     * picture, as bolus_ai's «IZQ» label; the legs are seen from behind, so their left is on the left.
     */
    fun spots(kind: InsulinKind): List<MapSpot> = InjectionZones.of(kind).flatMap { zone ->
        (1..zone.points).map { point ->
            val id = InjectionSite(zone.id, point).id
            val (x, y) = when (kind) {
                InsulinKind.RAPID -> {
                    val offset = ABDOMEN_OFFSETS[point - 1]
                    val row = ABDOMEN_ROWS.getValue(zone.id.substringAfterLast('_'))
                    (if ("_l_" in zone.id) MIDLINE + offset else MIDLINE - offset) to row
                }
                InsulinKind.BASAL -> LEGS.getValue(zone.id)
            }
            MapSpot(id, x / WIDTH, y / WIDTH)
        }
    }

    fun mark(siteId: String, last: String?, next: String?, chosen: String?) = when (siteId) {
        chosen -> SpotMark.CHOSEN
        next -> SpotMark.NEXT
        last -> SpotMark.LAST
        else -> SpotMark.PLAIN
    }

    /** The spot under a touch at ([x], [y]) in fractions, if one is within [reach]; the closest wins. */
    fun hit(spots: List<MapSpot>, x: Float, y: Float, reach: Float): MapSpot? =
        spots.map { it to hypot(it.x - x, it.y - y) }.filter { it.second <= reach }.minByOrNull { it.second }?.first
}

/**
 * The picture with its points (ADR 0050). Drawn from the full-resolution picture with filtering, the points as vectors,
 * so it is as sharp as the screen allows. Touching a point chooses it; the buttons below stay as the accessible way.
 */
@SuppressLint("ViewConstructor")
internal class BodyMapView(
    context: Context,
    private val kind: InsulinKind,
    private val last: String?,
    private val next: String?,
    private val chosen: String?,
    private val choose: ((String) -> Unit)?,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val spots = BodyMapGeometry.spots(kind)
    private val picture: Bitmap? = BitmapFactory.decodeResource(resources, BodyMapGeometry.picture(kind),
        BitmapFactory.Options().apply { inScaled = false })
    private val source = Rect(0, BodyMapGeometry.CROP_TOP, BodyMapGeometry.WIDTH, BodyMapGeometry.CROP_TOP + BodyMapGeometry.WIDTH)
    private val target = RectF()
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    init {
        contentDescription = SiteText.mapDescription(kind, last, next, chosen)
        isClickable = choose != null
        // ADR 0126: a white card with the picture inside, in both themes.
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = Surfaces.CARD * density
        }
        clipToOutline = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val side = minOf(width, (MAX_SIDE_DP * density).toInt())
        setMeasuredDimension(width, side)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val side = height.toFloat()
        val left = (width - side) / 2f
        target.set(left, 0f, left + side, side)
        picture?.let { canvas.drawBitmap(it, source, target, bitmapPaint) }
        val unit = side / 100f
        text.textSize = 4f * unit
        text.color = LABEL
        if (kind == InsulinKind.RAPID) {
            // bolus_ai: the user's sides, «DER» on the left of the picture and «IZQ» on the right.
            canvas.drawText("DER", left + 8f * unit, 10f * unit, text)
            canvas.drawText("IZQ", left + 92f * unit, 10f * unit, text)
        }
        spots.forEach { spot ->
            val cx = left + spot.x * side
            val cy = spot.y * side
            val mark = BodyMapGeometry.mark(spot.siteId, last, next, chosen)
            val base = if (kind == InsulinKind.RAPID) 2.5f else 3f
            val radius = unit * when (mark) {
                SpotMark.CHOSEN -> if (kind == InsulinKind.RAPID) 4f else 5f
                SpotMark.NEXT -> 3f
                else -> base
            }
            fill.color = when (mark) {
                SpotMark.PLAIN -> PLAIN_FILL
                SpotMark.LAST -> LAST_FILL
                SpotMark.NEXT -> NEXT_FILL
                SpotMark.CHOSEN -> CHOSEN_FILL
            }
            stroke.color = when (mark) {
                SpotMark.PLAIN -> PLAIN_STROKE
                SpotMark.LAST -> LAST_STROKE
                SpotMark.NEXT -> NEXT_STROKE
                SpotMark.CHOSEN -> CHOSEN_STROKE
            }
            stroke.strokeWidth = unit * if (mark == SpotMark.PLAIN && kind == InsulinKind.RAPID) 0.5f else 1f
            canvas.drawCircle(cx, cy, radius, fill)
            canvas.drawCircle(cx, cy, radius, stroke)
            if (mark == SpotMark.NEXT) {
                stroke.strokeWidth = unit * 0.5f
                canvas.drawCircle(cx, cy, unit * 6f, stroke)
            }
            if (mark == SpotMark.CHOSEN && kind == InsulinKind.RAPID) {
                text.color = Color.WHITE
                text.textSize = 3f * unit
                canvas.drawText(spot.siteId.substringAfter(':'), cx, cy + unit, text)
                text.textSize = 4f * unit
                text.color = LABEL
            }
        }
        pills(canvas)
    }

    private val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PILL }

    /** What the colours mean, at the foot of the picture, only for the points it shows. */
    private fun pills(canvas: Canvas) {
        fun draw(name: String, dot: Int, end: Boolean) {
            text.textSize = 13f * density * resources.configuration.fontScale.coerceAtMost(1.3f)
            val wide = text.measureText(name) + 34f * density
            val high = text.textSize + 16f * density
            val left = if (end) width - wide - 12f * density else 12f * density
            val top = height - high - 12f * density
            canvas.drawRoundRect(left, top, left + wide, top + high, high / 2f, high / 2f, pill)
            fill.color = dot
            canvas.drawCircle(left + 15f * density, top + high / 2f, 5f * density, fill)
            text.color = Color.WHITE
            canvas.drawText(name, left + 24f * density + text.measureText(name) / 2f,
                top + high / 2f - (text.ascent() + text.descent()) / 2f, text)
        }
        if (last != null) draw("Último", LAST_STROKE, end = false)
        if (chosen != null) draw("Pincha aquí", CHOSEN_DOT, end = true)
        else if (next != null) draw("Sugerido", NEXT_FILL, end = true)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val choose = choose ?: return false
        if (event.action == MotionEvent.ACTION_UP) {
            val side = height.toFloat()
            val left = (width - side) / 2f
            BodyMapGeometry.hit(spots, (event.x - left) / side, event.y / side, REACH)?.let {
                performClick()
                choose(it.siteId)
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private companion object {
        /** Largest side of the picture on screen, in dp; bolus_ai shows it at 300 px. Presentation constant. */
        const val MAX_SIDE_DP = 360
        /** How far from a point a touch still chooses it, as a fraction of the side (bolus_ai's 6 of 100). */
        const val REACH = 0.06f
        val LABEL = 0xFF94A3B8.toInt()
        val PLAIN_FILL = Color.argb(128, 255, 255, 255)
        val PLAIN_STROKE = 0xFF94A3B8.toInt()
        val LAST_FILL = 0xFFFECACA.toInt()
        val LAST_STROKE = 0xFFEF4444.toInt()
        val NEXT_FILL = 0xFFBBF7D0.toInt()
        val NEXT_STROKE = 0xFF16A34A.toInt()
        val CHOSEN_FILL = Color.argb(230, 37, 99, 235)
        val PILL = 0xF20B1220.toInt()
        val CHOSEN_DOT = 0xFF7AA7FF.toInt()
        val CHOSEN_STROKE = 0xFF1E40AF.toInt()
    }
}
