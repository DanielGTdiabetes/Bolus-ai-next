package org.bolusai.engine.autosens

import org.bolusai.engine.candidate.Input
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class DynamicIsfTest {
    private fun request(v: DynamicIsfVector) = DynamicIsfRequest(
        nowEpochMs = v.nowEpochMs,
        boluses = Input.Provided(v.boluses.map { (at, units) -> TddBolus(at, units) }),
        realBasalByDaysAgo = Input.Provided(v.realBasal.toMap()),
        scheduleBasalSumU = Input.Provided(v.scheduleSum),
        typicalTddU = Input.Provided(v.tdd),
        minRatio = Input.Provided(v.minRatio),
        maxRatio = Input.Provided(v.maxRatio),
    )

    @Test
    fun reproducesEveryLegacyVector() {
        assertEquals(DynamicIsfRules.LEGACY_SHA, DYNAMIC_ISF_VECTORS_SHA)
        assertEquals(30, DYNAMIC_ISF_VECTORS.size)
        for (v in DYNAMIC_ISF_VECTORS) {
            val result = DynamicIsf.calculate(request(v))
            assertFalse(result.usableForTreatment)
            val outcome = result.outcome as? DynamicIsfOutcome.Computed ?: error("${v.name}: ${result.outcome}")
            assertEquals(v.ratio, outcome.ratio, v.name)
            val d = outcome.debug
            assertEquals(v.bolusByDay, d.bolusByDay.toList(), v.name)
            assertEquals(v.basalByDay, d.basalByDay.toList(), v.name)
            assertEquals(v.basalSource, d.basalSource, v.name)
            assertEquals(v.recentTdd, d.recentTdd, v.name)
            assertEquals(v.weekAvgTdd, d.weekAvgTdd, v.name)
            assertEquals(v.weightedTdd, d.weightedTdd, v.name)
            assertEquals(v.baselineTdd, d.baselineTdd, v.name)
            assertEquals(v.finalRatio, d.finalRatio, v.name)
            assertEquals(v.safetyTriggered, d.safetyTriggered, v.name)
            assertEquals(v.safetyReason, d.safetyReason, v.name)
        }
    }

    private val base = request(DYNAMIC_ISF_VECTORS.first { it.name == "real_doses_every_day" })

    private fun causes(request: DynamicIsfRequest) = (DynamicIsf.calculate(request).outcome as DynamicIsfOutcome.Unavailable).causes

    @Test
    fun absentInputsAreCausesNotTheLegacyCatchAll() {
        assertEquals(listOf("doses.log.unreadable", "basal.log.not_started", "profile.basal_schedule.not_in_schema",
            "profile.typical_tdd.not_in_schema", "profile.autosens_min_ratio.not_configured"),
            causes(base.copy(boluses = Input.Unavailable("doses.log.unreadable"),
                realBasalByDaysAgo = Input.Unavailable("basal.log.not_started"),
                scheduleBasalSumU = Input.Unavailable("profile.basal_schedule.not_in_schema"),
                typicalTddU = Input.Unavailable("profile.typical_tdd.not_in_schema"),
                minRatio = Input.Unavailable("profile.autosens_min_ratio.not_configured"))))
        assertEquals(listOf(AutosensCauses.BOLUS_INVALID), causes(base.copy(boluses = Input.Provided(listOf(TddBolus(NOW, Double.NaN))))))
        assertEquals(listOf(AutosensCauses.REAL_BASAL_INVALID), causes(base.copy(realBasalByDaysAgo = Input.Provided(mapOf(7 to 18.0)))))
        assertEquals(listOf(AutosensCauses.SCHEDULE_BASAL_INVALID), causes(base.copy(scheduleBasalSumU = Input.Provided(-1.0))))
        assertEquals(listOf(AutosensCauses.TYPICAL_TDD_INVALID), causes(base.copy(typicalTddU = Input.Provided(Double.POSITIVE_INFINITY))))
        assertEquals(listOf(AutosensCauses.RATIO_BOUNDS_INVALID), causes(base.copy(minRatio = Input.Provided(1.5))))
    }

    /** ADR 0084: bounds must hold the neutral ratio 1; Legacy-valid bounds that leave it out are refused, not clamped. */
    @Test
    fun boundsThatLeaveOutTheNeutralRatioAreRefused() {
        assertEquals(listOf(AutosensCauses.RATIO_BOUNDS_EXCLUDE_NEUTRAL),
            causes(base.copy(minRatio = Input.Provided(1.05), maxRatio = Input.Provided(1.2))))
        assertEquals(listOf(AutosensCauses.RATIO_BOUNDS_EXCLUDE_NEUTRAL),
            causes(base.copy(minRatio = Input.Provided(0.7), maxRatio = Input.Provided(0.95))))
        // Invalid bounds keep their own cause; the neutral check comes after.
        assertEquals(listOf(AutosensCauses.RATIO_BOUNDS_INVALID),
            causes(base.copy(minRatio = Input.Provided(1.3), maxRatio = Input.Provided(1.2))))
        for ((low, high) in listOf(1.0 to 1.0, 1.0 to 1.2, 0.7 to 1.0)) {
            val outcome = DynamicIsf.calculate(base.copy(minRatio = Input.Provided(low), maxRatio = Input.Provided(high))).outcome
            assertTrue(outcome is DynamicIsfOutcome.Computed, "$low..$high")
        }
    }

    @Test
    fun aDeclaredZeroTypicalTddIsLegacyNone() {
        val none = DynamicIsf.calculate(base.copy(typicalTddU = Input.Provided(null))).outcome as DynamicIsfOutcome.Computed
        val zero = DynamicIsf.calculate(base.copy(typicalTddU = Input.Provided(0.0))).outcome as DynamicIsfOutcome.Computed
        assertEquals(none, zero)
    }

    @Test
    fun identityAndFingerprint() {
        val result = DynamicIsf.calculate(base)
        assertEquals(DynamicIsfRules.ID, result.ruleSetId)
        assertEquals("pending", result.ruleValidation)
        assertEquals(result.inputFingerprintSha256, DynamicIsf.calculate(base).inputFingerprintSha256)
        assertNotEquals(result.inputFingerprintSha256,
            DynamicIsf.calculate(base.copy(typicalTddU = Input.Provided(36.0))).inputFingerprintSha256)
    }
}
