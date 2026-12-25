package org.bolusai.basal

/**
 * The suggestion of how much to change the once-daily basal (ADR 0096, part 2). Candidate rule taken from published
 * type 1 guidelines with the figures the owner chose on 2026-12-07; validation pending and never treatment authority.
 * It only says a figure in text: nothing here or in its callers changes, fills in or notes a dose.
 *
 * Sources (ADR 0096 «Fuentes»): Osakidetza / Hospital Galdakao-Usansolo, guide for type 1 diabetes, 2012, ch. 14;
 * DAFNE (Hopkinson et al., Diabetic Medicine 2015); NHS Tayside «Adjusting insulin», 2014; Cambridge University
 * Hospitals «Testing background insulin when on multiple daily injections», 2025; UHB Birmingham PI24/3128, 2024.
 */
object BasalAdjustmentRules {
    const val RULE_ID: String = "guideline-basal-titration-candidate-v1"
    const val STATUS: String = "candidate_rule_not_treatment_authority"

    /** Raise by this (U). Owner «2 U fijas»; Osakidetza +2 U. */
    const val RAISE_U: Double = 2.0

    /** Lower by this (U). Owner «−2 U»; Osakidetza −2 U. */
    const val LOWER_U: Double = 2.0

    /** A waking glucose above this is high (mg/dL). Owner «130 mg/dL»; Osakidetza; the same as «Estado basal». */
    const val WAKE_HIGH_ABOVE_MG_DL: Double = 130.0

    /**
     * A waking glucose below this asks to lower (mg/dL). Osakidetza «por debajo de 70»; the same figure as the night
     * hypo of [BasalChangeRules.NIGHT_HYPO_BELOW_MG_DL].
     */
    const val WAKE_LOW_BELOW_MG_DL: Double = BasalChangeRules.NIGHT_HYPO_BELOW_MG_DL.toDouble()

    /** Days in a row of high waking glucose before raising. DAFNE 2–3, Osakidetza 3, Tayside 3. */
    const val PATTERN_DAYS: Int = 3

    /**
     * Raise only when the glucose rose more than this from 00:00 to 06:00 every one of those nights (mg/dL): the
     * morning is high because of the night, not because the night started high. Owner «Mirar la subida nocturna»;
     * CUH 1,5 mmol/L.
     */
    const val NIGHT_RISE_ABOVE_MG_DL: Double = 27.0

    /**
     * Days the current dose must have been in use before it is raised again, the day of the change included. Owner:
     * Toujeo (glargine U300); UHB Birmingham, 5 days for degludec and glargine U300.
     */
    const val WAIT_DAYS: Int = 5
}

/** The night of [date] from its first reading after 00:00 to its last before 06:00 (mg/dL). */
data class BasalNightRise(val date: String, val fromMgDl: Int, val toMgDl: Int) {
    val riseMgDl: Int get() = toMgDl - fromMgDl
}

object BasalNightRises {
    /**
     * The rise of the night that runs from [fromEpochMs] (00:00) to [toEpochMs] (06:00), from [readings] of epoch ms
     * and mg/dL. Null when the night has no reading within [maxEdgeGapMs] of either end: a night whose start or end is
     * not seen has no known rise. [maxEdgeGapMs] is the technical gap of the presented chart, not a clinical figure.
     */
    fun of(date: String, fromEpochMs: Long, toEpochMs: Long, readings: List<Pair<Long, Int>>, maxEdgeGapMs: Long): BasalNightRise? {
        val inside = readings.filter { it.first in fromEpochMs..toEpochMs && it.second != 0 }.sortedBy { it.first }
        val first = inside.firstOrNull() ?: return null
        val last = inside.last()
        if (first.first - fromEpochMs > maxEdgeGapMs || toEpochMs - last.first > maxEdgeGapMs) return null
        return BasalNightRise(date, first.second, last.second)
    }
}

enum class BasalLowerReason { NIGHT_HYPO, WAKE_LOW }

/** Why no raise is suggested even though nothing asks to lower. */
enum class BasalHoldReason {
    /** Some of the [BasalAdjustmentRules.PATTERN_DAYS] waking values is missing. */
    WAKES_MISSING,

    /** Not every waking value of those days is above [BasalAdjustmentRules.WAKE_HIGH_ABOVE_MG_DL]. */
    WAKES_NOT_ALL_HIGH,

    /** A night of those days had no readings. */
    NIGHT_MISSING,

    /** A night or a waking value of those days was low: the guides never raise after a hypo. */
    RECENT_LOW,

    /** The rise of a night cannot be known (its start or end is not seen). */
    NIGHT_RISE_UNKNOWN,

    /** A night did not rise more than [BasalAdjustmentRules.NIGHT_RISE_ABOVE_MG_DL]: the night started high. */
    NIGHT_DID_NOT_RISE,
}

sealed interface BasalAdjustment {
    /** What the suggestion needs cannot be known; [cause] is a stable code. Nothing is suggested. */
    data class Unknown(val cause: String) : BasalAdjustment

    /** The night of [day] was low or the waking glucose of [day] was low: lower from [fromU] to [toU]. */
    data class Lower(val day: String, val fromU: Double, val toU: Double, val reason: BasalLowerReason,
                     val wakeMgDl: Double?) : BasalAdjustment

    /** [PATTERN_DAYS] high mornings after nights that rose: raise from [fromU] to [toU]. */
    data class Raise(val day: String, val fromU: Double, val toU: Double, val wakesMgDl: List<Double>,
                     val rises: List<BasalNightRise>) : BasalAdjustment

    /** The low of [day] came before the current dose, which started on [changeDay]: it is already changed. */
    data class AlreadyChanged(val day: String, val changeDay: String) : BasalAdjustment

    /** A raise would be due, but the current dose started on [changeDay]; it can be raised from [fromDay]. */
    data class Waiting(val day: String, val changeDay: String, val fromDay: String, val doseU: Double) : BasalAdjustment

    /** No change is suggested, and why not a raise. */
    data class Hold(val day: String, val doseU: Double, val reason: BasalHoldReason) : BasalAdjustment

    val kind: String? get() = when (this) {
        is Lower -> "lower"
        is Raise -> "raise"
        else -> null
    }
}

object SuggestBasalAdjustment {
    const val NO_DOSE = "basal_adjust.no_dose"
    const val LOWER_NOT_POSSIBLE = "basal_adjust.lower_not_possible"
    const val NIGHT_UNKNOWN = "basal_adjust.night_unknown"

    /** A night the suggestion needs was spent in another time zone or touches the change (ADR 0123). */
    const val NIGHT_OTHER_ZONE = "basal_adjust.night_other_zone"

    /**
     * The suggestion for [day], the day of the last ended night. [totals] are the daily totals of the basal log
     * ([EvaluateBasalChange.dailyTotals]), [wakes] the waking glucose by day, [nights] the nights read and [rises] their
     * rises. The caller fails closed when the log or the readings could not be read at all.
     *
     * 1. The current dose is the total of the latest day with doses; without one nothing is suggested.
     * 2. Lower first, without waiting for a pattern: a hypo in the night of [day] or a waking glucose of [day] below
     *    [BasalAdjustmentRules.WAKE_LOW_BELOW_MG_DL]. Unless the current dose started on [day] or later, when the low
     *    came before it.
     * 3. Raise only with [BasalAdjustmentRules.PATTERN_DAYS] high mornings ending on [day], their nights read, none low,
     *    every night rising more than [BasalAdjustmentRules.NIGHT_RISE_ABOVE_MG_DL], and the current dose in use for
     *    [BasalAdjustmentRules.WAIT_DAYS] days.
     *
     * [uncounted] are the dates of [nights] that do not count after a change of time zone (ADR 0123): neither their hypos
     * nor their absence are used, and a suggestion that needs one of them is unknown.
     */
    fun suggest(day: String, totals: Map<String, Double>, wakes: Map<String, Double>, nights: List<BasalNight>,
                rises: List<BasalNightRise>, uncounted: Set<String> = emptySet()): BasalAdjustment {
        val latest = totals.keys.maxOrNull() ?: return BasalAdjustment.Unknown(NO_DOSE)
        val dose = totals.getValue(latest)
        val changeDay = when (val change = EvaluateBasalChange.findChange(totals)) {
            is BasalChangeSearch.Found -> change.change.day
            else -> totals.keys.min()
        }
        val nightByDay = nights.filter { it.date !in uncounted }.associateBy { it.date }
        val riseByDay = rises.associateBy { it.date }

        val lowNight = nightByDay[day]?.hadHypo == true
        val wake = wakes[day]
        val lowWake = wake != null && wake < BasalAdjustmentRules.WAKE_LOW_BELOW_MG_DL
        if (lowNight || lowWake) {
            if (changeDay >= day) return BasalAdjustment.AlreadyChanged(day, changeDay)
            val to = dose - BasalAdjustmentRules.LOWER_U
            if (to <= 0.0) return BasalAdjustment.Unknown(LOWER_NOT_POSSIBLE)
            return BasalAdjustment.Lower(day, dose, to,
                if (lowNight) BasalLowerReason.NIGHT_HYPO else BasalLowerReason.WAKE_LOW, wake)
        }

        if (day in uncounted) return BasalAdjustment.Unknown(NIGHT_OTHER_ZONE)
        val days = (0 until BasalAdjustmentRules.PATTERN_DAYS).map { BasalDays.plus(day, -it) }
        val dayWakes = days.map { wakes[it] }
        fun hold(reason: BasalHoldReason) = BasalAdjustment.Hold(day, dose, reason)
        if (dayWakes.any { it == null }) return hold(BasalHoldReason.WAKES_MISSING)
        val values = dayWakes.map { it!! }
        if (values.any { it < BasalAdjustmentRules.WAKE_LOW_BELOW_MG_DL }) return hold(BasalHoldReason.RECENT_LOW)
        if (days.any { nightByDay[it]?.hadHypo == true }) return hold(BasalHoldReason.RECENT_LOW)
        if (values.any { it <= BasalAdjustmentRules.WAKE_HIGH_ABOVE_MG_DL }) return hold(BasalHoldReason.WAKES_NOT_ALL_HIGH)
        if (days.any { it in uncounted }) return BasalAdjustment.Unknown(NIGHT_OTHER_ZONE)
        if (days.any { nightByDay[it] == null }) return hold(BasalHoldReason.NIGHT_MISSING)
        val dayRises = days.map { riseByDay[it] }
        if (dayRises.any { it == null }) return hold(BasalHoldReason.NIGHT_RISE_UNKNOWN)
        if (dayRises.any { it!!.riseMgDl <= BasalAdjustmentRules.NIGHT_RISE_ABOVE_MG_DL }) {
            return hold(BasalHoldReason.NIGHT_DID_NOT_RISE)
        }
        val fromDay = BasalDays.plus(changeDay, BasalAdjustmentRules.WAIT_DAYS - 1)
        if (day < fromDay) return BasalAdjustment.Waiting(day, changeDay, fromDay, dose)
        return BasalAdjustment.Raise(day, dose, dose + BasalAdjustmentRules.RAISE_U, values, dayRises.map { it!! })
    }
}
