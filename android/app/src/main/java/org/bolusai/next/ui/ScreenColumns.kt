package org.bolusai.next.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.isGone
import androidx.core.view.isNotEmpty
import kotlin.math.max

/**
 * The content of a screen. In one column it is the vertical [LinearLayout] it extends. ADR 0126: with an open foldable
 * the same cards, in the same order and with the same tags, are placed in two columns: a screen says with [startRight]
 * which card opens the right one, and one that says nothing is split where both columns end closest. Placement only: no
 * card is made, repeated or left out here, so folding the phone changes nothing of what is written or calculated.
 */
internal class ScreenColumns @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {
    /** Set for each screen before it is composed; «Más» stays in one column with four tiles to a row. */
    var twoColumns: Boolean = false
        set(value) {
            if (field != value) { field = value; requestLayout() }
        }
    private var right = NONE
    /** The split worked out for the cards of now; it stays while they are the same, so opening a fold moves none across. */
    private var balanced = NONE
    private val gap = (20 * resources.displayMetrics.density).toInt()

    /** The next card opens the right column. The first call of a screen wins. */
    fun startRight() { if (right == NONE && isNotEmpty()) right = childCount }

    override fun removeAllViews() {
        right = NONE
        super.removeAllViews()
    }

    override fun onViewAdded(child: View?) {
        super.onViewAdded(child)
        balanced = NONE
    }

    override fun onViewRemoved(child: View?) {
        super.onViewRemoved(child)
        balanced = NONE
    }

    private fun shown(): List<Int> = (0 until childCount).filterNot { getChildAt(it).isGone }

    /** Two cards in view or more make two columns; a single one keeps the whole width. */
    private fun split(): Boolean = twoColumns && shown().size > 1

    /** A card that reaches the edges of the phone keeps to its column here. */
    private fun side(margin: Int) = max(margin, 0)

    private fun params(view: View) = view.layoutParams as LayoutParams

    private fun tall(view: View): Int = params(view).let { view.measuredHeight + it.topMargin + it.bottomMargin }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!split()) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val column = MeasureSpec.makeMeasureSpec((width - paddingLeft - paddingRight - gap) / 2, MeasureSpec.EXACTLY)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        shown().map(::getChildAt).forEach { child ->
            val at = params(child)
            child.measure(getChildMeasureSpec(column, side(at.leftMargin) + side(at.rightMargin), at.width),
                getChildMeasureSpec(free, 0, at.height))
        }
        val first = firstRight()
        val (left, rest) = shown().partition { it < first }
        val height = max(left.sumOf { tall(getChildAt(it)) }, rest.sumOf { tall(getChildAt(it)) }) + paddingTop + paddingBottom
        setMeasuredDimension(width, resolveSize(max(height, suggestedMinimumHeight), heightMeasureSpec))
    }

    private fun firstRight(): Int {
        if (right in 1 until childCount) return right
        if (balanced == NONE) {
            val heights = (0 until childCount).map { index -> getChildAt(index).let { if (it.isGone) 0 else tall(it) } }
            balanced = ColumnSplit.of(heights)
        }
        return balanced
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (!split()) return super.onLayout(changed, l, t, r, b)
        val column = (r - l - paddingLeft - paddingRight - gap) / 2
        val first = firstRight()
        var left = paddingTop
        var other = paddingTop
        shown().forEach { index ->
            val child = getChildAt(index)
            val at = params(child)
            val onLeft = index < first
            val start = (if (onLeft) paddingLeft else paddingLeft + column + gap) + side(at.leftMargin)
            val top = (if (onLeft) left else other) + at.topMargin
            child.layout(start, top, start + child.measuredWidth, top + child.measuredHeight)
            val end = top + child.measuredHeight + at.bottomMargin
            if (onLeft) left = end else other = end
        }
    }

    private companion object { const val NONE = -1 }
}

/** Where a list of cards is cut in two, in order, so that the taller column is as short as it can be. */
internal object ColumnSplit {
    fun of(heights: List<Int>): Int {
        val total = heights.sum()
        var best = 1
        var tallest = Int.MAX_VALUE
        var left = 0
        for (index in 1 until heights.size) {
            left += heights[index - 1]
            val taller = max(left, total - left)
            if (taller < tallest) { tallest = taller; best = index }
        }
        return best
    }
}

/** The next card of this screen opens its right column when there are two; in one column it says nothing. */
internal fun LinearLayout.startRight() { (this as? ScreenColumns)?.startRight() }

/** From this width the phone is an open foldable: the tabs at the left and two columns (ADR 0126). */
internal object WideScreen {
    private const val FROM_DP = 600
    fun of(context: Context): Boolean = context.resources.configuration.screenWidthDp >= FROM_DP
}
