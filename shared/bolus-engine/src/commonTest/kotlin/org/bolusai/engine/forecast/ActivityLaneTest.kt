package org.bolusai.engine.forecast

import org.bolusai.engine.EngineIdentity
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.cob.CandidateCob
import org.bolusai.engine.cob.CarbEntry
import org.bolusai.engine.cob.CarbHistory
import org.bolusai.engine.cob.CobModel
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
            // ADR 0097: Walsh vectors diverge from Legacy's total; point 0 is checked against the calculator below.
            if (curve != InsulinCurve.WALSH) assertEquals(vector.totalU.toRawBits(), series.points.first().value.toRawBits(), vector.name)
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
        // ADR 0055: a log younger than its window is used as it is.
        assertTrue(shortWindow.iob is LaneSeries.Computed)
        assertTrue(shortWindow.cob is LaneSeries.Computed)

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

    // ADR 0068: the lane with something added at the calculation instant.

    private val logged = listOf(InsulinDose("d", NOW - 90 * MINUTE, Quantity("2.5"), 0))
    private val eaten = listOf(CarbEntry("m", NOW - 50 * MINUTE, Quantity("30")))

    private fun whatIf(insulin: Hypothetical, carbs: Hypothetical, action: Input<InsulinAction> = action(),
                       doses: Input<DoseHistory> = doses(logged), meals: Input<CarbHistory> = carbs(eaten)) =
        CandidateActivityLane.calculate(IobRequest(NOW, action, doses), CobRequest(NOW, meals), HypotheticalActivity(insulin, carbs))

    private fun amount(text: String) = Hypothetical.Amount(Quantity(text))

    @Test fun aHypotheticalDoseAndMealGiveBitForBitTheLaneOfAHistoryWhereTheyAreLoggedNow() {
        for (curve in InsulinCurve.entries) {
            val a = action(curve)
            val hypothetical = whatIf(amount("3.5"), amount("45"), a)
            val noted = lane(a, doses(logged + InsulinDose("noted", NOW, Quantity("3.5"), 0)),
                carbs(eaten + CarbEntry("noted", NOW, Quantity("45"))))
            val iob = computed(hypothetical.iob)
            val cob = computed(hypothetical.cob)
            assertEquals(computed(noted.iob).points.map { it.atEpochMs to it.value.toRawBits() },
                iob.points.map { it.atEpochMs to it.value.toRawBits() }, curve.code)
            assertEquals(computed(noted.cob).points.map { it.atEpochMs to it.value.toRawBits() },
                cob.points.map { it.atEpochMs to it.value.toRawBits() }, curve.code)
            // It is more than what is logged, and it lasts as long as a dose and a meal of this instant last.
            val base = lane(a, doses(logged), carbs(eaten))
            assertTrue(iob.points.first().value > computed(base.iob).points.first().value, curve.code)
            assertTrue(iob.exhaustedAtEpochMs > computed(base.iob).exhaustedAtEpochMs, curve.code)
            assertEquals(NOW + 4 * HOUR, cob.exhaustedAtEpochMs, curve.code)
            assertFalse(hypothetical.usableForTreatment)
            assertEquals(HypotheticalActivity(amount("3.5"), amount("45")), hypothetical.hypothetical)
            // Never the fingerprint of what is really logged.
            assertTrue(hypothetical.iobFingerprintSha256 != base.iobFingerprintSha256, curve.code)
            assertTrue(hypothetical.cobFingerprintSha256 != base.cobFingerprintSha256, curve.code)
        }
    }

    @Test fun onlyOneOfTheTwoCanBeAddedAndTheOtherSeriesIsTheLoggedOne() {
        val base = lane(action(), doses(logged), carbs(eaten))
        val onlyInsulin = whatIf(amount("1"), Hypothetical.None)
        assertEquals(base.cob, onlyInsulin.cob)
        assertEquals(base.cobFingerprintSha256, onlyInsulin.cobFingerprintSha256)
        assertTrue(computed(onlyInsulin.iob).points.first().value > computed(base.iob).points.first().value)
        val onlyCarbs = whatIf(Hypothetical.None, amount("20"))
        assertEquals(base.iob, onlyCarbs.iob)
        assertEquals(base.iobFingerprintSha256, onlyCarbs.iobFingerprintSha256)
        // 30 g fifty minutes ago leave 23.75 g; 20 g more now.
        assertEquals(43.75, computed(onlyCarbs.cob).points.first().value, 1e-9)
    }

    @Test fun nothingAddedOrAStatedZeroIsTheLaneOfTheHistory() {
        val base = lane(action(), doses(logged), carbs(eaten))
        for (none in listOf(Hypothetical.None, amount("0"))) {
            val result = whatIf(none, none)
            assertEquals(base.iob, result.iob)
            assertEquals(base.cob, result.cob)
            assertEquals(base.iobFingerprintSha256, result.iobFingerprintSha256)
            assertEquals(base.cobFingerprintSha256, result.cobFingerprintSha256)
        }
        assertEquals(null, base.hypothetical)
    }

    @Test fun anUnknownHypotheticalAmountBlocksItsOwnSeriesOnlyAndIsNeverReadAsNothingAdded() {
        val result = whatIf(amount("2"), Hypothetical.Unknown("meal.carbs.missing"))
        assertEquals(LaneSeries.Blocked(listOf("meal.carbs.missing")), result.cob)
        assertTrue(result.iob is LaneSeries.Computed)
        val other = whatIf(Hypothetical.Unknown("lane.hypothetical_dose.not_representable"), amount("20"))
        assertEquals(LaneSeries.Blocked(listOf("lane.hypothetical_dose.not_representable")), other.iob)
        assertTrue(other.cob is LaneSeries.Computed)
        assertFailsWith<IllegalArgumentException> { Hypothetical.Unknown(" ") }
    }

    @Test fun anUnknownHistoryOrProfileStaysBlockedWithItsCauseAndTheHypotheticalNeverStandsAlone() {
        val noLedger = whatIf(amount("3"), amount("40"), doses = Input.Unavailable("iob.history.tracking_not_started"),
            meals = Input.Unavailable("cob.history.tracking_not_started"))
        assertEquals(LaneSeries.Blocked(listOf("iob.history.tracking_not_started")), noLedger.iob)
        assertEquals(LaneSeries.Blocked(listOf("cob.history.tracking_not_started")), noLedger.cob)
        val noProfile = whatIf(amount("3"), amount("40"), action = Input.Unavailable("profile.insulin_action.missing"))
        assertEquals(LaneSeries.Blocked(listOf("profile.insulin_action.missing")), noProfile.iob)
        assertTrue(noProfile.cob is LaneSeries.Computed)
        // A history that does not reach the instant cannot take an entry at it either.
        val stale = whatIf(amount("3"), Hypothetical.None,
            doses = Input.Provided(DoseHistory("synthetic", NOW - 12 * HOUR, NOW - MINUTE, 0, logged)))
        assertTrue("iob.history.not_current" in (stale.iob as LaneSeries.Blocked).causes)
    }

    @Test fun ofADualBolusOnlyThePartGivenNowIsInTheLane() {
        // 5 U split as 3 U now and 2 U later: the caller adds the 3 U; the planned 2 U are not insulin given (ADR 0038).
        val a = action(InsulinCurve.LINEAR, dia = "4")
        val nowPart = whatIf(amount("3"), Hypothetical.None, a, doses = doses(emptyList()), meals = carbs(emptyList()))
        val iob = computed(nowPart.iob)
        assertEquals(3.0, iob.points.first().value)
        assertEquals(NOW + 4 * HOUR, iob.exhaustedAtEpochMs)
        assertTrue(iob.points.all { it.value <= 3.0 })
    }

    @Test fun aLoggedEntryWithTheHypotheticalIdentityBlocksInsteadOfBeingMerged() {
        val clash = whatIf(amount("1"), Hypothetical.None,
            doses = doses(listOf(InsulinDose(ActivityLaneRules.HYPOTHETICAL_DOSE_ID, NOW - HOUR, Quantity("1"), 0))))
        assertTrue("iob.history.duplicate_identity" in (clash.iob as LaneSeries.Blocked).causes)
    }

    /** ADR 0095: with the carb curve the lane follows it point by point, is no straight line and ends at its duration. */
    @Test fun withTheCarbCurveTheLaneFollowsItAndIsNoStraightLine() {
        val meal = CarbEntry("m", NOW - 30 * MINUTE, Quantity("60"), Quantity("0"), Quantity("40"), Quantity("40"))
        val request = CobRequest(NOW, carbs(listOf(meal)), CobModel.CARB_CURVES)
        val series = computed(CandidateActivityLane.calculate(IobRequest(NOW, action(), doses(emptyList())), request).cob)
        series.points.forEach { point ->
            val direct = CandidateCob.calculate(request.copy(calculationAtEpochMs = point.atEpochMs,
                history = carbs(listOf(meal)).let { Input.Provided(it.value.copy(coveredUntilEpochMs = point.atEpochMs)) }))
            assertEquals((direct.outcome as CobOutcome.Computed).grams.toRawBits(), point.value.toRawBits())
        }
        // The fatty meal lasts 360 min from when it was eaten, 30 min ago.
        assertEquals(NOW + 330 * MINUTE, series.exhaustedAtEpochMs)
        val drops = series.points.zipWithNext { a, b -> a.value - b.value }.dropLast(1)
        assertTrue(drops.max() - drops.min() > 0.1, "a straight line drops the same every step")
        // The same meal without the curve is the 4 h line.
        val linear = computed(CandidateActivityLane.calculate(IobRequest(NOW, action(), doses(emptyList())),
            CobRequest(NOW, carbs(listOf(meal)))).cob)
        assertEquals(NOW + 210 * MINUTE, linear.exhaustedAtEpochMs)
    }

    /** ADR 0130: a bolus of the other insulin given now is drawn as it will count once noted. */
    @Test fun aHypotheticalDoseKeepsItsOwnPeak() {
        val a = action(peak = 50)
        val drawn = CandidateActivityLane.calculate(IobRequest(NOW, a, doses(logged)), CobRequest(NOW, carbs(eaten)),
            HypotheticalActivity(amount("3.5"), amount("45"), ownPeakMinutes = 75))
        val noted = lane(a, doses(logged + InsulinDose("noted", NOW, Quantity("3.5"), 0, 75)), carbs(eaten))
        assertEquals(computed(noted.iob).points, computed(drawn.iob).points)
    }
}
