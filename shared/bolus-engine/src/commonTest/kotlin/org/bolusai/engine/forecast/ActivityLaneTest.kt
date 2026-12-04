package org.bolusai.engine.forecast

import org.bolusai.engine.EngineIdentity
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.cob.CandidateCob
import org.bolusai.engine.cob.CarbEntry
import org.bolusai.engine.cob.CarbHistory
import org.bolusai.engine.cob.CobOutcome
import org.bolusai.engine.cob.CobRequest
import org.bolusai.engine.cob.LEGACY_COB_VECTORS
import org.bolusai.engine.iob.CandidateIob
import org.bolusai.engine.iob.DoseHistory
import org.bolusai.engine.iob.InsulinAction
import org.bolusai.engine.iob.InsulinCurve
import org.bolusai.engine.iob.InsulinDose
import org.bolusai.engine.iob.IobOutcome
import org.bolusai.engine.iob.IobRequest
import org.bolusai.engine.iob.LEGACY_IOB_VECTORS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val NOW = 1791799200000L
private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
private const val FINGERPRINT = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

private fun action(curve: InsulinCurve = InsulinCurve.WALSH, dia: String = "4", peak: Int = 75) = Input.Provided(
    InsulinAction(1, FINGERPRINT, true, curve, Quantity(dia),
        if (curve.usesPeak) Input.Provided(peak) else Input.Unavailable("profile.insulin_peak.not_used_by_curve")),
)

private fun doses(list: List<InsulinDose>, from: Long = NOW - 12 * HOUR, maxExtended: Int = 0) =
    Input.Provided(DoseHistory("synthetic", from, NOW, maxExtended, list))

private fun carbs(list: List<CarbEntry>, from: Long = NOW - 12 * HOUR) = Input.Provided(CarbHistory("synthetic", from, NOW, list))

private fun lane(action: Input<InsulinAction>, doses: Input<DoseHistory>, carbs: Input<CarbHistory>) =
    CandidateActivityLane.calculate(IobRequest(NOW, action, doses), CobRequest(NOW, carbs))

private fun computed(series: LaneSeries) = series as? LaneSeries.Computed ?: error("blocked: $series")

/** ADR 0040: the lane is the candidate IOB and COB at later instants, bit for bit, and anything unknown blocks. */
class ActivityLaneTest {
    @Test fun everyIobLegacyVectorStartsTheSeriesAndEveryPointIsTheCalculatorAtThatInstant() {
        for (vector in LEGACY_IOB_VECTORS) {
            val curve = InsulinCurve.fromCode(vector.curve) ?: error(vector.curve)
            val list = vector.doses.map { InsulinDose(it.id, NOW - it.secondsBefore * 1000L, Quantity(it.units), it.extendedMinutes) }
            val maxExtended = list.maxOfOrNull { it.extendedMinutes } ?: 0
            val a = action(curve, vector.diaHours, vector.peakMinutes)
            val series = computed(lane(a, doses(list, maxExtended = maxExtended), carbs(emptyList())).iob)
            assertEquals(vector.totalU.toRawBits(), series.points.first().value.toRawBits(), vector.name)
            series.points.forEachIndexed { k, point ->
                assertEquals(NOW + k * ActivityLaneRules.STEP_MS, point.atEpochMs, vector.name)
                // The same doses, k steps further in the past, at the vector's own instant: integer shift, same doubles.
                val shifted = list.map { it.copy(administeredAtEpochMs = it.administeredAtEpochMs - (point.atEpochMs - NOW)) }
                val direct = CandidateIob.calculate(IobRequest(NOW, a,
                    doses(shifted, from = NOW - 12 * HOUR - (point.atEpochMs - NOW), maxExtended = maxExtended)))
                val units = (direct.outcome as IobOutcome.Computed).units
                assertEquals(units.toRawBits(), point.value.toRawBits(), "${vector.name} point $k")
            }
            assertEquals(0.0, series.points.last().value, vector.name)
            assertTrue(series.points.dropLast(1).all { it.value > 0.0 }, vector.name)
        }
    }

    @Test fun everyCobLegacyVectorStartsTheSeriesAndEveryPointIsTheCalculatorAtThatInstant() {
        for (vector in LEGACY_COB_VECTORS) {
            val list = vector.entries.map { CarbEntry(it.id, NOW - it.secondsBefore * 1000L, Quantity(it.grams)) }
            val series = computed(lane(action(), doses(emptyList()), carbs(list)).cob)
            assertEquals((vector.totalG ?: 0.0).toRawBits(), series.points.first().value.toRawBits(), vector.name)
            series.points.forEachIndexed { k, point ->
                val shift = point.atEpochMs - NOW
                val shifted = list.map { it.copy(eatenAtEpochMs = it.eatenAtEpochMs - shift) }
                val direct = CandidateCob.calculate(CobRequest(NOW, carbs(shifted, from = NOW - 12 * HOUR - shift)))
                assertEquals((direct.outcome as CobOutcome.Computed).grams.toRawBits(), point.value.toRawBits(),
                    "${vector.name} point $k")
            }
            assertEquals(0.0, series.points.last().value, vector.name)
        }
    }

    @Test fun aWalshBolusRunsOutExactlyAtItsDiaAndTheLinearMealAtFourHours() {
        val result = lane(action(dia = "4"), doses(listOf(InsulinDose("d", NOW - 60 * MINUTE, Quantity("3"), 0))),
            carbs(listOf(CarbEntry("m", NOW - 60 * MINUTE, Quantity("40")))))
        val iob = computed(result.iob)
        // Given an hour ago with a 4 h action: nothing left three hours from now, and something left just before.
        assertEquals(NOW + 3 * HOUR, iob.exhaustedAtEpochMs)
        assertTrue(iob.points[iob.points.size - 2].value > 0.0)
        val cob = computed(result.cob)
        assertEquals(NOW + 3 * HOUR, cob.exhaustedAtEpochMs)
        assertEquals(30.0, cob.points.first().value)
        assertEquals(37, cob.points.size)
        assertTrue(cob.points.zipWithNext().all { (a, b) -> b.value < a.value })
        assertFalse(result.usableForTreatment)
        assertEquals(ActivityLaneRules.ID, result.ruleSetId)
        assertEquals(EngineIdentity.VERSION, result.engineVersion)
        assertEquals(CandidateIob.calculate(IobRequest(NOW, action(dia = "4"),
            doses(listOf(InsulinDose("d", NOW - 60 * MINUTE, Quantity("3"), 0))))).inputFingerprintSha256,
            result.iobFingerprintSha256)
    }

    @Test fun anExtendedBolusStillBeingDeliveredKeepsItsUndeliveredPartUntilItIsDelivered() {
        val result = lane(action(), doses(listOf(InsulinDose("e", NOW - 30 * MINUTE, Quantity("4"), 120)), maxExtended = 120),
            carbs(emptyList()))
        val iob = computed(result.iob)
        // 24 chunks of 5 min: the last one starts 115 min after the start (85 min from now) and acts for 4 h.
        assertEquals(NOW + 85 * MINUTE + 4 * HOUR, iob.exhaustedAtEpochMs)
        assertTrue(iob.points.first { it.atEpochMs == NOW + 85 * MINUTE }.value > 0.0)
    }

    @Test fun nothingLoggedIsAKnownZeroAtOnePoint() {
        val result = lane(action(), doses(emptyList()), carbs(emptyList()))
        assertEquals(listOf(LanePoint(NOW, 0.0)), computed(result.iob).points)
        assertEquals(listOf(LanePoint(NOW, 0.0)), computed(result.cob).points)
    }

    @Test fun anUnknownIobOrCobBlocksItsOwnSeriesOnlyWithTheSameCauses() {
        val noProfile = lane(Input.Unavailable("profile.insulin_action.missing"), doses(emptyList()),
            carbs(listOf(CarbEntry("m", NOW - 10 * MINUTE, Quantity("20")))))
        assertEquals(LaneSeries.Blocked(listOf("profile.insulin_action.missing")), noProfile.iob)
        assertTrue(noProfile.cob is LaneSeries.Computed)

        val shortWindow = lane(action(), doses(emptyList(), from = NOW - HOUR), carbs(emptyList(), from = NOW - HOUR))
        assertEquals(LaneSeries.Blocked(listOf("iob.history.insufficient_window")), shortWindow.iob)
        assertEquals(LaneSeries.Blocked(listOf("cob.history.insufficient_window")), shortWindow.cob)

        val unread = lane(action(), Input.Unavailable("iob.history.unreadable"), Input.Unavailable("cob.history.unreadable"))
        assertEquals(LaneSeries.Blocked(listOf("iob.history.unreadable")), unread.iob)
        assertEquals(LaneSeries.Blocked(listOf("cob.history.unreadable")), unread.cob)
    }

    @Test fun aFutureEntryBlocksInsteadOfBeingDrawn() {
        val result = lane(action(), Input.Provided(DoseHistory("synthetic", NOW - 12 * HOUR, NOW + HOUR, 0,
            listOf(InsulinDose("f", NOW + 10 * MINUTE, Quantity("2"), 0)))), carbs(emptyList()))
        assertTrue("iob.history.future_dose" in (result.iob as LaneSeries.Blocked).causes)
    }

    @Test fun aSeriesThatWouldNotEndWithinTheTechnicalGuardBlocks() {
        val result = lane(action(curve = InsulinCurve.LINEAR, dia = "30"),
            doses(listOf(InsulinDose("d", NOW - MINUTE, Quantity("1"), 0)), from = NOW - 31 * HOUR), carbs(emptyList()))
        assertEquals(LaneSeries.Blocked(listOf(ActivityLaneCauses.HORIZON_EXCEEDED)), result.iob)
    }

    @Test fun bothRequestsMustBeAtTheSameInstant() {
        assertFailsWith<IllegalArgumentException> {
            CandidateActivityLane.calculate(IobRequest(NOW, action(), doses(emptyList())), CobRequest(NOW + 1, carbs(emptyList())))
        }
    }
}
