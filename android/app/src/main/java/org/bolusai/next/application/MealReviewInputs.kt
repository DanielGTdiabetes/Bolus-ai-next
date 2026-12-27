package org.bolusai.next.application

import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.engine.mealreview.MealReview
import org.bolusai.engine.mealreview.MealReviewOutcome
import org.bolusai.engine.mealreview.MealReviewRequest
import org.bolusai.engine.mealreview.MealReviewRules
import org.bolusai.engine.mealreview.NotJudged
import org.bolusai.engine.mealreview.ReviewReading
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DualPlanRead
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.LedgerState
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealLogRead
import org.bolusai.next.mealreview.ReviewLimitsRead

/**
 * ADR 0128: what the local logs say about one meal, handed to the rule of the shared module. Read-only: nothing is
 * stored, sent or used by a calculation.
 */
internal object MealReviewInputs {
    const val DUAL_UNREADABLE = "meal_review.dual_plans_unreadable"

    sealed interface Run {
        /** Something needed cannot be read; its stable code. */
        data class Unavailable(val code: String) : Run

        /** [corrections] and [rescues] are the notes the findings name by their instant. */
        data class Done(val outcome: MealReviewOutcome, val corrections: List<DoseEvent.Dose>, val rescues: List<MealEvent.Meal>) : Run
    }

    /** Four hours after [meal], or the next meal with carbohydrates when it comes first; a rescue is not a meal. */
    fun closesAt(meal: MealEvent.Meal, meals: MealLogRead?): Long {
        val limit = meal.takenAtEpochMs + MealReviewRules.CLOSES_MINUTES * 60_000L
        return (meals as? MealLogRead.Available)?.state?.meals.orEmpty()
            .filter { it.eventId != meal.eventId && !it.rescue && hasCarbs(it) && it.takenAtEpochMs > meal.takenAtEpochMs }
            .minOfOrNull { it.takenAtEpochMs }?.coerceAtMost(limit) ?: limit
    }

    /** The readings to ask for, ending at [endEpochMs]: from a little before the meal, and at least an hour to draw. */
    fun windowMs(meal: MealEvent.Meal, endEpochMs: Long): Long =
        maxOf(endEpochMs - meal.takenAtEpochMs + MealReviewRules.NEAR_MS, 3_600_000L)

    /** The dose in force noted with [meal], also after correcting it; null when there is no bolus to look at. */
    fun bolus(meal: MealEvent.Meal, doses: LedgerRead?): DoseEvent.Dose? {
        val ledger = (doses as? LedgerRead.Available)?.state ?: return null
        val id = meal.doseEventId ?: return null
        if (meal.rescue || !hasCarbs(meal)) return null
        // Only a correction has earlier identifiers, so the rest of a long log is not walked.
        return ledger.doses.firstOrNull { it.eventId == id }
            ?: ledger.doses.firstOrNull { it.replacesEventId != null && id in lineage(it, ledger) }
    }

    /**
     * [request] reads the text of the calculation of a dose (ADR 0131), null when it cannot be read: its target is then
     * unknown. [exercise] is the answer of the exercise log about this meal, null when none touches it; the log stays outside.
     */
    fun run(meal: MealEvent.Meal, nowEpochMs: Long, doses: LedgerRead?, meals: MealLogRead?, exercise: NotJudged?,
            dualPlans: DualPlanRead?, limits: ReviewLimitsRead, chart: GlucoseChartPresentation, request: (String) -> String?): Run {
        val closes = closesAt(meal, meals)
        if (nowEpochMs < closes) return Run.Done(MealReviewOutcome.Pending(closes), emptyList(), emptyList())
        val used = when (limits) {
            is ReviewLimitsRead.Unreadable -> return Run.Unavailable(limits.code)
            is ReviewLimitsRead.Read -> limits.limits
        }
        val ledger = when (doses) {
            null -> return Run.Unavailable("dose_ledger.read_pending")
            is LedgerRead.Failed -> return Run.Unavailable(doses.code)
            is LedgerRead.Available -> doses.state
        }
        val log = when (meals) {
            null -> return Run.Unavailable("meal_log.read_pending")
            is MealLogRead.Failed -> return Run.Unavailable(meals.code)
            is MealLogRead.Available -> meals.state
        }
        // Without the plans the second part of a dual bolus would pass for a correction.
        val plans = (dualPlans as? DualPlanRead.Available)?.state?.plans ?: return Run.Unavailable(DUAL_UNREADABLE)
        val readings = when (chart) {
            is GlucoseChartPresentation.Unavailable -> return Run.Unavailable(chart.cause.code)
            is GlucoseChartPresentation.Series -> chart.points.map { ReviewReading(it.measuredAtEpochMs, it.valueMgDl) }
        }
        val start = meal.takenAtEpochMs
        val own = bolus(meal, doses)
        val others = log.meals.filter { it.eventId != meal.eventId && hasCarbs(it) }
        val ofOtherMeals = others.mapNotNull { it.doseEventId }.toSet()
        // The second part of a dual belongs to the meal of its first part, whichever meal that is.
        val secondParts = plans.mapNotNull { it.closed?.secondDoseEventId }.toSet()
        fun after(epochMs: Long) = epochMs > start && epochMs <= closes
        val corrections = ledger.doses.filter { dose ->
            after(dose.takenAtEpochMs) && dose.eventId != own?.eventId &&
                lineage(dose, ledger).none { it in ofOtherMeals || it in secondParts }
        }
        val rescues = others.filter { it.rescue && after(it.takenAtEpochMs) }
        val context = buildSet {
            exercise?.let(::add)
            if (meal.modes.isNotEmpty() || own?.modes?.isNotEmpty() == true) add(NotJudged.TEMPORARY_MODE)
        }
        val outcome = MealReview.review(MealReviewRequest(start, nowEpochMs, own?.takeIf { it.calculation != null }?.let { request(it.eventId) }?.let(::target),
            used, readings, corrections.map { it.takenAtEpochMs }, rescues.map { it.takenAtEpochMs },
            others.filter { !it.rescue }.map { it.takenAtEpochMs }, context,
            simpleBolus = own != null && lineage(own, ledger).let { ids -> plans.none { it.opened.firstDoseEventId in ids } }))
        return Run.Done(outcome, corrections, rescues)
    }

    private fun hasCarbs(meal: MealEvent.Meal) = meal.carbsText != "0"

    /** The identifiers a dose has had: its own and the ones it corrected. */
    private fun lineage(dose: DoseEvent.Dose, ledger: LedgerState): Set<String> {
        val replaced = ledger.replaced.associateBy { it.eventId }
        val ids = linkedSetOf(dose.eventId)
        var earlier = dose.replacesEventId
        while (earlier != null && ids.add(earlier)) earlier = replaced[earlier]?.replacesEventId
        return ids
    }

    private val SEGMENT = Regex("profile\\.target\\.([0-9]{1,4})-([0-9]{1,4})")
    private val NUMBER = Regex("[0-9]{1,4}(\\.[0-9]{1,6})?")

    /**
     * The target in mg/dL of the calculation a dose came from, read back from the canonical request stored with it: the
     * only place that still has it once Ajustes changed. Strict: another unit, a repeated or missing line or an instant
     * outside every segment is null, which the rule treats as unknown. It is read to show, never to calculate a dose.
     */
    fun target(requestText: String): Double? {
        val lines = requestText.lines().filter { '=' in it }.map { it.substringBefore('=') to it.substringAfter('=') }
        fun one(key: String) = lines.filter { it.first == key }.singleOrNull()?.second
        if (one("codec")?.startsWith("bolus-ai-next/candidate-request/") != true) return null
        if (one("profile.glucose_unit") != "mg/dL") return null
        val minute = one("local_minute")?.toIntOrNull() ?: return null
        return lines.mapNotNull { (key, value) -> SEGMENT.matchEntire(key)?.let { it to value } }
            .filter { (match, _) -> minute >= match.groupValues[1].toInt() && minute < match.groupValues[2].toInt() }
            .singleOrNull()?.second?.takeIf(NUMBER::matches)?.toDouble()?.takeIf { it > 0 }
    }
}
