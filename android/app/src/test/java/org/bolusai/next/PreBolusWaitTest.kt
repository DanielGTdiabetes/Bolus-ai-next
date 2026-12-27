package org.bolusai.next

import org.bolusai.dexcomg7.ApprovedPermissionSet
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.engine.candidate.GlucoseUnitCode
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.engine.prebolus.PreBolusCodes
import org.bolusai.engine.prebolus.PreBolusOutcome
import org.bolusai.next.application.CalculationAudit
import org.bolusai.next.application.GlucoseChoice
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.TestCalculationForm
import org.bolusai.next.ui.TestCalculationModel
import org.bolusai.next.ui.TestCalculationText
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

/** ADR 0069: the pre-bolus wait notice in Bolo, from declared settings only. Synthetic profile and readings. */
class PreBolusWaitTest {
    /** 2026-10-12T08:30:00Z is 10:30 in Europe/Madrid (CEST). */
    private val at = 1_791_793_800_000L

    private fun value(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    private fun content(schema: Int = 8, wait: String? = "15", low: String? = "90", maxAge: String? = "20"): ProfileContent {
        var content = ProfileContent(schema, Setting.Declared(GlucoseUnit.MG_DL), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, value("10")),
                ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, value("40")),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, value("110"))))
        for ((limit, text) in listOf(ProfileLimit.ROUND_STEP to "0.1", ProfileLimit.MAX_BOLUS to "15",
            ProfileLimit.MAX_CORRECTION to "5", ProfileLimit.MAX_IOB to "0", ProfileLimit.MIN_BOLUS_INTERVAL to "0")) {
            content = content.withLimit(limit, value(text))
        }
        if (schema < 8) return content
        wait?.let { content = content.withLimit(ProfileLimit.PRE_BOLUS_WAIT, value(it)) }
        low?.let { content = content.withLimit(ProfileLimit.PRE_BOLUS_LOW_GLUCOSE, value(it)) }
        maxAge?.let { content = content.withLimit(ProfileLimit.PRE_BOLUS_MAX_READING_AGE, value(it)) }
        return content
    }

    private fun state(content: ProfileContent = content()): ProfileGateState {
        val version = ProfileVersion(1, content, ProfileCodec.sha256(content), ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = listOf(ConfirmationEvent(1, OperationId("00000000-0000-4000-8000-000000000001"),
            ConfirmationEventKind.CONFIRM, ConfirmationContract.CURRENT, 1, version.contentSha256, null, 0, 2L, "test/synthetic"))
        val record = (ProfileRecord.validate(listOf(version), events) as ProfileRecordRead.Loaded).record
        return ProfileGateState.of(record, TimeZoneRules { true })
    }

    private val manual = TestCalculationForm(carbs = "60", fiber = "0", fat = "0", protein = "0", glucoseMgDl = "190",
        glucoseEnteredAtEpochMs = at - 60_000, iobUnits = "0")
    private val dexcomForm = manual.copy(glucoseChoice = GlucoseChoice.DEXCOM)

    private fun reading(trend: String = "FLAT", value: Int = 190) = LatestReadingPresentation.Reading(value, at - 120_000,
        120_000, at - 117_000, ApprovedPermissionSet("adr0023-i2b-2026-10-12", "c".repeat(64)), "ab12cd34", trend)

    private fun notice(state: ProfileGateState?, form: TestCalculationForm, used: LatestReadingPresentation?,
                       shown: LatestReadingPresentation? = used) = run {
        val request = TestCalculation.request(at, state, null, used, form)
        TestCalculation.preBolus(state, shown, form, request, TestCalculation.calculate(request))
    }

    @Test fun theSettingsAreCopiedFromTheProfileWithoutDefaults() {
        val old = TestCalculation.preBolusSettings(state(content(schema = 7)))
        assertEquals(Input.Unavailable("profile.pre_bolus_wait.not_in_schema"), old.waitMinutes)
        assertEquals(Input.Unavailable("profile.pre_bolus_low_glucose.not_in_schema"), old.lowGlucose)
        assertEquals(Input.Unavailable("profile.pre_bolus_max_reading_age.not_in_schema"), old.maxReadingAgeMinutes)
        val empty = TestCalculation.preBolusSettings(state(content(wait = null, low = null, maxAge = null)))
        assertEquals(Input.Unavailable("profile.pre_bolus_wait.not_configured"), empty.waitMinutes)
        val declared = TestCalculation.preBolusSettings(state())
        assertEquals(Input.Provided(Quantity("15")), declared.waitMinutes)
        assertEquals(Input.Provided(Quantity("90")), declared.lowGlucose)
        assertEquals(Input.Provided(GlucoseUnitCode.MG_DL), declared.glucoseUnit)
        assertEquals(Input.Provided(Quantity("20")), declared.maxReadingAgeMinutes)
        assertEquals(Input.Unavailable("profile.read.pending"), TestCalculation.preBolusSettings(null).waitMinutes)
    }

    /** ADR 0129: each insulin has its own wait, and the dose is the same with either. */
    @Test fun theWaitIsTheOneOfTheInsulinInUse() {
        val novorapid = org.bolusai.insulin.RapidInsulin.NOVORAPID
        val both = state(content(schema = 14, wait = "5").withLimit(ProfileLimit.PRE_BOLUS_WAIT_NOVORAPID, value("15")))
        assertEquals(Input.Provided(Quantity("5")), TestCalculation.preBolusSettings(both).waitMinutes)
        assertEquals(Input.Provided(Quantity("15")), TestCalculation.preBolusSettings(both, novorapid).waitMinutes)
        val request = TestCalculation.request(at, both, null, reading(), dexcomForm)
        val result = TestCalculation.calculate(request)
        assertEquals(PreBolusOutcome.Advised(5), TestCalculation.preBolus(both, reading(), dexcomForm, request, result).outcome)
        assertEquals(PreBolusOutcome.Advised(15),
            TestCalculation.preBolus(both, reading(), dexcomForm, request, result, novorapid).outcome)
        // Only the wait of Fiasp is saved: with NovoRapid it is not configured, never the other one.
        assertEquals(Input.Unavailable("profile.pre_bolus_wait_novorapid.not_in_schema"),
            TestCalculation.preBolusSettings(state(), novorapid).waitMinutes)
        assertEquals(PreBolusCodes.NOT_CONFIGURED,
            TestCalculation.preBolus(state(), reading(), dexcomForm, request, result, novorapid).outcome.code)
    }

    @Test fun theProposalTypesOnlyTheEmptyWaits() {
        val fiasp = org.bolusai.next.ui.ProfileFieldKeys.limitKey(ProfileLimit.PRE_BOLUS_WAIT)
        val novorapid = org.bolusai.next.ui.ProfileFieldKeys.limitKey(ProfileLimit.PRE_BOLUS_WAIT_NOVORAPID)
        assertEquals(mapOf(fiasp to "5", novorapid to "15"),
            org.bolusai.next.ui.PreBolusForm.startingTexts(content(wait = null)) { "" })
        assertEquals(mapOf(novorapid to "15"), org.bolusai.next.ui.PreBolusForm.startingTexts(content(wait = "12")) { "" })
        assertEquals(mapOf(fiasp to "5"),
            org.bolusai.next.ui.PreBolusForm.startingTexts(content(wait = null)) { if (it == novorapid) "20" else "" })
    }

    @Test fun withoutSettingsTheNoticeSaysSoAndTheDoseDoesNotChange() {
        val withSettings = TestCalculation.calculate(TestCalculation.request(at, state(), null, reading(), dexcomForm))
        val without = TestCalculation.calculate(TestCalculation.request(at, state(content(schema = 7)), null, reading(), dexcomForm))
        assertEquals((withSettings.total as StepOutcome.Computed).units, (without.total as StepOutcome.Computed).units, 0.0)
        val notice = notice(state(content(schema = 7)), dexcomForm, reading())
        assertEquals(PreBolusCodes.NOT_CONFIGURED, notice.outcome.code)
        assertEquals("Espera antes de comer: sin configurar en Ajustes → Cálculo (pre_bolus.not_configured)",
            TestCalculationText.preBolus(notice.outcome))
        assertEquals(PreBolusCodes.NOT_CONFIGURED, notice(state(content(low = null)), dexcomForm, reading()).outcome.code)
    }

    @Test fun theDexcomReadingGivesItsOwnTrendAndATypedGlucoseHasNone() {
        assertEquals(PreBolusOutcome.Advised(15), notice(state(), dexcomForm, reading()).outcome)
        assertEquals(PreBolusCodes.TREND_FALLING, notice(state(), dexcomForm, reading("FALLING_SLOWLY")).outcome.code)
        assertEquals(PreBolusCodes.TREND_UNKNOWN, notice(state(), dexcomForm, reading("NOT_COMPUTABLE")).outcome.code)
        assertEquals(PreBolusOutcome.NotAdvised(PreBolusCodes.TREND_UNAVAILABLE, listOf("trend.manual_entry")),
            notice(state(), manual, null).outcome)
        // A newer reading on screen never lends its trend to the glucose the bolus used.
        assertEquals(PreBolusOutcome.NotAdvised(PreBolusCodes.TREND_UNAVAILABLE, listOf("trend.reading_changed")),
            notice(state(), dexcomForm, reading(), reading("FLAT", 150)).outcome)
        val noReading = notice(state(), dexcomForm, null).outcome
        assertEquals(PreBolusCodes.GLUCOSE_UNAVAILABLE, noReading.code)
        assertEquals(PreBolusCodes.GLUCOSE_LOW, notice(state(content(low = "200")), dexcomForm, reading()).outcome.code)
        assertEquals(PreBolusCodes.READING_TOO_OLD, notice(state(content(maxAge = "1")), dexcomForm, reading()).outcome.code)
    }

    @Test fun everyCaseHasItsOwnLineWithItsCode() {
        val codes = listOf(PreBolusCodes.NOT_CONFIGURED, PreBolusCodes.GLUCOSE_UNAVAILABLE, PreBolusCodes.READING_TOO_OLD,
            PreBolusCodes.READING_IN_THE_FUTURE, PreBolusCodes.GLUCOSE_UNIT_MISMATCH, PreBolusCodes.GLUCOSE_LOW,
            PreBolusCodes.TREND_UNAVAILABLE, PreBolusCodes.TREND_UNKNOWN, PreBolusCodes.TREND_FALLING,
            PreBolusCodes.DOSE_UNAVAILABLE, PreBolusCodes.NO_IMMEDIATE_DOSE)
        val lines = codes.map { TestCalculationText.preBolus(PreBolusOutcome.NotAdvised(it)) }
        assertEquals(codes.size, lines.toSet().size)
        codes.zip(lines).forEach { (code, line) ->
            assertTrue(line, line.startsWith("Espera antes de comer: ") && line.endsWith("($code)"))
            assertFalse(line, line.contains("no se aconseja)"))
        }
        assertEquals("Espera antes de comer: 15 min tras ponerte el bolo (tus ajustes)",
            TestCalculationText.preBolus(PreBolusOutcome.Advised(15)))
    }

    @Test fun theModelKeepsTheNoticeOnlyWithItsResult() {
        val model = TestCalculationModel()
        val request = TestCalculation.request(at, state(), null, reading(), dexcomForm)
        val result = TestCalculation.calculate(request)
        val notice = TestCalculation.preBolus(state(), reading(), dexcomForm, request, result)
        model.store(result, at, TestCalculation.dependencies(state(), null, reading(), dexcomForm), request = request,
            preBolus = notice)
        assertEquals(notice, model.preBolus)
        model.update(model.form.copy(carbs = "50"))
        assertNull(model.preBolus)
    }

    @Test fun theAuditRecordNamesTheNoticeAndRefusesOneFromAnotherInstant() {
        val request = TestCalculation.request(at, state(), null, reading(), dexcomForm)
        val result = TestCalculation.calculate(request)
        val notice = TestCalculation.preBolus(state(), reading(), dexcomForm, request, result)
        val audit = CalculationAudit.record(request, result, null, null, notice)
        for (line in listOf("codec=bolus-ai-next/calculation-audit-result/v3",
            "pre_bolus.rule_set=legacy-pre-bolus-wait-candidate-v1", "pre_bolus.validation=pending",
            "pre_bolus.input_sha256=${notice.inputFingerprintSha256}", "pre_bolus.outcome=pre_bolus.advised:15",
            "pre_bolus.warning=result.test_only_not_for_treatment")) {
            assertTrue(line, line in audit.resultText.lines())
        }
        val manualNotice = notice(state(), manual, null)
        val manualRequest = TestCalculation.request(at, state(), null, null, manual)
        assertTrue(CalculationAudit.record(manualRequest, TestCalculation.calculate(manualRequest), null, null, manualNotice)
            .resultText.lines().contains("pre_bolus.outcome=pre_bolus.trend_unavailable:trend.manual_entry"))
        assertFalse(CalculationAudit.record(request, result, null, null).resultText.contains("pre_bolus"))
        val later = TestCalculation.request(at + 1, state(), null, reading(), dexcomForm)
        val other = TestCalculation.preBolus(state(), reading(), dexcomForm, later, TestCalculation.calculate(later))
        val failure = runCatching { CalculationAudit.record(request, result, null, null, other) }.exceptionOrNull()
        assertEquals(CalculationAudit.PRE_BOLUS_MISMATCH, failure?.message)
    }
}
