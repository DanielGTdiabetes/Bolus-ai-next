package org.bolusai.insulin

/**
 * Local record of dual plans (ADR 0038): a bolus of which one part was noted now and a second dose was left for
 * later. Like the dose ledger it is append-only and holds local notes without treatment authority. The planned second
 * dose is not insulin given: it never enters the IOB until the user notes it as a dose.
 *
 * No clinical value lives here. Units are the canonical decimal text of the dose ledger; the minutes come from the
 * profile through the caller.
 */
object DualPlanCodes {
    const val STATUS = "local_note_not_treatment_authority"
    const val INVALID_EVENT_ID = "dual_plan.invalid_event_id"
    const val UNITS_NOT_CANONICAL = "dual_plan.units_not_canonical"
    const val LATER_NOT_POSITIVE = "dual_plan.later_not_positive"
    const val INVALID_MINUTES = "dual_plan.invalid_minutes"
    const val INVALID_WRITER = "dual_plan.invalid_writer"
    const val UNKNOWN_PLAN = "dual_plan.unknown_plan"
    const val ALREADY_CLOSED = "dual_plan.plan_already_closed"
    const val CLOSE_WITHOUT_DOSE = "dual_plan.given_without_dose"
    const val EVENT_ID_CONFLICT = "dual_plan.event_id_conflict"
    const val WRITE_FAILED = "dual_plan.write_failed"
    const val READ_FAILED = "dual_plan.read_failed"
    const val UNSUPPORTED_SCHEMA = "dual_plan.unsupported_schema"
    const val CORRUPT_ROW = "dual_plan.corrupt_row"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "dual_plan.unavailable_in_instrumentation"
}

/** How a plan ended. A plan that nobody closed is pending, or expired once it is too old (decided by the reader). */
enum class DualPlanOutcome(val code: String) {
    /** The second dose was noted in the dose ledger. */
    GIVEN("given"),
    CANCELLED("cancelled"),
    ;

    companion object {
        fun fromCode(code: String): DualPlanOutcome? = entries.firstOrNull { it.code == code }
    }
}

sealed interface DualPlanEvent {
    val eventId: String
    val atEpochMs: Long
    val writer: String

    /**
     * A plan made at [atEpochMs], when its first dose [firstDoseEventId] was noted in the dose ledger. [eventId] is the
     * plan identity. [laterUnitsText] is the second dose planned [afterMinutes] later; [totalUnitsText] the total of
     * the calculation, which as in Legacy is not always the sum of the parts.
     */
    data class Opened(
        override val eventId: String,
        override val atEpochMs: Long,
        override val writer: String,
        val firstDoseEventId: String,
        val upfrontUnitsText: String,
        val laterUnitsText: String,
        val afterMinutes: Int,
        val totalUnitsText: String,
    ) : DualPlanEvent

    /** Ends the plan [planId]. [secondDoseEventId] is the dose of the ledger, present exactly for [DualPlanOutcome.GIVEN]. */
    data class Closed(
        override val eventId: String,
        override val atEpochMs: Long,
        override val writer: String,
        val planId: String,
        val outcome: DualPlanOutcome,
        val secondDoseEventId: String?,
    ) : DualPlanEvent
}

object DualPlanEvents {
    private val EVENT_ID = Regex("[A-Za-z0-9_-]{1,64}")
    private val UNITS = Regex("^(0|[1-9][0-9]{0,5})(\\.[0-9]{0,2}[1-9])?$")

    /** Technical bound of the stored minutes (one week), not a clinical range. */
    const val MAX_MINUTES = 10_080

    fun defect(event: DualPlanEvent): String? {
        if (!EVENT_ID.matches(event.eventId)) return DualPlanCodes.INVALID_EVENT_ID
        if (event.writer.isEmpty() || event.writer.length > 128 || event.writer.any { it.code !in 0x20..0x7e }) {
            return DualPlanCodes.INVALID_WRITER
        }
        return when (event) {
            is DualPlanEvent.Opened -> when {
                !EVENT_ID.matches(event.firstDoseEventId) -> DualPlanCodes.INVALID_EVENT_ID
                listOf(event.upfrontUnitsText, event.laterUnitsText, event.totalUnitsText).any { !UNITS.matches(it) } ->
                    DualPlanCodes.UNITS_NOT_CANONICAL
                event.laterUnitsText == "0" -> DualPlanCodes.LATER_NOT_POSITIVE
                event.afterMinutes !in 1..MAX_MINUTES -> DualPlanCodes.INVALID_MINUTES
                else -> null
            }
            is DualPlanEvent.Closed -> when {
                !EVENT_ID.matches(event.planId) -> DualPlanCodes.INVALID_EVENT_ID
                event.secondDoseEventId != null && !EVENT_ID.matches(event.secondDoseEventId) -> DualPlanCodes.INVALID_EVENT_ID
                (event.outcome == DualPlanOutcome.GIVEN) != (event.secondDoseEventId != null) -> DualPlanCodes.CLOSE_WITHOUT_DOSE
                else -> null
            }
        }
    }
}

/** One plan with how it ended, if it did. */
data class DualPlan(val opened: DualPlanEvent.Opened, val closed: DualPlanEvent.Closed?) {
    val dueAtEpochMs: Long get() = opened.atEpochMs + opened.afterMinutes * 60_000L
}

/** Every plan in the order it was opened. */
data class DualPlanState(val plans: List<DualPlan>) {
    /**
     * The plan the user still has to act on at [atEpochMs]: the newest one, when it is not closed and is younger than
     * [expiryMs]. As in Legacy there is one plan at a time: a newer plan replaces an older open one, which stays in
     * the record and is never offered again, and so does an expired one.
     */
    fun pending(atEpochMs: Long, expiryMs: Long): DualPlan? = plans.lastOrNull()
        ?.takeIf { it.closed == null && atEpochMs - it.opened.atEpochMs in 0..expiryMs }

    companion object {
        fun fold(events: List<DualPlanEvent>): DualPlanState? {
            val plans = LinkedHashMap<String, DualPlan>()
            val ids = HashSet<String>()
            for (event in events) {
                if (DualPlanEvents.defect(event) != null || !ids.add(event.eventId)) return null
                when (event) {
                    is DualPlanEvent.Opened -> plans[event.eventId] = DualPlan(event, null)
                    is DualPlanEvent.Closed -> {
                        val plan = plans[event.planId] ?: return null
                        if (plan.closed != null) return null
                        plans[event.planId] = plan.copy(closed = event)
                    }
                }
            }
            return DualPlanState(plans.values.toList())
        }
    }
}

sealed interface DualPlanRead {
    data class Available(val state: DualPlanState) : DualPlanRead

    /** The record could not be read. Unknown is never "no plan". */
    data class Failed(val code: String) : DualPlanRead
}

/** Storage port, idempotent on [DualPlanEvent.eventId] like the dose ledger. */
interface DualPlanStore {
    fun read(): DualPlanRead
    fun append(event: DualPlanEvent): AppendOutcome
}

object DualPlanRules {
    fun sameIntent(stored: DualPlanEvent, event: DualPlanEvent): Boolean = when (stored) {
        is DualPlanEvent.Opened -> stored.copy(atEpochMs = event.atEpochMs) == event
        is DualPlanEvent.Closed -> stored.copy(atEpochMs = event.atEpochMs) == event
    }

    fun check(state: DualPlanState, stored: DualPlanEvent?, event: DualPlanEvent): AppendOutcome {
        DualPlanEvents.defect(event)?.let { return AppendOutcome.Rejected(it) }
        if (stored != null) {
            return if (sameIntent(stored, event)) AppendOutcome.Replayed else AppendOutcome.Rejected(DualPlanCodes.EVENT_ID_CONFLICT)
        }
        return when (event) {
            is DualPlanEvent.Opened -> AppendOutcome.Appended
            is DualPlanEvent.Closed -> {
                val plan = state.plans.firstOrNull { it.opened.eventId == event.planId }
                when {
                    plan == null -> AppendOutcome.Rejected(DualPlanCodes.UNKNOWN_PLAN)
                    plan.closed != null -> AppendOutcome.Rejected(DualPlanCodes.ALREADY_CLOSED)
                    else -> AppendOutcome.Appended
                }
            }
        }
    }
}

/** In-memory record for tests and previews. Not durable. */
class InMemoryDualPlanStore : DualPlanStore {
    private val events = mutableListOf<DualPlanEvent>()

    override fun read(): DualPlanRead =
        DualPlanState.fold(events)?.let { DualPlanRead.Available(it) } ?: DualPlanRead.Failed(DualPlanCodes.CORRUPT_ROW)

    override fun append(event: DualPlanEvent): AppendOutcome {
        val state = DualPlanState.fold(events) ?: return AppendOutcome.Rejected(DualPlanCodes.CORRUPT_ROW)
        val outcome = DualPlanRules.check(state, events.firstOrNull { it.eventId == event.eventId }, event)
        if (outcome == AppendOutcome.Appended) events += event
        return outcome
    }
}
