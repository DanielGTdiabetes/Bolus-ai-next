package org.bolusai.next.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import org.bolusai.next.R

/**
 * The surfaces of the redesign of December 2026 (ADR 0126): flat cards with a hairline, large rounded buttons, fields,
 * and the on/off switch. Presentation only: no state, no clinical logic and no text.
 */
internal object Surfaces {
    /** Corner radii in dp. */
    const val CARD = 22f
    const val BUTTON = 20f
    const val FIELD = 16f

    /** Heights in dp of the one main action of a screen and of the rest of its buttons. */
    const val PRIMARY_HEIGHT = 60f
    const val SECONDARY_HEIGHT = 50f

    /** A rounded box of [fill] with an optional hairline of [border], dashed when [dashed]. */
    fun box(context: Context, fill: Int, border: Int?, radius: Float, dashed: Boolean = false,
            strokeDp: Float = 1f): GradientDrawable = GradientDrawable().apply {
        setColor(context.getColor(fill))
        cornerRadius = px(context, radius)
        if (border != null) {
            val stroke = maxOf(1, px(context, strokeDp).toInt())
            if (dashed) setStroke(stroke, context.getColor(border), px(context, 5f), px(context, 4f))
            else setStroke(stroke, context.getColor(border))
        }
    }

    /** The plain card. */
    fun card(context: Context, radius: Float = CARD): GradientDrawable =
        box(context, R.color.status_background, R.color.status_border, radius)

    /** The filled surface of the one main action of a screen. */
    fun accent(context: Context, radius: Float = BUTTON): GradientDrawable = box(context, R.color.accent, null, radius)

    /** The surface of every other button. */
    fun secondary(context: Context, radius: Float = BUTTON): GradientDrawable =
        box(context, R.color.button_surface, R.color.button_border, radius)

    /** The surface of a button that voids or deletes. */
    fun danger(context: Context, radius: Float = BUTTON): GradientDrawable =
        box(context, R.color.danger_surface, R.color.danger_border, radius)

    fun ripple(context: Context, surface: Drawable?, filled: Boolean = false, radius: Float = BUTTON): RippleDrawable =
        RippleDrawable(PressFeedback.ripple(context, filled), surface,
            if (surface == null) box(context, R.color.status_background, null, radius) else null)

    /**
     * ADR 0103: dresses a plain [Button] made by a screen of its own as the kit's secondary button, dimmed while
     * disabled. Call it after `isEnabled` is set. Nothing else changes.
     */
    fun button(button: Button, margin: Boolean = true): Button = button.apply {
        textSize = 15f
        minHeight = px(context, SECONDARY_HEIGHT).toInt()
        minimumHeight = px(context, SECONDARY_HEIGHT).toInt()
        stateListAnimator = null
        elevation = 0f
        setPadding(px(context, 14f).toInt(), px(context, 10f).toInt(), px(context, 14f).toInt(), px(context, 10f).toInt())
        setTextColor(context.getColor(R.color.primary_text))
        setTypeface(typeface, Typeface.BOLD)
        background = ripple(context, secondary(context))
        alpha = if (isEnabled) 1f else 0.45f
        if (margin) (layoutParams as? LinearLayout.LayoutParams)?.let { it.bottomMargin = px(context, 10f).toInt() }
    }

    /** ADR 0103: the one main action of a screen made on its own: the accent fill and bold on-accent text. */
    fun primary(button: Button): Button = button(button).apply {
        textSize = 18f
        minHeight = px(context, PRIMARY_HEIGHT).toInt()
        minimumHeight = px(context, PRIMARY_HEIGHT).toInt()
        setTextColor(context.getColor(R.color.on_accent))
        background = ripple(context, accent(context), filled = true)
    }

    /** ADR 0126: a button that voids or deletes, in red; its words still say what it does. */
    fun danger(button: Button): Button = button(button).apply {
        setTextColor(context.getColor(R.color.danger_text))
        background = ripple(context, danger(context))
    }

    /**
     * ADR 0103: dresses a plain [EditText] as the kit's field: a rounded, bordered box, 17 sp text and a quiet hint.
     * Its type, hint, text, tag and listeners are those of its screen.
     */
    fun field(field: EditText): EditText = field.apply {
        textSize = 17f
        setTextColor(context.getColor(R.color.primary_text))
        setHintTextColor(context.getColor(R.color.secondary_text))
        minHeight = px(context, 52f).toInt()
        minimumHeight = px(context, 52f).toInt()
        setPadding(px(context, 14f).toInt(), px(context, 10f).toInt(), px(context, 14f).toInt(), px(context, 10f).toInt())
        background = box(context, R.color.field_background, R.color.button_border, FIELD)
        (layoutParams as? LinearLayout.LayoutParams)?.let {
            it.topMargin = px(context, 4f).toInt()
            it.bottomMargin = px(context, 10f).toInt()
        }
    }

    /**
     * ADR 0126: a [CheckBox] drawn as a switch at the end of its line. It is the same control, with the same text, tag,
     * state and listeners; only its mark changes.
     */
    fun switch(box: CheckBox): CheckBox = box.apply {
        buttonDrawable = null
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, switchMark(context), null)
        compoundDrawablePadding = px(context, 14f).toInt()
        gravity = Gravity.CENTER_VERTICAL
        minHeight = px(context, 52f).toInt()
        minimumHeight = px(context, 52f).toInt()
        setPadding(0, px(context, 6f).toInt(), 0, px(context, 6f).toInt())
        textSize = 15f
        setTextColor(context.getColor(R.color.primary_text))
        background = ripple(context, null, radius = 12f)
        (layoutParams as? LinearLayout.LayoutParams)?.width = LinearLayout.LayoutParams.MATCH_PARENT
    }

    /** ADR 0126: a [RadioButton] as a full row with the accent mark; the same control otherwise. */
    fun radio(button: RadioButton): RadioButton = button.apply {
        buttonTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(context.getColor(R.color.accent), context.getColor(R.color.secondary_text)))
        textSize = 15f
        setTextColor(context.getColor(R.color.primary_text))
        minHeight = px(context, 48f).toInt()
        minimumHeight = px(context, 48f).toInt()
        setPadding(px(context, 8f).toInt(), 0, 0, 0)
    }

    private fun switchMark(context: Context): Drawable {
        fun mark(track: Int, knob: Int, end: Boolean): Drawable {
            val back = GradientDrawable().apply { setColor(context.getColor(track)); cornerRadius = px(context, 16f) }
            val ball = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(context.getColor(knob)) }
            return LayerDrawable(arrayOf(back, ball)).apply {
                setLayerSize(0, px(context, 54f).toInt(), px(context, 32f).toInt())
                setLayerSize(1, px(context, 24f).toInt(), px(context, 24f).toInt())
                setLayerGravity(1, Gravity.CENTER_VERTICAL or if (end) Gravity.END else Gravity.START)
                setLayerInset(1, px(context, 4f).toInt(), 0, px(context, 4f).toInt(), 0)
            }
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), mark(R.color.switch_on, R.color.switch_knob, true))
            addState(intArrayOf(), mark(R.color.switch_off, R.color.switch_knob_off, false))
        }
    }

    fun px(context: Context, dp: Float) = dp * context.resources.displayMetrics.density
}
