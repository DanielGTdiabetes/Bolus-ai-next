package org.bolusai.profile

/**
 * What earlier saves removed from the store (ADR 0034, «Copias antiguas de los ajustes»): every version below
 * [oldestKeptVersion] and every confirmation event up to [eventsPrunedThrough]. The store keeps it with the rows and
 * only ever raises it, so [ProfileRecord.validate] can prove that nothing else is missing and the next event number
 * stays above every number ever used. It is technical bookkeeping, never a clinical value.
 */
data class RetentionMark(val oldestKeptVersion: Long, val eventsPrunedThrough: Long) {
    init { require(oldestKeptVersion >= 1 && eventsPrunedThrough >= 0) { ProfileFailure.INVALID_RECORD.code } }

    companion object {
        /** A store from which nothing was ever removed. */
        val NOTHING_PRUNED = RetentionMark(1, 0)
    }
}

/**
 * What a store keeps after a save. [mark] is the new mark; [droppedVersions] and [droppedEvents] are the numbers to
 * remove, newest first: a revocation is always removed before the confirmation it revokes and a version before the
 * older version it was restored from, so no reference ever points at a removed row.
 */
data class RetentionPlan(
    val mark: RetentionMark,
    val droppedVersions: List<Long>,
    val droppedEvents: List<Long>,
) {
    val prunes: Boolean get() = droppedVersions.isNotEmpty() || droppedEvents.isNotEmpty()
}

/**
 * Owner decision of 2026-11-29 (ADR 0034): settings copies that no calculation uses are not kept. A dose noted from a
 * test calculation stores its own complete copy of the values used, so only the current settings and their use are
 * needed. Pure and deterministic; the store applies the plan inside the save transaction and validates the result.
 */
object ProfileRetention {
    /**
     * Keeps the latest version and, only when it (or another kept version) names a restored source, every version from
     * that source up, so a kept version never references a removed one (a case left by restorations before ADR 0034).
     * Keeps the events from the smallest sequence number S such that no event from S on names a removed version or
     * revokes an event before S; S is found as a fixpoint, because removing a confirmation also removes its
     * revocation. In every history a store can write, only the latest version can be confirmed or revoked, so the
     * events about one version all follow those about earlier versions and the events about the latest version are
     * never removed: a pending operation about the current settings always resolves by its identity.
     */
    fun plan(record: ProfileRecord): RetentionPlan {
        val history = record.history as? ProfileHistory.Loaded
            ?: return RetentionPlan(record.mark, emptyList(), emptyList())
        var oldest = history.latest.version
        do {
            val before = oldest
            history.versions.filter { it.version >= oldest }.forEach { version ->
                version.restoredFrom?.let { if (it < oldest) oldest = it }
            }
        } while (oldest != before)

        var from = record.mark.eventsPrunedThrough + 1
        do {
            val before = from
            for (event in record.events) {
                if (event.seq < from) continue
                val dangling = when (event.kind) {
                    ConfirmationEventKind.CONFIRM -> checkNotNull(event.profileVersion) < oldest
                    ConfirmationEventKind.REVOKE -> checkNotNull(event.revokesSeq) < from
                }
                if (dangling) from = event.seq + 1
            }
        } while (from != before)

        return RetentionPlan(
            mark = RetentionMark(oldest, from - 1),
            droppedVersions = history.versions.map { it.version }.filter { it < oldest },
            droppedEvents = record.events.map { it.seq }.filter { it < from }.sortedDescending(),
        )
    }
}
