package org.bolusai.next

import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.forecast.CandidateActivityLane
import org.bolusai.engine.forecast.Hypothetical
import org.bolusai.engine.forecast.HypotheticalActivity
import org.bolusai.insulin.DoseHistoryLog
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.InMemoryDoseLedger
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.InMemoryMealLog
import org.bolusai.meallog.MealHistoryLog
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealNote
import org.bolusai.next.application.BolusDelivery
import org.bolusai.next.application.CarbsChoice
import org.bolusai.next.application.MealActivity
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.TestCalculationForm
import org.bolusai.next.ui.ActivityLaneBlock
import org.bolusai.next.ui.ActivityLaneData
import org.bolusai.next.ui.WhatIfInput
import org.bolusai.next.ui.WhatIfText
import org.bolusai.profile.CanonicalDecimal
import org.bolusai.profile.ConfirmationContract
import org.bolusai.profile.ConfirmationEvent
import org.bolusai.profile.ConfirmationEventKind
import org.bolusai.profile.GlucoseUnit
import org.bolusai.profile.InsulinCurveCode
import org.bolusai.profile.OperationId
import org.bolusai.profile.ParameterSchedule
import org.bolusai.profile.ProfileCodec
import org.bolusai.profile.ProfileContent
import org.bolusai.profile.ProfileGateState
import org.bolusai.profile.ProfileLimit
import org.bolusai.profile.ProfileOrigin
import org.bolusai.profile.ProfileParameter
import org.bolusai.profile.ProfileRecord
import org.bolusai.profile.ProfileRecordRead
import org.bolusai.profile.ProfileTimeZone
import org.bolusai.profile.ProfileValue
import org.bolusai.profile.ProfileVersion
import org.bolusai.profile.Setting
import org.bolusai.profile.TimeZoneRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * ADR 0060: «Con este bolo» of Bolo and «¿Y si…?» of Predicción. Synthetic profile, doses and meals only: linear curve
 * with DIA 4 h, so 2 U two hours ago leave exactly 1 U, and 60 g two hours ago leave exactly 30 g.
 */
class WhatIfBlockTest {
    private val hour = 3_600_000L
    /** 2026-10-12T08:30:00Z, 10:30 in Madrid. */
    private val at = 1_791_793_800_000L
    private val zone = ZoneId.of("Europe/Madrid")
    private var now = at - 5 * hour
    private val ledger = InMemoryDoseLedger()
    private val log = DoseHistoryLog(ledger, { now }, "test/synthetic")
    private val mealStore = InMemoryMealLog()
    private val mealLog = MealHistoryLog(mealStore, { now }, "test/synthetic")

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    private fun profile(): ProfileGateState {
        val content = ProfileContent(2, Setting.Declared(GlucoseUnit.MG_DL), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
                ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("40")),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))),
            mapOf(ProfileLimit.ROUND_STEP to entered("0.1"), ProfileLimit.MAX_BOLUS to entered("15"),
                ProfileLimit.MAX_CORRECTION to entered("5")))
            .withLimit(ProfileLimit.MAX_IOB, entered("0")).withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, entered("0"))
            .withLimit(ProfileLimit.INSULIN_DIA, entered("4")).withInsulinCurve(Setting.Declared(InsulinCurveCode.LINEAR))
        val version = ProfileVersion(1, content, ProfileCodec.sha256(content), ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = listOf(ConfirmationEvent(1, OperationId("00000000-0000-4000-8000-000000000001"),
            ConfirmationEventKind.CONFIRM, ConfirmationContract.CURRENT, 1, version.contentSha256, null, 0, 2L,
            "test/synthetic"))
        return ProfileGateState.of((ProfileRecord.validate(listOf(version), events) as ProfileRecordRead.Loaded).record,
            TimeZoneRules { true })
    }

    /** Both logs started five hours ago; 2 U and 60 g two hours ago. */
    private fun logged() {
        log.startTracking("t1")
        mealLog.startTracking("t1")
        now = at - 2 * hour
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        mealLog.noteMeal("m1", MealNote("60"))
    }

    private fun engine(added: HypotheticalActivity, doses: LedgerRead? = log.read(), meals: MealLogRead? = mealStore.read()) =
        CandidateActivityLane.calculate(TestCalculation.iobRequest(at, profile(), doses), MealActivity.cobRequest(at, meals), added)

    private fun whatIf(carbs: String, insulin: String, doses: LedgerRead? = log.read(),
                       meals: MealLogRead? = mealStore.read()): ActivityLaneData {
        val ready = WhatIfText.parse(carbs, insulin) as WhatIfInput.Ready
        return WhatIfText.whatIf(engine(ready.activity, doses, meals), doses, meals, zone)
    }

    private fun withBolus(form: TestCalculationForm, delivery: BolusDelivery, doses: LedgerRead? = log.read(),
                          meals: MealLogRead? = mealStore.read()): ActivityLaneData {
        val request = TestCalculation.request(at, profile(), null, null, form, doses)
        return WhatIfText.withBolus(engine(WhatIfText.fromBolus(request, delivery), doses, meals), delivery, doses, meals, zone)
    }

    private fun amount(text: String) = Hypothetical.Amount(Quantity(text))

    @Test fun aBlankFieldAddsNothingAndAnAmountIsReadWithCommaOrPoint() {
        assertEquals(WhatIfInput.Ready(HypotheticalActivity(Hypothetical.None, amount("45"))), WhatIfText.parse("45", ""))
        assertEquals(WhatIfInput.Ready(HypotheticalActivity(amount("1.5"), Hypothetical.None)), WhatIfText.parse(" ", "1,5"))
        assertEquals(WhatIfInput.Ready(HypotheticalActivity(amount("2"), amount("30.5"))), WhatIfText.parse("30.50", "2"))
        // A typed zero is a stated none: with nothing above zero there is nothing to draw.
        assertEquals(WhatIfInput.Ready(HypotheticalActivity(amount("0"), amount("20"))), WhatIfText.parse("20", "0"))
        assertEquals(WhatIfInput.Empty, WhatIfText.parse("", ""))
        assertEquals(WhatIfInput.Empty, WhatIfText.parse("0", "0,0"))
    }

    @Test fun aValueThatIsNotANumberOrIsNegativeBlocksWithItsCause() {
        assertEquals(WhatIfInput.Rejected(listOf("Los hidratos no son un número válido")), WhatIfText.parse("mucho", "2"))
        assertEquals(WhatIfInput.Rejected(listOf("La insulina no es un número válido")), WhatIfText.parse("30", "1.2.3"))
        assertEquals(WhatIfInput.Rejected(listOf("Los hidratos no pueden ser negativos", "La insulina no puede ser negativa")),
            WhatIfText.parse("-30", " -1"))
        // Three decimals after a whole part could be thousands in Spanish notation: not guessed.
        assertTrue(WhatIfText.parse("1.250", "") is WhatIfInput.Rejected)
        assertTrue(WhatIfText.parse("", "1e2") is WhatIfInput.Rejected)
    }

    @Test fun whatIfIsTheLaneOfTheLogsWithTheAmountsNotedNow() {
        logged()
        val view = whatIf("20", "3")
        assertEquals(WhatIfText.RESULT_TITLE, view.title)
        // 1 U left plus 3 U now, until 14:30; 30 g left plus 20 g now, until 14:30.
        assertEquals(listOf("Insulina activa: 4 U ahora, se acaba hacia las 14:30",
            "Hidratos por absorber: 50 g ahora, se acaban hacia las 14:30",
            "Lo ya anotado más 3 U y 20 g, contados desde ahora.", WhatIfText.NOT_A_FORECAST), view.lines)
        // The same drawing as when they are really noted at this instant.
        now = at
        log.noteDose("d2", "3", DoseOrigin.USER_NOTE, null)
        mealLog.noteMeal("m2", MealNote("20"))
        val noted = ActivityLaneBlock.view(CandidateActivityLane.calculate(TestCalculation.iobRequest(at, profile(), log.read()),
            MealActivity.cobRequest(at, mealStore.read())), log.read(), mealStore.read(), zone)
        assertNotNull(view.plot)
        assertEquals(noted.plot, view.plot)
        assertEquals(noted.lines.take(2), view.lines.take(2))
    }

    @Test fun onlyCarbohydratesLeaveTheInsulinOfTheLogAsItIs() {
        logged()
        val view = whatIf("20", "")
        assertEquals(listOf("Insulina activa: 1 U ahora, se acaba hacia las 12:30",
            "Hidratos por absorber: 50 g ahora, se acaban hacia las 14:30",
            "Lo ya anotado más 20 g, contados desde ahora.", WhatIfText.NOT_A_FORECAST), view.lines)
    }

    @Test fun anUnknownLogIsNotDrawnAndSaysItsCauseNeverTheHypotheticalAlone() {
        // Neither log is started: the 3 U and the 20 g never stand as if nothing else were active.
        val view = whatIf("20", "3")
        assertNull(view.plot)
        assertEquals(listOf("Insulina activa: Sin dato — registro de dosis sin empezar; se empieza en Historial",
            "Hidratos por absorber: Sin dato — registro de comidas sin empezar; se empieza en Historial",
            "Lo ya anotado más 3 U y 20 g, contados desde ahora.", WhatIfText.NOT_A_FORECAST), view.lines)
        val unread = whatIf("20", "3", doses = null, meals = MealLogRead.Failed("meal_log.read_failed"))
        assertEquals("Insulina activa: Sin dato — leyendo los datos", unread.lines[0])
        assertEquals("Hidratos por absorber: Sin dato — registro de comidas no disponible (meal_log.read_failed)", unread.lines[1])
        assertFalse((view.lines + unread.lines).take(2).any { " U ahora" in it || " g ahora" in it })
    }

    @Test fun withThisBolusAddsTheDoseAndTheMealOfTheCalculation() {
        logged()
        val view = withBolus(TestCalculationForm(carbs = "45"), BolusDelivery.Single(3.5))
        assertEquals(WhatIfText.WITH_BOLUS_TITLE, view.title)
        assertEquals(listOf("Insulina activa: 4,5 U ahora, se acaba hacia las 14:30",
            "Hidratos por absorber: 75 g ahora, se acaban hacia las 14:30",
            "Lo ya anotado más 3,5 U de este bolo y 45 g de esta comida, contados desde ahora.",
            WhatIfText.NOT_A_FORECAST), view.lines)
        assertNotNull(view.plot)
        // App private (owner decision 2026-11-28): real causes only, no policy notice.
        assertFalse(view.lines.any { "tratamiento" in it.lowercase() || "aprobad" in it.lowercase() })
    }

    @Test fun ofADualBolusOnlyThePartGivenNowCountsAndTheSecondDoseIsNamed() {
        logged()
        val view = withBolus(TestCalculationForm(carbs = "45"), BolusDelivery.Dual(3.0, 2.0, 120, 5.0, byPercentage = true))
        assertEquals(listOf("Insulina activa: 4 U ahora, se acaba hacia las 14:30",
            "Hidratos por absorber: 75 g ahora, se acaban hacia las 14:30",
            "Lo ya anotado más 3 U de este bolo y 45 g de esta comida, contados desde ahora.",
            "La segunda dosis del bolo dual (2 U a los 120 min) no está puesta: no se cuenta hasta que se anote.",
            WhatIfText.NOT_A_FORECAST), view.lines)
    }

    @Test fun aCorrectionOfZeroAddsNothingAndSaysSo() {
        logged()
        val view = withBolus(TestCalculationForm(carbsChoice = CarbsChoice.CORRECTION), BolusDelivery.Single(0.0))
        assertEquals(listOf("Insulina activa: 1 U ahora, se acaba hacia las 12:30",
            "Hidratos por absorber: 30 g ahora, se acaban hacia las 12:30",
            WhatIfText.NOTHING_ADDED, WhatIfText.NOT_A_FORECAST), view.lines)
    }

    @Test fun anAmountOfTheCalculationThatIsNotKnownBlocksItsSeriesWithTheRealCause() {
        logged()
        // A chosen meal that was never read: its carbohydrates are unknown, not none.
        val noMeal = withBolus(TestCalculationForm(carbsChoice = CarbsChoice.MEAL_SELECTION), BolusDelivery.Single(2.0))
        assertEquals("Insulina activa: 3 U ahora, se acaba hacia las 14:30", noMeal.lines[0])
        assertEquals("Hidratos por absorber: Sin dato — la comida elegida no se puede usar (meal.selection.read_pending)",
            noMeal.lines[1])
        assertEquals("Lo ya anotado más 2 U de este bolo, contados desde ahora.", noMeal.lines[2])
        // A total that cannot be written as a dose is not rounded here.
        val odd = withBolus(TestCalculationForm(carbs = "45"), BolusDelivery.Single(1.23456))
        assertEquals("Insulina activa: Sin dato — la dosis de este cálculo no se puede escribir con tres decimales " +
            "(${WhatIfText.DOSE_NOT_REPRESENTABLE})", odd.lines[0])
        assertEquals("Hidratos por absorber: 75 g ahora, se acaban hacia las 14:30", odd.lines[1])
        assertNull(requireNotNull(odd.plot).insulin)
    }
}
