package org.bolusai.next.suggestions

import org.bolusai.engine.isfcheck.IsfCheckResult
import org.bolusai.engine.isfcheck.IsfSuggestion as EngineDirection
import org.bolusai.engine.isfcheck.IsfSuggestionRules
import org.bolusai.engine.isfcheck.IsfSuggestions
import org.bolusai.engine.isfcheck.PendingIsfRange
import org.bolusai.profile.ClinicalProfiles
import org.bolusai.profile.ConfirmationOutcome
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs
import org.bolusai.profile.GlucoseUnit
import org.bolusai.profile.OperationIds
import org.bolusai.profile.ProfileContent
import org.bolusai.profile.ProfileEdit
import org.bolusai.profile.ProfileEditor
import org.bolusai.profile.ProfileGateState
import org.bolusai.profile.ProfileParameter
import org.bolusai.profile.ProfileSave
import org.bolusai.profile.ProfileValue
import org.bolusai.profile.SegmentOperation
import org.bolusai.profile.SegmentRef
import org.bolusai.profile.Setting
import org.bolusai.profile.edited
import java.math.BigDecimal

/** What changing one stretch of the ISF schedule gives: the new content, or why nothing may be written. */
internal sealed interface IsfRangeEdit {
    data class Changed(val content: ProfileContent) : IsfRangeEdit

    /** Stable [cause]; [current] holds the canonical texts the profile has now in that stretch, when they matter. */
    data class Refused(val cause: String, val current: List<String> = emptyList()) : IsfRangeEdit
}

/**
 * ADR 0073: writes a suggested ISF into exactly one stretch of the calculation settings, with the profile's own segment
 * operations, so the content keeps its schema and everything outside the stretch stays as it was. Pure.
 */
internal object IsfRangeEdits {
    const val UNIT_NOT_MG_DL = "isf_suggestion.profile.unit_not_mg_dl"
    const val UNIT_NOT_CONFIGURED = "profile.glucose_unit.not_configured"
    const val VALUE_CHANGED = "isf_suggestion.profile.value_changed"
    const val NOT_REPRESENTABLE = "isf_suggestion.value_not_representable"
    const val EDIT_REFUSED = "isf_suggestion.profile.edit_refused"

    /** Canonical text of an ISF value, as the settings form shows it: `52.5`, `55`. */
    fun text(value: Double): String = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

    /**
     * [content] with `[fromMinute, toMinute)` set to [newIsf], only if every segment over that stretch still holds
     * [oldIsf] and the settings are in mg/dL, the unit the suggestion was computed in. A segment that crosses an end is
     * split there; afterwards neighbours with the same value that meet inside or at the ends of the stretch are merged.
     */
    fun apply(content: ProfileContent, fromMinute: Int, toMinute: Int, oldIsf: Double, newIsf: Double): IsfRangeEdit {
        when (val unit = content.glucoseUnit) {
            Setting.NotConfigured -> return IsfRangeEdit.Refused(UNIT_NOT_CONFIGURED)
            is Setting.Declared -> if (unit.value != GlucoseUnit.MG_DL) return IsfRangeEdit.Refused(UNIT_NOT_MG_DL)
        }
        val parameter = ProfileParameter.INSULIN_SENSITIVITY
        val covering = content.schedule(parameter).segments.filter { it.startMinute < toMinute && it.endMinute > fromMinute }
        val current = covering.map { (it.value as? ProfileValue.Entered)?.decimal?.text ?: "" }
        if (covering.isEmpty() || covering.any { (it.value as? ProfileValue.Entered)?.decimal?.text?.toDouble() != oldIsf }) {
            return IsfRangeEdit.Refused(VALUE_CHANGED, current.distinct())
        }
        val value = when (val parsed = DecimalInputs.parse(text(newIsf))) {
            is DecimalInput.Valid -> ProfileValue.Entered(parsed.value)
            else -> return IsfRangeEdit.Refused(NOT_REPRESENTABLE)
        }
        var next = content
        fun step(operation: SegmentOperation): String? = when (val edit = next.edited(operation)) {
            is ProfileEdit.Changed -> { next = edit.content; null }
            is ProfileEdit.Rejected -> "$EDIT_REFUSED.${edit.reason.code}"
        }
        for (cut in listOf(fromMinute, toMinute)) {
            val target = next.schedule(parameter).segments.firstOrNull { cut > it.startMinute && cut < it.endMinute } ?: continue
            step(SegmentOperation.Split(parameter, SegmentRef.of(target), cut))?.let { return IsfRangeEdit.Refused(it) }
        }
        for (segment in next.schedule(parameter).segments.filter { it.startMinute >= fromMinute && it.endMinute <= toMinute }) {
            step(SegmentOperation.SetValue(parameter, SegmentRef.of(segment), value))?.let { return IsfRangeEdit.Refused(it) }
        }
        while (true) {
            val segments = next.schedule(parameter).segments
            val index = segments.indices.firstOrNull { i ->
                i + 1 < segments.size && segments[i].endMinute in fromMinute..toMinute && segments[i].value == segments[i + 1].value
            } ?: break
            step(SegmentOperation.MergeWithNext(parameter, SegmentRef.of(segments[index]), SegmentRef.of(segments[index + 1])))
                ?.let { return IsfRangeEdit.Refused(it) }
        }
        return IsfRangeEdit.Changed(next)
    }
}

/** Suggestions «Ejecutar análisis» stored now. [storeFailure] is set when the store could not be read or written. */
internal data class IsfSuggestionGeneration(
    val created: List<IsfSuggestion>,
    val skipped: Int,
    val storeFailure: String? = null,
)

internal sealed interface IsfAcceptOutcome {
    /**
     * Written and marked accepted. [inUse] is false when the saved settings could not be put in use; [useFailure] says
     * why. The new values are saved all the same, as the settings form does with «Guardar».
     */
    data class Accepted(val suggestion: IsfSuggestion, val inUse: Boolean, val useFailure: String?) : IsfAcceptOutcome

    /** Nothing was written and the suggestion stays pending: [cause] and, for a changed profile, its values now. */
    data class Refused(val suggestion: IsfSuggestion?, val cause: String, val current: List<String> = emptyList()) :
        IsfAcceptOutcome

    /** Accepted or discarded before: nothing is done again. */
    data class AlreadyDecided(val suggestion: IsfSuggestion) : IsfAcceptOutcome

    /** The settings were saved as [version] but the suggestion could not be marked: [code]. */
    data class SavedButNotMarked(val suggestion: IsfSuggestion, val version: Long, val code: String) : IsfAcceptOutcome
}

/**
 * The use cases of «Sugerencias de ISF» (ADR 0073). Generation and insertion only store pending suggestions; accepting
 * is the one path that writes the calculation settings, and only on the user's explicit action, through the same save
 * and put-in-use steps as «Guardar» of Ajustes → Cálculo. Nothing is sent anywhere.
 */
internal class IsfSuggestionActions(
    private val store: IsfSuggestionStore,
    private val ids: () -> String,
    private val clock: () -> Long,
) {
    /** Stores the suggestions [result] gives (Legacy `generate_isf_suggestions`). A blocked check gives none. */
    fun generate(result: IsfCheckResult): IsfSuggestionGeneration {
        val held = when (val read = store.read()) {
            is IsfSuggestionRead.Failed -> return IsfSuggestionGeneration(emptyList(), 0, read.code)
            is IsfSuggestionRead.Available -> read
        }
        val selection = IsfSuggestions.propose(result, held.pending.map { PendingIsfRange(it.fromMinute, it.toMinute) })
        val created = mutableListOf<IsfSuggestion>()
        var skipped = selection.skipped
        val now = clock()
        for (proposal in selection.proposals) {
            val suggestion = IsfSuggestion(ids(), now, proposal.bucketKey, proposal.fromMinute, proposal.toMinute,
                if (proposal.direction == EngineDirection.DECREASE) IsfSuggestionDirection.DECREASE
                else IsfSuggestionDirection.INCREASE,
                proposal.reason,
                IsfSuggestionEvidence(IsfSuggestionSource.ISF_CHECK, proposal.oldIsf, proposal.newIsf, proposal.changeRatio,
                    proposal.confidence, proposal.medianObserved, proposal.daysAnalyzed),
                IsfSuggestionRules.ID)
            when (val insert = store.insert(suggestion)) {
                is IsfSuggestionInsert.Inserted -> created += insert.suggestion
                is IsfSuggestionInsert.AlreadyStored, is IsfSuggestionInsert.PendingExists -> skipped += 1
                is IsfSuggestionInsert.Failed -> return IsfSuggestionGeneration(created, skipped, insert.code)
            }
        }
        return IsfSuggestionGeneration(created, skipped)
    }

    /**
     * Stores one pending suggestion from another source (the Autosens advisor, ADR 0074) for the local minutes
     * `[fromMinute, toMinute)` of the profile's zone, where the profile applies [oldIsf] now. [id] makes a retry
     * idempotent; [ruleSetId] names the rule that produced it. Answers [IsfSuggestionInsert.PendingExists] while any
     * suggestion, of any source, is pending for an overlapping stretch. Nothing is applied or notified here.
     */
    fun add(
        source: IsfSuggestionSource, fromMinute: Int, toMinute: Int, oldIsf: Double, newIsf: Double, reason: String,
        ruleSetId: String, autosensRatio: Double? = null, id: String = ids(),
    ): IsfSuggestionInsert = try {
        store.insert(IsfSuggestion(id, clock(), "${source.code}_${fromMinute}_$toMinute", fromMinute, toMinute,
            if (newIsf < oldIsf) IsfSuggestionDirection.DECREASE else IsfSuggestionDirection.INCREASE, reason,
            IsfSuggestionEvidence(source, oldIsf, newIsf, autosensRatio = autosensRatio), ruleSetId))
    } catch (_: IllegalArgumentException) {
        IsfSuggestionInsert.Failed(IsfSuggestionCodes.INVALID)
    }

    /**
     * The user's «Aceptar»: re-reads the settings and writes the suggested value only if that stretch still holds the
     * suggested «old» value, in mg/dL. Saved as a new version and put in use as the settings form does; then marked
     * accepted with the value and that version. Anything else writes nothing and leaves it pending with its cause.
     */
    fun accept(id: String, profiles: ClinicalProfiles, operations: OperationIds): IsfAcceptOutcome {
        val suggestion = when (val found = find(id)) {
            is Found.Missing -> return IsfAcceptOutcome.Refused(null, found.cause)
            is Found.Held -> found.suggestion
        }
        if (suggestion.status != IsfSuggestionStatus.PENDING) return IsfAcceptOutcome.AlreadyDecided(suggestion)
        val state = when (val read = profiles.readState()) {
            ProfileGateState.ReadPending -> return IsfAcceptOutcome.Refused(suggestion, "profile.read.pending")
            is ProfileGateState.Unreadable -> return IsfAcceptOutcome.Refused(suggestion, "profile.unreadable")
            is ProfileGateState.Missing -> return IsfAcceptOutcome.Refused(suggestion, "profile.missing")
            is ProfileGateState.Evaluated -> read
        }
        val latest = state.latest
        val content = when (val edit = IsfRangeEdits.apply(latest.content, suggestion.fromMinute, suggestion.toMinute,
            suggestion.evidence.oldIsf, suggestion.evidence.newIsf)) {
            is IsfRangeEdit.Refused -> return IsfAcceptOutcome.Refused(suggestion, edit.cause, edit.current)
            is IsfRangeEdit.Changed -> edit.content
        }
        val saved = when (val save = profiles.save(ProfileEditor(latest.version, latest.content, content, null))) {
            is ProfileSave.Failed -> return IsfAcceptOutcome.Refused(suggestion, "profile.save.${save.reason.code}")
            is ProfileSave.Saved -> save.version
        }
        // ADR 0034: «Guardar» leaves complete settings in use; exactly the version just saved, read back from storage.
        var useFailure: String? = null
        when (val after = profiles.readState()) {
            is ProfileGateState.Evaluated -> when {
                after.latest.version != saved.version -> useFailure = "profile.changed_after_save"
                after.activeConfirmation != null -> Unit
                !after.canConfirm -> useFailure = "profile.incomplete"
                else -> (profiles.record(profiles.confirmRequest(after, operations.next())) as? ConfirmationOutcome.Rejected)
                    ?.let { useFailure = "profile.use.${it.reason.code}" }
            }
            else -> useFailure = "profile.unreadable"
        }
        return when (val resolved = store.resolve(id, IsfSuggestionStatus.ACCEPTED, clock(), suggestion.evidence.newIsf,
            saved.version)) {
            is IsfSuggestionResolve.Resolved -> IsfAcceptOutcome.Accepted(resolved.suggestion, useFailure == null, useFailure)
            is IsfSuggestionResolve.NotPending -> IsfAcceptOutcome.SavedButNotMarked(suggestion, saved.version,
                "isf_suggestions.decided_meanwhile")
            IsfSuggestionResolve.NotFound -> IsfAcceptOutcome.SavedButNotMarked(suggestion, saved.version,
                IsfSuggestionCodes.READ_FAILED)
            is IsfSuggestionResolve.Failed -> IsfAcceptOutcome.SavedButNotMarked(suggestion, saved.version, resolved.code)
        }
    }

    /** The user's «Descartar»: marks the pending suggestion rejected. Nothing else changes. */
    fun discard(id: String): IsfSuggestionResolve = store.resolve(id, IsfSuggestionStatus.REJECTED, clock(), null, null)

    private sealed interface Found {
        data class Held(val suggestion: IsfSuggestion) : Found
        data class Missing(val cause: String) : Found
    }

    private fun find(id: String): Found = when (val read = store.read()) {
        is IsfSuggestionRead.Failed -> Found.Missing(read.code)
        is IsfSuggestionRead.Available ->
            read.suggestions.firstOrNull { it.id == id }?.let { Found.Held(it) } ?: Found.Missing(NOT_FOUND)
    }

    companion object {
        const val NOT_FOUND = "isf_suggestions.not_found"
    }
}
