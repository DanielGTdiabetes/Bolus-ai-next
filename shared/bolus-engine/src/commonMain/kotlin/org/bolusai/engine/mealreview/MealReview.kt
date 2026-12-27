package org.bolusai.engine.mealreview

/**
 * What the glucose did after a meal with its bolus (ADR 0128). Descriptive: it names what was seen against limits the
 * owner approved on 2026-12-27 after measuring their own history, and never why. It proposes no dose, ratio or wait,
 * only hints at a dual bolus, and no calculation reads it.
 */
public object MealReviewRules {
    public const val ID: String = "meal-review-v2"
    public const val VALIDATION: String = "pending"

    /** Owner, 2026-12-27: «Apruebo los límites», the values in use until the person writes others in Ajustes. */
    public const val DECISION: String = "owner-2026-12-27"
    public const val LOW_BELOW_MGDL: Int = 70
    public const val END_ABOVE_TARGET_MGDL: Int = 40
    public const val EARLY_RISE_MGDL: Int = 30
    public const val LATE_RISE_MGDL: Int = 30
    /** Owner, 2026-12-27, after the general goal of the ADA for after a meal: «Aviso en las 3 primeras horas, editable». */
    public const val PEAK_ABOVE_MGDL: Int = 180

    /** The windows the limits were measured with; they are part of the approved rule and are not settings. */
    public const val EARLY_UNTIL_MINUTES: Int = 90
    public const val PEAK_UNTIL_MINUTES: Int = 180
    public const val MIDDLE_MINUTES: Int = 120
    public const val LATE_FROM_MINUTES: Int = 180
    public const val END_MINUTES: Int = 240
    /** Owner, 2026-12-27: it closes at four hours, or at the next meal when that comes first. */
    public const val CLOSES_MINUTES: Int = 240

    /** Technical: how far from an instant a reading may be to stand for it; one missed reading of the sensor. */
    public const val NEAR_MS: Long = 7L * 60_000L
    /**
     * Technical, as measured: five-minute slots with a reading that the four hours (of 48) and the last one (of 12) need.
     * A review the next meal cut short needs the same share of its own slots.
     */
    public const val SLOTS_FIRST: Int = 40
    public const val SLOTS_LATE: Int = 10
}

/** The five limits, whole mg/dL. */
public data class MealReviewLimits(
    public val lowBelowMgDl: Int,
    public val endAboveTargetMgDl: Int,
    public val earlyRiseMgDl: Int,
    public val lateRiseMgDl: Int,
    public val peakAboveMgDl: Int,
) {
    init { require(valid(lowBelowMgDl, endAboveTargetMgDl, earlyRiseMgDl, lateRiseMgDl, peakAboveMgDl)) { NOT_POSITIVE } }

    public companion object {
        public const val NOT_POSITIVE: String = "meal_review.limit_not_positive"
        public val APPROVED: MealReviewLimits = MealReviewLimits(MealReviewRules.LOW_BELOW_MGDL,
            MealReviewRules.END_ABOVE_TARGET_MGDL, MealReviewRules.EARLY_RISE_MGDL, MealReviewRules.LATE_RISE_MGDL,
            MealReviewRules.PEAK_ABOVE_MGDL)

        /** Structure only: no "reasonable" range is invented. */
        public fun valid(vararg values: Int): Boolean = values.all { it > 0 }
    }
}

public data class ReviewReading(public val atEpochMs: Long, public val mgDl: Int)

/** Why the bolus of the meal cannot be judged. What was seen is still told. */
public enum class NotJudged(public val code: String) {
    EXERCISE("meal_review.exercise"),
    EXERCISE_UNKNOWN("meal_review.exercise_unknown"),
    TEMPORARY_MODE("meal_review.temporary_mode"),
    READINGS_MISSING("meal_review.readings_missing"),
}

public data class MealReviewRequest(
    public val mealAtEpochMs: Long,
    public val nowEpochMs: Long,
    /** The target the bolus of this meal was calculated with; null when it is not known. Never a default. */
    public val targetMgDl: Double?,
    public val limits: MealReviewLimits,
    public val readings: List<ReviewReading>,
    /** Doses given without a meal after this one, the second part of its own dual bolus left out. */
    public val correctionsAtEpochMs: List<Long> = emptyList(),
    /** Carbohydrates noted as the rescue of a low glucose. */
    public val rescuesAtEpochMs: List<Long> = emptyList(),
    /** Every other meal with carbohydrates. */
    public val otherMealsAtEpochMs: List<Long> = emptyList(),
    /** [NotJudged.EXERCISE], [NotJudged.EXERCISE_UNKNOWN] or [NotJudged.TEMPORARY_MODE], decided by the caller's logs. */
    public val context: Set<NotJudged> = emptySet(),
    /** Whether the bolus of the meal was given at once, without a planned second part. */
    public val simpleBolus: Boolean = false,
)

public sealed interface MealFinding {
    public data class Low(public val reading: ReviewReading, public val afterCorrection: Boolean) : MealFinding
    public data class Corrected(public val atEpochMs: List<Long>) : MealFinding
    public data class Rescued(public val atEpochMs: List<Long>) : MealFinding
    /** The highest reading of the first three hours, above the limit, in a meal that did not start above it. */
    public data class PeakHigh(public val reading: ReviewReading, public val limitMgDl: Int) : MealFinding
    public data class EndHigh(public val reading: ReviewReading, public val aboveTargetMgDl: Int) : MealFinding
    public data class EarlyRise(public val reading: ReviewReading, public val riseMgDl: Int) : MealFinding
    public data class LateRise(public val from: ReviewReading, public val to: ReviewReading, public val riseMgDl: Int) : MealFinding
}

public enum class ReviewCheck(public val code: String) { PEAK("peak"), EARLY("early"), END("end"), LATE("late") }

/** Why one check was not made. */
public enum class UncheckedCause(public val code: String) {
    TARGET_UNKNOWN("meal_review.target_unknown"),
    READINGS_MISSING("meal_review.readings_missing"),
    /** What came after a correction or a rescue is no longer the answer to the bolus of the meal. */
    AFTER_CORRECTION("meal_review.after_correction"),
    /** The next meal came before the check was over. */
    OTHER_MEAL("meal_review.other_meal"),
    STARTED_ABOVE("meal_review.started_above"),
}

public data class MealFacts(
    public val start: ReviewReading?,
    public val peak: ReviewReading,
    public val lowest: ReviewReading,
    public val end: ReviewReading?,
)

public sealed interface MealReviewOutcome {
    /** Neither the four hours are over nor another meal was eaten. */
    public data class Pending(public val untilEpochMs: Long) : MealReviewOutcome

    public data class Reviewed(
        public val notJudged: List<NotJudged>,
        public val findings: List<MealFinding>,
        public val unchecked: Map<ReviewCheck, UncheckedCause>,
        /** Null without a single reading. */
        public val facts: MealFacts?,
        /**
         * Owner, 2026-12-27: a hint that a dual bolus might have suited this meal better: a simple bolus whose glucose
         * climbed late and did not climb early, when less insulin at first would have made it worse. One meal does not
         * prove it (it may have lacked insulin altogether), so it carries no units and changes nothing.
         */
        public val dualHint: Boolean = false,
        /** The meal that closed the review before its four hours; null when none did. */
        public val nextMealAtEpochMs: Long? = null,
    ) : MealReviewOutcome {
        /** Everything was checked and nothing stands out. */
        public val clean: Boolean get() = notJudged.isEmpty() && findings.isEmpty() && unchecked.isEmpty()
    }
}

public object MealReview {
    public const val USABLE_FOR_TREATMENT: Boolean = false
    private const val MINUTE = 60_000L

    public fun review(request: MealReviewRequest): MealReviewOutcome {
        val r = MealReviewRules
        val meal = request.mealAtEpochMs
        fun at(minutes: Int) = meal + minutes * MINUTE
        // What the glucose does after the next meal is no longer about this one.
        val nextMeal = request.otherMealsAtEpochMs.filter { it > meal && it < at(r.CLOSES_MINUTES) }.minOrNull()
        val closes = nextMeal ?: at(r.CLOSES_MINUTES)
        if (request.nowEpochMs < closes) return MealReviewOutcome.Pending(closes)

        val near = request.readings.filter { it.atEpochMs in meal - r.NEAR_MS..closes }.sortedBy { it.atEpochMs }
        val seen = near.filter { it.atEpochMs >= meal }
        fun between(from: Int, to: Int) = seen.filter { it.atEpochMs in at(from)..at(to) }
        fun closest(minutes: Int) = near.minByOrNull { distance(it.atEpochMs, at(minutes)) }
            ?.takeIf { distance(it.atEpochMs, at(minutes)) <= r.NEAR_MS }
        fun slots(from: Int, to: Int) = seen.filter { it.atEpochMs >= at(from) && it.atEpochMs < at(to) }
            .map { (it.atEpochMs - meal) / (5 * MINUTE) }.distinct().size
        fun after(instants: List<Long>) = instants.filter { it > meal && it <= closes }.sorted()

        val corrections = after(request.correctionsAtEpochMs)
        val rescues = after(request.rescuesAtEpochMs)
        val touched = (corrections + rescues).minOrNull()
        val start = closest(0)
        val middle = closest(r.MIDDLE_MINUTES)
        val end = closest(r.END_MINUTES)
        fun cutBefore(minutes: Int) = nextMeal != null && nextMeal < at(minutes)
        val wanted = (closes - meal) / (5 * MINUTE)
        val covered = start != null && (middle != null || cutBefore(r.MIDDLE_MINUTES)) &&
            (end != null || cutBefore(r.END_MINUTES)) &&
            slots(0, r.CLOSES_MINUTES) * (r.CLOSES_MINUTES / 5L) >= wanted * r.SLOTS_FIRST

        val notJudged = buildList {
            NotJudged.entries.filterTo(this) { it in request.context }
            if (!covered) add(NotJudged.READINGS_MISSING)
        }
        val findings = mutableListOf<MealFinding>()
        val unchecked = linkedMapOf<ReviewCheck, UncheckedCause>()

        // What happened is told even when the bolus cannot be judged.
        between(0, r.END_MINUTES).minByOrNull { it.mgDl }?.takeIf { it.mgDl < request.limits.lowBelowMgDl }?.let {
            findings += MealFinding.Low(it, corrections.any { given -> given < it.atEpochMs })
        }
        if (rescues.isNotEmpty()) findings += MealFinding.Rescued(rescues)
        if (corrections.isNotEmpty()) findings += MealFinding.Corrected(corrections)

        if (notJudged.isEmpty() && start != null) {
            val target = request.targetMgDl
            fun touchedBy(minutes: Int) = touched != null && touched <= at(minutes)

            // A meal that starts above the limit did not cross it.
            val highest = between(0, r.PEAK_UNTIL_MINUTES).filter { touched == null || it.atEpochMs <= touched }
                .maxByOrNull { it.mgDl }
            when {
                start.mgDl > request.limits.peakAboveMgDl -> unchecked[ReviewCheck.PEAK] = UncheckedCause.STARTED_ABOVE
                highest != null && highest.mgDl > request.limits.peakAboveMgDl ->
                    findings += MealFinding.PeakHigh(highest, request.limits.peakAboveMgDl)
                touchedBy(r.PEAK_UNTIL_MINUTES) -> unchecked[ReviewCheck.PEAK] = UncheckedCause.AFTER_CORRECTION
                cutBefore(r.PEAK_UNTIL_MINUTES) -> unchecked[ReviewCheck.PEAK] = UncheckedCause.OTHER_MEAL
            }

            // Climbing back to the target from below is not a rise.
            val early = between(0, r.EARLY_UNTIL_MINUTES).filter { touched == null || it.atEpochMs <= touched }
                .maxByOrNull { it.mgDl }
            if (target == null) unchecked[ReviewCheck.EARLY] = UncheckedCause.TARGET_UNKNOWN
            else {
                val rise = early?.let { it.mgDl - maxOf(start.mgDl.toDouble(), target) }
                if (early != null && rise != null && rise >= request.limits.earlyRiseMgDl) {
                    findings += MealFinding.EarlyRise(early, rise.toInt())
                } else if (touchedBy(r.EARLY_UNTIL_MINUTES)) unchecked[ReviewCheck.EARLY] = UncheckedCause.AFTER_CORRECTION
                else if (cutBefore(r.EARLY_UNTIL_MINUTES)) unchecked[ReviewCheck.EARLY] = UncheckedCause.OTHER_MEAL
            }

            when {
                touchedBy(r.END_MINUTES) -> unchecked[ReviewCheck.END] = UncheckedCause.AFTER_CORRECTION
                nextMeal != null -> unchecked[ReviewCheck.END] = UncheckedCause.OTHER_MEAL
                target == null -> unchecked[ReviewCheck.END] = UncheckedCause.TARGET_UNKNOWN
                end != null && end.mgDl > target + request.limits.endAboveTargetMgDl ->
                    findings += MealFinding.EndHigh(end, (end.mgDl - target).toInt())
            }

            when {
                touchedBy(r.CLOSES_MINUTES) -> unchecked[ReviewCheck.LATE] = UncheckedCause.AFTER_CORRECTION
                nextMeal != null -> unchecked[ReviewCheck.LATE] = UncheckedCause.OTHER_MEAL
                target == null -> unchecked[ReviewCheck.LATE] = UncheckedCause.TARGET_UNKNOWN
                middle == null || slots(r.LATE_FROM_MINUTES, r.CLOSES_MINUTES) < r.SLOTS_LATE ->
                    unchecked[ReviewCheck.LATE] = UncheckedCause.READINGS_MISSING
                else -> between(r.LATE_FROM_MINUTES, r.CLOSES_MINUTES).maxByOrNull { it.mgDl }?.let { late ->
                    val rise = late.mgDl - maxOf(middle.mgDl.toDouble(), target)
                    if (rise >= request.limits.lateRiseMgDl) findings += MealFinding.LateRise(middle, late, rise.toInt())
                }
            }
        }
        val facts = seen.maxByOrNull { it.mgDl }?.let { peak ->
            MealFacts(start, peak, seen.minBy { it.mgDl }, end)
        }
        val dualHint = request.simpleBolus && findings.any { it is MealFinding.LateRise } &&
            findings.none { it is MealFinding.EarlyRise }
        return MealReviewOutcome.Reviewed(notJudged, findings, unchecked, facts, dualHint, nextMeal)
    }

    private fun distance(a: Long, b: Long): Long = if (a > b) a - b else b - a
}
