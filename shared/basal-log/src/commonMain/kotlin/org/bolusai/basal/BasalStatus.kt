package org.bolusai.basal

/**
 * The rest of bolus_ai's «Asistente basal» (ADR 0054): the 14-day history with waking glucose and night, «Estado
 * basal», the «BG matinal elevada» notice of the check-in and the late-dose calculation of the bot. Candidate rules
 * observed in Legacy at [LEGACY_SHA] (`basal_engine.py::get_timeline_service`, `::get_advice_service`,
 * `::calculate_late_basal` and `api/basal.py::create_checkin`), with their literals as they are there. None is
 * treatment authority: they are local reading aids, nothing derived from them reaches IOB, the forecast or the
 * bolus, and nothing is synchronised.
 *
 * Four deliberate differences, decided by the owner on 2026-12-04:
 * 1. without any waking glucose or night in the days read, the status is [BasalStatus.NoData], not Legacy's
 *    «Basal OK»;
 * 2. the counters of days with data count the same days as the rows, not one day more nor future days;
 * 3. the notice needs the waking glucose of today and of the two days before, not Legacy's three latest records
 *    whatever their dates;
 * 4. only nights that have ended are read (the caller passes them, as in ADR 0049).
 */
object BasalStatusRules {
    const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    const val RULE_VERSION: String = "basal_status.legacy_e48c4ab8.no_data_same_days_consecutive_wakes.v1"
    const val STATUS: String = "candidate_rule_not_treatment_authority"

    /** Days of the history, Legacy `getBasalTimeline(14)`. */
    const val TIMELINE_DAYS: Int = 14

    /** Days «Estado basal» reads, Legacy `getBasalAdvice(3)`. */
    const val STATUS_DAYS: Int = 3

    /** Legacy `n_checks >= 3 and n_nights >= 2` is high confidence. */
    const val HIGH_CONFIDENCE_CHECK_INS: Int = 3
    const val HIGH_CONFIDENCE_NIGHTS: Int = 2

    /** Legacy `n_checks >= 1 and n_nights >= 1` is medium confidence. */
    const val MEDIUM_CONFIDENCE_CHECK_INS: Int = 1
    const val MEDIUM_CONFIDENCE_NIGHTS: Int = 1

    /** Nights with a hypo from which Legacy says «en N noches», `night_hypos >= 2`. */
    const val SEVERAL_HYPO_NIGHTS: Int = 2

    /** Fewest waking values for their mean to be judged, Legacy `n_checks >= 2`. */
    const val MIN_CHECK_INS_FOR_MEAN: Int = 2

    /** A mean on waking above this is high (mg/dL), Legacy `avg_wake > 130`. */
    const val WAKE_MEAN_HIGH_ABOVE_MG_DL: Double = 130.0

    /** A mean on waking below this is low (mg/dL), Legacy `avg_wake < 80`. */
    const val WAKE_MEAN_LOW_BELOW_MG_DL: Double = 80.0

    /** The notice of the check-in: Legacy `TARGET = 110`, `THRESHOLD = 20`, three records above their sum. */
    const val SIGNAL_TARGET_MG_DL: Double = 110.0
    const val SIGNAL_THRESHOLD_MG_DL: Double = 20.0
    const val SIGNAL_CHECK_INS: Int = 3

    /** Late dose: Legacy `hours_late <= 2.0` keeps the dose. */
    const val LATE_NO_CHANGE_UNTIL_HOURS: Double = 2.0

    /** Late dose: Legacy `0.05 * (hours_late - 2.0)`. */
    const val LATE_REDUCTION_PER_HOUR: Double = 0.05

    /** Late dose: Legacy `min(reduction_factor, 0.5)`. */
    const val LATE_MAX_REDUCTION: Double = 0.5
}

/** One day of the history: what is known of it. A null is «no data», never zero and never «no hypo». */
data class BasalTimelineDay(
    val date: String,
    /** Sum of the doses in force of the day, or null without one. */
    val doseTotalU: Double?,
    /** The waking glucose that counts for the day (mg/dL), or null. */
    val wakeMgDl: Double?,
    /** The night of the day when it was read and had readings, or null. */
    val night: BasalNight?,
)

/** The history, newest day first, and how many of its days have each datum. */
data class BasalTimeline(val days: List<BasalTimelineDay>, val wakeDays: Int, val nightDays: Int, val doseDays: Int)

object BasalTimelines {
    /**
     * The [days] days that end at [today], newest first, as Legacy's `get_timeline_service`. [totals] are the daily
     * totals of [EvaluateBasalChange.dailyTotals]; [nights] the nights that were read: a night that is not there
     * shows as not read. The counters count the rows, unlike Legacy's, which read one day more and future days.
     */
    fun build(today: String, days: Int, totals: Map<String, Double>, wakeByDate: Map<String, Double>,
              nights: List<BasalNight>): BasalTimeline {
        require(days > 0)
        val nightByDate = nights.associateBy { it.date }
        val items = (0 until days).map { back ->
            val date = BasalDays.plus(today, -back)
            BasalTimelineDay(date, totals[date], wakeByDate[date], nightByDate[date])
        }
        return BasalTimeline(items, items.count { it.wakeMgDl != null }, items.count { it.night != null },
            items.count { it.doseTotalU != null })
    }

    /** The history from the log. */
    fun build(today: String, days: Int, state: BasalLogState, nights: List<BasalNight>): BasalTimeline = build(today, days,
        EvaluateBasalChange.dailyTotals(state.doses), state.wakeByDate.mapValues { it.value.mgDlText.toDouble() }, nights)
}

enum class BasalStatusConfidence { LOW, MEDIUM, HIGH }

/** What «Estado basal» finds, one per message of Legacy. */
enum class BasalStatusFinding { OK, SEVERAL_NIGHT_HYPOS, ONE_NIGHT_HYPO, WAKE_MEAN_HIGH, WAKE_MEAN_LOW }

sealed interface BasalStatus {
    /** No waking glucose and no night in the days read: nothing is said about the basal. */
    data object NoData : BasalStatus

    /** There are nights, but all of them were spent in another time zone or touch the change (ADR 0123). */
    data object ZoneChanged : BasalStatus

    data class Assessed(
        val finding: BasalStatusFinding,
        val confidence: BasalStatusConfidence,
        val checkIns: Int,
        val nights: Int,
        val nightHypos: Int,
        /** Mean of the waking values (mg/dL), null without one. Legacy returns it rounded half to even. */
        val meanWakeMgDl: Double?,
    ) : BasalStatus
}

object AssessBasalStatus {
    /**
     * «Estado basal» from a history of [BasalStatusRules.STATUS_DAYS] days. Night hypos come first, then the mean on
     * waking, as Legacy. The caller fails closed when the nights could not be read at all.
     *
     * [uncounted] are the dates of the nights read that do not count after a change of time zone (ADR 0123). With none
     * left the status is not known, even with waking values: a hypo of those nights would go unsaid as «Basal OK».
     */
    fun assess(timeline: BasalTimeline, uncounted: Set<String> = emptySet()): BasalStatus {
        val wakes = timeline.days.mapNotNull { it.wakeMgDl }
        val read = timeline.days.mapNotNull { it.night }
        val nights = read.filter { it.date !in uncounted }
        if (nights.isEmpty() && read.isNotEmpty()) return BasalStatus.ZoneChanged
        if (wakes.isEmpty() && nights.isEmpty()) return BasalStatus.NoData
        return judge(wakes, nights)
    }

    /** Legacy's rule as it is, also without data («Basal OK», low confidence). [wakes] newest first. */
    internal fun judge(wakes: List<Double>, nights: List<BasalNight>): BasalStatus.Assessed {
        val checks = wakes.size
        val confidence = when {
            checks >= BasalStatusRules.HIGH_CONFIDENCE_CHECK_INS && nights.size >= BasalStatusRules.HIGH_CONFIDENCE_NIGHTS ->
                BasalStatusConfidence.HIGH
            checks >= BasalStatusRules.MEDIUM_CONFIDENCE_CHECK_INS && nights.size >= BasalStatusRules.MEDIUM_CONFIDENCE_NIGHTS ->
                BasalStatusConfidence.MEDIUM
            else -> BasalStatusConfidence.LOW
        }
        var sum = 0.0
        for (value in wakes) sum += value
        val mean = if (checks > 0) sum / checks else null
        val hypos = nights.count { it.hadHypo }
        val finding = when {
            hypos >= BasalStatusRules.SEVERAL_HYPO_NIGHTS -> BasalStatusFinding.SEVERAL_NIGHT_HYPOS
            hypos == 1 -> BasalStatusFinding.ONE_NIGHT_HYPO
            mean != null && checks >= BasalStatusRules.MIN_CHECK_INS_FOR_MEAN ->
                if (mean > BasalStatusRules.WAKE_MEAN_HIGH_ABOVE_MG_DL) BasalStatusFinding.WAKE_MEAN_HIGH
                else if (mean < BasalStatusRules.WAKE_MEAN_LOW_BELOW_MG_DL) BasalStatusFinding.WAKE_MEAN_LOW
                else BasalStatusFinding.OK
            else -> BasalStatusFinding.OK
        }
        return BasalStatus.Assessed(finding, confidence, checks, nights.size, hypos, mean)
    }
}

object BasalWakeSignal {
    /** Legacy's count: every one of [BasalStatusRules.SIGNAL_CHECK_INS] values is above target plus threshold. */
    fun allHigh(valuesMgDl: List<Double>): Boolean = valuesMgDl.size >= BasalStatusRules.SIGNAL_CHECK_INS &&
        valuesMgDl.take(BasalStatusRules.SIGNAL_CHECK_INS).all {
            it > BasalStatusRules.SIGNAL_TARGET_MG_DL + BasalStatusRules.SIGNAL_THRESHOLD_MG_DL
        }

    /**
     * True when the waking glucose of [today] and of the two days before are all noted and all high. Legacy takes its
     * three latest records whatever their dates; here a missing day means no notice.
     */
    fun raised(wakeByDate: Map<String, Double>, today: String): Boolean {
        val values = (0 until BasalStatusRules.SIGNAL_CHECK_INS).map { wakeByDate[BasalDays.plus(today, -it)] ?: return false }
        return allHigh(values)
    }
}

sealed interface BasalLateDose {
    /** [now] is earlier than the usual time of the same day: the delay is not known, nothing is calculated. */
    data object BeforeUsualTime : BasalLateDose

    /** [adjustedU] is Legacy's result for [hoursLate]; it equals [scheduledU] up to two hours late. */
    data class Calculated(val hoursLate: Double, val scheduledU: Double, val adjustedU: Double) : BasalLateDose {
        val unchanged: Boolean get() = adjustedU == scheduledU
    }
}

object BasalLateDoses {
    /**
     * Legacy `calculate_late_basal`: the dose as it is up to two hours late, then 5 % less per hour over those two,
     * at most 50 % less, rounded to whole units with ties to even (Python's `round`).
     */
    fun adjusted(hoursLate: Double, scheduledU: Double): Double {
        require(hoursLate.isFinite() && scheduledU.isFinite())
        if (hoursLate <= BasalStatusRules.LATE_NO_CHANGE_UNTIL_HOURS) return scheduledU
        var reduction = BasalStatusRules.LATE_REDUCTION_PER_HOUR * (hoursLate - BasalStatusRules.LATE_NO_CHANGE_UNTIL_HOURS)
        reduction = minOf(reduction, BasalStatusRules.LATE_MAX_REDUCTION)
        return kotlin.math.round(scheduledU * (1.0 - reduction))
    }

    /**
     * The delay is counted from the usual time of the same day, as the bot of Legacy does. Before that time Legacy
     * takes the delay as zero, also past midnight; here nothing is calculated, because the delay is not known.
     */
    fun calculate(nowEpochMs: Long, usualTodayEpochMs: Long, scheduledU: Double): BasalLateDose {
        require(scheduledU.isFinite() && scheduledU > 0.0)
        if (nowEpochMs < usualTodayEpochMs) return BasalLateDose.BeforeUsualTime
        val hours = (nowEpochMs - usualTodayEpochMs) / 3_600_000.0
        return BasalLateDose.Calculated(hours, scheduledU, adjusted(hours, scheduledU))
    }
}
