package org.bolusai.next.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isNotEmpty
import org.bolusai.next.R

/**
 * Presentation kit of the forms of Bolo, Inicio and Historial: the cards and buttons of [ProfileViews] plus choices
 * and input fields. Views only: no state, no clinical logic and no text of its own.
 */
internal class FormKit(private val context: Context) {
    val views = ProfileViews(context)

    fun dp(value: Int) = views.dp(value)
    private fun color(id: Int) = context.getColor(id)

    private fun shape(fill: Int, border: Boolean, radius: Int = 12) = GradientDrawable().apply {
        setColor(color(fill))
        cornerRadius = dp(radius).toFloat()
        if (border) setStroke(dp(1), color(R.color.status_border))
    }

    /** A card with its title. */
    fun card(parent: LinearLayout, title: String?, tag: String? = null): LinearLayout =
        views.card(parent, tag).also { box -> title?.let { views.title(box, it) } }

    /** One alternative of a [choices] group. [tag] and the selected state are on the button. */
    class Option(val label: String, val tag: String, val selected: Boolean, val enabled: Boolean = true, val run: () -> Unit)

    /**
     * Mutually exclusive alternatives as buttons side by side, the chosen one filled. They stack when there are more
     * than three, when a label is long or with large fonts, so no label is cut.
     */
    fun choices(parent: LinearLayout, options: List<Option>) {
        val stacked = options.size > 3 || options.any { it.label.length > 16 } || context.resources.configuration.fontScale > 1.3f
        val row = LinearLayout(context).apply {
            orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        options.forEachIndexed { index, option ->
            Button(context).apply {
                text = option.label
                tag = option.tag
                isAllCaps = false
                textSize = 14f
                isSelected = option.selected
                minHeight = dp(48)
                minimumHeight = dp(48)
                minWidth = 0
                minimumWidth = 0
                stateListAnimator = null
                setPadding(dp(10), dp(8), dp(10), dp(8))
                setTextColor(color(if (option.selected) R.color.accent else R.color.secondary_text))
                setTypeface(typeface, if (option.selected) Typeface.BOLD else Typeface.NORMAL)
                background = RippleDrawable(ColorStateList.valueOf(color(R.color.accent_surface)),
                    shape(if (option.selected) R.color.accent_surface else R.color.page_background, border = true), null)
                views.enable(this, option.enabled)
                setOnClickListener { option.run() }
                row.addView(this, if (stacked) LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
                    else LinearLayout.LayoutParams(0, -1, 1f).apply { if (index > 0) marginStart = dp(6) })
            }
        }
    }

    /** A row whose children share the width; [field] and other views are added to it with [cell]. */
    fun columns(parent: LinearLayout): LinearLayout = LinearLayout(context).apply {
        orientation = if (context.resources.configuration.fontScale > 1.3f) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        parent.addView(this, LinearLayout.LayoutParams(-1, -2))
    }

    /** A vertical cell of a [columns] row. */
    fun cell(row: LinearLayout): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        row.addView(this, if (row.orientation == LinearLayout.VERTICAL) LinearLayout.LayoutParams(-1, -2)
            else LinearLayout.LayoutParams(0, -2, 1f).apply { if (row.isNotEmpty()) marginStart = dp(10) })
    }

    /** A number field with its name above it. [tag] is on the field. */
    fun field(parent: LinearLayout, hint: String, tag: String, value: String, changed: (String) -> Unit): EditText {
        TextView(context).apply {
            text = hint
            textSize = 13f
            setTextColor(color(R.color.secondary_text))
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        return EditText(context).apply {
            this.tag = tag
            setText(value)
            contentDescription = hint
            textSize = 17f
            setTextColor(color(R.color.primary_text))
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = shape(R.color.page_background, border = true)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) { changed(s?.toString().orEmpty()) }
            })
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(8) })
        }
    }
}
