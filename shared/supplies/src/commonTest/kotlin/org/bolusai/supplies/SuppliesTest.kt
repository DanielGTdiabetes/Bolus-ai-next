package org.bolusai.supplies

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SuppliesTest {
    private var now = 1_000L
    private var next = 0
    private val store = InMemorySupplyStore()
    private val log = SupplyLog(store, SupplyClock { now }, "test/1")
    private val ids = { "e${next++}" }

    private fun state() = (log.read() as SupplyRead.Available).state
    private fun needles() = state().stock(SupplyItem.NEEDLES)

    @Test
    fun nothingCountedIsUnknownNeverZeroAndNeverLow() {
        val stock = needles()
        assertNull(stock.quantity)
        assertNull(stock.threshold)
        assertFalse(stock.low)
        // Legacy decrements only a known quantity above zero.
        assertEquals(SupplyAppendOutcome.Appended, log.use(SupplyItem.NEEDLES, "dose1"))
        assertNull(needles().quantity)
    }

    @Test
    fun theFormSavesCountsAndThresholdsTogetherAndOnlyWhatChanged() {
        assertEquals(SupplyAppendOutcome.Appended, log.save(state(), listOf(SupplyEntry(SupplyItem.NEEDLES, 12, 10),
            SupplyEntry(SupplyItem.SENSORS, 3, null)), ids))
        assertEquals(3, state().events.size)
        assertEquals(12, needles().quantity)
        assertEquals(10, needles().threshold)
        assertEquals(3, state().stock(SupplyItem.SENSORS).quantity)
        assertNull(state().stock(SupplyItem.SENSORS).threshold)
        // Nothing changed: nothing is stored.
        assertEquals(SupplyAppendOutcome.Replayed, log.save(state(), listOf(SupplyEntry(SupplyItem.NEEDLES, 12, 10)), ids))
        assertEquals(3, state().events.size)
        // A blank quantity keeps the count; a blank threshold stops the warning.
        log.save(state(), listOf(SupplyEntry(SupplyItem.NEEDLES, null, null)), ids)
        assertEquals(12, needles().quantity)
        assertNull(needles().threshold)
    }

    @Test
    fun eachDoseUsesOneNeedleOnceAndNeverBelowZero() {
        log.save(state(), listOf(SupplyEntry(SupplyItem.NEEDLES, 2, 2)), ids)
        assertFalse(needles().low)
        assertEquals(SupplyAppendOutcome.Appended, log.use(SupplyItem.NEEDLES, "dose1"))
        assertEquals(1, needles().quantity)
        assertTrue(needles().low)
        now = 2_000L
        assertEquals(SupplyAppendOutcome.Replayed, log.use(SupplyItem.NEEDLES, "dose1"))
        assertEquals(1, needles().quantity)
        log.use(SupplyItem.NEEDLES, "dose2")
        log.use(SupplyItem.NEEDLES, "dose3")
        assertEquals(0, needles().quantity)
        assertEquals(SupplyAppendOutcome.Rejected(SupplyCodes.DOSE_ALREADY_USED),
            store.append(listOf(SupplyEvent.Use("other", now, "w", SupplyItem.NEEDLES, "dose2"))))
    }

    @Test
    fun theNoticeIsDueOncePerDayWhileLow() {
        log.save(state(), listOf(SupplyEntry(SupplyItem.NEEDLES, 5, 5)), ids)
        log.use(SupplyItem.NEEDLES, "dose1")
        assertTrue(state().noticeDue(SupplyItem.NEEDLES, "2026-12-04"))
        assertEquals(SupplyAppendOutcome.Appended, log.noticed(SupplyItem.NEEDLES, "2026-12-04", 4))
        assertFalse(state().noticeDue(SupplyItem.NEEDLES, "2026-12-04"))
        assertEquals(SupplyAppendOutcome.Replayed, log.noticed(SupplyItem.NEEDLES, "2026-12-04", 4))
        assertTrue(state().noticeDue(SupplyItem.NEEDLES, "2026-12-05"))
        assertFalse(state().noticeDue(SupplyItem.SENSORS, "2026-12-05"))
    }

    @Test
    fun invalidValuesAreRejectedWithStableCodesAndNothingIsStored() {
        assertEquals(SupplyAppendOutcome.Rejected(SupplyCodes.INVALID_QUANTITY),
            log.save(state(), listOf(SupplyEntry(SupplyItem.NEEDLES, -1, null)), ids))
        assertEquals(SupplyAppendOutcome.Rejected(SupplyCodes.INVALID_THRESHOLD),
            log.save(state(), listOf(SupplyEntry(SupplyItem.NEEDLES, 3, 0)), ids))
        assertEquals(SupplyAppendOutcome.Rejected(SupplyCodes.INVALID_DAY),
            store.append(listOf(SupplyEvent.Notice("n1", 1L, "w", SupplyItem.NEEDLES, "4-12-2026", 1))))
        assertTrue(state().events.isEmpty())
    }

    @Test
    fun aBatchIsAllOrNothingAndConflictsAreRejected() {
        val count = SupplyEvent.Count("c1", 1L, "w", SupplyItem.NEEDLES, 4)
        assertEquals(SupplyAppendOutcome.Appended, store.append(listOf(count)))
        assertEquals(SupplyAppendOutcome.Rejected(SupplyCodes.EVENT_ID_CONFLICT),
            store.append(listOf(count.copy(quantity = 5))))
        assertEquals(SupplyAppendOutcome.Rejected(SupplyCodes.EVENT_ID_CONFLICT),
            store.append(listOf(count, SupplyEvent.Count("c2", 1L, "w", SupplyItem.SENSORS, 1))))
        assertEquals(1, state().events.size)
        assertNull(SupplyState.fold(listOf(count, count)))
    }
}
