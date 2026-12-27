package org.bolusai.next.ui

import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.isEmpty
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import org.bolusai.next.R
import org.bolusai.profile.*

/**
 * Settings → Cálculo as a plain form (ADR 0034, owner decision 2026-11-29): the stored settings open ready to edit, every
 * value is changed in place and one «Guardar» saves them and puts them in use. There is no edit mode, no review screen,
 * no history and no version shown. Segment editing keeps its explicit actions with a preview (ADR 0013); missing values
 * stay «Sin configurar» and block the step that needs them. Calculations keep their own copy of the values they used.
 */
internal class ClinicalProfileScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: ClinicalProfileModel,
    private val deviceZone: String?,
    /** Whether the technical block is open. Kept by the activity only while the section stays open (ADR 0016, A3). */
    private val detailsOpen: Boolean = false,
    private val onDetailsToggled: (Boolean) -> Unit = {},
    /** ADR 0120: the line that says the phone is in another zone than the saved one, or null. Read at every refresh. */
    private val zoneLine: () -> String? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
    /** ADR 0126: the insulin left after a dose with the saved action, from the engine; empty draws no curve. */
    private val actionCurve: List<ChartDot> = emptyList(),
) {
    private val ui = ProfileViews(context)
    private fun dp(value: Int) = ui.dp(value)
    private fun s(resource: Int, vararg args: Any): String = context.getString(resource, *args)

    private val refreshers = mutableListOf<() -> Unit>()

    fun render() {
        ui.title(content, s(R.string.profile_section_title), "profile:title", 20f)
        model.recoveryFailure?.takeIf { model.editor == null }?.let {
            ui.notice(content, s(R.string.profile_recovery_failed, it.code), "profile:recovery_failure")
        }
        model.confirmationRecoveryFailure?.let {
            ui.notice(content, s(R.string.profile_confirmation_recovery_failed, it.code), "profile:confirmation:recovery_failure")
        }
        model.ensureLoaded()
        val editor = model.editor
        when {
            editor != null -> form(editor)
            model.gate is ProfileGateState.Unreadable -> {
                ui.notice(content, s(R.string.profile_read_failed, (model.gate as ProfileGateState.Unreadable).reason.code),
                    "profile:status")
                undetermined(content)
                ui.secondary(content, s(R.string.profile_retry), "profile:retry", !model.busy && model.recording == null) {
                    model.retry()
                }
            }
            model.busy -> ui.text(content, s(R.string.profile_form_saving), "profile:status")
            else -> {
                ui.text(content, s(R.string.profile_loading), "profile:status")
                undetermined(content)
            }
        }
        unavailabilityBlock()
    }

    /**
     * ADR 0016, option A: contract codes of the state above, folded by default, one cause per line (A5). Owner decision
     * 2026-12-04: the standing policy cause is not one of them, and with no other cause there is no block at all, so
     * saved settings never show «bloqueo». Diagnóstico keeps the whole report.
     */
    private fun unavailabilityBlock() {
        val lines = model.unavailability.causeLines
        if (lines.isEmpty()) return
        val codes = ui.text(content, lines.joinToString("\n"), "profile:unavailability", 12f,
            ink = R.color.secondary_text).apply {
            setTextIsSelectable(true)
            isVisible = detailsOpen
        }
        ui.inline(content, s(R.string.profile_technical_details), "profile:unavailability:toggle", true) {
            codes.isVisible = !codes.isVisible
            onDetailsToggled(codes.isVisible)
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // State of the form: one line that says whether the settings are saved, in use, changed or incomplete

    /** The state line, from the form and the last proven read. Never claims «en uso» for anything not stored in use. */
    private fun stateText(): String {
        val state = model.evaluated
        return when {
            model.busy -> s(R.string.profile_form_saving)
            model.failure == ProfileFailure.CONFLICT -> s(R.string.profile_status_conflict, ProfileFailure.CONFLICT.code)
            model.failure != null -> s(R.string.profile_status_failed, model.failure!!.code)
            model.dirty -> s(R.string.profile_form_dirty)
            state == null -> s(R.string.profile_form_empty)
            state.confirmation is VersionConfirmation.Active ->
                state.gaps.filterIsInstance<CompletenessGap.TimeZoneUnrecognized>().firstOrNull()
                    ?.let { s(R.string.profile_form_zone_unrecognized, it.id) } ?: s(R.string.profile_form_in_use)
            state.completeness != ProfileCompleteness.Complete -> s(R.string.profile_form_incomplete)
            else -> s(R.string.profile_form_not_in_use)
        }
    }

    /** Missing data of the stored settings, one line each; shown while the form has no unsaved changes. */
    private fun gaps(parent: LinearLayout, tag: String): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        val state = model.evaluated ?: return@apply
        if (state.confirmation is VersionConfirmation.Active) return@apply
        state.gaps.forEachIndexed { index, gap ->
            ui.text(this, "• " + when (gap) {
                CompletenessGap.UnitNotDeclared -> s(R.string.profile_gap_unit)
                CompletenessGap.TimeZoneNotDeclared -> s(R.string.profile_gap_zone)
                is CompletenessGap.TimeZoneUnrecognized -> s(R.string.profile_gap_zone_unrecognized, gap.id)
                is CompletenessGap.ValueNotConfigured -> s(R.string.profile_gap_value,
                    parameterName(gap.parameter), s(R.string.profile_segment_range, minutes(gap.startMinute), minutes(gap.endMinute)))
            }, "$tag:$index", 14f)
        }
    }

    /** A pending operation whose outcome cannot be proven yet: neither success nor failure is shown. */
    private fun undetermined(parent: LinearLayout) {
        val reason = model.undetermined ?: return
        ui.notice(parent, s(R.string.profile_form_use_undetermined, reason.code), "profile:undetermined")
    }

    /** Outcome of putting the settings in use. A replayed write is the same fact, never a second one. */
    private fun useNotice(parent: LinearLayout) {
        when (val outcome = model.notice) {
            null -> Unit
            // Only while the stored state proves it: a use recorded earlier and withdrawn since is never shown as current.
            is ClinicalProfileModel.ConfirmationNotice.Recorded ->
                if (outcome.kind == ConfirmationEventKind.CONFIRM &&
                    model.evaluated?.confirmation is VersionConfirmation.Active) {
                    ui.help(parent, s(R.string.profile_form_saved_in_use), "profile:confirmation:notice")
                }
            is ClinicalProfileModel.ConfirmationNotice.Failed ->
                ui.notice(parent, s(R.string.profile_form_use_failed, outcome.reason.code), "profile:confirmation:notice")
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // The form

    private fun form(editor: ProfileEditor) {
        refreshers.clear()
        val top = ui.card(content, "profile:state")
        val state = ui.text(top, stateText(), "profile:gate", 16f, bold = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val missing = gaps(top, "profile:gate:gaps")
        useNotice(top)
        undetermined(top)
        // A form recreated over a failed read keeps its text, but the cause is shown and the read can be retried.
        (model.gate as? ProfileGateState.Unreadable)?.let { failed ->
            ui.notice(top, s(R.string.profile_read_failed, failed.reason.code), "profile:status")
        }
        if (model.gate is ProfileGateState.Unreadable || model.undetermined != null) {
            ui.secondary(top, s(R.string.profile_retry), "profile:retry", !model.busy && model.recording == null) { model.retry() }
        }
        model.editFailure?.let { ui.notice(top, s(R.string.profile_edit_failed, it.code), "profile:edit_failure") }

        val saves = mutableListOf<Button>()
        val discards = mutableListOf<Button>()
        fun actions(parent: LinearLayout, suffix: String) {
            saves += ui.primary(parent, s(R.string.profile_form_save), "profile:save$suffix", false) { model.saveAndUse() }
            discards += ui.danger(parent, s(R.string.profile_form_discard), "profile:discard$suffix", true) {
                AlertDialog.Builder(context).setMessage(R.string.profile_discard_question)
                    .setNegativeButton(R.string.draft_keep, null)
                    .setPositiveButton(R.string.draft_discard) { _, _ -> model.closeEditor() }.show()
            }
        }
        actions(top, "")

        fun refresh() {
            state.text = stateText()
            // The lines of what is missing are hidden one by one too, so none is left laid out without a size.
            val stored = !model.dirty
            missing.isVisible = stored
            missing.children.forEach { it.isVisible = stored }
            saves.forEach { ui.enable(it, model.canSave || model.canUseStored) }
            discards.forEach { it.isVisible = model.dirty && !model.busy }
            refreshers.forEach { it() }
        }

        general(editor, ::refresh)
        ui.title(content, s(R.string.profile_segments_title), "profile:segments:title", 18f)
        ui.help(content, s(R.string.profile_segments_help), "profile:segments:help")
        editor.content.schedules.forEach { schedule -> schedule(editor, schedule, ::refresh) }
        limits(editor, ::refresh)
        insulinAction(editor, ::refresh)
        nutritionRules(editor, ::refresh)
        stackingSafety(editor, ::refresh)
        dualDelivery(editor, ::refresh)
        preBolusWait(editor, ::refresh)
        autosens(editor, ::refresh)
        basalAdjustment(editor)
        actions(ui.card(content, "profile:actions", R.color.page_background), ":bottom")
        refresh()
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Texts

    private fun parameterName(parameter: ProfileParameter): String = s(when (parameter) {
        ProfileParameter.CARB_RATIO -> R.string.profile_param_carb_ratio
        ProfileParameter.INSULIN_SENSITIVITY -> R.string.profile_param_insulin_sensitivity
        ProfileParameter.GLUCOSE_TARGET -> R.string.profile_param_glucose_target
    })

    private fun minutes(value: Int) = ProfileTimes.format(value)

    private fun limitName(limit: ProfileLimit): String = s(when (limit) {
        ProfileLimit.ROUND_STEP -> R.string.profile_limit_round_step
        ProfileLimit.MAX_BOLUS -> R.string.profile_limit_max_bolus
        ProfileLimit.MAX_CORRECTION -> R.string.profile_limit_max_correction
        ProfileLimit.INSULIN_DIA -> R.string.profile_action_dia
        ProfileLimit.INSULIN_PEAK -> R.string.profile_action_peak
        ProfileLimit.FIBER_FACTOR -> R.string.profile_nutrition_fiber_factor
        ProfileLimit.FIBER_THRESHOLD -> R.string.profile_nutrition_fiber_threshold
        ProfileLimit.WARSAW_FACTOR_SIMPLE -> R.string.profile_nutrition_warsaw_simple
        ProfileLimit.WARSAW_FACTOR_DUAL -> R.string.profile_nutrition_warsaw_dual
        ProfileLimit.WARSAW_TRIGGER -> R.string.profile_nutrition_warsaw_trigger
        ProfileLimit.MAX_IOB -> R.string.profile_stacking_max_iob
        ProfileLimit.MIN_BOLUS_INTERVAL -> R.string.profile_stacking_min_interval
        ProfileLimit.DUAL_DEFAULT -> R.string.profile_dual_default
        ProfileLimit.DUAL_PERCENT_NOW -> R.string.profile_dual_percent_now
        ProfileLimit.DUAL_SECOND_DOSE_AFTER -> R.string.profile_dual_after
        ProfileLimit.PRE_BOLUS_WAIT -> R.string.profile_pre_bolus_wait
        ProfileLimit.INSULIN_PEAK_NOVORAPID -> R.string.profile_action_peak_novorapid
        ProfileLimit.PRE_BOLUS_WAIT_NOVORAPID -> R.string.profile_pre_bolus_wait_novorapid
        ProfileLimit.PRE_BOLUS_LOW_GLUCOSE -> R.string.profile_pre_bolus_low_glucose
        ProfileLimit.PRE_BOLUS_MAX_READING_AGE -> R.string.profile_pre_bolus_max_age
        ProfileLimit.AUTOSENS_ENABLED -> R.string.profile_autosens_enabled
        ProfileLimit.AUTOSENS_MIN_RATIO -> R.string.profile_autosens_min_ratio
        ProfileLimit.AUTOSENS_MAX_RATIO -> R.string.profile_autosens_max_ratio
        ProfileLimit.TDD_TYPICAL -> R.string.profile_autosens_tdd
        ProfileLimit.CARB_ABSORPTION -> R.string.profile_autosens_absorption
        ProfileLimit.DUAL_AUTO_FAT -> R.string.profile_dual_auto_fat
        ProfileLimit.DUAL_AUTO_PROTEIN -> R.string.profile_dual_auto_protein
        ProfileLimit.TREND_ROUNDING_ENABLED -> R.string.profile_trend_rounding_enabled
        ProfileLimit.TREND_ROUNDING_MAX_CHANGE -> R.string.profile_trend_rounding_max_change
        ProfileLimit.CARB_CURVE_ENABLED -> R.string.profile_carb_curve_enabled
        ProfileLimit.BASAL_ADJUSTMENT_ENABLED -> R.string.profile_basal_adjustment_enabled
    })

    private fun curveName(curve: InsulinCurveCode): String = s(when (curve) {
        InsulinCurveCode.WALSH -> R.string.profile_curve_walsh
        InsulinCurveCode.BILINEAR -> R.string.profile_curve_bilinear
        InsulinCurveCode.FIASP -> R.string.profile_curve_fiasp
        InsulinCurveCode.NOVORAPID -> R.string.profile_curve_novorapid
        InsulinCurveCode.LINEAR -> R.string.profile_curve_linear
    })

    private fun curveSettingText(curve: Setting<InsulinCurveCode>): String = when (curve) {
        Setting.NotConfigured -> s(R.string.profile_not_configured)
        is Setting.Declared -> curveName(curve.value)
    }

    private fun valueText(value: ProfileValue, unit: String?): String = when (value) {
        ProfileValue.NotConfigured -> s(R.string.profile_not_configured)
        // A value is only ever shown with the unit of the settings that store it.
        is ProfileValue.Entered -> unit?.let { s(R.string.profile_value_with_unit, value.decimal.text, it) } ?: value.decimal.text
    }

    private fun unitText(unit: Setting<GlucoseUnit>) = when (unit) {
        Setting.NotConfigured -> s(R.string.profile_not_configured)
        is Setting.Declared -> unit.value.code
    }

    private fun dayBar(parent: LinearLayout, segments: List<TimeSegment>, parameter: ProfileParameter): DayBarView = DayBarView(context).apply {
        tone = when (parameter) {
            ProfileParameter.CARB_RATIO -> R.color.carbs_fill
            ProfileParameter.INSULIN_SENSITIVITY -> R.color.accent
            ProfileParameter.GLUCOSE_TARGET -> R.color.ok_text
        }
        nowMinute = nowMinute()
        this.segments = blocks(segments)
        parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(6) })
    }

    /** The minute of the day in the zone the form declares; null without a zone the phone knows. */
    private fun nowMinute(): Int? = (model.editor?.content?.timeZone as? Setting.Declared)?.value?.id?.let { id ->
        runCatching { java.time.Instant.ofEpochMilli(clock()).atZone(java.time.ZoneId.of(id)).toLocalTime().toSecondOfDay() / 60 }.getOrNull()
    }

    private fun blocks(segments: List<TimeSegment>) = segments.map {
        DayBarView.Block(it.startMinute, it.endMinute, (it.value as? ProfileValue.Entered)?.decimal?.text)
    }

    /** Unit and time zone: they decide how every other value is read, so they come first. */
    private fun general(editor: ProfileEditor, refresh: () -> Unit) {
        val card = ui.card(content, "profile:editor:general")
        ui.title(card, s(R.string.profile_general_title))
        ui.text(card, s(R.string.profile_unit_label), size = 14f, ink = R.color.secondary_text)
        val options = listOf(Setting.NotConfigured to "none", Setting.Declared(GlucoseUnit.MG_DL) to "mg_dl",
            Setting.Declared(GlucoseUnit.MMOL_L) to "mmol_l")
        val group = RadioGroup(context).apply { orientation = RadioGroup.VERTICAL }
        options.forEach { (unit, key) ->
            group.addView(RadioButton(context).apply {
                id = View.generateViewId()
                tag = "profile:unit:$key"
                text = unitText(unit)
                Surfaces.radio(this)
                isEnabled = !model.busy
                isChecked = editor.content.glucoseUnit == unit
            })
        }
        card.addView(group, LinearLayout.LayoutParams(-1, -2))
        // Attached after the initial check so rendering never triggers a unit change.
        options.forEachIndexed { index, (unit, _) ->
            (group.getChildAt(index) as RadioButton).setOnCheckedChangeListener { _, checked ->
                if (checked) model.setUnit(unit)
            }
        }
        if (editor.glucoseDependentValuesLocked) {
            ui.notice(card, s(R.string.profile_unit_lock,
                editor.content.schedule(ProfileParameter.INSULIN_SENSITIVITY).segments.size,
                editor.content.schedule(ProfileParameter.GLUCOSE_TARGET).segments.size), "profile:unit_lock")
        }
        field(card, ProfileEditorField.Zone, s(R.string.profile_zone_label), true, refresh, layout = FieldLayout.STACKED)
        // ADR 0120: about the stored zone, the one the segments follow until «Guardar».
        val difference = ui.notice(card, "", "profile:zone_difference")
        refreshers.add {
            val line = zoneLine()
            if (line != null && difference.text.toString() != line) difference.text = line
            difference.isVisible = line != null
        }
        deviceZone?.let { zone ->
            val use = ui.inline(card, s(R.string.profile_device_zone, zone), "profile:device_zone", !model.busy) {
                content.findViewWithTag<EditText>("profile:time_zone")?.setText(zone)
            }
            // Nothing to fill in when the field already says it.
            refreshers.add { use.isVisible = model.input(ProfileEditorField.Zone.key) != zone }
        }
    }

    /**
     * One parameter's segments as rows "from – until · value". The day is always covered: a segment ends where the next
     * one starts. Only three explicit actions change the structure: add a segment at a start time, change where a
     * segment starts and remove a segment. Each opens a panel that shows the result before anything is applied.
     */
    private fun schedule(editor: ProfileEditor, schedule: ParameterSchedule, refresh: () -> Unit) {
        val parameter = schedule.parameter
        val unitLabel = parameter.unitLabel(editor.content.glucoseUnit)
        val card = ui.card(content, "profile:editor:card:${parameter.code}")
        ui.title(card, unitLabel?.let { s(R.string.profile_param_with_unit, parameterName(parameter), it) }
            ?: parameterName(parameter), "profile:param:${parameter.code}")
        val unitMissing = parameter.glucoseDependent && editor.content.glucoseUnit !is Setting.Declared
        val locked = editor.scheduleLocked(parameter)
        if (unitMissing) ui.help(card, s(R.string.profile_unit_required), "profile:unit_required:${parameter.code}")
        dayBar(card, schedule.segments, parameter)
        if (!schedule.canSplit) {
            ui.help(card, s(R.string.profile_segment_limit, ProfileTimes.MAX_SEGMENTS_FOR_SPLIT,
                ProfileFailure.SEGMENT_LIMIT_REACHED.code), "profile:segment_limit:${parameter.code}")
        }
        val blocked = ui.notice(card, s(R.string.profile_structure_blocked), "profile:structure_blocked:${parameter.code}")
        val structureViews = mutableListOf<Button>()
        refreshers.add {
            blocked.visibility = if (model.hasErrors(parameter)) View.VISIBLE else View.GONE
            structureViews.forEach {
                it.isEnabled = model.canEditStructure(parameter)
                it.alpha = if (it.isEnabled) 1f else 0.45f
            }
        }
        val several = schedule.segments.size > 1
        schedule.segments.forEachIndexed { index, segment ->
            if (index > 0) ui.divider(card)
            val ref = SegmentRef.of(segment)
            val key = ClinicalProfileModel.valueKey(parameter, ref)
            val from = ProfileTimes.format(segment.startMinute)
            val until = ProfileTimes.format(segment.endMinute)
            val line = ui.horizontal(card)
            TextView(context).apply {
                text = s(R.string.profile_segment_row, from, until)
                tag = "profile:segment:$key"
                textSize = 16f
                setTextColor(context.getColor(R.color.primary_text))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                line.addView(this, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
            }
            field(line, ProfileEditorField.Value(parameter, ref), s(R.string.profile_segment_value,
                s(R.string.profile_segment_range, from, until)), !unitMissing && !locked, refresh,
                if (unitMissing) s(R.string.profile_unit_required) else null, FieldLayout.INLINE, previewParent = card,
                suffix = unitLabel)
            val modified = ui.help(card, s(R.string.profile_segment_modified), "profile:modified:$key").apply {
                setTextColor(context.getColor(R.color.accent))
            }
            refreshers.add {
                val current = model.editor
                val now = current?.content?.schedule(parameter)?.segments?.firstOrNull { SegmentRef.of(it) == ref }
                modified.visibility = if (current != null && now != null && current.isModified(parameter, now)) View.VISIBLE else View.GONE
            }
            if (locked) return@forEachIndexed
            val actions = ui.horizontal(card)
            // The first segment always starts at 00:00; every other start is the end of the segment before it.
            if (index > 0) {
                structureViews.add(ui.inline(actions, s(R.string.profile_segment_move_start), "profile:move_start:$key",
                    model.canEditStructure(parameter)) {
                    model.openPanel(ClinicalProfileModel.PanelKind.MOVE_START, parameter, ref)
                }.apply { contentDescription = s(R.string.profile_segment_move_start_description, from) })
            }
            if (several) {
                structureViews.add(ui.inline(actions, s(R.string.profile_segment_remove), "profile:remove:$key",
                    model.canEditStructure(parameter)) {
                    model.openPanel(ClinicalProfileModel.PanelKind.REMOVE, parameter, ref)
                }.apply { contentDescription = s(R.string.profile_segment_remove_description, from, until) })
            }
            if (actions.isEmpty()) card.removeView(actions)
            model.panel?.takeIf { it.kind != ClinicalProfileModel.PanelKind.ADD && it.parameter == parameter && it.segment == ref }
                ?.let { panel(card, it, schedule, refresh) }
        }
        if (!locked && schedule.canSplit) {
            structureViews.add(ui.secondary(card, s(R.string.profile_segment_add), "profile:add:${parameter.code}",
                model.canEditStructure(parameter)) {
                // The anchor only has to exist still; the typed time decides which segment is cut.
                model.openPanel(ClinicalProfileModel.PanelKind.ADD, parameter, SegmentRef.of(schedule.segments.last()))
            }.apply { contentDescription = s(R.string.profile_segment_add_description, parameterName(parameter)) })
        }
        model.panel?.takeIf { it.kind == ClinicalProfileModel.PanelKind.ADD && it.parameter == parameter }
            ?.let { panel(card, it, schedule, refresh) }
        refreshers.forEach { it() }
    }

    private fun panel(parent: LinearLayout, panel: ClinicalProfileModel.SegmentPanel, schedule: ParameterSchedule,
                      refresh: () -> Unit) {
        val box = ui.card(parent, "profile:panel", R.color.page_background)
        val segment = panel.segment
        val other = panel.other
        fun t(minute: Int) = ProfileTimes.format(minute)
        fun range(from: Int, until: Int) = s(R.string.profile_segment_range, t(from), t(until))
        fun value(ref: SegmentRef) = valueText(schedule.segments.first { SegmentRef.of(it) == ref }.value,
            schedule.parameter.unitLabel(model.editor?.content?.glucoseUnit ?: Setting.NotConfigured))
        val explanation = when (panel.kind) {
            ClinicalProfileModel.PanelKind.ADD -> s(R.string.profile_panel_add)
            ClinicalProfileModel.PanelKind.MOVE_START -> s(R.string.profile_panel_move_start,
                t(segment.startMinute), t(segment.endMinute), t(other!!.startMinute + 1), t(segment.endMinute - 1))
            ClinicalProfileModel.PanelKind.REMOVE -> s(R.string.profile_panel_remove,
                range(segment.startMinute, segment.endMinute), value(segment),
                range(other!!.startMinute, other.endMinute),
                range(minOf(segment.startMinute, other.startMinute), maxOf(segment.endMinute, other.endMinute)), value(other))
        }
        ui.text(box, explanation, "profile:panel:text", 14f)
        var apply: Button? = null
        lateinit var result: TextView
        var bar: DayBarView? = null
        fun update() {
            val preview = model.panelPreview()
            bar?.let {
                // The day as it would be after applying; hidden until there is a valid result to show.
                it.isVisible = preview is ProfileEditorEdit.Changed
                if (preview is ProfileEditorEdit.Changed) it.segments = blocks(preview.editor.content.schedule(schedule.parameter).segments)
            }
            result.text = when (preview) {
                null -> s(R.string.profile_panel_waiting)
                is ProfileEditorEdit.Rejected -> s(R.string.profile_preview_error, preview.reason.code)
                is ProfileEditorEdit.Changed -> s(R.string.profile_panel_result,
                    scheduleLines(preview.editor.content.schedule(schedule.parameter), preview.editor.content.glucoseUnit))
            }
            apply?.let { ui.enable(it, preview is ProfileEditorEdit.Changed && !model.busy) }
        }
        if (panel.kind != ClinicalProfileModel.PanelKind.REMOVE) {
            val caption = ui.text(box, s(R.string.profile_panel_time_label), size = 14f, ink = R.color.secondary_text)
            val input = EditText(context).apply {
                id = View.generateViewId()
                tag = "profile:panel:time"
                // A wheel of hours and minutes instead of typing; the text stays the single source the model parses.
                isFocusable = false
                isClickable = true
                isCursorVisible = false
                inputType = InputType.TYPE_NULL
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                setText(model.panelText)
                setHint(R.string.profile_panel_time_hint)
                textSize = 20f
                setTextColor(context.getColor(R.color.primary_text))
                setHintTextColor(context.getColor(R.color.secondary_text))
                minHeight = dp(52)
                isEnabled = !model.busy
                setOnClickListener { pickTime(this, panel, schedule) }
            }
            box.addView(input, LinearLayout.LayoutParams(-1, -2))
            Surfaces.field(input).textSize = 20f // ADR 0103
            caption.labelFor = input.id
            result = ui.text(box, "", "profile:panel:result", 14f)
            input.doAfterTextChanged {
                model.setPanelText(it?.toString().orEmpty())
                update()
                refresh()
            }
        } else {
            result = ui.text(box, "", "profile:panel:result", 14f)
        }
        result.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        bar = dayBar(box, schedule.segments, schedule.parameter).also {
            box.removeView(it)
            box.addView(it, box.indexOfChild(result), it.layoutParams)
        }
        apply = ui.primary(box, s(when (panel.kind) {
            ClinicalProfileModel.PanelKind.ADD -> R.string.profile_panel_apply_add
            ClinicalProfileModel.PanelKind.MOVE_START -> R.string.profile_panel_apply
            ClinicalProfileModel.PanelKind.REMOVE -> R.string.profile_panel_apply_remove
        }), "profile:panel:apply", false) { model.applyPanel() }
        ui.secondary(box, s(R.string.profile_panel_cancel), "profile:panel:cancel", true) { model.cancelPanel() }
        // Typing an invalid value anywhere in this parameter disables Apply at once.
        refreshers.add { update() }
        update()
    }

    /** Opens the system time picker in 24 h; the chosen time is written as HH:MM into the panel field. */
    private fun pickTime(input: EditText, panel: ClinicalProfileModel.SegmentPanel, schedule: ParameterSchedule) {
        val typed = Regex("""^(\d{1,2}):(\d{2})$""").matchEntire(input.text.toString().trim())
        val start = typed?.let { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }
            ?: if (panel.kind == ClinicalProfileModel.PanelKind.MOVE_START) panel.segment.startMinute
            else schedule.segments.first { SegmentRef.of(it) == panel.segment }.let { (it.startMinute + it.endMinute) / 2 }
        TimePickerDialog(context, { _, hour, minute -> input.setText(ProfileTimes.format(hour * 60 + minute)) },
            (start / 60).coerceIn(0, 23), start % 60, true).show()
    }

    /**
     * Profile-wide limits (ADR 0025), in insulin units and independent of the glucose unit. Empty means not configured;
     * a version saved before limits existed shows them as unknown until the user types a value, which creates the new
     * content schema. They are confirmed together with the rest of the version.
     */
    private fun limits(editor: ProfileEditor, refresh: () -> Unit) {
        val card = groupCard(R.string.profile_limits_title, "profile:limits", R.string.profile_limits_explanation,
            "profile:limits:explanation")
        if (editor.start.limit(ProfileLimit.ROUND_STEP) == null) {
            ui.notice(card, s(R.string.profile_limits_not_in_schema_notice), "profile:limits:not_in_schema")
        }
        limitFields(card, ProfileFieldGroup.CALCULATION_LIMITS, refresh)
        trendRounding(card, editor, refresh)
    }

    /**
     * The rounding by the sensor arrow of content schema 11 (ADR 0090), under the rounding step it changes: a box shown
     * ticked only while the version declares `1`, then the maximum change in U. Ticking it proposes 0,5 U in an empty
     * maximum (owner decision of 2026-12-06); it is only stored with «Guardar». Unticked or never chosen, Bolo rounds
     * to the nearest step as before.
     */
    private fun trendRounding(card: LinearLayout, editor: ProfileEditor, refresh: () -> Unit) {
        val switchKey = ClinicalProfileModel.limitKey(ProfileLimit.TREND_ROUNDING_ENABLED)
        CheckBox(context).apply {
            tag = "profile:limit:${ProfileLimit.TREND_ROUNDING_ENABLED.code}"
            text = s(R.string.profile_trend_rounding_enabled)
            isEnabled = !model.busy
            isChecked = TrendRoundingForm.isOn(editor.content)
            // Attached after the initial state so rendering never declares anything.
            setOnCheckedChangeListener { _, checked -> model.setTrendRoundingEnabled(checked) }
            card.addView(this, LinearLayout.LayoutParams(-1, -2))
            Surfaces.switch(this)
        }
        ui.help(card, s(R.string.profile_trend_rounding_help), "profile:trend_rounding:help")
        model.error(switchKey)?.let {
            ui.notice(card, previewText(ProfileEditorField.Limit(ProfileLimit.TREND_ROUNDING_ENABLED)), "profile:preview:$switchKey")
        }
        limitField(card, TrendRoundingForm.MAX_CHANGE, refresh)
    }

    /**
     * Insulin action of content schema 3 (ADR 0027): curve, DIA and peak for the candidate IOB, with validation pending
     * and no default. A version without them shows them as unknown until the user chooses a curve or types a value.
     */
    private fun insulinAction(editor: ProfileEditor, refresh: () -> Unit) {
        val card = groupCard(R.string.profile_action_title, "profile:action", R.string.profile_action_explanation,
            "profile:action:explanation")
        if (editor.start.insulinCurve == null) {
            ui.notice(card, s(R.string.profile_action_not_in_schema_notice), "profile:action:not_in_schema")
        }
        if (actionCurve.size > 1) {
            card.addView(InsulinLeft(context).show(actionCurve), LinearLayout.LayoutParams(-1, dp(96)).apply { topMargin = dp(4) })
            ui.help(card, s(R.string.profile_action_curve_drawing), "profile:action:drawing")
        }
        ui.text(card, s(R.string.profile_action_curve_label), size = 14f, ink = R.color.secondary_text)
        val options = listOf<Pair<Setting<InsulinCurveCode>, String>>(Setting.NotConfigured to "none") +
            InsulinCurveCode.entries.map { Setting.Declared(it) to it.code }
        val group = RadioGroup(context).apply { orientation = RadioGroup.VERTICAL }
        // A version without a curve shows "not configured" checked; choosing it again changes nothing.
        val current = editor.content.insulinCurve ?: Setting.NotConfigured
        options.forEach { (curve, key) ->
            group.addView(RadioButton(context).apply {
                id = View.generateViewId()
                tag = "profile:curve:$key"
                text = curveSettingText(curve)
                Surfaces.radio(this)
                isEnabled = !model.busy
                isChecked = current == curve
            })
        }
        card.addView(group, LinearLayout.LayoutParams(-1, -2))
        // Attached after the initial check so rendering never declares a curve.
        options.forEachIndexed { index, (curve, _) ->
            (group.getChildAt(index) as RadioButton).setOnCheckedChangeListener { _, checked ->
                if (checked) {
                    model.setInsulinCurve(curve)
                    refresh()
                }
            }
        }
        ProfileLimit.of(ProfileFieldGroup.INSULIN_ACTION).forEach { limit ->
            limitField(card, limit, refresh, if (limit == ProfileLimit.INSULIN_PEAK) s(R.string.profile_action_peak_hint) else null)
        }
        // ADR 0130: the doses noted as NovoRapid act with their own peak.
        limitField(card, ProfileLimit.INSULIN_PEAK_NOVORAPID, refresh,
            s(R.string.profile_action_peak_novorapid_hint, org.bolusai.next.application.TestCalculation.NOVORAPID_PEAK_MINUTES))
    }

    /**
     * Fibre and Warsaw settings of content schema 4 (ADR 0029), with validation pending and no default. A factor of 0
     * switches its rule off; empty stays not configured and blocks a meal that would need the rule. The Warsaw strategy
     * of content schema 7 (ADR 0048) is chosen here too, never in Bolo, and nothing is preselected.
     */
    private fun nutritionRules(editor: ProfileEditor, refresh: () -> Unit) {
        val card = groupCard(R.string.profile_nutrition_title, "profile:nutrition", R.string.profile_nutrition_explanation,
            "profile:nutrition:explanation",
            R.drawable.ic_meal to DuoTone.AMBER, ProfileFieldGroup.NUTRITION_RULES)
        if (editor.start.limit(ProfileLimit.FIBER_FACTOR) == null) {
            ui.notice(card, s(R.string.profile_nutrition_not_in_schema_notice), "profile:nutrition:not_in_schema")
        }
        limitFields(card, ProfileFieldGroup.NUTRITION_RULES, refresh)
        warsawStrategy(card, editor, refresh)
        carbCurve(card, editor)
    }

    /**
     * The switch of the carb curve of content schema 12 (ADR 0095): a box shown ticked only while the version declares
     * `1`. Unticked or never chosen, the COB and its chart are the 4 h line of before. Stored only with «Guardar».
     */
    private fun carbCurve(card: LinearLayout, editor: ProfileEditor) {
        val key = ClinicalProfileModel.limitKey(ProfileLimit.CARB_CURVE_ENABLED)
        CheckBox(context).apply {
            tag = "profile:limit:${ProfileLimit.CARB_CURVE_ENABLED.code}"
            text = s(R.string.profile_carb_curve_enabled)
            isEnabled = !model.busy
            isChecked = CarbCurveForm.isOn(editor.content)
            // Attached after the initial state so rendering never declares anything.
            setOnCheckedChangeListener { _, checked -> model.setCarbCurveEnabled(checked) }
            card.addView(this, LinearLayout.LayoutParams(-1, -2))
            Surfaces.switch(this)
        }
        ui.help(card, s(R.string.profile_carb_curve_help), "profile:carb_curve:help")
        model.error(key)?.let {
            ui.notice(card, previewText(ProfileEditorField.Limit(ProfileLimit.CARB_CURVE_ENABLED)), "profile:preview:$key")
        }
    }

    /** Radio group of the Warsaw strategy (ADR 0048), built like the insulin curve: rendering never declares one. */
    private fun warsawStrategy(card: LinearLayout, editor: ProfileEditor, refresh: () -> Unit) {
        ui.text(card, s(R.string.profile_warsaw_strategy_label), size = 14f, ink = R.color.secondary_text)
        if (editor.start.warsawStrategy == null) {
            ui.notice(card, s(R.string.profile_warsaw_strategy_not_in_schema_notice), "profile:warsaw_strategy:not_in_schema")
        }
        val options = listOf<Pair<Setting<WarsawStrategyCode>, String>>(Setting.NotConfigured to "none") +
            WarsawStrategyCode.entries.map { Setting.Declared(it) to it.code }
        val group = RadioGroup(context).apply { orientation = RadioGroup.VERTICAL }
        val current = editor.content.warsawStrategy ?: Setting.NotConfigured
        options.forEach { (strategy, key) ->
            group.addView(RadioButton(context).apply {
                id = View.generateViewId()
                tag = "profile:warsaw_strategy:$key"
                text = when (strategy) {
                    Setting.NotConfigured -> s(R.string.profile_not_configured)
                    is Setting.Declared -> s(when (strategy.value) {
                        WarsawStrategyCode.AUTO -> R.string.profile_warsaw_strategy_auto
                        WarsawStrategyCode.NORMAL -> R.string.profile_warsaw_strategy_normal
                    })
                }
                Surfaces.radio(this)
                isEnabled = !model.busy
                isChecked = current == strategy
            })
        }
        card.addView(group, LinearLayout.LayoutParams(-1, -2))
        options.forEachIndexed { index, (strategy, _) ->
            (group.getChildAt(index) as RadioButton).setOnCheckedChangeListener { _, checked ->
                if (checked) {
                    model.setWarsawStrategy(strategy)
                    refresh()
                }
            }
        }
        ui.help(card, s(R.string.profile_warsaw_strategy_help), "profile:warsaw_strategy:help")
    }

    /**
     * IOB ceiling and minimum interval between boluses of content schema 5 (ADR 0033), with no default. `0` switches
     * each rule off; an empty ceiling stays not configured and blocks the calculation at that step.
     */
    private fun stackingSafety(editor: ProfileEditor, refresh: () -> Unit) {
        val card = groupCard(R.string.profile_stacking_title, "profile:stacking", R.string.profile_stacking_explanation,
            "profile:stacking:explanation",
            R.drawable.ic_shield to DuoTone.GREEN, ProfileFieldGroup.STACKING_SAFETY)
        if (editor.start.limit(ProfileLimit.MAX_IOB) == null) {
            ui.notice(card, s(R.string.profile_stacking_not_in_schema_notice), "profile:stacking:not_in_schema")
        }
        limitFields(card, ProfileFieldGroup.STACKING_SAFETY, refresh)
    }

    /**
     * Dual delivery (ADR 0038): whether Bolo starts with it on, the percentage given now and the minutes until the
     * second dose. Nothing is preselected; while they are empty Bolo cannot split a bolus and says why.
     */
    private fun dualDelivery(editor: ProfileEditor, refresh: () -> Unit) {
        val card = groupCard(R.string.profile_dual_title, "profile:dual", R.string.profile_dual_explanation,
            "profile:dual:explanation",
            R.drawable.ic_pen to DuoTone.BLUE, ProfileFieldGroup.DUAL_DELIVERY, ProfileFieldGroup.DUAL_AUTO)
        if (editor.start.limit(ProfileLimit.DUAL_PERCENT_NOW) == null) {
            ui.notice(card, s(R.string.profile_dual_not_in_schema_notice), "profile:dual:not_in_schema")
        }
        limitFields(card, ProfileFieldGroup.DUAL_DELIVERY, refresh)
        dualAuto(card, editor, refresh)
    }

    /**
     * The automatic dual bolus of content schema 10 (ADR 0089), in the «Bolo dual» card: a box shown on while an amount
     * is entered and the grams of fat and of protein. Ticking it proposes the amounts of the web (15 g and 20 g, owner
     * decision of 2026-12-06) in the empty fields; they are only stored with «Guardar». Unticking empties both.
     */
    private fun dualAuto(card: LinearLayout, editor: ProfileEditor, refresh: () -> Unit) {
        CheckBox(context).apply {
            tag = "profile:dual_auto"
            text = s(R.string.profile_dual_auto_enabled)
            isEnabled = !model.busy
            isChecked = DualAutoForm.isOn(editor.content)
            // Attached after the initial state so rendering never types anything.
            setOnCheckedChangeListener { _, checked -> model.setDualAutoEnabled(checked) }
            card.addView(this, LinearLayout.LayoutParams(-1, -2))
            Surfaces.switch(this)
        }
        ui.help(card, s(R.string.profile_dual_auto_help), "profile:dual_auto:help")
        limitFields(card, ProfileFieldGroup.DUAL_AUTO, refresh)
    }

    /**
     * Pre-bolus wait notice of content schema 8 (ADR 0069): the minutes to wait, the glucose below which no wait is
     * advised (in the profile's own unit) and the maximum age of the reading. No default; while any is empty Bolo says
     * that the wait is not configured and the dose does not change.
     */
    private fun preBolusWait(editor: ProfileEditor, refresh: () -> Unit) {
        val card = groupCard(R.string.profile_pre_bolus_title, "profile:pre_bolus", R.string.profile_pre_bolus_explanation,
            "profile:pre_bolus:explanation",
            R.drawable.ic_clock to DuoTone.BLUE, ProfileFieldGroup.PRE_BOLUS_WAIT, ProfileFieldGroup.PRE_BOLUS_NOVORAPID)
        if (editor.start.limit(ProfileLimit.PRE_BOLUS_WAIT) == null) {
            ui.notice(card, s(R.string.profile_pre_bolus_not_in_schema_notice), "profile:pre_bolus:not_in_schema")
        }
        // ADR 0129: one wait per insulin, then what both share.
        val waits = listOf(ProfileLimit.PRE_BOLUS_WAIT, ProfileLimit.PRE_BOLUS_WAIT_NOVORAPID)
        waits.forEach { limitField(card, it, refresh) }
        if (PreBolusForm.startingTexts(editor.content, model::input).isNotEmpty()) {
            ui.inline(card, s(R.string.profile_pre_bolus_propose), "profile:pre_bolus:propose", !model.busy) { model.proposePreBolusWaits() }
        }
        (ProfileLimit.of(ProfileFieldGroup.PRE_BOLUS_WAIT) - waits.toSet()).forEach { limitField(card, it, refresh) }
    }

    /**
     * Autosens of content schema 9 (ADR 0072): a switch shown off until the version declares it on, then the two ratios,
     * the usual daily dose and the carbohydrate absorption. Switching it on proposes the values of bolus_ai in the empty
     * fields (owner decision of 2026-12-05); they are only stored with «Guardar». An empty daily dose is allowed: the
     * seven-day average is used instead.
     */
    private fun autosens(editor: ProfileEditor, refresh: () -> Unit) {
        val card = groupCard(R.string.profile_autosens_title, "profile:autosens", R.string.profile_autosens_explanation,
            "profile:autosens:explanation",
            R.drawable.ic_chart to DuoTone.VIOLET, ProfileFieldGroup.AUTOSENS)
        if (editor.start.limit(ProfileLimit.AUTOSENS_ENABLED) == null) {
            ui.notice(card, s(R.string.profile_autosens_not_in_schema_notice), "profile:autosens:not_in_schema")
        }
        val switchKey = ClinicalProfileModel.limitKey(ProfileLimit.AUTOSENS_ENABLED)
        CheckBox(context).apply {
            tag = "profile:limit:${ProfileLimit.AUTOSENS_ENABLED.code}"
            text = s(R.string.profile_autosens_enabled)
            isEnabled = !model.busy
            isChecked = AutosensForm.isOn(editor.content)
            // Attached after the initial state so rendering never declares anything.
            setOnCheckedChangeListener { _, checked -> model.setAutosensEnabled(checked) }
            card.addView(this, LinearLayout.LayoutParams(-1, -2))
            Surfaces.switch(this)
        }
        if (editor.content.limit(ProfileLimit.AUTOSENS_ENABLED) !is ProfileValue.Entered) {
            ui.help(card, s(R.string.profile_autosens_switch_unset), "profile:autosens:switch_unset")
        }
        model.error(switchKey)?.let { ui.notice(card, previewText(ProfileEditorField.Limit(ProfileLimit.AUTOSENS_ENABLED)),
            "profile:preview:$switchKey") }
        AutosensForm.VALUE_FIELDS.forEach { limit ->
            limitField(card, limit, refresh,
                if (limit == ProfileLimit.TDD_TYPICAL) s(R.string.profile_autosens_tdd_help) else null)
        }
    }

    /**
     * The switch of the basal adjustment suggestion of content schema 13 (ADR 0096), in its own card: a box shown ticked
     * only while the version declares `1`. Unticked or never chosen, Basal and its notice suggest no change. Stored only
     * with «Guardar».
     */
    private fun basalAdjustment(editor: ProfileEditor) {
        val card = groupCard(R.string.profile_basal_adjustment_title, "profile:basal_adjustment",
            R.string.profile_basal_adjustment_help, "profile:basal_adjustment:help",
            R.drawable.ic_moon to DuoTone.GREEN)
        val key = ClinicalProfileModel.limitKey(ProfileLimit.BASAL_ADJUSTMENT_ENABLED)
        CheckBox(context).apply {
            tag = "profile:limit:${ProfileLimit.BASAL_ADJUSTMENT_ENABLED.code}"
            text = s(R.string.profile_basal_adjustment_enabled)
            isEnabled = !model.busy
            isChecked = BasalAdjustmentForm.isOn(editor.content)
            // Attached after the initial state so rendering never declares anything.
            setOnCheckedChangeListener { _, checked -> model.setBasalAdjustmentEnabled(checked) }
            card.addView(this, LinearLayout.LayoutParams(-1, -2))
            Surfaces.switch(this)
        }
        model.error(key)?.let {
            ui.notice(card, previewText(ProfileEditorField.Limit(ProfileLimit.BASAL_ADJUSTMENT_ENABLED)), "profile:preview:$key")
        }
    }

    /**
     * One group of settings. ADR 0126: the ones that are looked at now and then are folded under their icon; a group with
     * a value that is not valid is always open, so the cause that stops «Guardar» is in view.
     */
    private fun groupCard(title: Int, tag: String, help: Int, helpTag: String, icon: Pair<Int, DuoTone>? = null,
                          vararg groups: ProfileFieldGroup): LinearLayout {
        if (icon == null) {
            val card = ui.card(content, "$tag:card")
            ui.title(card, s(title), tag)
            ui.help(card, s(help), helpTag)
            return card
        }
        val wrong = groups.any { group -> ProfileLimit.of(group).any { model.error(ClinicalProfileModel.limitKey(it)) != null } }
        val kit = FormKit(context)
        val body = kit.fold(content, s(title), null, tag, wrong || tag in model.openGroups) {
            if (it) model.openGroups += tag else model.openGroups -= tag
        }
        kit.foldIcon(content, tag, icon.first, icon.second)
        ui.help(body, s(help), helpTag)
        return body
    }

    private fun limitFields(card: LinearLayout, group: ProfileFieldGroup, refresh: () -> Unit) =
        ProfileLimit.of(group).forEach { limitField(card, it, refresh) }

    private fun limitField(card: LinearLayout, limit: ProfileLimit, refresh: () -> Unit, hint: String? = null) {
        val line = ui.horizontal(card)
        TextView(context).apply {
            text = limitName(limit)
            textSize = 15f
            setTextColor(context.getColor(R.color.primary_text))
            line.addView(this, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        }
        // A glucose-dependent limit (ADR 0069) shows the version's own unit, or "?" until one is declared.
        val unit = limit.unitLabel(model.editor?.content?.glucoseUnit ?: Setting.NotConfigured) ?: "?"
        field(line, ProfileEditorField.Limit(limit), s(R.string.profile_param_with_unit, limitName(limit), unit),
            true, refresh, null, FieldLayout.INLINE, previewParent = card, suffix = unit)
        hint?.let { ui.help(card, it, "profile:hint:${limit.code}") }
    }

    private fun scheduleLines(schedule: ParameterSchedule, unit: Setting<GlucoseUnit>): String {
        val label = schedule.parameter.unitLabel(unit)
        return schedule.segments.joinToString("\n") {
            s(R.string.profile_segment, ProfileTimes.format(it.startMinute), ProfileTimes.format(it.endMinute), valueText(it.value, label))
        }
    }

    private sealed interface ProfileEditorField {
        val key: String
        data object Zone : ProfileEditorField { override val key = ClinicalProfileModel.TIME_ZONE }
        data class Value(val parameter: ProfileParameter, val segment: SegmentRef) : ProfileEditorField {
            override val key = ClinicalProfileModel.valueKey(parameter, segment)
        }
        data class Limit(val limit: ProfileLimit) : ProfileEditorField {
            override val key = ClinicalProfileModel.limitKey(limit)
        }
    }

    /** STACKED: caption above a full-width input. INLINE: a compact input (and unit) at the end of a row. */
    private enum class FieldLayout { STACKED, INLINE }

    /**
     * One text input. Its preview says what will be saved; it is shown only once the text changes or is not valid, so
     * untouched values do not repeat themselves, and it is always in the view tree for the parser's verdict.
     */
    private fun field(parent: LinearLayout, field: ProfileEditorField, caption: String, enabled: Boolean, refresh: () -> Unit,
                      hint: String? = null, layout: FieldLayout, previewParent: LinearLayout = parent, suffix: String? = null) {
        val title = if (layout == FieldLayout.STACKED) ui.text(parent, caption, size = 14f, ink = R.color.secondary_text) else null
        val initial = model.input(field.key)
        val input = EditText(context).apply {
            id = View.generateViewId()
            tag = when (field) {
                ProfileEditorField.Zone -> "profile:time_zone"
                is ProfileEditorField.Limit -> "profile:limit:${field.limit.code}"
                is ProfileEditorField.Value -> "profile:value:${field.key}"
            }
            // Text input on purpose: the shared parser decides; no locale keyboard coercion.
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            setText(initial)
            setHint(hint ?: if (layout == FieldLayout.INLINE) "—" else s(R.string.profile_not_configured))
            contentDescription = caption
            setTextColor(context.getColor(R.color.primary_text))
            setHintTextColor(context.getColor(R.color.secondary_text))
            minHeight = dp(52)
            if (layout == FieldLayout.INLINE) {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                minEms = 3
                textSize = 17f
            }
            isEnabled = enabled && !model.busy
        }
        if (layout == FieldLayout.INLINE) {
            parent.addView(input, LinearLayout.LayoutParams(dp(104), -2))
            suffix?.let { unit ->
                TextView(context).apply {
                    text = unit
                    textSize = 14f
                    setTextColor(context.getColor(R.color.secondary_text))
                    parent.addView(this, LinearLayout.LayoutParams(dp(64), -2).apply { marginStart = dp(6) })
                }
            }
        } else {
            parent.addView(input, LinearLayout.LayoutParams(-1, -2))
        }
        // ADR 0103: the kit's field box; an inline value keeps its larger figures.
        Surfaces.field(input)
        if (layout == FieldLayout.INLINE) input.textSize = 17f
        title?.labelFor = input.id
        val preview = ui.help(previewParent, "", "profile:preview:${field.key}")
        fun show() {
            preview.text = previewText(field)
            preview.isVisible = model.error(field.key) != null || model.input(field.key) != initial
            preview.setTextColor(context.getColor(if (model.error(field.key) != null) R.color.error_text else R.color.secondary_text))
        }
        show()
        // Entering the first limit upgrades the editor schema and changes the previews of the other limits too.
        refreshers.add { show() }
        input.doAfterTextChanged {
            model.setInput(field.key, it?.toString().orEmpty())
            show()
            refresh()
        }
    }

    private fun previewText(field: ProfileEditorField): String {
        model.error(field.key)?.let { failure ->
            return (
                AutosensForm.message(failure) ?: CalculationLimitsForm.message(failure)
                    ?: DualAutoForm.message(failure) ?: TrendRoundingForm.message(failure) ?: CarbCurveForm.message(failure)
                    ?: BasalAdjustmentForm.message(failure)
                )?.let { s(it, failure.code) }
                ?: s(R.string.profile_preview_error, failure.code)
        }
        val editor = model.editor ?: return ""
        return when (field) {
            ProfileEditorField.Zone -> when (val zone = editor.content.timeZone) {
                Setting.NotConfigured -> s(R.string.profile_preview_missing)
                is Setting.Declared -> s(R.string.profile_preview_value, zone.value.id)
            }
            is ProfileEditorField.Value -> when (val value = editor.content.schedule(field.parameter).segments
                .firstOrNull { SegmentRef.of(it) == field.segment }?.value) {
                is ProfileValue.Entered -> s(R.string.profile_preview_value,
                    valueText(value, field.parameter.unitLabel(editor.content.glucoseUnit)))
                else -> s(R.string.profile_preview_missing)
            }
            is ProfileEditorField.Limit -> when (val value = editor.content.limit(field.limit)) {
                is ProfileValue.Entered -> s(R.string.profile_preview_value,
                    valueText(value, field.limit.unitLabel(editor.content.glucoseUnit)))
                ProfileValue.NotConfigured -> s(R.string.profile_preview_missing)
                null -> s(when (field.limit.group) {
                    ProfileFieldGroup.CALCULATION_LIMITS -> R.string.profile_preview_unknown
                    ProfileFieldGroup.INSULIN_PEAK_NOVORAPID -> R.string.profile_action_peak_novorapid_preview_unknown
                    ProfileFieldGroup.INSULIN_ACTION -> R.string.profile_action_preview_unknown
                    ProfileFieldGroup.NUTRITION_RULES -> R.string.profile_nutrition_preview_unknown
                    ProfileFieldGroup.STACKING_SAFETY -> R.string.profile_stacking_preview_unknown
                    ProfileFieldGroup.DUAL_DELIVERY -> R.string.profile_dual_preview_unknown
                    ProfileFieldGroup.PRE_BOLUS_WAIT, ProfileFieldGroup.PRE_BOLUS_NOVORAPID -> R.string.profile_pre_bolus_preview_unknown
                    ProfileFieldGroup.AUTOSENS -> R.string.profile_autosens_preview_unknown
                    ProfileFieldGroup.DUAL_AUTO -> R.string.profile_dual_auto_preview_unknown
                    ProfileFieldGroup.TREND_ROUNDING -> R.string.profile_trend_rounding_preview_unknown
                    ProfileFieldGroup.CARB_CURVE -> R.string.profile_carb_curve_preview_unknown
                    ProfileFieldGroup.BASAL_ADJUSTMENT -> R.string.profile_basal_adjustment_preview_unknown
                })
            }
        }
    }

}
