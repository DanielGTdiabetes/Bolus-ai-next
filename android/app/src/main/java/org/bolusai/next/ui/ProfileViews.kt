package org.bolusai.next.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.bolusai.next.R

/**
 * Presentation kit of Settings → Cálculo: cards, name/value rows, buttons and the day bar. Views only: no state, no
 * clinical logic and no text of its own, so every value shown still comes from the screen and its version.
 */
internal class ProfileViews(private val context: Context) {
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    private fun color(id: Int) = context.getColor(id)

    /** A rounded surface that groups one topic. */
    fun card(parent: LinearLayout, tag: String? = null, fill: Int = R.color.status_background): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            this.tag = tag
            setPadding(dp(18), dp(16), dp(18), dp(12))
            // ADR 0126: flat cards with a hairline; a tinted one takes the border of the accent.
            background = if (fill == R.color.status_background) Surfaces.card(context)
                else Surfaces.box(context, fill, R.color.button_border, Surfaces.CARD)
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        }

    fun text(parent: LinearLayout, value: String, tag: String? = null, size: Float = 15f, bold: Boolean = false,
             ink: Int = R.color.primary_text): TextView = TextView(context).apply {
        text = value
        this.tag = tag
        textSize = size
        setTextColor(color(ink))
        if (bold) setTypeface(typeface, Typeface.BOLD)
        // ADR 0100: figures of fixed width, so a figure that changes does not move the rest of the line.
        fontFeatureSettings = "tnum"
        setLineSpacing(dp(2).toFloat(), 1f)
        setPadding(0, dp(3), 0, dp(3))
        parent.addView(this, LinearLayout.LayoutParams(-1, -2))
    }

    fun title(parent: LinearLayout, value: String, tag: String? = null, size: Float = 18f): TextView =
        text(parent, value, tag, size, bold = true).apply {
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }

    /**
     * ADR 0126: a line «Nombre: valor» with its name quiet and its value bold. The text is the same; one without a value,
     * or with a cause in place of it, is left as it is.
     */
    fun named(view: TextView): TextView = view.apply {
        val line = text.toString()
        val cut = line.indexOf(": ")
        if (cut <= 0 || cut + 2 >= line.length || !(line[cut + 2].isDigit())) return@apply
        text = android.text.SpannableString(line).apply {
            setSpan(android.text.style.ForegroundColorSpan(color(R.color.secondary_text)), 0, cut + 1, 0)
            setSpan(android.text.style.StyleSpan(Typeface.BOLD), cut + 2, line.length, 0)
        }
    }

    /** Secondary explanation: small and quiet, never a coloured box. */
    fun help(parent: LinearLayout, value: String, tag: String? = null): TextView =
        text(parent, value, tag, 13f, ink = R.color.secondary_text)

    /** A state the user has to read (status, block, question): tinted box. */
    fun notice(parent: LinearLayout, value: String, tag: String? = null): TextView = text(parent, value, tag).apply {
        setPadding(dp(14), dp(12), dp(14), dp(12))
        setTextColor(color(R.color.non_authoritative_text))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        background = Surfaces.box(context, R.color.non_authoritative_background, R.color.notice_border, 18f)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
    }

    /**
     * Name on the left, value on the right; [tag] is on the value view. Both wrap instead of being cut, so large fonts
     * keep every character.
     */
    fun row(parent: LinearLayout, name: String, value: String, tag: String? = null, strong: Boolean = false): TextView {
        val line = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
            parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        TextView(context).apply {
            text = name
            textSize = 15f
            setTextColor(color(R.color.secondary_text))
            line.addView(this, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(12) })
        }
        return TextView(context).apply {
            text = value
            this.tag = tag
            textSize = 15f
            gravity = Gravity.END
            setTextColor(color(if (strong) R.color.accent else R.color.primary_text))
            setTypeface(typeface, Typeface.BOLD)
            line.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
    }

    fun divider(parent: LinearLayout) {
        parent.addView(View(context).apply { setBackgroundColor(color(R.color.status_border)) },
            LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(4); bottomMargin = dp(4) })
    }

    private enum class Kind { PRIMARY, SECONDARY, DANGER, INLINE }

    private fun button(parent: LinearLayout, value: String, tag: String, enabled: Boolean, kind: Kind,
                       run: () -> Unit) = Button(context).apply {
        text = value
        this.tag = tag
        isAllCaps = false
        isEnabled = enabled
        // ADR 0126: one filled action per screen; the rest on their own surface, and the inline one without any.
        when (kind) {
            Kind.PRIMARY -> Surfaces.primary(this)
            Kind.SECONDARY -> Surfaces.button(this)
            Kind.DANGER -> Surfaces.danger(this)
            Kind.INLINE -> Surfaces.button(this).apply {
                setTextColor(color(R.color.accent))
                background = Surfaces.ripple(context, null, radius = 14f)
            }
        }
        enable(this, enabled)
        setOnClickListener { run() }
        parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
    }

    /** Enables or disables a button and dims it, since the custom backgrounds have no disabled state of their own. */
    fun enable(button: View, enabled: Boolean) {
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else 0.45f
    }

    /** The one main action of a screen. */
    fun primary(parent: LinearLayout, value: String, tag: String, enabled: Boolean, run: () -> Unit): Button =
        button(parent, value, tag, enabled, Kind.PRIMARY, run)

    fun secondary(parent: LinearLayout, value: String, tag: String, enabled: Boolean, run: () -> Unit): Button =
        button(parent, value, tag, enabled, Kind.SECONDARY, run)

    /** ADR 0126: an action that voids or deletes, in red. */
    fun danger(parent: LinearLayout, value: String, tag: String, enabled: Boolean, run: () -> Unit): Button =
        button(parent, value, tag, enabled, Kind.DANGER, run)

    /** Small action inside a card, such as «Cambiar inicio» on a segment. */
    fun inline(parent: LinearLayout, value: String, tag: String, enabled: Boolean, run: () -> Unit): Button =
        button(parent, value, tag, enabled, Kind.INLINE, run).apply {
            minHeight = dp(48)
            minimumHeight = dp(48)
            // No leading inset: the text lines up with the segment row above it.
            setPadding(0, dp(6), dp(16), dp(6))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) }
        }

    fun horizontal(parent: LinearLayout): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        parent.addView(this, LinearLayout.LayoutParams(-1, -2))
    }
}

/**
 * The 24 hours of one parameter as a bar: one block per segment, proportional to its length, with its value when it
 * fits and the hours 0, 6, 12, 18 and 24 underneath. Drawing only; the rows below the bar carry every value as text.
 */
internal class DayBarView(context: Context) : View(context) {
    /** [label] is the value as shown in the rows; null when not configured. */
    data class Block(val startMinute: Int, val endMinute: Int, val label: String?)

    var segments: List<Block> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val barHeight = 34 * density
    private val gap = 2 * density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13 * resources.configuration.fontScale.coerceAtMost(1.3f) * density
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val hours = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11 * resources.configuration.fontScale.coerceAtMost(1.3f) * density
        color = context.getColor(R.color.secondary_text)
    }
    private val box = RectF()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val height = barHeight + gap * 3 + hours.textSize + 4 * density
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), height.toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val width = width.toFloat()
        val configured = context.getColor(R.color.accent_surface)
        val missing = context.getColor(R.color.non_authoritative_background)
        segments.forEachIndexed { index, block ->
            val left = width * block.startMinute / DAY + if (index == 0) 0f else gap / 2
            val right = width * block.endMinute / DAY - if (index == segments.lastIndex) 0f else gap / 2
            box.set(left, 0f, right, barHeight)
            fill.color = if (block.label == null) missing else configured
            canvas.drawRoundRect(box, 6 * density, 6 * density, fill)
            val text = block.label ?: "—"
            ink.color = context.getColor(if (block.label == null) R.color.non_authoritative_text else R.color.primary_text)
            if (ink.measureText(text) + 6 * density <= right - left) {
                canvas.drawText(text, (left + right) / 2, barHeight / 2 - (ink.ascent() + ink.descent()) / 2, ink)
            }
        }
        val baseline = barHeight + gap * 2 - hours.ascent()
        listOf(0, 6, 12, 18, 24).forEach { hour ->
            val label = "$hour"
            val x = (width * hour / 24f - hours.measureText(label) / 2).coerceIn(0f, width - hours.measureText(label))
            canvas.drawText(label, x, baseline, hours)
        }
    }

    private companion object { const val DAY = 1440f }
}
