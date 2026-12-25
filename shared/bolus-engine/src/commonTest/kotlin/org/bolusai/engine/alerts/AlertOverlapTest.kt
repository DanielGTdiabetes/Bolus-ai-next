package org.bolusai.engine.alerts

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Diagnosis of 2026-12-25: «me da la sensación que cuando indico que se pospongan 30 minutos vuelve a salir antes de
 * esos 30 minutos otra alarma, se van solapando aun cuando la acepto la primera».
 *
 * Every scenario reproduced a defect of that day; the rules of ADR 0122 fixed them and each now asserts what the owner
 * approved. Synthetic readings only.
 */
class AlertOverlapTest {
    private val balanced = AlertPreferences(true, AlertMode.BALANCED, 23 * 60, 7 * 60, 20, 120)
    private val t0 = 1_791_799_200_000L
    private val noon = 12 * 3600

    /** The phone in minutes from the first alarm: a reading every 5 minutes, one evaluation per reading or alarm. */
    private inner class Phone(private val meals: AlertMeals = AlertMeals.Known(emptyList()),
                              private val preferences: AlertPreferences = balanced) {
        var raised: Int? = null
        private val readings = mutableListOf<AlertReading>()
        private var ids = 0
        var episodes = emptyList<AlertEpisode>()
            private set
        var events = AlertEventState()
        /** Every notice shown without sound. */
        val silent = mutableListOf<String>()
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
            val result = AlertEvents.cycle(events, episodes, preferences,
                AlertInput(at(minute), glucose, AlertIob.Known(0.0), meals, raised), noon) { "e${++ids}" }
            episodes = result.cycle.episodes
            events = result.state
            result.silent?.let { silent += "+$minute ${it.kind.code}" }
            result.cycle.notify?.let { sounded += "+$minute ${it.kind.code}" }
        }

        fun press(minute: Int, kind: AlertKind, action: AlertAction) {
            val answer = AlertEvents.act(events, episodes, episodes.single { it.kind == kind }.id, action, at(minute))
            episodes = answer.episodes
            events = answer.state
        }

        fun status(kind: AlertKind) = episodes.single { it.kind == kind }.status
    }

    // ---- What already works -------------------------------------------------------------------------------------

    /** Control: while every reading keeps the condition, «30 min» is 30 minutes counted from the button. */
    @Test
    fun snoozeHoldsWhileEveryReadingStaysLow() {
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
     * A glucose easing down whose 20-minute prediction goes 69, 70, 68, 72, 69: at +5 the condition is not observed
     * and at +10 it is again. The recovery at +15 is one mg/dL up: it is shown without sound.
     */
    private fun wobblingPrediction(action: AlertAction): List<String> {
        val phone = Phone()
        phone.history(104, 100, 96, 92, 89, 86, 83)
        phone.press(1, AlertKind.HYPO_RISK, action)
        listOf(82, 79, 80, 77, 78, 76).forEachIndexed { i, v -> phone.reading((i + 1) * 5, v) }
        return phone.sounded
    }

    @Test
    fun aWobblingPredictionKeepsTheThirtyMinutes() = assertEquals(listOf("+0 hypo_risk"), wobblingPrediction(AlertAction.SNOOZE))

    /** «Entendido» and «Descartar» hold until 15 minutes at 80 or more: one reading of 82 does not end the event. */
    @Test
    fun aWobblingPredictionKeepsAcknowledgeAndDismiss() {
        for (action in listOf(AlertAction.ACKNOWLEDGE, AlertAction.DISMISS)) assertEquals(listOf("+0 hypo_risk"), wobblingPrediction(action))
    }

    /** The same with the glucose itself on the edge of the rule: 75 is a risk, 76 is not, 75 is the same one. */
    @Test
    fun oneMgDlAroundTheThresholdKeepsTheThirtyMinutes() {
        val phone = Phone()
        phone.history(78, 77, 77, 76, 76, 76, 75)
        phone.press(1, AlertKind.HYPO_RISK, AlertAction.SNOOZE)
        phone.reading(5, 76)
        assertEquals(AlertStatus.SNOOZED, phone.status(AlertKind.HYPO_RISK))
        phone.reading(10, 75)
        assertEquals(listOf("+0 hypo_risk"), phone.sounded)
    }

    /** The sensor goes quiet: at +20 the reading is 20 minutes old, only that is evaluated, and the pause goes on. */
    @Test
    fun aLateReadingKeepsTheThirtyMinutes() {
        val phone = Phone()
        phone.history(74, 73, 72)
        phone.press(1, AlertKind.HYPO_RISK, AlertAction.SNOOZE)
        for (minute in 5..20 step 5) phone.evaluate(minute)
        assertEquals(AlertStatus.SNOOZED, phone.status(AlertKind.HYPO_RISK))
        phone.reading(22, 72)
        assertEquals(listOf("+0 hypo_risk"), phone.sounded)
    }

    /** One read of the Dexcom log that fails, or that comes back empty, is not «the low is over». */
    @Test
    fun aFailedOrEmptyReadKeepsTheThirtyMinutes() {
        for (glucose in listOf(AlertGlucose.Unavailable("glucose.log_unreadable"), AlertGlucose.Readings(emptyList()))) {
            val phone = Phone()
            phone.history(74, 73, 72)
            phone.press(1, AlertKind.HYPO_RISK, AlertAction.SNOOZE)
            phone.evaluate(4, glucose)
            assertEquals(AlertStatus.SNOOZED, phone.status(AlertKind.HYPO_RISK))
            phone.reading(5, 72)
            assertEquals(listOf("+0 hypo_risk"), phone.sounded)
        }
    }

    /** Not only lows: a high of 181, 179, 181 is one high. */
    @Test
    fun aHighAroundItsThresholdKeepsTheThirtyMinutes() {
        val phone = Phone()
        phone.history(184, 183, 182, 181)
        phone.press(1, AlertKind.SUSTAINED_HIGH, AlertAction.SNOOZE)
        phone.reading(5, 179)
        phone.reading(10, 181)
        assertEquals(listOf("+0 sustained_high"), phone.sounded)
    }

    // ---- Hypothesis 2: the answer belongs to one kind of notice, not to the event -------------------------------

    /** The everyday case: low, «30 min», fast carbohydrates, and the rise is shown without sound. */
    @Test
    fun theRecoveryOfAPostponedLowIsShownWithoutSound() {
        val phone = Phone()
        phone.history(78, 75, 72)
        phone.press(1, AlertKind.HYPO_RISK, AlertAction.SNOOZE)
        listOf(71, 74, 83, 94).forEachIndexed { i, v -> phone.reading((i + 1) * 5, v) }
        assertEquals(listOf("+0 hypo_risk"), phone.sounded)
        assertEquals(listOf("+15 hypo_recovery"), phone.silent)
    }

    /** A postponed low whose prediction rises to 71 while still falling fast is the same event. */
    @Test
    fun aPostponedLowDoesNotComeBackAsARapidDrop() {
        val phone = Phone()
        phone.history(149, 146, 138, 128, 118, 109, 101)
        phone.press(1, AlertKind.HYPO_RISK, AlertAction.SNOOZE)
        phone.reading(5, 101)
        assertEquals(listOf("+0 hypo_risk"), phone.sounded)
    }

    /**
     * A postponed «Bajada rápida» that becomes «Riesgo de hipoglucemia» does sound inside the thirty minutes: it is
     * worse news, not the same news. Owner decision of 2026-12-25 («Sí, que suene»), and only once.
     */
    @Test
    fun aPostponedRapidDropThatBecomesARiskSounds() {
        val phone = Phone()
        phone.history(166, 158, 150, 142, 134, 126, 118)
        phone.press(1, AlertKind.RAPID_DROP, AlertAction.SNOOZE)
        phone.reading(5, 110)
        phone.reading(10, 101)
        assertEquals(listOf("+0 rapid_drop", "+10 hypo_risk"), phone.sounded)
        // Out of the rules and in again inside the pause: it is the same alarm, still on screen, and it sounded once.
        phone.reading(15, 100)
        assertEquals(AlertStatus.NOTIFIED, phone.status(AlertKind.HYPO_RISK))
        phone.reading(20, 88)
        assertEquals(listOf("+0 rapid_drop", "+10 hypo_risk"), phone.sounded)
    }

    private val lunch = AlertMeals.Known(listOf(AlertMeal("m1", t0 - 120 * 60_000L, 50.0)))

    /** One high after a meal is two episodes and one event: answering the first answers both. */
    @Test
    fun oneHighAfterAMealIsOneAlarm() {
        for (action in AlertAction.entries) {
            val phone = Phone(lunch)
            phone.history(190, 190, 190, 190)
            phone.press(1, AlertKind.POSTMEAL_HIGH, action)
            phone.reading(5, 190)
            assertEquals(listOf("+0 postmeal_high"), phone.sounded)
        }
    }

    /** The other way round: the high is answered first and the meal reaches its 90 minutes inside the pause. */
    @Test
    fun theAfterMealReviewKeepsThePauseOfTheHigh() {
        val phone = Phone(AlertMeals.Known(listOf(AlertMeal("m1", t0 - 80 * 60_000L, 50.0))))
        phone.history(190, 190, 190, 190)
        phone.press(1, AlertKind.SUSTAINED_HIGH, AlertAction.SNOOZE)
        phone.reading(5, 190)
        phone.reading(10, 190)
        assertEquals(listOf("+0 sustained_high"), phone.sounded)
    }

    /** Opening Next evaluates at once (`MainActivity.onResume`), and that is not another alarm. */
    @Test
    fun openingNextDoesNotSoundTheSameHighAgain() {
        val phone = Phone(lunch)
        phone.history(190, 190, 190, 190)
        phone.evaluate(1)
        assertEquals(listOf("+0 postmeal_high"), phone.sounded)
    }

    // ---- Found on the way: the opposite failure -----------------------------------------------------------------

    /** A new low resolves the recovery: the notice saying it has gone up does not stay on screen. */
    @Test
    fun aNewLowTakesTheRecoveryAway() {
        val phone = Phone()
        phone.history(78, 75, 72)
        phone.reading(5, 90)
        phone.reading(10, 72)
        assertEquals(listOf("+0 hypo_risk", "+5 hypo_recovery", "+10 hypo_risk"), phone.sounded)
        val pending = phone.episodes.filter { it.status == AlertStatus.NOTIFIED }.map { it.kind.code }
        assertEquals(listOf("hypo_risk"), pending)
    }

    /**
     * «Descartar» on a recovery is for that recovery: the next low has its own. The diagnosis used 110, 90, 72, 95, which
     * falls over its half hour and gives no recovery with any rule; 80, 76, 72, 95 does.
     */
    @Test
    fun aDismissedRecoveryDoesNotSilenceTheNextOnes() {
        val phone = Phone()
        phone.history(78, 75, 72)
        phone.reading(5, 90)
        phone.press(6, AlertKind.HYPO_RECOVERY, AlertAction.DISMISS)
        val nextDay = 24 * 60
        listOf(80, 76, 72, 95).forEachIndexed { i, v -> phone.reading(nextDay + i * 5, v) }
        assertEquals(listOf("+0 hypo_risk", "+5 hypo_recovery", "+${nextDay + 5} hypo_risk", "+${nextDay + 15} hypo_recovery"), phone.sounded)
    }

    // ---- The rules, at their edges ------------------------------------------------------------------------------

    /** A rise postponed is another event: the low that follows sounds, once. */
    @Test
    fun aPostponedRiseThatEndsInALowSoundsOnce() {
        val phone = Phone(preferences = balanced.copy(mode = AlertMode.ACTIVE))
        phone.history(130, 140, 150)
        assertEquals(listOf("+0 rapid_rise"), phone.sounded)
        phone.press(1, AlertKind.RAPID_RISE, AlertAction.SNOOZE)
        listOf(120, 75, 77, 75).forEachIndexed { i, v -> phone.reading((i + 1) * 5, v) }
        assertEquals(1, phone.sounded.count { it.endsWith("hypo_risk") })
    }

    /** The earlier warning with exercise and the low around its threshold: the low sounds once, answered or not. */
    @Test
    fun theExerciseWarningAndTheLowDoNotTakeTurns() {
        for (action in listOf(null) + AlertAction.entries) {
            val phone = Phone()
            phone.raised = 100
            phone.history(90, 90, 90)
            action?.let { phone.press(1, AlertKind.HYPO_RISK, it) }
            // 75 is the low, 78 only the earlier warning.
            listOf(75, 78, 75, 78, 75).forEachIndexed { i, v -> phone.reading(2 + i, v) }
            assertEquals(listOf("+0 hypo_risk", "+2 hypo_risk"), phone.sounded, "$action")
            // Answered at the low, the turns do not lose the pause.
            phone.press(7, AlertKind.HYPO_RISK, AlertAction.SNOOZE)
            for (minute in 10..35 step 5) phone.reading(minute, if (minute % 10 == 0) 78 else 75)
            assertEquals(2, phone.sounded.size, "$action")
        }
    }

    /** With exercise, 15 minutes at 80 end the low, not the answer to the earlier warning; a new low then sounds. */
    @Test
    fun afterTheLowTheExerciseWarningStaysAnswered() {
        val phone = Phone()
        phone.raised = 100
        phone.history(78, 75, 72)
        phone.press(1, AlertKind.HYPO_RISK, AlertAction.ACKNOWLEDGE)
        for (minute in 5..40 step 5) phone.reading(minute, 90)
        assertEquals(listOf("+0 hypo_risk"), phone.sounded)
        phone.reading(45, 75)
        assertEquals(listOf("+0 hypo_risk", "+45 hypo_risk"), phone.sounded)
    }

    /** «Entendido» on a high holds until 30 minutes in a row below 180. */
    @Test
    fun anAnsweredHighIsOverAfterThirtyMinutesBelow180() {
        for (action in listOf(AlertAction.ACKNOWLEDGE, AlertAction.DISMISS)) for ((below, sounds) in listOf(25 to 1, 30 to 2)) {
            val phone = Phone()
            phone.history(190, 190, 190, 190)
            phone.press(1, AlertKind.SUSTAINED_HIGH, action)
            var minute = 5
            while (minute <= 5 + below) { phone.reading(minute, 170); minute += 5 }
            repeat(4) { phone.reading(minute, 181); minute += 5 }
            assertEquals(sounds, phone.sounded.size, "$action $below")
        }
    }

    /** Unanswered, the high repeats as the preferences say, whichever of its notices is on screen. */
    @Test
    fun anUnansweredHighRepeatsOnceByItsPreferences() {
        val phone = Phone(lunch)
        phone.history(190, 190, 190, 190)
        for (minute in 5..125 step 5) phone.reading(minute, 190)
        assertEquals(listOf("+0 postmeal_high", "+120 postmeal_high"), phone.sounded)
        val dip = Phone()
        dip.history(190, 190, 190, 190)
        dip.reading(5, 178)
        dip.reading(10, 185)
        assertEquals(listOf("+0 sustained_high"), dip.sounded)
        assertEquals(listOf("+10 sustained_high"), dip.silent)
    }

    /** A high answered never silences a low, nor a low a high. */
    @Test
    fun anAnswerIsOnlyForItsOwnEvent() {
        val phone = Phone()
        phone.history(190, 190, 190, 190)
        phone.press(1, AlertKind.SUSTAINED_HIGH, AlertAction.SNOOZE)
        phone.reading(5, 74)
        assertEquals(listOf("+0 sustained_high", "+5 hypo_risk"), phone.sounded)
        val low = Phone()
        low.history(78, 75, 72)
        low.press(1, AlertKind.HYPO_RISK, AlertAction.SNOOZE)
        listOf(120, 185, 190, 195, 200).forEachIndexed { i, v -> low.reading((i + 1) * 5, v) }
        assertEquals(1, low.sounded.count { it.endsWith("sustained_high") })
    }

    /** Compañero lists the drop of a postponed low too: its button leaves the answer to the low as it was. */
    @Test
    fun aButtonOnALesserNoticeNeverReplacesTheOneOfTheLow() {
        val phone = Phone()
        phone.history(149, 146, 138, 128, 118, 109, 101)
        phone.press(1, AlertKind.HYPO_RISK, AlertAction.SNOOZE)
        phone.reading(5, 101)
        phone.press(6, AlertKind.RAPID_DROP, AlertAction.ACKNOWLEDGE)
        assertEquals(LowLevel.LOW, phone.events.low.answer?.level)
        assertEquals(AlertAction.SNOOZE, phone.events.low.answer?.action)
    }

    /**
     * What no sequence of readings, gaps and buttons may break, over synthetic walks with a fixed seed:
     * inside «30 min» on a low nothing of the low sounds above 54, and no low that is there and does not rise is silent for
     * longer than the rules say.
     */
    @Test
    fun noWalkBreaksThePauseOrHidesALow() {
        val random = kotlin.random.Random(20_261_225)
        repeat(3_000) { walk ->
            val phone = Phone()
            // One walk in three is a low that does not rise.
            val stuck = walk % 3 == 0
            var value = if (stuck) random.nextInt(60, 80) else random.nextInt(50, 130)
            var pausedAt: Int? = null
            var quietSince = 0
            var stuckLow = 0
            var previous = Int.MAX_VALUE
            for (minute in 0..240 step 5) {
                val before = phone.sounded.size
                val gap = random.nextInt(12) == 0
                if (gap) {
                    phone.evaluate(minute, AlertGlucose.Unavailable("glucose.log_unreadable"))
                    stuckLow = 0
                } else {
                    value = (value + if (stuck) -random.nextInt(4) / 3 else random.nextInt(-9, 9)).coerceIn(41, 175)
                    phone.reading(minute, value)
                    stuckLow = if (value < 70 && value <= previous) stuckLow + 5 else 0
                    previous = value
                }
                val new = phone.sounded.drop(before)
                val paused = pausedAt?.let { minute < it + 30 } == true
                if (paused && value >= 54) assertEquals(emptyList(), new, "walk $walk +$minute at $value")
                if (new.any { it.endsWith("hypo_risk") }) quietSince = minute
                // Below 70 without rising for 30 minutes: it sounded or was answered inside the last 30.
                if (stuckLow > 30) assertTrue(minute - quietSince <= 30, "walk $walk +$minute at $value")
                if (new.any { it.endsWith("hypo_risk") }) pausedAt = null
                val pending = phone.episodes.firstOrNull { it.kind == AlertKind.HYPO_RISK &&
                    (it.status == AlertStatus.OPEN || it.status == AlertStatus.NOTIFIED) }
                if (pending != null && random.nextInt(2) == 0) {
                    val action = AlertAction.entries.random(random)
                    phone.press(minute, AlertKind.HYPO_RISK, action)
                    quietSince = minute
                    pausedAt = if (action == AlertAction.SNOOZE) minute else null
                }
            }
        }
    }
}
