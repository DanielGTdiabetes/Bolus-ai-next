package org.bolusai.next.ui

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.bolusai.next.R
import kotlin.math.min

/**
 * The pieces the screens of the redesign share (ADR 0126): the tile with its row, the large figure, the coloured box and
 * the picture of a pen. Views only: every text and figure comes from the screen.
 */
internal class Pieces(private val context: Context) {
    private val views = ProfileViews(context)
    fun dp(value: Int) = views.dp(value)
    private fun color(id: Int) = context.getColor(id)

    /** Large fonts: cards that share a row go one under the other. */
    val stacks: Boolean get() = context.resources.configuration.fontScale > 1.3f

    /**
     * A row with its tile, its [title] and what goes under it. [end] is a chevron, a figure or nothing. The texts are
     * read as they are; the tile and the chevron are ornaments.
     */
    fun row(parent: LinearLayout, icon: Int, tone: DuoTone, title: String, detail: String?, tileDp: Int = 48,
            titleTag: String? = null, detailTag: String? = null): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
            parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        row.addView(DuoIcon.tile(context, icon, tone, tileDp),
            LinearLayout.LayoutParams(dp(tileDp), dp(tileDp)).apply { marginEnd = dp(14) })
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = WORDS
            row.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
        views.text(words, title, titleTag, 16f, bold = true).setPadding(0, 0, 0, 0)
        detail?.let { views.text(words, it, detailTag, 13f, ink = R.color.secondary_text).setPadding(0, dp(2), 0, 0) }
        return row
    }

    fun chevron(row: LinearLayout) {
        row.addView(ImageView(context).apply {
            setImageDrawable(requireNotNull(context.getDrawable(R.drawable.ic_chevron)).mutate().apply {
                setTint(color(R.color.secondary_text))
            })
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(8) })
    }

    /** A tinted card for a state that has to be read: [fill] and [border] go with the words, never on their own. */
    fun tinted(parent: LinearLayout, fill: Int, border: Int, tag: String? = null, dashed: Boolean = false): LinearLayout =
        views.card(parent, tag).apply { background = Surfaces.box(context, fill, border, Surfaces.CARD, dashed) }

    /** Cells that share the width, or one under the other with large fonts. */
    fun cells(parent: LinearLayout): LinearLayout = LinearLayout(context).apply {
        orientation = if (stacks) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        parent.addView(this, LinearLayout.LayoutParams(-1, -2))
    }

    /** The place of one card inside [cells]. */
    fun cell(row: LinearLayout, first: Boolean, gapDp: Int = 12): LinearLayout.LayoutParams =
        if (row.orientation == LinearLayout.VERTICAL) LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(gapDp) }
        else LinearLayout.LayoutParams(0, -1, 1f).apply { if (!first) marginStart = dp(gapDp); bottomMargin = dp(14) }

    /** A figure over its name, centred: three of these make the summary row of a screen. */
    fun stat(row: LinearLayout, value: String, name: String, ink: Int = R.color.primary_text, valueTag: String? = null,
             nameTag: String? = null): LinearLayout {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            row.addView(this, if (row.orientation == LinearLayout.VERTICAL) LinearLayout.LayoutParams(-1, -2)
                else LinearLayout.LayoutParams(0, -2, 1f))
        }
        views.text(box, value, valueTag, 20f, bold = true, ink = ink).gravity = Gravity.CENTER
        views.text(box, name, nameTag, 13f, ink = R.color.secondary_text).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(4))
        }
        return box
    }

    fun pen(parent: LinearLayout, dose: String?, basal: Boolean, wide: Boolean = true, tight: Boolean = false): PenPicture =
        PenPicture(context, basal, tight).show(dose).also {
        parent.addView(it, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(4)
            // From edge to edge of the page, whose side margins are 20 dp.
            if (wide) { marginStart = -dp(20); marginEnd = -dp(20) }
        })
    }

    fun drawing(parent: LinearLayout, view: View, heightDp: Int, bottomDp: Int = 8): View = view.also {
        parent.addView(it, LinearLayout.LayoutParams(-1, dp(heightDp)).apply { bottomMargin = dp(bottomDp) })
    }

    companion object {
        /** The column of texts of a [row], where a screen adds its own lines. */
        const val WORDS = "piece:words"

        fun words(row: LinearLayout): LinearLayout = row.findViewWithTag(WORDS)

        /**
         * Dresses [view] as a large figure: its digits at [figureSp] and its unit at [unitSp]. The text stays the same,
         * so it is read and compared as before. The size grows with the system font only up to where a phone holds it.
         */
        fun figure(view: TextView, figureSp: Float, unitSp: Float, unitInk: Int = R.color.secondary_text) {
            val text = view.text.toString()
            val end = FIGURE.find(text)?.range?.last?.plus(1) ?: return
            val metrics = view.resources.displayMetrics
            val scale = metrics.density * min(view.resources.configuration.fontScale, 1.25f)
            view.setTypeface(view.typeface, Typeface.BOLD)
            view.letterSpacing = if (figureSp >= 40f) -0.04f else -0.02f
            view.setLineSpacing(0f, 1f)
            view.text = SpannableString(text).apply {
                setSpan(AbsoluteSizeSpan((figureSp * scale).toInt()), 0, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (end < text.length) {
                    setSpan(AbsoluteSizeSpan((unitSp * scale).toInt()), end, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(ForegroundColorSpan(view.context.getColor(unitInk)), end, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }

        private val FIGURE = Regex("^[-−+]?[0-9][0-9.,]*")
    }
}
