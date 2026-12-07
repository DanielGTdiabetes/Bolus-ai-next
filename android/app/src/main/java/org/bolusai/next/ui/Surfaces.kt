package org.bolusai.next.ui

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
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

    private fun px(context: Context, dp: Float) = dp * context.resources.displayMetrics.density
}
