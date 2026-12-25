package org.bolusai.hyporescue

import org.bolusai.engine.safety.BolusSafetyRules
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealLogRead

/**
 * The carbohydrates taken for a low glucose and the one reminder to look again (ADR 0113). It decides, from the meal log
 * as it is stored, which rescues deserve their notice and when. It never computes, proposes or notes a dose, grants no
 * treatment authority and writes nothing.
 *
 * The two figures are the rule of 15 the owner already approved in ADR 0087 (15 g, look again in 15 minutes; ADA
 * Standards of Care 2026, §6; SEEN 2020). No other clinical number is used: no window, margin or expiry.
 */
object HypoRescueRules {
    const val ID: String = "hypo-rescue-v1"

    /** What the form proposes, in grams of carbohydrate; the person changes it freely. */
    const val PROPOSED_CARBS_GRAMS: Int = BolusSafetyRules.HYPO_TREATMENT_CARBS_GRAMS

    /** The notice is due this long after the instant the carbohydrates were taken. */
    const val RECHECK_MINUTES: Int = BolusSafetyRules.HYPO_RECHECK_MINUTES

    /** When to look again after carbohydrates taken at [takenAtEpochMs]. */
    fun recheckAt(takenAtEpochMs: Long): Long = takenAtEpochMs + RECHECK_MINUTES * 60_000L
}

/** Stable codes of a decision that cannot be made. They never carry values. */
object HypoRescueCodes {
    const val MEAL_LOG_UNREADABLE = "hypo_rescue.meal_log_unreadable"
}

/**
 * A rescue that has, or will have, its notice. [rescueId] is its stable identity: the event id as first noted, kept
 * through every correction (ADR 0045). [takenAtEpochMs] and [carbsText] are those of the version in force.
 */
data class RescueRecheck(val rescueId: String, val takenAtEpochMs: Long, val carbsText: String, val dueAtEpochMs: Long)

sealed interface HypoRescueDecision {
    /** The meal log cannot be read: nothing is claimed and the notices already shown are left as they are. */
    data class Unknown(val code: String) : HypoRescueDecision

    /**
     * [notifyNow] are the rescues whose notice is due and was never shown, oldest first; [nextAlarmEpochMs] the earliest
     * one still to come, or null; [inForce] the rescues whose notice, if it is on screen, still holds.
     */
    data class Known(
        val notifyNow: List<RescueRecheck>,
        val nextAlarmEpochMs: Long?,
        val inForce: Set<String>,
    ) : HypoRescueDecision
}

object HypoRescueReminder {
    /**
     * The decision at [nowEpochMs]; [shown] are the rescues whose notice was already shown, by stable identity.
     *
     * A rescue deserves a notice when it is in force (neither voided nor corrected; a correction takes its place with the
     * same identity) and was first noted before its notice was due: one noted afterwards, with an hour already past, has
     * no «in 15 minutes» left to remind of.
     */
    fun decide(nowEpochMs: Long, shown: Set<String>, meals: MealLogRead): HypoRescueDecision {
        val log = when (meals) {
            is MealLogRead.Failed -> return HypoRescueDecision.Unknown(HypoRescueCodes.MEAL_LOG_UNREADABLE)
            is MealLogRead.Available -> meals.state
        }
        val replaced = log.replaced.associateBy { it.eventId }
        fun first(meal: MealEvent.Meal): MealEvent.Meal {
            var current = meal
            val seen = HashSet<String>()
            while (seen.add(current.eventId)) current = current.replacesEventId?.let(replaced::get) ?: return current
            return current
        }
        val rescues = log.meals.filter { it.rescue }.mapNotNull { meal ->
            val origin = first(meal)
            RescueRecheck(origin.eventId, meal.takenAtEpochMs, meal.carbsText, HypoRescueRules.recheckAt(meal.takenAtEpochMs))
                .takeIf { it.dueAtEpochMs > origin.atEpochMs }
        }
        val open = rescues.filter { it.rescueId !in shown }
        return HypoRescueDecision.Known(
            notifyNow = open.filter { it.dueAtEpochMs <= nowEpochMs }.sortedBy { it.dueAtEpochMs },
            nextAlarmEpochMs = open.filter { it.dueAtEpochMs > nowEpochMs }.minOfOrNull { it.dueAtEpochMs },
            inForce = rescues.map { it.rescueId }.toSet(),
        )
    }
}
