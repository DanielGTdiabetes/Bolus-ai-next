package org.bolusai.basal

/**
 * «Resumen matutino de la noche» (ADR 0061), the counterpart of bolus_ai's `/morning`
 * (`backend/app/bot/proactive.py::morning_summary` and `bot/llm/router.py::handle_event`) at [LEGACY_SHA], as a local
 * notice of the phone instead of a Telegram message. It only reads: it never proposes a dose, never changes a setting
 * and nothing derived from it reaches IOB, the forecast or the bolus.
 *
 * In Legacy the function is broken: it stops after the minimum, maximum and last value, and the counting of events and
 * the sending ended up after the last statement of `post_meal_feedback`, where they are never reached usefully. The
 * job `_run_morning` is defined but never scheduled. So no output of Legacy exists to compare with; the counting is
 * reimplemented from the source text, with its literals, as a candidate rule without treatment authority.
 *
 * Deliberate differences, documented in ADR 0061:
 * 1. the night is the one of ADR 0049 and ADR 0054 (00:00 to 06:00 of the zone of the phone, both ends included) and
 *    is summarised only once it has ended, not Legacy's last 8 hours before the command;
 * 2. a stretch without readings longer than the caller's gap threshold is reported, and ends a run of consecutive
 *    readings: readings on both sides of it are not consecutive;
 * 3. a night without readings, or whose readings cannot be read, says so; nothing is counted as if it were complete.
 */
object MorningSummaryRules {
    const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    const val RULE_VERSION: String = "morning_summary.legacy_e48c4ab8.night_00_06_gaps_end_runs.v1"
    const val STATUS: String = "candidate_rule_not_treatment_authority"

    /** A reading below this is low (mg/dL), Legacy `conf_hypo_mgdl = 70` and `v < conf_hypo_mgdl`. */
    const val HYPO_BELOW_MG_DL: Int = 70

    /** Consecutive low readings that make one hypo event, Legacy `min_readings_low = 2`. */
    const val HYPO_READINGS: Int = 2

    /** A reading above this is high (mg/dL), Legacy `conf_hyper_mgdl = 250` and `v > conf_hyper_mgdl`. */
    const val HYPER_ABOVE_MG_DL: Int = 250

    /**
     * Consecutive high readings that make one persistent hyper event: Legacy `max(1, int(conf_hyper_min / 5))` with
     * `conf_hyper_min = 20`, that is 4.
     */
    const val HYPER_READINGS: Int = 4

    /** Events listed in the short text, Legacy router `highlights[:3]` and «... y N más.». */
    const val EVENTS_SHOWN: Int = 3
}

/** One reading of the local Dexcom log as presented: measurement instant and the producer value in mg/dL. */
data class MorningReading(val measuredAtEpochMs: Long, val valueMgDl: Int)

/** A stretch of the night without readings, from the previous edge to the next one. */
data class MorningGap(val fromEpochMs: Long, val toEpochMs: Long) {
    val durationMs: Long get() = toEpochMs - fromEpochMs
}

enum class MorningEventKind { HYPO, HYPER }

/** An event as Legacy's highlights: the reading that completes the run, its instant and its value. */
data class MorningEvent(val kind: MorningEventKind, val atEpochMs: Long, val valueMgDl: Int)

/** The night of [date] (`YYYY-MM-DD`): what can be said of it. */
sealed interface MorningNight {
    val date: String
    val fromEpochMs: Long
    val toEpochMs: Long

    /** The night has not ended at the instant of the summary: nothing is said of it yet. */
    data class NotEnded(override val date: String, override val fromEpochMs: Long, override val toEpochMs: Long) :
        MorningNight

    /** The readings could not be read ([cause] is the real one): an unread night is never a quiet night. */
    data class Unread(override val date: String, override val fromEpochMs: Long, override val toEpochMs: Long,
                      val cause: String) : MorningNight

    /** The log was read and holds no reading in the night. */
    data class NoReadings(override val date: String, override val fromEpochMs: Long, override val toEpochMs: Long) :
        MorningNight

    /**
     * The night with [readings] readings. [gaps] are the stretches without readings; with any, the night is
     * incomplete and every figure is of the readings there are only. [night] carries the minimum and the readings
     * below 70 with the rule of ADR 0049.
     */
    data class Summarized(
        override val date: String,
        override val fromEpochMs: Long,
        override val toEpochMs: Long,
        val readings: Int,
        val gaps: List<MorningGap>,
        val night: BasalNight,
        val maxMgDl: Int,
        val events: List<MorningEvent>,
    ) : MorningNight {
        val complete: Boolean get() = gaps.isEmpty()
        val minMgDl: Int get() = night.minMgDl
        val hypoEvents: Int get() = events.count { it.kind == MorningEventKind.HYPO }
        val hyperEvents: Int get() = events.count { it.kind == MorningEventKind.HYPER }
        val missingMs: Long get() = gaps.sumOf { it.durationMs }
    }
}

object MorningSummaries {
    /**
     * Summarises the night of [date] between [fromEpochMs] and [toEpochMs] (both included), computed by the caller in
     * the zone of the phone. [readings] are the stored readings around it, or null when they could not be read, with
     * [unreadCause]. [gapThresholdMs] is the technical threshold of the chart for a stretch without readings.
     */
    fun summarize(date: String, fromEpochMs: Long, toEpochMs: Long, nowEpochMs: Long, readings: List<MorningReading>?,
                  unreadCause: String?, gapThresholdMs: Long): MorningNight {
        require(fromEpochMs < toEpochMs) { "morning_summary.window_reversed" }
        require(gapThresholdMs > 0) { "morning_summary.gap_threshold_not_positive" }
        if (toEpochMs > nowEpochMs) return MorningNight.NotEnded(date, fromEpochMs, toEpochMs)
        if (readings == null) {
            return MorningNight.Unread(date, fromEpochMs, toEpochMs, requireNotNull(unreadCause) { "morning_summary.cause_missing" })
        }
        // Legacy keeps only truthy values; the chart already leaves out what the producer interval does not hold.
        val inNight = readings.filter { it.measuredAtEpochMs in fromEpochMs..toEpochMs && it.valueMgDl != 0 }
            .sortedBy { it.measuredAtEpochMs }
        val night = EvaluateBasalChange.night(date, inNight.map { it.valueMgDl })
            ?: return MorningNight.NoReadings(date, fromEpochMs, toEpochMs)
        val edges = listOf(fromEpochMs) + inNight.map { it.measuredAtEpochMs } + toEpochMs
        val gaps = edges.zipWithNext().filter { (a, b) -> b - a > gapThresholdMs }.map { (a, b) -> MorningGap(a, b) }
        return MorningNight.Summarized(date, fromEpochMs, toEpochMs, inNight.size, gaps, night,
            inNight.maxOf { it.valueMgDl }, events(inNight, gapThresholdMs))
    }

    /**
     * Legacy's counting, reading by reading in time order: a run of [MorningSummaryRules.HYPO_READINGS] readings below
     * 70 is one hypo, a run of [MorningSummaryRules.HYPER_READINGS] above 250 one persistent hyper, and a reading out
     * of the run ends it. A stretch without readings longer than [gapThresholdMs] ends it too (difference 2).
     */
    internal fun events(readings: List<MorningReading>, gapThresholdMs: Long): List<MorningEvent> {
        val events = mutableListOf<MorningEvent>()
        var low = 0
        var high = 0
        var inHypo = false
        var inHyper = false
        var previous: Long? = null
        for (reading in readings) {
            if (previous != null && reading.measuredAtEpochMs - previous > gapThresholdMs) {
                low = 0; high = 0; inHypo = false; inHyper = false
            }
            previous = reading.measuredAtEpochMs
            val v = reading.valueMgDl
            if (v < MorningSummaryRules.HYPO_BELOW_MG_DL) {
                low += 1
                if (low == MorningSummaryRules.HYPO_READINGS && !inHypo) {
                    inHypo = true
                    events += MorningEvent(MorningEventKind.HYPO, reading.measuredAtEpochMs, v)
                }
            } else {
                low = 0
                inHypo = false
            }
            if (v > MorningSummaryRules.HYPER_ABOVE_MG_DL) {
                high += 1
                if (high == MorningSummaryRules.HYPER_READINGS && !inHyper) {
                    inHyper = true
                    events += MorningEvent(MorningEventKind.HYPER, reading.measuredAtEpochMs, v)
                }
            } else {
                high = 0
                inHyper = false
            }
        }
        return events
    }
}

/** Whether to show the summary now, and the instant of the next alarm. */
data class MorningSummaryStep(val notifyNow: Boolean, val nextAlarmMs: Long)

/**
 * When the daily notice is due (ADR 0061). There is no default time: without the time the user declared, nothing is
 * scheduled. Legacy never scheduled its job, so there is nothing to copy; the notice is shown once a day, at the
 * declared time or, when the phone could not show it then, at the first chance later that day.
 */
object MorningSummarySchedule {
    /** The night ends at 06:00 (ADR 0049); a notice before that would describe an unfinished night. */
    const val EARLIEST_MINUTE_OF_DAY: Int = BasalChangeRules.NIGHT_TO_HOUR * 60

    /** True for a declared time at or after the end of the night. */
    fun accepts(time: BasalReminderTime): Boolean = time.minuteOfDay >= EARLIEST_MINUTE_OF_DAY

    /**
     * What to do at [now]. [dueMs] is the declared time of the local day of [now], [dueTomorrowMs] that of the next
     * day, both computed by the caller in the zone of the phone. [shownToday] is null when it cannot be read: then no
     * notice is shown (it might be a repeat), and the next try is tomorrow.
     */
    fun step(now: Long, dueMs: Long, dueTomorrowMs: Long, shownToday: Boolean?): MorningSummaryStep = when {
        shownToday != false -> MorningSummaryStep(false, dueTomorrowMs)
        now < dueMs -> MorningSummaryStep(false, dueMs)
        else -> MorningSummaryStep(true, dueTomorrowMs)
    }
}
