package org.bolusai.next

import org.bolusai.engine.candidate.Input
import org.bolusai.engine.cob.CandidateCob
import org.bolusai.engine.cob.CandidateCobCurveRules
import org.bolusai.engine.cob.CandidateCobRules
import org.bolusai.engine.cob.CobCodec
import org.bolusai.engine.cob.CobModel
import org.bolusai.engine.cob.CobOutcome
import org.bolusai.engine.cob.CobRequest
import org.bolusai.engine.cob.CobWarnings
import org.bolusai.engine.forecast.CandidateActivityLane
import org.bolusai.engine.forecast.LaneSeries
import org.bolusai.insulin.InMemoryDoseLedger
import org.bolusai.next.application.MealActivity
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.ui.CarbCurveForm
import org.bolusai.next.ui.CobDiagnosticText
import org.bolusai.next.ui.HomeSummaryText
import org.bolusai.next.R
import org.bolusai.meallog.InMemoryMealLog
import org.bolusai.meallog.MealHistoryLog
import org.bolusai.meallog.MealNote
import org.bolusai.profile.CanonicalDecimal
import org.bolusai.profile.ConfirmationContract
import org.bolusai.profile.ConfirmationEvent
import org.bolusai.profile.ConfirmationEventKind
import org.bolusai.profile.GlucoseUnit
import org.bolusai.profile.OperationId
import org.bolusai.profile.ParameterSchedule
import org.bolusai.profile.ProfileCodec
import org.bolusai.profile.ProfileContent
import org.bolusai.profile.ProfileFailure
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * ADR 0095 in the app: the box of Ajustes, the COB request of Inicio and the charts with the nutrients of each meal,
 * the request of before when the box is off, and the lines of Diagnóstico. Synthetic profile and meals only.
 */
class CarbCurveAppTest {
    /** 2026-10-12T08:30:00Z. */
    private val at = 1_791_793_800_000L
    private val minute = 60_000L
    private val zone = ZoneId.of("Europe/Madrid")
    private var now = at - 90 * minute
    private val mealStore = InMemoryMealLog()
    private val meals = MealHistoryLog(mealStore, { now }, "test/synthetic")

    private fun value(text: String?) = if (text == null) ProfileValue.NotConfigured else ProfileValue.Entered(CanonicalDecimal(text))

    private fun content(switch: String? = null, declare: Boolean = false): ProfileContent {
        val base = ProfileContent(2, Setting.Declared(GlucoseUnit.MG_DL), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, value("10")),
                ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, value("40")),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, value("110"))),
            mapOf(ProfileLimit.ROUND_STEP to value("0.5"), ProfileLimit.MAX_BOLUS to value("15"),
                ProfileLimit.MAX_CORRECTION to value("5")))
        return if (declare || switch != null) base.withLimit(ProfileLimit.CARB_CURVE_ENABLED, value(switch)) else base
    }

    private fun state(content: ProfileContent): ProfileGateState {
        val version = ProfileVersion(1, content, ProfileCodec.sha256(content), ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = listOf(ConfirmationEvent(1, OperationId("00000000-0000-4000-8000-000000000001"),
            ConfirmationEventKind.CONFIRM, ConfirmationContract.CURRENT, 1, version.contentSha256, null, 0, 2L, "test/synthetic"))
        val record = (ProfileRecord.validate(listOf(version), events) as ProfileRecordRead.Loaded).record
        return ProfileGateState.of(record, TimeZoneRules { true })
    }

    /** A fatty meal with every nutrient noted 90 min before [at], and one 60 min before without its fat. */
    private fun twoMeals() {
        now = at - 3 * 60 * minute
        meals.startTracking("start")
        now = at - 90 * minute
        meals.noteMeal("pizza", MealNote("60", "3", "30", "25", "pizza"))
        now = at - 60 * minute
        meals.noteMeal("toast", MealNote("30", "2", null, "4"))
        now = at
    }

    @Test fun theHistoryCarriesEachNutrientAsNotedAndAnUnnotedOneStaysUnknown() {
        twoMeals()
        val entries = (MealActivity.carbHistory(at, mealStore.read()) as Input.Provided).value.entries
        val pizza = entries.single { it.id == "pizza" }
        assertEquals(listOf("3", "30", "25"), listOf(pizza.fibreGrams, pizza.fatGrams, pizza.proteinGrams).map { it?.text })
        val toast = entries.single { it.id == "toast" }
        assertNull(toast.fatGrams)
        assertEquals("2", toast.fibreGrams?.text)
    }

    @Test fun offNeverChosenOrWithoutAProfileIsTheRequestOfBeforeByteForByte() {
        twoMeals()
        val before = CobRequest(at, MealActivity.carbHistory(at, mealStore.read()))
        for (gate in listOf(null, ProfileGateState.ReadPending, state(content()), state(content("0")),
            state(content(null, declare = true)))) {
            val request = MealActivity.cobRequest(at, mealStore.read(), gate)
            assertEquals(CobModel.LINEAR, request.model)
            assertEquals(CobCodec.encode(before), CobCodec.encode(request))
            val result = MealActivity.cob(at, mealStore.read(), gate)
            assertEquals(CandidateCobRules.ID, result.ruleSetId)
            assertEquals(CandidateCob.calculate(before), result)
        }
    }

    @Test fun onTheCobOfInicioAndTheLanesFollowTheCurveAndTheMealWithoutFatGoesLinear() {
        twoMeals()
        val gate = state(content("1"))
        val result = MealActivity.cob(at, mealStore.read(), gate)
        assertEquals(CandidateCobCurveRules.ID, result.ruleSetId)
        val out = result.outcome as CobOutcome.Computed
        val pizza = out.contributions.single { it.entryId == "pizza" }
        assertTrue(pizza.curve != null)
        val toast = out.contributions.single { it.entryId == "toast" }
        assertNull(toast.curve)
        assertEquals(CobWarnings.CURVE_MACROS_UNKNOWN_LINEAR, toast.linearBecause)
        // The 4 h line: 30 g eaten 60 min ago leave 22,5 g.
        assertEquals(22.5, toast.remainingGrams, 0.0)
        assertTrue(CobWarnings.CURVE_MACROS_UNKNOWN_LINEAR in result.warnings)
        assertFalse(result.usableForTreatment)
        // The lane of «Lo que queda por actuar» draws the curve: it lasts the 360 min of the fatty meal.
        val lane = CandidateActivityLane.calculate(TestCalculation.iobRequest(at, gate, InMemoryDoseLedger().read()),
            MealActivity.cobRequest(at, mealStore.read(), gate))
        val carbs = lane.cob as LaneSeries.Computed
        assertEquals(at + 270 * minute, carbs.exhaustedAtEpochMs)
        assertEquals(out.grams, carbs.points.first().value, 0.0)
    }

    @Test fun aSwitchThatCannotBeReadLeavesTheCobWithoutValueAndSaysWhy() {
        twoMeals()
        val gate = state(content("1").withLimit(ProfileLimit.CARB_CURVE_ENABLED, value("2")))
        val result = MealActivity.cob(at, mealStore.read(), gate)
        assertEquals(listOf("profile.carb_curve_enabled.invalid"), (result.outcome as CobOutcome.Blocked).causes)
        assertTrue(HomeSummaryText.cobCause("profile.carb_curve_enabled.invalid", mealStore.read()).contains("curva de absorción"))
    }

    @Test fun diagnosticoSaysTheModelAndTheCurveOrTheMissingNutrientOfEachMeal() {
        twoMeals()
        val on = CobDiagnosticText.lines(MealActivity.cob(at, mealStore.read(), state(content("1"))), mealStore.read(), zone)
        assertEquals("Modelo: curva según la comida (fibra, grasa y proteína)", on.first())
        assertTrue(on.any { it.startsWith("09:00 · 60 g · quedan ") && it.contains("curva: rápida") && it.contains("dura 360 min") })
        assertTrue(on.any { it.startsWith("09:30 · 30 g · quedan 22,5 g · recta de 4 h: sin anotar grasa") })
        assertTrue(on.last().startsWith("Reglas ${CandidateCobCurveRules.ID} · ref. "))
        val off = CobDiagnosticText.lines(MealActivity.cob(at, mealStore.read(), state(content("0"))), mealStore.read(), zone)
        assertEquals("Modelo: línea recta de 4 h", off.first())
        assertTrue(off.any { it == "09:30 · 30 g · quedan 22,5 g · recta de 4 h" })
        // No project name in what the screen says (ADR 0078).
        (on + off).forEach { assertFalse(it, it.contains("bolus_ai") || it.contains("Legacy")) }
    }

    @Test fun theBoxIsTickedOnlyWithOneAndTheOtherValuesAreRefusedWithTheirText() {
        assertTrue(CarbCurveForm.isOn(content("1")))
        assertFalse(CarbCurveForm.isOn(content("0")))
        assertFalse(CarbCurveForm.isOn(content()))
        assertEquals(R.string.profile_carb_curve_error_switch, CarbCurveForm.message(ProfileFailure.CARB_CURVE_SWITCH_INVALID))
        assertNull(CarbCurveForm.message(ProfileFailure.TREND_ROUNDING_REQUIRED))
    }
}
