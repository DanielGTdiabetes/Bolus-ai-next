package org.bolusai.next

import org.bolusai.dexcomg7.ApprovedPermissionSet
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.engine.candidate.CandidateCodec
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.candidate.SensorTrend
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.engine.candidate.TrendRounding
import org.bolusai.engine.candidate.TrendRoundingCodes
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.engine.safety.RapidFallCheck
import org.bolusai.next.application.BolusSafetyInputs
import org.bolusai.next.application.CalculationAudit
import org.bolusai.next.application.EntryChecks
import org.bolusai.next.application.GlucoseChoice
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.TestCalculationForm
import org.bolusai.next.ui.BolusLayout
import org.bolusai.next.ui.BolusSafetyText
import org.bolusai.next.ui.ClinicalProfileModel
import org.bolusai.next.ui.DexcomReadingBlock
import org.bolusai.next.ui.TrendArrows
import org.bolusai.next.ui.TrendRoundingForm
import org.bolusai.next.ui.TrendRoundingText
import org.bolusai.next.widget.GlucoseWidgetBlock
import org.bolusai.profile.CanonicalDecimal
import org.bolusai.profile.ConfirmationContract
import org.bolusai.profile.ConfirmationEvent
import org.bolusai.profile.ConfirmationEventKind
import org.bolusai.profile.GlucoseUnit
import org.bolusai.profile.OperationId
import org.bolusai.profile.ParameterSchedule
import org.bolusai.profile.ProfileCodec
import org.bolusai.profile.ProfileContent
import org.bolusai.profile.ProfileEditor
import org.bolusai.profile.ProfileFailure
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * ADR 0090 in the app: the settings box, the request the engine receives, the audit record and every place the arrow
 * is shown (Inicio, Bolo, widget). Synthetic profile and readings only.
 */
class TrendRoundingAppTest {
    /** 2026-10-12T08:30:00Z. */
    private val at = 1_791_793_800_000L
    private val zone = ZoneId.of("Europe/Madrid")

    private fun value(text: String?) = if (text == null) ProfileValue.NotConfigured else ProfileValue.Entered(CanonicalDecimal(text))

    /** Ratio 10 g/U, ISF 40, target 110, step 0.5, maximum bolus 15 and correction 5, stacking rules off. */
    private fun content(vararg trend: Pair<ProfileLimit, String?>): ProfileContent {
        val base = ProfileContent(2, Setting.Declared(GlucoseUnit.MG_DL), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, value("10")),
                ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, value("40")),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, value("110"))),
            mapOf(ProfileLimit.ROUND_STEP to value("0.5"), ProfileLimit.MAX_BOLUS to value("15"),
                ProfileLimit.MAX_CORRECTION to value("5")))
            .withLimit(ProfileLimit.MAX_IOB, value("0")).withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, value("0"))
        return trend.fold(base) { c, (limit, text) -> c.withLimit(limit, value(text)) }
    }

    private val on = arrayOf(ProfileLimit.TREND_ROUNDING_ENABLED to "1", ProfileLimit.TREND_ROUNDING_MAX_CHANGE to "0.5")

    private fun state(content: ProfileContent): ProfileGateState {
        val version = ProfileVersion(1, content, ProfileCodec.sha256(content), ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = listOf(ConfirmationEvent(1, OperationId("00000000-0000-4000-8000-000000000001"),
            ConfirmationEventKind.CONFIRM, ConfirmationContract.CURRENT, 1, version.contentSha256, null, 0, 2L, "test/synthetic"))
        val record = (ProfileRecord.validate(listOf(version), events) as ProfileRecordRead.Loaded).record
        return ProfileGateState.of(record, TimeZoneRules { true })
    }

    private fun reading(trend: String, valueMgDl: Int = 190, ageMs: Long = 120_000) =
        LatestReadingPresentation.Reading(valueMgDl, at - ageMs, 120_000, at - ageMs + 3_000,
            ApprovedPermissionSet("adr0023-i2b-2026-10-12", "c".repeat(64)), "ab12cd34", trend)

    /** Glucose 190 at target 110 and ISF 40: 2 U of correction. [carbs] g at 10 g/U on top. */
    private fun dexcomForm(carbs: String) = TestCalculationForm(carbs = carbs, fiber = "0", fat = "0", protein = "0",
        glucoseChoice = GlucoseChoice.DEXCOM, iobUnits = "0")

    // ---------------------------------------------------------------------------------------------------------------
    // The request

    @Test fun aProfileWithoutTheSwitchOrWithItOffSendsTheRequestOfBefore() {
        for (c in listOf(content(), content(ProfileLimit.TREND_ROUNDING_ENABLED to "0"),
            content(ProfileLimit.TREND_ROUNDING_ENABLED to null))) {
            val request = TestCalculation.request(at, state(c), null, reading("SingleDown"), dexcomForm("58"))
            assertEquals(TrendRounding.Off, request.trendRounding)
            assertFalse(CandidateCodec.encode(request).contains("trend_rounding"))
        }
        assertEquals(TrendRounding.Off, TestCalculation.trendRounding(null, Input.Provided(SensorTrend.FLAT)))
        assertEquals(TrendRounding.Off, TestCalculation.trendRounding(ProfileGateState.ReadPending, Input.Provided(SensorTrend.FLAT)))
    }

    @Test fun theSwitchOnSendsTheMaximumAndTheArrowOfTheSameReading() {
        val request = TestCalculation.request(at, state(content(*on)), null, reading("SingleDown"), dexcomForm("58"))
        assertEquals(TrendRounding.On(Quantity("0.5"), Input.Provided(SensorTrend.SINGLE_DOWN)), request.trendRounding)
        // 5.8 + 2 = 7.8: nearest 8, down to 7.5.
        val result = TestCalculation.calculate(request)
        assertEquals(7.5, (result.total as StepOutcome.Computed).units, 0.0)
        assertEquals(TrendRoundingCodes.APPLIED_DOWN, result.trendRounding!!.decision)
        assertFalse(result.usableForTreatment)
        // Rising: 5.6 + 2 = 7.6, nearest 7.5, up to 8.
        val up = TestCalculation.calculate(TestCalculation.request(at, state(content(*on)), null, reading("FortyFiveUp"), dexcomForm("56")))
        assertEquals(8.0, (up.total as StepOutcome.Computed).units, 0.0)
    }

    @Test fun withoutAnArrowTheCalculationRoundsAsAlwaysAndSaysWhy() {
        val c = state(content(*on))
        val manual = TestCalculation.request(at, c, null, reading("SingleDown"),
            dexcomForm("58").copy(glucoseChoice = GlucoseChoice.MANUAL, glucoseMgDl = "190", glucoseEnteredAtEpochMs = at - 60_000))
        assertEquals(TrendRounding.On(Quantity("0.5"), Input.Unavailable("trend.manual_entry")), manual.trendRounding)
        assertEquals(8.0, (TestCalculation.calculate(manual).total as StepOutcome.Computed).units, 0.0)
        // An expired reading gives no glucose and so no arrow.
        val expired = TestCalculation.request(at, c, null, reading("SingleDown", ageMs = 3_600_000), dexcomForm("58"))
        assertEquals(TrendRounding.On(Quantity("0.5"), Input.Unavailable("trend.reading_unavailable")), expired.trendRounding)
        for ((literal, cause) in listOf("NOT COMPUTABLE" to "trend.no_direction", "SYNTHETIC_TREND" to "trend.unrecognized")) {
            val request = TestCalculation.request(at, c, null, reading(literal), dexcomForm("58"))
            assertEquals(TrendRounding.On(Quantity("0.5"), Input.Unavailable(cause)), request.trendRounding)
            val result = TestCalculation.calculate(request)
            assertEquals(8.0, (result.total as StepOutcome.Computed).units, 0.0)
            assertEquals(TrendRoundingCodes.TREND_UNAVAILABLE, result.trendRounding!!.decision)
        }
    }

    @Test fun aSwitchOnWithoutAMaximumRoundsAsAlwaysWithTheCause() {
        val request = TestCalculation.request(at, state(content(ProfileLimit.TREND_ROUNDING_ENABLED to "1")), null,
            reading("SingleDown"), dexcomForm("58"))
        assertEquals(TrendRounding.SettingsUnavailable("profile.trend_rounding_max_change.not_configured"), request.trendRounding)
        assertEquals(8.0, (TestCalculation.calculate(request).total as StepOutcome.Computed).units, 0.0)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // The audit record

    @Test fun theAuditKeepsVersionThreeWithTheSwitchOffAndWritesVersionSevenWithItOn() {
        val off = TestCalculation.request(at, state(content()), null, reading("SingleDown"), dexcomForm("58"))
        val offText = CalculationAudit.record(off, TestCalculation.calculate(off), null, null).resultText
        assertTrue(offText.startsWith("codec=${CalculationAudit.RESULT_CODEC}\n"))
        assertFalse(offText.contains("trend_rounding"))

        val onRequest = TestCalculation.request(at, state(content(*on)), null, reading("SingleDown"), dexcomForm("58"))
        val onText = CalculationAudit.record(onRequest, TestCalculation.calculate(onRequest), null, null).resultText
        assertTrue(onText.startsWith("codec=${CalculationAudit.RESULT_CODEC_TREND}\n"))
        for (line in listOf("trend_rounding.rule_set=legacy-techne-rounding-candidate-v1", "trend_rounding.validation=pending",
            "trend_rounding.decision=trend_rounding.applied_down", "trend_rounding.trend=single_down",
            "trend_rounding.max_change_u=0.5", "trend_rounding.nearest_upfront_u=8.0", "trend_rounding.proposed_upfront_u=7.5",
            "trend_rounding.applied_upfront_u=7.5", "usable_for_treatment=false")) {
            assertTrue(line, line in onText.lines())
        }
    }

    /**
     * The numbering after merging ADR 0088: v6 keeps meaning «ends with `entry.*`» and the rounding by the arrow is v7,
     * with `trend_rounding.*` after `entry.*` when both are there. With the switch off or never chosen, the record is the
     * one of before byte for byte: v3 with nothing declared, the v6 of ADR 0088 with something declared.
     */
    @Test fun theAuditNumberingKeepsVersionSixForDeclaredValuesAndGivesTheArrowVersionSeven() {
        fun record(c: ProfileContent, trend: String, carbs: String, declare: Boolean): String {
            val request = TestCalculation.request(at, state(c), null, reading(trend), dexcomForm(carbs))
            val result = TestCalculation.calculate(request)
            val declared = if (declare) EntryChecks.Declared(listOfNotNull(EntryChecks.doseQuestion(request, result)))
                else EntryChecks.Declared()
            if (declare) assertEquals(1, declared.confirmed.size)
            return CalculationAudit.record(request, result, null, null, declared = declared).resultText
        }
        // 10.8 + 2 = 12.8: 13 U to the nearest, 12.5 U down by the arrow; both above 12 U, so a dose can be declared.
        for (declare in listOf(false, true)) {
            val absent = record(content(), "SingleDown", "108", declare)
            assertEquals(absent, record(content(ProfileLimit.TREND_ROUNDING_ENABLED to null), "SingleDown", "108", declare))
            // A stored «0» is another profile, so only the input fingerprint (which hashes the profile) differs.
            fun withoutFingerprint(text: String) = text.lines().filterNot { it.startsWith("input_sha256=") }
            assertEquals(withoutFingerprint(absent),
                withoutFingerprint(record(content(ProfileLimit.TREND_ROUNDING_ENABLED to "0"), "SingleDown", "108", declare)))
            assertFalse(absent.contains("trend_rounding"))
            assertTrue(absent.startsWith("codec=${if (declare) CalculationAudit.RESULT_CODEC_ENTRY else CalculationAudit.RESULT_CODEC}\n"))
            assertEquals(declare, absent.contains("entry.declared="))
        }
        assertEquals("bolus-ai-next/calculation-audit-result/v6", CalculationAudit.RESULT_CODEC_ENTRY)
        assertEquals("bolus-ai-next/calculation-audit-result/v7", CalculationAudit.RESULT_CODEC_TREND)

        val onlyTrend = record(content(*on), "SingleDown", "108", false)
        assertTrue(onlyTrend.startsWith("codec=${CalculationAudit.RESULT_CODEC_TREND}\n"))
        assertFalse(onlyTrend.contains("entry."))

        val both = record(content(*on), "SingleDown", "108", true).lines().filter { it.isNotEmpty() }
        assertEquals("codec=${CalculationAudit.RESULT_CODEC_TREND}", both.first())
        assertTrue("entry.declared=${EntryChecks.DOSE_CONFIRMED}:total_u=12.5;above_u=12;carbs_g=108;glucose=190 mg/dL" in both)
        val lastEntry = both.indexOfLast { it.startsWith("entry.") }
        val firstTrend = both.indexOfFirst { it.startsWith("trend_rounding.") }
        assertTrue(lastEntry in 0 until firstTrend)
        assertTrue(both.drop(firstTrend).all { it.startsWith("trend_rounding.") })
        assertEquals("trend_rounding.applied_upfront_u=12.5", both.last())
    }

    /** ADR 0088 with 0090: the question for a dose above 12 U is asked about the total the arrow already rounded. */
    @Test fun theDoseQuestionIsAskedAboutTheTotalAlreadyRoundedByTheArrow() {
        fun question(c: ProfileContent, trend: String, carbs: String): EntryChecks.Question.Dose? {
            val request = TestCalculation.request(at, state(c), null, reading(trend), dexcomForm(carbs))
            return EntryChecks.doseQuestion(request, TestCalculation.calculate(request))
        }
        // 10.2 + 2 = 12.2: 12 U to the nearest asks nothing; rising, the arrow takes it to 12.5 U and Bolo asks.
        assertNull(question(content(), "FortyFiveUp", "102"))
        assertEquals(12.5, question(content(*on), "FortyFiveUp", "102")!!.totalUnits, 0.0)
        // 10.4 + 2 = 12.4: 12.5 U to the nearest asks; falling, the arrow takes it to 12 U and Bolo asks nothing.
        assertEquals(12.5, question(content(), "SingleDown", "104")!!.totalUnits, 0.0)
        assertNull(question(content(*on), "SingleDown", "104"))
    }

    // ---------------------------------------------------------------------------------------------------------------
    // What Bolo says

    @Test fun boloSaysOneLineWhenTheArrowMovedTheDoseAndTheReasonOnlyInTheDetails() {
        val applied = TestCalculation.calculate(TestCalculation.request(at, state(content(*on)), null, reading("SingleDown"), dexcomForm("58")))
        assertEquals("Redondeado hacia abajo por la flecha ↓: 7,5 U en vez de 8 U", TrendRoundingText.resultLine(applied))
        assertEquals(listOf("Redondeo según la flecha: hacia abajo por la flecha ↓ (bajando), 7,5 U en vez de 8 U.",
            "Código: trend_rounding.applied_down"), TrendRoundingText.detailLines(applied))

        val flat = TestCalculation.calculate(TestCalculation.request(at, state(content(*on)), null, reading("Flat"), dexcomForm("58")))
        assertNull(TrendRoundingText.resultLine(flat))
        assertEquals("Redondeo según la flecha: flecha estable → (estable), redondeo normal.", TrendRoundingText.detailLines(flat)[0])

        val manual = TestCalculation.calculate(TestCalculation.request(at, state(content(*on)), null, null,
            dexcomForm("58").copy(glucoseChoice = GlucoseChoice.MANUAL, glucoseMgDl = "190", glucoseEnteredAtEpochMs = at - 60_000)))
        assertNull(TrendRoundingText.resultLine(manual))
        assertEquals(listOf("Redondeo según la flecha: glucosa escrita a mano, sin flecha, redondeo normal.",
            "Código: trend_rounding.trend_unavailable · trend.manual_entry"), TrendRoundingText.detailLines(manual))

        val off = TestCalculation.calculate(TestCalculation.request(at, state(content()), null, reading("SingleDown"), dexcomForm("58")))
        assertNull(TrendRoundingText.resultLine(off))
        assertEquals(emptyList<String>(), TrendRoundingText.detailLines(off))
    }

    @Test fun boloShowsTheArrowNextToACurrentDexcomValueOnly() {
        val form = dexcomForm("58")
        val current = TestCalculation.dexcomGlucoseAge(reading("FortyFiveDown"), at)
        assertEquals("Dexcom · 190 mg/dL ↘ · hace 2 min", BolusLayout.glucoseSummary(form, at, current))
        assertEquals("Dexcom, 190 mg/dL, bajando despacio, hace 2 min", BolusLayout.glucoseSummaryDescription(form, current))
        val none = TestCalculation.dexcomGlucoseAge(reading("NOT COMPUTABLE"), at)
        assertEquals("Dexcom · 190 mg/dL · hace 2 min", BolusLayout.glucoseSummary(form, at, none))
        assertNull(BolusLayout.glucoseSummaryDescription(form, none))
        val expired = TestCalculation.dexcomGlucoseAge(reading("FortyFiveDown", ageMs = 3_600_000), at)
        assertEquals("Dexcom · caducada · hace 1 h", BolusLayout.glucoseSummary(form, at, expired))
        assertNull(BolusLayout.glucoseSummaryDescription(form, expired))
    }

    /** Readings every five minutes over the last 30 minutes, falling [drop] mg/dL to 190 mg/dL at [at]. */
    private fun falling(drop: Int): GlucoseChartPresentation {
        val points = (0..6).map { GlucoseChartPoint(at - (30 - it * 5) * 60_000L, 190 + drop - drop * it / 6) }
        return GlucoseChartPresentation.Series(at - 3_600_000L, at, points, emptyList(), 0)
    }

    /**
     * ADR 0087 with 0090: under one result, the line of the arrow rounding and the rapid fall warning are both there,
     * and neither changes the other or the dose; the Glucosa card keeps its arrow next to «Glucosa bajando rápido».
     */
    @Test fun theArrowLinesAndTheSafetyWarningsCoexistUnderOneResult() {
        val request = TestCalculation.request(at, state(content(*on)), null, reading("DoubleDown"), dexcomForm("58"))
        val result = TestCalculation.calculate(request)
        val warnings = BolusSafetyInputs.evaluate(at, falling(72), request, result)
        val rapid = warnings.rapidFall
        assertTrue(rapid is RapidFallCheck.Falling)
        assertEquals("Glucosa bajando rápido: 2,4 mg/dL por minuto", BolusSafetyText.rapidFall(rapid!!))
        assertEquals("Redondeado hacia abajo por la flecha ↓↓: 7,5 U en vez de 8 U", TrendRoundingText.resultLine(result))
        assertNotNull(TrendRoundingText.detailLines(result).firstOrNull())
        // The warnings never move the dose: the same total with any chart.
        assertEquals(7.5, (result.total as StepOutcome.Computed).units, 0.0)
        val calm = BolusSafetyInputs.evaluate(at, falling(0), request, result).rapidFall
        assertNotEquals(rapid, calm)
        assertEquals(7.5, (TestCalculation.calculate(request).total as StepOutcome.Computed).units, 0.0)

        val age = TestCalculation.dexcomGlucoseAge(reading("DoubleDown"), at)
        assertEquals("Dexcom · 190 mg/dL ↓↓ · hace 2 min", BolusLayout.glucoseSummary(dexcomForm("58"), at, age))
        assertEquals("Dexcom, 190 mg/dL, bajando rápido, hace 2 min", BolusLayout.glucoseSummaryDescription(dexcomForm("58"), age))
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Inicio and the widget

    @Test fun inicioAndTheWidgetCarryTheArrowOfACurrentReadingOnly() {
        assertEquals(SensorTrend.DOUBLE_UP, DexcomReadingBlock.view(reading("DoubleUp"), zone, at).current.trend)
        assertNull(DexcomReadingBlock.view(reading("NONE"), zone, at).current.trend)
        val expired = DexcomReadingBlock.view(reading("DoubleUp", ageMs = 3_600_000), zone, at).current
        assertNull(expired.value)
        assertNull(expired.trend)
        assertEquals(SensorTrend.SINGLE_DOWN, GlucoseWidgetBlock.view(reading("SingleDown"), zone, at).trend)
        assertNull(GlucoseWidgetBlock.view(reading("SingleDown", ageMs = 3_600_000), zone, at).trend)
    }

    @Test fun everyArrowHasItsGlyphAndItsWords() {
        assertEquals(listOf("↑↑", "↑", "↗", "→", "↘", "↓", "↓↓"), SensorTrend.entries.map(TrendArrows::glyph))
        assertEquals(listOf("subiendo rápido", "subiendo", "subiendo despacio", "estable", "bajando despacio", "bajando",
            "bajando rápido"), SensorTrend.entries.map(TrendArrows::words))
        assertEquals("142 mg/dL ↘", TrendArrows.withValue("142 mg/dL", SensorTrend.FORTY_FIVE_DOWN))
        assertEquals("142 mg/dL, bajando despacio", TrendArrows.described("142 mg/dL", SensorTrend.FORTY_FIVE_DOWN))
        assertEquals("142 mg/dL", TrendArrows.withValue("142 mg/dL", null))
        assertNull(TrendArrows.of("RATE OUT OF RANGE"))
        assertEquals(SensorTrend.FLAT, TrendArrows.of("Flat"))
    }

    // ---------------------------------------------------------------------------------------------------------------
    // The settings box

    private fun key(limit: ProfileLimit) = ClinicalProfileModel.limitKey(limit)

    @Test fun tickingTheBoxProposesHalfAUnitOnlyInAnEmptyMaximumAndNothingIsStored() {
        val ten = content().withLimit(ProfileLimit.DUAL_AUTO_FAT, value("15"))
        val stored = ProfileEditor(1, ten, ten, null)
        assertFalse(TrendRoundingForm.isOn(stored.content))
        assertEquals(emptyMap<String, ProfileFailure>(), TrendRoundingForm.saveErrors(stored))
        assertEquals(mapOf(key(ProfileLimit.TREND_ROUNDING_MAX_CHANGE) to "0.5"), TrendRoundingForm.startingTexts(stored.content) { "" })
        assertEquals(emptyMap<String, String>(), TrendRoundingForm.startingTexts(stored.content) { if (it == key(ProfileLimit.TREND_ROUNDING_MAX_CHANGE)) "1" else "" })
        val ticked = stored.withLimit(ProfileLimit.TREND_ROUNDING_ENABLED, value("1"))
        assertTrue(TrendRoundingForm.isOn(ticked.content))
        assertEquals(mapOf(key(ProfileLimit.TREND_ROUNDING_MAX_CHANGE) to ProfileFailure.TREND_ROUNDING_REQUIRED),
            TrendRoundingForm.saveErrors(ticked))
        assertEquals(ten, ticked.start)
        val complete = ticked.withLimit(ProfileLimit.TREND_ROUNDING_MAX_CHANGE, value("0.5"))
        assertEquals(emptyMap<String, ProfileFailure>(), TrendRoundingForm.saveErrors(complete))
        assertEquals(mapOf(key(ProfileLimit.TREND_ROUNDING_MAX_CHANGE) to ProfileFailure.TREND_ROUNDING_NOT_POSITIVE),
            TrendRoundingForm.saveErrors(ticked.withLimit(ProfileLimit.TREND_ROUNDING_MAX_CHANGE, value("0"))))
        assertTrue(TrendRoundingForm.isTrendRoundingKey(key(ProfileLimit.TREND_ROUNDING_ENABLED)))
        assertFalse(TrendRoundingForm.isTrendRoundingKey(key(ProfileLimit.ROUND_STEP)))
        ProfileFailure.entries.filter { it.code.startsWith("profile.edit.trend_rounding") }.forEach {
            assertTrue(it.code, TrendRoundingForm.message(it) != null)
        }
    }
}
