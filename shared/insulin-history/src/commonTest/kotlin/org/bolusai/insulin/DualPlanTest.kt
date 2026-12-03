package org.bolusai.insulin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** ADR 0038: the local record of dual plans. Synthetic plans only. */
class DualPlanTest {
    private val store = InMemoryDualPlanStore()
    private val hour = 3_600_000L
    private val expiry = 6 * hour

    private fun opened(id: String, at: Long, later: String = "1.5", after: Int = 120) =
        DualPlanEvent.Opened(id, at, "test/synthetic", "d-$id", "3.5", later, after, "5")

    private fun state() = (store.read() as DualPlanRead.Available).state

    @Test fun aPlanIsPendingUntilItIsClosedOrTooOld() {
        assertNull(state().pending(0, expiry))
        assertEquals(AppendOutcome.Appended, store.append(opened("p1", 1_000)))
        val plan = state().pending(1_000, expiry)!!
        assertEquals(1_000 + 120 * 60_000L, plan.dueAtEpochMs)
        assertEquals(plan, state().pending(1_000 + expiry, expiry))
        // One millisecond past the expiry it is no longer offered; it stays in the record.
        assertNull(state().pending(1_001 + expiry, expiry))
        assertEquals(1, state().plans.size)
        // A clock before the plan never shows it as pending.
        assertNull(state().pending(999, expiry))
    }

    @Test fun givingOrCancellingClosesThePlanOnce() {
        store.append(opened("p1", 1_000))
        assertEquals(AppendOutcome.Rejected(DualPlanCodes.CLOSE_WITHOUT_DOSE),
            store.append(DualPlanEvent.Closed("c1", 2_000, "test/synthetic", "p1", DualPlanOutcome.GIVEN, null)))
        assertEquals(AppendOutcome.Rejected(DualPlanCodes.CLOSE_WITHOUT_DOSE),
            store.append(DualPlanEvent.Closed("c1", 2_000, "test/synthetic", "p1", DualPlanOutcome.CANCELLED, "d2")))
        assertEquals(AppendOutcome.Rejected(DualPlanCodes.UNKNOWN_PLAN),
            store.append(DualPlanEvent.Closed("c1", 2_000, "test/synthetic", "nope", DualPlanOutcome.CANCELLED, null)))
        val given = DualPlanEvent.Closed("c1", 2_000, "test/synthetic", "p1", DualPlanOutcome.GIVEN, "d2")
        assertEquals(AppendOutcome.Appended, store.append(given))
        assertEquals(AppendOutcome.Replayed, store.append(given.copy(atEpochMs = 3_000)))
        assertEquals(AppendOutcome.Rejected(DualPlanCodes.ALREADY_CLOSED),
            store.append(DualPlanEvent.Closed("c2", 3_000, "test/synthetic", "p1", DualPlanOutcome.CANCELLED, null)))
        assertNull(state().pending(2_500, expiry))
        assertEquals(given, state().plans.single().closed)
    }

    @Test fun theNewestOpenPlanIsTheOneOffered() {
        store.append(opened("p1", 1_000))
        store.append(opened("p2", 2_000, later = "2"))
        assertEquals("p2", state().pending(3_000, expiry)!!.opened.eventId)
        store.append(DualPlanEvent.Closed("c2", 4_000, "test/synthetic", "p2", DualPlanOutcome.CANCELLED, null))
        // The older one was superseded: it is not brought back.
        assertNull(state().pending(5_000, expiry))
    }

    @Test fun malformedPlansAreRejectedWithStableCodes() {
        assertEquals(AppendOutcome.Rejected(DualPlanCodes.LATER_NOT_POSITIVE), store.append(opened("p1", 1, later = "0")))
        assertEquals(AppendOutcome.Rejected(DualPlanCodes.UNITS_NOT_CANONICAL), store.append(opened("p1", 1, later = "1,5")))
        assertEquals(AppendOutcome.Rejected(DualPlanCodes.INVALID_MINUTES), store.append(opened("p1", 1, after = 0)))
        assertEquals(AppendOutcome.Rejected(DualPlanCodes.INVALID_EVENT_ID), store.append(opened("p 1", 1)))
        store.append(opened("p1", 1))
        assertEquals(AppendOutcome.Rejected(DualPlanCodes.EVENT_ID_CONFLICT), store.append(opened("p1", 1, later = "2")))
        assertEquals(1, state().plans.size)
        assertNull(DualPlanState.fold(listOf(DualPlanEvent.Closed("c1", 1, "w", "p1", DualPlanOutcome.CANCELLED, null))))
    }
}
