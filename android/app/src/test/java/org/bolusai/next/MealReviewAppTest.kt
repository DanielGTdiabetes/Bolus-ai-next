package org.bolusai.next

import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.engine.mealreview.MealReviewLimits
import org.bolusai.engine.mealreview.MealReviewOutcome
import org.bolusai.exercise.ExerciseEvent
import org.bolusai.exercise.ExerciseIntensity
import org.bolusai.exercise.ExerciseLogRead
import org.bolusai.exercise.ExerciseLogState
import org.bolusai.insulin.CalculationRecord
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.DualPlan
import org.bolusai.insulin.DualPlanEvent
import org.bolusai.insulin.DualPlanOutcome
import org.bolusai.insulin.DualPlanRead
import org.bolusai.insulin.DualPlanState
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.LedgerState
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealLogState
import org.bolusai.next.application.MealReviewInputs
import org.bolusai.next.exercise.ExerciseDuringMeal
import org.bolusai.next.mealreview.ReviewLimitsRead
import org.bolusai.next.mealreview.ReviewLimitsStore
import org.bolusai.next.mealreview.VolatileReviewLimits
import org.bolusai.next.ui.MealReviewText
import org.bolusai.next.ui.ReviewLimitsFields
import org.bolusai.next.ui.ReviewLimitsModel
import org.bolusai.next.ui.ReviewLimitsText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** ADR 0128: «Cómo fue» from the logs to its text. Synthetic meals, doses and readings only. */
class MealReviewAppTest {
    private val zone = ZoneId.of("Europe/Madrid")
    /** 2026-10-12T12:00:00Z, 14:00 in Madrid. */
    private val eaten = 1_791_806_400_000L
    private fun at(minutes: Int) = eaten + minutes * 60_000L
    private val request = "codec=bolus-ai-next/candidate-request/v7\nlocal_minute=840\nprofile.glucose_unit=mg/dL\n" +
        "profile.target.0-720=120\nprofile.target.720-1440=100\n"

    private fun dose(id: String, minutes: Int, units: String = "4", replaces: String? = null, text: String? = request) =
        DoseEvent.Dose(id, at(minutes), "w", units, if (text == null) DoseOrigin.USER_NOTE else DoseOrigin.TEST_CALCULATION,
            text?.let { CalculationRecord("0".repeat(64), it, "x") }, replacesEventId = replaces)

    private fun meal(id: String, minutes: Int, dose: String?, carbs: String = "50", rescue: Boolean = false) =
        MealEvent.Meal(id, at(minutes), "w", carbs, null, null, null, null, dose, rescue = rescue)

    private val lunch = meal("m1", 0, "d1")
    private fun ledger(vararg doses: DoseEvent.Dose, replaced: List<DoseEvent.Dose> = emptyList()) =
        LedgerRead.Available(LedgerState(0, doses.toList(), emptyList(), replaced))
    private fun log(vararg meals: MealEvent.Meal) = MealLogRead.Available(MealLogState(0, meals.toList(), emptyList()))
    private fun plan(first: String, second: String?) = DualPlanRead.Available(DualPlanState(listOf(DualPlan(
        DualPlanEvent.Opened("p1", eaten, "w", first, "4", "2", 90, "6"),
        second?.let { DualPlanEvent.Closed("c1", at(90), "w", "p1", DualPlanOutcome.GIVEN, it) }))))
    private val noPlans = DualPlanRead.Available(DualPlanState(emptyList()))
    private val noExercise = ExerciseLogRead.Available(ExerciseLogState(emptyList()))

    private fun chart(value: (Int) -> Int = { 110 }) = GlucoseChartPresentation.Series(at(-7), at(300),
        (0..300 step 5).map { GlucoseChartPoint(at(it), value(it)) }, emptyList(), 0)
    private val late = chart { if (it < 200) 110 else 150 }

    private fun run(doses: LedgerRead = ledger(dose("d1", 0)), meals: MealLogRead = log(lunch),
                    plans: DualPlanRead? = noPlans, readings: GlucoseChartPresentation = chart(),
                    exercise: ExerciseLogRead? = noExercise, now: Long = at(300),
                    limits: ReviewLimitsRead = ReviewLimitsRead.Read(MealReviewLimits.APPROVED)) =
        MealReviewInputs.run(lunch, now, doses, meals,
            ExerciseDuringMeal.of(exercise, lunch.takenAtEpochMs, MealReviewInputs.closesAt(lunch, meals)), plans, limits, readings) { id ->
            (doses as LedgerRead.Available).state.doses.first { it.eventId == id }.calculation?.requestText }

    private fun view(run: MealReviewInputs.Run) = MealReviewText.view(run, zone, null)
    /** Each row as it reads, and what was left unchecked. */
    private fun texts(run: MealReviewInputs.Run) = view(run).let { view ->
        view.rows.associate { it.key to listOfNotNull(it.title, it.detail).joinToString(" | ") } +
            listOfNotNull(view.unchecked?.let { "unchecked" to it })
    }

    @Test fun aCleanMealSaysSoWithItsFacts() {
        assertEquals(mapOf("clean" to "Nada que señalar"), texts(run()))
        assertEquals(listOf("110 inicio", "150 máxima", "110 mínima", "150 a las 4 h"),
            view(run(readings = late)).stats.map { "${it.value} ${it.name}" })
        val noStart = GlucoseChartPresentation.Series(at(-7), at(300), late.points.filter { it.measuredAtEpochMs > at(20) },
            emptyList(), 0)
        assertEquals("—", view(run(readings = noStart)).stats.first().value)
        assertEquals("Todavía en marcha | Se verá a las 18:00", texts(run(now = at(239)))["pending"])
    }

    @Test fun aCorrectionIsToldWithItsUnitsAndHour() {
        val lines = texts(run(ledger(dose("d1", 0), dose("d2", 150, "1.5", text = null)), readings = late))
        assertEquals("Hizo falta corregir | 1,5 U a las 16:30", lines["corrected"])
        assertEquals("Sin comprobar: máxima, final y subida tardía (lo cambia lo que tomaste o pusiste después)",
            lines["unchecked"])
        assertFalse("clean" in lines)
        assertFalse("dual_hint" in lines)
    }

    @Test fun theSecondPartOfADualIsNotACorrectionAlsoOnceCorrected() {
        val first = dose("d1", 0)
        assertEquals(setOf("clean"), texts(run(ledger(first, dose("d2", 90)), plans = plan("d1", "d2"))).keys)
        assertEquals(setOf("clean"), texts(run(ledger(first, dose("d3", 95, replaces = "d2"),
            replaced = listOf(dose("d2", 90))), plans = plan("d1", "d2"))).keys)
        // Without the plans it could not be told apart.
        val unknown = run(ledger(first, dose("d2", 90)), plans = DualPlanRead.Failed("x"))
        assertEquals(MealReviewInputs.Run.Unavailable(MealReviewInputs.DUAL_UNREADABLE), unknown)
    }

    @Test fun aLateClimbHintsAtADualOnlyWhenTheBolusWasSimple() {
        val simple = texts(run(readings = late))
        assertEquals("Subió tarde | De 110 a 150 a las 17:20", simple["late"])
        assertEquals("Acabó alta | 50 por encima del objetivo a las 4 h", simple["end"])
        assertEquals("${MealReviewText.DUAL_HINT} | ${MealReviewText.DUAL_HINT_DETAIL}", simple["dual_hint"])
        assertFalse(simple.getValue("dual_hint").any(Char::isDigit))
        val dual = texts(run(ledger(dose("d1", 0), dose("d2", 90)), plans = plan("d1", "d2"), readings = late))
        assertTrue("late" in dual)
        assertFalse("dual_hint" in dual)
        // Also when the first part was corrected afterwards.
        assertFalse("dual_hint" in texts(run(ledger(dose("d9", 0, replaces = "d1"), replaced = listOf(dose("d1", 0))),
            plans = plan("d1", null), readings = late)))
    }

    @Test fun passingTheLimitSaysTheHighestAndItsHour() {
        val lines = texts(run(readings = chart { if (it == 60) 190 else 110 }))
        assertEquals("Pasó de 180 | Hasta 190 a las 15:00", lines["peak_high"])
        assertEquals("Subió pronto | Hasta 190 a las 15:00", lines["early"])
        assertEquals("Sin comprobar: máxima (ya empezaste por encima del límite)",
            texts(run(readings = chart { if (it <= 5) 200 else 110 }))["unchecked"])
    }

    @Test fun aRescueAndAnotherMealAreToldApart() {
        val rescued = texts(run(meals = log(lunch, meal("m2", 200, null, "15", rescue = true))))
        assertEquals("Hizo falta tomar hidratos | 15 g a las 17:20", rescued["rescued"])
        assertFalse("not_judged" in rescued)
        val eatenAgain = texts(run(ledger(dose("d1", 0), dose("d2", 120)), log(lunch, meal("m2", 120, "d2"))))
        assertFalse("not_judged" in eatenAgain)
        assertEquals("Sin comprobar: máxima, final y subida tardía (volviste a comer a las 16:00)", eatenAgain["unchecked"])
        // Exercise after the next meal is no longer of this one.
        val walk = ExerciseLogRead.Available(ExerciseLogState(listOf(ExerciseEvent.Session("e1", at(150), "w", at(150), 30,
            ExerciseIntensity.entries.first()))))
        assertFalse("not_judged" in texts(run(meals = log(lunch, meal("m2", 120, "d2")), exercise = walk)))
        assertFalse("corrected" in eatenAgain)
        assertEquals(setOf("clean"), texts(run(meals = log(lunch, meal("m2", 120, null, "0")))).keys)
    }

    @Test fun exerciseCountsWhenItTouchesTheMealAndUnknownIsNotNone() {
        fun session(start: Int, minutes: Int?) = ExerciseLogRead.Available(ExerciseLogState(listOf(ExerciseEvent.Session("e1",
            at(start), "w", at(start), minutes, ExerciseIntensity.entries.first()))))
        assertTrue("not_judged" in texts(run(exercise = session(60, 30))))
        assertTrue("not_judged" in texts(run(exercise = session(-60, null))))
        assertTrue("clean" in texts(run(exercise = session(-60, 30))))
        assertEquals("El bolo no se puede juzgar | No se puede leer el ejercicio",
            texts(run(exercise = ExerciseLogRead.Failed("x")))["not_judged"])
        assertTrue("not_judged" in texts(run(exercise = null)))
    }

    @Test fun whatCannotBeReadSaysItsCause() {
        assertEquals("No se puede ver | No se pueden leer las lecturas de Dexcom (${NoReadingCause.LOG_UNREADABLE.code})",
            texts(run(readings = GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, null)))["unavailable"])
        assertTrue(texts(run(limits = ReviewLimitsRead.Unreadable("meal_review.limits_unreadable")))
            .getValue("unavailable").contains("Ajustes → Análisis"))
        val manual = texts(run(ledger(dose("d1", 0, text = null))))
        assertTrue(manual.getValue("unchecked").contains("no guarda su objetivo"))
        assertFalse("clean" in manual)
    }

    @Test fun onlyAMealWithItsDoseInForceIsReviewed() {
        assertNotNull(MealReviewInputs.bolus(lunch, ledger(dose("d1", 0))))
        assertEquals("d9", MealReviewInputs.bolus(lunch, ledger(dose("d9", 0, replaces = "d1"),
            replaced = listOf(dose("d1", 0))))?.eventId)
        assertNull(MealReviewInputs.bolus(lunch, ledger()))
        assertNull(MealReviewInputs.bolus(meal("m1", 0, null), ledger(dose("d1", 0))))
        assertNull(MealReviewInputs.bolus(meal("m1", 0, "d1", "0"), ledger(dose("d1", 0))))
    }

    @Test fun theTargetIsTheOneOfTheCalculationOrUnknown() {
        assertEquals(100.0, MealReviewInputs.target(request))
        assertEquals(120.0, MealReviewInputs.target(request.replace("local_minute=840", "local_minute=719")))
        assertNull(MealReviewInputs.target(request.replace("mg/dL", "mmol/L")))
        assertNull(MealReviewInputs.target(request.replace("local_minute=840", "local_minute=~profile.time_zone.missing")))
        assertNull(MealReviewInputs.target(request.replace("720-1440=100", "720-1440=~profile.target.not_configured")))
        assertNull(MealReviewInputs.target(request + "profile.target.800-900=110\n"))
        assertNull(MealReviewInputs.target(""))
    }

    @Test fun theFormProposesTheLimitsInUseAndSavesOnlyWholeNumbers() {
        val model = ReviewLimitsModel(VolatileReviewLimits())
        assertEquals(ReviewLimitsFields("70", "40", "30", "30", "180"), ReviewLimitsText.fields(model.store.read()))
        for (bad in listOf("", "0", "-5", "30,5", "x")) {
            model.fields = ReviewLimitsFields("70", bad, "30", "30", "180")
            assertFalse(model.save())
            assertEquals(ReviewLimitsText.INVALID, model.rejection)
        }
        model.fields = ReviewLimitsFields("75", " 50 ", "35", "25", "170")
        assertTrue(model.save())
        assertNull(model.rejection)
        assertEquals(ReviewLimitsRead.Read(MealReviewLimits(75, 50, 35, 25, 170)), model.store.read())
        assertEquals(ReviewLimitsFields("", "", "", "", ""), ReviewLimitsText.fields(ReviewLimitsRead.Unreadable("x")))
    }

    @Test fun limitsThatCannotBeStoredSaySo() {
        val model = ReviewLimitsModel(object : ReviewLimitsStore {
            override fun read(): ReviewLimitsRead = ReviewLimitsRead.Read(MealReviewLimits.APPROVED)
            override fun save(limits: MealReviewLimits) = false
        })
        model.fields = ReviewLimitsFields("70", "40", "30", "30", "180")
        assertFalse(model.save())
        assertEquals(ReviewLimitsText.NOT_STORED, model.rejection)
        assertFalse(model.saved)
    }

    @Test fun theLimitsInUseDecideWhatIsNamed() {
        val loose = ReviewLimitsRead.Read(MealReviewLimits(70, 60, 60, 60, 180))
        assertTrue((run(readings = late, limits = loose) as MealReviewInputs.Run.Done).outcome
            .let { (it as MealReviewOutcome.Reviewed).clean })
    }
}
