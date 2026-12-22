package org.bolusai.next

import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.meallog.MealEvent
import org.bolusai.meals.*
import org.bolusai.next.application.*
import org.junit.Assert.*
import org.junit.Test

class MealEvolutionTest {
    private val t = 1766408400000L
    private val end = t + 240 * MINUTE_MS
    private val meal = MealEvent.Meal("one", t, "synthetic", "50", "2", "8", "17", "Pizza", null)
    private fun series(skip: Int? = null, offset: Int = 0) = GlucoseChartPresentation.Series(t, end,
        (0..240 step 5).filterNot { it == skip }.map { GlucoseChartPoint(t + it * MINUTE_MS, 80 + it / 5 + offset) },
        emptyList(), 0)

    private val ledger = org.bolusai.insulin.LedgerRead.Available(
        org.bolusai.insulin.LedgerState(t - 1, emptyList(), emptyList()))

    @Test fun replayCutsAtTheFirstGapMealOrExtraDose() {
        val other = meal.copy(eventId = "later", atEpochMs = t + 60 * MINUTE_MS)
        fun window(m: MealEvent.Meal) = MealWindow(m, 360, end, series(120))
        val history = DishHistory(listOf(meal, other), ledger, null)
        val report = history.replay(listOf(meal), meal, ::window)
        assertEquals(55, report.curve.last().minute)
        assertEquals(1, report.stops["Otra comida"])
        assertTrue(report.prior.isEmpty())
        val gap = DishHistory(listOf(meal), ledger, null).replay(listOf(meal), meal, ::window)
        assertEquals(115, gap.curve.last().minute)
        val extra = org.bolusai.insulin.DoseEvent.Dose("extra", t + 11 * MINUTE_MS, "synthetic", "1",
            org.bolusai.insulin.DoseOrigin.USER_NOTE, null)
        val withDose = ledger.copy(state = ledger.state.copy(doses = listOf(extra)))
        val short = DishHistory(listOf(meal), withDose, null).replay(listOf(meal), meal, ::window)
        assertEquals(10, short.curve.last().minute)
        assertEquals(1, short.stops["Otra dosis"])
        assertEquals(0, DishHistory(listOf(meal), null, null).replay(listOf(meal), meal, ::window).used)
    }

    @Test fun replayDoesNotUseTheSelectedMealOrFutureToPredictIt() {
        val rows = List(4) { meal.copy(eventId = "d$it", atEpochMs = t + it * 86400000L) }
        val replay = DishHistory(rows, ledger, null).replay(rows.reversed(), rows[2]) { m ->
            val start = m.takenAtEpochMs
            val offset = if (m == rows[2]) 100 else 0
            val points = listOf(GlucoseChartPoint(start, 90), GlucoseChartPoint(start + 300000, 100 + offset))
            MealWindow(m, 360, start + 300000, series().copy(points = points))
        }
        assertEquals(10.0, replay.prior.single().median)
        assertEquals(2, replay.prior.single().cases)
        assertEquals(4, replay.curve.single().cases)
        assertEquals(2, replay.curve.single().tested)
    }

    @Test fun noFutureAndNoInventedValues() {
        val early = MealWindow(meal, 240, t, series())
        assertFalse(early.complete)
        assertEquals(1, early.points.size)
        assertNull(early.at(120))
        val gap = MealWindow(meal, 240, end, series(120))
        assertFalse(gap.complete)
        assertEquals(t + 115 * MINUTE_MS, gap.at(120)?.measuredAtEpochMs)
        assertTrue(mealBands(listOf(early, gap)).isEmpty())
        val none = MealWindow(meal, 240, end, series().copy(points = emptyList()))
        assertNull(none.rise)
        assertNull(none.maximum)
    }

    @Test fun alignedBandUsesOnlyCompleteWindows() {
        val a = MealWindow(meal, 240, end, series())
        val b = a.copy(chart = series(offset = 7))
        val bands = mealBands(listOf(a, b, a.copy(chart = series(35, 40))))
        assertEquals(MealBand(0, 80, 83.5, 87, 2), bands.first())
        assertEquals(48, a.rise)
        assertEquals(240, bands.last().minute)
    }

    @Test fun namesMacrosAndManualGroupsAreDifferent() {
        val other = meal.copy(eventId = "two", name = " pizza ")
        val third = meal.copy(eventId = "three", name = null)
        val rows = listOf(meal, other, third)
        val index = MealIndex(rows, emptyList(), emptyList(), emptyMap())
        assertEquals(rows.take(2), index.matches(meal))
        assertEquals(listOf(third), index.matches(third))
        assertEquals(rows.drop(1), index.sameNutrients(meal))
        assertTrue(index.sameNutrients(meal.copy(fatText = null)).isEmpty())
        val manual = MealIndex(rows, emptyList(), emptyList(), mapOf("one" to "Cena A", "three" to "cena a"))
        assertEquals(listOf(meal, third), manual.matches(third))
        val record = MealRecord("dish", 1, MealKind.DISH, MealContent(name = DraftField.Entered("Pizza")))
        assertEquals(rows.take(2), index.previous(record))
    }

    @Test fun importedFoodsRequireExactRevisionAndPortion() {
        val food = MealFood(DraftField.Entered("Arroz"), DraftField.Entered("150 g"))
        val record = MealRecord("mfp:old", 1, MealKind.DRAFT,
            MealContent(name = DraftField.Entered("MyFitnessPal · Cena · ayer"), foods = listOf(food)))
        val old = meal.copy(name = "MyFitnessPal · Cena · ayer", doseEventId = "d")
        val dose = org.bolusai.insulin.DoseEvent.Dose("d", t, "synthetic", "1",
            org.bolusai.insulin.DoseOrigin.USER_NOTE, null, meal = org.bolusai.insulin.MealLink(record.id, 1, "test"))
        fun source(rev: Long) = MealIndex(listOf(old), listOf(dose), listOf(record.copy(revision = rev)), emptyMap())
        val next = record.copy(id = "mfp:new", content = record.content.copy(name = DraftField.Entered("MyFitnessPal · Cena · hoy")))
        assertEquals(listOf(old), source(1).previous(next))
        assertTrue(source(2).previous(next).isEmpty())
        assertTrue(source(1).previous(next.copy(content = next.content.copy(
            foods = listOf(food.copy(quantity = DraftField.Entered("200 g")))))).isEmpty())
    }
}
