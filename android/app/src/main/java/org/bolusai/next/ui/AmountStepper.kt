package org.bolusai.next.ui

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.view.isNotEmpty
import java.math.BigDecimal

/**
 * ADR 0126: an amount between − and +, still typed as before. The buttons only write in the field what a
 * person would type, so the same checks and the same question before noting apply to it.
 */
internal object AmountStepper {
    /** [typed] plus or minus [step]; from a blank, + starts at one step. Null, and
     * nothing happens, when it is not a number or would not be above zero; [zero] also
     * allows zero itself, for a count. */
    fun moved(typed: String, step: String, up: Boolean, zero: Boolean = false): String? {
        val amount = if (typed.isBlank()) BigDecimal.ZERO else typed.trim().replace(',', '.').toBigDecimalOrNull() ?: return null
        val by = step.toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO } ?: return null
        val next = if (up) amount + by else amount - by
        return next.takeIf { it > BigDecimal.ZERO || (zero && it.signum() == 0) }?.stripTrailingZeros()?.toPlainString()?.replace('.', ',')
    }

    fun field(context: Context, parent: LinearLayout, kit: FormKit, hint: String, tag: String, value: String, step: String?, unit: String = "U",
              zero: Boolean = false, changed: (String) -> Unit): EditText {
        if (step == null) return kit.field(parent, hint, tag, value, changed)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            // The buttons line up with the box of the amount, not with the text inside it.
            isBaselineAligned = false
            parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        lateinit var field: EditText
        fun button(sign: String, name: String, up: Boolean) = Button(context).apply {
            text = sign
            this.tag = "$tag:${if (up) "more" else "less"}"
            contentDescription = "$name ${step.replace('.', ',')} $unit".trim()
            Surfaces.button(this)
            textSize = 26f
            minWidth = 0
            minimumWidth = 0
            setPadding(0, 0, 0, 0)
            setOnClickListener { moved(field.text.toString(), step, up, zero)?.let(field::setText) }
            row.addView(this, LinearLayout.LayoutParams(kit.dp(64), kit.dp(60)).apply {
                bottomMargin = kit.dp(10)
                if (row.isNotEmpty()) marginStart = kit.dp(10) else marginEnd = kit.dp(10)
            })
        }
        button("−", "Quitar", up = false)
        val middle = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            row.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
        field = kit.field(middle, hint, tag, value, changed).apply {
            minimumHeight = kit.dp(60)
            gravity = Gravity.CENTER
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
        }
        button("+", "Añadir", up = true)
        return field
    }
}
