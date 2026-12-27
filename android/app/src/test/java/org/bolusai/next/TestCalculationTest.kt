package org.bolusai.next

import org.bolusai.dexcomg7.ApprovedPermissionSet
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.dexcomg7.WithheldCause
import org.bolusai.engine.candidate.CandidateStep
import org.bolusai.engine.candidate.GlucoseOrigin
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.IobValue
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.engine.candidate.Warnings
import org.bolusai.engine.iob.CandidateIob
import org.bolusai.engine.iob.DoseHistory
import org.bolusai.engine.iob.InsulinAction
import org.bolusai.engine.iob.InsulinCurve
import org.bolusai.engine.iob.InsulinDose
import org.bolusai.engine.iob.IobOutcome
import org.bolusai.engine.iob.IobRequest
import org.bolusai.meals.DraftField
import org.bolusai.meals.MealContent
import org.bolusai.meals.MealKind
import org.bolusai.meals.MealRecord
import org.bolusai.meals.MealSelection
import org.bolusai.meals.NutritionBasis
import org.bolusai.next.application.CarbsChoice
import org.bolusai.next.application.GlucoseChoice
import org.bolusai.next.application.FallbackIob
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.TestCalculationDependencies
import org.bolusai.next.application.TestCalculationForm
import org.bolusai.next.ui.BolusLayout
import org.bolusai.next.ui.TestCalculationModel
import org.bolusai.next.ui.TestCalculationText
import org.bolusai.profile.CanonicalDecimal
import org.bolusai.profile.ConfirmationContract
import org.bolusai.profile.ConfirmationEvent
import org.bolusai.profile.ConfirmationEventKind
import org.bolusai.profile.GlucoseUnit
import org.bolusai.profile.InsulinCurveCode
import org.bolusai.profile.OperationId
import org.bolusai.profile.ParameterSchedule
import org.bolusai.profile.ProfileCatalog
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
import org.bolusai.profile.VersionConfirmation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/** ADR 0024 and ADR 0025: the test calculation only translates explicit inputs; synthetic profile and readings only. */
class TestCalculationTest {
    /** 2026-10-12T08:30:00Z is 10:30 in Europe/Madrid (CEST). */
    private val at = 1_791_793_800_000L

    private fun value(text: String?) = if (text == null) ProfileValue.NotConfigured else ProfileValue.Entered(CanonicalDecimal(text))

    /**
     * [stacking] declares the IOB ceiling and the bolus interval as `0`, switched off (ADR 0033), which moves the
     * content to schema 5. Without it the version keeps its schema and both stay unknown.
     */
    private fun content(unit: GlucoseUnit = GlucoseUnit.MG_DL, zone: String? = "Europe/Madrid", schema: Int = 2,
                        roundStep: String? = "0.1", maxBolus: String? = "15", maxCorrection: String? = "5",
                        stacking: Boolean = schema >= 2) = bare(unit, zone, schema, roundStep, maxBolus, maxCorrection).let {
        if (stacking) it.withLimit(ProfileLimit.MAX_IOB, value("0")).withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, value("0")) else it
    }

    private fun bare(unit: GlucoseUnit, zone: String?, schema: Int, roundStep: String?, maxBolus: String?,
                     maxCorrection: String?) = ProfileContent(
        schema, Setting.Declared(unit),
        if (zone == null) Setting.NotConfigured else Setting.Declared(ProfileTimeZone(zone)),
        listOf(
            ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, ProfileValue.Entered(CanonicalDecimal("10"))),
            ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, ProfileValue.Entered(CanonicalDecimal("40"))),
            ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, ProfileValue.Entered(CanonicalDecimal("110"))),
        ),
        if (schema == 1) emptyMap() else mapOf(ProfileLimit.ROUND_STEP to value(roundStep),
            ProfileLimit.MAX_BOLUS to value(maxBolus), ProfileLimit.MAX_CORRECTION to value(maxCorrection)),
    )

    private fun state(confirmed: Boolean = true, content: ProfileContent = content()): ProfileGateState {
        val version = ProfileVersion(1, content, ProfileCodec.sha256(content), ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = if (confirmed) listOf(ConfirmationEvent(1, OperationId("00000000-0000-4000-8000-000000000001"),
            ConfirmationEventKind.CONFIRM, ConfirmationContract.CURRENT, 1, version.contentSha256, null, 0, 2L,
            "test/synthetic")) else emptyList()
        val record = (ProfileRecord.validate(listOf(version), events) as ProfileRecordRead.Loaded).record
        return ProfileGateState.of(record, TimeZoneRules { true })
    }

    private val form = TestCalculationForm(carbs = "60", fiber = "0", fat = "0", protein = "0", glucoseMgDl = "190",
        glucoseEnteredAtEpochMs = at - 60_000, iobUnits = "0")

    private fun reading(value: Int = 190) = LatestReadingPresentation.Reading(value, at - 120_000, 120_000, at - 117_000,
        ApprovedPermissionSet("adr0023-i2b-2026-10-12", "c".repeat(64)), "ab12cd34", "SYNTHETIC_TREND")

    @Test fun aConfirmedProfileWithEveryInputGivesATestTotalThatIsNeverUsable() {
        val result = TestCalculation.calculate(TestCalculation.request(at, state(), null, null, form))
        assertEquals(8.0, (result.total as StepOutcome.Computed).units, 0.0)
        assertFalse(result.usableForTreatment)
        assertTrue(Warnings.TEST_ONLY in result.warnings)
    }

    /**
     * ADR 0056: «Solo corrección» declares no meal. The carbohydrates typed in the form are left aside, carbohydrates,
     * fibre, fat and protein are none, and only the correction of the glucose remains: (190 - 110) / 40 = 2 U.
     */
    @Test fun aCorrectionBolusDeclaresNoMealAndKeepsOnlyTheCorrection() {
        val request = TestCalculation.request(at, state(), null, null, form.copy(carbsChoice = CarbsChoice.CORRECTION))
        assertEquals("0", (request.carbs as Input.Provided).value.grams.text)
        listOf(request.nutrition.fiber, request.nutrition.fat, request.nutrition.protein).forEach {
            assertEquals("0", (it as Input.Provided).value.text)
        }
        assertFalse(request.dualDelivery)
        val result = TestCalculation.calculate(request)
        assertEquals(2.0, (result.total as StepOutcome.Computed).units, 0.0)
        assertFalse(result.usableForTreatment)
        // Without glucose nothing is invented (ADR 0039): no correction, a total of the meal alone, which is none here.
        val blank = TestCalculation.calculate(TestCalculation.request(at, state(), null, null,
            form.copy(carbsChoice = CarbsChoice.CORRECTION, glucoseMgDl = "")))
        assertTrue(Warnings.NO_GLUCOSE_NO_CORRECTION in blank.warnings)
        assertEquals(0.0, (blank.total as StepOutcome.Computed).units, 0.0)
        // The meal note of a correction bolus is none: no meal is logged with its dose.
        assertNull(org.bolusai.next.application.MealActivity.note(request, null))
    }

    @Test fun syntheticDoseHistoryFeedsOnlyTheCandidateCalculation() {
        val profile = insulinActionProfile()
        val history = syntheticDoseHistory()
        val iob = CandidateIob.calculate(IobRequest(at, Input.Provided(syntheticAction(profile)), Input.Provided(history)))
        val computed = iob.outcome as IobOutcome.Computed
        assertFalse(iob.usableForTreatment)
        assertEquals(1.0, computed.units, 0.0)
        assertEquals("synthetic-dose", computed.contributions.single().doseId)

        val result = TestCalculation.calculate(requestWithSyntheticIob(profile, computed))
        assertEquals(7.0, (result.total as StepOutcome.Computed).units, 0.0)
        assertFalse(result.usableForTreatment)
        assertTrue(Warnings.TEST_ONLY in result.warnings)

        val empty = CandidateIob.calculate(IobRequest(at, Input.Provided(syntheticAction(profile)),
            Input.Provided(history.copy(doses = emptyList())))).outcome as IobOutcome.Computed
        assertEquals(0.0, empty.units, 0.0)
        val withEmptyHistory = TestCalculation.calculate(requestWithSyntheticIob(profile, empty))
        assertEquals(8.0, (withEmptyHistory.total as StepOutcome.Computed).units, 0.0)
        assertFalse(withEmptyHistory.usableForTreatment)
    }

    @Test fun anUnavailableSyntheticHistoryDoesNotBecomeZeroIob() {
        val profile = insulinActionProfile()
        val action = Input.Provided(syntheticAction(profile))
        val missingHistory = Input.Unavailable("iob.history.unavailable")
        for ((history, cause) in listOf(missingHistory to missingHistory.cause)) {
            val blocked = CandidateIob.calculate(IobRequest(at, action, history)).outcome as IobOutcome.Blocked
            assertEquals(listOf(cause), blocked.causes)
            val result = TestCalculation.calculate(requestWithSyntheticIob(profile, blocked))
            assertEquals(listOf(cause), (result.step(CandidateStep.IOB) as StepOutcome.Blocked).causes)
            assertTrue(result.total is StepOutcome.Blocked)
            assertFalse(result.usableForTreatment)
        }
    }

    @Test fun anUnconfirmedProfileCannotProduceSyntheticIob() {
        val profile = insulinActionProfile(confirmed = false)
        val iob = CandidateIob.calculate(IobRequest(at, Input.Provided(syntheticAction(profile)),
            Input.Provided(syntheticDoseHistory())))
        val blocked = iob.outcome as IobOutcome.Blocked
        assertEquals(listOf("profile.unconfirmed"), blocked.causes)
        assertTrue(TestCalculation.calculate(requestWithSyntheticIob(profile, blocked)).total is StepOutcome.Blocked)
    }

    private fun insulinActionProfile(confirmed: Boolean = true): ProfileGateState.Evaluated =
        state(confirmed, content()
            .withLimit(ProfileLimit.INSULIN_DIA, value("4"))
            .withInsulinCurve(Setting.Declared(InsulinCurveCode.LINEAR))) as ProfileGateState.Evaluated

    private fun syntheticAction(profile: ProfileGateState.Evaluated): InsulinAction {
        val version = profile.latest
        val curve = (version.content.insulinCurve as Setting.Declared).value
        val dia = (version.content.limit(ProfileLimit.INSULIN_DIA) as ProfileValue.Entered).decimal
        return InsulinAction(version.version, version.contentSha256, profile.confirmation is VersionConfirmation.Active,
            requireNotNull(InsulinCurve.fromCode(curve.code)), Quantity(dia.text),
            peakMinutes = Input.Unavailable("profile.insulin_peak.not_configured"))
    }

    private fun syntheticDoseHistory() = DoseHistory(
        sourceReference = "synthetic-test-history",
        coveredFromEpochMs = at - 4 * 3_600_000L,
        coveredUntilEpochMs = at,
        maxExtendedMinutes = 0,
        doses = listOf(InsulinDose("synthetic-dose", at - 2 * 3_600_000L, Quantity("2"), extendedMinutes = 0)),
    )

    // This bridge exists only in the test source set. IobValue currently tags every provided value as manual.
    // The fixture is exactly representable by Quantity. A future actual adapter must preserve IOB provenance.
    private fun requestWithSyntheticIob(profile: ProfileGateState, outcome: IobOutcome) =
        TestCalculation.request(at, profile, null, null, form.copy(iobUnits = "")).copy(iob = when (outcome) {
            is IobOutcome.Computed -> Input.Provided(IobValue(Quantity(BigDecimal.valueOf(outcome.units)
                .stripTrailingZeros().toPlainString())))
            is IobOutcome.Blocked -> Input.Unavailable(outcome.causes.single())
        })

    /** ADR 0128: «Cómo fue» reads the target back from this very text; a change of the codec it cannot read fails here. */
    @Test fun theTargetCanBeReadBackFromTheStoredRequest() {
        val text = org.bolusai.engine.candidate.CandidateCodec.encode(TestCalculation.request(at, state(), null, null, form))
        assertEquals(110.0, org.bolusai.next.application.MealReviewInputs.target(text))
    }

    @Test fun theLocalMinuteComesFromTheProfileZone() {
        assertEquals(Input.Provided(630), TestCalculation.localMinute(state(), at))
        assertEquals(Input.Unavailable("profile.time_zone.not_configured"),
            TestCalculation.localMinute(state(content = content(zone = null)), at))
        assertEquals(Input.Unavailable("profile.time_zone.unrecognized"),
            TestCalculation.localMinute(state(content = content(zone = "Mars/Olympus")), at))
    }

    @Test fun unconfirmedMissingOrPendingProfilesBlock() {
        val unconfirmed = TestCalculation.calculate(TestCalculation.request(at, state(confirmed = false), null, null, form))
        assertEquals(listOf("profile.unconfirmed"), (unconfirmed.step(CandidateStep.MEAL) as StepOutcome.Blocked).causes)
        assertEquals(Input.Unavailable("profile.read.pending"), TestCalculation.profile(null))
        assertEquals(Input.Unavailable("profile.read.pending"), TestCalculation.profile(ProfileGateState.ReadPending))
    }

    @Test fun blankFieldsAreAbsentNeverZeroAndInvalidTextIsNamed() {
        val request = TestCalculation.request(at, state(), null, null, TestCalculationForm(carbs = "1.234,5"))
        assertEquals(Input.Unavailable("meal.carbs.invalid"), request.carbs)
        assertEquals(Input.Unavailable("glucose.manual.missing"), request.glucose)
        // ADR 0088: without a ledger IOB a blank fallback keeps the ledger's own cause; it is never 0.
        val ledger = FallbackIob.source(at, state(), null) as FallbackIob.Source.Unavailable
        assertEquals(Input.Unavailable(ledger.causes.first()), request.iob)
    }

    @Test fun limitsComeFromTheProfileVersionWithoutBeingTypedAgain() {
        val snapshot = (TestCalculation.request(at, state(), null, null, form).profile as Input.Provided).value
        assertEquals("0.1", (snapshot.roundStep as Input.Provided).value.text)
        assertEquals("15", (snapshot.maxBolus as Input.Provided).value.text)
        assertEquals("5", (snapshot.maxCorrection as Input.Provided).value.text)
        // Two calculations with the same form reuse the stored limits.
        val again = TestCalculation.calculate(TestCalculation.request(at + 1, state(), null, null, form))
        assertEquals(8.0, (again.total as StepOutcome.Computed).units, 0.0)
    }

    @Test fun aSchemaOneVersionKeepsItsLimitsUnknownAndBlocksOnlyWhatNeedsThem() {
        val old = state(content = content(schema = 1))
        val snapshot = (TestCalculation.profile(old) as Input.Provided).value
        assertEquals(Input.Unavailable("profile.round_step.not_in_schema"), snapshot.roundStep)
        assertEquals(Input.Unavailable("profile.max_bolus.not_in_schema"), snapshot.maxBolus)
        assertEquals(Input.Unavailable("profile.max_correction.not_in_schema"), snapshot.maxCorrection)
        val result = TestCalculation.calculate(TestCalculation.request(at, old, null, null, form))
        assertEquals(6.0, (result.step(CandidateStep.MEAL) as StepOutcome.Computed).units, 0.0)
        assertEquals(2.0, (result.step(CandidateStep.CORRECTION) as StepOutcome.Computed).units, 0.0)
        assertEquals(listOf("profile.max_correction.not_in_schema"),
            (result.step(CandidateStep.CORRECTION_LIMIT) as StepOutcome.Blocked).causes)
        assertTrue(result.total is StepOutcome.Blocked)
    }

    /** ADR 0033: Legacy reads an absent ceiling as "no limit". Next does not: the version must declare it, even as 0. */
    @Test fun anIobCeilingThatTheVersionDoesNotDeclareBlocksAtItsOwnStepAndIsNeverNoLimit() {
        for ((profile, cause) in listOf(
            state(content = content(stacking = false)) to "profile.max_iob.not_in_schema",
            state(content = content().withLimit(ProfileLimit.MAX_IOB, value(null))) to "profile.max_iob.not_configured")) {
            val result = TestCalculation.calculate(TestCalculation.request(at, profile, null, null, form))
            assertEquals(8.0, (result.step(CandidateStep.IOB) as StepOutcome.Computed).units, 0.0)
            assertEquals(listOf(cause), (result.step(CandidateStep.IOB_CEILING) as StepOutcome.Blocked).causes)
            assertTrue(result.total is StepOutcome.Blocked)
        }
        // Declared: 8 U proposed with nothing on board against a ceiling of 5 U.
        val cut = TestCalculation.calculate(TestCalculation.request(at,
            state(content = content().withLimit(ProfileLimit.MAX_IOB, value("5"))), null, null, form))
        assertEquals(5.0, (cut.total as StepOutcome.Computed).units, 0.0)
        assertTrue(Warnings.MAX_IOB_LIMITED in cut.warnings)
        assertEquals("Bolo recortado para no superar el techo de IOB del perfil (max_iob.limited)",
            TestCalculationText.warning(Warnings.MAX_IOB_LIMITED))
    }

    @Test fun anUnconfiguredLimitBlocksOnlyItsOwnStep() {
        val result = TestCalculation.calculate(TestCalculation.request(at, state(content = content(maxBolus = null)),
            null, null, form))
        assertEquals(8.0, (result.step(CandidateStep.ROUNDING) as StepOutcome.Computed).units, 0.0)
        assertEquals(listOf("profile.max_bolus.not_configured"),
            (result.step(CandidateStep.MAX_BOLUS) as StepOutcome.Blocked).causes)
        val zeroStep = TestCalculation.calculate(TestCalculation.request(at, state(content = content(roundStep = "0")),
            null, null, form))
        assertEquals(listOf("round_step.not_positive"), (zeroStep.step(CandidateStep.ROUNDING) as StepOutcome.Blocked).causes)
    }

    @Test fun limitsAreReadOnlyHereAndShowTheirOrigin() {
        fun firstLines(text: String) = text.lines().take(4).joinToString("\n")
        val confirmed = TestCalculationText.limits(TestCalculation.profile(state()))
        assertEquals("Perfil v1 confirmado\nPaso de redondeo: 0,1 U\nBolo máximo: 15 U\nCorrección máxima: 5 U",
            firstLines(confirmed))
        // ADR 0029: nutrition rules that are not configured show as unknown, never as off. ADR 0033: a ceiling and an
        // interval declared as 0 say what that means.
        assertEquals(listOf("Fibra: factor de descuento: desconocido (profile.fiber_factor.not_configured)",
            "Fibra: umbral: desconocido (profile.fiber_threshold.not_configured)",
            "Warsaw: factor simple: desconocido (profile.warsaw_factor_simple.not_configured)",
            "Warsaw: factor dual: desconocido (profile.warsaw_factor_dual.not_configured)",
            "Warsaw: umbral: desconocido (profile.warsaw_trigger.not_configured)",
            "Techo de IOB: 0 U (sin límite)",
            "Intervalo mínimo entre bolos: 0 min (sin comprobación)"), confirmed.lines().drop(4))
        // A version of an earlier schema has neither rules nor ceiling: unknown, never off and never "no limit".
        assertEquals(listOf("Fibra: factor de descuento: desconocido (profile.fiber_factor.not_in_schema)",
            "Fibra: umbral: desconocido (profile.fiber_threshold.not_in_schema)",
            "Warsaw: factor simple: desconocido (profile.warsaw_factor_simple.not_in_schema)",
            "Warsaw: factor dual: desconocido (profile.warsaw_factor_dual.not_in_schema)",
            "Warsaw: umbral: desconocido (profile.warsaw_trigger.not_in_schema)",
            "Techo de IOB: desconocido (profile.max_iob.not_in_schema)",
            "Intervalo mínimo entre bolos: desconocido (profile.min_bolus_interval.not_in_schema)"),
            TestCalculationText.limits(TestCalculation.profile(state(content = content(stacking = false)))).lines().drop(4))
        val declared = TestCalculationText.limits(TestCalculation.profile(state(content = content()
            .withLimit(ProfileLimit.MAX_IOB, value("6.5")).withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, value("120")))))
        assertEquals(listOf("Techo de IOB: 6,5 U", "Intervalo mínimo entre bolos: 120 min"), declared.lines().takeLast(2))
        assertEquals("Perfil v1 sin confirmar (profile.unconfirmed)\n" +
            "Paso de redondeo: desconocido (profile.round_step.not_in_schema)\n" +
            "Bolo máximo: desconocido (profile.max_bolus.not_in_schema)\n" +
            "Corrección máxima: desconocido (profile.max_correction.not_in_schema)",
            firstLines(TestCalculationText.limits(TestCalculation.profile(state(confirmed = false, content = content(schema = 1))))))
        assertEquals("Límites del perfil no disponibles (profile.missing)",
            TestCalculationText.limits(Input.Unavailable("profile.missing")))
    }

    @Test fun dexcomGlucoseIsUsedOnlyWhileTheReadingIsCurrentAndCarriesItsMeasurementTime() {
        val used = TestCalculation.dexcomGlucose(reading()) as Input.Provided
        assertEquals("190", used.value.value.text)
        assertEquals(GlucoseOrigin.DEXCOM_PERMISSION_SET, used.value.origin)
        assertTrue(used.value.measurementTimeVerified)
        assertEquals(at - 120_000, used.value.recordedAtEpochMs)
        assertTrue(used.value.sourceReference.endsWith(":validity=owner-2026-11-28-10min"))
        // Owner decision of 2026-11-28: current up to 10 minutes after the measurement, expired afterwards.
        val expired = Input.Unavailable("glucose.dexcom_presentation.expired")
        assertEquals(expired, TestCalculation.dexcomGlucose(reading().copy(ageMs = 600_001)))
        assertTrue(TestCalculation.dexcomGlucose(reading().copy(ageMs = 600_000)) is Input.Provided)
        // A reading that was current when the screen read it is not used by a calculation made after it expired.
        assertTrue(TestCalculation.dexcomGlucose(reading(), at - 120_000 + 600_000) is Input.Provided)
        assertEquals(expired, TestCalculation.dexcomGlucose(reading(), at - 120_000 + 600_001))
        val dexcomForm = form.copy(glucoseChoice = GlucoseChoice.DEXCOM)
        assertTrue(TestCalculation.request(at, state(), null, reading(), dexcomForm).glucose is Input.Provided)
        assertEquals(expired, TestCalculation.request(at + 480_001, state(), null, reading(), dexcomForm).glucose)
        assertEquals(Input.Unavailable("glucose.dexcom_presentation.outside_producer_interval"), TestCalculation.dexcomGlucose(
            LatestReadingPresentation.Withheld(WithheldCause.OUTSIDE_PRODUCER_INTERVAL, at, reading().provenance)))
        assertEquals(Input.Unavailable("glucose.dexcom_presentation.receiver_disabled"), TestCalculation.dexcomGlucose(
            LatestReadingPresentation.NoReading(NoReadingCause.RECEIVER_DISABLED, null)))
        val result = TestCalculation.calculate(TestCalculation.request(at, state(), null, reading(),
            form.copy(glucoseChoice = GlucoseChoice.DEXCOM)))
        assertTrue(Warnings.DEXCOM_NOT_ATTRIBUTED in result.warnings)
    }

    private fun record(revision: Long, carbs: DraftField, basis: NutritionBasis = NutritionBasis.TOTAL_GRAMS) =
        MealRecord("meal-1", revision, MealKind.DRAFT, MealContent(carbs = carbs, basis = basis), null)

    @Test fun mealCarbsComeOnlyFromACurrentTotalGramsRevision() {
        val current = MealSelection.Reviewed(record(2, DraftField.Entered("45")), record(2, DraftField.Entered("45")))
        val carbs = TestCalculation.mealCarbs(current) as Input.Provided
        assertEquals("45", carbs.value.grams.text)
        assertEquals(Input.Unavailable("meal.selection.obsolete"), TestCalculation.mealCarbs(
            MealSelection.Reviewed(record(1, DraftField.Entered("45")), record(2, DraftField.Entered("50")))))
        assertEquals(Input.Unavailable("meal.basis.not_total_grams"), TestCalculation.mealCarbs(MealSelection.Reviewed(
            record(2, DraftField.Entered("45"), NutritionBasis.UNSPECIFIED), record(2, DraftField.Entered("45"), NutritionBasis.UNSPECIFIED))))
        assertEquals(Input.Unavailable("meal.carbs.missing"),
            TestCalculation.mealCarbs(MealSelection.Reviewed(record(2, DraftField.Missing), record(2, DraftField.Missing))))
        assertEquals(Input.Unavailable("meal.selection.missing"), TestCalculation.mealCarbs(MealSelection.Missing))
        val request = TestCalculation.request(at, state(), current, null, form.copy(carbsChoice = CarbsChoice.MEAL_SELECTION))
        assertEquals("45", (request.carbs as Input.Provided).value.grams.text)
    }

    @Test fun mealNutrientsComeFromTheSameRevisionAndAMissingOneIsNeverZero() {
        fun full(fiber: DraftField) = MealRecord("meal-1", 2, MealKind.DRAFT, MealContent(carbs = DraftField.Entered("60"),
            fat = DraftField.Entered("20"), protein = DraftField.Entered("30"), fiber = fiber,
            basis = NutritionBasis.TOTAL_GRAMS), null)
        val complete = MealSelection.Reviewed(full(DraftField.Entered("12")), full(DraftField.Entered("12")))
        val nutrition = TestCalculation.mealNutrition(complete)
        assertEquals(listOf("12", "20", "30"), listOf(nutrition.fiber, nutrition.fat, nutrition.protein)
            .map { (it as Input.Provided).value.text })
        val missing = MealSelection.Reviewed(full(DraftField.Missing), full(DraftField.Missing))
        assertEquals(Input.Unavailable("meal.fiber.missing"), TestCalculation.mealNutrition(missing).fiber)
        assertEquals(Input.Unavailable("meal.fat.invalid"), TestCalculation.mealNutrition(MealSelection.Reviewed(
            full(DraftField.Entered("1")).let { it.copy(content = it.content.copy(fat = DraftField.Entered("mucha"))) },
            full(DraftField.Entered("1")).let { it.copy(content = it.content.copy(fat = DraftField.Entered("mucha"))) })).fat)
        assertEquals(Input.Unavailable("meal.selection.missing"), TestCalculation.mealNutrition(MealSelection.Missing).protein)
        assertEquals(Input.Unavailable("meal.selection.obsolete"), TestCalculation.mealNutrition(
            MealSelection.Reviewed(record(1, DraftField.Entered("45")), record(2, DraftField.Entered("50")))).fiber)
        val mealForm = form.copy(carbsChoice = CarbsChoice.MEAL_SELECTION)
        assertEquals(nutrition, TestCalculation.request(at, state(), complete, null, mealForm).nutrition)
        // The typed nutrients of the manual form are not used with a meal selection.
        assertEquals(nutrition, TestCalculation.request(at, state(), complete, null, mealForm.copy(fiber = "99")).nutrition)
        assertEquals(nutrition, TestCalculation.dependencies(state(), complete, null, mealForm).mealNutrition)
        assertNull(TestCalculation.dependencies(state(), complete, null, form).mealNutrition)
    }

    @Test fun manualGlucoseKeepsItsEntryInstantNotTheCalculationTime() {
        val first = TestCalculation.request(at, state(), null, null, form)
        val later = TestCalculation.request(at + 300_000, state(), null, null, form)
        assertEquals(at - 60_000, (first.glucose as Input.Provided).value.recordedAtEpochMs)
        assertEquals(first.glucose, later.glucose)
        assertEquals(Input.Unavailable("glucose.manual.entry_time_unknown"),
            TestCalculation.request(at, state(), null, null, form.copy(glucoseEnteredAtEpochMs = null)).glucose)
    }

    /**
     * ADR 0082: a typed glucose that is not a number was meant to be given, so the meal is not dosed behind it. Only a
     * blank glucose is the absence of ADR 0039, which doses the meal with its visible notice.
     */
    @Test fun aTypedGlucoseThatIsNotANumberBlocksAndABlankOneStillDosesTheMeal() {
        for (typed in listOf("5O", "1.234,5", "abc")) {
            val result = TestCalculation.calculate(TestCalculation.request(at, state(), null, null, form.copy(glucoseMgDl = typed)))
            assertTrue(typed, result.total is StepOutcome.Blocked)
            assertEquals(typed, listOf("La glucosa no es un número válido"), TestCalculationText.blockedCauses(result))
            assertFalse(typed, Warnings.NO_GLUCOSE_NO_CORRECTION in result.warnings)
        }
        val blank = TestCalculation.calculate(TestCalculation.request(at, state(), null, null, form.copy(glucoseMgDl = " ")))
        assertEquals(6.0, (blank.total as StepOutcome.Computed).units, 0.0)
        assertTrue(Warnings.NO_GLUCOSE_NO_CORRECTION in blank.warnings)
        val noInstant = TestCalculation.calculate(TestCalculation.request(at, state(), null, null,
            form.copy(glucoseEnteredAtEpochMs = null)))
        assertEquals(listOf("No se sabe cuándo se escribió la glucosa: escríbela otra vez"),
            TestCalculationText.blockedCauses(noInstant))
    }

    /**
     * ADR 0082, owner decision of 2026-12-06: a typed glucose is used up to 10 minutes after it was typed, as a Dexcom
     * reading after its measurement. Later, or typed after the calculation instant, it is not a value: the meal is dosed
     * without a correction, with the visible notice, and a result computed while it was usable is discarded.
     */
    @Test fun aTypedGlucoseIsUsedForTenMinutesAndThenTheMealIsDosedWithoutCorrection() {
        val typedAt = at - 60_000
        assertEquals(600_000L, TestCalculation.MANUAL_GLUCOSE_MAX_AGE_MS)
        assertEquals(org.bolusai.dexcomg7.DexcomReadingValidity.MAX_AGE_MS, TestCalculation.MANUAL_GLUCOSE_MAX_AGE_MS)
        val atLimit = TestCalculation.calculate(TestCalculation.request(typedAt + 600_000, state(), null, null, form))
        assertEquals(8.0, (atLimit.total as StepOutcome.Computed).units, 0.0)
        for (instant in listOf(typedAt + 600_001, typedAt + 4 * 3_600_000L, typedAt - 1)) {
            val request = TestCalculation.request(instant, state(), null, null, form)
            assertEquals(Input.Unavailable("glucose.manual.expired"), request.glucose)
            val result = TestCalculation.calculate(request)
            assertEquals(6.0, (result.total as StepOutcome.Computed).units, 0.0)
            assertTrue(Warnings.NO_GLUCOSE_NO_CORRECTION in result.warnings)
        }
        // A low glucose typed long ago no longer stops the dose, and the result says the glucose was not checked.
        val oldLow = TestCalculation.calculate(TestCalculation.request(typedAt + 660_000, state(), null, null,
            form.copy(glucoseMgDl = "60")))
        assertTrue(Warnings.NO_GLUCOSE_NO_CORRECTION in oldLow.warnings)

        val model = TestCalculationModel()
        model.update(form)
        model.store(TestCalculation.calculate(TestCalculation.request(at, state(), null, null, form)), at,
            TestCalculation.dependencies(state(), null, null, form, atEpochMs = at))
        assertFalse(model.invalidateIfChanged(TestCalculation.dependencies(state(), null, null, form, atEpochMs = typedAt + 600_000)))
        assertTrue(model.invalidateIfChanged(TestCalculation.dependencies(state(), null, null, form, atEpochMs = typedAt + 600_001)))
        // A Dexcom glucose does not depend on what stayed typed.
        val dexcomForm = form.copy(glucoseChoice = GlucoseChoice.DEXCOM)
        assertNull(TestCalculation.dependencies(state(), null, reading(), dexcomForm, atEpochMs = at + 3_600_000).manualGlucoseUsable)
    }

    @Test fun aTypedGlucoseAlwaysShowsItsAgeAndSaysWhenItIsNoLongerUsed() {
        val typedAt = at - 60_000
        assertEquals("A mano · 190 mg/dL · hace 1 min", BolusLayout.glucoseSummary(form, at))
        assertEquals("A mano · 190 mg/dL · ahora mismo", BolusLayout.glucoseSummary(form, typedAt + 59_000))
        assertEquals("A mano · 190 mg/dL · hace 10 min", BolusLayout.glucoseSummary(form, typedAt + 600_000))
        assertNull(BolusLayout.glucoseExpiredHelp(form, typedAt + 600_000))
        assertEquals("A mano · 190 mg/dL · caducada · hace 11 min", BolusLayout.glucoseSummary(form, typedAt + 660_000))
        assertEquals("A mano · 190 mg/dL · caducada · hace 3 h 5 min", BolusLayout.glucoseSummary(form, typedAt + 185 * 60_000L))
        assertEquals("A mano · 190 mg/dL · caducada · hace 2 h", BolusLayout.glucoseSummary(form, typedAt + 120 * 60_000L))
        assertEquals("Escrita hace 11 min: una glucosa escrita a mano vale 10 minutos y esta ya no se usa. Escríbela otra vez.",
            BolusLayout.glucoseExpiredHelp(form, typedAt + 660_000))
        assertEquals("A mano · 190 mg/dL · caducada · con hora posterior a la actual", BolusLayout.glucoseSummary(form, typedAt - 5))
        assertEquals("A mano · en blanco", BolusLayout.glucoseSummary(form.copy(glucoseMgDl = ""), at))
        assertNull(BolusLayout.glucoseExpiredHelp(form.copy(glucoseMgDl = ""), at + 3_600_000))
        assertEquals("Dexcom", BolusLayout.glucoseSummary(form.copy(glucoseChoice = GlucoseChoice.DEXCOM), at + 3_600_000))
    }

    /**
     * ADR 0082: once the dose is noted nothing typed for it stays. A glucose or an IOB typed for breakfast is not there
     * at lunch, and Bolo goes back to the Dexcom reading and the dose ledger even if the person had typed them by hand.
     */
    @Test fun notingTheDoseEmptiesTheFormAndBoloPreselectsItsSourcesAgain() {
        val model = TestCalculationModel()
        model.update(form.copy(glucoseChoice = GlucoseChoice.MANUAL, exercisePlanned = true,
            exerciseMinutes = "30", mealTimeDeclared = true, mealTime = "14:00", ketones = "1.8", dual = true))
        model.store(TestCalculation.calculate(TestCalculation.request(at, state(), null, null, model.form)), at,
            TestCalculation.dependencies(state(), null, null, model.form))
        // While the typed values are there, Bolo keeps the person's manual choice.
        model.preselect(dexcomCurrent = true, mealSelected = false)
        assertEquals(GlucoseChoice.MANUAL, model.form.glucoseChoice)
        assertEquals("0", model.form.iobUnits)

        model.startOver()
        assertEquals(TestCalculationForm(), model.form)
        assertNull(model.result)
        assertNull(model.request)
        assertFalse(model.invalidated)
        model.preselect(dexcomCurrent = true, mealSelected = false)
        assertEquals(GlucoseChoice.DEXCOM, model.form.glucoseChoice)
        assertEquals("", model.form.glucoseMgDl)
        assertEquals("", model.form.iobUnits)
    }

    @Test fun dexcomProvenanceAndTransmitterEnterTheFingerprint() {
        val dexcomForm = form.copy(glucoseChoice = GlucoseChoice.DEXCOM)
        val base = TestCalculation.calculate(TestCalculation.request(at, state(), null, reading(), dexcomForm))
        val otherSet = reading().copy(provenance = ApprovedPermissionSet("adr0023-i2b-2026-10-12", "d".repeat(64)))
        val otherTx = reading().copy(transmitterShort = "ffff0000")
        listOf(otherSet, otherTx).forEach {
            assertTrue(base.inputFingerprintSha256 != TestCalculation.calculate(
                TestCalculation.request(at, state(), null, it, dexcomForm)).inputFingerprintSha256)
        }
    }

    @Test fun aNewReadingMealOrProfileDiscardsTheResultButAnUnusedSourceDoesNot() {
        val dexcomForm = form.copy(glucoseChoice = GlucoseChoice.DEXCOM)
        val model = TestCalculationModel()
        model.update(dexcomForm)
        model.store(TestCalculation.calculate(TestCalculation.request(at, state(), null, reading(), dexcomForm)), at,
            TestCalculation.dependencies(state(), null, reading(), dexcomForm))
        // Reloading the same reading only changes the elapsed time: the result stays.
        model.invalidateIfChanged(TestCalculation.dependencies(state(), null, reading().copy(ageMs = 121_000), dexcomForm))
        assertTrue(model.result != null)
        // The meal selection is not used by this form.
        model.invalidateIfChanged(TestCalculation.dependencies(state(), MealSelection.Missing, reading(), dexcomForm))
        assertTrue(model.result != null)
        model.invalidateIfChanged(TestCalculation.dependencies(state(), null, reading(value = 191), dexcomForm))
        assertNull(model.result)
        assertTrue(model.invalidated)
        model.store(TestCalculation.calculate(TestCalculation.request(at, state(), null, reading(), dexcomForm)), at,
            TestCalculation.dependencies(state(), null, reading(), dexcomForm))
        model.invalidateIfChanged(TestCalculation.dependencies(state(confirmed = false), null, reading(), dexcomForm))
        assertNull(model.result)
    }

    /** Ratio 20 g/U until 11:00 and 10 g/U from then on; `at` is 10:30 in the zone of the profile. */
    private fun twoRatios(): ProfileGateState = content().let { base ->
        state(content = base.copy(schedules = base.schedules.map {
            if (it.parameter != ProfileParameter.CARB_RATIO) it else ParameterSchedule(it.parameter, listOf(
                org.bolusai.profile.TimeSegment(0, 660, value("20")), org.bolusai.profile.TimeSegment(660, 1440, value("10"))))
        }))
    }

    /**
     * ADR 0066, owner report 2026-12-05: a bolus calculated before the hour of the meal's ratio segment. Declaring the
     * hour of the meal chooses the segments of that hour; the IOB, the glucose and the instant stay those of now.
     */
    @Test fun aDeclaredMealHourChoosesTheSegmentsOfThatHour() {
        val profile = twoRatios()
        val now = TestCalculation.request(at, profile, null, null, form)
        assertEquals(Input.Provided(630), now.localMinuteOfDay)
        // 60 g at 20 g/U = 3 U, plus the correction (190 - 110) / 40 = 2 U.
        assertEquals(5.0, (TestCalculation.calculate(now).total as StepOutcome.Computed).units, 0.0)
        val declared = form.copy(mealTimeDeclared = true, mealTime = "11:00")
        val later = TestCalculation.request(at, profile, null, null, declared)
        assertEquals(Input.Provided(660), later.localMinuteOfDay)
        assertEquals(at, later.calculationAtEpochMs)
        assertEquals(now.glucose, later.glucose)
        assertEquals(now.iob, later.iob)
        // 60 g at 10 g/U = 6 U, plus the same correction.
        val result = TestCalculation.calculate(later)
        assertEquals(8.0, (result.total as StepOutcome.Computed).units, 0.0)
        assertFalse(result.usableForTreatment)
        assertTrue(TestCalculation.calculate(now).inputFingerprintSha256 != result.inputFingerprintSha256)
        // The text typed while «Ahora» is chosen is not used.
        assertEquals(Input.Provided(630),
            TestCalculation.request(at, profile, null, null, form.copy(mealTime = "11:00")).localMinuteOfDay)
        assertEquals(0 to 660, TestCalculation.ratioSegment(TestCalculation.profile(profile), now.localMinuteOfDay))
        assertEquals(660 to 1440, TestCalculation.ratioSegment(TestCalculation.profile(profile), later.localMinuteOfDay))
        assertEquals("Franja del ratio: 11:00–24:00", org.bolusai.next.ui.BolusLayout.ratioSegmentLine(660 to 1440))
        assertEquals("11:00", org.bolusai.next.ui.BolusLayout.mealTimeSummary(declared))
        assertEquals("Ahora", org.bolusai.next.ui.BolusLayout.mealTimeSummary(form))
    }

    /** ADR 0066: a declared hour that is blank or not an hour blocks the segments; it never becomes the current hour. */
    @Test fun aBlankOrUnreadableDeclaredHourBlocksAndNeverFallsBackToNow() {
        val profile = twoRatios()
        mapOf("" to "meal_time.missing", "  " to "meal_time.missing", "24:00" to "meal_time.invalid",
            "9" to "meal_time.invalid", "09:60" to "meal_time.invalid", "nueve" to "meal_time.invalid",
            "9.30" to "meal_time.invalid").forEach { (typed, cause) ->
            val request = TestCalculation.request(at, profile, null, null, form.copy(mealTimeDeclared = true, mealTime = typed))
            assertEquals(typed, Input.Unavailable(cause), request.localMinuteOfDay)
            val result = TestCalculation.calculate(request)
            assertTrue(typed, result.total is StepOutcome.Blocked)
            assertTrue(typed, TestCalculationText.blockedCauses(result).any { "hora de la comida" in it.lowercase() })
        }
        assertEquals(0, TestCalculation.declaredMinute("0:00"))
        assertEquals(545, TestCalculation.declaredMinute(" 9:05 "))
        assertEquals(1439, TestCalculation.declaredMinute("23:59"))
        assertNull(TestCalculation.ratioSegment(TestCalculation.profile(profile), Input.Unavailable("meal_time.missing")))
        // A declared hour needs no zone: it is a wall-clock hour typed by the person.
        assertEquals(Input.Provided(660), TestCalculation.segmentMinute(null, at,
            form.copy(mealTimeDeclared = true, mealTime = "11:00")))
    }

    /**
     * Owner report 2026-12-05: a bolus calculated before the hour of its ratio segment, and the segment then moved in
     * Ajustes. The stored result is discarded and the model says so, so Bolo calculates again; the result it then
     * stores is marked as recalculated until the user changes the form.
     */
    @Test fun aChangedRatioScheduleDiscardsTheResultAndTheRecalculationIsMarked() {
        val before = state()
        val snapshot = (TestCalculation.profile(before) as Input.Provided).value
        val ratio = snapshot.carbRatio
        val model = TestCalculationModel()
        model.update(form)
        val first = TestCalculation.calculate(TestCalculation.request(at, before, null, null, form))
        model.store(first, at, TestCalculation.dependencies(before, null, null, form))
        assertFalse(model.invalidateIfChanged(TestCalculation.dependencies(before, null, null, form)))
        val moved = TestCalculationDependencies(Input.Provided(snapshot.copy(version = snapshot.version + 1,
            carbRatio = ratio.map { it.copy(value = Input.Provided(Quantity("5"))) })), null, null, null,
            TestCalculation.dependencies(before, null, null, form).doses)
        assertTrue(model.invalidateIfChanged(moved))
        assertNull(model.result)
        assertFalse(model.recalculated)
        model.store(first, at, moved, recalculated = true)
        assertTrue(model.recalculated)
        // Typing in the form is the user's own change: the notice of an automatic recalculation goes away.
        model.update(form.copy(iobUnits = "1"))
        assertFalse(model.recalculated)
    }

    /**
     * ADR 0034: when the selected meal is saved again, its pinned revision stays stored while pinned and the selection
     * reads as obsolete. The calculation computed from it is discarded; it never moves to the new revision by itself.
     */
    @Test fun aSelectedMealWhoseRevisionIsReplacedDiscardsTheResultAndIsNeverRepointed() {
        val mealForm = form.copy(carbsChoice = CarbsChoice.MEAL_SELECTION)
        val pinned = record(1, DraftField.Entered("45"))
        val current = MealSelection.Reviewed(pinned, pinned)
        val replaced = MealSelection.Reviewed(pinned, record(2, DraftField.Entered("50")))
        val model = TestCalculationModel()
        model.update(mealForm)
        model.store(TestCalculation.calculate(TestCalculation.request(at, state(), current, null, mealForm)), at,
            TestCalculation.dependencies(state(), current, null, mealForm))
        model.invalidateIfChanged(TestCalculation.dependencies(state(), current, null, mealForm))
        assertTrue(model.result != null)
        model.invalidateIfChanged(TestCalculation.dependencies(state(), replaced, null, mealForm))
        assertNull(model.result)
        assertTrue(model.invalidated)
        assertEquals(Input.Unavailable("meal.selection.obsolete"),
            TestCalculation.request(at, state(), replaced, null, mealForm).carbs)
    }

    @Test fun anotherLimitInTheProfileDiscardsTheResultAndChangesTheFingerprint() {
        val model = TestCalculationModel()
        model.update(form)
        val base = TestCalculation.calculate(TestCalculation.request(at, state(), null, null, form))
        model.store(base, at, TestCalculation.dependencies(state(), null, null, form))
        model.invalidateIfChanged(TestCalculation.dependencies(state(), null, null, form))
        assertTrue(model.result != null)
        listOf(content(roundStep = "0.5"), content(maxBolus = "14"), content(maxCorrection = null), content(schema = 1))
            .forEach { changed ->
                val other = state(content = changed)
                assertTrue(base.inputFingerprintSha256 != TestCalculation.calculate(
                    TestCalculation.request(at, other, null, null, form)).inputFingerprintSha256)
                model.store(base, at, TestCalculation.dependencies(state(), null, null, form))
                model.invalidateIfChanged(TestCalculation.dependencies(other, null, null, form))
                assertNull(model.result)
                assertTrue(model.invalidated)
            }
    }

    @Test fun changingTheFormDiscardsTheResult() {
        val model = TestCalculationModel()
        model.update(form)
        model.store(TestCalculation.calculate(TestCalculation.request(at, state(), null, null, form)), at,
            TestCalculation.dependencies(state(), null, null, form))
        model.update(form)
        assertTrue(model.result != null)
        model.update(form.copy(iobUnits = "1"))
        assertNull(model.result)
        assertTrue(model.invalidated)
    }

    @Test fun theScreenListsRealWarningsAndNotThePendingPolicyOnes() {
        // Owner decision 2026-11-28 (ADR 0024): the engine keeps every warning; the screen omits the policy ones.
        val result = TestCalculation.calculate(TestCalculation.request(at, state(), null, null, form))
        assertTrue(Warnings.TEST_ONLY in result.warnings)
        val shown = TestCalculationText.shownWarnings(result.warnings + Warnings.BELOW_HYPO_STOP + "unknown.code")
        listOf(Warnings.TEST_ONLY, Warnings.RULES_NOT_APPROVED, Warnings.FRESHNESS_NOT_APPROVED,
            Warnings.MEASUREMENT_TIME_UNVERIFIED, Warnings.DEXCOM_NOT_ATTRIBUTED).forEach { assertFalse(it, it in shown) }
        assertTrue(Warnings.MANUAL_IOB in shown)
        assertTrue(Warnings.BELOW_HYPO_STOP in shown)
        assertTrue("unknown.code" in shown)
    }

    @Test fun displayFormattingIsNotAClinicalRounding() {
        assertEquals("2,2", TestCalculationText.units(2.2000000000000002))
        assertEquals("3,364", TestCalculationText.units(3.3636363636363638))
        assertEquals("0", TestCalculationText.units(0.0))
    }

    /** ADR 0053: the alerts read the IOB the test calculation computed; a blocked one is unknown, never zero. */
    @Test fun theAlertsGetTheComputedIobOrItsCause() {
        fun result(outcome: IobOutcome) = org.bolusai.engine.iob.IobResult("e", "r", "s", 0, "f", outcome, emptyList())
        assertEquals(org.bolusai.engine.alerts.AlertIob.Known(1.25),
            TestCalculation.alertIob(result(IobOutcome.Computed(1.25, emptyList(), 240.0, 0))))
        assertEquals(org.bolusai.engine.alerts.AlertIob.Unknown("iob.history.insufficient_window"),
            TestCalculation.alertIob(result(IobOutcome.Blocked(listOf("iob.history.insufficient_window", "other")))))
    }

    private fun mfp(revision: Long, carbs: String, fat: String = "0", protein: String = "0", fiber: String = "0") =
        MealRecord("mfp:2026-12-05:almuerzo", revision, MealKind.DRAFT, MealContent(carbs = DraftField.Entered(carbs),
            fat = DraftField.Entered(fat), protein = DraftField.Entered(protein), fiber = DraftField.Entered(fiber),
            basis = NutritionBasis.TOTAL_GRAMS), null)

    private fun selected(record: MealRecord) = MealSelection.Reviewed(record, record)

    private fun ledger(vararg doses: org.bolusai.insulin.DoseEvent.Dose) = org.bolusai.insulin.LedgerRead.Available(
        org.bolusai.insulin.LedgerState(at - 86_400_000, doses.toList(), emptyList()))

    /**
     * ADR 0064, end to end through the single engine: 60 g at ratio 10 and a correction of 2 U give 8 U. The dose noted
     * for the meal covers it; when the meal grows to 90 g, Bolo doses the 30 g that are new.
     */
    @Test fun anImportedMealThatGrowsAfterItsBolusIsDosedOnlyForWhatIsNew() {
        val mealForm = form.copy(carbsChoice = CarbsChoice.MEAL_SELECTION)
        val first = selected(mfp(1, "60"))
        val empty = ledger()
        val request = TestCalculation.request(at, state(), first, null, mealForm, empty)
        val result = TestCalculation.calculate(request)
        assertEquals(8.0, (result.total as StepOutcome.Computed).units, 1e-9)
        val coverage = TestCalculation.dependencies(state(), first, null, mealForm, empty).coverage
            as org.bolusai.next.application.MealCoverageState.Known
        assertEquals(0, coverage.doses)
        val link = org.bolusai.next.application.MealCoverage.link(coverage, request, result, 8.0)!!
        fun dose(id: String, units: String) = org.bolusai.insulin.DoseEvent.Dose(id, at, "test/synthetic", units,
            org.bolusai.insulin.DoseOrigin.USER_NOTE, null, calculatedUnitsText = "8", meal = link)

        val grown = selected(mfp(2, "90"))
        val full = TestCalculation.request(at, state(), grown, null, mealForm, ledger(dose("d1", "8")))
        assertEquals("30", (full.carbs as Input.Provided).value.grams.text)
        // (30 / 10) + 2 = 5 U: only the new grams and the correction of now.
        assertEquals(5.0, (TestCalculation.calculate(full).total as StepOutcome.Computed).units, 1e-9)

        // 5 U given of 8: the food part was 6 U, so 5/6 of the 60 g are covered (50 g) and 40 g are new.
        val partial = TestCalculation.request(at, state(), grown, null, mealForm, ledger(dose("d1", "5")))
        assertEquals("40", (partial.carbs as Input.Provided).value.grams.text)

        // The same meal again: nothing new, and the stored result is no longer current once a dose is noted.
        val same = TestCalculation.request(at, state(), selected(mfp(1, "60")), null, mealForm, ledger(dose("d1", "8")))
        assertEquals("0", (same.carbs as Input.Provided).value.grams.text)
        assertFalse(TestCalculation.dependencies(state(), first, null, mealForm, empty) ==
            TestCalculation.dependencies(state(), first, null, mealForm, ledger(dose("d1", "8"))))
    }

    /** ADR 0064: a coverage that cannot be known blocks the meal with its cause; it is never zero covered. */
    @Test fun anUnknownCoverageBlocksTheImportedMealWithItsCause() {
        val mealForm = form.copy(carbsChoice = CarbsChoice.MEAL_SELECTION)
        val meal = selected(mfp(1, "60"))
        assertEquals(Input.Unavailable("meal_coverage.history.read_pending"),
            TestCalculation.request(at, state(), meal, null, mealForm, null).carbs)
        val failed = org.bolusai.insulin.LedgerRead.Failed("dose_ledger.corrupt")
        val request = TestCalculation.request(at, state(), meal, null, mealForm, failed)
        assertEquals(Input.Unavailable("meal_coverage.history.unreadable"), request.carbs)
        assertEquals(Input.Unavailable("meal_coverage.history.unreadable"), request.nutrition.fat)
        assertTrue(TestCalculation.calculate(request).total is StepOutcome.Blocked)
        // A meal that is not imported keeps its amounts as they are, whatever the ledger says.
        val local = selected(record(2, DraftField.Entered("45")))
        assertEquals("45", (TestCalculation.request(at, state(), local, null, mealForm, failed).carbs as Input.Provided)
            .value.grams.text)
        assertTrue(TestCalculationText.cause("meal_coverage.history.unreadable").startsWith("No se pueden leer"))
    }
}
