package org.bolusai.engine.safety

import org.bolusai.engine.alerts.AlertGlucose
import org.bolusai.engine.alerts.AlertInput
import org.bolusai.engine.alerts.AlertIob
import org.bolusai.engine.alerts.AlertMeals
import org.bolusai.engine.alerts.AlertMode
import org.bolusai.engine.alerts.AlertPreferences
import org.bolusai.engine.alerts.AlertReading
import org.bolusai.engine.alerts.CandidateGlucoseAlerts
import org.bolusai.engine.candidate.CandidateEngine
import org.bolusai.engine.candidate.GlucoseOrigin
import org.bolusai.engine.candidate.GlucoseUnitCode
import org.bolusai.engine.candidate.GlucoseValue
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.engine.candidate.Warnings
import org.bolusai.engine.candidate.request
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull

class BolusSafetyWarningsTest {
    private val now = 1_800_000_000_000L
    private val minute = 60_000L
    /** The validity the platform passes for Dexcom (owner decision of 2026-11-28); a test value here. */
    private val maxAge = 10 * minute

    /** Readings every five minutes over the last 30, ending [endAgoMinutes] before now, falling [drop] in total. */
    private fun series(drop: Int, endAgoMinutes: Long = 0, start: Int = 200): List<AlertReading> {
        val end = now - endAgoMinutes * minute
        return (0..6).map { step ->
            val at = end - (30 - step * 5) * minute
            // Straight line from start to start - drop; the slope uses only the first and the last reading.
            AlertReading(at, if (step == 6) start - drop else start - drop * step / 6)
        }
    }

    private fun check(readings: Input<List<AlertReading>>) =
        BolusSafety.rapidFall(BolusSafetyRequest(now, readings, maxAge))

    private fun check(readings: List<AlertReading>) = check(Input.Provided(readings))

    @Test fun theRuleNumbersAreTheOwnerDecisions() {
        assertEquals(2.0, BolusSafetyRules.RAPID_FALL_AT_OR_ABOVE_MGDL_PER_MIN)
        assertEquals(70, BolusSafetyRules.HYPO_LEVEL_1_BELOW_MGDL)
        assertEquals(54, BolusSafetyRules.HYPO_LEVEL_2_BELOW_MGDL)
        assertEquals(15, BolusSafetyRules.HYPO_TREATMENT_CARBS_GRAMS)
        assertEquals(15, BolusSafetyRules.HYPO_RECHECK_MINUTES)
        assertEquals("pending", BolusSafetyRules.VALIDATION)
        assertEquals(30L, BolusSafety.SLOPE_WINDOW_MINUTES)
    }

    @Test fun aFallJustBelowTwoPerMinuteIsCalculatedWithoutWarning() {
        // 59 mg/dL in 30 min: 1.97 mg/dL per minute.
        val result = assertIs<RapidFallCheck.Clear>(check(series(59)))
        assertEquals(-59.0 / 30.0, result.slopeMgDlPerMinute)
        assertEquals(BolusSafetyCodes.RAPID_FALL_CLEAR, result.code)
    }

    @Test fun aFallOfExactlyTwoPerMinuteWarns() {
        val result = assertIs<RapidFallCheck.Falling>(check(series(60)))
        assertEquals(-2.0, result.slopeMgDlPerMinute)
        assertEquals(BolusSafetyCodes.RAPID_FALL_WARNING, result.code)
        assertEquals(now, result.latestAtEpochMs)
    }

    @Test fun aFallAboveTwoPerMinuteWarns() {
        assertIs<RapidFallCheck.Falling>(check(series(61)))
        assertIs<RapidFallCheck.Falling>(check(series(120)))
    }

    @Test fun aRiseOrAFlatLineNeverWarns() {
        assertIs<RapidFallCheck.Clear>(check(series(-90)))
        assertIs<RapidFallCheck.Clear>(check(series(0)))
    }

    @Test fun theSlopeIsTheOneOfTheAlerts() {
        val readings = series(75)
        val falling = assertIs<RapidFallCheck.Falling>(check(readings))
        val window = CandidateGlucoseAlerts.slopeWindow(readings.sortedBy { it.measuredAtEpochMs })
        assertEquals(CandidateGlucoseAlerts.slope(window), falling.slopeMgDlPerMinute)
        // The alerts read the same slope: 200 → 125 in 30 min is 2.5 mg/dL per minute.
        val cycle = CandidateGlucoseAlerts.cycle(emptyList(), AlertPreferences(true, AlertMode.ACTIVE, 0, 60, 15, 30),
            AlertInput(now, AlertGlucose.Readings(readings), AlertIob.Known(0.0), AlertMeals.Known(emptyList())), 43_200) { "id" }
        assertEquals(falling.slopeMgDlPerMinute, cycle.snapshot.slopeMgDlPerMinute)
    }

    @Test fun anUnavailableSourceIsNotCalculableWithItsCause() {
        assertEquals(RapidFallCheck.NotCalculable("dexcom_presentation.log_unreadable"),
            check(Input.Unavailable("dexcom_presentation.log_unreadable")))
    }

    @Test fun noReadingsIsNotCalculable() {
        assertEquals(RapidFallCheck.NotCalculable(BolusSafetyCodes.NO_READINGS), check(emptyList()))
    }

    @Test fun aSingleReadingIsTooFew() {
        assertEquals(RapidFallCheck.NotCalculable(BolusSafetyCodes.TOO_FEW_READINGS), check(listOf(AlertReading(now, 120))))
    }

    @Test fun readingsCloserThanTheAlertMinimumAreTooFew() {
        // Two readings 4 minutes apart: the alerts need 5 minutes for a slope.
        assertEquals(RapidFallCheck.NotCalculable(BolusSafetyCodes.TOO_FEW_READINGS),
            check(listOf(AlertReading(now - 4 * minute, 200), AlertReading(now, 100))))
    }

    @Test fun aGapBeforeTheLatestReadingIsNotCalculable() {
        // Readings exist, but none in the 30 minutes before the latest one.
        assertEquals(RapidFallCheck.NotCalculable(BolusSafetyCodes.GAP),
            check(listOf(AlertReading(now - 45 * minute, 200), AlertReading(now - 40 * minute, 190), AlertReading(now, 100))))
    }

    @Test fun anExpiredLatestReadingIsNotCalculable() {
        assertIs<RapidFallCheck.Falling>(check(series(90, endAgoMinutes = 10)))
        assertEquals(RapidFallCheck.NotCalculable(BolusSafetyCodes.LATEST_EXPIRED), check(series(90, endAgoMinutes = 11)))
    }

    @Test fun aFutureReadingIsNotCalculable() {
        assertEquals(RapidFallCheck.NotCalculable(BolusSafetyCodes.FUTURE_READING),
            check(series(90) + AlertReading(now + 1, 100)))
    }

    @Test fun aDuplicateInstantIsNotCalculable() {
        val readings = series(90)
        assertEquals(RapidFallCheck.NotCalculable(BolusSafetyCodes.DUPLICATE_READING),
            check(readings + readings.last().copy(mgDl = 180)))
    }

    @Test fun missingDataIsNeverAWarningFreeResult() {
        // Regression: every state without a slope is NotCalculable, never Clear.
        listOf(Input.Unavailable("x.cause"), Input.Provided(emptyList()), Input.Provided(listOf(AlertReading(now, 60))),
            Input.Provided(series(0, endAgoMinutes = 20))).forEach {
            assertIs<RapidFallCheck.NotCalculable>(check(it))
        }
    }

    private fun glucose(mgDl: String, unit: GlucoseUnitCode = GlucoseUnitCode.MG_DL) = Input.Provided(GlucoseValue(Quantity(mgDl),
        unit, GlucoseOrigin.MANUAL_ENTRY, 1_000L, measurementTimeVerified = false, sourceReference = "manual"))

    private fun guide(mgDl: String): HypoGuide? {
        val bolus = request(glucose = glucose(mgDl))
        return BolusSafety.hypoGuide(bolus, CandidateEngine.calculate(bolus))
    }

    @Test fun theHypoGuideFollowsTheStopOfTheBolusEngine() {
        assertNull(guide("70"))
        assertEquals(HypoGuide.LEVEL_1, guide("69"))
        assertEquals(HypoGuide.LEVEL_1, guide("54"))
        assertEquals(HypoGuide.LEVEL_2, guide("53"))
        assertEquals(HypoGuide.LEVEL_2, guide("40"))
        assertNull(guide("190"))
    }

    @Test fun withoutGlucoseThereIsNoStopAndNoGuide() {
        val bolus = request(glucose = Input.Unavailable("glucose.missing"))
        val result = CandidateEngine.calculate(bolus)
        assertFalse(Warnings.BELOW_HYPO_STOP in result.warnings)
        assertNull(BolusSafety.hypoGuide(bolus, result))
    }

    @Test fun theDoseIsTheSameWithAndWithoutAnyWarning() {
        listOf("190", "60", "45").forEach { mgDl ->
            val bolus = request(glucose = glucose(mgDl))
            val before = CandidateEngine.calculate(bolus)
            val falling = BolusSafety.evaluate(BolusSafetyRequest(now, Input.Provided(series(120)), maxAge), bolus, before)
            val clear = BolusSafety.evaluate(BolusSafetyRequest(now, Input.Provided(series(0)), maxAge), bolus, before)
            val unknown = BolusSafety.evaluate(BolusSafetyRequest(now, Input.Unavailable("x.cause"), maxAge), bolus, before)
            assertIs<RapidFallCheck.Falling>(falling.rapidFall)
            assertIs<RapidFallCheck.Clear>(clear.rapidFall)
            assertIs<RapidFallCheck.NotCalculable>(unknown.rapidFall)
            val after = CandidateEngine.calculate(bolus)
            // The result, its total, its warnings and its fingerprint: byte for byte the same.
            assertEquals(before, after)
            assertEquals(before.toString(), after.toString())
            assertEquals(before.inputFingerprintSha256, after.inputFingerprintSha256)
            // Below 70 the engine's own stop leaves the total at 0; the guide adds nothing to it.
            if (Warnings.BELOW_HYPO_STOP in before.warnings) assertEquals(0.0, (before.total as StepOutcome.Computed).units)
            listOf(falling, clear, unknown).forEach {
                assertFalse(it.usableForTreatment)
                assertEquals(BolusSafetyRules.ID, it.ruleSetId)
                assertFalse(it.rapidFall.code in before.warnings)
            }
        }
    }

    @Test fun withoutAResultThereIsNoGuideButTheFallIsStillChecked() {
        val warnings = BolusSafety.evaluate(BolusSafetyRequest(now, Input.Provided(series(90)), maxAge), null, null)
        assertNull(warnings.hypoGuide)
        assertIs<RapidFallCheck.Falling>(warnings.rapidFall)
    }
}
