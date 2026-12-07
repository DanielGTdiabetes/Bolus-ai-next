package org.bolusai.profile

sealed interface ProfileRead {
    /** Every stored version, in any order. An empty list means no profile was ever saved. */
    data class Loaded(val versions: List<ProfileVersion>) : ProfileRead
    data class Failed(val reason: ProfileFailure) : ProfileRead
}

sealed interface ProfileSave {
    data class Saved(val version: ProfileVersion) : ProfileSave
    data class Failed(val reason: ProfileFailure) : ProfileSave
}

/**
 * Local persistence port. Implementations never rewrite a row and evaluate [ProfileWritePolicy] and
 * [ConfirmationPolicy] inside one exclusive transaction, after validating every version and every confirmation event
 * (ADR 0014, 7.1, 7.5). The only removal is the one [ProfileRetention] plans after a save, in the same transaction
 * (ADR 0034).
 */
interface ClinicalProfileRepository {
    /** One consistent read of every version; fails when the versions or the confirmation events cannot be proven. */
    fun readVersions(): ProfileRead
    /** One consistent read of versions and confirmation events, validated by [ProfileRecord.validate]. */
    fun readRecord(): ProfileRecordRead
    /**
     * Returns only after commit; identical retries are idempotent while the committed version is the latest one. Never
     * updates a version; after inserting one it removes what [ProfileRetention.plan] drops and proves the result, all
     * in the same transaction, so a failure leaves the store exactly as it was.
     */
    fun save(write: ProfileWrite, createdAtEpochMs: Long, writer: String): ProfileSave
    /**
     * Appends one confirmation or revocation event, or replays the one already stored under the same operation
     * identity. [ConfirmationWrite.Recorded] is returned only after commit; nothing is written on any rejection.
     */
    fun appendConfirmation(request: ConfirmationRequest, recordedAtEpochMs: Long, writer: String,
                           zones: TimeZoneRules): ConfirmationWrite
}

fun interface ProfileClock { fun nowEpochMs(): Long }

/** Platform check that a well-formed IANA identifier exists in the local time zone database. */
fun interface TimeZoneRules { fun exists(id: String): Boolean }

/**
 * Stored history, newest first and contiguous down to the oldest kept version. Since ADR 0034 a save removes the
 * versions no calculation needs ([ProfileRetention]), so the oldest kept version is usually the latest; it is validated
 * without a previous version, and a version that names a restored source must still hold that source. Every
 * transition is re-validated on read, so a tampered row fails the whole history instead of showing a partial or
 * reinterpreted profile. Which version is the oldest kept one is proven by [ProfileRecord.validate] with the stored
 * [RetentionMark].
 */
sealed interface ProfileHistory {
    val allowsCalculation: Boolean get() = false
    val allowsTreatment: Boolean get() = false
    val blockCode: String

    data class Loaded(val versions: List<ProfileVersion>) : ProfileHistory {
        init {
            require(versions.isNotEmpty())
            // Contiguous: no gap between the latest and the oldest kept version.
            require(versions.zipWithNext().all { (newer, older) -> newer.version - 1 == older.version })
            val byNumber = versions.associateBy { it.version }
            versions.forEach { version ->
                require(ProfileRules.transitionProblem(version.content, version.contentSha256, version.origin,
                    version.restoredFrom, byNumber[version.version - 1],
                    version.restoredFrom?.let { byNumber[it] }) == null) { ProfileFailure.INVALID_RECORD.code }
            }
            require(versions.zipWithNext().all { (newer, older) -> newer.contentSha256 != older.contentSha256 })
        }
        val latest: ProfileVersion get() = versions.first()
        val oldest: ProfileVersion get() = versions.last()
        fun version(number: Long): ProfileVersion? = versions.firstOrNull { it.version == number }
        override val blockCode: String get() = ProfileVersion.NOT_APPROVED_CODE
    }

    /** The store answered successfully and no version exists. */
    data object Missing : ProfileHistory {
        override val blockCode = "profile.history.missing"
    }

    /** The store could not prove the history; never presented as missing. */
    data class Failed(val reason: ProfileFailure) : ProfileHistory {
        override val blockCode: String get() = reason.code
    }
}

/**
 * Editor session. [start] is the content the session started from (latest version, restored version or an empty
 * profile). The origin is derived, never chosen by the caller.
 */
data class ProfileEditor(
    val baseVersion: Long,
    val start: ProfileContent,
    val content: ProfileContent,
    val restoredFrom: Long?,
) {
    init {
        require(baseVersion >= 0)
        require(restoredFrom == null || restoredFrom in 1 until baseVersion)
    }

    val origin: ProfileOrigin
        get() = if (restoredFrom != null && content == start) ProfileOrigin.RESTORED else ProfileOrigin.MANUAL

    /** Glucose-dependent values stay locked after a unit change until that change is saved as its own version. */
    val glucoseDependentValuesLocked: Boolean
        get() = start.glucoseUnit is Setting.Declared && content.glucoseUnit != start.glucoseUnit

    /** While a unit change is pending, glucose-dependent schedules are locked in values and structure (ADR 0013, §6). */
    fun scheduleLocked(parameter: ProfileParameter): Boolean = parameter.glucoseDependent && glucoseDependentValuesLocked

    /**
     * Applies one editing operation. A locked schedule accepts no structural change and no entered value; clearing a
     * value is harmless and allowed. Nothing is written.
     */
    fun edited(operation: SegmentOperation): ProfileEditorEdit {
        if (scheduleLocked(operation.parameter)) {
            if (operation.structural) return ProfileEditorEdit.Rejected(ProfileFailure.SCHEDULE_LOCKED)
            if ((operation as SegmentOperation.SetValue).value is ProfileValue.Entered) {
                return ProfileEditorEdit.Rejected(ProfileFailure.UNIT_CHANGE_WITH_VALUES)
            }
        }
        return when (val edit = content.edited(operation)) {
            is ProfileEdit.Rejected -> ProfileEditorEdit.Rejected(edit.reason)
            is ProfileEdit.Changed -> ProfileEditorEdit.Changed(copy(content = edit.content))
        }
    }

    /**
     * Sets one profile-wide field (ADR 0025, ADR 0027). The content keeps the smallest schema, never older than the
     * session's start, that holds every configured value: when a value that required a newer schema is cleared again,
     * the content goes back, so an edit that adds nothing never creates a version that only differs by schema.
     */
    fun withLimit(limit: ProfileLimit, value: ProfileValue): ProfileEditor =
        copy(content = content.withLimit(limit, value).compactedTo(start.schemaVersion))

    /**
     * Why [value] cannot be entered in [limit] now, or null. Clearing is always allowed. A fraction in a whole-number
     * field is rejected, never rounded; a glucose-dependent field (ADR 0069) needs a declared unit and, like the
     * glucose-dependent schedules, stays locked while a unit change is pending.
     */
    fun limitRejection(limit: ProfileLimit, value: ProfileValue): ProfileFailure? = when {
        value !is ProfileValue.Entered -> null
        !limit.accepts(value) -> ProfileFailure.NOT_WHOLE_NUMBER
        limit.glucoseDependent && content.glucoseUnit !is Setting.Declared -> ProfileFailure.UNIT_REQUIRED
        limit.glucoseDependent && glucoseDependentValuesLocked -> ProfileFailure.UNIT_CHANGE_WITH_VALUES
        else -> null
    }

    /**
     * Fills the Autosens fields that hold no entered value with the starting values of [AutosensFormStart] (ADR 0072),
     * as typed values of this session: nothing is stored until the user saves, and an entered value always wins.
     */
    fun withAutosensStartingValues(): ProfileEditor = AutosensFormStart.proposals(content).entries
        .fold(this) { editor, (limit, value) -> editor.withLimit(limit, ProfileValue.Entered(value)) }

    /** Why the Autosens settings of [content] cannot be saved, per field (ADR 0072); empty when they can. */
    val autosensProblems: Map<ProfileLimit, ProfileFailure> get() = AutosensSettings.problems(content)

    /**
     * Fills the amounts of the automatic dual bolus that hold no entered value with [DualAutoFormStart] (ADR 0089), as
     * typed values of this session: nothing is stored until the user saves, and an entered value always wins.
     */
    fun withDualAutoStartingValues(): ProfileEditor = DualAutoFormStart.proposals(content).entries
        .fold(this) { editor, (limit, value) -> editor.withLimit(limit, ProfileValue.Entered(value)) }

    /** Why the amounts of the automatic dual bolus of [content] cannot be saved, per field (ADR 0089). */
    val dualAutoProblems: Map<ProfileLimit, ProfileFailure> get() = DualAutoSettings.problems(content)

    /** Why the calculation limits of [content] cannot be saved, per field (ADR 0085); empty when they can. */
    val limitsProblems: Map<ProfileLimit, ProfileFailure> get() = CalculationLimits.problems(content)

    /**
     * Fills the maximum change of the rounding by the arrow, when it holds no entered value, with [TrendRoundingFormStart]
     * (ADR 0090), as a typed value of this session: nothing is stored until the user saves, and an entered value wins.
     */
    fun withTrendRoundingStartingValues(): ProfileEditor = TrendRoundingFormStart.proposals(content).entries
        .fold(this) { editor, (limit, value) -> editor.withLimit(limit, ProfileValue.Entered(value)) }

    /** Why the rounding by the arrow of [content] cannot be saved, per field (ADR 0090); empty when it can. */
    val trendRoundingProblems: Map<ProfileLimit, ProfileFailure> get() = TrendRoundingSettings.problems(content)

    /** Why the switch of the carb curve of [content] cannot be saved (ADR 0095); empty when it can. */
    val carbCurveProblems: Map<ProfileLimit, ProfileFailure> get() = CarbCurveSettings.problems(content)

    /** Why the switch of the basal adjustment suggestion of [content] cannot be saved (ADR 0096); empty when it can. */
    val basalAdjustmentProblems: Map<ProfileLimit, ProfileFailure> get() = BasalAdjustmentSettings.problems(content)

    /** Declares the insulin curve (ADR 0027), with the same schema rule as [withLimit]. */
    fun withInsulinCurve(curve: Setting<InsulinCurveCode>): ProfileEditor =
        copy(content = content.withInsulinCurve(curve).compactedTo(start.schemaVersion))

    /** Declares the Warsaw strategy (ADR 0048), with the same schema rule as [withLimit]. */
    fun withWarsawStrategy(strategy: Setting<WarsawStrategyCode>): ProfileEditor =
        copy(content = content.withWarsawStrategy(strategy).compactedTo(start.schemaVersion))

    /**
     * Editor-only indicator (ADR 0013, §8): the segment's interval does not exist in [start] for the same parameter, or
     * exists with another value. Derived from [start] and [content]; never stored, fingerprinted or used for origin.
     */
    fun isModified(parameter: ProfileParameter, segment: TimeSegment): Boolean =
        start.schedule(parameter).segments.none { it == segment }

    val nextVersion: Long get() = baseVersion + 1
    val changed: Boolean get() = content != start
    fun toWrite() = ProfileWrite(baseVersion, content, origin, restoredFrom)
}

sealed interface ProfileEditorEdit {
    data class Changed(val editor: ProfileEditor) : ProfileEditorEdit
    data class Rejected(val reason: ProfileFailure) : ProfileEditorEdit
}

sealed interface ProfileRestore {
    val allowsCalculation: Boolean get() = false
    val allowsTreatment: Boolean get() = false
    data class Ready(val editor: ProfileEditor, val source: ProfileVersion, val latest: ProfileVersion) : ProfileRestore
    data class Rejected(val reason: ProfileFailure) : ProfileRestore
}

/** Use cases. No clinical interpretation, no calculation and no network. */
class ClinicalProfiles(
    private val repository: ClinicalProfileRepository,
    private val clock: ProfileClock,
    private val writer: String,
    private val zones: TimeZoneRules,
) {
    init { require(ProfileVersion.isValidWriter(writer)) }

    fun read(): ProfileHistory = when (val result = repository.readVersions()) {
        is ProfileRead.Failed -> ProfileHistory.Failed(result.reason)
        is ProfileRead.Loaded -> if (result.versions.isEmpty()) ProfileHistory.Missing else try {
            ProfileHistory.Loaded(result.versions.sortedByDescending { it.version })
        } catch (_: IllegalArgumentException) {
            ProfileHistory.Failed(ProfileFailure.INVALID_RECORD)
        }
    }

    fun newProfile(): ProfileEditor = ProfileContent.empty().let { ProfileEditor(0, it, it, null) }

    fun edit(history: ProfileHistory.Loaded): ProfileEditor =
        history.latest.let { ProfileEditor(it.version, it.content, it.content, null) }

    /** Pure: loads an older version's exact content as a new editor based on the latest version. Writes nothing. */
    fun restore(history: ProfileHistory.Loaded, version: Long): ProfileRestore {
        val latest = history.latest
        val source = history.version(version)
        if (source == null || version >= latest.version) return ProfileRestore.Rejected(ProfileFailure.INVALID_RECORD)
        if (source.contentSha256 == latest.contentSha256) return ProfileRestore.Rejected(ProfileFailure.UNCHANGED)
        return ProfileRestore.Ready(ProfileEditor(latest.version, source.content, source.content, version), source, latest)
    }

    fun parseTimeZone(input: String): TimeZoneInput {
        val text = input.trim()
        if (text.isEmpty()) return TimeZoneInput.Valid(Setting.NotConfigured)
        if (!ProfileTimeZone.isWellFormed(text) || !zones.exists(text)) return TimeZoneInput.Invalid(ProfileFailure.INVALID_TIME_ZONE)
        return TimeZoneInput.Valid(Setting.Declared(ProfileTimeZone(text)))
    }

    /** Gate state of the latest version (ADR 0014). Calculation and treatment stay blocked in every state. */
    fun readState(): ProfileGateState = ProfileGateState.of(repository.readRecord(), zones)

    /** Request for the version shown by [state]; [id] comes from [OperationIds] when the user acts. */
    fun confirmRequest(state: ProfileGateState.Evaluated, id: OperationId): ConfirmationRequest.Confirm =
        ConfirmationRequest.Confirm(id, state.latest.version, state.latest.contentSha256, state.record.lastEventSeq)

    /** Request to revoke the active confirmation shown by [state]; null when there is none to revoke. */
    fun revokeRequest(state: ProfileGateState.Evaluated, id: OperationId): ConfirmationRequest.Revoke? =
        state.activeConfirmation?.let { ConfirmationRequest.Revoke(id, it.seq, state.record.lastEventSeq) }

    /** Confirms or revokes. Reusing the same request is idempotent and never reactivates a revoked confirmation. */
    fun record(request: ConfirmationRequest): ConfirmationOutcome =
        when (val result = repository.appendConfirmation(request, clock.nowEpochMs(), writer, zones)) {
            is ConfirmationWrite.Failed -> ConfirmationOutcome.Rejected(result.reason)
            is ConfirmationWrite.Recorded ->
                ConfirmationOutcome.Recorded(result.event, result.replayed, ProfileGateState.of(result.record, zones))
        }

    /** Resolves an operation kept across recreation by its identity before anything else (ADR 0014, 9.3). */
    fun resolvePending(pending: ConfirmationRequest): PendingResolution = PendingConfirmations.resolve(pending, readState())

    fun save(editor: ProfileEditor): ProfileSave {
        val zone = editor.content.timeZone
        if (zone is Setting.Declared && !zones.exists(zone.value.id)) return ProfileSave.Failed(ProfileFailure.INVALID_TIME_ZONE)
        if (editor.glucoseDependentValuesLocked && editor.content.hasGlucoseDependentValues) {
            return ProfileSave.Failed(ProfileFailure.UNIT_CHANGE_WITH_VALUES)
        }
        // ADR 0072: incoherent Autosens settings are never stored; the form shows each cause on its field.
        editor.autosensProblems.values.firstOrNull()?.let { return ProfileSave.Failed(it) }
        // ADR 0089: an amount of 0 g is never stored; the form shows the cause on its field.
        editor.dualAutoProblems.values.firstOrNull()?.let { return ProfileSave.Failed(it) }

        // ADR 0085: a maximum bolus off the rounding step is never stored; the form shows the cause on the field.
        editor.limitsProblems.values.firstOrNull()?.let { return ProfileSave.Failed(it) }
        // ADR 0090: the rounding by the arrow on without a maximum change above 0 is never stored.
        editor.trendRoundingProblems.values.firstOrNull()?.let { return ProfileSave.Failed(it) }
        // ADR 0095: a switch of the carb curve other than 0 or 1 is never stored.
        editor.carbCurveProblems.values.firstOrNull()?.let { return ProfileSave.Failed(it) }
        // ADR 0096: so is a switch of the basal adjustment suggestion other than 0 or 1.
        editor.basalAdjustmentProblems.values.firstOrNull()?.let { return ProfileSave.Failed(it) }
        return repository.save(editor.toWrite(), clock.nowEpochMs(), writer)
    }
}

sealed interface TimeZoneInput {
    data class Valid(val zone: Setting<ProfileTimeZone>) : TimeZoneInput
    data class Invalid(val reason: ProfileFailure) : TimeZoneInput
}
