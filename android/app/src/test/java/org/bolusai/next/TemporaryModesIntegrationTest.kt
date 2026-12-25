package org.bolusai.next

import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalLogState
import org.bolusai.engine.candidate.AlcoholMode
import org.bolusai.engine.candidate.CandidateCodec
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.KetoneMeasure
import org.bolusai.engine.candidate.KetoneReading
import org.bolusai.engine.candidate.UrineKetoneLevel
import org.bolusai.engine.candidate.LastBolus
import org.bolusai.engine.candidate.LastSupplement
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.candidate.SickDayMode
import org.bolusai.engine.candidate.SickDayTdd
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.engine.candidate.TemporaryModeCodes
import org.bolusai.engine.candidate.TemporaryModes
import org.bolusai.insulin.DoseHistoryLog
import org.bolusai.insulin.DoseMode
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.InMemoryDoseLedger
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.InMemoryMealLog
import org.bolusai.meallog.MealHistoryLog
import org.bolusai.meallog.MealMode
import org.bolusai.meallog.MealNote
import org.bolusai.next.application.AutosensInputs
import org.bolusai.next.application.CalculationAudit
import org.bolusai.next.application.InMemoryTemporaryModeStore
import org.bolusai.next.application.IsfCheckInputs
import org.bolusai.next.application.KetoneTest
import org.bolusai.next.application.SickReminderRules
import org.bolusai.next.application.TemporaryModeInputs
import org.bolusai.next.application.TemporaryModeRead
import org.bolusai.next.application.TemporaryModeState
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.TestCalculationForm
import org.bolusai.next.ui.TemporaryModeModel
import org.bolusai.next.ui.TemporaryModeText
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.time.ZoneId

/**
 * ADR 0079: the sick and alcohol modes in Bolo, the registers and the audit. Synthetic profile and registers only.
 * With both modes off the request, its fingerprint and the audit are those of before, byte for byte.
 */
class TemporaryModesIntegrationTest {
    private val now = 1_796_000_000_000L
    private val minute = 60_000L
    private val hour = 3_600_000L

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    private fun profile(vararg extra: Pair<ProfileLimit, String>): ProfileGateState {
        var content = ProfileContent(2, Setting.Declared(GlucoseUnit.MG_DL), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
                ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("50")),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))),
            mapOf(ProfileLimit.ROUND_STEP to entered("0.1"), ProfileLimit.MAX_BOLUS to entered("15"),
                ProfileLimit.MAX_CORRECTION to entered("5")))
            .withLimit(ProfileLimit.MAX_IOB, entered("0")).withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, entered("0"))
            .withLimit(ProfileLimit.INSULIN_DIA, entered("4")).withLimit(ProfileLimit.INSULIN_PEAK, entered("75"))
            .withInsulinCurve(Setting.Declared(InsulinCurveCode.LINEAR))
        extra.forEach { (limit, text) -> content = content.withLimit(limit, entered(text)) }
        val version = ProfileVersion(1, content, ProfileCodec.sha256(content), ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = listOf(ConfirmationEvent(1, OperationId("00000000-0000-4000-8000-000000000001"),
            ConfirmationEventKind.CONFIRM, ConfirmationContract.CURRENT, 1, version.contentSha256, null, 0, 2L,
            "test/synthetic"))
        return ProfileGateState.of((ProfileRecord.validate(listOf(version), events) as ProfileRecordRead.Loaded).record,
            TimeZoneRules { true })
    }

    private val form = TestCalculationForm(carbs = "60", fiber = "0", fat = "0", protein = "0", glucoseMgDl = "250",
        glucoseEnteredAtEpochMs = now - minute, iobUnits = "0.5")

    private fun sha256(text: String) =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    @Test fun withTheModesOffTheRequestAndTheAuditAreByteIdenticalToBefore() {
        // First captured on origin/main a652b80, before the modes existed, from this very profile, form and instant.
        // Captured again for engine 0.12.0-candidate (ADR 0082): with the version left at 0.11.0-candidate the hashes
        // of a652b80 still matched after the changes of ADR 0082, so the version is the only thing that moved them.
        // Captured again for engine 0.13.0-candidate and rule set v7 (ADR 0085), for the same reason: with both left at
        // 0.12.0-candidate and v6 the hashes above still matched after the maximum-bolus change.
        // Captured again for engine 0.14.0-candidate (ADR 0097): this request has no dose ledger, so the Walsh curve
        // never enters it; the engine version is the only thing that moved the hashes.
        // Captured again for engine 0.15.0-candidate, rule set v8 and codec v9 (ADR 0127): with the fibre no longer
        // deducted and versions, codec and facts left as they were, the hashes above still matched.
        val gate = profile()
        for (modes in listOf(TemporaryModes.OFF, TemporaryModeInputs.modes(now, TemporaryModeState.OFF, form,
                { error("the TDD is never read with sick mode off") }, null),
            TemporaryModeInputs.modes(now, TemporaryModeState(null, now - 25 * hour), form, { error("never") }, null))) {
            val request = TestCalculation.request(now, gate, null, null, form, modes = modes)
            val record = CalculationAudit.record(request, TestCalculation.calculate(request), null, null)
            assertEquals("f7968eccbc69b121173af20fd85efb0866f0dfda6fec35265c073d32c9a5d510", sha256(record.requestText))
            assertEquals("296db02fc6989b68ddd13a0a2c96f0f0d23b1297ddb2499df6813d61ac63d846", sha256(record.resultText))
        }
        assertEquals(TestCalculation.dependencies(gate, null, null, form),
            TestCalculation.dependencies(gate, null, null, form, modes = TemporaryModeState.OFF.activeAt(now)))
    }

    @Test fun sickModeAddsTheSupplementAndTheAuditSaysWhy() {
        val ledger = DoseHistoryLog(InMemoryDoseLedger(), { now - 10 * hour }, "test/synthetic")
        ledger.startTracking("t")
        val doses = ledger.read()
        val state = TemporaryModeState(now - hour, null)
        val typed = form.copy(ketoneTest = KetoneTest.BLOOD, ketones = "2,4", ketonesEnteredAtEpochMs = now - 5 * minute)
        val gate = profile(ProfileLimit.TDD_TYPICAL to "38")
        val modes = TemporaryModeInputs.modes(now, state, typed, { AutosensInputs.sickDayTdd(now, gate, doses, null) }, doses)
        val request = TestCalculation.request(now, gate, null, null, typed, doses, modes = modes)
        val result = TestCalculation.calculate(request)
        assertEquals(3.8, result.sickDay?.supplementUnits!!, 1e-9)
        assertEquals(SickDayTdd(38.0, SickDayTdd.USUAL, 0), result.sickDay?.tdd)
        // 6 U of meal plus 3.8 U of supplement; the manual IOB of 0.5 U does not reduce it.
        assertEquals(9.8, (result.total as StepOutcome.Computed).units, 1e-9)
        assertFalse(result.usableForTreatment)
        val record = CalculationAudit.record(request, result, null, null)
        assertTrue(record.requestText.startsWith("codec=bolus-ai-next/candidate-request/v10\n"))
        assertTrue(record.resultText.startsWith("codec=${CalculationAudit.RESULT_CODEC_MODES}\n"))
        assertTrue("modes.sick.decision=${TemporaryModeCodes.SUPPLEMENT_APPLIED}\n" in record.resultText)
        assertTrue("modes.sick.tdd=38.0:usual_daily_dose:days=0\n" in record.resultText)
        assertTrue("modes.sick.supplement_u=" in record.resultText)
        assertEquals("3.8", TemporaryModeInputs.supplementText(result.sickDay?.supplementUnits))
        assertEquals(listOf("Suplemento por cetonas: 3,8 U (10 % de la dosis diaria) en lugar de la corrección"),
            TemporaryModeText.resultLines(result, ZoneId.of("Europe/Madrid")))
        assertEquals("Dosis diaria total del suplemento: 38 U, dosis diaria habitual de Ajustes → Cálculo",
            TemporaryModeText.tddLine(result))
    }

    @Test fun alcoholModeWithholdsTheCorrectionAndEndsAfterADay() {
        val gate = profile()
        val on = TemporaryModeState(null, now - 23 * hour)
        val result = TestCalculation.calculate(TestCalculation.request(now, gate, null, null, form,
            modes = TemporaryModeInputs.modes(now, on, form, { error("never") }, null)))
        // (250 - 110) / 50 = 2.8 U of correction, withheld.
        assertEquals(2.8, result.alcoholWithheldCorrectionUnits!!, 1e-9)
        assertTrue(TemporaryModeCodes.ALCOHOL_CORRECTION_WITHHELD in result.warnings)
        assertEquals(AlcoholMode.On(now - 23 * hour), TemporaryModeInputs.modes(now, on, form, { error("never") }, null).alcohol)
        assertEquals(AlcoholMode.Off, TemporaryModeInputs.modes(now + hour, on, form, { error("never") }, null).alcohol)
        assertNull(on.activeAt(now + hour))
        assertEquals(setOf(DoseMode.ALCOHOL), TemporaryModeInputs.doseModes(on, now))
        assertEquals(emptySet<DoseMode>(), TemporaryModeInputs.doseModes(on, now + hour))
        assertEquals(emptySet<MealMode>(), TemporaryModeInputs.mealModes(null, now))
    }

    @Test fun ketonesAreNeverZeroAndTheirInstantIsWhenTyped() {
        assertEquals(Input.Unavailable(TemporaryModeCodes.KETONES_NOT_MEASURED), TemporaryModeInputs.ketones(form))
        assertEquals(Input.Unavailable(TemporaryModeInputs.KETONES_INVALID),
            TemporaryModeInputs.ketones(form.copy(ketoneTest = KetoneTest.BLOOD, ketones = "alto", ketonesEnteredAtEpochMs = now)))
        assertEquals(Input.Unavailable(TemporaryModeInputs.KETONES_TIME_UNKNOWN), TemporaryModeInputs.ketones(form.copy(ketoneTest = KetoneTest.BLOOD, ketones = "2")))
        assertEquals(Input.Provided(KetoneReading(KetoneMeasure.Blood(Quantity("1.5")), now)),
            TemporaryModeInputs.ketones(form.copy(ketoneTest = KetoneTest.BLOOD, ketones = "1,5", ketonesEnteredAtEpochMs = now)))
        // Blood typed but «Sin medir» chosen, a blank blood value or an unread strip: not measured.
        assertEquals(Input.Unavailable(TemporaryModeCodes.KETONES_NOT_MEASURED),
            TemporaryModeInputs.ketones(form.copy(ketones = "2", ketonesEnteredAtEpochMs = now)))
        assertEquals(Input.Unavailable(TemporaryModeCodes.KETONES_NOT_MEASURED),
            TemporaryModeInputs.ketones(form.copy(ketoneTest = KetoneTest.BLOOD, ketonesEnteredAtEpochMs = now)))
        assertEquals(Input.Unavailable(TemporaryModeCodes.KETONES_NOT_MEASURED),
            TemporaryModeInputs.ketones(form.copy(ketoneTest = KetoneTest.URINE, ketonesEnteredAtEpochMs = now)))
        assertEquals(Input.Provided(KetoneReading(KetoneMeasure.Urine(UrineKetoneLevel.PLUS_2), now)),
            TemporaryModeInputs.ketones(form.copy(ketoneTest = KetoneTest.URINE, urineKetones = UrineKetoneLevel.PLUS_2,
                ketonesEnteredAtEpochMs = now)))
        // An unreadable value blocks the correction with its cause, in plain words on screen.
        val result = TestCalculation.calculate(TestCalculation.request(now, profile(), null, null,
            form.copy(ketoneTest = KetoneTest.BLOOD, ketones = "alto", ketonesEnteredAtEpochMs = now), modes = TemporaryModes(
                SickDayMode.On(now - hour, TemporaryModeInputs.ketones(form.copy(ketoneTest = KetoneTest.BLOOD, ketones = "alto", ketonesEnteredAtEpochMs = now)),
                    Input.Provided(SickDayTdd(40.0, SickDayTdd.USUAL, 0)), Input.Provided(LastSupplement.NoneInLast(60))))))
        assertTrue(result.total is StepOutcome.Blocked)
        assertEquals(listOf("Las cetonas no son un número válido"), TestCalculationText.blockedCauses(result))
    }

    @Test fun theLastSupplementComesFromTheLedger() {
        var clock = now - 5 * hour
        val ledger = DoseHistoryLog(InMemoryDoseLedger(), { clock }, "test/synthetic")
        assertEquals(Input.Unavailable(TemporaryModeInputs.LAST_SUPPLEMENT_PENDING), TemporaryModeInputs.lastSupplement(now, null))
        assertEquals(Input.Unavailable(TemporaryModeInputs.LAST_SUPPLEMENT_UNREADABLE),
            TemporaryModeInputs.lastSupplement(now, LedgerRead.Failed("x")))
        assertEquals(Input.Unavailable(TemporaryModeInputs.LAST_SUPPLEMENT_NOT_STARTED),
            TemporaryModeInputs.lastSupplement(now, ledger.read()))
        ledger.startTracking("t")
        clock = now - 4 * hour
        ledger.noteDose("plain", "3", DoseOrigin.USER_NOTE, null, modes = setOf(DoseMode.SICK))
        assertEquals(Input.Provided(LastSupplement.NoneInLast(300)), TemporaryModeInputs.lastSupplement(now, ledger.read()))
        clock = now - 90 * minute
        val record = org.bolusai.insulin.CalculationRecord("a".repeat(64), "request", "result")
        ledger.noteDose("supp", "8", DoseOrigin.TEST_CALCULATION, record, "8", modes = setOf(DoseMode.SICK),
            sickSupplementUnitsText = "3.8")
        assertEquals(Input.Provided(LastSupplement.MinutesAgo(90)), TemporaryModeInputs.lastSupplement(now, ledger.read()))
    }

    @Test fun theSickDayTddIsTheUsualDoseElseTheWeekWithItsCause() {
        val ledger = DoseHistoryLog(InMemoryDoseLedger(), { now - 9 * 24 * hour }, "test/synthetic")
        ledger.startTracking("t")
        val noBasal = BasalLogRead.Available(BasalLogState.EMPTY)
        assertEquals(Input.Provided(SickDayTdd(40.0, SickDayTdd.USUAL, 0)),
            AutosensInputs.sickDayTdd(now, profile(ProfileLimit.TDD_TYPICAL to "40"), ledger.read(), null))
        assertEquals(Input.Unavailable(TemporaryModeCodes.TDD_NO_HISTORY), AutosensInputs.sickDayTdd(now, profile(), ledger.read(), noBasal))
        assertEquals(Input.Unavailable("sick.tdd.doses.unreadable"),
            AutosensInputs.sickDayTdd(now, profile(), LedgerRead.Failed("x"), noBasal))
        assertEquals(Input.Unavailable("sick.tdd.basal.read_pending"), AutosensInputs.sickDayTdd(now, profile(), ledger.read(), null))
        assertTrue(TemporaryModeText.cause("sick.tdd.basal.read_pending")!!.contains("dosis diaria"))
    }

    @Test fun recordsUnderAModeAreLeftOutOfTheAnalysesAsTheirNotesWouldBe() {
        assertEquals("nota", IsfCheckInputs.notes("nota", emptyList()))
        assertNull(IsfCheckInputs.notes(null, emptyList()))
        assertEquals("nota sick alcohol", IsfCheckInputs.notes("nota", listOf("sick", "alcohol")))
        var clock = now - hour
        val doses = DoseHistoryLog(InMemoryDoseLedger(), { clock }, "test/synthetic")
        val meals = MealHistoryLog(InMemoryMealLog(), { clock }, "test/synthetic")
        doses.startTracking("t")
        meals.startTracking("t")
        clock = now - 30 * minute
        doses.noteDose("d1", "2", DoseOrigin.USER_NOTE, null, modes = setOf(DoseMode.SICK))
        meals.noteMeal("m1", MealNote("20"), modes = setOf(MealMode.ALCOHOL))
        val treatments = (IsfCheckInputs.treatments(doses.read(), meals.read(), ZoneId.of("Europe/Madrid")) as Input.Provided).value
        assertEquals(setOf("sick", "alcohol"), treatments.map { it.notes }.toSet())
    }

    @Test fun theSwitchesAreStoredAndTheReminderFollowsSickMode() {
        val model = TemporaryModeModel(InMemoryTemporaryModeStore())
        assertTrue(model.setSick(true, now))
        assertTrue(model.setAlcohol(true, now + minute))
        assertEquals(TemporaryModeRead.Available(TemporaryModeState(now, now + minute)), model.state)
        assertTrue(model.setSick(false, now + 2 * minute))
        assertEquals(TemporaryModeState(null, now + minute), TemporaryModeInputs.state(model.state))
        assertEquals(now + 2 * hour, SickReminderRules.nextAfter(now, now))
        assertEquals(now + 4 * hour, SickReminderRules.nextAfter(now, now + 2 * hour))
        assertEquals(now + 2 * hour, SickReminderRules.nextAfter(now, now - minute))
        val zone = ZoneId.of("Europe/Madrid")
        assertEquals(listOf("home:alcohol_mode"), TemporaryModeText.homeLines(model.state, now + 2 * minute, zone).map { it.first })
        assertEquals(emptyList<String>(), TemporaryModeText.homeLines(model.state, now + 25 * hour, zone).map { it.first })
        assertEquals("Ninguno", TemporaryModeText.summary(TemporaryModeRead.Available(TemporaryModeState.OFF), now, zone))
        // Unknown modes are never «off»: nothing is switched and the cause is kept for the screen.
        val failing = TemporaryModeModel(object : org.bolusai.next.application.TemporaryModeStore {
            override fun read(): TemporaryModeRead = TemporaryModeRead.Failed("temporary_modes.read_failed")
            override fun save(state: TemporaryModeState): String? = error("never saved")
            override fun close() = Unit
        })
        assertFalse(failing.setSick(true, now))
        assertEquals("temporary_modes.read_failed", failing.rejection)
        assertEquals(listOf("home:modes_unreadable"), TemporaryModeText.homeLines(failing.state, now, zone).map { it.first })
    }

    @Test fun noScreenTextOfTheModesNamesAnotherApp() {
        val texts = TemporaryModeText.SICK_ADVICE + TemporaryModeText.ALCOHOL_ADVICE + listOf(TemporaryModeText.TITLE,
            TemporaryModeText.KETONES_HELP) + listOf(TemporaryModeCodes.URGENT_HELP, TemporaryModeCodes.CONTACT_TEAM,
            TemporaryModeCodes.SUPPLEMENT_APPLIED).map { TemporaryModeText.warning(it)!! }
        assertTrue(texts.none { Regex("bolus_ai|Legacy|Hermes", RegexOption.IGNORE_CASE).containsMatchIn(it) })
        assertEquals("Riesgo alto de cetoacidosis: busca ayuda urgente", TemporaryModeText.warning(TemporaryModeCodes.URGENT_HELP))
        assertTrue(CandidateCodec.encode(TestCalculation.request(now, profile(), null, null, form)).contains("v9"))
    }
    @Test fun aUrineStripAndTheNoMeterDoseAreTracedInTheAudit() {
        val gate = profile(ProfileLimit.TDD_TYPICAL to "38")
        val state = TemporaryModeState(now - hour, null)
        val strip = form.copy(ketoneTest = KetoneTest.URINE, urineKetones = UrineKetoneLevel.PLUS_3,
            ketonesEnteredAtEpochMs = now - minute)
        val ledger = DoseHistoryLog(InMemoryDoseLedger(), { now - 10 * hour }, "test/synthetic")
        ledger.startTracking("t")
        val doses = ledger.read()
        val urine = TestCalculation.request(now, gate, null, null, strip, doses, modes = TemporaryModeInputs.modes(now,
            state, strip, { AutosensInputs.sickDayTdd(now, gate, doses, null) }, doses))
        val urineResult = TestCalculation.calculate(urine)
        assertEquals(7.6, urineResult.sickDay?.supplementUnits!!, 1e-9)
        assertTrue("modes.sick.ketones=urine:plus_3\n" in CalculationAudit.record(urine, urineResult, null, null).resultText)
        // The ledger has no dose in its 10 hours: the no-meter STAT of 10 % applies once.
        val blank = form.copy(ketonesEnteredAtEpochMs = null)
        val stat = TestCalculation.request(now, gate, null, null, blank, doses, modes = TemporaryModeInputs.modes(now,
            state, blank, { AutosensInputs.sickDayTdd(now, gate, doses, null) }, doses))
        assertEquals(LastBolus.NoneInLast(600), (stat.lastBolus as Input.Provided).value)
        val statResult = TestCalculation.calculate(stat)
        assertEquals(TemporaryModeCodes.NO_METER_STAT_APPLIED, statResult.sickDay?.decision)
        assertEquals(listOf("Dosis extra sin medir cetonas: 3,8 U (10 % de la dosis diaria) en lugar de la corrección"),
            TemporaryModeText.resultLines(statResult, ZoneId.of("Europe/Madrid")))
        val audit = CalculationAudit.record(stat, statResult, null, null).resultText
        assertTrue("modes.sick.decision=${TemporaryModeCodes.NO_METER_STAT_APPLIED}\n" in audit)
        assertTrue("modes.sick.ketones=none\n" in audit)
    }

    @Test fun glucoseOnScreenIsInMgDlAndAnMmolProfileSaysTheModesDoNotConvert() {
        val sickTexts = listOf(TemporaryModeCodes.MEASURE_KETONES, TemporaryModeCodes.NO_METER_ADVICE,
            TemporaryModeCodes.CARBS_AND_FLUIDS).map { TemporaryModeText.warning(it)!! }
        assertTrue(sickTexts.none { "mmol" in it })
        assertEquals("Glucosa por encima de 198 mg/dL: si tienes tiras o medidor, mide las cetonas",
            TemporaryModeText.warning(TemporaryModeCodes.MEASURE_KETONES))
        assertEquals("Los ajustes están en mmol/L: el modo enfermo no convierte unidades",
            TemporaryModeText.cause(TemporaryModeCodes.GLUCOSE_UNIT_NOT_MG_DL))
        assertEquals(TemporaryModeText.cause(TemporaryModeCodes.GLUCOSE_UNIT_NOT_MG_DL),
            TemporaryModeText.warning(TemporaryModeCodes.GLUCOSE_UNIT_NOT_MG_DL))
    }
}
