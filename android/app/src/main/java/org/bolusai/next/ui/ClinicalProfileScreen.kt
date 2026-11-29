package org.bolusai.next.ui

import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.res.ColorStateList
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.core.view.isEmpty
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import org.bolusai.next.R
import org.bolusai.profile.*
import java.text.DateFormat
import java.util.Date

/**
 * Settings → Cálculo: local clinical profile capture (ADR 0012) with time segment editing (ADR 0013) and the review,
 * confirmation and revocation of saved data (ADR 0014). Appends to [content]; never clears the settings shell. It shows
 * values exactly with the unit of their own version, changes segments only through explicit actions and exposes no
 * calculation path: the status lines state what is saved and confirmed, nothing else (owner decision 2026-11-28).
 *
 * Layout (ADR 0013, section 19): one card per topic, values as name/value rows, each parameter's day as a bar with its
 * segments, one main action per screen and explanations as small text. Presentation only: the model, the rules and
 * what is saved or confirmed do not depend on it.
 */
internal class ClinicalProfileScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: ClinicalProfileModel,
    private val deviceZone: String?,
    /** Whether the technical block is open. Kept by the activity only while the section stays open (ADR 0016, A3). */
    private val detailsOpen: Boolean = false,
    private val onDetailsToggled: (Boolean) -> Unit = {},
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
        val decision = model.decision
        when {
            decision is ClinicalProfileModel.Decision.Review -> review(decision)
            model.historyOpen -> history()
            editor != null -> editor(editor)
            else -> current()
        }
        // The contract code stays in the view tree for traceability, inside the technical details (owner decision 2026-11-28).
        ui.text(content, ProfileVersion.NOT_APPROVED_CODE, "profile:block", 12f, ink = R.color.secondary_text).isVisible = detailsOpen
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Overview of the saved profile

    private fun current() {
        model.lastSaved?.let { ui.notice(content, s(R.string.profile_saved, it), "profile:saved") }
        confirmationNotice(content)
        when (val state = model.gate) {
            null, ProfileGateState.ReadPending -> {
                ui.text(content, s(R.string.profile_loading), "profile:status")
                undetermined(content)
            }
            is ProfileGateState.Missing -> {
                ui.text(content, s(R.string.profile_missing), "profile:status")
                ui.primary(content, s(R.string.profile_create), "profile:new", !model.busy) { model.startNew() }
            }
            is ProfileGateState.Unreadable -> {
                ui.notice(content, s(R.string.profile_read_failed, state.reason.code), "profile:status")
                undetermined(content)
                ui.secondary(content, s(R.string.profile_retry), "profile:retry", !model.busy && model.recording == null) {
                    model.retry()
                }
            }
            is ProfileGateState.Evaluated -> {
                val status = ui.card(content, "profile:status_card")
                gateStatus(status, state, "profile:gate")
                confirmationActions(status, state)
                ui.secondary(content, s(R.string.profile_edit, state.latest.version + 1), "profile:edit",
                    !model.busy && model.pending == null) { model.startEdit() }
                summary(state.latest.content, "profile:current")
                versionMeta(state.latest, "profile:current", latest = true)
                ui.secondary(content, s(R.string.profile_history_open), "profile:history",
                    !model.busy && model.pending == null) { model.openHistory() }
            }
        }
        unavailabilityBlock()
    }

    /**
     * ADR 0016, option A: contract codes of the state above, folded by default, one cause per line (A5). No new user
     * text (A6): the title is the one of Bolo's technical details and the explanation stays in the texts of E1 to E11.
     */
    private fun unavailabilityBlock() {
        val codes = ui.text(content, model.unavailability.lines.joinToString("\n"), "profile:unavailability", 12f,
            ink = R.color.secondary_text).apply {
            setTextIsSelectable(true)
            isVisible = detailsOpen
        }
        ui.inline(content, s(R.string.technical_details), "profile:unavailability:toggle", true) {
            codes.isVisible = !codes.isVisible
            content.findViewWithTag<View>("profile:block")?.isVisible = codes.isVisible
            onDetailsToggled(codes.isVisible)
        }
    }

    // ADR 0014, section 9: states, actions and outcomes of the data confirmation. Never clinical approval.

    private fun gateText(state: ProfileGateState.Evaluated): String {
        val version = state.latest.version
        val complete = state.completeness == ProfileCompleteness.Complete
        return when (state.confirmation) {
            is VersionConfirmation.Active -> state.gaps.filterIsInstance<CompletenessGap.TimeZoneUnrecognized>().firstOrNull()
                ?.let { s(R.string.profile_gate_confirmed_zone, version, it.id) }
                ?: s(R.string.profile_gate_confirmed, version)
            is VersionConfirmation.Revoked -> s(R.string.profile_gate_revoked, version)
            VersionConfirmation.Unconfirmed -> {
                val earlier = state.superseded.mapNotNull { it.profileVersion }.distinct().sorted()
                when {
                    earlier.isEmpty() -> s(if (complete) R.string.profile_gate_unconfirmed else R.string.profile_gate_incomplete, version)
                    earlier.size == 1 -> s(if (complete) R.string.profile_gate_superseded
                        else R.string.profile_gate_superseded_incomplete, version, earlier.single())
                    else -> s(if (complete) R.string.profile_gate_superseded_many
                        else R.string.profile_gate_superseded_many_incomplete, version, earlier.joinToString(", "))
                }
            }
        }
    }

    /** Current state of the latest version and, unless a confirmation is active, every missing item. */
    private fun gateStatus(parent: LinearLayout, state: ProfileGateState.Evaluated, tag: String) {
        val confirmed = state.confirmation is VersionConfirmation.Active && state.gaps.isEmpty()
        if (confirmed) ui.title(parent, gateText(state), tag, 16f) else ui.notice(parent, gateText(state), tag)
        if (state.confirmation !is VersionConfirmation.Active) gaps(parent, state, "$tag:gaps")
    }

    private fun gaps(parent: LinearLayout, state: ProfileGateState.Evaluated, tag: String) {
        if (state.gaps.isEmpty()) return
        ui.text(parent, s(R.string.profile_gaps_title), tag, bold = true)
        state.gaps.forEachIndexed { index, gap ->
            ui.text(parent, when (gap) {
                CompletenessGap.UnitNotDeclared -> s(R.string.profile_gap_unit)
                CompletenessGap.TimeZoneNotDeclared -> s(R.string.profile_gap_zone)
                is CompletenessGap.TimeZoneUnrecognized -> s(R.string.profile_gap_zone_unrecognized, gap.id)
                is CompletenessGap.ValueNotConfigured -> s(R.string.profile_gap_value,
                    parameterName(gap.parameter), s(R.string.profile_segment_range, minutes(gap.startMinute), minutes(gap.endMinute)))
            }, "$tag:$index", 14f).setPadding(dp(12), dp(2), 0, dp(2))
        }
    }

    /** Explicit, separate actions on the saved version; never inside the editor and never "save and confirm". */
    private fun confirmationActions(parent: LinearLayout, state: ProfileGateState.Evaluated) {
        val version = state.latest.version
        if (state.canConfirm) {
            ui.primary(parent, s(R.string.profile_review_open, version), "profile:review:open", model.canOpenReview) {
                model.openReview()
            }
            if (model.reviewBlocked) ui.notice(parent, s(R.string.profile_review_blocked), "profile:review:blocked")
        }
        val question = model.decision as? ClinicalProfileModel.Decision.Revoke
        if (question == null) {
            if (state.canRevoke) {
                ui.secondary(parent, s(R.string.profile_revoke_open, version), "profile:revoke:open",
                    !model.busy && model.pending == null) { model.proposeRevoke() }
            }
            return
        }
        ui.notice(parent, s(R.string.profile_revoke_question, question.version), "profile:revoke:question")
        if (model.recording != null) ui.text(parent, s(R.string.profile_revoke_recording), "profile:revoke:recording")
        ui.primary(parent, s(R.string.profile_revoke_confirm), "profile:revoke:confirm",
            !model.busy && model.undetermined == null) { model.revoke() }
        ui.secondary(parent, s(R.string.profile_revoke_cancel), "profile:revoke:cancel", !model.busy && model.recording == null) {
            model.cancelDecision()
        }
    }

    /** A pending operation whose outcome cannot be proven yet: neither success nor failure is shown. */
    private fun undetermined(parent: LinearLayout) {
        val reason = model.undetermined ?: return
        val kind = model.pending?.kind ?: return
        ui.notice(parent, s(if (kind == ConfirmationEventKind.CONFIRM) R.string.profile_review_undetermined
            else R.string.profile_revoke_undetermined, reason.code), "profile:undetermined")
    }

    private fun confirmationNotice(parent: LinearLayout) {
        val outcome = model.notice ?: return
        val state = model.evaluated
        val text = when (outcome) {
            is ClinicalProfileModel.ConfirmationNotice.Recorded -> when (outcome.kind) {
                ConfirmationEventKind.CONFIRM -> when {
                    !outcome.replayed -> s(R.string.profile_notice_confirmed, outcome.version)
                    // A historical retry is never presented as a new confirmation.
                    state?.record?.revocationOf(outcome.seq) != null -> s(R.string.profile_notice_confirm_replayed_revoked)
                    else -> s(R.string.profile_notice_confirm_replayed, outcome.version)
                }
                ConfirmationEventKind.REVOKE -> s(if (outcome.replayed) R.string.profile_notice_revoke_replayed
                    else R.string.profile_notice_revoked, outcome.version)
            }
            is ClinicalProfileModel.ConfirmationNotice.Failed -> failureText(outcome, state)
        }
        ui.notice(parent, text, "profile:confirmation:notice")
        if (outcome is ClinicalProfileModel.ConfirmationNotice.Failed) {
            ui.help(parent, s(R.string.profile_notice_code, outcome.reason.code), "profile:confirmation:code")
            if (outcome.reason == ProfileFailure.CONFIRMATION_INCOMPLETE && state != null) gaps(parent, state, "profile:confirmation:gaps")
        }
    }

    private fun failureText(notice: ClinicalProfileModel.ConfirmationNotice.Failed, state: ProfileGateState.Evaluated?): String {
        val confirm = notice.kind == ConfirmationEventKind.CONFIRM
        val newer = state?.latest?.version?.takeIf { it > notice.version }
        return when (notice.reason) {
            ProfileFailure.CONFIRMATION_STALE_VERSION -> when {
                newer == null -> s(R.string.profile_notice_stale_unknown)
                confirm -> s(R.string.profile_notice_stale, newer)
                else -> s(R.string.profile_notice_revoke_stale, newer)
            }
            ProfileFailure.CONFIRMATION_STATE_CHANGED -> s(if (confirm) R.string.profile_notice_state_changed
                else R.string.profile_notice_revoke_state_changed)
            ProfileFailure.CONFIRMATION_ALREADY_ACTIVE -> s(R.string.profile_notice_already_active, notice.version)
            ProfileFailure.CONFIRMATION_INCOMPLETE -> s(R.string.profile_notice_incomplete, notice.version)
            ProfileFailure.CONFIRMATION_NOT_ACTIVE -> s(R.string.profile_notice_not_active)
            ProfileFailure.CONFIRMATION_OPERATION_MISMATCH -> s(R.string.profile_notice_mismatch)
            else -> s(if (confirm) R.string.profile_notice_write_failed else R.string.profile_notice_revoke_failed,
                notice.reason.code)
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Read-only content of one version, shared by the overview, the review and the history

    /**
     * Every value of [body] grouped in cards. Each parameter shows its day as a bar and one row per segment; nothing is
     * summarised away. In the review an explicit 0 is highlighted without being judged.
     */
    private fun summary(body: ProfileContent, prefix: String, review: Boolean = false) {
        body.schedules.forEach { schedule -> scheduleCard(body, schedule, prefix, review) }

        val general = ui.card(content, "$prefix:general")
        ui.title(general, s(R.string.profile_general_title))
        ui.row(general, s(R.string.profile_unit_label), unitText(body.glucoseUnit), "$prefix:unit")
        ui.row(general, s(R.string.profile_zone_short), when (val zone = body.timeZone) {
            Setting.NotConfigured -> s(R.string.profile_not_configured)
            is Setting.Declared -> zone.value.id
        }, "$prefix:zone")

        limitCard(body, prefix, R.string.profile_limits_title, "$prefix:limits", ProfileFieldGroup.CALCULATION_LIMITS)
        limitCard(body, prefix, R.string.profile_action_title, "$prefix:action", ProfileFieldGroup.INSULIN_ACTION) { card ->
            ui.row(card, s(R.string.profile_action_curve_label), body.insulinCurve?.let(::curveSettingText)
                ?: s(R.string.profile_action_not_in_schema), "$prefix:action:curve")
        }
        limitCard(body, prefix, R.string.profile_nutrition_title, "$prefix:nutrition", ProfileFieldGroup.NUTRITION_RULES)
        limitCard(body, prefix, R.string.profile_stacking_title, "$prefix:stacking", ProfileFieldGroup.STACKING_SAFETY)
    }

    private fun scheduleCard(body: ProfileContent, schedule: ParameterSchedule, prefix: String, review: Boolean) {
        val parameter = schedule.parameter
        val unit = parameter.unitLabel(body.glucoseUnit)
        val card = ui.card(content, "$prefix:card:${parameter.code}")
        val header = ui.horizontal(card)
        TextView(context).apply {
            text = unit?.let { s(R.string.profile_param_with_unit, parameterName(parameter), it) } ?: parameterName(parameter)
            tag = "$prefix:param:${parameter.code}"
            textSize = 17f
            setTextColor(context.getColor(R.color.primary_text))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            header.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
        TextView(context).apply {
            text = schedule.singleAllDay?.let { s(R.string.profile_all_day, valueText(it.value, unit)) }
                ?: s(R.string.profile_segment_count, schedule.segments.size)
            tag = "$prefix:${parameter.code}"
            textSize = 14f
            gravity = Gravity.END
            setTextColor(context.getColor(R.color.secondary_text))
            header.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
        dayBar(card, schedule.segments)
        // A single all-day value is already in the header; the review still lists it to be read and confirmed.
        if (!review && schedule.singleAllDay != null) return
        schedule.segments.forEach { segment ->
            val key = ClinicalProfileModel.valueKey(parameter, SegmentRef.of(segment))
            val value = segment.value
            val zero = review && value is ProfileValue.Entered && value.decimal.text == "0"
            ui.row(card, s(R.string.profile_segment_range, minutes(segment.startMinute), minutes(segment.endMinute)),
                if (zero) s(R.string.profile_review_zero_value, valueText(value, unit)) else valueText(value, unit),
                "$prefix:segment:$key", strong = zero)
        }
    }

    private fun dayBar(parent: LinearLayout, segments: List<TimeSegment>): DayBarView = DayBarView(context).apply {
        this.segments = blocks(segments)
        parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(6) })
    }

    private fun blocks(segments: List<TimeSegment>) = segments.map {
        DayBarView.Block(it.startMinute, it.endMinute, (it.value as? ProfileValue.Entered)?.decimal?.text)
    }

    private fun limitCard(body: ProfileContent, prefix: String, title: Int, tag: String, group: ProfileFieldGroup,
                          first: (LinearLayout) -> Unit = {}) {
        val card = ui.card(content, tag)
        ui.title(card, s(title))
        first(card)
        ProfileLimit.of(group).forEach { limit -> ui.row(card, limitName(limit), limitValue(body, limit), "$prefix:limit:${limit.code}") }
    }

    /** Version, date, origin, writer and fingerprint: small, at the end, for traceability. */
    private fun versionMeta(version: ProfileVersion, prefix: String, latest: Boolean): LinearLayout {
        val card = ui.card(content, "$prefix:meta", R.color.page_background)
        ui.text(card, s(if (latest) R.string.profile_history_latest else R.string.profile_history_version, version.version),
            "$prefix:version", 14f, bold = true)
        ui.help(card, s(R.string.profile_created_at, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM)
            .format(Date(version.createdAtEpochMs))), "$prefix:created")
        ui.help(card, when (version.origin) {
            ProfileOrigin.RESTORED -> s(R.string.profile_origin_restored, version.restoredFrom!!)
            else -> version.restoredFrom?.let { s(R.string.profile_origin_manual_from, it) } ?: s(R.string.profile_origin_manual)
        }, "$prefix:origin")
        ui.help(card, s(R.string.profile_writer, version.writer), "$prefix:writer")
        ui.help(card, s(R.string.profile_fingerprint, version.contentSha256.take(16)), "$prefix:sha")
        return card
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Review and confirmation

    /**
     * Read-only review built from a fresh read: version, short fingerprint, unit, zone and every segment of every
     * parameter, with explicit zeros highlighted. Confirming sends exactly this version and fingerprint.
     */
    private fun review(review: ClinicalProfileModel.Decision.Review) {
        confirmationNotice(content)
        val state = model.gate
        val target = review.target
        when {
            state == null || state == ProfileGateState.ReadPending -> {
                ui.text(content, s(R.string.profile_loading), "profile:review:status")
                undetermined(content)
            }
            state is ProfileGateState.Unreadable -> {
                ui.notice(content, s(R.string.profile_read_failed, state.reason.code), "profile:review:status")
                undetermined(content)
                ui.secondary(content, s(R.string.profile_retry), "profile:review:retry", !model.busy && model.recording == null) {
                    model.retry()
                }
            }
            state is ProfileGateState.Missing -> ui.text(content, s(R.string.profile_missing), "profile:review:status")
            state is ProfileGateState.Evaluated && target != null && state.latest.version == target.version -> {
                val version = state.latest
                ui.title(content, s(R.string.profile_review_title, version.version), "profile:review:title", 18f)
                val intro = ui.card(content, "profile:review:intro")
                ui.text(intro, s(R.string.profile_review_explanation), "profile:review:explanation")
                gateStatus(intro, state, "profile:review:gate")
                val sha = version.contentSha256
                ui.help(intro, s(R.string.profile_review_identity, version.version, DateFormat.getDateTimeInstance(
                    DateFormat.MEDIUM, DateFormat.SHORT).format(Date(version.createdAtEpochMs)), "${sha.take(4)}…${sha.takeLast(4)}"),
                    "profile:review:identity")
                summary(version.content, "profile:review", review = true)
                val retrying = model.pending != null
                if (model.recording != null) ui.text(content, s(R.string.profile_review_recording), "profile:review:recording")
                ui.primary(content, s(R.string.profile_review_confirm, target.version), "profile:review:confirm",
                    !model.busy && !model.reviewBlocked && model.undetermined == null && (state.canConfirm || retrying)) {
                    model.confirm()
                }
            }
            else -> ui.text(content, s(R.string.profile_loading), "profile:review:status")
        }
        ui.secondary(content, s(R.string.profile_review_back), "profile:review:back", !model.busy && model.recording == null) {
            model.cancelDecision()
        }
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
    })

    /** A version without the field has it "unknown", never "not configured" and never a value from another version. */
    private fun limitValue(body: ProfileContent, limit: ProfileLimit): String = when (val value = body.limit(limit)) {
        null -> s(notInSchema(limit))
        else -> valueText(value, limit.unitLabel)
    }

    private fun notInSchema(limit: ProfileLimit): Int = when (limit.group) {
        ProfileFieldGroup.CALCULATION_LIMITS -> R.string.profile_limit_not_in_schema
        ProfileFieldGroup.INSULIN_ACTION -> R.string.profile_action_not_in_schema
        ProfileFieldGroup.NUTRITION_RULES -> R.string.profile_nutrition_not_in_schema
        ProfileFieldGroup.STACKING_SAFETY -> R.string.profile_stacking_not_in_schema
    }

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
        // A value is only ever shown with the unit of the version that stores it.
        is ProfileValue.Entered -> unit?.let { s(R.string.profile_value_with_unit, value.decimal.text, it) } ?: value.decimal.text
    }

    private fun unitText(unit: Setting<GlucoseUnit>) = when (unit) {
        Setting.NotConfigured -> s(R.string.profile_not_configured)
        is Setting.Declared -> unit.value.code
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Editor

    private fun editor(editor: ProfileEditor) {
        ui.title(content, s(R.string.profile_editor_title, editor.nextVersion), "profile:editor:title", 18f)
        val origin = ui.help(content, "", "profile:editor:origin")
        fun originText() = editor.restoredFrom?.let {
            val current = model.editor ?: editor
            s(if (current.origin == ProfileOrigin.RESTORED) R.string.profile_editor_origin_restored
                else R.string.profile_editor_origin_manual_from, it)
        }.orEmpty()
        origin.text = originText()
        origin.visibility = if (editor.restoredFrom == null) View.GONE else View.VISIBLE
        val status = ui.help(content, statusText(), "profile:editor:status").apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        model.editFailure?.let { ui.notice(content, s(R.string.profile_edit_failed, it.code), "profile:edit_failure") }

        var save: Button? = null
        refreshers.clear()
        fun refresh() {
            status.text = statusText()
            origin.text = originText()
            save?.let { ui.enable(it, model.canSave) }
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

        save = ui.primary(content, s(R.string.profile_save, editor.nextVersion), "profile:save", model.canSave) { model.save() }
        ui.secondary(content, s(R.string.profile_discard), "profile:discard", !model.busy) {
            if (model.dirty) AlertDialog.Builder(context).setMessage(R.string.profile_discard_question)
                .setNegativeButton(R.string.draft_keep, null)
                .setPositiveButton(R.string.draft_discard) { _, _ -> model.closeEditor() }.show()
            else model.closeEditor()
        }
        if (model.latest != null) ui.inline(content, s(R.string.profile_history_open), "profile:history", !model.busy) {
            model.openHistory()
        }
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
                minHeight = dp(48)
                setTextColor(context.getColor(R.color.primary_text))
                buttonTintList = ColorStateList.valueOf(context.getColor(R.color.accent))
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
        deviceZone?.let { zone ->
            ui.inline(card, s(R.string.profile_device_zone, zone), "profile:device_zone", !model.busy) {
                content.findViewWithTag<EditText>("profile:time_zone")?.setText(zone)
            }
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
        dayBar(card, schedule.segments)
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
        bar = dayBar(box, schedule.segments).also {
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
                minHeight = dp(48)
                setTextColor(context.getColor(R.color.primary_text))
                buttonTintList = ColorStateList.valueOf(context.getColor(R.color.accent))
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
    }

    /**
     * Fibre and Warsaw settings of content schema 4 (ADR 0029), with validation pending and no default. A factor of 0
     * switches its rule off; empty stays not configured and blocks a meal that would need the rule.
     */
    private fun nutritionRules(editor: ProfileEditor, refresh: () -> Unit) {
        val card = groupCard(R.string.profile_nutrition_title, "profile:nutrition", R.string.profile_nutrition_explanation,
            "profile:nutrition:explanation")
        if (editor.start.limit(ProfileLimit.FIBER_FACTOR) == null) {
            ui.notice(card, s(R.string.profile_nutrition_not_in_schema_notice), "profile:nutrition:not_in_schema")
        }
        limitFields(card, ProfileFieldGroup.NUTRITION_RULES, refresh)
    }

    /**
     * IOB ceiling and minimum interval between boluses of content schema 5 (ADR 0033), with no default. `0` switches
     * each rule off; an empty ceiling stays not configured and blocks the calculation at that step.
     */
    private fun stackingSafety(editor: ProfileEditor, refresh: () -> Unit) {
        val card = groupCard(R.string.profile_stacking_title, "profile:stacking", R.string.profile_stacking_explanation,
            "profile:stacking:explanation")
        if (editor.start.limit(ProfileLimit.MAX_IOB) == null) {
            ui.notice(card, s(R.string.profile_stacking_not_in_schema_notice), "profile:stacking:not_in_schema")
        }
        limitFields(card, ProfileFieldGroup.STACKING_SAFETY, refresh)
    }

    private fun groupCard(title: Int, tag: String, help: Int, helpTag: String): LinearLayout {
        val card = ui.card(content, "$tag:card")
        ui.title(card, s(title), tag)
        ui.help(card, s(help), helpTag)
        return card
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
        field(line, ProfileEditorField.Limit(limit), s(R.string.profile_param_with_unit, limitName(limit), limit.unitLabel),
            true, refresh, null, FieldLayout.INLINE, previewParent = card, suffix = limit.unitLabel)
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
        model.error(field.key)?.let { return s(R.string.profile_preview_error, it.code) }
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
                is ProfileValue.Entered -> s(R.string.profile_preview_value, valueText(value, field.limit.unitLabel))
                ProfileValue.NotConfigured -> s(R.string.profile_preview_missing)
                null -> s(when (field.limit.group) {
                    ProfileFieldGroup.CALCULATION_LIMITS -> R.string.profile_preview_unknown
                    ProfileFieldGroup.INSULIN_ACTION -> R.string.profile_action_preview_unknown
                    ProfileFieldGroup.NUTRITION_RULES -> R.string.profile_nutrition_preview_unknown
                    ProfileFieldGroup.STACKING_SAFETY -> R.string.profile_stacking_preview_unknown
                })
            }
        }
    }

    private fun statusText(): String = when {
        model.saving -> s(R.string.profile_status_saving)
        model.failure == ProfileFailure.CONFLICT -> s(R.string.profile_status_conflict, ProfileFailure.CONFLICT.code)
        model.failure != null -> s(R.string.profile_status_failed, model.failure!!.code)
        else -> s(R.string.profile_status_unsaved)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // History

    private fun history() {
        when (val state = model.gate) {
            null, ProfileGateState.ReadPending -> ui.text(content, s(R.string.profile_loading), "profile:history:status")
            is ProfileGateState.Missing -> ui.text(content, s(R.string.profile_missing), "profile:history:status")
            is ProfileGateState.Unreadable -> {
                ui.notice(content, s(R.string.profile_read_failed, state.reason.code), "profile:history:status")
                ui.secondary(content, s(R.string.profile_retry), "profile:retry", true) { model.retry() }
            }
            is ProfileGateState.Evaluated -> {
                val loaded = state.record.history as ProfileHistory.Loaded
                ui.title(content, s(R.string.profile_history_title, loaded.versions.size), "profile:history:status", 18f)
                val status = ui.card(content, "profile:history:status_card")
                gateStatus(status, state, "profile:history:gate")
                // Reachable from an open editor: the review action stays visible but blocked while it has changes.
                if (state.canConfirm) {
                    ui.primary(status, s(R.string.profile_review_open, state.latest.version), "profile:review:open",
                        model.canOpenReview) { model.openReview() }
                    if (model.reviewBlocked) ui.notice(status, s(R.string.profile_review_blocked), "profile:review:blocked")
                }
                model.restoreFailure?.let { ui.notice(content, s(R.string.profile_restore_failed, it.code), "profile:restore:failure") }
                loaded.versions.forEach { version ->
                    val prefix = "profile:history:${version.version}"
                    confirmationHistory(versionMeta(version, prefix, version == loaded.latest), state.record, version, loaded.latest)
                    summary(version.content, prefix)
                    if (version != loaded.latest) restoreAction(version, loaded.latest, state.record)
                }
            }
        }
        ui.secondary(content, s(if (model.editor != null) R.string.profile_history_back_editor else R.string.profile_history_close),
            "profile:history:close", true) { model.closeHistory() }
    }

    /** Confirmations and revocations of [version] in seq order; dates are device time and only informative. */
    private fun confirmationHistory(parent: LinearLayout, record: ProfileRecord, version: ProfileVersion, latest: ProfileVersion) {
        val prefix = "profile:history:${version.version}:event"
        fun date(event: ConfirmationEvent) =
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(event.recordedAtEpochMs))
        record.events.filter { it.kind == ConfirmationEventKind.CONFIRM && it.profileVersion == version.version }.forEach { event ->
            ui.text(parent, s(R.string.profile_history_confirmed, date(event)), "$prefix:${event.seq}", 14f)
            val revocation = record.revocationOf(event.seq)
            when {
                revocation != null -> ui.text(parent, s(R.string.profile_history_revoked, date(revocation)),
                    "$prefix:${revocation.seq}", 14f)
                version != latest -> ui.text(parent, s(R.string.profile_history_superseded, latest.version),
                    "$prefix:${event.seq}:superseded", 14f)
            }
        }
    }

    private fun restoreAction(version: ProfileVersion, latest: ProfileVersion, record: ProfileRecord) {
        if (model.restoreCandidate != version.version) {
            ui.secondary(content, s(R.string.profile_history_restore, version.version),
                "profile:history:${version.version}:restore", true) { model.proposeRestore(version.version) }
            return
        }
        val lines = mutableListOf(s(R.string.profile_restore_question, version.version, latest.version + 1))
        if (version.content.glucoseUnit != latest.content.glucoseUnit) {
            lines.add(s(R.string.profile_restore_unit_warning, version.version,
                unitText(version.content.glucoseUnit), unitText(latest.content.glucoseUnit)))
        }
        // A restored version is new and never inherits the confirmation of its source (ADR 0014, C5).
        if (record.confirmationOf(version.version) is VersionConfirmation.Active) {
            lines.add(s(R.string.profile_restore_no_inherit, version.version))
        }
        val pending = model.dirty
        if (pending) lines.add(s(R.string.profile_restore_discard_warning))
        ui.notice(content, lines.joinToString("\n"), "profile:restore:question")
        ui.primary(content, s(if (pending) R.string.profile_restore_confirm_discard else R.string.profile_restore_confirm,
            version.version), "profile:restore:confirm", true) { model.confirmRestore() }
        ui.secondary(content, s(R.string.profile_restore_cancel), "profile:restore:cancel", true) { model.cancelRestore() }
    }
}
