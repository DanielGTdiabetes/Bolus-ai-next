package org.bolusai.engine.forecast

import org.bolusai.engine.candidate.GlucoseUnitCode
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.ProfileSnapshot
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.candidate.SegmentValue
import org.bolusai.engine.cob.CarbEntry
import org.bolusai.engine.cob.CarbHistory
import org.bolusai.engine.iob.CandidateIob
import org.bolusai.engine.iob.DoseHistory
import org.bolusai.engine.iob.InsulinAction
import org.bolusai.engine.iob.InsulinCurve
import org.bolusai.engine.iob.InsulinDose
import org.bolusai.engine.iob.IobOutcome
import org.bolusai.engine.iob.IobRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val T0 = 1791799200000L
private const val MIN = 60_000L
private const val HOUR = 60 * MIN
private const val STEP = 5 * MIN
private val SHA = "a".repeat(64)
private const val NO_PEAK = "profile.insulin_peak.not_configured"

/**
 * Synthetic records only (ADR 0063). With the linear curve and a DIA of 4 h a dose loses a 240th of itself per minute,
 * as a meal does: every expected figure follows from that. Sensitivity 50 mg/dL per U, ratio 10 g per U.
 */
class FormulaCandidatesTest {
    private fun action(curve: InsulinCurve = InsulinCurve.LINEAR, peak: Input<Int> = Input.Unavailable(NO_PEAK),
                       confirmed: Boolean = true) = Input.Provided(InsulinAction(1, SHA, confirmed, curve, Quantity("4"), peak))

    private fun doses(vararg list: Pair<Long, String>, from: Long = T0 - 12 * HOUR): Input<DoseHistory> =
        Input.Provided(DoseHistory("synthetic", from, T0 + 12 * HOUR, 0,
            list.mapIndexed { i, (at, units) -> InsulinDose("d$i", at, Quantity(units), 0) }))

    private fun carbs(vararg list: Pair<Long, String>, from: Long = T0 - 12 * HOUR): Input<CarbHistory> =
        Input.Provided(CarbHistory("synthetic", from, T0 + 12 * HOUR,
            list.mapIndexed { i, (at, grams) -> CarbEntry("m$i", at, Quantity(grams)) }))

    private fun whole(value: String?) = listOf(SegmentValue(0, 1440,
        value?.let { Input.Provided(Quantity(it)) } ?: Input.Unavailable("profile.segment.not_configured")))

    private fun profile(sensitivity: List<SegmentValue> = whole("50"), ratio: List<SegmentValue> = whole("10"),
                        unit: GlucoseUnitCode = GlucoseUnitCode.MG_DL, confirmed: Boolean = true): Input<ProfileSnapshot> =
        Input.Provided(ProfileSnapshot(1, SHA, confirmed, Input.Provided(unit), Input.Provided("Europe/Madrid"), ratio, sensitivity,
            whole("100"), Input.Unavailable("profile.limit.not_configured"), Input.Unavailable("profile.limit.not_configured"), Input.Unavailable("profile.limit.not_configured")))

    /** [T0] is local midnight in these tests. */
    private val minuteAt: (Long) -> Input<Int> = { Input.Provided((((it - T0) / MIN) % 1440).toInt()) }

    private fun inputs(action: Input<InsulinAction> = action(), doses: Input<DoseHistory> = doses(T0 to "4"),
                       carbs: Input<CarbHistory> = carbs(T0 to "40"), profile: Input<ProfileSnapshot> = profile(),
                       minute: (Long) -> Input<Int> = minuteAt) = FormulaInputs(action, doses, carbs, profile, minute)

    private fun List<FormulaCandidate>.of(terms: FormulaTerms, curve: InsulinCurve) = first { it.terms == terms && it.curve == curve }

    private fun anchor(at: Long = T0, mgDl: Int = 200) = BenchAnchor(GlucoseSample(at, mgDl), OutcomeContext.JUST_AFTER_EVENT)

    private fun flat(count: Int = 44) = OutcomeRecords(T0 + (count - 1) * STEP,
        Input.Provided(List(count) { GlucoseSample(T0 + it * STEP, 200) }),
        Input.Provided(EventLog(T0 - 3 * HOUR, listOf(T0))), Input.Provided(EventLog(T0 - 3 * HOUR, listOf(T0))))

    @Test fun theWholeFormulaIsTheAnchorMinusInsulinActedPlusCarbsAbsorbed() {
        val built = FormulaCandidates.build(inputs())
        val whole = built.of(FormulaTerms.INSULIN_AND_CARBS, InsulinCurve.LINEAR)
        val insulin = built.of(FormulaTerms.INSULIN_ONLY, InsulinCurve.LINEAR)
        assertEquals("formula:linear", whole.candidate.id)
        assertEquals("formula_insulin_only:linear", insulin.candidate.id)
        assertTrue(whole.profileCurve && whole.blocked.isEmpty())
        assertFalse(whole.usableForTreatment)
        // In 60 min 1 U acts (−50 mg/dL) and 10 g are absorbed (+50 mg/dL): 4 U cover 40 g exactly.
        assertEquals(200.0, whole.candidate.predictMgDl(anchor(), 60)!!, 1e-9)
        assertEquals(150.0, insulin.candidate.predictMgDl(anchor(), 60)!!, 1e-9)
        assertEquals(100.0, insulin.candidate.predictMgDl(anchor(), 120)!!, 1e-9)
        // Three hours later one hour of each is left: 1 U and 10 g, whatever the horizon beyond it.
        assertEquals(150.0, insulin.candidate.predictMgDl(anchor(T0 + 3 * HOUR), 120)!!, 1e-9)
        assertEquals(200.0, whole.candidate.predictMgDl(anchor(T0 + 3 * HOUR), 120)!!, 1e-9)
    }

    @Test fun theBenchMeasuresTheFormulaOnTheLocalRecords() {
        val built = FormulaCandidates.build(inputs())
        fun row(candidate: FormulaCandidate, horizon: Int) = (GlucoseOutcomes.bench(flat(), candidate.candidate).outcome as BenchOutcome.Measured)
            .rows.first { it.horizonMinutes == horizon && it.context == null }
        // Glucose stayed at 200: the whole formula is exact and the insulin term alone is 25 mg/dL low per half hour.
        val whole = row(built.of(FormulaTerms.INSULIN_AND_CARBS, InsulinCurve.LINEAR), 120)
        assertEquals(20, whole.cases)
        assertEquals(0.0, whole.errors!!.candidateMae, 1e-9)
        val alone = row(built.of(FormulaTerms.INSULIN_ONLY, InsulinCurve.LINEAR), 30)
        assertEquals(25.0, alone.errors!!.candidateMae, 1e-9)
        assertEquals(-25.0, alone.errors!!.candidateBias, 1e-9)
        assertEquals(0.0, alone.errors!!.persistenceMae, 1e-9)
    }

    @Test fun aDoseOrAMealNotedAfterTheAnchorIsNotKnownToIt() {
        val later = FormulaCandidates.build(inputs(doses = doses(T0 + HOUR to "4"), carbs = carbs(T0 + HOUR to "40")))
        assertEquals(200.0, later.of(FormulaTerms.INSULIN_ONLY, InsulinCurve.LINEAR).candidate.predictMgDl(anchor(), 120)!!, 0.0)
        assertEquals(200.0, later.of(FormulaTerms.INSULIN_AND_CARBS, InsulinCurve.LINEAR).candidate.predictMgDl(anchor(), 120)!!, 0.0)
    }

    @Test fun everyCurveIsACandidateAndOneThatNeedsAnAbsentPeakStatesNothing() {
        val built = FormulaCandidates.build(inputs())
        assertEquals(listOf("formula:linear", "formula_insulin_only:linear", "formula:walsh", "formula:bilinear", "formula:fiasp",
            "formula:novorapid"), built.map { it.candidate.id })
        assertEquals(listOf(true, true, false, false, false, false), built.map { it.profileCurve })
        val walsh = built.of(FormulaTerms.INSULIN_AND_CARBS, InsulinCurve.WALSH)
        assertEquals(listOf(NO_PEAK), walsh.blocked)
        assertNull(walsh.candidate.predictMgDl(anchor(), 60))
        val fiasp = built.of(FormulaTerms.INSULIN_AND_CARBS, InsulinCurve.FIASP)
        assertTrue(fiasp.blocked.isEmpty())
        assertTrue(fiasp.candidate.predictMgDl(anchor(), 60)!! != 200.0)
        // With a peak the profile declares, the peak curves are measured too.
        val peaked = FormulaCandidates.build(inputs(action = action(InsulinCurve.WALSH, Input.Provided(75))))
        assertTrue(peaked.all { it.blocked.isEmpty() })
        assertEquals("formula:walsh", peaked.first().candidate.id)
    }

    @Test fun cuttingTheHistoryToTheDosesThatCanStillActChangesNoValue() {
        val history = doses(T0 - 10 * HOUR to "6", T0 - 3 * HOUR to "2.5", T0 - 20 * MIN to "3", T0 + 30 * MIN to "9")
        val walsh = action(InsulinCurve.WALSH, Input.Provided(75))
        val candidate = FormulaCandidates.build(inputs(action = walsh, doses = history)).of(FormulaTerms.INSULIN_ONLY, InsulinCurve.WALSH)
        fun iob(at: Long): Double {
            val known = (history as Input.Provided).value.let { h ->
                h.copy(coveredUntilEpochMs = at, doses = h.doses.filter { it.administeredAtEpochMs <= T0 })
            }
            return (CandidateIob.calculate(IobRequest(at, walsh, Input.Provided(known))).outcome as IobOutcome.Computed).units
        }
        listOf(30, 60, 120).forEach { horizon ->
            assertEquals(200.0 - 50.0 * (iob(T0) - iob(T0 + horizon * MIN)), candidate.candidate.predictMgDl(anchor(), horizon)!!, 1e-9)
        }
    }

    @Test fun withoutInsulinActionThereIsNoCandidateAndAnUnreadableHistoryBlocksOnlyWhatNeedsIt() {
        val none = inputs(action = Input.Unavailable("profile.missing"))
        assertTrue(FormulaCandidates.build(none).isEmpty())
        assertEquals("profile.missing", FormulaCandidates.unavailable(none))
        assertNull(FormulaCandidates.unavailable(inputs()))
        val noCarbs = FormulaCandidates.build(inputs(carbs = Input.Unavailable("cob.history.unreadable")))
        assertEquals(listOf("cob.history.unreadable"), noCarbs.of(FormulaTerms.INSULIN_AND_CARBS, InsulinCurve.LINEAR).blocked)
        assertTrue(noCarbs.of(FormulaTerms.INSULIN_ONLY, InsulinCurve.LINEAR).blocked.isEmpty())
        val noDoses = FormulaCandidates.build(inputs(doses = Input.Unavailable("iob.history.tracking_not_started")))
        assertTrue(noDoses.all { "iob.history.tracking_not_started" in it.blocked })
        assertNull(noDoses.first().candidate.predictMgDl(anchor(), 30))
        val unconfirmed = FormulaCandidates.build(inputs(action = action(confirmed = false)))
        assertEquals(listOf("profile.unconfirmed"), unconfirmed.first().blocked)
    }

    @Test fun aProfileThatCannotGiveSensitivityOrRatioStatesNothingNeverADefault() {
        fun whole(inputs: FormulaInputs) = FormulaCandidates.build(inputs).of(FormulaTerms.INSULIN_AND_CARBS, InsulinCurve.LINEAR)
        fun alone(inputs: FormulaInputs) = FormulaCandidates.build(inputs).of(FormulaTerms.INSULIN_ONLY, InsulinCurve.LINEAR)
        val unconfirmed = inputs(profile = profile(confirmed = false))
        assertNull(whole(unconfirmed).candidate.predictMgDl(anchor(), 60))
        assertEquals("profile.unconfirmed", FormulaCandidates.profileCause(unconfirmed, T0))
        val mmol = inputs(profile = profile(unit = GlucoseUnitCode.MMOL_L))
        assertNull(alone(mmol).candidate.predictMgDl(anchor(), 60))
        assertEquals(FormulaCandidateRules.UNIT_NOT_TRACED, FormulaCandidates.profileCause(mmol, T0))
        val noRatio = inputs(profile = profile(ratio = whole(null)))
        assertNull(whole(noRatio).candidate.predictMgDl(anchor(), 60))
        assertEquals(150.0, alone(noRatio).candidate.predictMgDl(anchor(), 60)!!, 1e-9)
        assertEquals(FormulaCandidateRules.CARB_RATIO_INVALID, FormulaCandidates.profileCause(noRatio, T0))
        val zero = inputs(profile = profile(sensitivity = whole("0")))
        assertNull(alone(zero).candidate.predictMgDl(anchor(), 60))
        assertEquals(FormulaCandidateRules.SENSITIVITY_INVALID, FormulaCandidates.profileCause(zero, T0))
        val noZone = inputs(minute = { Input.Unavailable("profile.time_zone.not_configured") })
        assertNull(alone(noZone).candidate.predictMgDl(anchor(), 60))
        assertEquals("profile.time_zone.not_configured", FormulaCandidates.profileCause(noZone, T0))
        assertNull(FormulaCandidates.profileCause(inputs(), T0))
    }

    @Test fun theSensitivityIsTheOneOfTheLocalMinuteOfTheAnchor() {
        val halves = listOf(SegmentValue(0, 720, Input.Provided(Quantity("50"))), SegmentValue(720, 1440, Input.Provided(Quantity("30"))))
        val built = FormulaCandidates.build(inputs(profile = profile(sensitivity = halves), doses = doses(T0 to "4", T0 + 12 * HOUR to "4")))
        val alone = built.of(FormulaTerms.INSULIN_ONLY, InsulinCurve.LINEAR)
        assertEquals(150.0, alone.candidate.predictMgDl(anchor(), 60)!!, 1e-9)
        assertEquals(170.0, alone.candidate.predictMgDl(anchor(T0 + 12 * HOUR), 60)!!, 1e-9)
    }
}
