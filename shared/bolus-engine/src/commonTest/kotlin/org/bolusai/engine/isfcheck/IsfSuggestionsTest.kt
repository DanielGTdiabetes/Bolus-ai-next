package org.bolusai.engine.isfcheck

import org.bolusai.engine.EngineIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IsfSuggestionsTest {
    private val range = IsfCheckRules.LEGACY_BUCKETS.associate { (key, from, to) -> key to (from to to) }

    private fun result(days: Int, buckets: List<IsfBucketStat>): IsfCheckResult = IsfCheckResult(EngineIdentity.VERSION,
        IsfCheckRules.ID, IsfCheckRules.LEGACY_SHA, 0L, days,
        IsfCheckOutcome.Computed(buckets, emptyList(), false, 0, emptyMap(), "none", null))

    private fun stat(b: IsfSuggestionLegacyBucket): IsfBucketStat {
        val (from, to) = range.getValue(b.key)
        return IsfBucketStat(b.key, from, to, 10, b.current, b.median, null, b.changeRatio,
            IsfBucketStatus.entries.single { it.code == b.status },
            b.suggestion?.let { code -> IsfSuggestion.entries.single { it.code == code } }, b.suggested, b.confidence)
    }

    @Test fun everyLegacyVectorGivesTheSameSuggestions() {
        assertEquals(IsfSuggestionRules.LEGACY_SHA, ISF_SUGGESTION_VECTORS_SHA)
        assertEquals(21, ISF_SUGGESTION_VECTORS.size)
        for (v in ISF_SUGGESTION_VECTORS) {
            // The store keeps only pending ISF suggestions as blocking ranges, as Legacy's query does.
            val pending = v.existing.filter { it.parameter == "isf" && it.status == "pending" }
                .map { range.getValue(it.slot).let { (from, to) -> PendingIsfRange(from, to) } }
            val selection = IsfSuggestions.propose(result(v.days, v.buckets.map(::stat)), pending)
            assertEquals(v.skipped, selection.skipped, v.name)
            assertEquals(v.created.size, selection.proposals.size, v.name)
            v.created.zip(selection.proposals).forEach { (legacy, next) ->
                assertEquals(IsfSuggestionRules.PARAMETER, legacy.parameter, v.name)
                assertEquals("pending", legacy.status, v.name)
                assertEquals(IsfSuggestionRules.LEGACY_EVIDENCE_SOURCE, legacy.source, v.name)
                assertEquals(legacy.slot, next.bucketKey, v.name)
                assertEquals(range.getValue(legacy.slot), next.fromMinute to next.toMinute, v.name)
                assertEquals(legacy.direction, next.direction.code, v.name)
                assertEquals(legacy.reason, next.reason, v.name)
                assertEquals(legacy.changeRatio, next.changeRatio, v.name)
                assertEquals(legacy.confidence, next.confidence, v.name)
                assertEquals(legacy.oldIsf, next.oldIsf, v.name)
                assertEquals(legacy.newIsf, next.newIsf, v.name)
                assertEquals(legacy.medianObserved, next.medianObserved, v.name)
                assertEquals(legacy.daysAnalyzed, next.daysAnalyzed, v.name)
            }
            // Legacy as it is at the SHA never stores one: it stops on `bucket_name` at the first it would store.
            assertEquals(0, v.asIsCreated, v.name)
            assertEquals(v.asIsFailedOnBucketName, v.created.isNotEmpty() || v.skipped > v.asIsSkipped, v.name)
        }
    }

    @Test fun aBlockedCheckProposesNothing() {
        val blocked = IsfCheckResult(EngineIdentity.VERSION, IsfCheckRules.ID, IsfCheckRules.LEGACY_SHA, 0L, 14,
            IsfCheckOutcome.Blocked(listOf("profile.missing")))
        assertEquals(IsfSuggestionSelection(emptyList(), 0), IsfSuggestions.propose(blocked, emptyList()))
    }

    @Test fun aPieceCutByTheProfileIsNamedByItsMinutesAndOverlapsBlock() {
        val piece = IsfBucketStat("morn_360_570", 360, 570, 12, 50.0, 70.0, null, 0.4, IsfBucketStatus.STRONG_DROP,
            IsfSuggestion.INCREASE, 55.0, "high")
        val proposal = IsfSuggestions.propose(result(14, listOf(piece)), emptyList()).proposals.single()
        assertEquals("Mañana (06:00-09:30)", proposal.label)
        assertTrue(proposal.reason.startsWith("Análisis ISF (Mañana (06:00-09:30)): "))
        assertEquals("Mañana (06-12)", IsfSuggestions.label("morn", 360, 720))
        assertEquals("05:00-07:00", IsfSuggestions.label("autosens_advisor_300_420", 300, 420))
        // Any pending range that overlaps the piece blocks it, whatever its source; one that only touches does not.
        assertEquals(1, IsfSuggestions.propose(result(14, listOf(piece)), listOf(PendingIsfRange(500, 800))).skipped)
        assertEquals(1, IsfSuggestions.propose(result(14, listOf(piece)), listOf(PendingIsfRange(570, 800))).proposals.size)
        assertEquals(1, IsfSuggestions.propose(result(14, listOf(piece)), listOf(PendingIsfRange(0, 360))).proposals.size)
    }
}
