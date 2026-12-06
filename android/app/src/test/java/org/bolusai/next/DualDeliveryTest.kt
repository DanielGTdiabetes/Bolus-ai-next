package org.bolusai.next

import org.bolusai.engine.candidate.Input
import org.bolusai.insulin.DualPlan
import org.bolusai.insulin.DualPlanEvent
import org.bolusai.insulin.DualPlanOutcome
import org.bolusai.insulin.DualPlanRead
import org.bolusai.insulin.InMemoryDualPlanStore
import org.bolusai.next.application.BolusDelivery
import org.bolusai.next.application.DualDelivery
import org.bolusai.next.application.DualSettings
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.TestCalculationForm
import org.bolusai.next.ui.DualText
import org.bolusai.profile.CanonicalDecimal
import org.bolusai.profile.ConfirmationContract
import org.bolusai.profile.ConfirmationEvent
import org.bolusai.profile.ConfirmationEventKind
import org.bolusai.profile.GlucoseUnit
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
import org.bolusai.profile.WarsawStrategyCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR 0038: dual delivery from the profile settings to what Bolo shows and plans. Synthetic profile: ratio 10 g/U,
 * sensitivity 40, target 110, step 0.1 U, so 60 g at 190 mg/dL is 8 U. The total never changes with the delivery.
 */
class DualDeliveryTest {
    /** 2026-10-12T08:30:00Z. */
    private val at = 1_791_793_800_000L

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    /**
     * [dual] is default, percentage now and minutes, with the Warsaw strategy `auto`; null leaves a schema 5 profile,
     * which has no dual settings and no strategy.
     */
    private fun profile(dual: Triple<String?, String?, String?>? = Triple("0", "70", "120"), step: String = "0.1"): ProfileGateState {
        var content = ProfileContent(2, Setting.Declared(GlucoseUnit.MG_DL), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
                ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("40")),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))),
            mapOf(ProfileLimit.ROUND_STEP to entered(step), ProfileLimit.MAX_BOLUS to entered("15"),
                ProfileLimit.MAX_CORRECTION to entered("5")))
        content = content.withLimit(ProfileLimit.MAX_IOB, entered("0")).withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, entered("0"))
            .withLimit(ProfileLimit.FIBER_FACTOR, entered("0")).withLimit(ProfileLimit.FIBER_THRESHOLD, entered("0"))
            .withLimit(ProfileLimit.WARSAW_FACTOR_SIMPLE, entered("0.1")).withLimit(ProfileLimit.WARSAW_FACTOR_DUAL, entered("0.2"))
            .withLimit(ProfileLimit.WARSAW_TRIGGER, entered("300"))
        if (dual != null) {
            dual.first?.let { content = content.withLimit(ProfileLimit.DUAL_DEFAULT, entered(it)) }
            dual.second?.let { content = content.withLimit(ProfileLimit.DUAL_PERCENT_NOW, entered(it)) }
            dual.third?.let { content = content.withLimit(ProfileLimit.DUAL_SECOND_DOSE_AFTER, entered(it)) }
            // ADR 0048: the Warsaw strategy of the profile (content schema 7), `auto` as in the Legacy vectors.
            content = content.withWarsawStrategy(Setting.Declared(WarsawStrategyCode.AUTO))
        }
        val version = ProfileVersion(1, content, ProfileCodec.sha256(content), ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = listOf(ConfirmationEvent(1, OperationId("00000000-0000-4000-8000-000000000001"),
            ConfirmationEventKind.CONFIRM, ConfirmationContract.CURRENT, 1, version.contentSha256, null, 0, 2L, "test/synthetic"))
        return ProfileGateState.of((ProfileRecord.validate(listOf(version), events) as ProfileRecordRead.Loaded).record,
            TimeZoneRules { true })
    }

    private fun form(carbs: String = "60", fat: String = "0", protein: String = "0", glucose: String = "190", dual: Boolean? = null) =
        TestCalculationForm(carbs = carbs, fiber = "0", fat = fat, protein = protein, glucoseMgDl = glucose,
            glucoseEnteredAtEpochMs = at - 60_000, iobUnits = "0", dual = dual)

    private fun delivery(profile: ProfileGateState, form: TestCalculationForm): BolusDelivery? {
        val request = TestCalculation.request(at, profile, null, null, form, null)
        return DualDelivery.resolve(request, TestCalculation.calculate(request), DualDelivery.settings(profile))
    }

    @Test fun theSettingsComeOnlyFromTheProfileAndNothingIsDefaulted() {
        assertEquals(Input.Provided(DualSettings(false, 70, 120)), DualDelivery.settings(profile()))
        assertEquals(Input.Provided(DualSettings(true, 50, 90)), DualDelivery.settings(profile(Triple("1", "50", "90"))))
        // Settings saved before dual delivery existed do not have it: unknown, not "off at 70 %".
        assertEquals(Input.Unavailable("profile.dual_default.not_in_schema"), DualDelivery.settings(profile(null)))
        assertEquals(Input.Unavailable("profile.dual_default.not_configured"), DualDelivery.settings(profile(Triple(null, "70", "120"))))
        assertEquals(Input.Unavailable("profile.dual_percent_now.not_configured"), DualDelivery.settings(profile(Triple("0", null, "120"))))
        assertEquals(Input.Unavailable("profile.dual_second_dose_after.not_configured"),
            DualDelivery.settings(profile(Triple("0", "70", null))))
        assertEquals(Input.Unavailable("profile.dual_default.invalid"), DualDelivery.settings(profile(Triple("2", "70", "120"))))
        assertEquals(Input.Unavailable("profile.dual.profile_unavailable"), DualDelivery.settings(null))
    }

    @Test fun boloPreselectsDualOnlyFromTheProfileDefaultAndTheUserDecides() {
        fun runsDual(profile: ProfileGateState, form: TestCalculationForm) =
            TestCalculation.request(at, profile, null, null, form, null).dualDelivery
        assertFalse(runsDual(profile(), form()))
        assertTrue(runsDual(profile(Triple("1", "70", "120")), form()))
        // ADR 0056: Bolo starts with «Todo ahora»; fat and protein no longer switch it on (owner decision 2026-12-05).
        assertFalse(runsDual(profile(), form(fat = "15")))
        assertFalse(runsDual(profile(), form(fat = "40", protein = "60")))
        assertFalse(runsDual(profile(null), form(protein = "20")))
        // The choice of the user overrides both.
        assertFalse(runsDual(profile(Triple("1", "70", "120")), form(fat = "30", dual = false)))
        assertTrue(runsDual(profile(), form(dual = true)))
    }

    @Test fun theTotalIsSplitByThePercentageOfTheProfileAndNeverChanges() {
        assertEquals(BolusDelivery.Single(8.0), delivery(profile(), form()))
        val dual = delivery(profile(), form(dual = true)) as BolusDelivery.Dual
        // 70 % of 8 U in steps of 0.1 U.
        assertEquals(5.6, dual.nowUnits, 1e-9)
        assertEquals(2.4, dual.laterUnits, 1e-9)
        assertEquals(120, dual.afterMinutes)
        assertEquals(8.0, dual.totalUnits, 0.0)
        assertTrue(dual.byPercentage)
        assertEquals(listOf("Ahora: 5,6 U", "Después: 2,4 U a los 120 min"), DualText.delivery(dual))
        assertEquals(emptyList<String>(), DualText.delivery(BolusDelivery.Single(8.0)))
        // Half units: 70 % of 8 U is 5.5 U now and 2.5 U later.
        val half = delivery(profile(step = "0.5"), form(dual = true)) as BolusDelivery.Dual
        assertEquals(5.5, half.nowUnits, 0.0)
        assertEquals(2.5, half.laterUnits, 0.0)
    }

    @Test fun aDualThatCannotBePlannedGivesEverythingNowAndSaysWhy() {
        val missing = delivery(profile(null), form(dual = true)) as BolusDelivery.Single
        assertEquals(8.0, missing.units, 0.0)
        assertEquals("profile.dual_default.not_in_schema", missing.dualUnavailable)
        assertEquals(listOf("Bolo dual no disponible: faltan los ajustes de bolo dual en Ajustes → Cálculo " +
            "(profile.dual_default.not_in_schema). Todo ahora."), DualText.delivery(missing))
        assertEquals("dual.percent_now.out_of_range",
            (delivery(profile(Triple("0", "95", "120")), form(dual = true)) as BolusDelivery.Single).dualUnavailable)
        assertEquals("dual.after_minutes.out_of_range",
            (delivery(profile(Triple("0", "70", "10")), form(dual = true)) as BolusDelivery.Single).dualUnavailable)
        // A blocked total has no delivery at all.
        assertNull(delivery(profile(), form(dual = true).copy(iobUnits = "")))
    }

    @Test fun withoutCarbohydratesTheSplitOfTheEngineIsKeptAsInLegacy() {
        // 20 g of fat and 30 g of protein: 300 kcal, 3 FPU, 0.6 U extended at 240 min; glucose on target.
        val engine = delivery(profile(), form(carbs = "0", fat = "20", protein = "30", glucose = "110", dual = true)) as BolusDelivery.Dual
        assertEquals(0.0, engine.nowUnits, 0.0)
        assertEquals(0.6, engine.laterUnits, 1e-9)
        assertEquals(240, engine.afterMinutes)
        assertFalse(engine.byPercentage)
        assertEquals("Después: 0,6 U a los 240 min (parte de grasa y proteína)", DualText.delivery(engine)[1])
        // The same meal without dual delivery is one dose.
        assertEquals(BolusDelivery.Single(0.6000000000000001),
            delivery(profile(), form(carbs = "0", fat = "20", protein = "30", glucose = "110", dual = false)))
    }

    @Test fun thePendingPlanIsOfferedForSixHoursAndItsTimingIsWholeMinutes() {
        val store = InMemoryDualPlanStore()
        assertNull(DualDelivery.pending(store.read(), at))
        assertNull(DualDelivery.pending(null, at))
        assertNull(DualDelivery.pending(DualPlanRead.Failed("dual_plan.read_failed"), at))
        store.append(DualPlanEvent.Opened("p1", at, "test/synthetic", "d1", "5.6", "2.4", 120, "8"))
        val plan: DualPlan = DualDelivery.pending(store.read(), at)!!
        assertEquals("Faltan 120 min para la segunda dosis", DualText.timing(plan, at))
        assertEquals("Faltan 1 min para la segunda dosis", DualText.timing(plan, at + 120 * 60_000L - 1))
        assertEquals("Es la hora de la segunda dosis (hace 0 min)", DualText.timing(plan, at + 120 * 60_000L))
        assertEquals("Es la hora de la segunda dosis (hace 61 min)", DualText.timing(plan, at + 181 * 60_000L))
        assertEquals("Planificada: 2,4 U", DualText.planned(plan))
        assertEquals("Poner 2,4 U ahora", DualText.give(plan))
        assertEquals(plan, DualDelivery.pending(store.read(), at + 6 * 3_600_000L))
        assertNull(DualDelivery.pending(store.read(), at + 6 * 3_600_000L + 1))
        store.append(DualPlanEvent.Closed("c1", at + 1, "test/synthetic", "p1", DualPlanOutcome.CANCELLED, null))
        assertNull(DualDelivery.pending(store.read(), at + 2))
    }

    /** A blocked total names what is missing once each, without the steps that only depend on an earlier one. */
    @Test fun aBlockedTotalNamesOnlyItsRealCausesInPlainWords() {
        val empty = TestCalculationForm()
        val result = TestCalculation.calculate(TestCalculation.request(at, profile(), null, null, empty, null))
        // ADR 0039: blank amounts are none and no glucose is no correction; only the unknown IOB stops the total.
        // ADR 0088: blank, the IOB keeps the real cause the ledger gives, here the insulin action not configured.
        assertEquals(listOf("Falta o no vale un valor de Ajustes → Cálculo (profile.insulin_curve.not_configured)"),
            org.bolusai.next.ui.TestCalculationText.blockedCauses(result))
        // With the IOB stated an empty form is a computed total of nothing, with the absence of glucose said.
        val nothing = TestCalculation.calculate(TestCalculation.request(at, profile(), null, null,
            TestCalculationForm(iobUnits = "0"), null))
        assertEquals(0.0, (nothing.total as org.bolusai.engine.candidate.StepOutcome.Computed).units, 0.0)
        assertTrue(org.bolusai.engine.candidate.Warnings.NO_GLUCOSE_NO_CORRECTION in nothing.warnings)
        // An invalid amount is not a blank one: it still blocks.
        val invalid = TestCalculation.calculate(TestCalculation.request(at, profile(), null, null,
            form().copy(fat = "abc"), null))
        assertEquals(listOf("Un dato de la comida no es un número válido (meal.fat.invalid)"),
            org.bolusai.next.ui.TestCalculationText.blockedCauses(invalid))
        assertEquals("some.new.code", org.bolusai.next.ui.TestCalculationText.cause("some.new.code"))
        // A computed total has nothing to name.
        val computed = TestCalculation.calculate(TestCalculation.request(at, profile(), null, null, form(), null))
        assertTrue(org.bolusai.next.ui.TestCalculationText.blockedCauses(computed).isEmpty())
    }
}
