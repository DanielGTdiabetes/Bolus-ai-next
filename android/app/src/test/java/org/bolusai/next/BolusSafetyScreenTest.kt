package org.bolusai.next

import org.bolusai.dexcomg7.ApprovedPermissionSet
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.engine.candidate.Warnings
import org.bolusai.engine.safety.BolusSafetyCodes
import org.bolusai.engine.safety.HypoGuide
import org.bolusai.engine.safety.RapidFallCheck
import org.bolusai.next.application.BolusSafetyInputs
import org.bolusai.next.application.GlucoseChoice
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.TestCalculationForm
import org.bolusai.next.ui.BolusRefresh
import org.bolusai.next.ui.BolusSafetyText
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

/** ADR 0087: Bolo's safety warnings, their words and their recalculation with the tick. Synthetic data only. */
class BolusSafetyScreenTest {
    /** 2026-10-12T08:30:00Z, 10:30 in Europe/Madrid. */
    private val at = 1_791_793_800_000L
    private val minute = 60_000L
    private var now = at

    private fun value(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    private val state: ProfileGateState = run {
        val content = ProfileContent(2, Setting.Declared(GlucoseUnit.MG_DL), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, value("10")),
                ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, value("40")),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, value("110"))),
            mapOf(ProfileLimit.ROUND_STEP to value("0.1"), ProfileLimit.MAX_BOLUS to value("15"),
                ProfileLimit.MAX_CORRECTION to value("5")))
            .withLimit(ProfileLimit.MAX_IOB, value("0")).withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, value("0"))
        val version = ProfileVersion(1, content, ProfileCodec.sha256(content), ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = listOf(ConfirmationEvent(1, OperationId("00000000-0000-4000-8000-000000000001"),
            ConfirmationEventKind.CONFIRM, ConfirmationContract.CURRENT, 1, version.contentSha256, null, 0, 2L, "test/synthetic"))
        ProfileGateState.of((ProfileRecord.validate(listOf(version), events) as ProfileRecordRead.Loaded).record, TimeZoneRules { true })
    }

    private val reading = LatestReadingPresentation.Reading(190, at - 2 * minute, 2 * minute, at - 2 * minute + 3_000,
        ApprovedPermissionSet("adr0023-i2b-2026-10-12", "c".repeat(64)), "ab12cd34", "SYNTHETIC_TREND")

    /** Readings every five minutes from [at] - 30 min to [at] - [endAgo], falling [drop] mg/dL over 30 minutes. */
    private fun chart(drop: Int, endAgo: Long = 0L): GlucoseChartPresentation {
        val end = at - endAgo
        val points = (0..6).map { GlucoseChartPoint(end - (30 - it * 5) * minute, 200 - drop * it / 6) }
        return GlucoseChartPresentation.Series(at - 60 * minute, at, points, emptyList(), 0)
    }

    private fun form(glucose: String) = TestCalculationForm(carbs = "60", fiber = "0", fat = "0", protein = "0",
        glucoseChoice = GlucoseChoice.MANUAL, glucoseMgDl = glucose, glucoseEnteredAtEpochMs = at, iobUnits = "0")

    @Test fun theThreeStatesOfTheRapidFallAreSaidExplicitly() {
        val falling = BolusSafetyInputs.evaluate(at, chart(72), null, null).rapidFall
        val clear = BolusSafetyInputs.evaluate(at, chart(30), null, null).rapidFall
        val unknown = BolusSafetyInputs.evaluate(at, GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, null),
            null, null).rapidFall
        assertEquals("Glucosa bajando rápido: 2,4 mg/dL por minuto", BolusSafetyText.rapidFall(falling))
        assertTrue(BolusSafetyText.urgent(falling))
        assertEquals("Sin bajada rápida de la glucosa", BolusSafetyText.rapidFall(clear))
        assertFalse(BolusSafetyText.urgent(clear))
        assertEquals("Bajada rápida sin comprobar: no se pueden leer las lecturas del sensor (${NoReadingCause.LOG_UNREADABLE.code})",
            BolusSafetyText.rapidFall(unknown))
        assertFalse(BolusSafetyText.urgent(unknown))
    }

    @Test fun everyCauseIsNamedAndNeverReadsAsNoRisk() {
        val empty = GlucoseChartPresentation.Series(at - 60 * minute, at, emptyList(), emptyList(), 0)
        assertEquals("Bajada rápida sin comprobar: no hay lecturas del sensor en la última hora",
            BolusSafetyText.rapidFall(BolusSafetyInputs.evaluate(at, empty, null, null).rapidFall))
        assertEquals("Bajada rápida sin comprobar: la última lectura del sensor tiene más de 10 minutos",
            BolusSafetyText.rapidFall(BolusSafetyInputs.evaluate(at, chart(72, endAgo = 11 * minute), null, null).rapidFall))
        listOf(BolusSafetyCodes.GAP, BolusSafetyCodes.TOO_FEW_READINGS, BolusSafetyCodes.FUTURE_READING,
            BolusSafetyCodes.DUPLICATE_READING).forEach {
            val line = BolusSafetyText.rapidFall(RapidFallCheck.NotCalculable(it))
            assertTrue(line, line.startsWith("Bajada rápida sin comprobar: "))
            assertFalse(line, line.contains(it))
        }
    }

    @Test fun theHypoGuideComesWithTheStopAtSeventyAndRisesBelowFiftyFour() {
        fun warnings(glucose: String) = TestCalculation.request(at, state, null, reading, form(glucose)).let { request ->
            val result = TestCalculation.calculate(request)
            result to BolusSafetyInputs.evaluate(at, chart(0), request, result)
        }
        val (stopped, level1) = warnings("60")
        assertTrue(Warnings.BELOW_HYPO_STOP in stopped.warnings)
        assertEquals(0.0, (stopped.total as StepOutcome.Computed).units, 0.0)
        assertEquals(HypoGuide.LEVEL_1, level1.hypoGuide)
        assertEquals(listOf("Glucosa baja: toma 15 g de hidratos rápidos y vuelve a medir en 15 minutos. " +
            "Si sigues por debajo de 70 mg/dL, repite."), BolusSafetyText.hypoGuide(HypoGuide.LEVEL_1))
        assertEquals(HypoGuide.LEVEL_1, warnings("54").second.hypoGuide)
        assertEquals(HypoGuide.LEVEL_2, warnings("53").second.hypoGuide)
        val level2 = BolusSafetyText.hypoGuide(HypoGuide.LEVEL_2)
        assertEquals("Glucosa muy baja, menos de 54 mg/dL: pide ayuda. Si no puedes tragar, necesitas glucagón.", level2[0])
        assertEquals(BolusSafetyText.hypoGuide(HypoGuide.LEVEL_1)[0], level2[1])
        assertNull(warnings("70").second.hypoGuide)
        assertNull(warnings("190").second.hypoGuide)
    }

    /**
     * ADR 0088 with 0087: a typed 35 mg/dL is asked about, and the warnings Bolo draws under the question are those of
     * the stored result; confirming changes neither them nor the dose. «Corregir» drops the result they were for.
     */
    @Test fun aLowGlucoseBeingAskedAboutKeepsItsWarningsBeforeAndAfterTheAnswer() {
        val model = TestCalculationModel()
        model.update(form("35"))
        val request = TestCalculation.request(at, state, null, reading, model.form)
        val result = TestCalculation.calculate(request)
        model.store(result, at, TestCalculation.dependencies(state, null, null, model.form, atEpochMs = at), request = request)
        val question = model.pendingQuestion()
        assertTrue(question is org.bolusai.next.application.EntryChecks.Question.Glucose)
        val asked = BolusSafetyInputs.evaluate(at, chart(72), model.request, model.result)
        assertEquals(HypoGuide.LEVEL_2, asked.hypoGuide)
        assertTrue(asked.rapidFall is RapidFallCheck.Falling)
        assertTrue(model.confirm(question!!))
        assertNull(model.pendingQuestion())
        assertEquals(asked, BolusSafetyInputs.evaluate(at, chart(72), model.request, model.result))
        assertEquals(0.0, (model.result!!.total as StepOutcome.Computed).units, 0.0)

        model.store(result, at, TestCalculation.dependencies(state, null, null, model.form, atEpochMs = at), request = request)
        assertTrue(model.correct(model.pendingQuestion()!!))
        // No result left: no guide for a value the person is correcting, the rapid fall check still said.
        val corrected = BolusSafetyInputs.evaluate(at, chart(72), model.request, model.result)
        assertNull(corrected.hypoGuide)
        assertTrue(corrected.rapidFall is RapidFallCheck.Falling)
    }

    @Test fun theDoseIsTheSameWithOrWithoutARapidFall() {
        val request = TestCalculation.request(at, state, null, reading, form("190"))
        val result = TestCalculation.calculate(request)
        assertTrue(BolusSafetyInputs.evaluate(at, chart(90), request, result).rapidFall is RapidFallCheck.Falling)
        assertTrue(BolusSafetyInputs.evaluate(at, chart(0), request, result).rapidFall is RapidFallCheck.Clear)
        assertEquals(result, TestCalculation.calculate(TestCalculation.request(at, state, null, reading, form("190"))))
        assertEquals(8.0, (result.total as StepOutcome.Computed).units, 0.0)
        assertFalse(result.warnings.any { it.startsWith("bolus_safety.") })
    }

    @Test fun theDetailsSayTheMethodAndTheForecastThatIsNotCalculated() {
        val details = BolusSafetyText.details(BolusSafetyInputs.evaluate(at, chart(72), null, null))
        assertTrue(details[0], details[0].contains("últimos 30 min") && details[0].contains("-2,4 mg/dL por minuto") &&
            details[0].contains("aviso desde 2,0 mg/dL por minuto") && details[0].contains(BolusSafetyCodes.RAPID_FALL_WARNING))
        assertTrue(details.any { it.startsWith("Hipoglucemia prevista tras la dosis: sin calcular") })
        details.forEach { assertFalse(it, Regex("bolus_ai|Legacy|Hermes").containsMatchIn(it)) }
    }

    /** ADR 0084 and 0087: every tick repaints and the warnings are worked out again at the instant of the tick. */
    @Test fun theWarningsAreWorkedOutAgainAtEveryTick() {
        val model = TestCalculationModel().also { it.update(form("190")) }
        val request = TestCalculation.request(now, state, null, reading, model.form)
        model.store(TestCalculation.calculate(request), now, TestCalculation.dependencies(state, null, reading, model.form,
            atEpochMs = now), request = request)
        val readings = chart(72)
        val painted = mutableListOf<String>()
        val refresh = BolusRefresh(model, { now }, { TestCalculation.dependencies(state, null, reading, model.form, atEpochMs = it) },
            { false }, reread = {}, recalculate = {},
            repaint = { painted += BolusSafetyText.rapidFall(BolusSafetyInputs.evaluate(now, readings, model.request, model.result).rapidFall) })
        refresh.tick()
        now = at + 10 * minute
        refresh.tick()
        now = at + 10 * minute + 1
        refresh.tick()
        assertEquals(listOf("Glucosa bajando rápido: 2,4 mg/dL por minuto", "Glucosa bajando rápido: 2,4 mg/dL por minuto",
            "Bajada rápida sin comprobar: la última lectura del sensor tiene más de 10 minutos"), painted)
    }
}
