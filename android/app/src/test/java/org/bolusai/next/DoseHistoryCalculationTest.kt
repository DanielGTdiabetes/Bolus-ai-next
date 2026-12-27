package org.bolusai.next

import org.bolusai.engine.candidate.CandidateStep
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.IobValue
import org.bolusai.engine.candidate.LastBolus
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.engine.candidate.Warnings
import org.bolusai.engine.iob.IobOutcome
import org.bolusai.insulin.AppendOutcome
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseHistoryLog
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.InMemoryDoseLedger
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.LedgerState
import org.bolusai.insulin.RapidInsulin
import org.bolusai.next.application.CalculationAudit
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.TestCalculationForm
import org.bolusai.next.ui.DoseHistoryText
import org.bolusai.next.ui.TestCalculationText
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR 0028: the test calculation takes the IOB from the local dose ledger through the single engine. Synthetic
 * profile and doses only. Ratio 10 g/U, sensitivity 40, target 110, linear curve with DIA 4 h.
 */
class DoseHistoryCalculationTest {
    private val hour = 3_600_000L
    /** 2026-10-12T08:30:00Z. */
    private val at = 1_791_793_800_000L
    private var now = at - 5 * hour
    private val ledger = InMemoryDoseLedger()
    private val log = DoseHistoryLog(ledger, { now }, "test/synthetic")

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    private fun profile(confirmed: Boolean = true, action: Boolean = true, maxIob: String = "0",
                        minInterval: String = "0"): ProfileGateState {
        var content = ProfileContent(2, Setting.Declared(GlucoseUnit.MG_DL), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
                ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("40")),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))),
            mapOf(ProfileLimit.ROUND_STEP to entered("0.1"), ProfileLimit.MAX_BOLUS to entered("15"),
                ProfileLimit.MAX_CORRECTION to entered("5")))
        // ADR 0033: the IOB ceiling and the bolus interval declared as 0, switched off, unless a test sets them.
        content = content.withLimit(ProfileLimit.MAX_IOB, entered(maxIob))
            .withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, entered(minInterval))
        if (action) {
            content = content.withLimit(ProfileLimit.INSULIN_DIA, entered("4"))
                .withInsulinCurve(Setting.Declared(InsulinCurveCode.LINEAR))
        }
        val version = ProfileVersion(1, content, ProfileCodec.sha256(content), ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = if (confirmed) listOf(ConfirmationEvent(1, OperationId("00000000-0000-4000-8000-000000000001"),
            ConfirmationEventKind.CONFIRM, ConfirmationContract.CURRENT, 1, version.contentSha256, null, 0, 2L,
            "test/synthetic")) else emptyList()
        return ProfileGateState.of((ProfileRecord.validate(listOf(version), events) as ProfileRecordRead.Loaded).record,
            TimeZoneRules { true })
    }

    /** 60 g and 190 mg/dL: meal 6 U, correction 2 U, 8 U without IOB. */
    private val form = TestCalculationForm(carbs = "60", fiber = "0", fat = "0", protein = "0", glucoseMgDl = "190",
        glucoseEnteredAtEpochMs = at - 60_000)

    private fun calculate(profile: ProfileGateState = profile(), doses: LedgerRead? = log.read()) =
        TestCalculation.calculate(TestCalculation.request(at, profile, null, null, form, doses))

    private fun total(profile: ProfileGateState = profile(), doses: LedgerRead? = log.read()) =
        (calculate(profile, doses).total as StepOutcome.Computed).units

    private fun blockedBy(profile: ProfileGateState = profile(), doses: LedgerRead? = log.read()): List<String> {
        val result = calculate(profile, doses)
        assertTrue(result.total is StepOutcome.Blocked)
        return (result.steps.first { it.step == CandidateStep.IOB }.outcome as StepOutcome.Blocked).causes
    }

    @Test fun aLedgerCoveringTheWholeActionWithNoDosesGivesZeroIob() {
        log.startTracking("t1")
        assertEquals(8.0, total(), 0.0)
        val iob = TestCalculation.iob(at, profile(), log.read())
        assertEquals(0.0, (iob.outcome as IobOutcome.Computed).units, 0.0)
        assertFalse(iob.usableForTreatment)
    }

    @Test fun aNotedDoseReducesThePositiveCorrectionThroughTheEngine() {
        log.startTracking("t1")
        now = at - 2 * hour
        assertEquals(AppendOutcome.Appended, log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null))
        // Linear curve, DIA 4 h, 2 h elapsed: 1 U left of 2 U. Correction 2 U - 1 U = 1 U; total 7 U.
        val result = calculate()
        assertEquals(7.0, (result.total as StepOutcome.Computed).units, 0.0)
        assertTrue(Warnings.CALCULATED_IOB in result.warnings)
        assertFalse(Warnings.MANUAL_IOB in result.warnings)
        assertTrue(Warnings.TEST_ONLY in result.warnings)
        assertFalse(result.usableForTreatment)
    }

    @Test fun theBolusFingerprintCarriesTheIobProvenance() {
        log.startTracking("t1")
        now = at - 2 * hour
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        val request = TestCalculation.request(at, profile(), null, null, form, log.read())
        val iob = TestCalculation.iob(at, profile(), log.read())
        val value = (request.iob as Input.Provided).value
        assertEquals(IobValue.CALCULATED, value.origin)
        assertEquals(iob.inputFingerprintSha256, value.reference)
        // ADR 0088: while the ledger computes the IOB a typed one is never used, so the request is the same one.
        val typed = TestCalculation.request(at, profile(), null, null, form.copy(iobUnits = "1"), log.read())
        assertEquals(request, typed)
        assertEquals(TestCalculation.calculate(request).inputFingerprintSha256,
            TestCalculation.calculate(typed).inputFingerprintSha256)
        // Without an insulin action the ledger cannot compute it: the typed 1 U is the manual IOB of before, with its
        // own fingerprint.
        val fallback = TestCalculation.request(at, profile(action = false), null, null, form.copy(iobUnits = "1"), log.read())
        assertEquals(IobValue.MANUAL_ENTRY, (fallback.iob as Input.Provided).value.origin)
        assertNotEquals(TestCalculation.calculate(request).inputFingerprintSha256,
            TestCalculation.calculate(fallback).inputFingerprintSha256)
    }

    @Test fun aVoidedDoseStopsCounting() {
        log.startTracking("t1")
        now = at - 2 * hour
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        now = at - hour
        log.voidDose("v1", "d1")
        assertEquals(8.0, total(), 0.0)
    }

    @Test fun anUnknownHistoryNeverBecomesZeroIob() {
        assertEquals(listOf("iob.history.read_pending"), blockedBy(doses = null))
        assertEquals(listOf("iob.history.unreadable"), blockedBy(doses = LedgerRead.Failed("dose_ledger.read_failed")))
        assertEquals(listOf("iob.history.tracking_not_started"), blockedBy())
    }

    @Test fun aLedgerStartedInsideTheActionWindowCalculatesWithItsDoses() {
        // ADR 0055 (owner decision 2026-12-04): a ledger just started calculates, as bolus_ai does with what it has.
        now = at - 3 * hour
        log.startTracking("t1")
        assertEquals(8.0, total(), 0.0)
        val short = TestCalculation.iob(at, profile(), log.read())
        assertEquals(0.0, (short.outcome as IobOutcome.Computed).units, 0.0)
        assertTrue(org.bolusai.engine.iob.IobWarnings.HISTORY_SHORTER_THAN_ACTION in short.warnings)
        // From the DIA on the code is gone.
        val enough = InMemoryDoseLedger()
        DoseHistoryLog(enough, { at - 4 * hour }, "test/synthetic").startTracking("t1")
        assertEquals(8.0, total(doses = enough.read()), 0.0)
    }

    @Test fun aProfileWithoutConfirmedInsulinActionBlocks() {
        log.startTracking("t1")
        // The profile of these tests is content schema 5 (ADR 0033), which has the curve field: not configured.
        assertEquals(listOf("profile.insulin_curve.not_configured"), blockedBy(profile(action = false)))
        assertTrue("profile.unconfirmed" in
            (TestCalculation.iob(at, profile(confirmed = false), log.read()).outcome as IobOutcome.Blocked).causes)
    }

    @Test fun aDoseAfterTheCalculationInstantBlocks() {
        log.startTracking("t1")
        now = at + 1
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        assertEquals(listOf("iob.history.future_dose"), blockedBy())
    }

    /** ADR 0088: a typed IOB never overrides the ledger; it is used only while the ledger cannot compute it. */
    @Test fun aTypedIobIsIgnoredWhileTheLedgerComputesAndUsedWhenItCannot() {
        log.startTracking("t1")
        now = at - 2 * hour
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        val typed = form.copy(iobUnits = "0")
        val result = TestCalculation.calculate(TestCalculation.request(at, profile(), null, null, typed, log.read()))
        assertEquals(7.0, (result.total as StepOutcome.Computed).units, 0.0)
        assertTrue(Warnings.CALCULATED_IOB in result.warnings)
        assertFalse(Warnings.MANUAL_IOB in result.warnings)
        // Without an insulin action the typed 0 is the explicit declaration of the person, and it is marked.
        val fallback = TestCalculation.calculate(TestCalculation.request(at, profile(action = false), null, null, typed,
            log.read()))
        assertEquals(8.0, (fallback.total as StepOutcome.Computed).units, 0.0)
        assertTrue(Warnings.MANUAL_IOB in fallback.warnings)
        // The ledger stays a dependency: the stacking warning reads it wherever the IOB comes from (ADR 0033).
        assertEquals(log.read(), TestCalculation.dependencies(profile(), null, null, typed, log.read()).doses)
    }

    /** ADR 0033: the stacking check reads the last bolus from the ledger, only warns and says when it cannot check. */
    @Test fun theStackingWarningReadsTheLastBolusFromTheLedgerAndNeverChangesTheDose() {
        val manual = form.copy(iobUnits = "0")
        val codes = setOf(Warnings.STACKING_BELOW_MIN_INTERVAL, Warnings.STACKING_LAST_BOLUS_UNKNOWN,
            Warnings.STACKING_INTERVAL_UNKNOWN)
        fun check(doses: LedgerRead?, profile: ProfileGateState = profile(action = false, minInterval = "120")): Set<String> {
            val result = TestCalculation.calculate(TestCalculation.request(at, profile, null, null, manual, doses))
            // 8 U whatever the check says.
            assertEquals(8.0, (result.total as StepOutcome.Computed).units, 0.0)
            return result.warnings.toSet().intersect(codes)
        }
        val unknown = setOf(Warnings.STACKING_LAST_BOLUS_UNKNOWN)
        assertEquals(unknown, check(null))
        assertEquals(unknown, check(LedgerRead.Failed("dose_ledger.read_failed")))
        assertEquals(unknown, check(log.read()))
        assertEquals(Input.Unavailable("last_bolus.history.tracking_not_started"), TestCalculation.lastBolus(at, log.read()))

        // Started 30 minutes ago without doses: it cannot vouch for the 120 minutes before now.
        now = at - 30 * 60_000
        log.startTracking("t1")
        assertEquals(Input.Provided(LastBolus.NoneInLast(30)), TestCalculation.lastBolus(at, log.read()))
        assertEquals(unknown, check(log.read()))
        // The same ledger four hours later does.
        assertEquals(emptySet<String>(), TestCalculation.calculate(TestCalculation.request(at + 4 * hour, profile(action = false, minInterval = "120"),
            null, null, manual.copy(glucoseEnteredAtEpochMs = at + 4 * hour), log.read())).warnings.toSet().intersect(codes))

        // A dose 20 minutes and 59 seconds ago: whole minutes, rounded down, as Legacy.
        now = at - (20 * 60_000 + 59_000)
        log.noteDose("d1", "1", DoseOrigin.USER_NOTE, null)
        assertEquals(Input.Provided(LastBolus.MinutesAgo(20)), TestCalculation.lastBolus(at, log.read()))
        assertEquals(setOf(Warnings.STACKING_BELOW_MIN_INTERVAL), check(log.read()))
        // Declared off: nothing is said, even one minute after a dose.
        assertEquals(emptySet<String>(), check(log.read(), profile(action = false)))
        // A voided dose is not a bolus: the ledger is back to vouching only since it started.
        now = at - 60_000
        log.voidDose("v1", "d1")
        assertEquals(Input.Provided(LastBolus.NoneInLast(30)), TestCalculation.lastBolus(at, log.read()))
    }

    @Test fun theLastBolusIsTheNewestDoseAndAFutureDoseIsNotABolusAgo() {
        now = at - 5 * hour
        log.startTracking("t1")
        now = at - 3 * hour
        log.noteDose("d1", "1", DoseOrigin.USER_NOTE, null)
        now = at - 2 * hour
        log.noteDose("d2", "1", DoseOrigin.USER_NOTE, null)
        assertEquals(Input.Provided(LastBolus.MinutesAgo(120)), TestCalculation.lastBolus(at, log.read()))
        // Exactly at the interval there is no warning.
        val manual = form.copy(iobUnits = "0")
        val atInterval = TestCalculation.calculate(TestCalculation.request(at, profile(action = false, minInterval = "120"), null, null, manual,
            log.read()))
        assertFalse(Warnings.STACKING_BELOW_MIN_INTERVAL in atInterval.warnings)
        now = at + 60_000
        log.noteDose("d3", "1", DoseOrigin.USER_NOTE, null)
        assertEquals(Input.Unavailable("last_bolus.dose_in_the_future"), TestCalculation.lastBolus(at, log.read()))
    }

    /** ADR 0033 with the calculated IOB: 1 U left on board, 7 U proposed, a ceiling of 5 U leaves 4 U. */
    @Test fun theIobCeilingUsesTheIobCalculatedFromTheLedger() {
        log.startTracking("t1")
        now = at - 2 * hour
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        val result = calculate(profile(maxIob = "5"))
        assertEquals(7.0, (result.step(CandidateStep.IOB) as StepOutcome.Computed).units, 0.0)
        assertEquals(4.0, (result.total as StepOutcome.Computed).units, 0.0)
        assertTrue(Warnings.MAX_IOB_LIMITED in result.warnings)
        // Without a known IOB the ceiling is not evaluated: the block is the IOB's, never a pass.
        assertEquals(listOf("depends_on.iob"),
            (calculate(profile(maxIob = "5"), doses = null).step(CandidateStep.IOB_CEILING) as StepOutcome.Blocked).causes)
    }

    @Test fun aNewDoseChangesTheDependenciesOfAStoredResult() {
        log.startTracking("t1")
        val before = TestCalculation.dependencies(profile(), null, null, form, log.read())
        now = at - hour
        log.noteDose("d1", "1", DoseOrigin.USER_NOTE, null)
        assertNotEquals(before, TestCalculation.dependencies(profile(), null, null, form, log.read()))
    }

    @Test fun onlyAPositiveRepresentableTotalCanBeNotedAsADose() {
        assertEquals("7", DoseHistoryText.totalUnits(7.0))
        assertEquals("3.55", DoseHistoryText.totalUnits(3.55))
        assertNull(DoseHistoryText.totalUnits(0.0))
        // Binary noise of the engine rounding (0.1 * 3, 0.05 * 7) is not a real digit.
        assertEquals("0.3", DoseHistoryText.totalUnits(0.1 * 3))
        assertEquals("0.35", DoseHistoryText.totalUnits(0.05 * 7))
        assertEquals("14.95", DoseHistoryText.totalUnits(299 * 0.05))
        assertNull(DoseHistoryText.totalUnits(1.0005))
        assertNull(DoseHistoryText.totalUnits(0.0000000001))
        assertNull(DoseHistoryText.totalUnits(1.23456))
        assertNull(DoseHistoryText.totalUnits(Double.NaN))
    }

    @Test fun theAuditRecordOfANotedTotalSurvivesInTheLedgerAndMatchesItsFingerprint() {
        log.startTracking("t1")
        now = at - 2 * hour
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        val request = TestCalculation.request(at, profile(), null, null, form, log.read())
        val result = TestCalculation.calculate(request)
        val iobRequest = TestCalculation.iobRequest(at, profile(), log.read())
        val iob = TestCalculation.iob(iobRequest)
        assertEquals(TestCalculation.iob(at, profile(), log.read()), iob)
        val audit = CalculationAudit.record(request, result, iob, iobRequest)
        assertEquals(result.inputFingerprintSha256, audit.inputSha256)
        assertEquals(audit.inputSha256, java.security.MessageDigest.getInstance("SHA-256")
            .digest(audit.requestText.toByteArray()).joinToString("") { "%02x".format(it) })
        for (line in listOf("usable_for_treatment=false", "validation=pending", "input_sha256=${audit.inputSha256}",
            "total=7.0", "step.meal=6.0", "step.iob.fact.iob_u=1.0", "warning=iob.calculated_candidate_unverified",
            "iob.input_sha256=${iob.inputFingerprintSha256}", "iob.units=1.0", "iob.dose.d1=units:2.0;elapsed_min:120.0;remaining:1.0",
            "codec=bolus-ai-next/calculation-audit-result/v3")) {
            assertTrue(line, line in audit.resultText.lines())
        }
        // ADR 0034: the insulin action used is written in the record, so it explains itself without the stored settings.
        val version = (profile() as ProfileGateState.Evaluated).latest
        for (line in listOf("iob.action.profile_version=1", "iob.action.profile_sha256=${version.contentSha256}",
            "iob.action.data_confirmed=true", "iob.action.curve=linear", "iob.action.dia_h=4")) {
            assertTrue(line, line in audit.resultText.lines())
        }
        assertTrue(audit.resultText, audit.resultText.lines().any {
            it.startsWith("iob.history=${TestCalculation.DOSE_LEDGER_SOURCE}:") && it.endsWith("-$at:max_ext_min=0")
        })
        assertTrue(audit.resultText, audit.resultText.lines().any { it.startsWith("iob.action.peak_min=unavailable:") })
        assertTrue("carbs=60:manual_entry" in audit.requestText.lines())
        now = at
        assertEquals(AppendOutcome.Appended, log.noteDose("d2", "7", DoseOrigin.TEST_CALCULATION, audit))
        assertEquals(audit, (log.read() as LedgerRead.Available).state.doses.last().calculation)
    }

    @Test fun anAuditRecordNeverCombinesAResultWithAnotherRequest() {
        log.startTracking("t1")
        val request = TestCalculation.request(at, profile(), null, null, form, log.read())
        val other = TestCalculation.calculate(TestCalculation.request(at + 1, profile(), null, null, form, log.read()))
        try {
            CalculationAudit.record(request, other, null, null)
            org.junit.Assert.fail("a result must match its request")
        } catch (expected: IllegalStateException) {
            assertEquals("calculation_audit.request_does_not_match_result", expected.message)
        }
    }

    @Test fun anAuditRecordNeverCombinesAnIobResultWithAnotherIobRequest() {
        log.startTracking("t1")
        val request = TestCalculation.request(at, profile(), null, null, form, log.read())
        val result = TestCalculation.calculate(request)
        val iobRequest = TestCalculation.iobRequest(at, profile(), log.read())
        val iob = TestCalculation.iob(iobRequest)
        val otherRequest = TestCalculation.iobRequest(at + 1, profile(), log.read())
        for ((givenIob, givenRequest) in listOf(iob to otherRequest, iob to null, null to iobRequest)) {
            try {
                CalculationAudit.record(request, result, givenIob, givenRequest)
                org.junit.Assert.fail("an IOB result must match its IOB request")
            } catch (expected: IllegalStateException) {
                assertEquals("calculation_audit.iob_request_does_not_match_iob_result", expected.message)
            }
        }
        // Without the IOB from the history nothing about it is written.
        assertTrue(CalculationAudit.record(request, result, null, null).resultText.lines().none { it.startsWith("iob.") })
    }

    @Test fun anUnavailableInsulinActionIsWrittenWithItsCause() {
        log.startTracking("t1")
        val request = TestCalculation.request(at, profile(action = false), null, null, form, log.read())
        val iobRequest = TestCalculation.iobRequest(at, profile(action = false), log.read())
        val audit = CalculationAudit.record(request, TestCalculation.calculate(request), TestCalculation.iob(iobRequest),
            iobRequest)
        assertTrue(audit.resultText, "iob.action=unavailable:profile.insulin_curve.not_configured" in audit.resultText.lines())
        assertTrue(audit.resultText.lines().none { it.startsWith("iob.action.") })
    }

    @Test fun theIobBreakdownNeverShowsABlockedIobAsZero() {
        val blocked = TestCalculationText.iob(TestCalculation.iob(at, profile(), log.read()))
        assertEquals("IOB del historial: bloqueado (iob.history.tracking_not_started)", blocked.first())
        log.startTracking("t1")
        now = at - 2 * hour
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        val lines = TestCalculationText.iob(TestCalculation.iob(at, profile(), log.read()))
        assertTrue(lines.first().startsWith("IOB del historial: 1 U · 1 dosis"))
        assertEquals("   2 U hace 120 min → quedan 1 U", lines[1])
        // Owner decision 2026-11-28: the validation state stays in the result and the audit, not on the screen.
        assertFalse("validación" in lines.last())
    }
}

/** ADR 0130: the doses of NovoRapid act with their own peak, from the same ledger and settings. Synthetic values. */
class NovoRapidCurveTest {
    private val at = 1_791_793_800_000L

    private fun value(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    private fun content(novoRapidPeak: String? = null, peak: String = "60"): ProfileContent {
        val base = ProfileContent(14, Setting.Declared(GlucoseUnit.MG_DL), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, value("10")),
                ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, value("40")),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, value("110"))))
            .withLimit(ProfileLimit.INSULIN_DIA, value("5")).withLimit(ProfileLimit.INSULIN_PEAK, value(peak))
            .withInsulinCurve(Setting.Declared(InsulinCurveCode.WALSH))
        return if (novoRapidPeak == null) base else base.withLimit(ProfileLimit.INSULIN_PEAK_NOVORAPID, value(novoRapidPeak))
    }

    private fun state(content: ProfileContent): ProfileGateState {
        val version = ProfileVersion(1, content, ProfileCodec.sha256(content), ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = listOf(ConfirmationEvent(1, OperationId("00000000-0000-4000-8000-000000000001"),
            ConfirmationEventKind.CONFIRM, ConfirmationContract.CURRENT, 1, version.contentSha256, null, 0, 2L, "test/synthetic"))
        val record = (ProfileRecord.validate(listOf(version), events) as ProfileRecordRead.Loaded).record
        return ProfileGateState.of(record, TimeZoneRules { true })
    }

    private fun ledger(insulin: RapidInsulin?) = LedgerRead.Available(LedgerState(at - 86_400_000L,
        listOf(DoseEvent.Dose("d", at - 150 * 60_000L, "test", "6", DoseOrigin.USER_NOTE, null, insulin = insulin)), emptyList()))

    private fun iob(content: ProfileContent, insulin: RapidInsulin?) = TestCalculation.iob(at, state(content), ledger(insulin))

    private fun units(content: ProfileContent, insulin: RapidInsulin?) = (iob(content, insulin).outcome as IobOutcome.Computed).units

    @Test fun aDoseOfNovoRapidActsWithThePeakOfAjustesOrTheApprovedOneWhileItIsEmpty() {
        assertEquals(75, TestCalculation.novoRapidPeak(state(content())))
        assertEquals(units(content(peak = "75"), RapidInsulin.FIASP), units(content(), RapidInsulin.NOVORAPID), 0.0)
        assertEquals(units(content(peak = "90"), RapidInsulin.FIASP), units(content("90"), RapidInsulin.NOVORAPID), 0.0)
        assertTrue(units(content(), RapidInsulin.NOVORAPID) > units(content(), RapidInsulin.FIASP))
    }

    /** Fiasp, and every dose noted before the choice existed, keep the result and the fingerprint of before. */
    @Test fun aDoseOfFiaspNeverReadsIt() {
        val before = iob(content(), null)
        assertEquals(before, iob(content(), RapidInsulin.FIASP))
        assertEquals((before.outcome as IobOutcome.Computed).units, units(content("90"), RapidInsulin.FIASP), 0.0)
        val history = (TestCalculation.iobRequest(at, state(content()), ledger(null)).history as Input.Provided).value
        assertEquals(listOf(null), history.doses.map { it.ownPeakMinutes })
    }

    @Test fun aPeakThatHasNoCurveBlocksAndSaysSo() {
        for (peak in listOf("0", "150", "9999")) {
            assertEquals(IobOutcome.Blocked(listOf("iob.action.own_peak_incompatible")), iob(content(peak), RapidInsulin.NOVORAPID).outcome)
            assertTrue("Pico con NovoRapid" in org.bolusai.next.ui.HomeSummaryText.cause("iob.action.own_peak_incompatible", null))
            assertTrue(iob(content(peak), RapidInsulin.FIASP).outcome is IobOutcome.Computed)
        }
    }
}
