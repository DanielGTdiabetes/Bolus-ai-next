package org.bolusai.next

import org.bolusai.engine.candidate.Input
import org.bolusai.engine.iob.IobOutcome
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.LedgerState
import org.bolusai.insulin.RapidInsulin
import org.bolusai.next.application.TestCalculation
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
import org.junit.Assert.assertTrue
import org.junit.Test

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
