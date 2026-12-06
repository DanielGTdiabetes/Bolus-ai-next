package org.bolusai.next

import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.next.application.CalculationAudit
import org.bolusai.next.application.EntryChecks
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.TestCalculationForm
import org.bolusai.next.ui.BolusLayout
import org.bolusai.next.ui.EntryCheckText
import org.bolusai.next.ui.TestCalculationModel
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR 0088, owner decision of 2026-12-06 («Glucosa y dosis»): a typed glucose outside 40–400 mg/dL and a total above
 * 12 U are asked about; the answer never changes the request, the engine, the total or its fingerprint. Synthetic
 * profile only: ratio 10 g/U, sensitivity 40, target 110, step 0,1 U, maximum 15 U.
 */
class EntryChecksTest {
    /** 2026-10-12T08:30:00Z. */
    private val at = 1_791_793_800_000L

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    private fun profile(unit: GlucoseUnit = GlucoseUnit.MG_DL): ProfileGateState {
        val content = ProfileContent(2, Setting.Declared(unit), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
                ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("40")),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))),
            mapOf(ProfileLimit.ROUND_STEP to entered("0.1"), ProfileLimit.MAX_BOLUS to entered("15"),
                ProfileLimit.MAX_CORRECTION to entered("5")))
            .withLimit(ProfileLimit.MAX_IOB, entered("0")).withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, entered("0"))
        val version = ProfileVersion(1, content, ProfileCodec.sha256(content), ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = listOf(ConfirmationEvent(1, OperationId("00000000-0000-4000-8000-000000000001"),
            ConfirmationEventKind.CONFIRM, ConfirmationContract.CURRENT, 1, version.contentSha256, null, 0, 2L, "test/synthetic"))
        return ProfileGateState.of((ProfileRecord.validate(listOf(version), events) as ProfileRecordRead.Loaded).record,
            TimeZoneRules { true })
    }

    /** No carbohydrates and a glucose at target unless a test says otherwise; the IOB is a typed 0 (no ledger). */
    private fun form(glucose: String = "110", carbs: String = "0") = TestCalculationForm(carbs = carbs, glucoseMgDl = glucose,
        glucoseEnteredAtEpochMs = at - 60_000, iobUnits = "0")

    private fun request(form: TestCalculationForm, profile: ProfileGateState = profile()) =
        TestCalculation.request(at, profile, null, null, form)

    @Test fun aTypedGlucoseOutside40To400IsAskedAboutAndTheLimitsThemselvesAreNot() {
        assertEquals(EntryChecks.Question.Glucose("39", at - 60_000), EntryChecks.glucoseQuestion(request(form("39"))))
        assertNull(EntryChecks.glucoseQuestion(request(form("40"))))
        assertNull(EntryChecks.glucoseQuestion(request(form("400"))))
        assertEquals(EntryChecks.Question.Glucose("401", at - 60_000), EntryChecks.glucoseQuestion(request(form("401"))))
        // Decimals are compared as written, never rounded into the range.
        assertEquals("39.9", EntryChecks.glucoseQuestion(request(form("39,9")))?.valueText)
        assertEquals("400.1", EntryChecks.glucoseQuestion(request(form("400.1")))?.valueText)
        assertEquals("Has escrito 39 mg/dL. El sensor mide de 40 a 400 mg/dL. ¿Es correcto?",
            EntryCheckText.question(EntryChecks.Question.Glucose("39", at)))
    }

    /** A glucose that is not a number is not a question: it still blocks, as before (ADR 0082). */
    @Test fun aGlucoseThatIsNotANumberStillBlocksAndIsNotAsked() {
        val request = request(form("abc"))
        assertEquals(Input.Unavailable("glucose.manual.invalid"), request.glucose)
        assertNull(EntryChecks.glucoseQuestion(request))
        assertTrue(TestCalculation.calculate(request).total is StepOutcome.Blocked)
    }

    @Test fun dexcomAnExpiredTypedGlucoseAndAnotherUnitAskNothing() {
        // A Dexcom value of 39 mg/dL as the request carries it (the reading itself is not read here).
        val typed = request(form("35"))
        val sensor = typed.copy(glucose = Input.Provided((typed.glucose as Input.Provided).value.copy(
            value = org.bolusai.engine.candidate.Quantity("39"),
            origin = org.bolusai.engine.candidate.GlucoseOrigin.DEXCOM_PERMISSION_SET, sourceReference = "synthetic")))
        assertNull(EntryChecks.glucoseQuestion(sensor))
        // Typed more than 10 minutes ago: the request does not use it, so there is nothing to confirm.
        assertNull(EntryChecks.glucoseQuestion(request(form("35").copy(glucoseEnteredAtEpochMs = at - 11 * 60_000))))
        // ADR 0088, «Pendiente»: the range is in mg/dL and is never converted to another unit.
        assertNull(EntryChecks.glucoseQuestion(request(form("35"), profile(GlucoseUnit.MMOL_L))))
    }

    @Test fun aTotalAbove12UIsAskedAboutAnd12UIsNot() {
        // 120 g / 10 = 12,0 U; 125 g / 10 = 12,5 U; glucose at target, no correction.
        val twelve = request(form(carbs = "120"))
        val twelveResult = TestCalculation.calculate(twelve)
        assertEquals(12.0, (twelveResult.total as StepOutcome.Computed).units, 0.0)
        assertNull(EntryChecks.doseQuestion(twelve, twelveResult))
        val more = request(form(carbs = "125"))
        val moreResult = TestCalculation.calculate(more)
        assertEquals(12.5, (moreResult.total as StepOutcome.Computed).units, 0.0)
        val question = EntryChecks.doseQuestion(more, moreResult)!!
        assertEquals(EntryChecks.Question.Dose(12.5, moreResult.inputFingerprintSha256, at, "125", "110", "mg/dL"), question)
        assertEquals("La dosis calculada es de 12,5 U, más de 12 U. Hidratos: 125 g · Glucosa: 110 mg/dL. ¿Es correcto?",
            EntryCheckText.question(question))
        // A blocked total cannot be noted: nothing to ask.
        val blocked = request(form(carbs = "125").copy(iobUnits = "x"))
        assertNull(EntryChecks.doseQuestion(blocked, TestCalculation.calculate(blocked)))
    }

    @Test fun bothQuestionsAreAskedGlucoseFirst() {
        // 125 g and 401 mg/dL: well above 12 U (the profile maximum leaves 15 U).
        val request = request(form("401", "125"))
        val result = TestCalculation.calculate(request)
        assertEquals(listOf(EntryChecks.Question.Glucose::class, EntryChecks.Question.Dose::class),
            EntryChecks.questions(request, result).map { it::class })
    }

    /** The check never touches the calculation: same request, fingerprint and audit record when nothing is declared. */
    @Test fun withoutAConfirmationTheRecordIsTheOneOfBeforeByteForByte() {
        val request = request(form("401", "125"))
        val result = TestCalculation.calculate(request)
        val before = CalculationAudit.record(request, result, null, null)
        assertEquals(before, CalculationAudit.record(request, result, null, null, declared = EntryChecks.Declared()))
        assertTrue(before.resultText.startsWith("codec=${CalculationAudit.RESULT_CODEC}\n"))
        assertFalse(before.resultText.contains("entry."))
        // A confirmation only adds its block at the end: everything before it is the same text.
        val questions = EntryChecks.questions(request, result)
        val after = CalculationAudit.record(request, result, null, null, declared = EntryChecks.Declared(questions))
        assertEquals(before.inputSha256, after.inputSha256)
        assertEquals(before.requestText, after.requestText)
        assertEquals(before.resultText.substringAfter('\n'), after.resultText.substringAfter('\n').substringBefore("entry.rule_set="))
        assertTrue(after.resultText.startsWith("codec=${CalculationAudit.RESULT_CODEC_ENTRY}\n"))
        assertTrue(after.resultText.endsWith(
            "entry.rule_set=next-entry-checks/v1\nentry.validation=candidate_owner_decision_2026_12_06\n" +
                "entry.declared=entry.glucose.outside_sensor_range.confirmed:value=401;unit=mg/dL;range=40-400;" +
                "entered_at_ms=${at - 60_000}\n" +
                "entry.declared=entry.dose.above_threshold.confirmed:total_u=${(result.total as StepOutcome.Computed).units};" +
                "above_u=12;carbs_g=125;glucose=401 mg/dL\n"))
        // A confirmation of another calculation is never recorded with this one.
        val other = TestCalculation.calculate(request(form("401", "130")))
        val foreign = EntryChecks.doseQuestion(request(form("401", "130")), other)!!
        assertEquals(CalculationAudit.ENTRY_MISMATCH, runCatching {
            CalculationAudit.record(request, result, null, null, declared = EntryChecks.Declared(listOf(foreign)))
        }.exceptionOrNull()?.message)
    }

    private fun stored(model: TestCalculationModel, form: TestCalculationForm, recalculated: Boolean = false,
                       atEpochMs: Long = at) {
        val request = TestCalculation.request(atEpochMs, profile(), null, null, form)
        model.store(TestCalculation.calculate(request), atEpochMs,
            TestCalculation.dependencies(profile(), null, null, form, atEpochMs = atEpochMs), request = request,
            recalculated = recalculated)
    }

    @Test fun yesConfirmsThatExactQuestionAndTheResultCarriesIt() {
        val model = TestCalculationModel()
        model.update(form("401", "125"))
        stored(model, model.form)
        val glucose = model.pendingQuestion() as EntryChecks.Question.Glucose
        assertEquals("401", glucose.valueText)
        assertTrue(model.confirm(glucose))
        // The glucose answered, the dose is asked next; answering a question that is no longer pending does nothing.
        val dose = model.pendingQuestion() as EntryChecks.Question.Dose
        assertFalse(model.confirm(glucose))
        assertTrue(model.confirm(dose))
        assertNull(model.pendingQuestion())
        assertEquals(listOf(glucose, dose), model.declared().confirmed)
        assertEquals(listOf("Glucosa de 401 mg/dL confirmada como correcta (entry.glucose.outside_sensor_range.confirmed)",
            "Dosis de ${org.bolusai.next.ui.TestCalculationText.units(dose.totalUnits)} U confirmada como correcta " +
                "(entry.dose.above_threshold.confirmed)"), EntryCheckText.declaredLines(model.declared()))
    }

    @Test fun anotherValueOrARecalculationAsksAgain() {
        val model = TestCalculationModel()
        model.update(form("35"))
        stored(model, model.form)
        assertTrue(model.confirm(model.pendingQuestion()!!))
        assertNull(model.pendingQuestion())
        // Bolo calculates again by itself (its tick, a new dose…): the new result is asked about again.
        stored(model, model.form, recalculated = true, atEpochMs = at + 30_000)
        assertTrue(model.pendingQuestion() is EntryChecks.Question.Glucose)
        assertTrue(model.confirm(model.pendingQuestion()!!))
        // Another value in the form drops the result and its confirmations.
        model.update(form("34"))
        assertNull(model.result)
        assertNull(model.pendingQuestion())
        stored(model, model.form)
        assertEquals("34", (model.pendingQuestion() as EntryChecks.Question.Glucose).valueText)
        assertTrue(model.declared().confirmed.isEmpty())
        // A result that is no longer current is dropped with its confirmations.
        assertTrue(model.confirm(model.pendingQuestion()!!))
        assertTrue(model.invalidateIfChanged(TestCalculation.dependencies(profile(GlucoseUnit.MMOL_L), null, null, model.form)))
        assertTrue(model.declared().isEmpty)
    }

    /** A paint of Bolo's tick reads the same pending question: it is never closed nor answered by a repaint. */
    @Test fun aRepaintKeepsTheOpenQuestion() {
        val model = TestCalculationModel()
        model.update(form("35"))
        stored(model, model.form)
        val question = model.pendingQuestion()
        assertFalse(model.invalidateIfChanged(TestCalculation.dependencies(profile(), null, null, model.form, atEpochMs = at)))
        assertEquals(question, model.pendingQuestion())
    }

    /**
     * ADR 0084 with 0088: Bolo's tick, as MainActivity builds it, repaints with a question pending and after the answer;
     * it never returns without painting nor answers anything (device failure of 2026-12-06 analysed: the tick itself
     * always answers; only an activity that is not in the foreground makes MainActivity skip it).
     */
    @Test fun bolosTickRepaintsWithAQuestionPendingAndAfterTheAnswer() {
        val model = TestCalculationModel()
        model.update(form("35"))
        stored(model, model.form)
        var painted = 0
        val refresh = org.bolusai.next.ui.BolusRefresh(model, { at + 30_000 },
            { TestCalculation.dependencies(profile(), null, null, model.form, atEpochMs = it) }, { false },
            reread = {}, recalculate = { error("nothing changed") }, repaint = { painted++ })
        val question = model.pendingQuestion()
        assertEquals(org.bolusai.next.ui.BolusRefresh.Tick.REPAINTED, refresh.tick())
        assertEquals(question, model.pendingQuestion())
        assertTrue(model.confirm(question!!))
        assertEquals(org.bolusai.next.ui.BolusRefresh.Tick.REPAINTED, refresh.tick())
        assertNull(model.pendingQuestion())
        assertEquals(listOf(question), model.declared().confirmed)
        assertEquals(2, painted)
    }

    @Test fun correctDropsTheResultAndOpensTheCardToLookAt() {
        val model = TestCalculationModel()
        model.update(form("401", "125"))
        stored(model, model.form)
        val glucose = model.pendingQuestion()!!
        assertTrue(model.correct(glucose))
        assertNull(model.result)
        assertNull(model.pendingQuestion())
        assertEquals(true, model.folds[BolusLayout.GLUCOSE])
        assertEquals("401", model.form.glucoseMgDl)
        assertFalse(model.correct(glucose))

        stored(model, model.form)
        assertTrue(model.confirm(model.pendingQuestion()!!))
        val dose = model.pendingQuestion() as EntryChecks.Question.Dose
        assertTrue(model.correct(dose))
        assertNull(model.result)
        assertEquals(true, model.folds[BolusLayout.CARBS])
        assertTrue(model.declared().isEmpty)
    }

    /**
     * ADR 0089 with 0088: answering never touches the delivery. A choice the person made stays theirs after «Corregir»
     * and «Sí, es correcto»; without one, the form keeps no choice and Bolo preselects as before.
     */
    @Test fun theAnswersLeaveTheDeliveryChoiceAlone() {
        listOf(true, false, null).forEach { choice ->
            val model = TestCalculationModel()
            model.update(form("401", "125").copy(dual = choice))
            stored(model, model.form)
            assertTrue(model.correct(model.pendingQuestion()!!))
            assertEquals(choice, model.form.dual)
            stored(model, model.form)
            assertTrue(model.confirm(model.pendingQuestion()!!))
            assertTrue(model.correct(model.pendingQuestion()!!))
            assertEquals(choice, model.form.dual)
            stored(model, model.form)
            assertTrue(model.confirm(model.pendingQuestion()!!))
            assertTrue(model.confirm(model.pendingQuestion()!!))
            assertEquals(choice, model.form.dual)
            assertEquals(TestCalculation.dual(profile(), form("401", "125").copy(dual = choice), null, null),
                TestCalculation.dual(profile(), model.form, null, null))
        }
    }

    @Test fun theAnswersAreTheTwoOfThePlan() {
        assertEquals("Sí, es correcto", EntryCheckText.YES)
        assertEquals("Corregir", EntryCheckText.FIX)
        assertEquals("¿Es correcta la glucosa?", EntryCheckText.title(EntryChecks.Question.Glucose("35", at)))
        assertEquals("¿Es correcta esta dosis?", EntryCheckText.title(EntryChecks.Question.Dose(12.5, "x", at, null, null, null)))
        assertEquals("La dosis calculada es de 12,5 U, más de 12 U. Hidratos: sin dato · Glucosa: sin glucosa. ¿Es correcto?",
            EntryCheckText.question(EntryChecks.Question.Dose(12.5, "x", at, null, null, null)))
    }
}
