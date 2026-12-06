package org.bolusai.next

import org.bolusai.dexcomg7.ApprovedPermissionSet
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.engine.candidate.Warnings
import org.bolusai.next.application.GlucoseChoice
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.TestCalculationForm
import org.bolusai.next.ui.BolusLayout
import org.bolusai.next.ui.BolusRefresh
import org.bolusai.next.ui.Cancellable
import org.bolusai.next.ui.ScreenTicker
import org.bolusai.next.ui.TestCalculationModel
import org.bolusai.next.ui.TickScheduler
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR 0084: Bolo repaints by itself while it is in view, with an injected clock and scheduler. Synthetic profile and
 * readings only. Nothing here waits for real time: every tick is fired by [FakeScheduler].
 */
class BolusRefreshTest {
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

    /** Measured two minutes before [at]: current until [at] + 8 min, expired after. */
    private val reading = LatestReadingPresentation.Reading(190, at - 2 * minute, 2 * minute, at - 2 * minute + 3_000,
        ApprovedPermissionSet("adr0023-i2b-2026-10-12", "c".repeat(64)), "ab12cd34", "SYNTHETIC_TREND")

    private val dexcomForm = TestCalculationForm(carbs = "60", fiber = "0", fat = "0", protein = "0",
        glucoseChoice = GlucoseChoice.DEXCOM, iobUnits = "0")

    /** Typed one minute before [at]: usable until [at] + 9 min, expired after. */
    private val typedForm = dexcomForm.copy(glucoseChoice = GlucoseChoice.MANUAL, glucoseMgDl = "190",
        glucoseEnteredAtEpochMs = at - minute)

    /** A main-thread scheduler driven by [now]: [advanceBy] fires every tick that falls due, in order. */
    private inner class FakeScheduler : TickScheduler {
        private inner class Entry(val dueAt: Long, val action: Runnable)
        private val queue = mutableListOf<Entry>()
        val pending: Int get() = queue.size

        override fun schedule(delayMs: Long, action: Runnable): Cancellable {
            val entry = Entry(now + delayMs, action)
            queue += entry
            return Cancellable { queue.remove(entry) }
        }

        fun advanceBy(ms: Long) {
            val end = now + ms
            while (true) {
                val next = queue.minByOrNull { it.dueAt }?.takeIf { it.dueAt <= end } ?: break
                queue.remove(next)
                now = next.dueAt
                next.action.run()
            }
            now = end
        }
    }

    /** Bolo as the activity wires it, with a result calculated at [at] from [form]; [painted] collects each repaint. */
    private inner class Bolo(val form: TestCalculationForm, val typing: () -> Boolean = { false }) {
        val model = TestCalculationModel().also { it.update(form) }
        val scheduler = FakeScheduler()
        val painted = mutableListOf<String>()
        var rereads = 0
        private fun dependencies(instant: Long) = TestCalculation.dependencies(state, null, reading, model.form, atEpochMs = instant)

        fun calculate(recalculated: Boolean) {
            val request = TestCalculation.request(now, state, null, reading, model.form)
            model.store(TestCalculation.calculate(request), now, dependencies(now), request = request, recalculated = recalculated)
        }

        val refresh = BolusRefresh(model, { now }, ::dependencies, typing, reread = { rereads++ },
            recalculate = { calculate(recalculated = true) },
            repaint = { painted += BolusLayout.glucoseSummary(model.form, now, TestCalculation.dexcomGlucoseAge(reading, now)) })
        val ticker = ScreenTicker(scheduler, BolusRefresh.INTERVAL_MS) { refresh.tick() }

        init { calculate(recalculated = false) }
    }

    private fun total(model: TestCalculationModel) = (checkNotNull(model.result).total as StepOutcome.Computed).units

    @Test fun theTickerFiresEveryIntervalAndNothingIsLeftPendingOnceStopped() {
        val scheduler = FakeScheduler()
        var ticks = 0
        val ticker = ScreenTicker(scheduler, 30_000) { ticks++ }
        ticker.start()
        ticker.start()
        assertEquals(1, scheduler.pending)
        scheduler.advanceBy(29_999)
        assertEquals(0, ticks)
        scheduler.advanceBy(1)
        assertEquals(1, ticks)
        scheduler.advanceBy(90_000)
        assertEquals(4, ticks)
        assertEquals(1, scheduler.pending)
        ticker.stop()
        assertFalse(ticker.running)
        assertEquals(0, scheduler.pending)
        scheduler.advanceBy(10 * minute)
        assertEquals(4, ticks)
        // A tick that stops its own ticker (Bolo left while it ran) arms nothing more.
        lateinit var selfStopping: ScreenTicker
        selfStopping = ScreenTicker(scheduler, 30_000) { ticks++; selfStopping.stop() }
        selfStopping.start()
        scheduler.advanceBy(5 * minute)
        assertEquals(5, ticks)
        assertEquals(0, scheduler.pending)
        // A tick whose repaint starts the ticker again (render on Bolo) still leaves one tick pending, not two.
        lateinit var restarting: ScreenTicker
        restarting = ScreenTicker(scheduler, 30_000) { ticks++; restarting.start() }
        restarting.start()
        scheduler.advanceBy(60_000)
        assertEquals(7, ticks)
        assertEquals(1, scheduler.pending)
        restarting.stop()
        assertEquals(0, scheduler.pending)
    }

    /** The mandatory case: a result on screen, ten minutes of injected clock and no touch; it is no longer current. */
    @Test fun aDexcomResultStopsBeingShownAsCurrentAfterTenMinutesWithoutATouch() {
        val bolo = Bolo(dexcomForm)
        val first = checkNotNull(bolo.model.result)
        assertEquals(8.0, total(bolo.model), 0.0)
        bolo.ticker.start()

        // Eight minutes: the reading is still current, the very same result stays and only the age moves.
        bolo.scheduler.advanceBy(8 * minute)
        assertSame(first, bolo.model.result)
        assertFalse(bolo.model.recalculated)
        assertEquals("Dexcom · 190 mg/dL · hace 10 min", bolo.painted.last())

        // Two more minutes: the reading expired at 8 min 30 s; the result was discarded and calculated again.
        bolo.scheduler.advanceBy(2 * minute)
        val now = checkNotNull(bolo.model.result)
        assertFalse(now === first)
        assertTrue(bolo.model.recalculated)
        assertEquals(Input.Unavailable("glucose.dexcom_presentation.expired"), checkNotNull(bolo.model.request).glucose)
        assertTrue(Warnings.NO_GLUCOSE_NO_CORRECTION in now.warnings)
        assertEquals(6.0, total(bolo.model), 0.0)
        assertFalse(now.usableForTreatment)
        assertEquals("Dexcom · caducada · hace 12 min", bolo.painted.last())
        assertTrue(bolo.rereads > 0)
        bolo.ticker.stop()
        assertEquals(0, bolo.scheduler.pending)
    }

    @Test fun aTypedGlucoseResultStopsBeingShownAsCurrentAfterTenMinutesWithoutATouch() {
        val bolo = Bolo(typedForm)
        val first = checkNotNull(bolo.model.result)
        assertEquals(8.0, total(bolo.model), 0.0)
        bolo.ticker.start()
        bolo.scheduler.advanceBy(9 * minute)
        assertSame(first, bolo.model.result)
        assertEquals("A mano · 190 mg/dL · hace 10 min", bolo.painted.last())
        bolo.scheduler.advanceBy(minute)
        assertFalse(bolo.model.result === first)
        assertTrue(bolo.model.recalculated)
        assertEquals(Input.Unavailable(TestCalculation.MANUAL_GLUCOSE_EXPIRED), checkNotNull(bolo.model.request).glucose)
        assertEquals(6.0, total(bolo.model), 0.0)
        assertEquals("A mano · 190 mg/dL · caducada · hace 11 min", bolo.painted.last())
    }

    /** The other mandatory case: the age on screen moves with the clock and nothing is touched. */
    @Test fun theAgeShownChangesWithTheClockWithoutInteraction() {
        val bolo = Bolo(dexcomForm)
        assertEquals("Dexcom · 190 mg/dL · hace 2 min", BolusLayout.glucoseSummary(bolo.model.form, now, TestCalculation.dexcomGlucoseAge(reading, now)))
        bolo.ticker.start()
        bolo.scheduler.advanceBy(3 * minute)
        assertEquals(6, bolo.painted.size)
        assertEquals(listOf("Dexcom · 190 mg/dL · hace 2 min", "Dexcom · 190 mg/dL · hace 3 min",
            "Dexcom · 190 mg/dL · hace 3 min", "Dexcom · 190 mg/dL · hace 4 min", "Dexcom · 190 mg/dL · hace 4 min",
            "Dexcom · 190 mg/dL · hace 5 min"), bolo.painted)

        now = at
        val typed = Bolo(typedForm)
        typed.ticker.start()
        typed.scheduler.advanceBy(2 * minute)
        assertEquals(listOf("A mano · 190 mg/dL · hace 1 min", "A mano · 190 mg/dL · hace 2 min",
            "A mano · 190 mg/dL · hace 2 min", "A mano · 190 mg/dL · hace 3 min"), typed.painted)
    }

    /**
     * While a field has the keyboard an age alone does not repaint, so the keyboard stays; a result that stopped being
     * current is removed anyway.
     */
    @Test fun whileTypingOnlyAResultThatIsNoLongerCurrentRepaints() {
        var typing = true
        val bolo = Bolo(dexcomForm) { typing }
        val first = bolo.model.result
        assertEquals(BolusRefresh.Tick.SKIPPED_WHILE_TYPING, bolo.refresh.tick())
        assertTrue(bolo.painted.isEmpty())
        assertEquals(0, bolo.rereads)
        assertSame(first, bolo.model.result)
        now = at + 9 * minute
        assertEquals(BolusRefresh.Tick.RECALCULATED, bolo.refresh.tick())
        assertEquals(listOf("Dexcom · caducada · hace 11 min"), bolo.painted)
        assertFalse(bolo.model.result === first)
        typing = false
        assertEquals(BolusRefresh.Tick.REPAINTED, bolo.refresh.tick())
        assertEquals(2, bolo.painted.size)
    }

    @Test fun withoutAResultATickOnlyRepaints() {
        val bolo = Bolo(dexcomForm)
        bolo.model.discard()
        now = at + 30 * minute
        assertEquals(BolusRefresh.Tick.REPAINTED, bolo.refresh.tick())
        assertNull(bolo.model.result)
        assertEquals(listOf("Dexcom · caducada · hace 32 min"), bolo.painted)
        assertNotNull(bolo.model.form)
    }

    @Test fun theDependenciesOfADexcomResultFollowTheInstant() {
        val current = TestCalculation.dependencies(state, null, reading, dexcomForm, atEpochMs = at + 8 * minute)
        val expired = TestCalculation.dependencies(state, null, reading, dexcomForm, atEpochMs = at + 8 * minute + 1)
        assertTrue(current.dexcom is Input.Provided)
        assertEquals(Input.Unavailable("glucose.dexcom_presentation.expired"), expired.dexcom)
        // Without an instant, the freshness of the read is kept, as before ADR 0084.
        assertTrue(TestCalculation.dependencies(state, null, reading, dexcomForm).dexcom is Input.Provided)
        // Without a reading the card names the source only; the Dexcom block above says why.
        assertEquals("Dexcom", BolusLayout.glucoseSummary(dexcomForm, at, TestCalculation.dexcomGlucoseAge(null, at)))
    }
}
