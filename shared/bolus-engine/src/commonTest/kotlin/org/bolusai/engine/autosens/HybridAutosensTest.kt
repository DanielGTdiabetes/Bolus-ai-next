package org.bolusai.engine.autosens

import org.bolusai.engine.EngineIdentity
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.SensitivityAdjustment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

internal fun localResult(outcome: LocalAutosensOutcome, fingerprint: String = "a".repeat(64)): LocalAutosensResult =
    LocalAutosensResult(EngineIdentity.VERSION, LocalAutosensRules.ID, LocalAutosensRules.LEGACY_SHA, NOW, fingerprint, outcome)

internal fun localComputed(ratio: Double, reason: String = "r", flags: List<String> = emptyList()): LocalAutosensOutcome.Computed =
    LocalAutosensOutcome.Computed(ratio, reason, flags, false, AutosensInputSummary(0, 0, null, null, null), 0, 0)

internal fun tddResult(outcome: DynamicIsfOutcome, fingerprint: String = "b".repeat(64)): DynamicIsfResult =
    DynamicIsfResult(EngineIdentity.VERSION, DynamicIsfRules.ID, DynamicIsfRules.LEGACY_SHA, NOW, fingerprint, outcome)

internal fun tddComputed(ratio: Double, recent: Double, baseline: Double, source: String): DynamicIsfOutcome.Computed =
    DynamicIsfOutcome.Computed(ratio, TddDebug(emptyMap(), emptyMap(), source, recent, 0.0, 0.0, baseline, ratio, false, null))

class HybridAutosensTest {
    @Test
    fun combineEqualsLegacy() {
        assertEquals(HybridAutosensRules.LEGACY_SHA, HYBRID_AUTOSENS_VECTORS_SHA)
        assertEquals(15, HYBRID_COMBINE_VECTORS.size)
        for (v in HYBRID_COMBINE_VECTORS) {
            val label = "${v.tdd} ${v.local} ${v.minRatio} ${v.maxRatio} ${v.flags} ${v.localError}"
            if (v.raises) {
                assertFailsWith<IllegalArgumentException>(label) {
                    HybridAutosens.legacyCombine(v.tdd, v.local, v.minRatio, v.maxRatio, v.flags, v.localError)
                }
                continue
            }
            val d = HybridAutosens.legacyCombine(v.tdd, v.local, v.minRatio, v.maxRatio, v.flags, v.localError)
            assertEquals(v.ratio, d.ratio, label)
            assertEquals(v.rawRatio, d.rawRatio, label)
            assertEquals(v.blocked, d.blocked, label)
            assertEquals(v.reason, d.reason, label)
            assertEquals(v.blockingFlags, d.blockingFlags, label)
        }
    }

    private fun request(v: HybridBlockVector) = HybridAutosensRequest(
        tdd = tddResult(if (v.tddFailed) DynamicIsfOutcome.Unavailable(listOf("dynamic_isf.synthetic_failure"))
        else tddComputed(v.tddRatio, v.recentTdd, v.baselineTdd, v.basalSource)),
        local = localResult(localComputed(v.localRatio, flags = v.localFlags)),
        minRatio = Input.Provided(v.minRatio),
        maxRatio = Input.Provided(v.maxRatio),
    )

    @Test
    fun theBolusBlockEqualsLegacy() {
        assertEquals(11, HYBRID_BLOCK_VECTORS.size)
        for (v in HYBRID_BLOCK_VECTORS) {
            val result = HybridAutosens.combine(request(v))
            assertFalse(result.usableForTreatment)
            assertEquals(v.ratio, result.ratio, v.name)
            assertEquals(v.reason, result.reason, v.name)
        }
    }

    private fun named(name: String) = HybridAutosens.combine(request(HYBRID_BLOCK_VECTORS.first { it.name == name }))

    @Test
    fun statesAndCauses() {
        assertEquals(HybridAutosensState.ADJUSTED, named("both_combined").state)
        assertTrue(named("both_combined").appliesNonNeutralRatio)
        assertEquals(HybridAutosensState.BLOCKED_GUARDRAIL, named("recent_hypo_neutralises").state)
        assertEquals(listOf("recent_hypos"), named("recent_hypo_neutralises").blockingFlags)
        assertEquals(HybridAutosensState.NEUTRAL_RATIO, named("neutral_product").state)
        assertFalse(named("neutral_product").appliesNonNeutralRatio)
        val failed = named("tdd_failed")
        assertEquals(HybridAutosensState.ERROR, failed.state)
        assertEquals(listOf("dynamic_isf.synthetic_failure"), failed.causes)
        assertEquals(1.0, failed.ratio)
        val inverted = named("bounds_inverted")
        assertEquals(HybridAutosensState.ERROR, inverted.state)
        assertEquals(listOf(AutosensCauses.RATIO_BOUNDS_INVALID), inverted.causes)

        val base = request(HYBRID_BLOCK_VECTORS.first { it.name == "both_combined" })
        val absentBound = HybridAutosens.combine(base.copy(maxRatio = Input.Unavailable("profile.autosens_max_ratio.not_configured")))
        assertEquals(HybridAutosensState.ERROR, absentBound.state)
        assertEquals(listOf("profile.autosens_max_ratio.not_configured"), absentBound.causes)

        // An unavailable local component is Legacy's `local_error`: neutral, blocked, causes kept.
        val noLocal = HybridAutosens.combine(base.copy(local = localResult(LocalAutosensOutcome.Unavailable(
            listOf("glucose.log.unreadable", "iob.action.not_configured")))))
        assertEquals(HybridAutosensState.BLOCKED_LOCAL_UNAVAILABLE, noLocal.state)
        assertEquals(1.0, noLocal.ratio)
        assertTrue(noLocal.blocked)
        assertEquals(listOf("glucose.log.unreadable", "iob.action.not_configured"), noLocal.causes)
        assertEquals("Autosens neutralizado: componente local no disponible (glucose.log.unreadable, " +
            "iob.action.not_configured) [TDD: Recent=40.5U, Base=38.4U, Basal src=real_doses]", noLocal.reason)
    }

    /**
     * ADR 0084: bounds that leave out the neutral ratio 1 leave Autosens without adjustment, with a stable cause. Before,
     * 1.05..1.2 turned a combined 1.155 into an applied ×1.155 and a recent hypo into a neutral 1 outside the bounds.
     */
    @Test
    fun boundsThatLeaveOutTheNeutralRatioLeaveAutosensWithoutAdjustment() {
        val base = request(HYBRID_BLOCK_VECTORS.first { it.name == "both_combined" })
        for ((low, high) in listOf(1.05 to 1.2, 0.7 to 0.95)) {
            val result = HybridAutosens.combine(base.copy(minRatio = Input.Provided(low), maxRatio = Input.Provided(high)))
            assertEquals(HybridAutosensState.ERROR, result.state, "$low..$high")
            assertEquals(AutosensCauses.NEUTRAL_RATIO, result.ratio)
            assertEquals(listOf(AutosensCauses.RATIO_BOUNDS_EXCLUDE_NEUTRAL), result.causes)
            assertFalse(result.appliesNonNeutralRatio)
            assertFalse(result.usableForTreatment)
            assertEquals(1.0, result.toSensitivityAdjustment().ratio)
        }
        // The neutral ratio on a bound is allowed: equal bounds of 1 are a Legacy-captured case.
        val pinned = HybridAutosens.combine(base.copy(minRatio = Input.Provided(1.0), maxRatio = Input.Provided(1.0)))
        assertEquals(HybridAutosensState.NEUTRAL_RATIO, pinned.state)
        assertEquals(HybridAutosensState.ADJUSTED,
            HybridAutosens.combine(base.copy(minRatio = Input.Provided(1.0), maxRatio = Input.Provided(1.2))).state)
    }

    @Test
    fun adjustmentForTheBolusAndFingerprint() {
        val result = named("both_combined")
        val adjustment = result.toSensitivityAdjustment()
        assertEquals(SensitivityAdjustment.Applied(result.ratio, result.reason, result.inputFingerprintSha256), adjustment)
        assertEquals(HybridAutosensRules.ID, result.ruleSetId)
        assertEquals("pending", result.ruleValidation)
        val base = request(HYBRID_BLOCK_VECTORS.first { it.name == "both_combined" })
        assertEquals(result.inputFingerprintSha256, HybridAutosens.combine(base).inputFingerprintSha256)
        assertNotEquals(result.inputFingerprintSha256,
            HybridAutosens.combine(base.copy(local = localResult(localComputed(1.1), "c".repeat(64)))).inputFingerprintSha256)
    }
}
