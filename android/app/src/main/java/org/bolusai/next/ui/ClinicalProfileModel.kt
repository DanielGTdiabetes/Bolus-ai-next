package org.bolusai.next.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.ViewModel
import org.bolusai.next.profile.AndroidOperationIds
import org.bolusai.profile.*
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lifecycle state and worker dispatch for the settings form of Settings → Cálculo (ADR 0012, 0013, 0014 and 0034: the
 * form is always open and «Guardar» saves and puts complete settings in use). Shared use cases, segment operations and
 * the confirmation gate own every rule; this model only keeps what the user sees and decided.
 * Nothing here reads the profile for calculation, recommendation or treatment, and no state allows either.
 */
internal class ClinicalProfileModel(
    private val useCases: ClinicalProfiles,
    private val storage: Closeable,
    restored: Bundle?,
    private val ids: OperationIds = AndroidOperationIds,
) : ViewModel() {
    private val worker = Executors.newSingleThreadExecutor()
    private val disposed = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    var changed: (() -> Unit)? = null

    /** Gate state of the last completed read (ADR 0014, section 2). Null while no read is proven yet (E1). */
    var gate: ProfileGateState? = null
        private set

    /** Versions of the same read, for the editor and the history. A failed read is never shown as missing. */
    val history: ProfileHistory?
        get() = when (val state = gate) {
            null, ProfileGateState.ReadPending -> null
            is ProfileGateState.Unreadable -> ProfileHistory.Failed(state.reason)
            is ProfileGateState.Missing -> ProfileHistory.Missing
            is ProfileGateState.Evaluated -> state.record.history
        }

    val evaluated: ProfileGateState.Evaluated? get() = gate as? ProfileGateState.Evaluated

    /**
     * Contract v2 report of the state shown now (ADR 0016, A2). Derived on every access from [gate], so it can never
     * keep the causes of an earlier state; it reads nothing and allows nothing.
     */
    val unavailability: ProfileUnavailabilityBlock get() = ProfileUnavailabilityBlock.of(gate)
    private var reading = false
    /**
     * Every task that produces a gate state takes a new token. The single worker runs tasks in order, and only the
     * newest task may replace the state, so an older asynchronous result never paints over a later one.
     */
    private var stateToken = 0L

    var editor: ProfileEditor? = null
        private set
    /** Raw text per field key ("time_zone", [valueKey] or [limitKey]). Invalid text never reaches the editor content. */
    private val inputs = mutableMapOf<String, String>()
    private val errors = mutableMapOf<String, ProfileFailure>()

    /** Open panel (add a segment, move its start or remove it). Saved with the activity state (ADR 0013, section 10). */
    var panel: SegmentPanel? = null
        private set
    /** The groups of the form that are open; it only decides what is drawn. */
    val openGroups = mutableSetOf<String>()
    var panelText = ""
        private set
    /** Last rejected editing operation, for example a stale interval. Cleared by the next successful edit. */
    var editFailure: ProfileFailure? = null
        private set
    /** Saved editor state that could not be proven on recreation. The editor is discarded, never repaired. */
    var recoveryFailure: ProfileFailure? = null
        private set
    /** A save is in flight. */
    var saving = false
        private set
    /** Saving or recording: incompatible actions stay blocked until the result arrives. */
    val busy: Boolean get() = saving || recording != null
    var failure: ProfileFailure? = null
        private set
    var lastSaved: Long? = null
        private set

    /** The whole request of the current intention: created once, reused by every retry and kept across recreation. */
    var pending: PendingOperation? = null
        private set
    /** The pending request whose write is in flight. */
    var recording: PendingOperation? = null
        private set
    /** The read that should resolve [pending] is not proven: neither success nor failure is claimed. */
    var undetermined: ProfileFailure? = null
        private set
    /** Outcome of the last confirmation or revocation, always rendered next to the current state. */
    var notice: ConfirmationNotice? = null
        private set
    /** Saved confirmation state that could not be decoded; the pending operation is discarded visibly. */
    var confirmationRecoveryFailure: ProfileFailure? = null
        private set

    init { restored?.let { restore(it) } }

    val latest: ProfileVersion? get() = (history as? ProfileHistory.Loaded)?.latest
    fun input(key: String): String = inputs[key].orEmpty()
    fun error(key: String): ProfileFailure? = errors[key]
    val hasInputErrors: Boolean get() = errors.isNotEmpty()

    /** Unsaved work that a restoration or a discard would lose. */
    val dirty: Boolean
        get() = editor?.let {
            errors.isNotEmpty() || panel != null || it.content != (latest?.content ?: ProfileContent.empty())
        } == true

    val canSave: Boolean
        get() {
            val current = editor ?: return false
            // An open panel holds text that is not applied yet: never save around it.
            if (busy || errors.isNotEmpty() || panel != null) return false
            // Only against a proven stored state: a failed or pending read never allows saving (fail closed).
            if (history !is ProfileHistory.Loaded && history != ProfileHistory.Missing) return false
            if (current.glucoseDependentValuesLocked && current.content.hasGlucoseDependentValues) return false
            return latest?.let { current.content != it.content } ?: current.changed
        }

    /**
     * Called while rendering: never notifies synchronously, so a render cannot re-enter itself. A pending operation
     * kept across recreation is resolved by its identity before anything else (ADR 0014, section 9.3).
     */
    fun ensureLoaded() {
        if (gate != null || reading) return
        if (pending != null) resolvePending(notify = false) else read(notify = false)
    }

    fun retry() = if (pending != null) resolvePending(notify = true) else read(notify = true)

    /**
     * ADR 0073: the use cases over the same repository, for accepting an ISF suggestion, which saves and puts in use a
     * new version with exactly the steps of [saveAndUse]. Call [reloadStored] afterwards.
     */
    val profiles: ClinicalProfiles get() = useCases

    /**
     * ADR 0073: the settings were saved outside this form. Reads them again and, when the form holds no unsaved work,
     * reopens it on them; unsaved work is kept, and saving it later answers with the existing conflict.
     */
    fun reloadStored() {
        if (disposed.get() || busy || pending != null) return
        if (!dirty) {
            editor = null
            inputs.clear()
            errors.clear()
            closePanel()
            editFailure = null
            failure = null
        }
        read(notify = true)
    }

    private fun read(notify: Boolean) {
        if (disposed.get()) return
        val token = ++stateToken
        reading = true
        gate = null
        if (notify) changed?.invoke()
        worker.execute {
            val result = useCases.readState()
            main.post {
                // A superseded read must not paint a late result.
                if (disposed.get() || token != stateToken) return@post
                reading = false
                applyState(result)
                useAfterSave()
                autoOpen()
                changed?.invoke()
            }
        }
    }

    /** Set by [saveAndUse] until the read after the save shows the saved settings; then they are put in use. */
    private var useSaved: Long? = null

    private fun useAfterSave() {
        val version = useSaved ?: return
        useSaved = null
        val state = evaluated ?: return
        // Only the settings this save wrote, read back from storage, complete and not yet in use.
        if (state.latest.version != version || !state.canConfirm || pending != null) return
        record(PendingOperation(useCases.confirmRequest(state, ids.next()), version), notify = false)
    }

    /** Applies a proven state. Nothing is open against it: the form reopens from it and a pending use resolves by identity. */
    private fun applyState(state: ProfileGateState) {
        gate = state
    }

    /**
     * ADR 0034: the settings are always a form. Once a read settles and nothing is being saved or recorded, the form
     * opens on the stored settings (empty when there are none). Notices of the last save stay visible.
     */
    private fun autoOpen() {
        // A pending use does not hide the form: «Guardar» is how it is retried.
        if (editor != null || recording != null || saving) return
        when (val stored = history) {
            ProfileHistory.Missing -> load(useCases.newProfile())
            is ProfileHistory.Loaded -> load(useCases.edit(stored))
            else -> Unit
        }
    }

    private fun load(next: ProfileEditor) {
        editor = next
        inputs.clear()
        errors.clear()
        closePanel()
        editFailure = null
        recoveryFailure = null
        inputs[TIME_ZONE] = (next.content.timeZone as? Setting.Declared)?.value?.id.orEmpty()
        next.content.schedules.forEach { schedule ->
            schedule.segments.forEach { inputs[valueKey(schedule.parameter, SegmentRef.of(it))] = canonicalText(it.value) }
        }
        // A schema 1 version has no limits: its fields start empty and stay unknown unless the user types a value.
        ProfileLimit.entries.forEach { inputs[limitKey(it)] = canonicalText(next.content.limit(it) ?: ProfileValue.NotConfigured) }
        failure = null
    }

    /**
     * Changing the unit clears every glucose-dependent value, keeps every boundary and locks those schedules
     * (ADR 0012 section 4.4, ADR 0013 section 6). Pending text typed under the old unit is discarded, never applied.
     */
    fun setUnit(unit: Setting<GlucoseUnit>) {
        val current = editor ?: return
        if (busy || current.content.glucoseUnit == unit) return
        val next = current.copy(content = current.content.withGlucoseUnit(unit))
        next.content.schedules.filter { it.parameter.glucoseDependent }.forEach { schedule ->
            dropKeys(schedule.parameter)
            schedule.segments.forEach { inputs[valueKey(schedule.parameter, SegmentRef.of(it))] = "" }
        }
        // A glucose-dependent limit (ADR 0069) is cleared with the unit too, pending text included.
        ProfileLimit.entries.filter { it.glucoseDependent }.forEach {
            inputs[limitKey(it)] = ""
            errors.remove(limitKey(it))
        }
        if (panel?.parameter?.glucoseDependent == true) closePanel()
        editor = next
        failure = null
        editFailure = null
        changed?.invoke()
    }

    /** Declares the insulin curve (ADR 0027). Choosing "not configured" on a version without a curve changes nothing. */
    fun setInsulinCurve(curve: Setting<InsulinCurveCode>) {
        val current = editor ?: return
        if (busy || current.content.insulinCurve == curve) return
        editor = current.withInsulinCurve(curve)
        failure = null
        editFailure = null
        changed?.invoke()
    }

    /** Declares the Warsaw strategy (ADR 0048). Choosing "not chosen" on a version without one changes nothing. */
    fun setWarsawStrategy(strategy: Setting<WarsawStrategyCode>) {
        val current = editor ?: return
        if (busy || current.content.warsawStrategy == strategy) return
        editor = current.withWarsawStrategy(strategy)
        failure = null
        editFailure = null
        changed?.invoke()
    }

    /**
     * The Autosens switch (ADR 0072). Switching it on types the starting values of [AutosensFormStart] (owner decision
     * of 2026-12-05) into the fields that are still empty; nothing is stored until «Guardar», and every value can be
     * changed first. Switching it off keeps the other fields as they are.
     */
    fun setAutosensEnabled(on: Boolean) {
        if (editor == null || busy) return
        setInput(limitKey(ProfileLimit.AUTOSENS_ENABLED), if (on) "1" else "0")
        if (on) {
            val current = editor ?: return
            AutosensForm.startingTexts(current.content, ::input).forEach { (key, text) -> setInput(key, text) }
        }
        changed?.invoke()
    }

    /**
     * The box of the automatic dual bolus (ADR 0089). Ticking it types the starting values of [DualAutoFormStart] (owner
     * decision of 2026-12-06) into the amounts that are still empty; unticking empties both. Nothing is stored until
     * «Guardar», and every amount can be changed first.
     */
    fun setDualAutoEnabled(on: Boolean) {
        val current = editor ?: return
        if (busy) return
        val texts = if (on) DualAutoForm.startingTexts(current.content, ::input) else DualAutoForm.CLEARED
        texts.forEach { (key, text) -> setInput(key, text) }
        changed?.invoke()
    }

    /**
     * The box «Redondeo según la flecha» (ADR 0090). Ticking it types the 0,5 U of [TrendRoundingFormStart] into the
     * maximum change when it is still empty; nothing is stored until «Guardar», and the value can be changed first.
     * Unticking it keeps the maximum as it is.
     */
    fun setTrendRoundingEnabled(on: Boolean) {
        if (editor == null || busy) return
        setInput(limitKey(ProfileLimit.TREND_ROUNDING_ENABLED), if (on) "1" else "0")
        if (on) {
            val current = editor ?: return
            TrendRoundingForm.startingTexts(current.content, ::input).forEach { (key, text) -> setInput(key, text) }
        }
        changed?.invoke()
    }

    /**
     * «Poner 5 y 15 min» (ADR 0129): types the waits of [org.bolusai.profile.PreBolusFormStart] that are still empty. Nothing is
     * stored until «Guardar», and both can be changed first.
     */
    fun proposePreBolusWaits() {
        val current = editor ?: return
        if (busy) return
        PreBolusForm.startingTexts(current.content, ::input).forEach { (key, text) -> setInput(key, text) }
        changed?.invoke()
    }

    /** The box «Sugerir ajuste de la basal» (ADR 0096): `1` ticked, `0` unticked, stored only with «Guardar». */
    fun setBasalAdjustmentEnabled(on: Boolean) {
        if (editor == null || busy) return
        setInput(limitKey(ProfileLimit.BASAL_ADJUSTMENT_ENABLED), if (on) "1" else "0")
        changed?.invoke()
    }

    /** The box «Curva de absorción según la comida» (ADR 0095): `1` ticked, `0` unticked, stored only with «Guardar». */
    fun setCarbCurveEnabled(on: Boolean) {
        if (editor == null || busy) return
        setInput(limitKey(ProfileLimit.CARB_CURVE_ENABLED), if (on) "1" else "0")
        changed?.invoke()
    }

    /** Structural edits need a settled schedule: not locked, no pending invalid text, nothing saving. */
    fun canEditStructure(parameter: ProfileParameter): Boolean {
        val current = editor ?: return false
        return !busy && !current.scheduleLocked(parameter) && !hasErrors(parameter)
    }

    fun hasErrors(parameter: ProfileParameter): Boolean = errors.keys.any { it.startsWith("${parameter.code}@") }

    /**
     * Why a structural edit of [parameter] cannot be applied right now, or null. Checked again when a panel is
     * previewed or applied: a value typed after the panel opened must never be bypassed by a stale parsed value.
     */
    private fun structureBlock(parameter: ProfileParameter): ProfileFailure? {
        val current = editor ?: return ProfileFailure.STALE_SEGMENT
        if (current.scheduleLocked(parameter)) return ProfileFailure.SCHEDULE_LOCKED
        return errors.entries.firstOrNull { it.key.startsWith("${parameter.code}@") }?.value
    }

    /** Opens the panel for one explicit action on the interval the user sees. Nothing changes until it is applied. */
    fun openPanel(kind: PanelKind, parameter: ProfileParameter, segment: SegmentRef) {
        val current = editor ?: return
        if (!canEditStructure(parameter)) return
        val segments = current.content.schedule(parameter).segments
        val index = segments.indexOfFirst { SegmentRef.of(it) == segment }
        if (index < 0) { reject(ProfileFailure.STALE_SEGMENT); return }
        val other = when (kind) {
            PanelKind.ADD -> null
            PanelKind.MOVE_START -> segments.getOrNull(index - 1)
            PanelKind.REMOVE -> current.content.schedule(parameter).absorberOf(segment)
        }?.let { SegmentRef.of(it) }
        if (kind != PanelKind.ADD && other == null) { reject(ProfileFailure.STALE_SEGMENT); return }
        if (kind == PanelKind.ADD && !current.content.schedule(parameter).canSplit) {
            reject(ProfileFailure.SEGMENT_LIMIT_REACHED); return
        }
        panel = SegmentPanel(kind, parameter, segment, other)
        panelText = ""
        editFailure = null
        changed?.invoke()
    }

    /** Typed panel time. Applied only by [applyPanel]; views are not rebuilt so focus stays in place. */
    fun setPanelText(text: String) {
        if (panel == null || busy) return
        panelText = text
    }

    /** What applying the panel would do now: the resulting content, or the reason it would be refused. */
    fun panelPreview(): ProfileEditorEdit? {
        val open = panel ?: return null
        val current = editor ?: return null
        structureBlock(open.parameter)?.let { return ProfileEditorEdit.Rejected(it) }
        val operation = when (val parsed = operation(open)) {
            is PanelOperation.Ready -> parsed.operation
            is PanelOperation.Invalid -> return ProfileEditorEdit.Rejected(parsed.reason)
            PanelOperation.Waiting -> return null
        }
        return current.edited(operation)
    }

    fun applyPanel() {
        val open = panel ?: return
        val current = editor ?: return
        if (busy) return
        structureBlock(open.parameter)?.let { reject(it); return }
        val operation = when (val parsed = operation(open)) {
            is PanelOperation.Ready -> parsed.operation
            is PanelOperation.Invalid -> { editFailure = parsed.reason; changed?.invoke(); return }
            PanelOperation.Waiting -> return
        }
        when (val edit = current.edited(operation)) {
            is ProfileEditorEdit.Rejected -> {
                // A stale interval closes the panel: the user decided on something that no longer exists.
                if (edit.reason == ProfileFailure.STALE_SEGMENT) closePanel()
                editFailure = edit.reason
            }
            is ProfileEditorEdit.Changed -> {
                editor = edit.editor
                resetKeys(open.parameter, current.content.schedule(open.parameter), edit.editor.content.schedule(open.parameter))
                closePanel()
                editFailure = null
                failure = null
            }
        }
        changed?.invoke()
    }

    fun cancelPanel() {
        if (panel == null) return
        closePanel()
        editFailure = null
        changed?.invoke()
    }

    private fun closePanel() {
        panel = null
        panelText = ""
    }

    private fun reject(reason: ProfileFailure) {
        editFailure = reason
        changed?.invoke()
    }

    private fun operation(open: SegmentPanel): PanelOperation {
        if (open.kind == PanelKind.REMOVE) {
            return PanelOperation.Ready(SegmentOperation.Remove(open.parameter, open.segment, open.other!!))
        }
        // A new segment and a new start need a typed time; nothing is guessed or rounded.
        val minute = when (val time = ProfileTimes.parse(panelText)) {
            TimeInput.Blank -> return PanelOperation.Waiting
            is TimeInput.Invalid -> return PanelOperation.Invalid(time.reason)
            is TimeInput.Valid -> time.minute
        }
        val operation: SegmentOperation = when (open.kind) {
            // The new segment is cut from whichever segment holds that time now; it starts with that segment's value.
            // A time that is already the start of a segment, or midnight, cuts nothing.
            PanelKind.ADD -> {
                val target = editor?.content?.schedule(open.parameter)?.segmentToSplitAt(minute)
                    ?: return PanelOperation.Invalid(ProfileFailure.SPLIT_OUT_OF_RANGE)
                SegmentOperation.Split(open.parameter, SegmentRef.of(target), minute)
            }
            PanelKind.MOVE_START -> SegmentOperation.MoveBoundary(open.parameter, open.other!!, open.segment, minute)
            PanelKind.REMOVE -> SegmentOperation.Remove(open.parameter, open.segment, open.other!!)
        }
        return PanelOperation.Ready(operation)
    }

    /** Keeps the raw text of intervals that still exist; new intervals show the value they carry, canonically. */
    private fun resetKeys(parameter: ProfileParameter, before: ParameterSchedule, after: ParameterSchedule) {
        val kept = before.segments.map { valueKey(parameter, SegmentRef.of(it)) }.associateWith { inputs[it] }
        dropKeys(parameter)
        after.segments.forEach { segment ->
            val key = valueKey(parameter, SegmentRef.of(segment))
            inputs[key] = kept[key] ?: canonicalText(segment.value)
        }
    }

    private fun dropKeys(parameter: ProfileParameter) {
        inputs.keys.removeAll { it.startsWith("${parameter.code}@") }
        errors.keys.removeAll { it.startsWith("${parameter.code}@") }
    }

    /** Applies typed text without rebuilding views, so focus and cursor stay in place. */
    fun setInput(key: String, text: String) {
        val current = editor ?: return
        if (busy) return
        inputs[key] = text
        errors.remove(key)
        failure = null
        // A refused save of the Autosens section is judged again on the next «Guardar» (ADR 0072).
        if (AutosensForm.isAutosensKey(key)) errors.values.removeAll { it in AutosensForm.SAVE_FAILURES }
        if (DualAutoForm.isDualAutoKey(key)) errors.values.removeAll { it in DualAutoForm.SAVE_FAILURES }
        if (TrendRoundingForm.isTrendRoundingKey(key)) errors.values.removeAll { it in TrendRoundingForm.SAVE_FAILURES }

        // So is the maximum bolus off the rounding step (ADR 0085), when either of the two fields changes.
        if (CalculationLimitsForm.isRuleKey(key)) errors.values.removeAll { it in CalculationLimitsForm.SAVE_FAILURES }
        if (key == TIME_ZONE) {
            when (val zone = useCases.parseTimeZone(text)) {
                is TimeZoneInput.Invalid -> errors[key] = zone.reason
                is TimeZoneInput.Valid -> editor = current.copy(content = current.content.withTimeZone(zone.zone))
            }
            return
        }
        parseLimitKey(key)?.let { limit ->
            when (val parsed = DecimalInputs.parse(text)) {
                DecimalInput.Blank -> editor = current.withLimit(limit, ProfileValue.NotConfigured)
                is DecimalInput.Valid -> {
                    val value = ProfileValue.Entered(parsed.value)
                    // Whole minutes are never rounded (ADR 0027); a glucose field needs a settled unit (ADR 0069).
                    when (val rejection = current.limitRejection(limit, value)) {
                        null -> editor = current.withLimit(limit, value)
                        else -> errors[key] = rejection
                    }
                }
                is DecimalInput.Invalid -> errors[key] = parsed.reason
            }
            return
        }
        val (parameter, segment) = parseKey(key) ?: return
        val value = when (val parsed = DecimalInputs.parse(text)) {
            DecimalInput.Blank -> ProfileValue.NotConfigured
            is DecimalInput.Valid -> ProfileValue.Entered(parsed.value)
            is DecimalInput.Invalid -> { errors[key] = parsed.reason; return }
        }
        when (val edit = current.edited(SegmentOperation.SetValue(parameter, segment, value))) {
            is ProfileEditorEdit.Rejected -> errors[key] = edit.reason
            is ProfileEditorEdit.Changed -> editor = edit.editor
        }
    }

    fun save() {
        val pending = editor ?: return
        if (!canSave) return
        saving = true
        failure = null
        changed?.invoke()
        worker.execute {
            val result = useCases.save(pending)
            main.post {
                if (disposed.get()) return@post
                saving = false
                when (result) {
                    is ProfileSave.Saved -> {
                        editor = null
                        inputs.clear()
                        errors.clear()
                        closePanel()
                        editFailure = null
                        lastSaved = result.version.version
                        if (useRequested) useSaved = result.version.version
                        useRequested = false
                        read(notify = false)
                    }
                    is ProfileSave.Failed -> {
                        useRequested = false
                        // The editor keeps every field; a conflict also refreshes the stored history for review.
                        failure = result.reason
                        if (result.reason == ProfileFailure.CONFLICT) read(notify = false)
                    }
                }
                changed?.invoke()
            }
        }
    }

    fun closeEditor() {
        if (busy) return
        editor = null
        inputs.clear()
        errors.clear()
        closePanel()
        editFailure = null
        failure = null
        // ADR 0034: closing the form means discarding its changes; it opens again on the stored settings.
        autoOpen()
        changed?.invoke()
    }

    private var useRequested = false

    /**
     * ADR 0034, the single «Guardar» of the settings form (owner decision 2026-11-29): saves the form when it changed
     * and then puts exactly the saved settings in use, read back from storage. Without changes it puts the stored
     * settings in use when they are complete and not in use yet. Incomplete settings are saved but never put in use.
     */
    fun saveAndUse() {
        // ADR 0072: incoherent Autosens settings are refused before anything is written, with the cause on each field;
        // ADR 0085: so is a maximum bolus that is not a whole number of rounding steps.
        val current = editor
        if (current != null && canSave) {
            // ADR 0089: so is an amount of 0 g of the automatic dual bolus; ADR 0090: so is the rounding by the arrow on
            // without a maximum change above 0.
            val refused = CalculationLimitsForm.saveErrors(current) + AutosensForm.saveErrors(current) +
                DualAutoForm.saveErrors(current) + TrendRoundingForm.saveErrors(current) + CarbCurveForm.saveErrors(current) +
                BasalAdjustmentForm.saveErrors(current)
            if (refused.isNotEmpty()) {
                errors.putAll(refused)
                failure = refused.values.first()
                changed?.invoke()
                return
            }
        }
        when {
            canSave -> {
                // New values replace a use proven not to be stored; it concerned settings that are no longer current.
                if (retryable != null) pending = null
                useRequested = true
                save()
            }
            // A use whose write failed is retried with the same identity, never as a second intention.
            retryable != null -> record(retryable!!)
            else -> useStored()
        }
    }

    /** A pending use that recorded nothing and whose outcome is proven: «Guardar» retries exactly that request. */
    private val retryable: PendingOperation?
        get() = pending?.takeIf { !busy && undetermined == null && !reading }

    /** «Guardar» has something to do without saving: retry a pending use, or use complete stored settings. */
    val canUseStored: Boolean
        get() = retryable != null || (!busy && pending == null && !dirty && evaluated?.canConfirm == true)

    private fun useStored() {
        if (!canUseStored) return
        val state = evaluated ?: return
        record(PendingOperation(useCases.confirmRequest(state, ids.next()), state.latest.version))
    }

    private fun record(operation: PendingOperation, notify: Boolean = true) {
        if (disposed.get()) return
        pending = operation
        recording = operation
        notice = null
        val token = ++stateToken
        if (notify) changed?.invoke()
        worker.execute {
            val outcome = useCases.record(operation.request)
            main.post {
                if (disposed.get()) return@post
                recording = null
                when (outcome) {
                    is ConfirmationOutcome.Recorded -> {
                        // Only the committed result is shown; replayed means "registered before", never "again".
                        pending = null
                        undetermined = null
                        notice = ConfirmationNotice.Recorded(outcome.event.kind, operation.version, outcome.event.seq,
                            outcome.replayed)
                        if (token == stateToken) applyState(outcome.state)
                    }
                    is ConfirmationOutcome.Rejected -> {
                        notice = ConfirmationNotice.Failed(operation.kind, operation.version, outcome.reason)
                        if (outcome.reason in OPERATION_REJECTIONS) {
                            // The stored state differs from what was decided on: close and show the stored state.
                            pending = null
                            read(notify = false)
                        }
                        // A storage failure recorded nothing: the same intention may be retried with the same identity.
                    }
                }
                autoOpen()
                changed?.invoke()
            }
        }
    }

    /**
     * ADR 0014 section 9.3, through [ClinicalProfiles.resolvePending]: an unproven read keeps the operation without
     * claiming anything; a stored operation is shown as registered with the current state; only an operation that is not
     * stored may be closed as stale.
     */
    private fun resolvePending(notify: Boolean) {
        val operation = pending ?: return
        if (disposed.get()) return
        val token = ++stateToken
        reading = true
        gate = null
        undetermined = null
        // An earlier outcome (for example a failed write kept in the saved state) belongs to an attempt whose effect is
        // being resolved now: while the read is pending or not proven, neither success nor failure is shown. The request
        // and its operation identity stay untouched.
        notice = null
        if (notify) changed?.invoke()
        worker.execute {
            val resolution = useCases.resolvePending(operation.request)
            main.post {
                if (disposed.get() || token != stateToken) return@post
                reading = false
                gate = resolution.state
                when (resolution) {
                    is PendingResolution.Undetermined ->
                        undetermined = (resolution.state as? ProfileGateState.Unreadable)?.reason ?: ProfileFailure.READ_FAILED
                    is PendingResolution.Recorded -> {
                        pending = null
                        notice = ConfirmationNotice.Recorded(resolution.event.kind, operation.version, resolution.event.seq, true)
                    }
                    is PendingResolution.Closed -> {
                        pending = null
                        notice = ConfirmationNotice.Failed(operation.kind, operation.version, resolution.reason)
                    }
                    // Nothing changed and nothing was stored: the use stays pending with the same identity.
                    is PendingResolution.Open -> Unit
                    // ADR 0034: it concerned settings a later save replaced and removed; nothing is claimed about it.
                    is PendingResolution.Superseded -> pending = null
                }
                autoOpen()
                changed?.invoke()
            }
        }
    }

    fun snapshot(): Bundle = Bundle().apply {
        lastSaved?.let { putLong("lastSaved", it) }
        editor?.let {
            putLong("base", it.baseVersion)
            it.restoredFrom?.let { from -> putLong("restoredFrom", from) }
            putString("start", ProfileCodec.encode(it.start))
            putString("content", ProfileCodec.encode(it.content))
            putBundle("inputs", Bundle().apply { inputs.forEach { (key, value) -> putString(key, value) } })
            panel?.let { open ->
                putString("panelKind", open.kind.name)
                putString("panelParameter", open.parameter.code)
                putString("panelSegment", open.segment.key)
                open.other?.let { other -> putString("panelOther", other.key) }
                putString("panelText", panelText)
            }
        }
        editFailure?.let { putString("editFailure", it.code) }
        recoveryFailure?.let { putString("recoveryFailure", it.code) }
        putConfirmation(this)
    }

    private fun putConfirmation(out: Bundle) = with(out) {
        // The complete request, including an operation still in flight: its commit may finish before recreation.
        pending?.let { operation ->
            val request = operation.request
            putString("pendingId", request.operationId.value)
            putLong("pendingVersion", operation.version)
            putLong("pendingObserved", request.observedEventSeq)
            when (request) {
                is ConfirmationRequest.Confirm -> { putString("pendingKind", "confirm"); putString("pendingSha", request.contentSha256) }
                is ConfirmationRequest.Revoke -> { putString("pendingKind", "revoke"); putLong("pendingRevokes", request.revokesSeq) }
            }
        }
        notice?.let { current ->
            putString("noticeKind", current.kind.code)
            putLong("noticeVersion", current.version)
            when (current) {
                is ConfirmationNotice.Recorded -> { putLong("noticeSeq", current.seq); putBoolean("noticeReplayed", current.replayed) }
                is ConfirmationNotice.Failed -> putString("noticeReason", current.reason.code)
            }
        }
    }

    private fun restoreConfirmation(bundle: Bundle) {
        if (!bundle.containsKey("pendingId") && !bundle.containsKey("noticeKind")) return
        try {
            fun long(key: String): Long = if (bundle.containsKey(key)) bundle.getLong(key) else throw IllegalArgumentException(key)
            fun text(key: String): String = requireNotNull(bundle.getString(key)) { key }
            pending = if (!bundle.containsKey("pendingId")) null else {
                val id = OperationId(text("pendingId"))
                val request = when (bundle.getString("pendingKind")) {
                    "confirm" -> ConfirmationRequest.Confirm(id, long("pendingVersion"), text("pendingSha"), long("pendingObserved"))
                    "revoke" -> ConfirmationRequest.Revoke(id, long("pendingRevokes"), long("pendingObserved"))
                    else -> throw IllegalArgumentException("pendingKind")
                }
                PendingOperation(request, long("pendingVersion"))
            }
            notice = bundle.getString("noticeKind")?.let { code ->
                val kind = requireNotNull(ConfirmationEventKind.fromCode(code))
                if (bundle.containsKey("noticeSeq")) ConfirmationNotice.Recorded(kind, long("noticeVersion"), long("noticeSeq"),
                    bundle.getBoolean("noticeReplayed"))
                else ConfirmationNotice.Failed(kind, long("noticeVersion"),
                    requireNotNull(ProfileFailure.entries.firstOrNull { it.code == bundle.getString("noticeReason") }))
            }
        } catch (_: IllegalArgumentException) {
            // Never repaired or guessed: the next read shows the stored state, whatever happened to the operation.
            pending = null
            notice = null
            confirmationRecoveryFailure = ProfileFailure.INVALID_RECORD
        }
    }

    private fun restore(bundle: Bundle) {
        restoreConfirmation(bundle)
        lastSaved = bundle.getLong("lastSaved", 0L).takeIf { it > 0 }
        editFailure = bundle.getString("editFailure")?.let { code -> ProfileFailure.entries.firstOrNull { it.code == code } }
        recoveryFailure = bundle.getString("recoveryFailure")?.let { code -> ProfileFailure.entries.firstOrNull { it.code == code } }
        if (!bundle.containsKey("start") && !bundle.containsKey("content")) return
        // Everything is re-validated. A state that does not decode is discarded visibly, never repaired.
        val start = bundle.getString("start")?.let { ProfileCodec.decode(it) }
        val content = bundle.getString("content")?.let { ProfileCodec.decode(it) }
        val restoredEditor = if (start == null || content == null) null else try {
            ProfileEditor(bundle.getLong("base"), start, content,
                if (bundle.containsKey("restoredFrom")) bundle.getLong("restoredFrom") else null)
        } catch (_: IllegalArgumentException) { null }
        if (restoredEditor == null) {
            recoveryFailure = ProfileFailure.INVALID_RECORD
            return
        }
        editor = restoredEditor
        val saved = bundle.getBundle("inputs") ?: Bundle()
        val keys = listOf(TIME_ZONE) + content!!.schedules.flatMap { schedule ->
            schedule.segments.map { valueKey(schedule.parameter, SegmentRef.of(it)) }
        } + ProfileLimit.entries.map { limitKey(it) }
        if (saved.keySet().any { it !in keys }) editFailure = ProfileFailure.STALE_SEGMENT
        // A missing key shows the stored value; it never turns into "not configured".
        keys.forEach { key -> inputs[key] = saved.getString(key) ?: canonicalFor(content, key) }
        // Re-run every field through the same parsing so errors and content stay consistent after recreation.
        keys.forEach { key -> setInput(key, inputs.getValue(key)) }
        restorePanel(bundle, restoredEditor)
    }

    private fun restorePanel(bundle: Bundle, current: ProfileEditor) {
        val kind = bundle.getString("panelKind")?.let { name -> PanelKind.entries.firstOrNull { it.name == name } } ?: return
        val parameter = bundle.getString("panelParameter")?.let { ProfileParameter.fromCode(it) }
        val segment = bundle.getString("panelSegment")?.let { parseRef(it) }
        val other = bundle.getString("panelOther")?.let { parseRef(it) }
        val segments = parameter?.let { current.content.schedule(it).segments.map { s -> SegmentRef.of(s) } }
        val valid = parameter != null && segment != null && segments!!.contains(segment) &&
            (kind == PanelKind.ADD) == (other == null) && (other == null || segments.contains(other))
        if (!valid) { editFailure = ProfileFailure.STALE_SEGMENT; return }
        panel = SegmentPanel(kind, parameter!!, segment!!, other)
        panelText = bundle.getString("panelText").orEmpty()
    }

    private fun canonicalFor(content: ProfileContent, key: String): String {
        parseLimitKey(key)?.let { return canonicalText(content.limit(it) ?: ProfileValue.NotConfigured) }
        val (parameter, segment) = parseKey(key) ?: return (content.timeZone as? Setting.Declared)?.value?.id.orEmpty()
        return content.schedule(parameter).segments.firstOrNull { SegmentRef.of(it) == segment }?.let { canonicalText(it.value) }.orEmpty()
    }

    override fun onCleared() {
        changed = null
        dispose()
    }

    internal fun dispose() {
        if (!disposed.compareAndSet(false, true)) return
        worker.execute { storage.close() }
        worker.shutdown()
    }

    /**
     * [ADD] cuts a new segment at a typed start time, wherever it falls; its [SegmentPanel.segment] is only the anchor
     * that must still exist. [MOVE_START] changes where a segment starts, which is where the one before it ends.
     * [REMOVE] hands a segment's interval to [SegmentPanel.other] and discards its value.
     */
    enum class PanelKind { ADD, MOVE_START, REMOVE }

    /** One intention: the request sent on every retry and the version it concerns, for the texts. */
    data class PendingOperation(val request: ConfirmationRequest, val version: Long) {
        val kind: ConfirmationEventKind
            get() = if (request is ConfirmationRequest.Confirm) ConfirmationEventKind.CONFIRM else ConfirmationEventKind.REVOKE
    }

    sealed interface ConfirmationNotice {
        val kind: ConfirmationEventKind
        val version: Long

        /** [replayed]: registered before this attempt (retry or recreation); never a new confirmation. */
        data class Recorded(override val kind: ConfirmationEventKind, override val version: Long, val seq: Long,
                            val replayed: Boolean) : ConfirmationNotice

        data class Failed(override val kind: ConfirmationEventKind, override val version: Long,
                          val reason: ProfileFailure) : ConfirmationNotice
    }

    /** [other] is the neighbour a boundary move or a merge also changes; null for a split. */
    data class SegmentPanel(val kind: PanelKind, val parameter: ProfileParameter, val segment: SegmentRef, val other: SegmentRef?)

    private sealed interface PanelOperation {
        data object Waiting : PanelOperation
        data class Invalid(val reason: ProfileFailure) : PanelOperation
        data class Ready(val operation: SegmentOperation) : PanelOperation
    }

    companion object {
        const val TIME_ZONE = "time_zone"

        /** The stored state differs from what was decided on; retrying the same request can never succeed. */
        private val OPERATION_REJECTIONS = setOf(ProfileFailure.CONFIRMATION_OPERATION_MISMATCH,
            ProfileFailure.CONFIRMATION_STATE_CHANGED, ProfileFailure.CONFIRMATION_STALE_VERSION,
            ProfileFailure.CONFIRMATION_INCOMPLETE, ProfileFailure.CONFIRMATION_ALREADY_ACTIVE,
            ProfileFailure.CONFIRMATION_NOT_ACTIVE)

        /** Field key `parameter@start-end` (ADR 0013, section 10). */
        fun valueKey(parameter: ProfileParameter, segment: SegmentRef) = "${parameter.code}@${segment.key}"

        /** Field key `limit:<code>` of a profile-wide limit (ADR 0025). */
        fun limitKey(limit: ProfileLimit) = ProfileFieldKeys.limitKey(limit)

        fun parseLimitKey(key: String): ProfileLimit? = ProfileFieldKeys.parseLimitKey(key)

        fun canonicalText(value: ProfileValue): String = (value as? ProfileValue.Entered)?.decimal?.text.orEmpty()

        private fun parseRef(text: String): SegmentRef? {
            val parts = text.split('-')
            if (parts.size != 2) return null
            val start = parts[0].toIntOrNull() ?: return null
            val end = parts[1].toIntOrNull() ?: return null
            return SegmentRef(start, end)
        }

        fun parseKey(key: String): Pair<ProfileParameter, SegmentRef>? {
            val at = key.indexOf('@')
            if (at < 0) return null
            val parameter = ProfileParameter.fromCode(key.substring(0, at)) ?: return null
            return parseRef(key.substring(at + 1))?.let { parameter to it }
        }
    }
}
