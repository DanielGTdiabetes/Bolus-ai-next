package org.bolusai.engine.iob

import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * ADR 0097: the Walsh curve is the published exponential model (OpenAPS oref0 `lib/iob/calculate.js`, LoopKit
 * `ExponentialInsulinModel`). The literal values were computed with oref0's own expression, written as it is there
 * (`1 − S·(1 − a)·((t²/(tau·D·(1 − a)) − t/tau − 1)·e^(−t/tau) + 1)`), independently of the engine's rearrangement.
 */
class WalshPublishedModelTest {
    private fun remaining(t: Double, peak: Double, dia: Double) = InsulinCurves.remaining(InsulinCurve.WALSH, t, dia, peak)
    private fun activity(t: Double, peak: Double, dia: Double) = InsulinCurves.activity(InsulinCurve.WALSH, t, dia, peak)

    @Test
    fun remainingMatchesTheOref0Expression() {
        assertEquals(0.5568906271607268, remaining(97.0, 75.0, 330.0), 1e-12)
        assertEquals(0.6679385666679527, remaining(60.0, 55.0, 300.0), 1e-12)
        assertEquals(0.20817073431377964, remaining(180.0, 75.0, 360.0), 1e-12)
        assertEquals(0.5317439206357187, remaining(90.0, 75.0, 240.0), 1e-12)
    }

    @Test
    fun remainingStartsAtOneEndsAtZeroAndOnlyGoesDown() {
        for ((peak, dia) in listOf(75.0 to 330.0, 55.0 to 300.0, 75.0 to 240.0, 45.0 to 360.0)) {
            assertEquals(1.0, remaining(0.0, peak, dia))
            assertEquals(0.0, remaining(dia, peak, dia))
            assertEquals(0.0, remaining(dia + 1, peak, dia))
            var previous = 1.0
            var t = 1.0
            while (t < dia) {
                val value = remaining(t, peak, dia)
                assertTrue(value in 0.0..1.0 && value <= previous, "$peak $dia $t")
                previous = value
                t += 1.0
            }
        }
    }

    @Test
    fun activityIsZeroAtInjectionPeaksAtThePeakAndAddsUpToOneUnit() {
        for ((peak, dia) in listOf(75.0 to 330.0, 55.0 to 300.0, 75.0 to 240.0)) {
            assertEquals(0.0, activity(0.0, peak, dia))
            val step = 0.25
            var t = 0.0
            var area = 0.0
            var top = 0.0
            var topAt = 0.0
            while (t < dia) {
                val a = activity(t, peak, dia)
                val b = activity(t + step, peak, dia)
                area += (a + b) / 2 * step
                if (b > top) { top = b; topAt = t + step }
                // What is left is one unit minus what has acted: the two functions describe the same curve.
                assertEquals(remaining(t + step, peak, dia), 1 - area, 1e-4, "$peak $dia ${t + step}")
                t += step
            }
            assertEquals(1.0, area, 1e-4, "$peak $dia")
            assertTrue(abs(topAt - peak) <= step, "$peak $dia peak at $topAt")
        }
    }

    @Test
    fun aRiseFactorOfOneDoesNotDivideByZero() {
        // a = 2·tau/D = 1 at a peak of D·(1 − 1/√2): oref0's own expression divides by (1 − a) there.
        val dia = 330.0
        val peak = dia * (1 - 1 / kotlin.math.sqrt(2.0))
        assertTrue(InsulinCurves.walshValid(peak, dia))
        val value = remaining(100.0, peak, dia)
        assertTrue(value.isFinite() && value > 0.0 && value < 1.0, "$value")
    }

    @Test
    fun aPeakAtOrAfterHalfTheDurationHasNoCurve() {
        assertFalse(InsulinCurves.walshValid(120.0, 240.0))
        assertFalse(InsulinCurves.walshValid(150.0, 240.0))
        assertTrue(InsulinCurves.walshValid(75.0, 240.0))
    }

    @Test
    fun ninetySevenMinutesAfterFourUnitsMoreThanHalfIsStillActive() {
        // The owner's report of 2026-12-07: 4 U at 13:19, DIA 5.5 h, peak 75 min, Inicio at 14:56. Legacy's curve
        // left 0.98 U; the published model leaves 2.23 U.
        val now = 1_800_000_000_000L
        val result = CandidateIob.calculate(IobRequest(now,
            Input.Provided(InsulinAction(1, "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", true,
                InsulinCurve.WALSH, Quantity("5.5"), Input.Provided(75))),
            Input.Provided(DoseHistory("next-local-history:v1", now - 6 * 3_600_000L, now, 0,
                listOf(InsulinDose("d1", now - 97 * 60_000L, Quantity("4"), 0))))))
        val units = (result.outcome as IobOutcome.Computed).units
        assertEquals(4 * 0.5568906271607268, units, 1e-12)
        assertTrue(4 * LegacyWalshReference.remaining(97.0, 75.0, 330.0) < 1.0)
    }
}
