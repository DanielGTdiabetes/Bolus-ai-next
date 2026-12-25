package org.bolusai.missedbolus

import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealEvents
import org.bolusai.meallog.MealLogRead

/**
 * The reminder of a meal noted without a dose (ADR 0086). It decides, from the meal log and the dose ledger as they are
 * stored, which meals deserve a notice, when and which notices already shown still hold. It never computes, proposes
 * or notes a dose: the notice is text that asks to check whether the insulin was already given. It grants no treatment
 * authority and writes nothing.
 *
 * The two figures are the owner's decision of 2026-12-06 («30 min, desde 15 g»); no published guide fixes them and the
 * previous system had no such notice. No other clinical number is used: no window, margin or expiry.
 */
object MissedBolusRules {
    const val ID: String = "missed-bolus-reminder-v1"

    /** Owner, 2026-12-06: «30 min». The notice is due this long after the instant the meal was eaten. */
    const val DELAY_MS: Long = 30L * 60_000L

    /**
     * Owner, 2026-12-06: «desde 15 g». Grams of carbohydrate, inclusive; the same minimum the high-glucose alert after a
     * meal already uses.
     */
    const val MIN_CARBS_GRAMS: Int = 15
}

/** Stable codes of a decision that cannot be made. They never carry values. */
object MissedBolusCodes {
    const val MEAL_LOG_UNREADABLE = "missed_bolus.meal_log_unreadable"
    const val DOSE_LOG_UNREADABLE = "missed_bolus.dose_log_unreadable"
    const val DOSE_LOG_NOT_STARTED = "missed_bolus.dose_log_not_started"
}

/** What the reminder already did for a meal, kept by the meal's stable identity so it never happens twice. */
enum class MissedBolusMark(val code: String) {
    /** The notice was shown (or its showing was attempted): it is never shown again for that meal. */
    NOTIFIED("notified"),

    /** The user swiped the notice away. */
    DISMISSED("dismissed"),
    ;

    companion object {
        fun fromCode(code: String): MissedBolusMark? = entries.firstOrNull { it.code == code }
    }
}

/**
 * A meal that has, or will have, a notice. [mealId] is its stable identity: the event id of the meal as first noted,
 * kept through every correction (ADR 0045). [eventId] is the version in force, whose [takenAtEpochMs] and [carbsText]
 * the notice shows.
 */
data class MissedMeal(
    val mealId: String,
    val eventId: String,
    val takenAtEpochMs: Long,
    val carbsText: String,
    val dueAtEpochMs: Long,
)

sealed interface MissedBolusDecision {
    /**
     * Whether a dose was noted cannot be known (a log that cannot be read or a dose ledger never started): nothing is
     * claimed, no notice is shown and the notices already shown are left as they are.
     */
    data class Unknown(val code: String) : MissedBolusDecision

    /**
     * [notifyNow] are the meals whose notice is due and was never shown, oldest first; [nextAlarmEpochMs] the earliest
     * notice still to come, or null; [stillMissing] the meals whose notice, if it is on screen, still holds. Any other
     * notice of the reminder on screen is withdrawn.
     */
    data class Known(
        val notifyNow: List<MissedMeal>,
        val nextAlarmEpochMs: Long?,
        val stillMissing: Set<String>,
    ) : MissedBolusDecision
}

object MissedBolusReminder {
    private val NO_REMINDER = MissedBolusDecision.Known(emptyList(), null, emptySet())

    /**
     * Whether [carbsText] is at least [MissedBolusRules.MIN_CARBS_GRAMS], read exactly from the canonical decimal text of
     * the log: the integer part decides, as any fraction only adds. Null when the text is not a canonical quantity:
     * unknown, never zero.
     */
    fun reachesMinimum(carbsText: String): Boolean? {
        if (!MealEvents.isQuantity(carbsText)) return null
        val whole = carbsText.substringBefore('.').toIntOrNull() ?: return null
        return whole >= MissedBolusRules.MIN_CARBS_GRAMS
    }

    /**
     * The decision at [nowEpochMs]. [startedAtEpochMs] is the instant the reminder first ran on this phone: meals first
     * noted before it are never reminded, so installing it does not bring back old meals. [marks] are the meals already
     * notified or dismissed, by stable identity.
     *
     * A meal deserves a notice when all of these hold:
     * - it is in force (neither voided nor corrected; a correction takes its place with the same identity);
     * - its carbohydrate is a canonical quantity of at least [MissedBolusRules.MIN_CARBS_GRAMS] g;
     * - it is not linked to a dose of the ledger ([MealEvent.Meal.doseEventId], noted in the same act);
     * - it is not the rescue of a low glucose ([MealEvent.Meal.rescue], ADR 0113), which never waits for a dose;
     * - it was first noted before its notice was due: a meal noted with an hour already past by more than the delay is
     *   not a forgetting in progress;
     * - the dose ledger was started at or before the instant it was eaten, so «no dose» can be said at all;
     * - no dose in force was given at or after the instant it was eaten, and none was first noted at or after the
     *   instant the meal was first noted, whatever hour it declares.
     *
     * Known limit: a dose given before the meal and noted apart before the meal was noted (a pre-bolus) is not tied to
     * it, because no approved window says how long before a meal a dose still covers it. The notice says so.
     */
    fun decide(
        nowEpochMs: Long,
        startedAtEpochMs: Long,
        marks: Map<String, MissedBolusMark>,
        meals: MealLogRead,
        doses: LedgerRead,
    ): MissedBolusDecision {
        val log = when (meals) {
            is MealLogRead.Failed -> return MissedBolusDecision.Unknown(MissedBolusCodes.MEAL_LOG_UNREADABLE)
            is MealLogRead.Available -> meals.state
        }
        val byId = HashMap<String, MealEvent.Meal>()
        (log.meals + log.voided + log.replaced).forEach { byId[it.eventId] = it }
        fun first(meal: MealEvent.Meal): MealEvent.Meal {
            var current = meal
            val seen = HashSet<String>()
            while (seen.add(current.eventId)) current = current.replacesEventId?.let(byId::get) ?: return current
            return current
        }
        val candidates = log.meals.mapNotNull { meal ->
            val origin = first(meal)
            val due = meal.takenAtEpochMs + MissedBolusRules.DELAY_MS
            if (origin.atEpochMs < startedAtEpochMs || meal.rescue || meal.doseEventId != null || reachesMinimum(meal.carbsText) != true ||
                due <= origin.atEpochMs) null
            else Triple(meal, origin, due)
        }
        if (candidates.isEmpty()) return NO_REMINDER
        val ledger = when (doses) {
            is LedgerRead.Failed -> return MissedBolusDecision.Unknown(MissedBolusCodes.DOSE_LOG_UNREADABLE)
            is LedgerRead.Available -> doses.state
        }
        val since = ledger.trackingSinceEpochMs ?: return MissedBolusDecision.Unknown(MissedBolusCodes.DOSE_LOG_NOT_STARTED)
        val doseById = HashMap<String, DoseEvent.Dose>()
        (ledger.doses + ledger.voided + ledger.replaced).forEach { doseById[it.eventId] = it }
        fun firstNoted(dose: DoseEvent.Dose): Long {
            var current = dose
            val seen = HashSet<String>()
            while (seen.add(current.eventId)) current = current.replacesEventId?.let(doseById::get) ?: return current.atEpochMs
            return current.atEpochMs
        }
        val inForce = ledger.doses.map { it.takenAtEpochMs to firstNoted(it) }
        val missing = candidates.filter { (meal, origin, _) ->
            since <= meal.takenAtEpochMs &&
                inForce.none { (given, noted) -> given >= meal.takenAtEpochMs || noted >= origin.atEpochMs }
        }.map { (meal, origin, due) -> MissedMeal(origin.eventId, meal.eventId, meal.takenAtEpochMs, meal.carbsText, due) }
        val open = missing.filter { it.mealId !in marks }
        return MissedBolusDecision.Known(
            notifyNow = open.filter { it.dueAtEpochMs <= nowEpochMs }.sortedBy { it.dueAtEpochMs },
            nextAlarmEpochMs = open.filter { it.dueAtEpochMs > nowEpochMs }.minOfOrNull { it.dueAtEpochMs },
            stillMissing = missing.filter { it.dueAtEpochMs <= nowEpochMs }.map { it.mealId }.toSet(),
        )
    }
}
