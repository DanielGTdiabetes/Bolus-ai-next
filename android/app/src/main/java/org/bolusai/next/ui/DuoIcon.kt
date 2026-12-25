package org.bolusai.next.ui

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ImageView
import org.bolusai.next.R

/**
 * The tones of the two-ink icons (ADR 0126): [style] gives an icon its two inks and [tile] is the colour of the tile
 * behind it, both for the light and the dark theme. Presentation only: a tone groups, it never says a state on its own.
 */
internal enum class DuoTone(val style: Int, val tile: Int) {
    TEAL(R.style.Duo_Teal, R.color.tile_teal),
    VIOLET(R.style.Duo_Violet, R.color.tile_violet),
    AMBER(R.style.Duo_Amber, R.color.tile_amber),
    BLUE(R.style.Duo_Blue, R.color.tile_blue),
    GREEN(R.style.Duo_Green, R.color.tile_green),
    RED(R.style.Duo_Red, R.color.tile_red),
    CARBS(R.style.Duo_Carbs, R.color.tile_carbs),
    /** The open tab only. */
    ORANGE(R.style.Duo_Orange, R.color.tab_pill),
}

/** The two-ink icons of the redesign and their tiles (ADR 0126). Every one is an ornament: the reader skips it. */
internal object DuoIcon {
    fun drawable(context: Context, icon: Int, tone: DuoTone, sizeDp: Int? = null): Drawable {
        val theme = context.resources.newTheme().apply {
            setTo(context.theme)
            applyStyle(tone.style, true)
        }
        return requireNotNull(context.resources.getDrawable(icon, theme)).mutate().apply {
            if (sizeDp != null) (sizeDp * context.resources.displayMetrics.density).toInt().let { setBounds(0, 0, it, it) }
        }
    }

    /** [icon] in the middle of its rounded tile; the caller gives it a square of [sizeDp]. */
    fun tile(context: Context, icon: Int, tone: DuoTone, sizeDp: Int): ImageView = ImageView(context).apply {
        val density = context.resources.displayMetrics.density
        setImageDrawable(drawable(context, icon, tone))
        val inset = (sizeDp * density * 0.23f).toInt()
        setPadding(inset, inset, inset, inset)
        scaleType = ImageView.ScaleType.FIT_CENTER
        background = GradientDrawable().apply {
            setColor(context.getColor(tone.tile))
            cornerRadius = sizeDp * density * 0.31f
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** [icon] without a tile. */
    fun plain(context: Context, icon: Int, tone: DuoTone): ImageView = ImageView(context).apply {
        setImageDrawable(drawable(context, icon, tone))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
}
