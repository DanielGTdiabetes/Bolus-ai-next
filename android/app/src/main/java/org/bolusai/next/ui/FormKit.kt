package org.bolusai.next.ui

import android.content.Context
import android.graphics.Typeface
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
            background = Surfaces.ripple(context, null, radius = 12f)
            card.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        // In a row the summary sits on the right of the title; it goes under it with large fonts so nothing is cut.
        val inline = row && context.resources.configuration.fontScale <= 1.3f
        val texts = LinearLayout(context).apply {
            orientation = if (inline) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            header.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
        views.title(texts, title, size = if (row) 16f else 18f).apply {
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
        val arrow = android.widget.ImageView(context).apply {
            setImageDrawable(requireNotNull(context.getDrawable(R.drawable.ic_chevron)).mutate().apply { setTint(color(R.color.secondary_text)) })
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            header.addView(this, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(12) })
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
            arrow.rotation = if (shown) 90f else 0f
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

    /**
     * ADR 0126: a [fold] whose header is a card among others: [head] draws it, with the figure or the choice of now, and
     * its body opens under all of them, in [bodies]. Same tags as [fold]. The header says the same open or closed.
     */
    fun foldTile(row: LinearLayout, bodies: LinearLayout, cell: LinearLayout.LayoutParams, spoken: String, tag: String,
                 open: Boolean, toggled: (Boolean) -> Unit, title: String, dashed: Boolean = false,
                 head: (LinearLayout) -> Unit): LinearLayout {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            this.tag = "$tag:toggle"
            isClickable = true
            isFocusable = true
            minimumHeight = dp(60)
            setPadding(dp(16), dp(12), dp(14), dp(12))
            contentDescription = spoken
            row.addView(this, cell)
        }
        head(header)
        fun quiet(view: View) {
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            if (view is android.view.ViewGroup) (0 until view.childCount).forEach { quiet(view.getChildAt(it)) }
        }
        (0 until header.childCount).forEach { quiet(header.getChildAt(it)) }
        val card = views.card(bodies, tag)
        views.title(card, title, size = 16f)
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            this.tag = "$tag:body"
            card.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        fun show(shown: Boolean) {
            body.visibility = if (shown) View.VISIBLE else View.GONE
            card.visibility = body.visibility
            header.background = Surfaces.ripple(context, Surfaces.box(context, R.color.status_background,
                if (shown) R.color.accent else if (dashed) R.color.notice_border else R.color.status_border,
                Surfaces.CARD, dashed && !shown), radius = Surfaces.CARD)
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

    /** ADR 0126: puts the tile of [icon] before the title of the [fold] tagged [tag]. */
    fun foldIcon(parent: LinearLayout, tag: String, icon: Int, tone: DuoTone) {
        val header = parent.findViewWithTag<LinearLayout>("$tag:toggle") ?: return
        header.addView(DuoIcon.tile(context, icon, tone, 44), 0,
            LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(14) })
    }

    /** ADR 0126: a card with one row that opens something: its tile, its name and a chevron. Touched as a whole. */
    fun opener(parent: LinearLayout, icon: Int, tone: DuoTone, title: String, detail: String?, tag: String, run: () -> Unit): LinearLayout {
        val card = views.card(parent, tag)
        val pieces = Pieces(context)
        pieces.chevron(pieces.row(card, icon, tone, title, detail, 44).apply { setPadding(0, 0, 0, dp(4)) })
        Pieces.words(card).let { words -> for (i in 0 until words.childCount) (words.getChildAt(i) as? TextView)?.setTextIsSelectable(false) }
        card.isClickable = true
        card.isFocusable = true
        card.contentDescription = listOfNotNull(title, detail).joinToString(", ")
        card.foreground = Surfaces.ripple(context, null, radius = Surfaces.CARD)
        card.setOnClickListener { run() }
        return card
    }

    /**
     * ADR 0126: something that is on or off, in its card: tile, name, state and switch. [spoken] says what touching the
     * switch does. The switch only asks; the screen is painted again with what was stored.
     */
    fun switchCard(parent: LinearLayout, icon: Int, tone: DuoTone, title: String, detail: String?, tag: String, on: Boolean,
                   enabled: Boolean, spoken: String, detailTag: String? = null, set: (Boolean) -> Unit): LinearLayout {
        val card = views.card(parent)
        val row = Pieces(context).row(card, icon, tone, title, detail, 48, detailTag = detailTag)
        row.addView(android.widget.CheckBox(context).apply {
            this.tag = tag
            Surfaces.switch(this)
            isChecked = on
            contentDescription = spoken
            views.enable(this, enabled)
            setOnClickListener { isChecked = on; set(!on) }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
        return card
    }

    /** One alternative of a [choices] group. [tag] and the selected state are on the button. */
    class Option(val label: String, val tag: String, val selected: Boolean, val enabled: Boolean = true, val run: () -> Unit)

    /**
     * Mutually exclusive alternatives as buttons side by side, the chosen one filled. They stack when there are more
     * than three, when a label is long or with large fonts, so no label is cut.
     */
    fun choices(parent: LinearLayout, options: List<Option>) {
        // ADR 0126: a segmented selector: one container and the chosen alternative filled inside it.
        val stacked = options.size > 4 || options.any { it.label.length > if (options.size > 3) 8 else 16 } || context.resources.configuration.fontScale > 1.3f
        val row = LinearLayout(context).apply {
            orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = Surfaces.box(context, R.color.field_background, R.color.status_border, 18f)
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(10) })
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
                setPadding(dp(8), dp(8), dp(8), dp(8))
                setTextColor(color(if (option.selected) R.color.primary_text else R.color.secondary_text))
                setTypeface(typeface, if (option.selected) Typeface.BOLD else Typeface.NORMAL)
                background = Surfaces.ripple(context,
                    if (option.selected) Surfaces.box(context, R.color.segment_selected, R.color.button_border, 14f) else null, radius = 14f)
                views.enable(this, option.enabled)
                setOnClickListener { option.run() }
                row.addView(this, if (stacked) LinearLayout.LayoutParams(-1, -2).apply { if (index > 0) topMargin = dp(4) }
                    else LinearLayout.LayoutParams(0, -1, 1f).apply { if (index > 0) marginStart = dp(4) })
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
            gravity = Gravity.CENTER_VERTICAL
            Surfaces.field(this)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) { changed(s?.toString().orEmpty()) }
            })
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(10) })
        }
    }
}
