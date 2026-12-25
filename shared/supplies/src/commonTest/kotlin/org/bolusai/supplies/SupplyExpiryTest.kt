package org.bolusai.supplies

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ADR 0118: the insulin in use and the stored supplies that expire. */
class SupplyExpiryTest {
    private val DAY_MS = 86_400_000L
    private var now = 1_000L
    private var next = 0
    private val store = InMemorySupplyStore()
    private val log = SupplyLog(store, SupplyClock { now }, "test/1")
    private val ids = { "e${next++}" }

    private fun state() = (log.read() as SupplyRead.Available).state
    private fun declare(item: ExpiryItem, declaration: ExpiryDeclaration) =
        log.save(state(), emptyList(), mapOf(item to declaration), ids)

    private fun opened(day: String, lasts: Int?, notice: Int? = null, label: String? = null) =
        ExpiryDeclaration(label = label, openedDay = day, lastsDays = lasts, noticeDays = notice)

    private fun step(today: String, hourReached: Boolean = true) =
        ExpiryRules.step(state().expiry, today, hourReached) { SupplyDays.fromEpochDay(it / DAY_MS) }

    /** From now on, what is noted is noted on [day]. */
    private fun on(day: String) { now = SupplyDays.toEpochDay(day) * DAY_MS }

    @Test
    fun aDayIsADayOfTheCalendar() {
        for (day in listOf("2027-02-28", "2028-02-29", "2000-02-29", "2026-12-31", "1970-01-01", "9999-12-31")) {
            assertTrue(SupplyDays.valid(day), day)
            assertEquals(day, SupplyDays.fromEpochDay(SupplyDays.toEpochDay(day)))
        }
        for (day in listOf("2027-02-29", "2100-02-29", "2026-04-31", "2026-13-01", "2026-00-10", "2026-01-00", "26-01-01",
            "2026-1-1", "1969-12-31", "")) {
            assertFalse(SupplyDays.valid(day), day)
        }
        assertEquals(0L, SupplyDays.toEpochDay("1970-01-01"))
        assertEquals(20_454L, SupplyDays.toEpochDay("2026-01-01"))
    }

    @Test
    fun theDaysCrossMonthsYearsAndTheTwentyNinthOfFebruary() {
        assertEquals("2026-05-01", SupplyDays.plus("2026-04-03", 28))
        assertEquals("2027-01-11", SupplyDays.plus("2026-12-14", 28))
        assertEquals("2027-03-01", SupplyDays.plus("2027-02-01", 28))
        assertEquals("2028-02-29", SupplyDays.plus("2028-02-01", 28))
        assertEquals("2028-03-28", SupplyDays.plus("2028-02-29", 28))
        assertEquals("2026-12-28", SupplyDays.plus("2026-11-16", 42))
        assertNull(SupplyDays.plus("9999-12-31", 1))
        assertEquals(-1L, SupplyDays.between("2028-03-01", "2028-02-29"))
        // Every day of eight years follows the one before.
        var day = "2024-01-01"
        repeat(2_922) {
            val following = checkNotNull(SupplyDays.plus(day, 1))
            assertTrue(SupplyDays.valid(following) && following > day, following)
            assertEquals(1L, SupplyDays.between(day, following))
            day = following
        }
        assertEquals("2032-01-01", day)
    }

    @Test
    fun nothingTypedIsUnknownNeverADate() {
        for (item in ExpiryItem.entries) {
            assertEquals(ExpiryDeclaration.NONE, state().expiry.of(item))
            assertNull(state().expiry.daysLeft(item, "2026-12-25"))
        }
        assertEquals(ExpiryStep(emptyList(), null), step("2026-12-25"))
        // Opened without a duration, or a duration without an opening: no day is supposed.
        declare(ExpiryItem.RAPID_PEN_1, opened("2026-12-25", null, notice = 3))
        declare(ExpiryItem.BASAL_PEN, ExpiryDeclaration(lastsDays = 42))
        assertNull(state().expiry.of(ExpiryItem.RAPID_PEN_1).dueDay)
        assertNull(state().expiry.of(ExpiryItem.BASAL_PEN).dueDay)
        assertEquals(ExpiryStep(emptyList(), null), step("2027-12-25"))
    }

    @Test
    fun theTwoRapidPensAndTheBasalOneAreCountedApart() {
        log.save(state(), emptyList(), mapOf(
            ExpiryItem.RAPID_PEN_1 to opened("2026-12-01", 28, label = "Azul"),
            ExpiryItem.RAPID_PEN_2 to opened("2026-12-20", 28, label = "Roja"),
            ExpiryItem.BASAL_PEN to opened("2026-12-01", 42)), ids)
        val expiry = state().expiry
        assertEquals("2026-12-29", expiry.of(ExpiryItem.RAPID_PEN_1).dueDay)
        assertEquals(28L, expiry.daysLeft(ExpiryItem.RAPID_PEN_1, "2026-12-01"))
        assertEquals(4L, expiry.daysLeft(ExpiryItem.RAPID_PEN_1, "2026-12-25"))
        assertEquals(0L, expiry.daysLeft(ExpiryItem.RAPID_PEN_1, "2026-12-29"))
        assertEquals(-1L, expiry.daysLeft(ExpiryItem.RAPID_PEN_1, "2026-12-30"))
        assertEquals(23L, expiry.daysLeft(ExpiryItem.RAPID_PEN_2, "2026-12-25"))
        assertEquals("2027-01-12", expiry.of(ExpiryItem.BASAL_PEN).dueDay)
        // A new one in the first pen leaves the second alone, and the earlier opening stays in the log.
        declare(ExpiryItem.RAPID_PEN_1, opened("2026-12-29", 28, label = "Azul"))
        assertEquals("2027-01-26", state().expiry.of(ExpiryItem.RAPID_PEN_1).dueDay)
        assertEquals("2027-01-17", state().expiry.of(ExpiryItem.RAPID_PEN_2).dueDay)
        assertEquals(4, state().expiry.events.size)
    }

    @Test
    fun aDatedItemLastsUntilThePrintedDayAndCanBeCleared() {
        declare(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2028-02-29", quantity = 1))
        assertEquals(1L, state().expiry.daysLeft(ExpiryItem.GLUCAGON, "2028-02-28"))
        assertEquals(-1L, state().expiry.daysLeft(ExpiryItem.GLUCAGON, "2028-03-01"))
        declare(ExpiryItem.GLUCAGON, ExpiryDeclaration.NONE)
        assertNull(state().expiry.daysLeft(ExpiryItem.GLUCAGON, "2028-02-28"))
        assertEquals(2, state().expiry.events.size)
    }

    @Test
    fun theNoticeIsGivenOnlyOnTheDayItselfUnlessMoreDaysWereTyped() {
        declare(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2027-03-01"))
        assertEquals(ExpiryStep(emptyList(), "2027-03-01"), step("2027-02-27"))
        assertEquals(ExpiryStep(emptyList(), "2027-03-01"), step("2027-03-01", hourReached = false))
        assertEquals(ExpiryStep(listOf(ExpiryItem.GLUCAGON), null), step("2027-03-01"))
        log.expiryNoticed(ExpiryItem.GLUCAGON, "2027-03-01")
        // Given on its day: nothing after it.
        assertEquals(ExpiryStep(emptyList(), null), step("2027-03-02"))
    }

    @Test
    fun theDaysTypedBeforeAreCountedBackFromTheDayItExpires() {
        declare(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2027-03-01", noticeDays = 2))
        assertEquals(ExpiryStep(emptyList(), "2027-02-27"), step("2027-02-26"))
        assertEquals(ExpiryStep(emptyList(), "2027-02-27"), step("2027-02-27", hourReached = false))
        assertEquals(ExpiryStep(listOf(ExpiryItem.GLUCAGON), "2027-02-28"), step("2027-02-27"))
        assertEquals(ExpiryStep(listOf(ExpiryItem.GLUCAGON), "2027-03-01"), step("2027-02-28"))
    }

    @Test
    fun aDayThatPassedInSilenceIsToldOnceAndOnlyOnce() {
        on("2027-02-01")
        declare(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2027-03-01", noticeDays = 1))
        // The notice of the day before is not the one of the day itself.
        log.expiryNoticed(ExpiryItem.GLUCAGON, "2027-02-28")
        // The phone was off on the 1st; on the 3rd it waits for the hour.
        assertEquals(ExpiryStep(emptyList(), "2027-03-03"), step("2027-03-03", hourReached = false))
        assertEquals(ExpiryStep(listOf(ExpiryItem.GLUCAGON), null), step("2027-03-03"))
        log.expiryNoticed(ExpiryItem.GLUCAGON, "2027-03-03")
        for (day in listOf("2027-03-03", "2027-03-04", "2028-03-01")) assertEquals(ExpiryStep(emptyList(), null), step(day))
        // Saving another field afterwards does not bring it back.
        on("2027-03-05")
        declare(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2027-03-01", quantity = 1))
        assertEquals(ExpiryStep(emptyList(), null), step("2027-03-05"))
        // The next date has its own notices.
        declare(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2027-04-01"))
        assertEquals(ExpiryStep(listOf(ExpiryItem.GLUCAGON), null), step("2027-04-02"))
    }

    @Test
    fun aDateNotedWhenItHadComeHasNoLateNotice() {
        on("2027-03-05")
        declare(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2027-03-01"))
        declare(ExpiryItem.KETONE_STRIPS, ExpiryDeclaration(expiresDay = "2027-03-05"))
        assertEquals(ExpiryStep(listOf(ExpiryItem.KETONE_STRIPS), null), step("2027-03-05"))
        assertEquals(ExpiryStep(emptyList(), null), step("2027-03-06"))
        // Noted in time and only renamed after the day: it is still told.
        on("2027-02-01")
        declare(ExpiryItem.RAPID_PEN_1, opened("2027-02-01", 28))
        on("2027-03-05")
        declare(ExpiryItem.RAPID_PEN_1, opened("2027-02-01", 28, label = "Azul"))
        assertEquals(listOf(ExpiryItem.RAPID_PEN_1), step("2027-03-06").notifyNow)
        // Replaced before the late notice: the old one is no longer told.
        declare(ExpiryItem.RAPID_PEN_1, opened("2027-03-05", 28, label = "Azul"))
        assertEquals(ExpiryStep(emptyList(), "2027-04-02"), step("2027-03-06"))
    }

    @Test
    fun aLateNoticeDoesNotHideTheNextDayOfAnother() {
        on("2027-02-01")
        declare(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2027-03-01"))
        declare(ExpiryItem.RAPID_PEN_1, opened("2027-02-10", 28))
        assertEquals(ExpiryStep(listOf(ExpiryItem.GLUCAGON), "2027-03-10"), step("2027-03-02"))
        assertEquals(ExpiryStep(emptyList(), "2027-03-02"), step("2027-03-02", hourReached = false))
    }

    @Test
    fun theNoticeIsGivenOncePerItemAndDay() {
        val declared = ExpiryDeclaration(expiresDay = "2027-03-01", noticeDays = 1)
        log.save(state(), emptyList(), mapOf(ExpiryItem.GLUCAGON to declared, ExpiryItem.KETONE_STRIPS to declared), ids)
        assertEquals(SupplyAppendOutcome.Appended, log.expiryNoticed(ExpiryItem.GLUCAGON, "2027-02-28"))
        assertEquals(ExpiryStep(listOf(ExpiryItem.KETONE_STRIPS), "2027-03-01"), step("2027-02-28"))
        now = 2_000L
        assertEquals(SupplyAppendOutcome.Replayed, log.expiryNoticed(ExpiryItem.GLUCAGON, "2027-02-28"))
        assertEquals(SupplyAppendOutcome.Rejected(SupplyCodes.ALREADY_NOTIFIED), store.append(emptyList(),
            listOf(ExpiryEvent.Notice("other", now, "w", ExpiryItem.GLUCAGON, "2027-02-28"))))
        // The same local day lived again after flying west gives no second notice; the next day does.
        assertEquals(ExpiryStep(listOf(ExpiryItem.KETONE_STRIPS), "2027-03-01"), step("2027-02-28"))
        assertTrue(ExpiryItem.GLUCAGON in step("2027-03-01").notifyNow)
        // Given before the hour (the clock went back): it waits for the next day, never for the same one.
        assertEquals("2027-02-28", step("2027-02-28", hourReached = false).nextDay)
        log.expiryNoticed(ExpiryItem.KETONE_STRIPS, "2027-02-28")
        assertEquals(ExpiryStep(emptyList(), "2027-03-01"), step("2027-02-28", hourReached = false))
    }

    @Test
    fun aNoticeOnScreenStandsWhileItIsTrue() {
        declare(ExpiryItem.RAPID_PEN_1, opened("2027-01-01", 28, notice = 2))
        fun stands(day: String) = ExpiryRules.stands(state().expiry, ExpiryItem.RAPID_PEN_1, day)
        assertFalse(stands("2027-01-26"))
        assertTrue(stands("2027-01-27"))
        assertTrue(stands("2027-02-10"))
        declare(ExpiryItem.RAPID_PEN_1, opened("2027-01-27", 28, notice = 2))
        assertFalse(stands("2027-01-27"))
        assertFalse(ExpiryRules.stands(state().expiry, ExpiryItem.RAPID_PEN_2, "2027-01-27"))
    }

    @Test
    fun oneSaveStoresTheCountsAndTheDatesTogetherAndOnlyWhatChanged() {
        val pen = opened("2026-12-25", 28)
        assertEquals(SupplyAppendOutcome.Appended, log.save(state(), listOf(SupplyEntry(SupplyItem.NEEDLES, 12, 10)),
            mapOf(ExpiryItem.RAPID_PEN_1 to pen, ExpiryItem.GLUCAGON to ExpiryDeclaration.NONE), ids))
        assertEquals(2, state().events.size)
        assertEquals(1, state().expiry.events.size)
        assertEquals(SupplyAppendOutcome.Replayed, log.save(state(), listOf(SupplyEntry(SupplyItem.NEEDLES, 12, 10)),
            mapOf(ExpiryItem.RAPID_PEN_1 to pen), ids))
        // A defect in a date stores no count either.
        assertEquals(SupplyAppendOutcome.Rejected(SupplyCodes.INVALID_DURATION),
            log.save(state(), listOf(SupplyEntry(SupplyItem.NEEDLES, 5, 10)), mapOf(ExpiryItem.RAPID_PEN_1 to opened("2026-12-25", 0)), ids))
        assertEquals(12, state().stock(SupplyItem.NEEDLES).quantity)
        // Neither a date nor a notice touches the needles.
        log.expiryNoticed(ExpiryItem.RAPID_PEN_1, "2027-01-22")
        assertEquals(12, state().stock(SupplyItem.NEEDLES).quantity)
        assertTrue(state().stock(SupplyItem.NEEDLES).noticeDays.isEmpty())
    }

    @Test
    fun whatDoesNotBelongOrCannotBeIsRejectedWithItsCode() {
        fun code(item: ExpiryItem, declaration: ExpiryDeclaration) =
            (declare(item, declaration) as SupplyAppendOutcome.Rejected).code
        assertEquals(SupplyCodes.INVALID_DECLARATION, code(ExpiryItem.GLUCAGON, opened("2026-12-25", 28)))
        assertEquals(SupplyCodes.INVALID_DECLARATION, code(ExpiryItem.BASAL_PEN, ExpiryDeclaration(expiresDay = "2026-12-25")))
        assertEquals(SupplyCodes.INVALID_DECLARATION, code(ExpiryItem.BASAL_PEN, ExpiryDeclaration(label = "Gris")))
        assertEquals(SupplyCodes.INVALID_LABEL, code(ExpiryItem.RAPID_PEN_1, ExpiryDeclaration(label = " ")))
        assertEquals(SupplyCodes.INVALID_LABEL, code(ExpiryItem.RAPID_PEN_1, ExpiryDeclaration(label = "a".repeat(25))))
        assertEquals(SupplyCodes.INVALID_LABEL, code(ExpiryItem.RAPID_PEN_1, ExpiryDeclaration(label = "a\nb")))
        assertEquals(SupplyCodes.INVALID_DAY, code(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2027-02-29")))
        assertEquals(SupplyCodes.INVALID_DAY, code(ExpiryItem.RAPID_PEN_1, opened("9999-12-31", 28)))
        assertEquals(SupplyCodes.INVALID_NOTICE_DAYS, code(ExpiryItem.GLUCAGON, ExpiryDeclaration(noticeDays = -1)))
        assertEquals(SupplyCodes.INVALID_QUANTITY, code(ExpiryItem.GLUCAGON, ExpiryDeclaration(quantity = -1)))
        assertTrue(state().expiry.events.isEmpty())
    }

    @Test
    fun anEventIdIsNeverSharedWithTheCounts() {
        assertEquals(SupplyAppendOutcome.Appended, store.append(listOf(SupplyEvent.Count("a", 1L, "w", SupplyItem.NEEDLES, 4))))
        val declared = ExpiryEvent.Declared("a", 1L, "w", ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2027-03-01"))
        assertEquals(SupplyAppendOutcome.Rejected(SupplyCodes.EVENT_ID_CONFLICT), store.append(emptyList(), listOf(declared)))
        assertEquals(SupplyAppendOutcome.Appended, store.append(emptyList(), listOf(declared.copy(eventId = "b"))))
        assertEquals(SupplyAppendOutcome.Replayed, store.append(emptyList(), listOf(declared.copy(eventId = "b", atEpochMs = 9L))))
        assertEquals(SupplyAppendOutcome.Rejected(SupplyCodes.EVENT_ID_CONFLICT),
            store.append(listOf(SupplyEvent.Count("b", 1L, "w", SupplyItem.NEEDLES, 4))))
        assertNull(SupplyState.fold(listOf(SupplyEvent.Count("b", 1L, "w", SupplyItem.NEEDLES, 4)), listOf(declared.copy(eventId = "b"))))
        assertEquals(1, state().events.size)
    }

    @Test
    fun theLeafletsAreOnlyOfferedForTheirOwnInsulin() {
        assertEquals(InUsePeriod.NOVORAPID_PENFILL, InUsePeriod.offered(ExpiryItem.RAPID_PEN_1))
        assertEquals(InUsePeriod.NOVORAPID_PENFILL, InUsePeriod.offered(ExpiryItem.RAPID_PEN_2))
        assertEquals(InUsePeriod.TOUJEO, InUsePeriod.offered(ExpiryItem.BASAL_PEN))
        assertNull(InUsePeriod.offered(ExpiryItem.GLUCAGON))
        assertEquals(listOf(28, 42), InUsePeriod.entries.map { it.days })
    }
}
