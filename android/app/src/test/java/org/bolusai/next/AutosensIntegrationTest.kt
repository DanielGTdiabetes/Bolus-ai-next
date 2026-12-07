package org.bolusai.next

import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalLogState
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.engine.autosens.AutosensAdvisorRules
import org.bolusai.engine.autosens.AutosensCauses
import org.bolusai.engine.autosens.AutosensInputSummary
import org.bolusai.engine.autosens.DynamicIsfOutcome
import org.bolusai.engine.autosens.DynamicIsfRules
import org.bolusai.engine.autosens.HybridAutosensState
import org.bolusai.engine.autosens.LocalAutosensOutcome
import org.bolusai.engine.autosens.LocalAutosensResult
import org.bolusai.engine.autosens.LocalAutosensRules
import org.bolusai.engine.candidate.CandidateCodec
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.SensitivityAdjustment
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.engine.candidate.Warnings
import org.bolusai.insulin.DoseHistoryLog
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.InMemoryDoseLedger
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.InMemoryMealLog
import org.bolusai.meallog.MealHistoryLog
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealNote
import org.bolusai.next.application.AutosensInputs
import org.bolusai.next.application.AutosensRun
import org.bolusai.next.application.CalculationAudit
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.TestCalculationForm
import org.bolusai.next.suggestions.AutosensAdvisorOutcome
import org.bolusai.next.suggestions.AutosensAdvisorTrigger
import org.bolusai.next.suggestions.InMemoryIsfSuggestionStore
import org.bolusai.next.suggestions.IsfSuggestion
import org.bolusai.next.suggestions.IsfSuggestionActions
import org.bolusai.next.suggestions.IsfSuggestionCodes
import org.bolusai.next.suggestions.IsfSuggestionDirection
import org.bolusai.next.suggestions.IsfSuggestionEvidence
import org.bolusai.next.suggestions.IsfSuggestionRead
import org.bolusai.next.suggestions.IsfSuggestionSource
import org.bolusai.next.ui.AutosensText
import org.bolusai.next.ui.TestCalculationModel
import org.bolusai.next.ui.TestCalculationText
import org.bolusai.profile.AutosensProfile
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
import org.bolusai.profile.TimeSegment
import org.bolusai.profile.TimeZoneRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * ADR 0074: Autosens in Bolo, in Ajustes → Análisis and as the advisor after a dose. Synthetic profile, registers and
 * readings only. Off or unknown leaves the bolus exactly as before; on, the hybrid of the single engine enters it.
 */
class AutosensIntegrationTest {
    private val madrid = ZoneId.of("Europe/Madrid")
    private val minute = 60_000L
    private val hour = 3_600_000L

    /** 2026-12-04 21:30 in Madrid (UTC+1). */
    private val now = LocalDateTime.of(2026, 12, 4, 20, 30).toInstant(ZoneOffset.UTC).toEpochMilli()
    private var clock = now - 10 * 24 * hour
    private val doses = DoseHistoryLog(InMemoryDoseLedger(), { clock }, "test/synthetic")
    private val meals = MealHistoryLog(InMemoryMealLog(), { clock }, "test/synthetic")
    private val emptyBasal = BasalLogRead.Available(BasalLogState.EMPTY)
    private val noReadings = GlucoseChartPresentation.Series(now - AutosensInputs.READINGS_WINDOW_MS, now, emptyList(),
        emptyList(), 0)

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    /** [autosens] are the limits of the Autosens card; empty leaves the switch unknown, as a version before schema 9. */
    private fun profile(vararg autosens: Pair<ProfileLimit, String>, unit: GlucoseUnit = GlucoseUnit.MG_DL,
                        sensitivity: List<TimeSegment> = listOf(TimeSegment(0, 1440, entered("50")))): ProfileGateState {
        var content = ProfileContent(2, Setting.Declared(unit), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
                ParameterSchedule(ProfileParameter.INSULIN_SENSITIVITY, sensitivity),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))),
            mapOf(ProfileLimit.ROUND_STEP to entered("0.1"), ProfileLimit.MAX_BOLUS to entered("15"),
                ProfileLimit.MAX_CORRECTION to entered("5")))
            .withLimit(ProfileLimit.MAX_IOB, entered("0")).withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, entered("0"))
            .withLimit(ProfileLimit.INSULIN_DIA, entered("4")).withLimit(ProfileLimit.INSULIN_PEAK, entered("75"))
            .withInsulinCurve(Setting.Declared(InsulinCurveCode.LINEAR))
        autosens.forEach { (limit, text) -> content = content.withLimit(limit, entered(text)) }
        return state(content)
    }

    private fun state(content: ProfileContent): ProfileGateState {
        val version = ProfileVersion(1, content, ProfileCodec.sha256(content), ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = listOf(ConfirmationEvent(1, OperationId("00000000-0000-4000-8000-000000000001"),
            ConfirmationEventKind.CONFIRM, ConfirmationContract.CURRENT, 1, version.contentSha256, null, 0, 2L,
            "test/synthetic"))
        return ProfileGateState.of((ProfileRecord.validate(listOf(version), events) as ProfileRecordRead.Loaded).record,
            TimeZoneRules { true })
    }

    /** The values the owner uses in bolus_ai (ADR 0072), with a typical daily dose of 40 U. */
    private val on = arrayOf(ProfileLimit.AUTOSENS_ENABLED to "1", ProfileLimit.AUTOSENS_MIN_RATIO to "0.7",
        ProfileLimit.AUTOSENS_MAX_RATIO to "1.2", ProfileLimit.CARB_ABSORPTION to "180", ProfileLimit.TDD_TYPICAL to "40")

    private val form = TestCalculationForm(carbs = "60", fiber = "0", fat = "0", protein = "0", glucoseMgDl = "190",
        glucoseEnteredAtEpochMs = now - minute, iobUnits = "0")

    private fun start() {
        doses.startTracking("start")
        meals.startTracking("start")
    }

    private fun dose(id: String, at: Long, units: String) {
        clock = at
        doses.noteDose(id, units, DoseOrigin.USER_NOTE, null)
    }

    private fun series(points: List<GlucoseChartPoint>) = GlucoseChartPresentation.Series(
        now - AutosensInputs.READINGS_WINDOW_MS, now, points.sortedBy { it.measuredAtEpochMs }, emptyList(), 0)

    /** Thirteen readings every five minutes up to now; the last one is [last]. */
    private fun steady(last: Int = 120) = series((0..12).map {
        GlucoseChartPoint(now - (12 - it) * 5 * minute, if (it == 12) last else 120)
    })

    /**
     * Doses started, one rapid dose of 4 U five hours ago and no basal: TDD ×0,70 by the typical dose, local ×1. Five
     * hours, past the 4 h of action, so the ledger IOB that Bolo now always uses is 0 U (ADR 0088).
     */
    private fun adjusted(): AutosensRun {
        start()
        dose("d1", now - 5 * hour, "4")
        return checkNotNull(AutosensInputs.run(now, profile(*on), doses.read(), meals.read(), emptyBasal, noReadings))
    }

    @Test fun offOrUnknownLeavesTheBolusExactlyAsBefore() {
        val off = profile(ProfileLimit.AUTOSENS_ENABLED to "0")
        assertEquals(AutosensProfile.Off, AutosensInputs.settings(off))
        assertEquals(AutosensProfile.Unavailable("profile.read.pending"), AutosensInputs.settings(null))
        assertTrue(AutosensInputs.settings(profile()) is AutosensProfile.Unavailable)
        // Switched on without its required values: unknown, so also without Autosens.
        assertTrue(AutosensInputs.settings(profile(ProfileLimit.AUTOSENS_ENABLED to "1")) is AutosensProfile.Unavailable)
        for (gate in listOf(off, profile(), profile(ProfileLimit.AUTOSENS_ENABLED to "1"), null)) {
            assertNull(AutosensInputs.run(now, gate, doses.read(), meals.read(), emptyBasal, noReadings))
        }
        assertEquals(SensitivityAdjustment.Off, AutosensInputs.adjustment(null))

        val before = TestCalculation.request(now, off, null, null, form)
        val explicit = TestCalculation.request(now, off, null, null, form, null, AutosensInputs.adjustment(null))
        assertEquals(before, explicit)
        assertEquals(CandidateCodec.encode(before), CandidateCodec.encode(explicit))
        assertFalse(CandidateCodec.encode(before).contains("autosens"))
        val result = TestCalculation.calculate(before)
        assertFalse(Warnings.AUTOSENS_APPLIED in result.warnings)
        val audit = CalculationAudit.record(before, result, null, null)
        assertEquals("codec=${CalculationAudit.RESULT_CODEC}", audit.resultText.lines().first())
        assertTrue(audit.resultText.lines().none { it.startsWith("autosens.") })
        // Off reads nothing more, so a change of the meal log or the basal log never recalculates Bolo.
        assertNull(TestCalculation.dependencies(off, null, null, form, doses.read(), AutosensInputs.dependencies(off, meals.read(), emptyBasal)).autosens)
        assertEquals(TestCalculation.dependencies(off, null, null, form, doses.read()),
            TestCalculation.dependencies(off, null, null, form, doses.read(), AutosensInputs.dependencies(off, meals.read(), emptyBasal)))
    }

    @Test fun onComputesTheHybridAndTheBolusDividesBothRatios() {
        val run = adjusted()
        assertEquals(now, run.atEpochMs)
        val local = run.local.outcome as LocalAutosensOutcome.Computed
        assertEquals(1.0, local.ratio, 0.0)
        assertEquals(listOf(LocalAutosensRules.FLAG_INSUFFICIENT_DATA), local.reasonFlags)
        val tdd = run.dynamic.outcome as DynamicIsfOutcome.Computed
        assertEquals(0.7, tdd.ratio, 0.0)
        assertEquals(DynamicIsfRules.SOURCE_TDD, tdd.debug.basalSource)
        assertEquals(22.0, tdd.debug.recentTdd, 1e-9)
        assertEquals(HybridAutosensState.ADJUSTED, run.hybrid.state)
        assertEquals(0.7, run.hybrid.ratio, 0.0)
        assertEquals("Híbrido: TDD 0.70x * Local 1.00x = 0.70x [TDD: Recent=22.0U, Base=40.0U, Basal src=tdd_heuristic]",
            run.hybrid.reason)
        assertFalse(run.hybrid.usableForTreatment)

        val profile = profile(*on)
        val withAutosens = TestCalculation.request(now, profile, null, null, form, doses.read(), AutosensInputs.adjustment(run))
        assertEquals(run.adjustment, withAutosens.sensitivityAdjustment)
        val without = TestCalculation.request(now, profile, null, null, form, doses.read())
        val adjustedResult = TestCalculation.calculate(withAutosens)
        val plain = TestCalculation.calculate(without)
        assertTrue(Warnings.AUTOSENS_APPLIED in adjustedResult.warnings)
        // Said by the Autosens lines, not again as a warning code.
        assertFalse(Warnings.AUTOSENS_APPLIED in TestCalculationText.shownWarnings(adjustedResult.warnings))
        assertFalse(adjustedResult.usableForTreatment)
        assertNotEquals(plain.inputFingerprintSha256, adjustedResult.inputFingerprintSha256)
        // 60 g / (10 / 0,7) + 80 mg/dL / (50 / 0,7) = 4,2 + 1,12 → 5,3 U, against 6 + 1,6 = 7,6 U without Autosens.
        assertEquals(7.6, (plain.total as StepOutcome.Computed).units, 1e-9)
        assertEquals(5.3, (adjustedResult.total as StepOutcome.Computed).units, 1e-9)
        assertEquals(listOf("Autosens ×0,70 · ${run.hybrid.reason}", "Ratio 10 → 14,29 g/U · ISF 50 → 71,43 mg/dL/U"),
            AutosensText.bolusLines(run, adjustedResult))

        // The model keeps the run with its result only.
        val model = TestCalculationModel()
        model.store(adjustedResult, now, TestCalculation.dependencies(profile, null, null, form, doses.read(),
            AutosensInputs.dependencies(profile, meals.read(), emptyBasal)), request = withAutosens, autosens = run)
        assertEquals(run, model.autosens)
        model.update(model.form.copy(carbs = "50"))
        assertNull(model.autosens)
    }

    @Test fun withAutosensOnAChangedMealOrBasalLogIsADependency() {
        start()
        val profile = profile(*on)
        val first = TestCalculation.dependencies(profile, null, null, form, doses.read(),
            AutosensInputs.dependencies(profile, meals.read(), emptyBasal))
        assertEquals(meals.read(), first.autosens?.meals)
        assertEquals(emptyBasal, first.autosens?.basal)
        clock = now - hour
        meals.noteMeal("snack", MealNote("20"))
        assertNotEquals(first, TestCalculation.dependencies(profile, null, null, form, doses.read(),
            AutosensInputs.dependencies(profile, meals.read(), emptyBasal)))
        val basal = BasalLogRead.Available(BasalLogState(listOf(BasalEvent.Dose("b1", now - hour, "test/synthetic", "20",
            now - hour, "2026-12-04")), emptyList(), emptyList()))
        assertNotEquals(first, TestCalculation.dependencies(profile, null, null, form, doses.read(),
            AutosensInputs.dependencies(profile, meals.read(), basal)))
    }

    @Test fun aRecentHypoNeutralisesTheWholeAdjustmentAndSaysWhy() {
        start()
        dose("d1", now - 5 * hour, "4")
        val run = checkNotNull(AutosensInputs.run(now, profile(*on), doses.read(), meals.read(), emptyBasal, steady(last = 65)))
        assertEquals(HybridAutosensState.BLOCKED_GUARDRAIL, run.hybrid.state)
        assertEquals(1.0, run.hybrid.ratio, 0.0)
        assertEquals(listOf(LocalAutosensRules.FLAG_RECENT_HYPOS), run.hybrid.blockingFlags)
        // As Legacy, the neutral ratio still reaches the bolus with its reason; both ratios stay as they are.
        val request = TestCalculation.request(now, profile(*on), null, null, form, doses.read(), AutosensInputs.adjustment(run))
        val result = TestCalculation.calculate(request)
        assertEquals(7.6, (result.total as StepOutcome.Computed).units, 1e-9)
        assertEquals(listOf("Autosens sin ajuste (×1): Ha habido una glucosa por debajo de 70 mg/dL en las últimas 12 horas."),
            AutosensText.bolusLines(run, result))
    }

    /**
     * ADR 0084: settings saved before the rule with bounds that leave out 1 (here 0,7..0,95, where the TDD ratio of
     * [adjusted] is 0,70) are read as declared; the engine refuses them and Bolo says why Autosens changed nothing.
     * Before, they gave an applied ×0,70. Never a clamped or invented ratio: the bolus is the one without adjustment.
     */
    @Test fun storedBoundsThatLeaveOutOneLeaveAutosensWithoutAdjustmentAndSayWhy() {
        start()
        dose("d1", now - 5 * hour, "4")
        for (bounds in listOf(arrayOf(ProfileLimit.AUTOSENS_MAX_RATIO to "0.95"), arrayOf(ProfileLimit.AUTOSENS_MIN_RATIO to "1.05"))) {
            val profile = profile(*on, *bounds)
            assertTrue(AutosensInputs.settings(profile) is AutosensProfile.On)
            val run = checkNotNull(AutosensInputs.run(now, profile, doses.read(), meals.read(), emptyBasal, noReadings))
            assertEquals(HybridAutosensState.ERROR, run.hybrid.state)
            assertEquals(1.0, run.hybrid.ratio, 0.0)
            assertEquals(listOf(AutosensCauses.RATIO_BOUNDS_EXCLUDE_NEUTRAL), run.hybrid.causes)
            assertEquals(DynamicIsfOutcome.Unavailable(listOf(AutosensCauses.RATIO_BOUNDS_EXCLUDE_NEUTRAL)), run.dynamic.outcome)
            assertEquals(LocalAutosensOutcome.Unavailable(listOf(AutosensCauses.RATIO_BOUNDS_EXCLUDE_NEUTRAL)), run.local.outcome)
            val result = TestCalculation.calculate(
                TestCalculation.request(now, profile, null, null, form, doses.read(), AutosensInputs.adjustment(run)))
            assertEquals(7.6, (result.total as StepOutcome.Computed).units, 1e-9)
            assertFalse(result.usableForTreatment)
            assertEquals(listOf("Autosens sin ajuste (×1): Los límites de Autosens no incluyen el 1 (sin ajuste): el mínimo " +
                "debe ser como mucho 1 y el máximo al menos 1 (Ajustes → Cálculo)."), AutosensText.bolusLines(run, result))
        }
    }

    @Test fun anUnreadableSourceNeutralisesWithItsRealCause() {
        start()
        val closed = GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "x")
        val noLocal = checkNotNull(AutosensInputs.run(now, profile(*on), doses.read(), meals.read(), emptyBasal, closed))
        assertEquals(HybridAutosensState.BLOCKED_LOCAL_UNAVAILABLE, noLocal.hybrid.state)
        assertEquals(1.0, noLocal.hybrid.ratio, 0.0)
        assertEquals(listOf("Autosens sin ajuste (×1): No se puede leer el registro de Dexcom (log_unreadable)."),
            AutosensText.bolusLines(noLocal, TestCalculation.calculate(TestCalculation.request(now, profile(*on), null, null,
                form, doses.read(), noLocal.adjustment))))
        // An unread basal log stops the TDD part: Legacy's error, ratio 1.
        val noBasal = checkNotNull(AutosensInputs.run(now, profile(*on), doses.read(), meals.read(), null, noReadings))
        assertEquals(HybridAutosensState.ERROR, noBasal.hybrid.state)
        assertEquals(listOf(AutosensInputs.BASAL_READ_PENDING), noBasal.hybrid.causes)
        assertEquals("No se puede leer el registro de basal.", AutosensText.neutralCause(noBasal))
        val noDoses = checkNotNull(AutosensInputs.run(now, profile(*on), null, meals.read(), emptyBasal, noReadings))
        assertEquals(listOf("autosens.doses.read_pending"), noDoses.hybrid.causes)
        val mmol = checkNotNull(AutosensInputs.run(now, profile(*on, unit = GlucoseUnit.MMOL_L), doses.read(), meals.read(),
            emptyBasal, noReadings))
        assertEquals(Input.Unavailable(AutosensInputs.GLUCOSE_UNIT_NOT_MG_DL),
            AutosensInputs.local(now, profile(*on, unit = GlucoseUnit.MMOL_L), mmol.settings, doses.read(), meals.read(),
                noReadings).sensitivity)
    }

    @Test fun theRegistersAreReadInTheirWindowsWithTheProfileZone() {
        start()
        dose("old", now - 8 * 24 * hour, "9")
        dose("week", now - 3 * 24 * hour, "6")
        dose("today", now - hour, "2")
        val profile = profile(*on)
        assertEquals(listOf(now - 3 * 24 * hour to 6.0, now - hour to 2.0),
            (AutosensInputs.boluses(now, doses.read()) as Input.Provided).value.map { it.atEpochMs to it.units })
        assertEquals(Input.Unavailable("autosens.doses.read_pending"), AutosensInputs.boluses(now, null))
        assertEquals(Input.Unavailable("autosens.doses.unreadable"), AutosensInputs.boluses(now, LedgerRead.Failed("x")))
        // ADR 0082: a dose dated after now is never counted in today's insulin; the registers are then unknown.
        assertEquals(Input.Unavailable("autosens.doses.future_dose"), AutosensInputs.boluses(now - 2 * hour, doses.read()))
        val settings = AutosensInputs.settings(profile) as AutosensProfile.On
        val local = AutosensInputs.local(now, profile, settings, doses.read(), meals.read(), steady())
        assertEquals(listOf("today"), (local.treatments as Input.Provided).value.map { it.id })
        assertEquals(Input.Provided(180.0), local.carbAbsorptionMinutes)
        val readings = (local.readings as Input.Provided).value
        assertEquals(13, readings.size)
        // 21:30 in Madrid.
        assertEquals(21 * 60 + 30, readings.last().localMinuteOfDay)
        assertEquals(Input.Unavailable("autosens.meals.unreadable"),
            AutosensInputs.local(now, profile, settings, doses.read(), MealLogRead.Failed("x"), steady()).treatments)

        // Basal by day in Madrid: two doses in force for the same day are both that day's basal (ADR 0082, a split
        // basal); an empty day is absent.
        fun basal(id: String, notedAt: Long, units: String, date: String) =
            BasalEvent.Dose(id, notedAt, "test/synthetic", units, notedAt, date)
        val log = BasalLogRead.Available(BasalLogState(listOf(basal("a", now - 3 * hour, "20", "2026-12-04"),
            basal("b", now - 2 * hour, "22", "2026-12-04"), basal("c", now - 50 * hour, "18", "2026-12-02")),
            emptyList(), emptyList()))
        assertEquals(Input.Provided(mapOf(0 to 42.0, 2 to 18.0)), AutosensInputs.basalByDaysAgo(now, Input.Provided(madrid), log))
        assertEquals(Input.Unavailable(AutosensInputs.BASAL_UNREADABLE),
            AutosensInputs.basalByDaysAgo(now, Input.Provided(madrid), BasalLogRead.Failed("x")))
        val dynamic = AutosensInputs.dynamic(now, profile, settings, doses.read(), log)
        // Next keeps no basal schedule in units: a declared none.
        assertEquals(Input.Provided(0.0), dynamic.scheduleBasalSumU)
        assertEquals(Input.Provided(40.0), dynamic.typicalTddU)
        // The typical daily dose left blank is a declared «none»: the week's average decides, as Legacy.
        val blank = profile(*on.filterNot { it.first == ProfileLimit.TDD_TYPICAL }.toTypedArray())
        assertEquals(Input.Provided(null),
            AutosensInputs.dynamic(now, blank, AutosensInputs.settings(blank) as AutosensProfile.On, doses.read(), log).typicalTddU)
    }

    private fun localResult(ratio: Double?, at: Long = now) = LocalAutosensResult("e", LocalAutosensRules.ID,
        LocalAutosensRules.LEGACY_SHA, at, "f".repeat(64),
        if (ratio == null) LocalAutosensOutcome.Unavailable(listOf("autosens.doses.unreadable"))
        else LocalAutosensOutcome.Computed(ratio, "Sensible", emptyList(), false, AutosensInputSummary(100, 2, 80.0, 180.0, 120.0),
            40, 120))

    @Test fun theAdvisorStoresOneSuggestionPerStretchAndDayAndNotifiesOnlyANewOne() {
        val store = InMemoryIsfSuggestionStore()
        var ids = 0
        val actions = IsfSuggestionActions(store, { "s${++ids}" }, { now })
        val notified = mutableListOf<IsfSuggestion>()
        val profile = profile(*on, sensitivity = listOf(TimeSegment(0, 720, entered("50")), TimeSegment(720, 1440, entered("40"))))

        val first = AutosensAdvisorTrigger.run(actions, store, profile, localResult(0.8), notified::add)
        val inserted = (first as AutosensAdvisorOutcome.Inserted).suggestion
        assertEquals(AutosensAdvisorTrigger.SUGGESTED, first.code)
        assertEquals("autosens-720-1440-2026-12-04", inserted.id)
        assertEquals(IsfSuggestionSource.AUTOSENS_ADVISOR, inserted.evidence.source)
        assertEquals(40.0, inserted.evidence.oldIsf, 0.0)
        assertEquals(50.0, inserted.evidence.newIsf, 0.0)
        assertEquals(0.8, inserted.evidence.autosensRatio!!, 0.0)
        assertEquals(AutosensAdvisorRules.ID, inserted.ruleSetId)
        assertEquals("Autosens: Sensible (Ratio 0.80)", inserted.reason)
        assertEquals(listOf(inserted), notified)

        // A second dose the same day: nothing stored or notified again, also once it was discarded.
        assertEquals(AutosensAdvisorOutcome.Skipped(AutosensAdvisorTrigger.ALREADY_TODAY),
            AutosensAdvisorTrigger.run(actions, store, profile, localResult(0.8, now + hour), notified::add))
        actions.discard(inserted.id)
        assertEquals(AutosensAdvisorOutcome.Skipped(AutosensAdvisorTrigger.ALREADY_TODAY),
            AutosensAdvisorTrigger.run(actions, store, profile, localResult(0.8, now + hour), notified::add))
        assertEquals(1, notified.size)
    }

    @Test fun theAdvisorSaysWhyItStoredNothing() {
        val store = InMemoryIsfSuggestionStore()
        val actions = IsfSuggestionActions(store, { "x" }, { now })
        val notified = mutableListOf<IsfSuggestion>()
        val profile = profile(*on)
        fun run(local: LocalAutosensResult, gate: ProfileGateState? = profile) =
            AutosensAdvisorTrigger.run(actions, store, gate, local, notified::add)
        assertEquals(AutosensAdvisorOutcome.Skipped(AutosensAdvisorRules.NO_SUGGESTION_WITHIN_NOISE), run(localResult(1.03)))
        assertEquals(AutosensAdvisorOutcome.Skipped(AutosensAdvisorRules.NO_SUGGESTION_CHANGE_TOO_SMALL),
            run(localResult(0.94), profile(*on, sensitivity = listOf(TimeSegment(0, 1440, entered("5"))))))
        assertEquals(AutosensAdvisorOutcome.Skipped("autosens.doses.unreadable"), run(localResult(null)))
        assertEquals(AutosensAdvisorOutcome.Skipped(AutosensInputs.ISF_NOT_CONFIGURED),
            run(localResult(0.8), profile(*on, sensitivity = listOf(TimeSegment(0, 1440, ProfileValue.NotConfigured)))))
        assertEquals(AutosensAdvisorOutcome.Skipped(AutosensInputs.GLUCOSE_UNIT_NOT_MG_DL),
            run(localResult(0.8), profile(*on, unit = GlucoseUnit.MMOL_L)))

        // One suggestion of «Comprobar ISF» pending for the stretch: Legacy keeps one pending per stretch.
        val pending = IsfSuggestion("check", now - hour, "night_1080_1440", 1080, 1440, IsfSuggestionDirection.INCREASE,
            "x", IsfSuggestionEvidence(IsfSuggestionSource.ISF_CHECK, 50.0, 55.0), "rules")
        val busy = InMemoryIsfSuggestionStore(listOf(pending))
        assertEquals(AutosensAdvisorOutcome.Skipped(AutosensAdvisorTrigger.PENDING_EXISTS), AutosensAdvisorTrigger.run(
            IsfSuggestionActions(busy, { "x" }, { now }), busy, profile, localResult(0.8), notified::add))

        val broken = InMemoryIsfSuggestionStore().apply { failure = IsfSuggestionCodes.READ_FAILED }
        assertEquals(AutosensAdvisorOutcome.Failed(IsfSuggestionCodes.READ_FAILED), AutosensAdvisorTrigger.run(
            IsfSuggestionActions(broken, { "x" }, { now }), broken, profile, localResult(0.8), notified::add))
        assertTrue(notified.isEmpty())
        assertEquals(IsfSuggestionRead.Available(emptyList()), store.read())
    }

    @Test fun theAnalysisCardShowsTheSwitchOrTheThreeParts() {
        assertEquals(listOf(AutosensText.OFF), AutosensText.check(AutosensProfile.Off, null, madrid))
        assertEquals(listOf(AutosensText.NOT_CHOSEN),
            AutosensText.check(AutosensProfile.Unavailable("profile.autosens_enabled.not_configured"), null, madrid))
        assertEquals(listOf("Autosens no se puede calcular. Revisa la tarjeta Autosens de Ajustes → Cálculo."),
            AutosensText.check(AutosensProfile.Unavailable("profile.autosens_min_ratio.not_configured"), null, madrid))
        val run = adjusted()
        assertEquals(listOf(
            "Calculado a las 21:30",
            "Combinado: ×0,70 · ${run.hybrid.reason}",
            "Sensibilidad (24 h): ×1,00 · Datos insuficientes",
            "Lecturas: 0 · desviaciones válidas: 0 en 8 h, 0 en 24 h",
            "Dosis diaria (TDD): ×0,70",
            "Últimas 24 h: 22 U · media de 7 días: 18,6 U · referencia: 40 U · basal: 45 % de la dosis diaria habitual",
        ), AutosensText.check(run.settings, run, madrid))
        val hypo = checkNotNull(AutosensInputs.run(now, profile(*on), doses.read(), meals.read(), emptyBasal, steady(last = 65)))
        assertEquals("Combinado: ×1, sin ajuste. Ha habido una glucosa por debajo de 70 mg/dL en las últimas 12 horas.",
            AutosensText.check(hypo.settings, hypo, madrid)[1])
    }

    @Test fun theAuditRecordExplainsTheRatioAndSurvivesTheLedger() {
        val run = adjusted()
        val profile = profile(*on)
        val request = TestCalculation.request(now, profile, null, null, form, doses.read(), run.adjustment)
        val result = TestCalculation.calculate(request)
        val audit = CalculationAudit.record(request, result, null, null, null, run)
        val lines = audit.resultText.lines()
        assertEquals("codec=${CalculationAudit.RESULT_CODEC_AUTOSENS}", lines.first())
        for (line in listOf("autosens.ratio=0.7", "autosens.reason=${run.hybrid.reason}",
            "autosens.state=autosens.hybrid.adjusted", "autosens.reference=${run.hybrid.inputFingerprintSha256}",
            "autosens.settings=min=0.7;max=1.2;absorption_min=180;typical_tdd=40",
            "autosens.hybrid.validation=pending", "autosens.hybrid.blocked=false",
            "autosens.local.ratio=1.0", "autosens.local.flag=insufficient_data", "autosens.local.readings=0",
            "autosens.local.input_sha256=${run.local.inputFingerprintSha256}",
            "autosens.tdd.ratio=0.7", "autosens.tdd.basal_source=tdd_heuristic", "autosens.tdd.recent_u=22.0",
            "autosens.tdd.baseline_u=40.0", "step.meal.fact.autosens_ratio=0.7", "step.correction.fact.sensitivity_base_mg_dl_per_u=50.0")) {
            assertTrue(line, line in lines)
        }
        // The record names the adjustment the request carried, or none at all.
        assertEquals(CalculationAudit.AUTOSENS_MISMATCH,
            runCatching { CalculationAudit.record(request, result, null, null) }.exceptionOrNull()?.message)
        val plain = TestCalculation.request(now, profile, null, null, form, doses.read())
        assertEquals(CalculationAudit.AUTOSENS_MISMATCH, runCatching {
            CalculationAudit.record(plain, TestCalculation.calculate(plain), null, null, null, run)
        }.exceptionOrNull()?.message)

        // Noted with its dose and read back unchanged.
        clock = now
        doses.noteDose("given", "5.3", DoseOrigin.TEST_CALCULATION, audit, "5.3")
        val stored = (doses.read() as LedgerRead.Available).state.doses.single { it.eventId == "given" }
        assertEquals(audit, stored.calculation)
    }

    @Test fun everyNewCauseHasItsOwnSentence() {
        val codes = listOf("autosens.doses.read_pending", "autosens.doses.unreadable", "autosens.doses.tracking_not_started",
            "autosens.meals.read_pending", "autosens.meals.unreadable", "autosens.meals.tracking_not_started",
            AutosensInputs.BASAL_READ_PENDING, AutosensInputs.BASAL_UNREADABLE, AutosensInputs.GLUCOSE_UNIT_NOT_MG_DL,
            AutosensInputs.ISF_NOT_CONFIGURED, AutosensAdvisorRules.ISF_NOT_POSITIVE,
            AutosensCauses.RATIO_BOUNDS_INVALID, AutosensCauses.RATIO_BOUNDS_EXCLUDE_NEUTRAL,
            AutosensCauses.SENSITIVITY_SEGMENTS_INVALID,
            AutosensCauses.SENSITIVITY_NOT_CONFIGURED, AutosensCauses.SENSITIVITY_NOT_POSITIVE,
            AutosensCauses.CARB_RATIO_SEGMENTS_INVALID, AutosensCauses.CARB_RATIO_NOT_CONFIGURED,
            AutosensCauses.CARB_RATIO_NOT_POSITIVE, AutosensCauses.ABSORPTION_NOT_POSITIVE, AutosensCauses.TREATMENT_INVALID,
            AutosensCauses.BOLUS_INVALID, AutosensCauses.REAL_BASAL_INVALID, AutosensCauses.SCHEDULE_BASAL_INVALID,
            AutosensCauses.TYPICAL_TDD_INVALID, AutosensCauses.PROFILE_UNCONFIRMED, AutosensCauses.DIA_NOT_POSITIVE,
            AutosensCauses.PEAK_NOT_POSITIVE, AutosensCauses.PEAK_NOT_BEFORE_END, AutosensCauses.WALSH_PEAK_INCOMPATIBLE,
            "profile.autosens_min_ratio.not_configured", "profile.tdd_typical.invalid", "profile.carb_absorption.invalid")
        codes.forEach { code ->
            val text = AutosensText.cause(code)
            assertFalse("$code → $text", text.contains(code))
            assertTrue(code, text.endsWith("."))
        }
        listOf("autosens.carb_ratio_adjusted.invalid_for_candidate", "autosens.sensitivity_adjusted.invalid_for_candidate")
            .forEach { assertNotEquals(it, TestCalculationText.cause(it)) }
        // Technical log tokens: every advisor code is a stable token.
        (listOf(AutosensAdvisorTrigger.SUGGESTED, AutosensAdvisorTrigger.ALREADY_TODAY, AutosensAdvisorTrigger.PENDING_EXISTS,
            AutosensAdvisorTrigger.RUN_FAILED, AutosensAdvisorRules.NO_SUGGESTION_WITHIN_NOISE,
            AutosensAdvisorRules.NO_SUGGESTION_CHANGE_TOO_SMALL) + codes).forEach {
            assertTrue(it, org.bolusai.status.DiagnosticTokens.valid(it))
        }
    }
}
