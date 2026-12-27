package org.bolusai.next.ui

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.bolusai.insulin.RapidInsulin
import org.bolusai.next.R

/**
 * ADR 0129: which rapid insulin a dose is, Fiasp or NovoRapid, in one row: [show] puts the words at the left and the two
 * alternatives at the right. Touching one selects it in place, so nothing typed is lost.
 */
internal object InsulinChoice {
    const val LABEL = "Insulina"

    fun name(insulin: RapidInsulin) = when (insulin) {
        RapidInsulin.FIASP -> "Fiasp"
        RapidInsulin.NOVORAPID -> "NovoRapid"
    }

    /** Said only of the insulin that is not the usual one, so a list of doses stays short. */
    fun apart(insulin: RapidInsulin): String? = name(insulin).takeIf { insulin != RapidInsulin.USUAL }

    /** The buttons are tagged [tag] and the code of each insulin; [wordsTag] is the tag of the words. */
    fun show(context: Context, parent: LinearLayout, kit: FormKit, words: String, wordsTag: String?, tag: String,
             selected: RapidInsulin, changed: (RapidInsulin) -> Unit) {
        val stacked = context.resources.configuration.fontScale > 1.3f
        val row = LinearLayout(context).apply {
            orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = kit.dp(4) })
        }
        row.addView(TextView(context).apply {
            text = words
            this.tag = wordsTag
            textSize = 13f
            setTextColor(context.getColor(R.color.secondary_text))
        }, if (stacked) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(0, -2, 1f))
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = Surfaces.box(context, R.color.field_background, R.color.status_border, 16f)
            row.addView(this, LinearLayout.LayoutParams(if (stacked) -1 else -2, -2))
        }
        val buttons = LinkedHashMap<RapidInsulin, Button>()
        fun paint(chosen: RapidInsulin) = buttons.forEach { (insulin, button) ->
            val on = insulin == chosen
            button.isSelected = on
            button.setTextColor(context.getColor(if (on) R.color.primary_text else R.color.secondary_text))
            button.setTypeface(Typeface.create(button.typeface, Typeface.NORMAL), if (on) Typeface.BOLD else Typeface.NORMAL)
            button.background = Surfaces.ripple(context,
                if (on) Surfaces.box(context, R.color.segment_selected, R.color.button_border, 16f) else null, radius = 16f)
        }
        RapidInsulin.entries.forEach { insulin ->
            buttons[insulin] = Button(context).apply {
                text = name(insulin)
                this.tag = "$tag:${insulin.code}"
                isAllCaps = false
                textSize = 14f
                minHeight = kit.dp(48)
                minimumHeight = kit.dp(48)
                minWidth = 0
                minimumWidth = 0
                stateListAnimator = null
                setPadding(kit.dp(16), 0, kit.dp(16), 0)
                setOnClickListener { paint(insulin); changed(insulin) }
                box.addView(this, if (stacked) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-2, -2))
            }
        }
        paint(selected)
    }
}
