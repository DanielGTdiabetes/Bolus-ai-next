package org.bolusai.next.ui

import android.content.Context
import android.os.Build
import android.view.View
import android.widget.LinearLayout
import org.bolusai.next.R

/** The bar of the period and the blocks of the day of «Estadísticas» (ADR 0119). Views only. */
internal class GlucoseStatsDetailViews(private val context: Context, private val kit: FormKit) {
    /** The bar with its legend. The screen reader hears the figures once, from the bar. */
    fun bar(parent: LinearLayout, data: RangeBarData, share: String?) {
        // ADR 0126: the parts around a ring with the time in range inside, and each part on its line under it.
        parent.addView(RangeShareBar(context, ring = true).apply {
            tag = "stats:bar"
            show(data, spoken = true)
            centre(share, "en rango")
        }, LinearLayout.LayoutParams(-1, kit.dp(216)).apply {
            topMargin = kit.dp(8)
            bottomMargin = kit.dp(14)
        })
        kit.views.text(parent, "", "stats:bar:legend", 15f).apply {
            text = RangeBarLegend.of(context, data)
            setLineSpacing(kit.dp(8).toFloat(), 1f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    /** One cell per block, in one column or in two on a wide screen. */
    fun blocks(parent: LinearLayout, figures: StatsFigures) {
        if (figures.blocks.isEmpty()) return
        val box = kit.card(parent, GlucoseStatsDetailText.BLOCKS_TITLE, "stats:blocks")
        figures.blocksNote?.let { kit.views.text(box, it, "stats:blocks:note", 14f, ink = R.color.error_text) }
        val configuration = context.resources.configuration
        // ADR 0126: on an open foldable the card has half of the screen.
        val width = if (WideScreen.of(context)) configuration.screenWidthDp / 2 else configuration.screenWidthDp
        val columns = GlucoseStatsDetailText.columns(width, configuration.fontScale)
        figures.blocks.chunked(columns).forEachIndexed { index, group ->
            if (index > 0) kit.views.divider(box)
            val row = if (columns > 1) kit.columns(box) else null
            group.forEach { block -> cell(row?.let(kit::cell) ?: column(box), block) }
        }
    }

    private fun column(parent: LinearLayout) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        parent.addView(this, LinearLayout.LayoutParams(-1, -2))
    }

    private fun cell(cell: LinearLayout, block: StatsBlockFigures) {
        val tag = "stats:block:${block.key}"
        cell.tag = tag
        kit.views.text(cell, block.title, "$tag:title", 16f, bold = true).apply {
            contentDescription = block.spokenTitle
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        block.lines.forEach { line ->
            kit.views.text(cell, line.text, "$tag:${line.key}", 14f, line.key == "mean", when {
                line.cause -> R.color.error_text
                line.key == "readings" -> R.color.secondary_text
                else -> R.color.primary_text
            }).also { if (line.key == "mean" && !line.cause) kit.views.named(it) }
            // The same figures follow as text, so the small bar is silent.
            if (line.key == "mean") block.bar?.let { addBar(cell, it, "$tag:bar", 12, spoken = false) }
        }
    }

    private fun addBar(parent: LinearLayout, data: RangeBarData, tag: String, heightDp: Int, spoken: Boolean) {
        parent.addView(RangeShareBar(context).apply {
            this.tag = tag
            show(data, spoken)
        }, LinearLayout.LayoutParams(-1, kit.dp(heightDp)).apply {
            topMargin = kit.dp(6)
            bottomMargin = kit.dp(4)
        })
    }
}
