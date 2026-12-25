package org.bolusai.engine.alerts

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Diagnosis of 2026-12-25: «me da la sensación que cuando indico que se pospongan 30 minutos vuelve a salir antes de
 * esos 30 minutos otra alarma, se van solapando aun cuando la acepto la primera».
 *
 * Tests whose name starts with `defect_` document TODAY'S WRONG BEHAVIOUR: they pass while the defect is there and go
 * red when it is fixed; the fix then replaces the call by an `assertEquals(wanted, …)`. Tests whose name starts with
 * `correct_` describe what already works and must stay green. `wanted` is the rule the owner asked for (30 minutes of
 * silence for that event, broken only below 54 mg/dL or when a postponed «Bajada rápida» becomes «Riesgo de
 * hipoglucemia»); no scenario here goes below 54. Synthetic readings only.
 */
class AlertOverlapDiagnosisTest {
    private val balanced = AlertPreferences(true, AlertMode.BALANCED, 23 * 60, 7 * 60, 20, 120)
    private val t0 = 1_791_799_200_000L
    private val noon = 12 * 3600

    /** The phone in minutes from the first alarm: a reading every 5 minutes, one evaluation per reading or alarm. */
    private inner class Phone(private val meals: AlertMeals = AlertMeals.Known(emptyList())) {
        private val readings = mutableListOf<AlertReading>()
        private var ids = 0
        var episodes = emptyList<AlertEpisode>()
            private set
        /** Every notice that sounded, as «+minutes kind». */
        val sounded = mutableListOf<String>()

        private fun at(minute: Int) = t0 + minute * 60_000L

        /** The past half hour, already stored when the first evaluation runs. The last value is measured at minute 0. */
        fun history(vararg values: Int) {
            values.forEachIndexed { i, v -> readings += AlertReading(at((i - values.size + 1) * 5), v) }
            evaluate(0)
        }

        fun reading(minute: Int, mgDl: Int) {
            readings += AlertReading(at(minute), mgDl)
            evaluate(minute)
        }

        /** The 5-minute alarm of the app, or Next being opened: the same readings are evaluated again. */
        fun evaluate(minute: Int, glucose: AlertGlucose = AlertGlucose.Readings(readings.filter {
            at(minute) - it.measuredAtEpochMs <= CandidateGlucoseAlertRules.WINDOW_MS
        })) {
            val cycle = CandidateGlucoseAlerts.cycle(episodes, balanced,
                AlertInput(at(minute), glucose, AlertIob.Known(0.0), meals), noon) { "e${++ids}" }
            episodes = cycle.episodes
            cycle.notify?.let { sounded += "+$minute ${it.kind.code}" }
        }

        fun press(minute: Int, kind: AlertKind, action: AlertAction) {
            episodes = CandidateGlucoseAlerts.act(episodes, episodes.single { it.kind == kind }.id, action, at(minute))
        }

        fun status(kind: AlertKind) = episodes.single { it.kind == kind }.status
    }

    private fun defect(actual: List<String>, today: List<String>, wanted: List<String>) {
        assertNotEquals(today, wanted, "a defect needs a wanted behaviour that differs from today's")
        assertEquals(today, actual, "today's wrong behaviour changed; if the fix landed, assert the wanted one: $wanted")
    }

    // ---- What already works -------------------------------------------------------------------------------------

    /** Control: while every reading keeps the condition, «30 min» is 30 minutes counted from the button. */
    @Test
    fun correct_snoozeHoldsWhileEveryReadingStaysLow() {
        val phone = Phone()
        phone.history(74)
        phone.press(1, AlertKind.HYPO_RISK, AlertAction.SNOOZE)
        for (minute in 5..30 step 5) phone.reading(minute, 73)
        assertEquals(listOf("+0 hypo_risk"), phone.sounded)
        phone.reading(35, 73)
        assertEquals(listOf("+0 hypo_risk", "+35 hypo_risk"), phone.sounded)
    }

    // ---- Hypothesis 1: one evaluation without the condition erases the answer ----------------------------------

    /**
     * A glucose easing down whose 20-minute prediction goes 69, 70, 68, 72, 69: at +5 the condition is not observed,
     * the episode is resolved (`resolveAbsent`) and at +10 `upsert` reopens it with the snooze erased. The recovery at
     * +15 is one mg/dL up, not a recovery.
     */
    private fun wobblingPrediction(action: AlertAction): List<String> {
        val phone = Phone()
        phone.history(104, 100, 96, 92, 89, 86, 83)
        phone.press(1, AlertKind.HYPO_RISK, action)
        listOf(82, 79, 80, 77, 78, 76).forEachIndexed { i, v -> phone.reading((i + 1) * 5, v) }
        return phone.sounded
    }

    @Test
    fun defect_wobblingPredictionCancelsTheThirtyMinutes() = defect(wobblingPrediction(AlertAction.SNOOZE),
        today = listOf("+0 hypo_risk", "+10 hypo_risk", "+15 hypo_recovery", "+20 hypo_risk"),
        wanted = listOf("+0 hypo_risk"))

    /** «Entendido» and «Descartar» have no agreed duration, but one reading of 82 does not end the event. */
    @Test
    fun defect_wobblingPredictionCancelsAcknowledgeAndDismiss() {
        for (action in listOf(AlertAction.ACKNOWLEDGE, AlertAction.DISMISS)) defect(wobblingPrediction(action),
            today = listOf("+0 hypo_risk", "+10 hypo_risk", "+15 hypo_recovery", "+20 hypo_risk"),
            wanted = listOf("+0 hypo_risk"))
    }

    /** The same with the glucose itself on the edge of the rule: 75 is a risk, 76 is not, 75 is a new one. */
    @Test
    fun defect_oneMgDlAroundTheThresholdCancelsTheThirtyMinutes() {
        val phone = Phone()
        phone.history(78, 77, 77, 76, 76, 76, 75)
        phone.press(1, AlertKind.HYPO_RISK, AlertAction.SNOOZE)
        phone.reading(5, 76)
        assertEquals(AlertStatus.RESOLVED, phone.status(AlertKind.HYPO_RISK))
        phone.reading(10, 75)
        defect(phone.sounded, today = listOf("+0 hypo_risk", "+10 hypo_risk"), wanted = listOf("+0 hypo_risk"))
    }

    /** The sensor goes quiet: at +20 the reading is 20 minutes old, only that is evaluated and the snooze is lost. */
    @Test
    fun defect_aLateReadingCancelsTheThirtyMinutes() {
        val phone = Phone()
        phone.history(74, 73, 72)
        phone.press(1, AlertKind.HYPO_RISK, AlertAction.SNOOZE)
        for (minute in 5..20 step 5) phone.evaluate(minute)
        assertEquals(AlertStatus.RESOLVED, phone.status(AlertKind.HYPO_RISK))
        phone.reading(22, 72)
        defect(phone.sounded, today = listOf("+0 hypo_risk", "+22 hypo_risk"), wanted = listOf("+0 hypo_risk"))
    }

    /** One read of the Dexcom log that fails, or that comes back empty, is taken as «the low is over». */
    @Test
    fun defect_oneFailedOrEmptyReadCancelsTheThirtyMinutes() {
        for (glucose in listOf(AlertGlucose.Unavailable("glucose.log_unreadable"), AlertGlucose.Readings(emptyList()))) {
            val phone = Phone()
            phone.history(74, 73, 72)
            phone.press(1, AlertKind.HYPO_RISK, AlertAction.SNOOZE)
            phone.evaluate(4, glucose)
            assertEquals(AlertStatus.RESOLVED, phone.status(AlertKind.HYPO_RISK))
            phone.reading(5, 72)
            defect(phone.sounded, today = listOf("+0 hypo_risk", "+5 hypo_risk"), wanted = listOf("+0 hypo_risk"))
        }
    }

    /** Not only lows: a high of 181, 179, 181 sounds again ten minutes after «30 min». */
    @Test
    fun defect_aHighAroundItsThresholdCancelsTheThirtyMinutes() {
        val phone = Phone()
        phone.history(184, 183, 182, 181)
        phone.press(1, AlertKind.SUSTAINED_HIGH, AlertAction.SNOOZE)
        phone.reading(5, 179)
        phone.reading(10, 181)
        defect(phone.sounded, today = listOf("+0 sustained_high", "+10 sustained_high"), wanted = listOf("+0 sustained_high"))
    }

    // ---- Hypothesis 2: the answer belongs to one kind of notice, not to the event -------------------------------

    /** The everyday case: low, «30 min», fast carbohydrates, and the rise itself sounds as «Recuperación». */
    @Test
    fun defect_theRecoveryOfAPostponedLowSoundsInsideTheThirtyMinutes() {
        val phone = Phone()
        phone.history(78, 75, 72)
        phone.press(1, AlertKind.HYPO_RISK, AlertAction.SNOOZE)
        listOf(71, 74, 83, 94).forEachIndexed { i, v -> phone.reading((i + 1) * 5, v) }
        defect(phone.sounded, today = listOf("+0 hypo_risk", "+15 hypo_recovery"), wanted = listOf("+0 hypo_risk"))
    }

    /** A postponed low whose prediction rises to 71 while still falling fast comes back as «Bajada rápida». */
    @Test
    fun defect_aPostponedLowComesBackAsARapidDrop() {
        val phone = Phone()
        phone.history(149, 146, 138, 128, 118, 109, 101)
        phone.press(1, AlertKind.HYPO_RISK, AlertAction.SNOOZE)
        phone.reading(5, 101)
        defect(phone.sounded, today = listOf("+0 hypo_risk", "+5 rapid_drop"), wanted = listOf("+0 hypo_risk"))
    }

    /**
     * A postponed «Bajada rápida» that becomes «Riesgo de hipoglucemia» does sound inside the thirty minutes: it is
     * worse news, not the same news. Owner decision of 2026-12-25 («Sí, que suene»), so the fix must keep it.
     */
    @Test
    fun correct_aPostponedRapidDropThatBecomesARiskSounds() {
        val phone = Phone()
        phone.history(166, 158, 150, 142, 134, 126, 118)
        phone.press(1, AlertKind.RAPID_DROP, AlertAction.SNOOZE)
        phone.reading(5, 110)
        phone.reading(10, 101)
        assertEquals(listOf("+0 rapid_drop", "+10 hypo_risk"), phone.sounded)
    }

    private val lunch = AlertMeals.Known(listOf(AlertMeal("m1", t0 - 120 * 60_000L, 50.0)))

    /** One high after a meal is two episodes, one notice per evaluation: answering the first does not stop the second. */
    @Test
    fun defect_oneHighAfterAMealIsTwoAlarms() {
        for (action in AlertAction.entries) {
            val phone = Phone(lunch)
            phone.history(190, 190, 190, 190)
            phone.press(1, AlertKind.POSTMEAL_HIGH, action)
            phone.reading(5, 190)
            defect(phone.sounded, today = listOf("+0 postmeal_high", "+5 sustained_high"), wanted = listOf("+0 postmeal_high"))
        }
    }

    /** The other way round: the high is answered first and the meal reaches its 90 minutes inside the pause. */
    @Test
    fun defect_theAfterMealReviewArrivesInsideThePauseOfTheHigh() {
        val phone = Phone(AlertMeals.Known(listOf(AlertMeal("m1", t0 - 80 * 60_000L, 50.0))))
        phone.history(190, 190, 190, 190)
        phone.press(1, AlertKind.SUSTAINED_HIGH, AlertAction.SNOOZE)
        phone.reading(5, 190)
        phone.reading(10, 190)
        defect(phone.sounded, today = listOf("+0 sustained_high", "+10 postmeal_high"), wanted = listOf("+0 sustained_high"))
    }

    /** Opening Next evaluates at once (`MainActivity.onResume`), so the second notice of that high comes with it. */
    @Test
    fun defect_openingNextRaisesTheSecondAlarmOfTheSameHigh() {
        val phone = Phone(lunch)
        phone.history(190, 190, 190, 190)
        phone.evaluate(1)
        defect(phone.sounded, today = listOf("+0 postmeal_high", "+1 sustained_high"), wanted = listOf("+0 postmeal_high"))
    }

    // ---- Found on the way: the opposite failure -----------------------------------------------------------------

    /** A recovery is not resolved by a new low: both notices stay on screen, one saying it has gone up. */
    @Test
    fun defect_aRecoveryStaysNextToTheNewLow() {
        val phone = Phone()
        phone.history(78, 75, 72)
        phone.reading(5, 90)
        phone.reading(10, 72)
        assertEquals(listOf("+0 hypo_risk", "+5 hypo_recovery", "+10 hypo_risk"), phone.sounded)
        val pending = phone.episodes.filter { it.status == AlertStatus.NOTIFIED }.map { it.kind.code }
        defect(pending, today = listOf("hypo_risk", "hypo_recovery"), wanted = listOf("hypo_risk"))
    }

    /**
     * «Descartar» on a recovery silences the recoveries of every later low for good: its row is reused for ever
     * (`hypo_recovery:<id of the low>`), is not among RESOLVED_WHEN_ABSENT and a dismissed row never expires.
     */
    @Test
    fun defect_aDismissedRecoveryNeverSoundsAgain() {
        val phone = Phone()
        phone.history(78, 75, 72)
        phone.reading(5, 90)
        phone.press(6, AlertKind.HYPO_RECOVERY, AlertAction.DISMISS)
        val nextDay = 24 * 60
        listOf(110, 90, 72, 95).forEachIndexed { i, v -> phone.reading(nextDay + i * 5, v) }
        defect(phone.sounded, today = listOf("+0 hypo_risk", "+5 hypo_recovery", "+${nextDay + 5} hypo_risk"),
            wanted = listOf("+0 hypo_risk", "+5 hypo_recovery", "+${nextDay + 5} hypo_risk", "+${nextDay + 15} hypo_recovery"))
    }
}
