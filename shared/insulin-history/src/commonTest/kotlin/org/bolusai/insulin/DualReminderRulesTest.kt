package org.bolusai.insulin

import kotlin.test.Test
import kotlin.test.assertEquals

/** ADR 0091: the reminder of the second dose is decided once per plan. Synthetic plans only. */
class DualReminderRulesTest {
    private val store = InMemoryDualPlanStore()
    private val minute = 60_000L
    private val expiry = 360 * minute

    private fun opened(id: String, at: Long) = DualPlanEvent.Opened(id, at, "test/synthetic", "d-$id", "3.5", "1.5", 120, "5")

    private fun decide(now: Long, notified: String? = null) = DualReminderRules.decide(store.read(), now, expiry, notified)

    private fun plan(id: String) = (store.read() as DualPlanRead.Available).state.plans.first { it.opened.eventId == id }

    @Test fun anUnreadableRecordIsUnknownNeverNoPlan() {
        assertEquals(DualReminderDecision.Unknown("dual_plan.read_failed"),
            DualReminderRules.decide(DualPlanRead.Failed("dual_plan.read_failed"), 0, expiry, null))
    }

    @Test fun withoutAPendingPlanTheAlarmAndTheNoticeAreCleared() {
        assertEquals(DualReminderDecision.Clear, decide(0))
        store.append(opened("p1", 1_000))
        // Past the expiry the plan is no longer offered, whether it was reminded or not.
        assertEquals(DualReminderDecision.Clear, decide(1_001 + expiry))
        assertEquals(DualReminderDecision.Clear, decide(1_001 + expiry, notified = "p1"))
    }

    @Test fun aPlanWaitsUntilItsDueInstantAndIsRemindedOnce() {
        store.append(opened("p1", 1_000))
        val due = 1_000 + 120 * minute
        assertEquals(DualReminderDecision.Wait(plan("p1")), decide(due - 1))
        assertEquals(DualReminderDecision.Notify(plan("p1")), decide(due))
        // A late alarm or a reading long after the due instant still reminds it, once.
        assertEquals(DualReminderDecision.Notify(plan("p1")), decide(due + 90 * minute))
        assertEquals(DualReminderDecision.AlreadyNotified(plan("p1")), decide(due, notified = "p1"))
        assertEquals(DualReminderDecision.AlreadyNotified(plan("p1")), decide(due + 5 * minute, notified = "p1"))
    }

    @Test fun aGivenOrCancelledPlanIsNeverReminded() {
        store.append(opened("p1", 1_000))
        store.append(DualPlanEvent.Closed("c1", 2_000, "test/synthetic", "p1", DualPlanOutcome.CANCELLED, null))
        assertEquals(DualReminderDecision.Clear, decide(1_000 + 120 * minute))
    }

    @Test fun aNewerPlanIsRemindedAgainAfterAnOlderOneWas() {
        store.append(opened("p1", 1_000))
        store.append(opened("p2", 1_000 + 130 * minute))
        val due = 1_000 + 250 * minute
        assertEquals(DualReminderDecision.Wait(plan("p2")), decide(due - 1, notified = "p1"))
        assertEquals(DualReminderDecision.Notify(plan("p2")), decide(due, notified = "p1"))
    }
}
