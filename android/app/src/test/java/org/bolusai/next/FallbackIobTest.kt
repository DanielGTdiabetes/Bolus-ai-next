package org.bolusai.next

import org.bolusai.engine.candidate.CandidateStep
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.IobValue
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.engine.candidate.Warnings
import org.bolusai.insulin.DoseHistoryLog
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.InMemoryDoseLedger
import org.bolusai.insulin.LedgerRead
import org.bolusai.next.application.CalculationAudit
import org.bolusai.next.application.EntryChecks
import org.bolusai.next.application.FallbackIob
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR 0088, owner decision of 2026-12-06 («Solo como respaldo»): Bolo takes the IOB from the dose ledger whenever the
 * ledger computes it, and offers a typed IOB only when it cannot, with the real cause. Synthetic profile and doses only.
 * Ratio 10 g/U, sensitivity 40, target 110, linear curve with DIA 4 h.
 */
class FallbackIobTest {
    private val hour = 3_600_000L
    /** 2026-10-12T08:30:00Z. */
    private val at = 1_791_793_800_000L
    private var now = at - 5 * hour
    private val log = DoseHistoryLog(InMemoryDoseLedger(), { now }, "test/synthetic")

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    private fun profile(confirmed: Boolean = true, action: Boolean = true): ProfileGateState {
        var content = ProfileContent(2, Setting.Declared(GlucoseUnit.MG_DL), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
                ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("40")),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))),
            mapOf(ProfileLimit.ROUND_STEP to entered("0.1"), ProfileLimit.MAX_BOLUS to entered("15"),
                ProfileLimit.MAX_CORRECTION to entered("5")))
            .withLimit(ProfileLimit.MAX_IOB, entered("0")).withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, entered("0"))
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

    private fun request(typed: String, profile: ProfileGateState = profile(), doses: LedgerRead? = log.read()) =
        TestCalculation.request(at, profile, null, null, form.copy(iobUnits = typed), doses)

    @Test fun aLedgerThatComputesOffersNoFieldAndATypedIobNeverOverridesIt() {
        log.startTracking("t1")
        now = at - 2 * hour
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        val source = FallbackIob.source(at, profile(), log.read())
        assertTrue(source is FallbackIob.Source.Ledger)
        assertFalse(BolusLayout.iobOpen(source))
        // Linear curve, DIA 4 h, 2 h elapsed: 1 U left.
        assertEquals("Del registro · 1 U", BolusLayout.iobSummary(source, form.copy(iobUnits = "5")))
        // Whatever is typed, the request is the ledger's one, byte for byte.
        assertEquals(request(""), request("5"))
        assertEquals(IobValue.CALCULATED, (request("5").iob as Input.Provided).value.origin)
        assertNull(FallbackIob.typed(source, "5"))
        assertEquals(7.0, (TestCalculation.calculate(request("0")).total as StepOutcome.Computed).units, 0.0)
    }

    /** ADR 0055: a ledger younger than the insulin action computes with what it has; it is not a fallback case. */
    @Test fun aLedgerStartedRecentlyComputesAndOffersNoFallback() {
        now = at - hour
        log.startTracking("t1")
        val source = FallbackIob.source(at, profile(), log.read())
        assertTrue(source is FallbackIob.Source.Ledger)
        // The stable code of ADR 0055 (IobWarnings.HISTORY_SHORTER_THAN_ACTION); only the test calculation imports the IOB.
        assertTrue("iob.history.shorter_than_action" in source.result.warnings)
        assertEquals(request(""), request("3"))
        assertEquals(8.0, (TestCalculation.calculate(request("3")).total as StepOutcome.Computed).units, 0.0)
    }

    /** Every cause that leaves the ledger without an IOB offers the field and says that very cause. */
    @Test fun eachCauseTheLedgerCannotComputeOffersTheFieldWithItsCause() {
        fun check(expected: String, profile: ProfileGateState, doses: LedgerRead?) {
            val source = FallbackIob.source(at, profile, doses)
            assertTrue(expected, source is FallbackIob.Source.Unavailable)
            source as FallbackIob.Source.Unavailable
            assertTrue("$expected in ${source.causes}", expected in source.causes)
            assertTrue(BolusLayout.iobOpen(source))
            assertTrue(EntryCheckText.iobUnavailable(source).startsWith("El registro no puede calcular el IOB: "))
            // Blank stays unknown with the ledger's cause and blocks: never 0.
            val blank = TestCalculation.request(at, profile, null, null, form, doses)
            assertEquals(Input.Unavailable(source.causes.first()), blank.iob)
            assertTrue(TestCalculation.calculate(blank).step(CandidateStep.IOB) is StepOutcome.Blocked)
        }
        check("iob.history.read_pending", profile(), null)
        check("iob.history.unreadable", profile(), LedgerRead.Failed("dose_ledger.read_failed"))
        check("iob.history.tracking_not_started", profile(), log.read())
        check("profile.insulin_curve.not_configured", profile(action = false), log.read())
        check("profile.unconfirmed", profile(confirmed = false), log.read())
        log.startTracking("t1")
        // An incoherent ledger: a dose noted with an hour after the calculation.
        now = at + 60_000
        log.noteDose("d1", "1", DoseOrigin.USER_NOTE, null)
        check("iob.history.future_dose", profile(), log.read())
        assertEquals("El registro no puede calcular el IOB: El registro de dosis está sin empezar",
            EntryCheckText.iobUnavailable(FallbackIob.source(at, profile(), InMemoryDoseLedger().let {
                DoseHistoryLog(it, { now }, "test/synthetic").read()
            }) as FallbackIob.Source.Unavailable))
    }

    @Test fun aTypedZeroIsTheDeclarationOfThePersonAndIsMarked() {
        val doses = log.read() // not started
        val request = request("0", doses = doses)
        assertEquals(Input.Provided(IobValue(org.bolusai.engine.candidate.Quantity("0"))), request.iob)
        val result = TestCalculation.calculate(request)
        assertEquals(8.0, (result.total as StepOutcome.Computed).units, 0.0)
        assertTrue(Warnings.MANUAL_IOB in result.warnings)
        val source = FallbackIob.source(at, profile(), doses)
        val typed = FallbackIob.typed(source, "0")
        assertEquals(FallbackIob.Typed("0", listOf("iob.history.tracking_not_started")), typed)
        assertEquals("A mano · 0 U", BolusLayout.iobSummary(source, form.copy(iobUnits = "0")))
        // The result and the audit record carry the stable code with the value and the cause.
        val declared = EntryChecks.Declared(typedIob = typed)
        assertEquals(listOf("IOB escrito a mano: 0 U, porque el registro no lo calcula: El registro de dosis está sin " +
            "empezar (iob.typed_fallback)"), EntryCheckText.declaredLines(declared))
        val audit = CalculationAudit.record(request, result, null, null, declared = declared).resultText
        assertTrue(audit.startsWith("codec=${CalculationAudit.RESULT_CODEC_ENTRY}\n"))
        assertTrue("entry.declared=iob.typed_fallback:value=0;ledger_causes=iob.history.tracking_not_started\n" in audit)
        // A typed value that is not the one of the request is never recorded with it.
        assertEquals(CalculationAudit.ENTRY_MISMATCH, runCatching {
            CalculationAudit.record(request, result, null, null,
                declared = EntryChecks.Declared(typedIob = FallbackIob.Typed("1", listOf("x.y"))))
        }.exceptionOrNull()?.message)
    }

    @Test fun anUnreadableTypedIobBlocksAndIsNotAFallback() {
        val request = request("abc", doses = log.read())
        assertEquals(Input.Unavailable("iob.manual.invalid"), request.iob)
        assertNull(FallbackIob.typed(FallbackIob.source(at, profile(), log.read()), "abc"))
        assertNull(FallbackIob.typed(FallbackIob.source(at, profile(), log.read()), " "))
    }

    /** ADR 0082: the typed IOB never survives the dose it was typed for. */
    @Test fun theTypedIobGoesWithTheNotedDose() {
        val model = TestCalculationModel()
        model.update(form.copy(iobUnits = "0"))
        val request = request("0", doses = log.read())
        model.store(TestCalculation.calculate(request), at, TestCalculation.dependencies(profile(), null, null, model.form,
            log.read()), request = request, typedIob = FallbackIob.typed(FallbackIob.source(at, profile(), log.read()), "0"))
        assertEquals("0", model.declared().typedIob?.unitsText)
        model.startOver()
        assertEquals("", model.form.iobUnits)
        assertNull(model.typedIob)
        assertTrue(model.declared().isEmpty)
    }
}
