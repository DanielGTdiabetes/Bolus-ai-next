package org.bolusai.engine.forecast

import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.cob.*
import org.bolusai.engine.iob.*
import kotlin.test.*

private const val MINUTE_MS = 60_000L

class MealRatesTest {
    private val t = 1766408400000L
    private val end = t + 240 * MINUTE_MS

    @Test fun insulinPeakRelativeToMealAndPartialWindow() {
        val action = InsulinAction(1, "a".repeat(64), true, InsulinCurve.BILINEAR, Quantity("5"), Input.Provided(75))
        val dose = InsulinDose("pre", t - 10 * MINUTE_MS, Quantity("2"), 0)
        val history = DoseHistory("synthetic", t - 600 * MINUTE_MS, end, 0, listOf(dose))
        val req = IobRequest(end, Input.Provided(action), Input.Provided(history))
        val trace = MealRates.insulin(req, t, 240)
        assertFalse(trace.usableForTreatment)
        assertEquals(65, trace.peak)
        assertNull(MealRates.insulin(req.copy(calculationAtEpochMs = t, history =
            Input.Provided(history.copy(coveredUntilEpochMs = t))), t, 240).peak)
        assertTrue(MealRates.insulin(req.copy(action = Input.Unavailable("profile.missing")), t, 240).values.isEmpty())
        val second = InsulinDose("second", t + 70 * MINUTE_MS, Quantity("6"), 0)
        val combined = MealRates.insulin(req.copy(history = Input.Provided(history.copy(doses = listOf(dose, second)))), t, 240)
        assertEquals(145, combined.peak)
    }

    @Test fun linearOrMissingMacrosNeverInventPeak() {
        val food = CarbEntry("one", t, Quantity("50"), Quantity("2"), Quantity("8"), Quantity("17"))
        fun rate(f: CarbEntry, model: CobModel = CobModel.CARB_CURVES) = MealRates.absorption(
            CobRequest(end, Input.Provided(CarbHistory("synthetic", t - 600 * MINUTE_MS, end, listOf(f))), model), "one", 240)
        assertNull(rate(food, CobModel.LINEAR).peak)
        assertNull(rate(food.copy(fatGrams = null)).peak)
        assertNotNull(rate(food).peak)
        assertEquals(0.0, rate(food).values[-10])
    }
}
