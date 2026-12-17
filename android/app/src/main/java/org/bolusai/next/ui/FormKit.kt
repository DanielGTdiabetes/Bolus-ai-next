package org.bolusai.next.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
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

    /**
     * ADR 0110: the card that takes the place of a form once it is stored: [title] large and in colour, what was
     * stored, and [again] to bring the form back. Tags: [tag] on the card, `$tag:saved`, `$tag:saved:line:n` and
     * `$tag:again`.
     */
    fun saved(parent: LinearLayout, title: String, lines: List<String>, tag: String, again: String,
              run: () -> Unit): LinearLayout = views.card(parent, tag).also { box ->
        views.title(box, "✓ $title", "$tag:saved", 22f).apply {
            setTextColor(color(R.color.tone_teal))
            contentDescription = title
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        lines.forEachIndexed { index, line ->
            views.text(box, line, "$tag:saved:line:$index", if (index == 0) 18f else 15f, bold = index == 0)
        }
        views.secondary(box, again, "$tag:again", true, run)
    }

    /**
     * A card that folds: its header shows [title], what is chosen now ([summary]) and an arrow; tapping it shows or
     * hides the body, which is returned. The body is always built (only hidden), so every field keeps its tag and
     * value. [tag] is on the card, `$tag:toggle` on the header and `$tag:body` on the body; [toggled] receives the new
     * state so the screen keeps it while it repaints.
     */
    fun fold(parent: LinearLayout, title: String, summary: String?, tag: String, open: Boolean,
             toggled: (Boolean) -> Unit): LinearLayout = fold(views.card(parent, tag), title, summary, tag, open, false, toggled)

    /**
     * One folding row of a [group] card: title, what is chosen now on the right and the arrow on one line, so several
     * folded inputs take little height. A divider separates it from the row above.
     */
    fun foldRow(group: LinearLayout, title: String, summary: String?, tag: String, open: Boolean,
                toggled: (Boolean) -> Unit): LinearLayout = foldRow(group, title, summary, null, tag, open, toggled)

    /** [foldRow] whose summary a screen reader says as [summaryDescription] (a glucose arrow in words, ADR 0090). */
    fun foldRow(group: LinearLayout, title: String, summary: String?, summaryDescription: String?, tag: String,
                open: Boolean, toggled: (Boolean) -> Unit): LinearLayout {
        if (group.isNotEmpty()) views.divider(group)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            this.tag = tag
            group.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        return fold(row, title, summary, tag, open, true, toggled, summaryDescription)
    }

    /** A card that groups [foldRow]s. */
    fun group(parent: LinearLayout, tag: String): LinearLayout = views.card(parent, tag).apply {
        setPadding(dp(16), dp(4), dp(16), dp(4))
    }

    private fun fold(card: LinearLayout, title: String, summary: String?, tag: String, open: Boolean, row: Boolean,
                     toggled: (Boolean) -> Unit, summaryDescription: String? = null): LinearLayout {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            this.tag = "$tag:toggle"
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            background = RippleDrawable(PressFeedback.ripple(context), null,
                shape(R.color.status_background, border = false))
            card.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        // In a row the summary sits on the right of the title; it goes under it with large fonts so nothing is cut.
        val inline = row && context.resources.configuration.fontScale <= 1.3f
        val texts = LinearLayout(context).apply {
            orientation = if (inline) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            header.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
        views.title(texts, title, size = if (row) 16f else 17f).apply {
            if (inline) layoutParams = LinearLayout.LayoutParams(-2, -2)
        }
        val summaryView = summary?.let {
            views.help(texts, it, "$tag:summary").apply {
                summaryDescription?.let { spoken -> contentDescription = spoken }
                if (inline) {
                    gravity = Gravity.END
                    textSize = 14f
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) }
                }
            }
        }
        val arrow = TextView(context).apply {
            textSize = 18f
            setTextColor(color(R.color.accent))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            header.addView(this, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) })
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            this.tag = "$tag:body"
            card.addView(this, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(6)
                if (row) bottomMargin = dp(6)
            })
        }
        fun show(shown: Boolean) {
            body.visibility = if (shown) View.VISIBLE else View.GONE
            // The summary repeats what the open body shows; it is only needed while folded.
            summaryView?.visibility = if (shown) View.GONE else View.VISIBLE
            arrow.text = if (shown) "▾" else "▸"
            header.contentDescription = title + ((summaryDescription ?: summary)?.let { ", $it" } ?: "")
            if (Build.VERSION.SDK_INT >= 30) {
                header.stateDescription = context.getString(if (shown) R.string.fold_open else R.string.fold_closed)
            }
        }
        show(open)
        header.setOnClickListener {
            val shown = body.visibility != View.VISIBLE
            show(shown)
            toggled(shown)
        }
        return body
    }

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
                background = RippleDrawable(PressFeedback.ripple(context),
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
