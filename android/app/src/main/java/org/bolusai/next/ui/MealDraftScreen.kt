package org.bolusai.next.ui

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import org.bolusai.meals.*
import org.bolusai.next.R

/**
 * Dishes and drafts as plain forms (ADR 0034, owner decision 2026-11-29). The list is a menu of compact cards; tapping a
 * card opens its form with the saved values ready to edit, and one «Guardar» saves them. There is no edit mode, no
 * history, no restoration and no revision number. Text is kept exactly as typed and an empty field stays «Sin dato».
 */
internal class MealDraftScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: MealDraftModel,
    private val openBolus: () -> Unit = {},
    /** ADR 0064: «Total / Ya cubiertos / Nuevos» of an imported meal, from the doses noted for it. */
    private val coverage: (MealRecord) -> List<String> = { emptyList() },
    private val openDrafts: () -> Unit,
) {
    private val ui = ProfileViews(context)
    private fun dp(value: Int) = ui.dp(value)
    private fun s(resource: Int, vararg args: Any): String = context.getString(resource, *args)

    fun render(kind: MealKind) {
        content.removeAllViews()
        val editor = model.editor
        if (editor != null && editor.kind == kind) form(editor) else list(kind)
    }

    private fun list(kind: MealKind) {
        val create = {
            ui.secondary(content, s(if (kind == MealKind.DISH) R.string.new_dish else R.string.new_draft), "meal:new",
                !model.busy) { replaceEditor { model.new(kind) } }
        }
        model.load(kind)
        when (val result = model.lists[kind]) {
            null -> ui.text(content, s(R.string.draft_loading), "meal:loading")
            is MealRead.Failed -> {
                ui.notice(content, s(R.string.draft_read_failed, result.reason.code), "meal:read_failure")
                ui.secondary(content, s(R.string.draft_retry), "meal:retry", true) { model.retry(kind) }
            }
            is MealRead.Loaded -> {
                if (result.records.isEmpty()) ui.help(content, s(R.string.draft_empty), "meal:empty")
                else listed(kind, MealListing.view(result.records, model.search[kind],
                    model.shownResults[kind] ?: MealListing.PAGE))
            }
        }
        create()
    }

    /**
     * ADR 0081: the newest meals only, and a search by name for the rest. Typing only updates the model, so the field
     * keeps its focus; «Buscar» applies it.
     */
    private fun listed(kind: MealKind, view: MealListView) {
        if (view.total > RecentList.SIZE || view.searched) search(kind, view)
        view.query?.takeIf { view.matching == 0 }?.let { ui.help(content, s(R.string.meal_search_none, it), "meal:search:none") }
        if (view.records.any { MealFigures.parts(it.content.carbs, it.content.protein, it.content.fat).isNotEmpty() }) MealFigures.legend(content)
        view.records.forEach { card(it) }
        val query = view.query
        when {
            query != null && view.hidden -> {
                ui.help(content, s(R.string.meal_search_page, view.records.size, view.matching, query), "meal:page")
                ui.secondary(content, s(R.string.meal_search_more), "meal:more", !model.busy) { model.moreResults(kind) }
            }
            query == null && view.hidden ->
                ui.help(content, s(R.string.meal_list_recent, view.records.size, view.total), "meal:page")
        }
    }

    /** The search by name, shown once the list holds more than it draws (ADR 0081). */
    private fun search(kind: MealKind, view: MealListView) {
        val kit = FormKit(context)
        kit.field(content, s(R.string.meal_search_hint), "meal:search:text", model.typedSearch[kind].orEmpty()) {
            model.typedSearch[kind] = it
        }.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        val row = ui.horizontal(content)
        ui.primary(kit.cell(row), s(R.string.meal_search), "meal:search", !model.busy) { model.search(kind) }
        if (view.searched) ui.secondary(kit.cell(row), s(R.string.meal_search_clear), "meal:search:clear", !model.busy) {
            model.clearSearch(kind)
        }
    }

    /** One saved meal: name, the four macros as typed and «Faltan datos». The whole card opens the form. */
    private fun card(record: MealRecord) {
        val card = ui.card(content, "meal:edit:${record.id}")
        val name = record.content.name.editText().ifBlank { s(R.string.draft_unnamed) }
        val row = ui.horizontal(card)
        row.addView(MealFigures.ring(context, MealFigures.parts(record.content.carbs, record.content.protein, record.content.fat),
            record.content.carbs), LinearLayout.LayoutParams(dp(60), dp(60)).apply { marginEnd = dp(14) })
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            row.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
        Pieces(context).chevron(row)
        ui.title(words, name, "meal:card:name:${record.id}", 16f)
        ui.help(words, s(R.string.meal_card_summary, shown(record.content.carbs), shown(record.content.fat),
            shown(record.content.protein), shown(record.content.fiber)), "meal:card:summary:${record.id}")
        if (record.content.hasMissingCaptureFields) {
            ui.text(words, s(R.string.meal_card_incomplete), "meal:card:incomplete:${record.id}", 13f, bold = true,
                ink = R.color.non_authoritative_text)
        }
        card.isClickable = true
        card.isFocusable = true
        card.contentDescription = s(R.string.meal_card_open, name)
        card.foreground = Surfaces.ripple(context, null, radius = Surfaces.CARD)
        card.setOnClickListener { if (!model.busy) replaceEditor { model.edit(record) } }
        ui.inline(card, s(R.string.meal_use_in_bolus), "meal:select:${record.id}", !model.busy) {
            replaceEditor { model.closeEditor(); model.select(record); openBolus() }
        }
    }

    private fun shown(field: DraftField) = when (field) {
        DraftField.Missing -> s(R.string.draft_missing)
        is DraftField.Entered -> field.text
    }

    private fun replaceEditor(run: () -> Unit) {
        if (model.dirty) AlertDialog.Builder(context).setMessage(R.string.draft_discard_question)
            .setNegativeButton(R.string.draft_keep, null)
            .setPositiveButton(R.string.draft_discard) { _, _ -> run() }.show()
        else run()
    }

    private fun form(record: MealRecord) {
        val top = ui.card(content, "meal:state")
        val head = ui.horizontal(top)
        val ringBox = android.widget.FrameLayout(context).apply {
            head.addView(this, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(16) })
        }
        val headWords = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            head.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
        ui.title(headWords, s(if (record.kind == MealKind.DISH) R.string.dish_editor else R.string.draft_editor), "meal:title", 20f)
        val status = ui.text(headWords, statusText(), "meal:status", 15f, bold = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        fun ring(content: MealContent) {
            val parts = MealFigures.parts(content.carbs, content.protein, content.fat)
            ringBox.removeAllViews()
            val side = dp(if (parts.sumOf { it.size } > 0.0) 104 else 56)
            // The unit only when the meal says that its amounts are totals in grams.
            ringBox.addView(MealFigures.ring(context, parts, content.carbs, s(R.string.ring_grams).takeIf { content.basis == NutritionBasis.TOTAL_GRAMS }),
                android.widget.FrameLayout.LayoutParams(side, side))
        }
        ring(record.content)
        val saves = mutableListOf<Button>()
        val discards = mutableListOf<Button>()
        fun saveAndDiscard(parent: LinearLayout, suffix: String) {
            saves += ui.primary(parent, s(R.string.draft_save), "meal:save$suffix", model.canSave) { model.save() }
            discards += ui.danger(parent, s(R.string.draft_discard), "meal:discard$suffix", !model.busy) {
                AlertDialog.Builder(context).setMessage(R.string.draft_discard_question)
                    .setNegativeButton(R.string.draft_keep, null)
                    .setPositiveButton(R.string.draft_discard) { _, _ -> model.discard() }.show()
            }
        }
        saveAndDiscard(top, "")
        coverage(record).takeIf { it.isNotEmpty() }?.let { lines ->
            ui.text(ui.card(content, "meal:coverage_card"), lines.joinToString("\n"), "meal:coverage", 14f)
        }

        val foods = record.content.foods
        foods?.let { MealFoodsSection(context, ui, !model.busy, model::changeFoods).render(content, it) }

        val fieldsCard = ui.card(content, "meal:fields")
        record.copiedFrom?.let { ui.help(fieldsCard, s(R.string.draft_origin), "meal:origin") }
        val fields = mutableListOf<EditText>()
        val labels = listOf(R.string.draft_name, R.string.draft_carbs, R.string.draft_fat,
            R.string.draft_protein, R.string.draft_fiber, R.string.draft_notes)
        val tags = listOf("name", "carbs", "fat", "protein", "fiber", "notes")
        // ADR 0043: in a meal made of foods the four totals are their sum, shown and not typed.
        val summed = if (foods != null) setOf("carbs", "fat", "protein", "fiber") else emptySet()
        val kit = FormKit(context)
        lateinit var columns: LinearLayout
        labels.forEachIndexed { index, resource ->
            // ADR 0126: the four amounts two by two, the name and the notes over the whole width.
            if (index == 1 || index == 3) columns = kit.columns(fieldsCard)
            val cell = if (index in 1..4) kit.cell(columns) else fieldsCard
            val caption = ui.text(cell, s(resource), size = 14f, ink = R.color.secondary_text)
            val input = EditText(context).apply {
                id = View.generateViewId()
                tag = "meal:${tags[index]}"
                // Text is intentionally retained without numeric parsing or locale-dependent coercion.
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                setText(record.content.fields[index].editText())
                setHint(R.string.draft_missing)
                setTextColor(context.getColor(R.color.primary_text))
                setHintTextColor(context.getColor(R.color.secondary_text))
                minHeight = dp(52)
                isEnabled = !model.busy && tags[index] !in summed
                cell.addView(this, LinearLayout.LayoutParams(-1, -2))
                Surfaces.field(this) // ADR 0103
            }
            caption.labelFor = input.id
            fields.add(input)
        }
        if (summed.isNotEmpty()) ui.help(fieldsCard, s(R.string.meal_food_sum), "meal:sum")
        val basis = CheckBox(context).apply {
            setText(R.string.draft_basis)
            tag = "meal:basis"
            isChecked = record.content.basis == NutritionBasis.TOTAL_GRAMS
            isEnabled = !model.busy
            fieldsCard.addView(this, LinearLayout.LayoutParams(-1, -2))
            Surfaces.switch(this)
        }
        ui.help(fieldsCard, s(R.string.draft_field_help), "meal:help")

        val bottom = ui.card(content, "meal:actions", R.color.page_background)
        saveAndDiscard(bottom, ":bottom")
        val select = ui.secondary(bottom, s(R.string.meal_use_in_bolus), "meal:select", !model.busy) {
            // Text listeners can make this form dirty without rebuilding the screen.
            if (model.saved) model.editor?.let { model.select(it); openBolus() }
        }
        val copy = if (record.kind == MealKind.DISH) ui.secondary(bottom, s(R.string.draft_copy), "meal:copy", !model.busy) {
            if (model.saved) model.editor?.let { model.copy(it); openDrafts() }
        } else null
        ui.secondary(bottom, s(R.string.draft_back_to_list), "meal:list", !model.busy) { replaceEditor { model.closeEditor() } }
        // Owner decision 2026-11-28: the contract code stays for traceability, as small secondary text.
        ui.text(content, record.clinicalBlockCode, "meal:block_code", 12f, ink = R.color.secondary_text)

        fun refresh() {
            status.text = statusText()
            saves.forEach { ui.enable(it, model.canSave) }
            // The one at the top is a shortcut while there is something to save; the one of the form is always there.
            saves.first().isVisible = model.canSave
            discards.forEach { it.isVisible = model.dirty && !model.busy }
            select.isVisible = model.saved
            copy?.isVisible = model.saved
        }
        fun changed() {
            val values = fields.map { draftField(it.text.toString()) }
            val typed = MealContent(values[0], values[1], values[2], values[3], values[4], values[5],
                if (basis.isChecked) NutritionBasis.TOTAL_GRAMS else NutritionBasis.UNSPECIFIED)
            // The foods are the form's, not text: a meal made of them keeps them and their sums.
            model.update(model.editor?.content?.foods?.let { MealFoods.withFoods(typed, it) } ?: typed)
            model.editor?.let { ring(it.content) }
            refresh()
        }
        fields.forEach { it.doAfterTextChanged { changed() } }
        basis.setOnCheckedChangeListener { _, _ -> changed() }
        refresh()
    }

    /** One line: saving, the failure, unsaved changes, saved, or saved with what is still missing. */
    private fun statusText(): String {
        val editor = model.editor
        val failure = model.failure
        return when {
            model.busy -> s(R.string.draft_saving)
            failure == MealFailure.CONFLICT -> s(R.string.draft_save_conflict, failure.code)
            failure != null -> s(R.string.draft_save_failed, failure.code)
            model.dirty -> s(R.string.meal_form_dirty)
            editor == null || editor.revision == 0L -> s(R.string.meal_form_new)
            editor.content.hasMissingCaptureFields ->
                s(R.string.meal_form_incomplete, editor.content.missingCaptureFields.joinToString(", ") { missingName(it) })
            else -> s(R.string.draft_saved)
        }
    }

    private fun missingName(field: MealCaptureField): String = when (field) {
        MealCaptureField.NAME -> s(R.string.draft_name)
        MealCaptureField.CARBS -> s(R.string.draft_carbs)
        MealCaptureField.FAT -> s(R.string.draft_fat)
        MealCaptureField.PROTEIN -> s(R.string.draft_protein)
        MealCaptureField.FIBER -> s(R.string.draft_fiber)
        MealCaptureField.BASIS -> s(R.string.meal_field_basis)
    }
}
