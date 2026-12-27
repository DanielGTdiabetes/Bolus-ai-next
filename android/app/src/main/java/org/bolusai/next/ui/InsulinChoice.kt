package org.bolusai.next.ui

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.bolusai.insulin.RapidInsulin
import org.bolusai.next.R
import org.bolusai.next.doses.RapidInsulinStore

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
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = kit.dp(12) })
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

/** What the form of «Insulina rápida que uso» keeps while the activity lives. */
internal class InsulinInUseModel(val store: RapidInsulinStore) {
    var chosen: RapidInsulin? = null
    var rejected = false
    var saved = false
    var open = false

    /** The insulin a new dose is noted with; every question before noting one names it. */
    fun inUse(): RapidInsulin = store.read() ?: RapidInsulin.USUAL

    fun save() {
        saved = store.save(chosen ?: inUse())
        rejected = !saved
        if (saved) chosen = null
    }

    fun reset() {
        chosen = null
        rejected = false
        saved = false
        open = false
    }
}

/** ADR 0129: Ajustes → Cálculo, first and folded: the insulin of the new doses, with its own «Guardar». */
internal class InsulinInUseScreen(private val context: Context, private val content: LinearLayout,
                                  private val model: InsulinInUseModel, private val save: () -> Unit) {
    fun render() {
        val kit = FormKit(context)
        val stored = model.store.read()
        val box = kit.fold(content, TITLE, stored?.let(InsulinChoice::name) ?: UNREADABLE, "insulin_in_use:form",
            model.open || stored == null) { model.open = it }
        kit.foldIcon(content, "insulin_in_use:form", R.drawable.ic_pen, DuoTone.BLUE)
        kit.views.help(box, HELP, "insulin_in_use:help")
        if (model.rejected) kit.views.text(box, NOT_STORED, "insulin_in_use:rejected", 14f, false, R.color.error_text)
        if (model.saved) kit.views.text(box, SAVED, "insulin_in_use:saved", 14f)
        InsulinChoice.show(context, box, kit, InsulinChoice.LABEL, null, "insulin_in_use", model.chosen ?: model.inUse()) {
            model.chosen = it
        }
        kit.views.primary(box, SAVE, "insulin_in_use:save", true, save)
    }

    companion object {
        const val TITLE = "Insulina rápida que uso"
        const val HELP = "Cada dosis nueva se anota con esta insulina. Si un día usas la otra, cámbialo en Historial → Editar. " +
            "Cambia la espera antes de comer que dice Bolo y, " +
            "después, cuánto cuenta esa dosis como insulina activa."
        const val SAVE = "Guardar"
        const val SAVED = "Guardado."
        const val NOT_STORED = "No se ha podido guardar. Pulsa otra vez «Guardar»."
        const val UNREADABLE = "No se puede leer; elígela otra vez"
    }
}
