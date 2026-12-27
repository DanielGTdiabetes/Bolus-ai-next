package org.bolusai.next

import org.bolusai.engine.candidate.Input
import org.bolusai.next.ui.DoseHistoryText
import org.bolusai.insulin.RapidInsulin
import org.bolusai.insulin.AppendOutcome
import org.bolusai.insulin.DoseHistoryLog
import org.bolusai.insulin.DoseLedgerCodes
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.InMemoryDoseLedger
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.InMemoryMealLog
import org.bolusai.meallog.MealAppendOutcome
import org.bolusai.meallog.MealHistoryLog
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealNote
import org.bolusai.meals.DraftField
import org.bolusai.meals.MealContent
import org.bolusai.meals.NutritionBasis
import org.bolusai.next.application.MealActivity
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.ui.HistoryChange
import org.bolusai.next.ui.HistoryEditing
import org.bolusai.next.ui.HistoryKind
import org.bolusai.next.ui.HistoryPeriod
import org.bolusai.next.ui.HistoryText
import org.bolusai.next.ui.HistoryView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * ADR 0045: Historial edits an entry by a correction, chooses a period and turns a meal into a dish. Synthetic doses and
 * meals only; nothing here is a clinical value.
 */
class HistoryEditingTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    /** 2026-10-12T08:30:00Z, 10:30 in Madrid. */
    private val at = 1_791_793_800_000L
    private val zone = ZoneId.of("Europe/Madrid")
    private var now = at - 10 * day
    private val ledger = InMemoryDoseLedger()
    private val doses = DoseHistoryLog(ledger, { now }, "test/synthetic")
    private val mealStore = InMemoryMealLog()
    private val meals = MealHistoryLog(mealStore, { now }, "test/synthetic")

    private fun doseState() = (doses.read() as LedgerRead.Available).state
    private fun mealState() = (mealStore.read() as MealLogRead.Available).state
    private fun loaded(period: HistoryPeriod = HistoryPeriod.LastWeek) =
        HistoryText.view(doses.read(), mealStore.read(), zone, at, HistoryText.PAGE, period) as HistoryView.Loaded

    private fun started() {
        now = at - 10 * day
        doses.startTracking("t1")
        meals.startTracking("t1")
    }

    @Test fun theFormShowsTheEntryAndAnUntouchedFormChangesNothing() {
        started()
        now = at - 2 * hour
        doses.noteDose("d1", "1.25", DoseOrigin.USER_NOTE, null)
        meals.noteMeal("m1", MealNote("40", null, "12.5", null, "Pasta"))
        val dose = doseState().doses.single()
        val meal = mealState().meals.single()

        val doseForm = HistoryEditing.dose(dose, "c1", zone)
        assertEquals("1,25", doseForm.units)
        assertEquals("12/10/2026 08:30", doseForm.whenText)
        assertEquals("", doseForm.note)
        assertEquals(HistoryChange.Unchanged, HistoryEditing.dose(doseForm, dose, zone))

        val mealForm = HistoryEditing.meal(meal, "c2", zone)
        assertEquals(listOf("40", "", "12,5", "", "Pasta"),
            listOf(mealForm.carbs, mealForm.fiber, mealForm.fat, mealForm.protein, mealForm.name))
        assertEquals(HistoryChange.Unchanged, HistoryEditing.meal(mealForm, meal, zone))
    }

    @Test fun aStoredValueShownAsTypedKeepsItsExactTextAndSeconds() {
        started()
        // 1.125 U shows as «1,125», which typed alone reads as thousands: the untouched field keeps the stored text.
        now = at - 2 * hour + 42_000
        doses.noteDose("d1", "1.125", DoseOrigin.USER_NOTE, null)
        val dose = doseState().doses.single()
        val form = HistoryEditing.dose(dose, "c1", zone)
        assertEquals(HistoryChange.Unchanged, HistoryEditing.dose(form, dose, zone))
        assertEquals(HistoryChange.Dose("1.125", dose.atEpochMs, "olvidada"),
            HistoryEditing.dose(form.copy(note = "  olvidada "), dose, zone))
    }

    /** ADR 0129: changing only the insulin is a correction; leaving it as shown is not. */
    @Test fun theInsulinOfADoseIsCorrectedAndOnlyNovoRapidIsNamed() {
        started()
        now = at - 2 * hour
        doses.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        val dose = doseState().doses.single()
        val form = HistoryEditing.dose(dose, "c1", zone)
        assertEquals(RapidInsulin.FIASP, form.insulin)
        assertEquals(HistoryChange.Unchanged, HistoryEditing.dose(form, dose, zone))
        assertEquals(HistoryChange.Dose("2", dose.atEpochMs, null, RapidInsulin.NOVORAPID),
            HistoryEditing.dose(form.copy(insulin = RapidInsulin.NOVORAPID), dose, zone))
        assertFalse("Fiasp" in DoseHistoryText.dose(dose, zone))
        assertTrue("2 U · NovoRapid · " in DoseHistoryText.dose(dose.copy(insulin = RapidInsulin.NOVORAPID), zone))
        assertEquals("¿Anotar 2 U de Fiasp como puestas ahora?", DoseHistoryText.noteQuestion("2"))
    }

    @Test fun invalidFormsAreRejectedWithStableCodesAndNothingIsInvented() {
        started()
        now = at - 2 * hour
        doses.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        meals.noteMeal("m1", MealNote("40"))
        val dose = doseState().doses.single()
        val meal = mealState().meals.single()
        val doseForm = HistoryEditing.dose(dose, "c1", zone)
        for (units in listOf("", "0", "abc", "1,250")) {
            assertEquals(HistoryChange.Invalid(HistoryEditing.UNITS_INVALID), HistoryEditing.dose(doseForm.copy(units = units), dose, zone))
        }
        for (time in listOf("", "31/02/2026 10:00", "12/10/2026", "12/10/2026 25:00")) {
            assertEquals(HistoryChange.Invalid(HistoryEditing.TIME_INVALID), HistoryEditing.dose(doseForm.copy(whenText = time), dose, zone))
        }
        // 2026-10-25 02:30 happens twice in Madrid and 2026-03-29 02:30 never: neither is guessed.
        for (time in listOf("25/10/2026 02:30", "29/03/2026 02:30")) {
            assertEquals(HistoryChange.Invalid(HistoryEditing.TIME_AMBIGUOUS), HistoryEditing.dose(doseForm.copy(whenText = time), dose, zone))
        }
        assertEquals(HistoryChange.Invalid(HistoryEditing.NOTE_INVALID),
            HistoryEditing.dose(doseForm.copy(note = "x".repeat(501)), dose, zone))

        val mealForm = HistoryEditing.meal(meal, "c2", zone)
        assertEquals(HistoryChange.Invalid(HistoryEditing.CARBS_INVALID), HistoryEditing.meal(mealForm.copy(carbs = ""), meal, zone))
        assertEquals(HistoryChange.Invalid(HistoryEditing.QUANTITY_INVALID), HistoryEditing.meal(mealForm.copy(fat = "x"), meal, zone))
        // A blank nutrient stays unknown and zero carbohydrates are a value.
        assertEquals(HistoryChange.Meal(MealNote("0", null, null, "8", null), meal.atEpochMs, null),
            HistoryEditing.meal(mealForm.copy(carbs = "0", protein = "8"), meal, zone))
    }

    @Test fun aCorrectionMovesTheDoseInIobAndTheMealInCobAndKeepsTheOriginalForAudit() {
        started()
        now = at - hour
        doses.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        meals.noteMeal("m1", MealNote("40"), "d1")
        val dose = doseState().doses.single()
        val meal = mealState().meals.single()
        now = at
        val doseChange = HistoryEditing.dose(HistoryEditing.dose(dose, "c1", zone).copy(units = "2,5",
            whenText = "12/10/2026 07:00", note = "antes de salir"), dose, zone) as HistoryChange.Dose
        assertEquals(AppendOutcome.Appended, doses.correctDose("c1", dose, doseChange.unitsText, doseChange.takenAtEpochMs, doseChange.note))
        val mealChange = HistoryEditing.meal(HistoryEditing.meal(meal, "c2", zone).copy(carbs = "45",
            whenText = "12/10/2026 07:00"), meal, zone) as HistoryChange.Meal
        assertEquals(MealAppendOutcome.Appended, meals.correctMeal("c2", meal, mealChange.meal, mealChange.takenAtEpochMs, null))

        val seven = at - 210 * 60_000L
        // The history the test calculation hands to the engine; the engine itself is not called here.
        val history = TestCalculation.doseHistory(at, doses.read(), 75).let { check(it is Input.Provided); it.value }
        assertEquals(listOf("c1" to seven), history.doses.map { it.id to it.administeredAtEpochMs })
        assertEquals("2.5", history.doses.single().units.text)
        val carbs = MealActivity.carbHistory(at, mealStore.read()).let { check(it is Input.Provided); it.value }
        assertEquals(listOf("c2" to seven), carbs.entries.map { it.id to it.eatenAtEpochMs })
        assertEquals(listOf("d1"), doseState().replaced.map { it.eventId })
        assertEquals("d1", mealState().meals.single().doseEventId)

        val view = loaded()
        val lines = view.days.single().entries.map { it.line }
        assertEquals(listOf("07:00 · 2,5 U · anotada a mano · ${HistoryText.CORRECTED} · «antes de salir»",
            "07:00 · Comida · 45 g HC · ${HistoryText.CORRECTED}"), lines)
        assertEquals("Hoy · 1 dosis · 2,5 U · 45 g HC", view.days.single().header)
        assertEquals("Últimos 7 días: 2,5 U en 1 dosis", view.period)
        assertTrue(view.days.single().entries.all { it.editable })
        assertEquals(listOf(HistoryKind.DOSE, HistoryKind.MEAL), view.days.single().entries.map { it.kind })
    }

    @Test fun theLastBolusIsTheCorrectedDoseAtItsStatedInstant() {
        started()
        now = at - hour
        doses.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        now = at
        doses.correctDose("c1", doseState().doses.single(), "2", at - 3 * hour, null)
        assertEquals(Input.Provided(org.bolusai.engine.candidate.LastBolus.MinutesAgo(180)),
            TestCalculation.lastBolus(at, doses.read()))
        assertEquals("12/10/2026 07:30", HistoryEditing.whenText(at - 3 * hour, zone))
    }

    @Test fun aRejectedCorrectionSaysWhyInPlainWords() {
        assertEquals("La hora no puede ser posterior a ahora (${DoseLedgerCodes.OCCURRED_AFTER_NOTE}).",
            HistoryText.rejected(DoseLedgerCodes.OCCURRED_AFTER_NOTE))
        assertEquals("La hora es anterior al inicio del registro (${DoseLedgerCodes.OCCURRED_BEFORE_TRACKING}).",
            HistoryText.rejected(DoseLedgerCodes.OCCURRED_BEFORE_TRACKING))
        assertEquals("No se ha guardado (dose_ledger.write_failed).", HistoryText.rejected("dose_ledger.write_failed"))
    }

    @Test fun aChosenPeriodListsAndAddsUpOnlyItsDaysAndNeverClaimsMoreThanTheLogsCover() {
        now = at - 3 * day
        doses.startTracking("t1")
        meals.startTracking("t1")
        now = at - 2 * day
        doses.noteDose("d1", "1", DoseOrigin.USER_NOTE, null)
        meals.noteMeal("m1", MealNote("30", "2", "5", "4"))
        now = at - day
        doses.noteDose("d2", "2", DoseOrigin.USER_NOTE, null)
        now = at - hour
        doses.noteDose("d3", "4", DoseOrigin.USER_NOTE, null)
        doses.voidDose("v1", "d3")

        val (tenth, code) = HistoryEditing.dates("10/10/2026", "10/10/2026")
        assertNull(code)
        val oneDay = loaded(checkNotNull(tenth))
        assertEquals("El 10/10/2026: 1 U en 1 dosis", oneDay.period)
        assertEquals("El 10/10/2026: 30 g HC en 1 comida · fibra 2 g · grasa 5 g · proteína 4 g", oneDay.meals)
        assertEquals(listOf("10/10/2026 · 1 dosis · 1 U · 30 g HC"), oneDay.days.map { it.header })
        assertEquals(2, oneDay.total)

        // A period that starts before the logs says from when it counts.
        val wide = loaded(HistoryPeriod.Dates(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 12)))
        assertEquals("Del 01/10/2026 al 12/10/2026, desde el inicio del registro (09/10 10:30): 3 U en 2 dosis", wide.period)
        assertEquals(4, wide.total)
        assertTrue(wide.days.first().entries.first().voided)
        assertFalse(wide.days.first().entries.first().editable)

        // A period before the logs started has no total at all, not zero.
        val before = loaded(HistoryPeriod.Dates(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 5)))
        assertEquals("Del 01/10/2026 al 05/10/2026: el registro de dosis empezó después (09/10 10:30)", before.period)
        assertEquals("Del 01/10/2026 al 05/10/2026: el registro de comidas empezó después (09/10 10:30)", before.meals)
        assertEquals(0, before.total)

        assertEquals(null to HistoryEditing.DATES_REVERSED, HistoryEditing.dates("12/10/2026", "10/10/2026"))
        assertEquals(null to HistoryEditing.DATES_INVALID, HistoryEditing.dates("12/10", "10/10/2026"))
    }

    /**
     * ADR 0081: «Últimos 7 días» lists only the ten newest entries, whatever the page asked, and never pages; the week
     * total and the day totals still count everything. A search by dates lists its own entries page by page.
     */
    @Test fun theLastWeekListsTheTenNewestAndOnlyASearchByDatesPages() {
        started()
        repeat(14) { index ->
            // From 17 to 4 hours ago: seven doses yesterday, seven today.
            now = at - (17 - index) * hour
            doses.noteDose("d$index", "1", DoseOrigin.USER_NOTE, null)
        }
        val week = HistoryText.view(doses.read(), mealStore.read(), zone, at, 1_000) as HistoryView.Loaded
        assertEquals(10, week.shown)
        assertEquals(14, week.total)
        assertFalse(week.pages)
        assertEquals((13 downTo 4).map { "d$it" }, week.days.flatMap { it.entries }.map { it.eventId })
        assertEquals("Últimos 7 días: 14 U en 14 dosis", week.period)
        // A day total counts the doses beyond the list: yesterday lists three of its seven.
        assertEquals(listOf("Hoy · 7 dosis · 7 U", "Ayer · 7 dosis · 7 U"), week.days.map { it.header })
        assertEquals(listOf(7, 3), week.days.map { it.entries.size })
        assertEquals(10, HistoryText.PAGE)
        assertEquals("Para ver otras, elige fechas.", HistoryText.FIND_OTHERS)

        val (dates, code) = HistoryEditing.dates("01/10/2026", "12/10/2026")
        assertNull(code)
        val first = HistoryText.view(doses.read(), mealStore.read(), zone, at, HistoryText.PAGE, checkNotNull(dates))
            as HistoryView.Loaded
        assertTrue(first.pages)
        assertEquals(10, first.shown)
        assertEquals(14, first.total)
        val second = HistoryText.view(doses.read(), mealStore.read(), zone, at, 2 * HistoryText.PAGE, dates)
            as HistoryView.Loaded
        assertEquals(14, second.shown)
        assertEquals(14, second.days.sumOf { it.entries.size })
    }

    @Test fun aMealBecomesADishFormWithItsAmountsAsTotalGramsAndBlanksMissing() {
        val edit = HistoryEditing.meal(org.bolusai.meallog.MealEvent.Meal("m1", 1, "w", "45.5", null, "10", null,
            "Lentejas", null, note = "media ración"), "c1", zone)
        assertEquals(MealContent(DraftField.Entered("Lentejas"), DraftField.Entered("45,5"), DraftField.Entered("10"),
            DraftField.Missing, DraftField.Missing, DraftField.Entered("media ración"), NutritionBasis.TOTAL_GRAMS),
            HistoryEditing.dish(edit))
    }
}
