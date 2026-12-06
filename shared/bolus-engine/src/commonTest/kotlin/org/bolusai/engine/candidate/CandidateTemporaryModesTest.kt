package org.bolusai.engine.candidate

import org.bolusai.engine.autosens.TddBolus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR 0079: sick and alcohol modes in the single engine. Synthetic inputs only. The vectors are the worked examples of
 * the guidance cited in the ADR (NHS Scotland, TREND-UK), not Legacy captures: Legacy has no such rule.
 */
class CandidateTemporaryModesTest {
    private fun q(text: String) = Quantity(text)
    private fun units(outcome: StepOutcome) = (outcome as StepOutcome.Computed).units
    private fun causes(outcome: StepOutcome) = (outcome as StepOutcome.Blocked).causes
    private fun fact(result: CandidateResult, step: CandidateStep, key: String) =
        (result.step(step) as StepOutcome.Computed).facts.firstOrNull { it.key == key }?.value

    private val at = 2_000L + 10 * 3_600_000L
    private val minute = 60_000L

    private fun glucose(mgDl: String): Input<GlucoseValue> = Input.Provided(GlucoseValue(q(mgDl), GlucoseUnitCode.MG_DL,
        GlucoseOrigin.MANUAL_ENTRY, at - minute, measurementTimeVerified = false, sourceReference = "manual"))

    private fun ketones(mmol: String, ageMinutes: Long = 10): Input<KetoneReading> =
        Input.Provided(KetoneReading(q(mmol), at - ageMinutes * minute))

    private fun tdd(units: Double): Input<SickDayTdd> = Input.Provided(SickDayTdd(units, SickDayTdd.USUAL, 0))

    private fun sick(
        ketones: Input<KetoneReading> = Input.Unavailable(TemporaryModeCodes.KETONES_NOT_MEASURED),
        tdd: Input<SickDayTdd> = tdd(38.0),
        last: Input<LastSupplement> = Input.Provided(LastSupplement.NoneInLast(600)),
    ) = SickDayMode.On(at - 3_600_000L, ketones, tdd, last)

    /** The default request of the other engine tests, at [at], with [modes]. Round step 0.1 unless told. */
    private fun run(modes: TemporaryModes, glucose: Input<GlucoseValue> = glucose("250"), carbs: String = "60",
                    iob: String = "0", roundStep: String = "0.1", maxBolus: String = "15"): CandidateResult =
        CandidateEngine.calculate(request(carbs = carbs, glucose = glucose, iob = iob, roundStep = roundStep,
            maxBolus = maxBolus).copy(calculationAtEpochMs = at, modes = modes))

    private fun sickOnly(mode: SickDayMode) = TemporaryModes(sick = mode)

    @Test
    fun withBothModesOffTheResultAndFingerprintAreByteIdenticalToBefore() {
        // Captured on origin/main a652b80 before this change, from the same requests: input fingerprint (the SHA-256
        // of the canonical request) and SHA-256 of engine, rules, steps, total, warnings, rules not applied, delivery
        // and Autosens. Nothing of a request without a mode may change.
        val golden = listOf(
            request() to ("4beea9e1495f58fae9e07782f12988ff92afb1e856e265b443ef85924388baf8" to
                "247dbc20de995db818f51827ffe9133c9edf11b4125759088fdedf4aa41363b0"),
            request(carbs = "0", glucose = Input.Unavailable("glucose.missing")) to
                ("b496eef9cdbb337624081dfb3f3310599e2455c1c63d3c0041ea6a5789ab05d4" to
                    "bcb3a92898ed8d0be5152a4e507206dc28d7760d62459e51c874bd6dd5066924"),
            request(iob = "1.5", exercise = Input.Provided(ExercisePlan.Planned(45, ExerciseIntensity.HIGH))) to
                ("5654e48de6f53f4516120f1fd432db5bfe378e39c8a40d2e4616e21ee89b609c" to
                    "73e5a966b277e0653e3e639d1947e0b195b8fd2d057de824cffd5a0cfa628a7d"),
        )
        for ((r, expected) in golden) {
            for (request in listOf(r, r.copy(modes = TemporaryModes.OFF),
                r.copy(modes = TemporaryModes(SickDayMode.Off, AlcoholMode.Off)))) {
                val result = CandidateEngine.calculate(request)
                assertEquals(expected.first, result.inputFingerprintSha256)
                assertEquals(expected.second, EngineSha256.hex(("${result.engineVersion}|${result.ruleSetId}|" +
                    "${result.legacySha}|${result.steps}|${result.total}|${result.warnings}|${result.notApplied}|" +
                    "${result.delivery}|${result.sensitivityAdjustment}").encodeToByteArray()))
                assertNull(result.sickDay)
                assertNull(result.alcoholWithheldCorrectionUnits)
                assertTrue(CandidateCodec.encode(request).startsWith("codec=bolus-ai-next/candidate-request/v7\n"))
                assertFalse(CandidateCodec.encode(request).contains("mode"))
            }
        }
    }

    @Test
    fun nhsScotlandWorkedExampleGivesFourAndEightUnitsWithAStepOfOne() {
        // NHS Scotland: TDD 20 + 4 + 6 + 8 = 38 U; 10 % = 3.8 → 4 U; 20 % = 7.6 → 8 U. No meal, no IOB.
        val moderate = run(sickOnly(sick(ketones("2"), tdd(38.0))), carbs = "0", roundStep = "1")
        assertEquals(3.8, units(moderate.step(CandidateStep.CORRECTION)), 1e-12)
        assertEquals(4.0, units(moderate.total))
        assertEquals(0.10, moderate.sickDay?.fraction)
        val high = run(sickOnly(sick(ketones("3.5"), tdd(38.0))), carbs = "0", roundStep = "1")
        assertEquals(7.6, units(high.step(CandidateStep.CORRECTION)), 1e-12)
        assertEquals(8.0, units(high.total))
        assertEquals(0.20, high.sickDay?.fraction)
        assertTrue(TemporaryModeCodes.SUPPLEMENT_APPLIED in high.warnings)
        assertFalse(high.usableForTreatment)
    }

    @Test
    fun trendUkTableRowsAtTheirTensMatchTheirDoses() {
        // TREND-UK: TDD up to 14 → 1/2 U; 15–24 → 2/4; 25–34 → 3/6; 35–44 → 4/8; 45–54 → 5/10. Inside each band the
        // table rounds its own way; at the tens the percentage gives exactly its doses.
        for ((tddU, moderate, high) in listOf(Triple(10.0, 1.0, 2.0), Triple(20.0, 2.0, 4.0), Triple(30.0, 3.0, 6.0),
            Triple(40.0, 4.0, 8.0), Triple(50.0, 5.0, 10.0))) {
            assertEquals(moderate, units(run(sickOnly(sick(ketones("1.5"), tdd(tddU))), carbs = "0", roundStep = "1").total),
                "$tddU moderate")
            assertEquals(high, units(run(sickOnly(sick(ketones("3.1"), tdd(tddU))), carbs = "0", roundStep = "1").total),
                "$tddU high")
        }
        // Above 54 U TREND-UK says to contact the team; the DAFNE percentage still applies.
        val large = run(sickOnly(sick(ketones("2"), tdd(60.0))), carbs = "0", roundStep = "1")
        assertEquals(6.0, units(large.total))
        assertTrue(TemporaryModeCodes.TDD_ABOVE_TREND_TABLE in large.warnings)
    }

    @Test
    fun theSupplementReplacesTheCorrectionKeepsTheMealAndIgnoresIob() {
        // 60 g at 10 g/U = 6 U meal; 250 mg/dL against 110 at 40 would be 3.5 U of correction, minus 2 U of IOB.
        val plain = run(sickOnly(sick()), iob = "2")
        assertEquals(6.0 + 1.5, units(plain.total), 1e-9)
        val supplemented = run(sickOnly(sick(ketones("2.4"), tdd(38.0))), iob = "2")
        assertEquals(3.8, units(supplemented.step(CandidateStep.CORRECTION)), 1e-12)
        // Not limited by the maximum correction (5 U in the profile) nor reduced by the IOB.
        assertEquals(0.0, fact(supplemented, CandidateStep.IOB, "iob_applied_to_correction_u"))
        assertEquals(1.0, fact(supplemented, CandidateStep.IOB, "sick_supplement_not_reduced_by_iob"))
        assertEquals(9.8, units(supplemented.total), 1e-9)
        assertEquals(3.8, supplemented.sickDay?.supplementUnits!!, 1e-12)
        assertTrue(TemporaryModeCodes.CONTACT_TEAM in supplemented.warnings)
    }

    @Test
    fun theSupplementIsCappedByTheMaximumBolus() {
        val capped = run(sickOnly(sick(ketones("4"), tdd(60.0))), maxBolus = "15")
        // 6 U meal + 12 U supplement = 18 U, cut to 15.
        assertEquals(15.0, units(capped.total))
        assertTrue(Warnings.MAX_BOLUS_LIMITED in capped.warnings)
        assertTrue(TemporaryModeCodes.URGENT_HELP in capped.warnings)
    }

    @Test
    fun ketoneBoundariesAreOnePointFiveAndThree() {
        assertEquals(TemporaryModeCodes.KETONES_BELOW_SUPPLEMENT, run(sickOnly(sick(ketones("1.49")))).sickDay?.decision)
        assertEquals(0.10, run(sickOnly(sick(ketones("1.5")))).sickDay?.fraction)
        assertEquals(0.10, run(sickOnly(sick(ketones("3")))).sickDay?.fraction)
        assertEquals(0.20, run(sickOnly(sick(ketones("3.01")))).sickDay?.fraction)
        // 3.0 is still 10 % (DAFNE «1.5–3.0») but already the emergency notice (TREND-UK «3 mmol/L or higher»).
        assertEquals(0.10, run(sickOnly(sick(ketones("3")))).sickDay?.fraction)
        assertTrue(TemporaryModeCodes.URGENT_HELP in run(sickOnly(sick(ketones("3")))).warnings)
        assertTrue(TemporaryModeCodes.CONTACT_TEAM in run(sickOnly(sick(ketones("2.99")))).warnings)
        assertTrue(TemporaryModeCodes.URGENT_HELP in run(sickOnly(sick(ketones("3.01")))).warnings)
        // Below 1.5 nothing is added: the ordinary calculation, without notices.
        val minor = run(sickOnly(sick(ketones("1"))))
        assertEquals(units(run(TemporaryModes.OFF).total), units(minor.total))
        assertFalse(minor.warnings.any { it.startsWith("sick.notice") || it.startsWith("sick.supplement") })
    }

    @Test
    fun glucoseBoundaryIsElevenMillimolesAs198MgDl() {
        val at198 = run(sickOnly(sick(ketones("2"))), glucose = glucose("198"))
        assertEquals(TemporaryModeCodes.SUPPLEMENT_GLUCOSE_NOT_ABOVE, at198.sickDay?.decision)
        assertTrue(TemporaryModeCodes.CARBS_AND_FLUIDS in at198.warnings)
        // The ordinary correction applies, (198 − 110) / 40 = 2.2 U.
        assertEquals(2.2, units(at198.step(CandidateStep.CORRECTION)), 1e-12)
        assertEquals(TemporaryModeCodes.SUPPLEMENT_APPLIED, run(sickOnly(sick(ketones("2"))), glucose = glucose("199")).sickDay?.decision)
    }

    @Test
    fun blankKetonesAreNeverZeroAndAskForAMeasureAboveEleven() {
        val blank = run(sickOnly(sick()))
        assertEquals(TemporaryModeCodes.KETONES_NOT_MEASURED, blank.sickDay?.decision)
        assertNull(blank.sickDay?.ketonesMmolL)
        assertTrue(TemporaryModeCodes.MEASURE_KETONES in blank.warnings)
        assertEquals(6.0 + 3.5, units(blank.total), 1e-9)
        assertFalse(TemporaryModeCodes.MEASURE_KETONES in run(sickOnly(sick()), glucose = glucose("150")).warnings)
        // Older than the 2-hour recheck, or measured after the calculation: as not measured.
        val old = run(sickOnly(sick(ketones("2.5", ageMinutes = 121))))
        assertEquals(TemporaryModeCodes.KETONES_OLDER_THAN_RECHECK, old.sickDay?.ketonesCode)
        assertNull(old.sickDay?.supplementUnits)
        assertTrue(TemporaryModeCodes.MEASURE_KETONES in old.warnings)
        assertEquals(TemporaryModeCodes.SUPPLEMENT_APPLIED, run(sickOnly(sick(ketones("2.5", ageMinutes = 120)))).sickDay?.decision)
        assertEquals(TemporaryModeCodes.KETONES_IN_THE_FUTURE,
            run(sickOnly(sick(ketones("2.5", ageMinutes = -1)))).sickDay?.ketonesCode)
    }

    @Test
    fun typedKetonesThatCannotBeReadBlockTheCorrection() {
        val result = run(sickOnly(sick(Input.Unavailable("sick.ketones.invalid"))))
        assertEquals(listOf("sick.ketones.invalid"), causes(result.step(CandidateStep.CORRECTION)))
        assertTrue(result.total is StepOutcome.Blocked)
        assertNull(result.sickDay?.supplementUnits)
    }

    @Test
    fun withoutUsableGlucoseThereIsNoSupplement() {
        val none = run(sickOnly(sick(ketones("2.5"))), glucose = Input.Unavailable("glucose.dexcom_presentation.expired"))
        assertEquals(TemporaryModeCodes.SUPPLEMENT_GLUCOSE_UNAVAILABLE, none.sickDay?.decision)
        assertTrue(TemporaryModeCodes.CARBS_AND_FLUIDS in none.warnings)
        assertEquals(6.0, units(none.total))
        // A glucose in a unit the rules do not trace blocks, as without the mode.
        val mmol = run(sickOnly(sick(ketones("2.5"))), glucose = Input.Provided(GlucoseValue(q("14"), GlucoseUnitCode.MMOL_L,
            GlucoseOrigin.MANUAL_ENTRY, at - minute, false, "manual")))
        assertNull(mmol.sickDay?.supplementUnits)
        assertTrue(mmol.total is StepOutcome.Blocked)
    }

    @Test
    fun anUnknownTddBlocksTheCorrectionWithItsCause() {
        val result = run(sickOnly(sick(ketones("2"), Input.Unavailable("sick_tdd.basal_missing_days"))))
        assertEquals(listOf("sick_tdd.basal_missing_days"), causes(result.step(CandidateStep.CORRECTION)))
        assertTrue(result.total is StepOutcome.Blocked)
        // Without ketones in the band the TDD is not read at all.
        assertTrue(run(sickOnly(sick(ketones("1"), Input.Unavailable("sick_tdd.x")))).total is StepOutcome.Computed)
    }

    @Test
    fun aSupplementLessThanTwoHoursAgoWithholdsTheNextUntilItsTime() {
        val recent = run(sickOnly(sick(ketones("2"), last = Input.Provided(LastSupplement.MinutesAgo(90)))))
        assertEquals(TemporaryModeCodes.SUPPLEMENT_INTERVAL, recent.sickDay?.decision)
        assertEquals(at + 30 * minute, recent.sickDay?.supplementPossibleAtEpochMs)
        assertEquals(0.0, units(recent.step(CandidateStep.CORRECTION)))
        assertEquals(6.0, units(recent.total))
        assertEquals(TemporaryModeCodes.SUPPLEMENT_APPLIED,
            run(sickOnly(sick(ketones("2"), last = Input.Provided(LastSupplement.MinutesAgo(120))))).sickDay?.decision)
        // A ledger younger than two hours computes with what it has (ADR 0055); an unknown one withholds.
        assertEquals(TemporaryModeCodes.SUPPLEMENT_APPLIED,
            run(sickOnly(sick(ketones("2"), last = Input.Provided(LastSupplement.NoneInLast(30))))).sickDay?.decision)
        assertEquals(TemporaryModeCodes.SUPPLEMENT_LAST_UNKNOWN,
            run(sickOnly(sick(ketones("2"), last = Input.Unavailable("sick.last_supplement.unreadable")))).sickDay?.decision)
    }

    @Test
    fun alcoholWithholdsAPositiveCorrectionOnlyAndKeepsTheMeal() {
        val alcohol = TemporaryModes(alcohol = AlcoholMode.On(at - 3_600_000L))
        val high = run(alcohol)
        assertEquals(0.0, units(high.step(CandidateStep.CORRECTION)))
        assertEquals(3.5, high.alcoholWithheldCorrectionUnits!!, 1e-12)
        assertEquals(6.0, units(high.total))
        assertTrue(TemporaryModeCodes.ALCOHOL_CORRECTION_WITHHELD in high.warnings)
        // Below target the negative correction still applies: (90 − 110) / 40 = −0.5 U.
        val low = run(alcohol, glucose = glucose("90"))
        assertEquals(-0.5, units(low.step(CandidateStep.CORRECTION)), 1e-12)
        assertEquals(5.5, units(low.total), 1e-9)
        assertNull(low.alcoholWithheldCorrectionUnits)
        assertFalse(TemporaryModeCodes.ALCOHOL_CORRECTION_WITHHELD in low.warnings)
        // With both modes, the alcohol rule withholds the sick-day supplement too.
        val both = run(TemporaryModes(sick(ketones("2")), AlcoholMode.On(at)))
        assertEquals(TemporaryModeCodes.SUPPLEMENT_WITHHELD_BY_ALCOHOL, both.sickDay?.decision)
        assertEquals(6.0, units(both.total))
    }

    @Test
    fun alcoholLastsTwentyFourHours() {
        val start = 1_000_000L
        assertTrue(TemporaryModeRules.alcoholActiveAt(start, start))
        assertTrue(TemporaryModeRules.alcoholActiveAt(start, start + TemporaryModeRules.ALCOHOL_DURATION_MS - 1))
        assertFalse(TemporaryModeRules.alcoholActiveAt(start, start + 24 * 3_600_000L))
        assertFalse(TemporaryModeRules.alcoholActiveAt(start, start - 1))
    }

    @Test
    fun aModeOnIsTracedInTheFingerprintUnderCodecV8() {
        val text = CandidateCodec.encode(request().copy(modes = TemporaryModes(sick(ketones("2")), AlcoholMode.On(5L))))
        assertTrue(text.startsWith("codec=bolus-ai-next/candidate-request/v8\n"))
        assertTrue("modes_rule_set=${TemporaryModeRules.ID}" in text)
        assertTrue("sick.ketones=2:measured_ms=" in text)
        assertTrue("sick.tdd=" in text && ":usual_daily_dose:days=0" in text)
        assertTrue("alcohol_mode=on:started_ms=5" in text)
        assertNotEquals(CandidateEngine.calculate(request()).inputFingerprintSha256,
            CandidateEngine.calculate(request().copy(modes = TemporaryModes(alcohol = AlcoholMode.On(5L)))).inputFingerprintSha256)
    }

    @Test
    fun theTddIsTheUsualDoseElseTheWeekOfBolusAndBasal() {
        val now = 10 * 86_400_000L
        val day = 86_400_000L
        assertEquals(SickDayTdd(40.0, SickDayTdd.USUAL, 0), (SickDayTddRule.resolve(now, Input.Provided(40.0),
            Input.Unavailable("x.y"), Input.Unavailable("x.y")) as Input.Provided).value)
        // Two days of 12 U of bolus each, with 18 and 20 U of basal: (30 + 32) / 2 = 31 U.
        val boluses = Input.Provided(listOf(TddBolus(now - day / 2, 12.0), TddBolus(now - day - day / 2, 12.0)))
        val week = SickDayTddRule.resolve(now, Input.Provided(null), boluses, Input.Provided(mapOf(0 to 18.0, 1 to 20.0)))
        assertEquals(SickDayTdd(31.0, SickDayTdd.WEEK_MEAN, 2), (week as Input.Provided).value)
        // A day with bolus but no basal noted is not a total daily dose.
        assertEquals(Input.Unavailable(TemporaryModeCodes.TDD_BASAL_MISSING),
            SickDayTddRule.resolve(now, Input.Provided(null), boluses, Input.Provided(mapOf(0 to 18.0))))
        assertEquals(Input.Unavailable(TemporaryModeCodes.TDD_NO_HISTORY),
            SickDayTddRule.resolve(now, Input.Provided(null), Input.Provided(emptyList()), Input.Provided(emptyMap())))
        assertEquals(Input.Unavailable("autosens.doses.unreadable"),
            SickDayTddRule.resolve(now, Input.Provided(null), Input.Unavailable("autosens.doses.unreadable"), Input.Provided(emptyMap())))
    }
}
