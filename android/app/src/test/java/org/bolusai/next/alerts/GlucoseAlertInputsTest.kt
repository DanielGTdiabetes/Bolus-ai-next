package org.bolusai.next.alerts

import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.engine.alerts.AlertGlucose
import org.bolusai.engine.alerts.AlertMeal
import org.bolusai.engine.alerts.AlertMeals
import org.bolusai.engine.alerts.AlertReading
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealLogState
import org.junit.Assert.assertEquals
import org.junit.Test

/** ADR 0049: what the phone reads becomes the input of the alerts without filling anything in. Synthetic data only. */
class GlucoseAlertInputsTest {
    private fun meal(id: String, carbs: String, at: Long, occurred: Long? = null) =
        MealEvent.Meal(id, at, "test/synthetic", carbs, null, null, null, null, null, occurred)

    @Test fun theChartReadingsPassUnchangedAndAnUnavailableChartKeepsItsCause() {
        val series = GlucoseChartPresentation.Series(0, 3_600_000, listOf(GlucoseChartPoint(1_000, 74),
            GlucoseChartPoint(301_000, 70)), emptyList(), 0)
        assertEquals(AlertGlucose.Readings(listOf(AlertReading(1_000, 74), AlertReading(301_000, 70))),
            GlucoseAlertInputs.glucose(series))
        assertEquals(AlertGlucose.Unavailable("dexcom_presentation.receiver_disabled"),
            GlucoseAlertInputs.glucose(GlucoseChartPresentation.Unavailable(NoReadingCause.RECEIVER_DISABLED, "disabled")))
    }

    @Test fun mealsKeepTheirEatenTimeAndAnUnreadableLogOrAmountIsUnknown() {
        val read = MealLogRead.Available(MealLogState(0, listOf(meal("m1", "45.5", 10_000, occurred = 5_000),
            meal("m2", "0", 20_000)), emptyList()))
        assertEquals(AlertMeals.Known(listOf(AlertMeal("m1", 5_000, 45.5), AlertMeal("m2", 20_000, 0.0))),
            GlucoseAlertInputs.meals(read))
        assertEquals(AlertMeals.Unknown("meal_log.read_failed"), GlucoseAlertInputs.meals(MealLogRead.Failed("meal_log.read_failed")))
        assertEquals(AlertMeals.Unknown(GlucoseAlertInputs.MEAL_CARBS_UNREADABLE), GlucoseAlertInputs.meals(
            MealLogRead.Available(MealLogState(0, listOf(meal("m1", "abc", 10_000)), emptyList()))))
        assertEquals(AlertMeals.Unknown(GlucoseAlertInputs.MEAL_CARBS_UNREADABLE), GlucoseAlertInputs.meals(
            MealLogRead.Available(MealLogState(0, listOf(meal("m:1", "20", 10_000)), emptyList()))))
    }
}
