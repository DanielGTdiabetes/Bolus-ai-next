package org.bolusai.insulin

/**
 * What the reminder of the second dose does at one check (ADR 0038, ADR 0091). Pure and shared, so every platform
 * decides the same way; the platform reads the record, keeps which plan was already reminded, sets the alarm and shows
 * the notice. No clinical value lives here: the plan's own instant and minutes say when it is due, and the expiry comes
 * from the caller.
 */
sealed interface DualReminderDecision {
    /** The record cannot be read: nothing is said, nothing is cleared and the alarm stays as it was. */
    data class Unknown(val code: String) : DualReminderDecision

    /** No plan is pending (given, cancelled, replaced or expired): no alarm and no notice. */
    data object Clear : DualReminderDecision

    /** [plan] is pending and not yet due: an alarm at its due instant and no notice yet. */
    data class Wait(val plan: DualPlan) : DualReminderDecision

    /** [plan] fell due and was not reminded yet: record it as reminded, then show the notice. */
    data class Notify(val plan: DualPlan) : DualReminderDecision

    /** [plan] fell due and was already reminded: the notice is left as the user left it, never shown again. */
    data class AlreadyNotified(val plan: DualPlan) : DualReminderDecision
}

object DualReminderRules {
    /**
     * The decision at [nowEpochMs] from the record [read] and the id of the last plan reminded, [notifiedPlanId] (null
     * when none was). A plan is reminded once: the id of a plan is never reused, so a newer plan is reminded again.
     */
    fun decide(read: DualPlanRead, nowEpochMs: Long, expiryMs: Long, notifiedPlanId: String?): DualReminderDecision {
        val state = when (read) {
            is DualPlanRead.Failed -> return DualReminderDecision.Unknown(read.code)
            is DualPlanRead.Available -> read.state
        }
        val plan = state.pending(nowEpochMs, expiryMs) ?: return DualReminderDecision.Clear
        return when {
            nowEpochMs < plan.dueAtEpochMs -> DualReminderDecision.Wait(plan)
            plan.opened.eventId == notifiedPlanId -> DualReminderDecision.AlreadyNotified(plan)
            else -> DualReminderDecision.Notify(plan)
        }
    }
}
