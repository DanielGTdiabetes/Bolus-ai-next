package org.bolusai.engine.cob

import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** ADR 0037: the candidate COB is the linear model of Legacy, bit for bit, and anything unknown blocks. */
class CandidateCobTest {
    private val now = LEGACY_COB_NOW_MS
    private val hour = 3_600_000L

    private fun history(entries: List<CarbEntry>, from: Long = now - 6 * hour, until: Long = now) =
        Input.Provided(CarbHistory("synthetic", from, until, entries))

    private fun entry(id: String, secondsBefore: Long, grams: String) = CarbEntry(id, now - secondsBefore * 1000, Quantity(grams))

    private fun computed(result: CobResult) = result.outcome as CobOutcome.Computed
    private fun causes(result: CobResult) = (result.outcome as CobOutcome.Blocked).causes

    @Test fun everyLegacyVectorIsReproducedExactly() {
        assertEquals(CandidateCobRules.LEGACY_SHA, LEGACY_COB_VECTORS_SHA)
        assertTrue(LEGACY_COB_VECTORS.size >= 10)
        for (vector in LEGACY_COB_VECTORS) {
            val result = CandidateCob.calculate(CobRequest(now, history(vector.entries.map { entry(it.id, it.secondsBefore, it.grams) })))
            // Legacy returns no total without entries and shows 0; a covered history without entries is 0 g here.
            val expected = vector.totalG ?: 0.0
            assertEquals(expected.toRawBits(), computed(result).grams.toRawBits(), vector.name)
            assertFalse(result.usableForTreatment)
            assertEquals("pending", result.ruleValidation)
            assertEquals(listOf(CobWarnings.TEST_ONLY, CobWarnings.RULES_NOT_APPROVED), result.warnings)
        }
    }

    @Test fun theContributionsExplainTheTotal() {
        val result = computed(CandidateCob.calculate(CobRequest(now, history(listOf(entry("a", 3600, "40"), entry("b", 18000, "50"))))))
        // Given newest first; listed and added oldest first, as Legacy.
        assertEquals(listOf("b", "a"), result.contributions.map { it.entryId })
        assertEquals(0.0, result.contributions[0].remainingGrams)
        assertEquals(30.0, result.contributions[1].remainingGrams)
        assertEquals(60.0, result.contributions[1].elapsedMinutes)
        assertEquals(30.0, result.grams)
        assertEquals(now - 4 * hour, result.requiredCoverageFromEpochMs)
    }

    @Test fun anUnknownHistoryIsNeverZero() {
        assertEquals(listOf("cob.history.read_pending"),
            causes(CandidateCob.calculate(CobRequest(now, Input.Unavailable("cob.history.read_pending")))))
    }

    @Test fun aHistoryShorterThanFourHoursComputesWithAWarningCodeAndMustReachTheInstant() {
        // ADR 0055 (owner decision 2026-12-04): Legacy has no coverage check; the history is used as it is.
        val exact = CandidateCob.calculate(CobRequest(now, history(emptyList(), from = now - 4 * hour)))
        assertEquals(0.0, computed(exact).grams)
        assertTrue(CobWarnings.HISTORY_SHORTER_THAN_WINDOW !in exact.warnings)
        val short = CandidateCob.calculate(CobRequest(now, history(listOf(entry("a", 3600, "40")), from = now - 2 * hour)))
        assertEquals(30.0, computed(short).grams)
        assertTrue(CobWarnings.HISTORY_SHORTER_THAN_WINDOW in short.warnings)
        assertTrue(CobWarnings.TEST_ONLY in short.warnings)
        assertTrue(!short.usableForTreatment)
        assertEquals(listOf("cob.history.not_current"),
            causes(CandidateCob.calculate(CobRequest(now, history(emptyList(), until = now - 1)))))
        assertEquals(listOf("cob.history.coverage_invalid", "cob.history.not_current"),
            causes(CandidateCob.calculate(CobRequest(now, history(emptyList(), from = now - 5 * hour, until = now - 6 * hour)))))
    }

    @Test fun inconsistentEntriesBlock() {
        fun blockedBy(vararg entries: CarbEntry) = causes(CandidateCob.calculate(CobRequest(now, history(entries.toList()))))
        // Legacy would count a future entry in full; Next does not guess.
        assertEquals(listOf("cob.history.future_entry", "cob.history.entry_outside_coverage"), blockedBy(entry("a", -1, "10")))
        assertEquals(listOf("cob.history.duplicate_identity"), blockedBy(entry("a", 60, "10"), entry("a", 120, "20")))
        assertEquals(listOf("cob.history.non_positive_carbs"), blockedBy(entry("a", 60, "0")))
        assertEquals(listOf("cob.history.entry_outside_coverage"), blockedBy(entry("a", 7 * 3600, "10")))
        assertEquals(listOf("cob.request.instant_out_of_range"),
            causes(CandidateCob.calculate(CobRequest(Long.MIN_VALUE + 1, history(emptyList(), Long.MIN_VALUE, Long.MIN_VALUE + 1)))))
    }

    @Test fun theFingerprintCoversTheInstantAndEveryEntry() {
        val base = CobRequest(now, history(listOf(entry("a", 60, "10"))))
        val same = CandidateCob.calculate(base).inputFingerprintSha256
        assertEquals(same, CandidateCob.calculate(base.copy()).inputFingerprintSha256)
        for (other in listOf(base.copy(calculationAtEpochMs = now + 1),
            CobRequest(now, history(listOf(entry("a", 60, "10.5")))),
            CobRequest(now, history(listOf(entry("b", 60, "10")))),
            CobRequest(now, history(listOf(entry("a", 61, "10")))),
            CobRequest(now, Input.Unavailable("cob.history.unreadable")))) {
            assertNotEquals(same, CandidateCob.calculate(other).inputFingerprintSha256)
        }
        assertTrue("rule_set=${CandidateCobRules.ID}\n" in CobCodec.encode(base))
    }
}
