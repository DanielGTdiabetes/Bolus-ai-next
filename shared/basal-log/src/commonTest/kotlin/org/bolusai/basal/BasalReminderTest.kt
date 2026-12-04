package org.bolusai.basal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BasalReminderTest {
    private val minute = 60_000L
    // A synthetic day: due at 18:00 (1080 min), the day ends at 1440 min, tomorrow's due at 2520 min.
    private val due = 1080 * minute
    private val end = 1440 * minute
    private val tomorrow = 2520 * minute

    private fun step(now: Long, taken: Boolean = false, status: BasalReminderStatus? = null) =
        BasalReminderRules.step(now, due, end, tomorrow, taken, status)

    @Test
    fun beforeTheTimeItWaitsForIt() {
        assertEquals(BasalReminderStep(false, due), step(600 * minute))
    }

    @Test
    fun atTheTimeItAsksAndLooksAgainAfterTheSilenceOfLegacy() {
        assertEquals(BasalReminderStep(true, due + BasalReminderRules.REASK_MS), step(due))
        assertEquals(180 * minute, BasalReminderRules.REASK_MS)
    }

    @Test
    fun aBasalNotedTodayOrADismissalKeepsItQuietUntilTomorrow() {
        assertEquals(BasalReminderStep(false, tomorrow), step(due, taken = true))
        assertEquals(BasalReminderStep(false, tomorrow), step(due, status = BasalReminderStatus.Dismissed))
    }

    @Test
    fun aSnoozeWaitsItsFifteenMinutes() {
        val until = due + BasalReminderRules.SNOOZE_MS
        assertEquals(15 * minute, BasalReminderRules.SNOOZE_MS)
        assertEquals(BasalReminderStep(false, until), step(due + minute, status = BasalReminderStatus.Snoozed(until)))
        assertTrue(step(until, status = BasalReminderStatus.Snoozed(until)).notifyNow)
    }

    @Test
    fun onceAskedItWaitsAndNeverCrossesMidnight() {
        val asked = BasalReminderStatus.Asked(due)
        assertEquals(BasalReminderStep(false, due + BasalReminderRules.REASK_MS), step(due + minute, status = asked))
        val lateAsk = BasalReminderStatus.Asked(1400 * minute)
        assertEquals(BasalReminderStep(false, tomorrow), step(1410 * minute, status = lateAsk))
        assertEquals(BasalReminderStep(true, tomorrow), step(1430 * minute))
    }

    @Test
    fun onlyDosesInForceOfThatDayCount() {
        val dose = BasalEvent.Dose("d1", 10L, "w", "12", 5L, "2026-12-04")
        val state = checkNotNull(BasalLogState.fold(listOf(dose)))
        assertTrue(BasalReminderRules.takenOn(state, "2026-12-04"))
        assertFalse(BasalReminderRules.takenOn(state, "2026-12-05"))
        val voided = checkNotNull(BasalLogState.fold(listOf(dose, BasalEvent.Void("v1", 11L, "w", "d1"))))
        assertFalse(BasalReminderRules.takenOn(voided, "2026-12-04"))
    }

    @Test
    fun theTimeIsParsedStrictly() {
        assertEquals(1320, BasalReminderTime.parse("22:00")?.minuteOfDay)
        assertEquals("07:05", BasalReminderTime.parse("7:05")?.text)
        listOf("", "24:00", "22:60", "2200", "22.00", "aa:bb", "22:0").forEach { assertNull(BasalReminderTime.parse(it), it) }
    }
}
