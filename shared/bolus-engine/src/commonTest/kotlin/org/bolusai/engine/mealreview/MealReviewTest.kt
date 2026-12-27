package org.bolusai.engine.mealreview

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic readings every five minutes; no reading here belongs to a person. */
class MealReviewTest {
    private val meal = 1_000_000_000_000L
    private fun at(minutes: Int) = meal + minutes * 60_000L

    /** Straight lines between the given minutes and values. */
    private fun curve(vararg knots: Pair<Int, Int>) = (0..300 step 5).map { minute ->
        val next = knots.first { it.first >= minute }
        val previous = knots.last { it.first <= minute }
        val span = next.first - previous.first
        ReviewReading(at(minute), if (span == 0) next.second
            else previous.second + (next.second - previous.second) * (minute - previous.first) / span)
    }

    private val flat = curve(0 to 100, 300 to 100)

    private fun request(readings: List<ReviewReading> = flat, target: Double? = 100.0) = MealReviewRequest(meal, at(300), target,
        MealReviewLimits.APPROVED, readings)

    private fun reviewed(request: MealReviewRequest) = assertIs<MealReviewOutcome.Reviewed>(MealReview.review(request))

    @Test
    fun theApprovedLimitsAreTheOnesOfTheOwner() {
        assertEquals(MealReviewLimits(70, 40, 30, 30, 180), MealReviewLimits.APPROVED)
        assertFalse(MealReview.USABLE_FOR_TREATMENT)
        assertFailsWith<IllegalArgumentException> { MealReviewLimits(0, 40, 30, 30, 180) }
    }

    @Test
    fun itWaitsForTheFourHours() {
        assertEquals(MealReviewOutcome.Pending(at(240)), MealReview.review(request().copy(nowEpochMs = at(240) - 1)))
        assertTrue(reviewed(request().copy(nowEpochMs = at(240))).clean)
        // What comes after the four hours is not of this meal.
        assertTrue(reviewed(request(curve(0 to 100, 240 to 100, 300 to 250))).clean)
    }

    @Test
    fun anEarlyRiseCountsFromTheTargetWhenTheMealStartedBelowIt() {
        assertTrue(reviewed(request(curve(0 to 75, 60 to 129, 120 to 100, 300 to 100))).clean)
        val early = reviewed(request(curve(0 to 75, 60 to 130, 120 to 100, 300 to 100))).findings.single()
        assertEquals(MealFinding.EarlyRise(ReviewReading(at(60), 130), 30), early)
        // From above the target it counts from where it started.
        assertTrue(reviewed(request(curve(0 to 130, 60 to 159, 120 to 120, 300 to 100))).clean)
    }

    @Test
    fun theEndIsHighOnlyAboveTheLimit() {
        assertTrue(reviewed(request(curve(0 to 100, 120 to 125, 240 to 140, 300 to 140))).findings
            .none { it is MealFinding.EndHigh })
        val high = reviewed(request(curve(0 to 100, 120 to 125, 240 to 141, 300 to 141))).findings
        assertEquals(MealFinding.EndHigh(ReviewReading(at(240), 141), 41), high.single { it is MealFinding.EndHigh })
    }

    @Test
    fun thePeakIsAboveTheLimitWithinThreeHoursAndNotWhenTheMealStartedThere() {
        fun peaks(result: MealReviewOutcome.Reviewed) = result.findings.filterIsInstance<MealFinding.PeakHigh>()
        // It may climb little and still pass the limit.
        assertEquals(listOf(MealFinding.PeakHigh(ReviewReading(at(60), 185), 180)),
            peaks(reviewed(request(curve(0 to 160, 60 to 185, 120 to 120, 300 to 100)))))
        assertTrue(reviewed(request(curve(0 to 160, 60 to 180, 120 to 120, 300 to 100))).clean)
        assertEquals(at(180), peaks(reviewed(request(curve(0 to 100, 120 to 100, 180 to 181, 240 to 130, 300 to 100))))
            .single().reading.atEpochMs)
        assertTrue(peaks(reviewed(request(curve(0 to 100, 180 to 150, 200 to 190, 300 to 100)))).isEmpty())
        val high = reviewed(request(curve(0 to 200, 60 to 210, 120 to 150, 300 to 100)))
        assertTrue(peaks(high).isEmpty())
        assertEquals(UncheckedCause.STARTED_ABOVE, high.unchecked[ReviewCheck.PEAK])
        assertFalse(high.clean)
    }

    @Test
    fun aRiseAfterThreeHoursIsLateAndComparedWithTheTwoHours() {
        val late = reviewed(request(curve(0 to 100, 120 to 90, 180 to 100, 230 to 135, 300 to 130)))
        assertEquals(listOf<MealFinding>(MealFinding.LateRise(ReviewReading(at(120), 90), ReviewReading(at(230), 135), 35)),
            late.findings)
        assertTrue(reviewed(request(curve(0 to 100, 120 to 90, 180 to 100, 230 to 129, 300 to 120))).clean)
    }

    @Test
    fun aLowIsBelowTheLimitNotAtIt() {
        assertTrue(reviewed(request(curve(0 to 100, 100 to 70, 200 to 100, 300 to 100))).clean)
        val low = reviewed(request(curve(0 to 100, 100 to 69, 200 to 100, 300 to 100))).findings.first()
        assertEquals(MealFinding.Low(ReviewReading(at(100), 69), false), low)
    }

    @Test
    fun aCorrectionIsAFindingAndWhatFollowsIsNotCreditedToTheBolus() {
        val result = reviewed(request(curve(0 to 100, 150 to 180, 240 to 100, 300 to 60))
            .copy(correctionsAtEpochMs = listOf(at(150))))
        assertTrue(result.notJudged.isEmpty())
        assertTrue(MealFinding.Corrected(listOf(at(150))) in result.findings)
        assertTrue(result.findings.any { it is MealFinding.EarlyRise })
        assertEquals(mapOf(ReviewCheck.PEAK to UncheckedCause.AFTER_CORRECTION, ReviewCheck.END to UncheckedCause.AFTER_CORRECTION,
            ReviewCheck.LATE to UncheckedCause.AFTER_CORRECTION), result.unchecked)
        // Before the meal, or after it closed, it is not of this meal.
        assertTrue(reviewed(request().copy(correctionsAtEpochMs = listOf(meal, at(241)))).clean)
    }

    @Test
    fun aLowAfterACorrectionSaysSo() {
        val result = reviewed(request(curve(0 to 100, 60 to 110, 200 to 60, 300 to 100))
            .copy(correctionsAtEpochMs = listOf(at(60))))
        assertEquals(MealFinding.Low(ReviewReading(at(200), 60), true), result.findings.first())
        assertEquals(UncheckedCause.AFTER_CORRECTION, result.unchecked[ReviewCheck.EARLY])
        assertEquals(UncheckedCause.AFTER_CORRECTION, result.unchecked[ReviewCheck.PEAK])
    }

    @Test
    fun aRescueIsAFindingAndNotAnotherMeal() {
        val result = reviewed(request().copy(rescuesAtEpochMs = listOf(at(200))))
        assertTrue(result.notJudged.isEmpty())
        assertEquals(listOf<MealFinding>(MealFinding.Rescued(listOf(at(200)))), result.findings)
        assertFalse(result.clean)
    }

    /** Owner, 2026-12-27: «valora solo hasta la próxima comida». */
    @Test
    fun theNextMealClosesTheReviewAndTheRestIsLeftUnchecked() {
        val knots = curve(0 to 100, 60 to 140, 120 to 100, 210 to 100, 240 to 250, 300 to 60)
        val result = reviewed(request(knots).copy(nowEpochMs = at(210), otherMealsAtEpochMs = listOf(at(210), at(230)),
            correctionsAtEpochMs = listOf(at(235)), rescuesAtEpochMs = listOf(at(238))))
        assertTrue(result.notJudged.isEmpty())
        assertEquals(listOf(MealFinding.EarlyRise::class), result.findings.map { it::class })
        assertEquals(mapOf(ReviewCheck.END to UncheckedCause.OTHER_MEAL, ReviewCheck.LATE to UncheckedCause.OTHER_MEAL),
            result.unchecked)
        assertEquals(at(210), result.nextMealAtEpochMs)
        assertEquals(140, result.facts?.peak?.mgDl)
        assertNull(result.facts?.end)
        assertFalse(result.clean)
        assertFalse(reviewed(request(knots).copy(simpleBolus = true, otherMealsAtEpochMs = listOf(at(210)))).dualHint)
        // It is not over before that meal.
        assertEquals(MealReviewOutcome.Pending(at(210)), MealReview.review(request(knots)
            .copy(nowEpochMs = at(209), otherMealsAtEpochMs = listOf(at(210)))))
    }

    @Test
    fun aMealSoonAfterLeavesAlmostEverythingUncheckedAndOneAfterTheCloseChangesNothing() {
        val soon = reviewed(request().copy(otherMealsAtEpochMs = listOf(at(30))))
        assertTrue(soon.notJudged.isEmpty())
        assertEquals(ReviewCheck.entries.associateWith { UncheckedCause.OTHER_MEAL }, soon.unchecked)
        // What was seen before it still counts, and its readings must be there.
        assertTrue(reviewed(request(curve(0 to 100, 20 to 65, 60 to 100, 300 to 100)).copy(otherMealsAtEpochMs = listOf(at(30))))
            .findings.single() is MealFinding.Low)
        assertEquals(listOf(NotJudged.READINGS_MISSING), reviewed(request(flat.filter { it.atEpochMs !in at(10)..at(60) })
            .copy(otherMealsAtEpochMs = listOf(at(90)))).notJudged)
        val later = reviewed(request().copy(otherMealsAtEpochMs = listOf(at(240))))
        assertTrue(later.clean)
        assertNull(later.nextMealAtEpochMs)
    }

    @Test
    fun exerciseAndTemporaryModesAreNotJudged() {
        assertEquals(listOf(NotJudged.EXERCISE, NotJudged.TEMPORARY_MODE),
            reviewed(request().copy(context = setOf(NotJudged.TEMPORARY_MODE, NotJudged.EXERCISE))).notJudged)
    }

    @Test
    fun missingReadingsAreNeverAGoodMeal() {
        val none = reviewed(request(emptyList()))
        assertEquals(listOf(NotJudged.READINGS_MISSING), none.notJudged)
        assertNull(none.facts)
        assertEquals(listOf(NotJudged.READINGS_MISSING), reviewed(request(flat.filter { it.atEpochMs !in at(100)..at(150) })).notJudged)
        val noTail = reviewed(request(flat.filter { it.atEpochMs !in at(190)..at(210) }))
        assertTrue(noTail.notJudged.isEmpty())
        assertEquals(mapOf(ReviewCheck.LATE to UncheckedCause.READINGS_MISSING), noTail.unchecked)
    }

    @Test
    fun aDualIsHintedOnlyForASimpleBolusThatClimbedLateAndNotEarly() {
        val late = curve(0 to 100, 120 to 90, 180 to 100, 230 to 135, 300 to 130)
        assertTrue(reviewed(request(late).copy(simpleBolus = true)).dualHint)
        assertFalse(reviewed(request(late)).dualHint)
        assertFalse(reviewed(request().copy(simpleBolus = true)).dualHint)
        assertFalse(reviewed(request(curve(0 to 100, 60 to 140, 120 to 90, 180 to 100, 230 to 135, 300 to 130))
            .copy(simpleBolus = true)).dualHint)
        assertFalse(reviewed(request(late).copy(simpleBolus = true, correctionsAtEpochMs = listOf(at(200)))).dualHint)
        assertFalse(reviewed(request(late).copy(simpleBolus = true, context = setOf(NotJudged.EXERCISE))).dualHint)
    }

    @Test
    fun anUnknownTargetLeavesItsChecksUnmadeAndIsNeverADefault() {
        val result = reviewed(request(target = null))
        assertEquals((ReviewCheck.entries - ReviewCheck.PEAK).associateWith { UncheckedCause.TARGET_UNKNOWN }, result.unchecked)
        assertFalse(result.clean)
    }
}
