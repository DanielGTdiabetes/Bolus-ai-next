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
 * reimplemented from the source text as a candidate rule without treatment authority.
 *
 * Legacy's thresholds (70 mg/dL and 2 readings, 250 mg/dL and 4 readings) are observed literals, not approved values:
 * here every threshold of an event is a [MorningEventRule] the user declares, with no default (ADR 0061). Without the
 * pair of a kind, that kind of event is not computed and the summary says why.
 *
 * Deliberate differences, documented in ADR 0061:
 * 1. the night is the one of ADR 0049 and ADR 0054 (00:00 to 06:00 of the zone of the phone, both ends included) and
 *    is summarised only once it has ended, not Legacy's last 8 hours before the command;
 * 2. a stretch without readings longer than the caller's gap threshold is reported, and ends a run of consecutive
 *    readings: readings on both sides of it are not consecutive;
 * 3. a night without readings, or whose readings cannot be read, says so; nothing is counted as if it were complete;
 * 4. the thresholds of the events are declared by the user, without default.
 */
object MorningSummaryRules {
    const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    const val RULE_VERSION: String = "morning_summary.legacy_e48c4ab8.night_00_06_gaps_end_runs.user_thresholds.v1"
    const val STATUS: String = "candidate_rule_not_treatment_authority"

    /** Events listed in the short text, Legacy router `highlights[:3]` and «... y N más.». Presentation, not clinical. */
    const val EVENTS_SHOWN: Int = 3
}

/**
 * A declared rule of one kind of event: [readings] consecutive readings below (hypo) or above (hyper) [mgDl]. Only the
 * structure is validated (whole numbers greater than zero): no «reasonable» range is assumed.
 */
data class MorningEventRule(val mgDl: Int, val readings: Int) {
    init {
        require(mgDl > 0) { "morning_summary.threshold_not_positive" }
        require(readings > 0) { "morning_summary.readings_not_positive" }
    }

    companion object {
        /** The rule, or null when a value is not a whole number greater than zero. */
        fun of(mgDl: Int, readings: Int): MorningEventRule? = if (mgDl > 0 && readings > 0) MorningEventRule(mgDl, readings) else null
    }
}

/** The declared rules; a null one is not declared and its kind of event is not computed. */
data class MorningThresholds(val hypo: MorningEventRule?, val hyper: MorningEventRule?) {
    companion object {
        val NONE = MorningThresholds(null, null)
    }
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
     * incomplete and every figure is of the readings there are only. [thresholds] are the rules the events were
     * counted with; the counts of an undeclared kind are null.
     */
    data class Summarized(
        override val date: String,
        override val fromEpochMs: Long,
        override val toEpochMs: Long,
        val readings: Int,
        val gaps: List<MorningGap>,
        val minMgDl: Int,
        val maxMgDl: Int,
        val thresholds: MorningThresholds,
        val events: List<MorningEvent>,
        /** Readings below the declared hypo glucose; null without that declaration. */
        val readingsBelowHypo: Int?,
    ) : MorningNight {
        val complete: Boolean get() = gaps.isEmpty()
        val hypoEvents: Int? get() = thresholds.hypo?.let { events.count { it.kind == MorningEventKind.HYPO } }
        val hyperEvents: Int? get() = thresholds.hyper?.let { events.count { it.kind == MorningEventKind.HYPER } }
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
                  unreadCause: String?, gapThresholdMs: Long, thresholds: MorningThresholds): MorningNight {
        require(fromEpochMs < toEpochMs) { "morning_summary.window_reversed" }
        require(gapThresholdMs > 0) { "morning_summary.gap_threshold_not_positive" }
        if (toEpochMs > nowEpochMs) return MorningNight.NotEnded(date, fromEpochMs, toEpochMs)
        if (readings == null) {
            return MorningNight.Unread(date, fromEpochMs, toEpochMs, requireNotNull(unreadCause) { "morning_summary.cause_missing" })
        }
        // Legacy keeps only truthy values; the chart already leaves out what the producer interval does not hold.
        val inNight = readings.filter { it.measuredAtEpochMs in fromEpochMs..toEpochMs && it.valueMgDl != 0 }
            .sortedBy { it.measuredAtEpochMs }
        if (inNight.isEmpty()) return MorningNight.NoReadings(date, fromEpochMs, toEpochMs)
        val edges = listOf(fromEpochMs) + inNight.map { it.measuredAtEpochMs } + toEpochMs
        val gaps = edges.zipWithNext().filter { (a, b) -> b - a > gapThresholdMs }.map { (a, b) -> MorningGap(a, b) }
        return MorningNight.Summarized(date, fromEpochMs, toEpochMs, inNight.size, gaps, inNight.minOf { it.valueMgDl },
            inNight.maxOf { it.valueMgDl }, thresholds, events(inNight, gapThresholdMs, thresholds),
            thresholds.hypo?.let { rule -> inNight.count { it.valueMgDl < rule.mgDl } })
    }

    /**
     * Legacy's counting, reading by reading in time order: a run of `hypo.readings` readings below `hypo.mgDl` is one
     * hypo, a run of `hyper.readings` above `hyper.mgDl` one persistent hyper, each at the reading that completes it,
     * and a reading out of the run ends it. A stretch without readings longer than [gapThresholdMs] ends it too
     * (difference 2). An undeclared kind is not counted.
     */
    internal fun events(readings: List<MorningReading>, gapThresholdMs: Long, thresholds: MorningThresholds): List<MorningEvent> {
        val hypo = thresholds.hypo
        val hyper = thresholds.hyper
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
            if (hypo != null) {
                if (v < hypo.mgDl) {
                    low += 1
                    if (low == hypo.readings && !inHypo) {
                        inHypo = true
                        events += MorningEvent(MorningEventKind.HYPO, reading.measuredAtEpochMs, v)
                    }
                } else {
                    low = 0
                    inHypo = false
                }
            }
            if (hyper != null) {
                if (v > hyper.mgDl) {
                    high += 1
                    if (high == hyper.readings && !inHyper) {
                        inHyper = true
                        events += MorningEvent(MorningEventKind.HYPER, reading.measuredAtEpochMs, v)
                    }
                } else {
                    high = 0
                    inHyper = false
                }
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
