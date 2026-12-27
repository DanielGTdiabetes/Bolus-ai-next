package org.bolusai.next.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.widget.LinearLayout
import org.bolusai.next.R
import org.bolusai.next.status.StorageKind
import org.bolusai.next.status.StorageUse
import java.math.BigDecimal
import java.math.RoundingMode

/** Spanish texts of «Espacio en el teléfono» (ADR 0131). Pure. */
internal object StorageText {
    const val TITLE = "Espacio en el teléfono"
    const val MEASURING = "Midiendo…"
    const val UNREADABLE = "No se ha podido medir."

    fun name(kind: StorageKind): String = when (kind) {
        StorageKind.GLUCOSE -> "Glucosa"
        StorageKind.INSULIN -> "Insulina"
        StorageKind.MEALS -> "Comidas"
        StorageKind.REST -> "Resto de la app"
    }

    /** Decimal megabytes, as Android gives them; one decimal below 10, and gigabytes from 1000 MB. */
    fun size(bytes: Long): String {
        val mb = BigDecimal(bytes).movePointLeft(6)
        fun rounded(value: BigDecimal): String {
            val one = value.setScale(1, RoundingMode.HALF_UP)
            return (if (one >= BigDecimal.TEN) value.setScale(0, RoundingMode.HALF_UP) else one).toPlainString()
                .removeSuffix(".0").replace('.', ',')
        }
        return when {
            bytes <= 0L -> "0 MB"
            mb < BigDecimal("0.05") -> "menos de 0,1 MB"
            mb < BigDecimal("999.5") -> "${rounded(mb)} MB"
            else -> "${rounded(mb.movePointLeft(3))} GB"
        }
    }

    fun free(use: StorageUse): String = "${size(use.freeBytes)} libres"
}

/** The parts of the space in one bar, in the order of [StorageKind]. Every figure is also text under it. */
@SuppressLint("ViewConstructor") // Made in code only.
internal class StorageBar(context: Context, private val use: StorageUse) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onDraw(canvas: Canvas) {
        val gap = 2f * density
        // In KB, so that years of data fit the counts of the layout; a part with something in it is always seen.
        val sizes = StorageKind.entries.map { kind ->
            use.bytes.getValue(kind).let { if (it <= 0L) 0 else (it / 1_000).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt() }
        }
        var left = 0f
        RangeBarLayout.widths(sizes, width.toFloat(), gap, 6f * density).forEachIndexed { index, part ->
            if (part <= 0f) return@forEachIndexed
            paint.color = context.getColor(ink(StorageKind.entries[index]))
            val radius = minOf(6f * density, part / 2f)
            canvas.drawRoundRect(left, 0f, left + part, height.toFloat(), radius, radius, paint)
            left += part + gap
        }
    }

    companion object {
        fun ink(kind: StorageKind): Int = when (kind) {
            StorageKind.GLUCOSE -> R.color.duo_teal_light
            StorageKind.INSULIN -> R.color.duo_blue_light
            StorageKind.MEALS -> R.color.duo_carbs_light
            StorageKind.REST -> R.color.secondary_text
        }
    }
}

/** «Espacio en el teléfono» of Ajustes → Datos (ADR 0131): what the data take, by kind. It only shows. */
internal class StorageCard(private val context: Context, private val content: LinearLayout, private val measured: Boolean,
                           private val use: StorageUse?) {
    fun render() {
        val views = ProfileViews(context)
        val pieces = Pieces(context)
        val box = views.card(content, "storage")
        pieces.row(box, R.drawable.ic_chart, DuoTone.BLUE, StorageText.TITLE, use?.let(StorageText::free), 48, detailTag = "storage:free")
        if (use == null) {
            if (measured) views.notice(box, StorageText.UNREADABLE, "storage:state") else views.help(box, StorageText.MEASURING, "storage:state")
            return
        }
        views.text(box, StorageText.size(use.totalBytes), "storage:total").also { Pieces.figure(it, 40f, 18f) }
        pieces.drawing(box, StorageBar(context, use), 18)
        StorageKind.entries.forEach { kind ->
            val value = views.row(box, StorageText.name(kind), StorageText.size(use.bytes.getValue(kind)), "storage:${kind.name.lowercase()}")
            (value.parent as LinearLayout).addView(View(context).apply {
                background = Surfaces.box(context, StorageBar.ink(kind), StorageBar.ink(kind), 4f)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, 0, LinearLayout.LayoutParams(pieces.dp(14), pieces.dp(14)).apply { marginEnd = pieces.dp(10) })
        }
    }
}
