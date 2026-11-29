package org.bolusai.profile

import kotlin.test.*

/**
 * ADR 0034, «Copias antiguas de los ajustes»: only the current settings and their use are kept. Covers the retention
 * plan, the validation of pruned histories and every consumer of version and event numbers after a prune.
 */
class ProfileRetentionTest {
    private val zones = knownZones

    private fun confirm(seq: Long, version: ProfileVersion, op: Int = seq.toInt(), observed: Long = seq - 1) =
        ConfirmationEvent(seq, operationId(op), ConfirmationEventKind.CONFIRM, 1, version.version, version.contentSha256,
            null, observed, 1_000 + seq, "test/synthetic")

    private fun revoke(seq: Long, target: Long, op: Int = seq.toInt(), observed: Long = seq - 1) =
        ConfirmationEvent(seq, operationId(op), ConfirmationEventKind.REVOKE, 1, null, null, target, observed, 1_000 + seq,
            "test/synthetic")

    /** Three manual versions saved by an appending store (nothing pruned), as a store before ADR 0034 holds them. */
    private val appending = MemoryProfileRepository()
    private val useCases = profiles(appending)
    private val v1 = useCases.saved(useCases.newProfile().with(content()))
    private val v2 = useCases.saved(useCases.edit(useCases.loaded()).with(content(ratio = entered("11"))))
    private val v3 = useCases.saved(useCases.edit(useCases.loaded()).with(content(ratio = entered("12"))))

    private fun record(versions: List<ProfileVersion>, events: List<ConfirmationEvent>,
                       mark: RetentionMark = RetentionMark.NOTHING_PRUNED): ProfileRecord =
        (ProfileRecord.validate(versions, events, mark) as ProfileRecordRead.Loaded).record

    private fun invalid(versions: List<ProfileVersion>, events: List<ConfirmationEvent>, mark: RetentionMark) =
        assertEquals(ProfileRecordRead.Failed(ProfileFailure.INVALID_RECORD), ProfileRecord.validate(versions, events, mark),
            "$versions $events $mark")

    // --- The plan ------------------------------------------------------------------------------------------------

    @Test fun nothingToKeepOrRemoveWithoutAnyVersion() {
        assertEquals(RetentionPlan(RetentionMark.NOTHING_PRUNED, emptyList(), emptyList()),
            ProfileRetention.plan(record(emptyList(), emptyList())))
        assertFalse(ProfileRetention.plan(record(emptyList(), emptyList())).prunes)
    }

    @Test fun onlyTheLatestVersionIsKeptAndEventsAboutEarlierVersionsGo() {
        // Confirmed v1, revoked it, confirmed it again; then v2 was confirmed; then v3 was saved.
        val events = listOf(confirm(1, v1), revoke(2, 1), confirm(3, v1), confirm(4, v2))
        val plan = ProfileRetention.plan(record(listOf(v1, v2, v3), events))
        assertEquals(RetentionPlan(RetentionMark(3, 4), listOf(2L, 1L), listOf(4L, 3L, 2L, 1L)), plan)
        assertTrue(plan.prunes)
        // The single version left, without events, is a valid record whose next event is 5, never 1 again.
        val kept = record(listOf(v3), emptyList(), plan.mark)
        assertEquals(4L, kept.lastEventSeq)
        assertNull(kept.event(4))
        assertEquals(RetentionPlan(plan.mark, emptyList(), emptyList()), ProfileRetention.plan(kept))
    }

    @Test fun eventsAboutTheLatestVersionAreKeptWithTheirRevocations() {
        val events = listOf(confirm(1, v1), confirm(2, v3), revoke(3, 2), confirm(4, v3))
        val plan = ProfileRetention.plan(record(listOf(v1, v2, v3), events))
        assertEquals(RetentionPlan(RetentionMark(3, 1), listOf(2L, 1L), listOf(1L)), plan)
        val kept = record(listOf(v3), events.drop(1), plan.mark)
        assertEquals(VersionConfirmation.Active(confirm(4, v3)), kept.confirmationOf(3))
        assertEquals(revoke(3, 2), kept.revocationOf(2))
    }

    @Test fun revocationChainsAreRemovedWithTheConfirmationsTheyRevoke() {
        val chain = listOf(confirm(1, v1), revoke(2, 1), confirm(3, v1), revoke(4, 3), confirm(5, v2), revoke(6, 5),
            confirm(7, v3))
        assertEquals(RetentionPlan(RetentionMark(3, 6), listOf(2L, 1L), listOf(6L, 5L, 4L, 3L, 2L, 1L)),
            ProfileRetention.plan(record(listOf(v1, v2, v3), chain)))
        // A history the store cannot produce (a revocation of an earlier version's confirmation after a confirmation of
        // the latest one) still reaches a closed suffix: removing confirmation 1 removes revocation 3, and with it
        // everything before it. The fixpoint never keeps a reference to a removed event.
        val tangled = listOf(confirm(1, v1), confirm(2, v3), revoke(3, 1))
        assertEquals(RetentionPlan(RetentionMark(3, 3), listOf(2L, 1L), listOf(3L, 2L, 1L)),
            ProfileRetention.plan(record(listOf(v1, v2, v3), tangled)))
    }

    @Test fun aRestoredSourceIsKeptWithEverythingAfterItTransitively() {
        // c1, A, B, A restored from 2, B, A restored from 4: the latest needs 4, which needs 2.
        val repository = MemoryProfileRepository()
        val restoring = profiles(repository)
        fun manual(ratio: String) = restoring.saved(restoring.edit(restoring.loaded()).with(content(ratio = entered(ratio))))
        fun restored(from: Long) = restoring.saved((restoring.restore(restoring.loaded(), from) as ProfileRestore.Ready).editor)
        restoring.saved(restoring.newProfile().with(content(ratio = entered("9"))))
        manual("10"); manual("11"); restored(2); manual("11"); val latest = restored(4)
        assertEquals(4L, latest.restoredFrom)
        val all = (repository.readRecord() as ProfileRecordRead.Loaded).record
        val plan = ProfileRetention.plan(all)
        assertEquals(RetentionPlan(RetentionMark(2, 0), listOf(1L), emptyList()), plan)
        // The oldest kept version is validated without its previous one; its own source is not needed.
        val kept = record(repository.versions.filter { it.version >= 2 }, emptyList(), plan.mark)
        assertEquals(listOf(6L, 5L, 4L, 3L, 2L), (kept.history as ProfileHistory.Loaded).versions.map { it.version })
    }

    // --- Validation of pruned histories ------------------------------------------------------------------------

    @Test fun aPrunedHistoryLoadsAndKeepsCountingFromItsMark() {
        val mark = RetentionMark(3, 4)
        val loaded = record(listOf(v3), listOf(confirm(5, v3)), mark)
        assertEquals(5L, loaded.lastEventSeq)
        assertEquals(confirm(5, v3), loaded.event(5))
        assertNull(loaded.event(4))
        assertNull(loaded.event(6))
        assertEquals(mark, loaded.mark)
        assertNotEquals(record(listOf(v3), emptyList(), RetentionMark(3, 0)), record(listOf(v3), emptyList(), mark))
    }

    @Test fun gapsDanglingReferencesAndAWrongMarkAreStillRejected() {
        invalid(listOf(v3, v1), emptyList(), RetentionMark(1, 0))                        // gap in the middle
        invalid(listOf(v3), emptyList(), RetentionMark(2, 0))                            // oldest version missing
        invalid(listOf(v3), emptyList(), RetentionMark.NOTHING_PRUNED)                   // pruned without a mark
        invalid(listOf(v2, v3), emptyList(), RetentionMark(3, 0))                        // kept below the mark
        invalid(emptyList(), emptyList(), RetentionMark(1, 4))                           // a mark without any version
        invalid(listOf(v3), listOf(confirm(6, v3)), RetentionMark(3, 4))                 // first kept event missing
        invalid(listOf(v3), listOf(confirm(4, v3)), RetentionMark(3, 4))                 // event at or below the mark
        invalid(listOf(v3), listOf(confirm(5, v3), confirm(7, v3, observed = 6)), RetentionMark(3, 4)) // gap in events
        invalid(listOf(v3), listOf(confirm(2, v2)), RetentionMark(3, 1))                 // confirms a removed version
        invalid(listOf(v3), listOf(revoke(2, 1)), RetentionMark(3, 1))                   // revokes a removed event
        assertFailsWith<IllegalArgumentException> { RetentionMark(0, 0) }
        assertFailsWith<IllegalArgumentException> { RetentionMark(1, -1) }
    }

    @Test fun aKeptVersionWhoseRestoredSourceWasRemovedIsRejected() {
        val repository = MemoryProfileRepository()
        val restoring = profiles(repository)
        restoring.saved(restoring.newProfile().with(content()))
        restoring.saved(restoring.edit(restoring.loaded()).with(content(ratio = entered("11"))))
        restoring.saved((restoring.restore(restoring.loaded(), 1) as ProfileRestore.Ready).editor)
        invalid(repository.versions.filter { it.version >= 2 }, emptyList(), RetentionMark(2, 0))
        invalid(repository.versions.filter { it.version >= 3 }, emptyList(), RetentionMark(3, 0))
    }

    // --- Consumers of version and event numbers after a prune -----------------------------------------------------

    private val pruning = MemoryProfileRepository(prunes = true)
    private val clinical = profiles(pruning)
    private val ids = SequentialOperationIds(100)

    private fun saveNew(next: ProfileContent): ProfileVersion {
        val history = clinical.read()
        val editor = if (history is ProfileHistory.Loaded) clinical.edit(history) else clinical.newProfile()
        return clinical.saved(editor.with(next))
    }

    private fun evaluated() = clinical.readState() as ProfileGateState.Evaluated

    private fun confirmed(): ConfirmationEvent =
        (clinical.record(clinical.confirmRequest(evaluated(), ids.next())) as ConfirmationOutcome.Recorded).event

    @Test fun aSaveKeepsOnlyTheNewSettingsAndEventNumbersAreNeverReused() {
        saveNew(content())
        assertEquals(1L, confirmed().seq)
        val revocation = clinical.record(clinical.revokeRequest(evaluated(), ids.next())!!) as ConfirmationOutcome.Recorded
        assertEquals(2L, revocation.event.seq)
        assertEquals(3L, confirmed().seq)
        val second = saveNew(content(ratio = entered("11")))
        assertEquals(listOf(second), pruning.versions)
        assertEquals(emptyList(), pruning.events)
        assertEquals(RetentionMark(2, 3), pruning.mark)
        // The next version is latest + 1 and the next event continues after every number ever used.
        assertEquals(2L, second.version)
        assertEquals(4L, confirmed().seq)
        assertEquals(3L, saveNew(content(ratio = entered("12"))).version)
        assertEquals(RetentionMark(3, 4), pruning.mark)
        assertTrue(evaluated().confirmation is VersionConfirmation.Unconfirmed)
        assertEquals(emptyList(), evaluated().superseded)
    }

    @Test fun anIdenticalSaveRetryIsIdempotentWhileItsVersionIsCurrentAndAConflictAfterwards() {
        saveNew(content())
        val editor = clinical.edit(clinical.loaded()).with(content(ratio = entered("11")))
        val committed = clinical.saved(editor)
        assertEquals(ProfileSave.Saved(committed), clinical.save(editor))
        confirmed()
        // Retrying the same save once it is in use changes nothing: no version, no event is removed.
        assertEquals(ProfileSave.Saved(committed), clinical.save(editor))
        assertTrue(evaluated().confirmation is VersionConfirmation.Active)
        saveNew(content(ratio = entered("12")))
        // Version 2 is gone with the save of version 3: the late retry is a conflict, never a new version.
        assertEquals(ProfileSave.Failed(ProfileFailure.CONFLICT), clinical.save(editor))
        assertEquals(listOf(3L), pruning.versions.map { it.version })
    }

    @Test fun pendingOperationsAfterAPruneResolveByIdentityOrAreSuperseded() {
        saveNew(content())
        val earlier = confirmed()
        assertEquals(1L, earlier.seq)
        saveNew(content(ratio = entered("11")))
        // A use of the current settings recorded before recreation resolves by its identity.
        val current = clinical.confirmRequest(evaluated(), ids.next())
        assertEquals(1L, current.observedEventSeq)
        pruning.loseNextResponse = true
        assertTrue(clinical.record(current) is ConfirmationOutcome.Rejected)
        assertEquals(PendingResolution.Recorded::class, clinical.resolvePending(current)::class)
        // A revocation decided on the removed confirmation 1 is superseded; it can never revoke a later confirmation.
        val oldRevoke = ConfirmationRequest.Revoke(ids.next(), earlier.seq, earlier.seq)
        saveNew(content(ratio = entered("12")))
        assertTrue(clinical.resolvePending(oldRevoke) is PendingResolution.Superseded)
        // The use recorded for version 2 went with it: neither success nor failure is claimed.
        assertTrue(clinical.resolvePending(current) is PendingResolution.Superseded)
        // A use of the current settings that was not recorded stays open and is retried with the same identity.
        val open = clinical.confirmRequest(evaluated(), ids.next())
        assertTrue(clinical.resolvePending(open) is PendingResolution.Open)
        assertEquals(3L, (clinical.record(open) as ConfirmationOutcome.Recorded).event.seq)
        assertTrue(clinical.resolvePending(open) is PendingResolution.Recorded)
        // Policy: a request that observed a number below the mark is a state change, never an insert.
        val record = (pruning.readRecord() as ProfileRecordRead.Loaded).record
        assertEquals(ConfirmationDecision.Reject(ProfileFailure.CONFIRMATION_STATE_CHANGED), ConfirmationPolicy.evaluate(
            ConfirmationRequest.Confirm(ids.next(), 3, evaluated().latest.contentSha256, 0), 0, "w", record, zones))
    }

    @Test fun aRemovedVersionCannotBeRestored() {
        saveNew(content())
        saveNew(content(ratio = entered("11")))
        assertEquals(ProfileRestore.Rejected(ProfileFailure.INVALID_RECORD), clinical.restore(clinical.loaded(), 1))
        val forged = ProfileWrite(2, content(), ProfileOrigin.RESTORED, 1)
        assertEquals(ProfileSave.Failed(ProfileFailure.INVALID_RECORD), pruning.save(forged, 1, "w"))
    }
}
