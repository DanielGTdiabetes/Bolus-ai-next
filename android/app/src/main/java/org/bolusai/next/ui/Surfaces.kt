package org.bolusai.next.ui

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import org.bolusai.next.R

/**
 * The relief of the kit (ADR 0100): raised cards and buttons with a soft gradient towards the top and an elevation
 * shadow, and the accent button with the gradient and the shadow of its colour. Presentation only: no state, no
 * clinical logic and no text.
 */
internal object Surfaces {
    /** How high each kind of surface sits, in dp. */
    enum class Level(val dp: Float) { BUTTON(2f), CARD(3f), PRIMARY(5f) }

    /**
     * A raised surface of [fill]: the plain surface fades from [R.color.surface_top] at the top. In the dark theme it
     * keeps its border ([R.bool.card_border]), since a shadow hardly shows there.
     */
    fun raised(context: Context, radius: Float, fill: Int = R.color.status_background): GradientDrawable {
        val base = context.getColor(fill)
        val top = if (fill == R.color.status_background) context.getColor(R.color.surface_top) else base
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, base, base)).apply {
            cornerRadius = radius
            if (context.resources.getBoolean(R.bool.card_border)) {
                setStroke(px(context, 1f).toInt(), context.getColor(R.color.status_border))
            }
        }
    }

    /** The filled surface of the one main action of a screen. */
    fun accent(context: Context, radius: Float): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(context.getColor(R.color.accent_top), context.getColor(R.color.accent))).apply {
            cornerRadius = radius
        }

    /** Lifts [view] to [level]; the accent button casts a shadow of its own colour where Android allows it. */
    fun lift(view: View, level: Level) {
        view.elevation = px(view.context, level.dp)
        if (Build.VERSION.SDK_INT >= 28 && level == Level.PRIMARY) {
            val accent = view.context.getColor(R.color.accent)
            view.outlineSpotShadowColor = accent
            view.outlineAmbientShadowColor = accent
        }
    }

    /**
     * ADR 0103: dresses a plain [Button] made by a screen of its own as the kit's raised secondary button: rounded,
     * 52 dp high, accent text, dimmed while disabled. Call it after `isEnabled` is set. Nothing else changes.
     */
    fun button(button: Button, margin: Boolean = true): Button = button.apply {
        val radius = px(context, 14f)
        textSize = 15f
        minHeight = px(context, 52f).toInt()
        minimumHeight = px(context, 52f).toInt()
        stateListAnimator = null
        setPadding(px(context, 16f).toInt(), px(context, 10f).toInt(), px(context, 16f).toInt(), px(context, 10f).toInt())
        setTextColor(context.getColor(R.color.accent))
        background = RippleDrawable(PressFeedback.ripple(context), raised(context, radius), null)
        lift(this, Level.BUTTON)
        alpha = if (isEnabled) 1f else 0.45f
        if (margin) (layoutParams as? LinearLayout.LayoutParams)?.let { it.bottomMargin = px(context, 8f).toInt() }
    }

    /** ADR 0103: the one main action of a screen made on its own: the accent fill, its shadow, bold on-accent text. */
    fun primary(button: Button): Button = button(button).apply {
        setTextColor(context.getColor(R.color.on_accent))
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        background = RippleDrawable(PressFeedback.ripple(context, filled = true), accent(context, px(context, 14f)), null)
        lift(this, Level.PRIMARY)
    }

    /**
     * ADR 0103: dresses a plain [EditText] as the kit's field: a rounded, bordered box of the page colour, 16 sp text and
     * a quiet hint. Its type, hint, text, tag and listeners are those of its screen.
     */
    fun field(field: EditText): EditText = field.apply {
        textSize = 16f
        setTextColor(context.getColor(R.color.primary_text))
        setHintTextColor(context.getColor(R.color.secondary_text))
        minHeight = px(context, 48f).toInt()
        minimumHeight = px(context, 48f).toInt()
        setPadding(px(context, 12f).toInt(), px(context, 10f).toInt(), px(context, 12f).toInt(), px(context, 10f).toInt())
        background = GradientDrawable().apply {
            setColor(context.getColor(R.color.page_background))
            cornerRadius = px(context, 12f)
            setStroke(px(context, 1f).toInt(), context.getColor(R.color.status_border))
        }
        (layoutParams as? LinearLayout.LayoutParams)?.let {
            it.topMargin = px(context, 4f).toInt()
            it.bottomMargin = px(context, 8f).toInt()
        }
    }

    private fun px(context: Context, dp: Float) = dp * context.resources.displayMetrics.density
}
