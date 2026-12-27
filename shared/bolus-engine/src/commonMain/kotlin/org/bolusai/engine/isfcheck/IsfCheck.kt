package org.bolusai.engine.isfcheck

import org.bolusai.engine.EngineIdentity
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.iob.InsulinAction
import org.bolusai.engine.iob.InsulinCurve
import org.bolusai.engine.iob.InsulinCurves
import kotlin.math.abs
import kotlin.math.max

/**
 * «Comprobar ISF» of bolus_ai (ADR 0059): does the configured insulin sensitivity match how far the glucose fell after
 * the «clean» corrections of the last days? A candidate rule observed in Legacy
 * `isf_analysis_service.py::IsfAnalysisService.run_analysis` at [LEGACY_SHA], with its literals as they are there.
 * [VALIDATION] stays pending: the result is a check to read, never a change of the profile, a dose or advice, and
 * nothing derived from it reaches IOB, the forecast or the bolus.
 *
 * Differences with Legacy, all of them because Next has no defaults and no meal slots:
 * - Legacy fills an absent DIA, curve, peak, ISF and time zone (4 h, Walsh, 75 min, 30, Europe/Madrid). Here an absent
 *   one blocks, or leaves its bucket without a comparison.
 * - Legacy's four buckets take the ISF of a meal slot (and the dinner one for 00-06 as a fallback). Here the caller
 *   passes the buckets with the ISF the profile applies in each.
 * - Legacy only reads the treatments of the analysed days, so it knows nothing of the food and insulin right before
 *   the first of them. Here older notes still count for the overlap and for the IOB at the start; only the corrections
 *   of the analysed days are candidates.
 * - The compression filter of Legacy is optional and off by default; Next has no compression detector, so the
 *   `compression` flag is never set.
 */
public object IsfCheckRules {
    public const val ID: String = "legacy-isf-check-candidate-v1"
    public const val LEGACY_REPOSITORY: String = "DanielGTdiabetes/bolus_ai"
    public const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    public const val LEGACY_SOURCE: String =
        "backend/app/services/isf_analysis_service.py::IsfAnalysisService.run_analysis"
    public const val VALIDATION: String = "pending"

    /** The spans the Legacy screen offers: 7, 14 and «30 días (Lento)». */
    public val WINDOW_DAYS: List<Int> = listOf(7, 14, 30)

    /** A treatment newer than this is not analysed yet (hours), Legacy `cutoff_time = now - 4h`. */
    public const val SETTLE_HOURS: Int = 4

    /** Smallest correction analysed (U), Legacy `t.insulin < 0.5`. */
    public const val MIN_DOSE_U: Double = 0.5

    /** A note with one of these leaves the correction out, Legacy `context_interference`. */
    public val CONTEXT_WORDS: List<String> = listOf(
        "alcohol", "sick", "enfermedad", "ejercicio", "exercise", "deporte", "gimnasio", "stress", "estrés", "hipo",
        "rescate",
    )

    /** Insulin above this inside the action window is an overlap (U), Legacy `other.insulin > 0.1`. */
    public const val OVERLAP_INSULIN_ABOVE_U: Double = 0.1

    /** Carbohydrates this long before the correction leave it out (hours), Legacy `timedelta(hours=3)`. */
    public const val CARBS_LOOKBACK_HOURS: Int = 3

    /** IOB above this when the correction is given is stacking (U), Legacy `iob_curr > 0.5`. */
    public const val MAX_IOB_AT_START_U: Double = 0.5

    /** A reading counts for an end of the window when it is closer than this (minutes), Legacy `window_minutes=10`. */
    public const val ENDPOINT_WINDOW_MINUTES: Int = 10

    /** The glucose at the start must be at least this (mg/dL), Legacy `bg_start < 120`. */
    public const val MIN_START_MG_DL: Int = 120

    /** Longer than this without a reading is a gap (minutes), Legacy `CGM_GAP_MINUTES`. */
    public const val CGM_GAP_MINUTES: Double = 25.0

    /** Two consecutive steps steeper than this are an unreliable sensor (mg/dL per minute), Legacy `MAX_SLOPE_MGDL_PER_MIN`. */
    public const val MAX_SLOPE_MG_DL_PER_MINUTE: Double = 5.0
    public const val SUSTAINED_STEEP_STEPS: Int = 2

    /** A reading below this is a hypo (mg/dL), Legacy `sgv < 70`. */
    public const val HYPO_BELOW_MG_DL: Int = 70

    /** A hypo in the last hours forbids suggesting a lower ISF, Legacy `RECENT_HYPO_HOURS`. */
    public const val RECENT_HYPO_HOURS: Int = 12

    /** An observed ISF above this, or not positive, is implausible (mg/dL per U), Legacy `isf_obs > 200`. */
    public const val MAX_OBSERVED_ISF: Double = 200.0

    /** Fewest clean corrections of a bucket to compare it, Legacy `count >= 5`; from ten the confidence is high. */
    public const val MIN_EVENTS: Int = 5
    public const val HIGH_CONFIDENCE_EVENTS: Int = 10

    /** The median must differ from the configured ISF by more than this fraction, Legacy `0.15`. */
    public const val CHANGE_RATIO: Double = 0.15

    /** Beyond this fraction the suggested step is the large one, Legacy `0.30`. */
    public const val LARGE_CHANGE_RATIO: Double = 0.30
    public const val STEP_UP: Double = 1.05
    public const val LARGE_STEP_UP: Double = 1.10
    public const val STEP_DOWN: Double = 0.95
    public const val LARGE_STEP_DOWN: Double = 0.90

    /** Legacy's four buckets by local hour, as `key to (first minute, minute after the last)`. */
    public val LEGACY_BUCKETS: List<Triple<String, Int, Int>> = listOf(
        Triple("madrugada", 0, 360), Triple("morn", 360, 720), Triple("afternoon", 720, 1080), Triple("night", 1080, 1440),
    )
}

/**
 * One note of insulin, of carbohydrates or of both, as Legacy reads a Nightscout treatment. [localMinuteOfDay] is the
 * wall-clock minute of [atEpochMs] in the zone of the profile; the engine has no calendar.
 */
public data class IsfTreatment(
    public val id: String,
    public val atEpochMs: Long,
    public val localMinuteOfDay: Int,
    public val insulinU: Double?,
    public val carbsG: Double?,
    public val notes: String?,
    /** ADR 0130: as `InsulinDose.ownPeakMinutes`; null acts as the action of the request. */
    public val ownPeakMinutes: Int? = null,
) {
    init { require(localMinuteOfDay in 0 until MINUTES_PER_DAY) { "engine.isf_check.invalid_local_minute" } }
}

/** One stored reading, mg/dL, never converted. */
public data class IsfGlucose(public val atEpochMs: Long, public val mgDl: Int)

/** A stretch of the day `[fromMinute, toMinute)` and the ISF the profile applies in it; null when it has none. */
public data class IsfBucketSpec(
    public val key: String,
    public val fromMinute: Int,
    public val toMinute: Int,
    public val currentIsf: Double?,
)

/**
 * Everything one check reads. [treatments] are in the order the producer lists them (Legacy: Nightscout's, newest
 * first) and may reach further back than [days]; [glucose] is ascending by instant; [buckets] cover the whole day in
 * order. A producer that cannot vouch for one of them passes [Input.Unavailable], never an empty list.
 */
public data class IsfCheckRequest(
    public val nowEpochMs: Long,
    public val days: Int,
    public val action: Input<InsulinAction>,
    public val treatments: Input<List<IsfTreatment>>,
    public val glucose: Input<List<IsfGlucose>>,
    public val buckets: Input<List<IsfBucketSpec>>,
)

/** A correction that passed every filter but the quality of the sensor; [qualityOk] is false when [flags] has any. */
public data class IsfEvent(
    public val id: String,
    public val atEpochMs: Long,
    public val units: Double,
    public val bgStartMgDl: Int,
    public val bgEndMgDl: Int,
    public val bgDeltaMgDl: Int,
    public val isfObserved: Double,
    public val iobAtStartU: Double,
    public val bucketKey: String,
    public val qualityOk: Boolean,
    public val flags: List<String>,
)

public enum class IsfBucketStatus(public val code: String) {
    OK("ok"),
    STRONG_DROP("strong_drop"),
    WEAK_DROP("weak_drop"),
    BLOCKED_RECENT_HYPO("blocked_recent_hypo"),
    INSUFFICIENT_DATA("insufficient_data"),

    /** Next only: the profile has no ISF in this stretch, so there is nothing to compare with. Never a default. */
    ISF_NOT_CONFIGURED("isf_not_configured"),
}

public enum class IsfSuggestion(public val code: String) { INCREASE("increase"), DECREASE("decrease") }

public data class IsfBucketStat(
    public val key: String,
    public val fromMinute: Int,
    public val toMinute: Int,
    public val eventsCount: Int,
    public val currentIsf: Double?,
    public val medianIsf: Double?,
    public val observedRange: Pair<Double, Double>?,
    public val changeRatio: Double,
    public val status: IsfBucketStatus,
    public val suggestion: IsfSuggestion?,
    public val suggestedIsf: Double?,
    public val confidence: String,
)

public sealed interface IsfCheckOutcome {
    public data class Computed(
        public val buckets: List<IsfBucketStat>,
        public val events: List<IsfEvent>,
        public val blockedRecentHypo: Boolean,
        /** Sum of [discardedReasons]; as in Legacy a note may count more than once and a meal counts too. */
        public val discardedCount: Int,
        public val discardedReasons: Map<String, Int>,
        /** `increase`, `decrease`, `blocked_recent_hypo` or `none`: what Legacy stores of the run. */
        public val recommendation: String,
        public val diffPercent: Double?,
    ) : IsfCheckOutcome {
        public val cleanEvents: Int get() = events.count { it.qualityOk }
    }

    /** Stable causes, never a value. */
    public data class Blocked(public val causes: List<String>) : IsfCheckOutcome {
        init { require(causes.isNotEmpty()) { "engine.blocked_without_cause" } }
    }
}

/** Output of one check. [usableForTreatment] is always false. */
public data class IsfCheckResult(
    public val engineVersion: String,
    public val ruleSetId: String,
    public val legacySha: String,
    public val calculatedAtEpochMs: Long,
    public val days: Int,
    public val outcome: IsfCheckOutcome,
) {
    public val usableForTreatment: Boolean get() = false
    public val ruleValidation: String get() = IsfCheckRules.VALIDATION
}

private const val MINUTES_PER_DAY: Int = 1440
private const val MS_PER_MINUTE: Long = 60_000L
private const val MS_PER_HOUR: Long = 3_600_000L

/** Single implementation of the check. Deterministic and pure: no clock, store, calendar or network. */
public object IsfCheck {
    public fun run(request: IsfCheckRequest): IsfCheckResult {
        val causes = mutableListOf<String>()
        if (request.days <= 0) causes += "isf_check.days.not_positive"
        val action = request.action.orCause(causes)
        val treatments = request.treatments.orCause(causes)
        val glucose = request.glucose.orCause(causes)
        val buckets = request.buckets.orCause(causes)
        var peak = 0.0
        var windowMs = 0L
        if (action != null) {
            // The same conditions as the candidate IOB (ADR 0026): Legacy's fallbacks for them are never reached.
            if (!action.dataConfirmed) causes += "profile.unconfirmed"
            windowMs = actionWindowMs(action)
            val durationMinutes = action.diaHours.value * 60
            if (windowMs == 0L) causes += "iob.action.dia_not_positive"
            if (action.curve.usesPeak) {
                when (val p = action.peakMinutes) {
                    is Input.Unavailable -> causes += p.cause
                    is Input.Provided -> {
                        peak = p.value.toDouble()
                        when {
                            p.value <= 0 -> causes += "iob.action.peak_not_positive"
                            windowMs != 0L && peak >= durationMinutes -> causes += "iob.action.peak_not_before_end"
                            action.curve == InsulinCurve.WALSH && windowMs != 0L &&
                                !InsulinCurves.walshValid(peak, durationMinutes) ->
                                causes += "iob.action.walsh_peak_incompatible"
                        }
                    }
                }
            }
        }
        if (action != null && windowMs > 0L && treatments != null && treatments.any {
                it.ownPeakMinutes != null && !InsulinCurves.ownPeakValid(it.ownPeakMinutes, action.diaHours.value * 60)
            }) causes += InsulinCurves.OWN_PEAK_INCOMPATIBLE
        if (buckets != null && !coverTheDay(buckets)) causes += "isf_check.buckets.not_the_whole_day"
        if (glucose != null && glucose.zipWithNext().any { (a, b) -> a.atEpochMs > b.atEpochMs }) {
            causes += "isf_check.glucose.not_ascending"
        }
        val outcome = if (causes.isNotEmpty()) IsfCheckOutcome.Blocked(causes.distinct())
        else compute(request.nowEpochMs, request.days, action!!, peak, windowMs, treatments!!, glucose!!, buckets!!)
        return IsfCheckResult(EngineIdentity.VERSION, IsfCheckRules.ID, IsfCheckRules.LEGACY_SHA, request.nowEpochMs,
            request.days, outcome)
    }

    private fun <T> Input<T>.orCause(causes: MutableList<String>): T? = when (this) {
        is Input.Unavailable -> { causes += cause; null }
        is Input.Provided -> value
    }

    /** The DIA in milliseconds, exact from its canonical text (at most 3 decimals), as Legacy's `timedelta(hours=dia)`. */
    private fun actionWindowMs(action: InsulinAction): Long {
        val parts = action.diaHours.text.split('.')
        val thousandths = parts[0].toLong() * 1000 + (parts.getOrNull(1)?.padEnd(3, '0')?.toLong() ?: 0L)
        return thousandths * 3_600L
    }

    private fun coverTheDay(buckets: List<IsfBucketSpec>): Boolean =
        buckets.isNotEmpty() && buckets.first().fromMinute == 0 && buckets.last().toMinute == MINUTES_PER_DAY &&
            buckets.all { it.fromMinute < it.toMinute } &&
            buckets.zipWithNext().all { (a, b) -> a.toMinute == b.fromMinute } &&
            buckets.map { it.key }.distinct().size == buckets.size

    private fun compute(
        now: Long, days: Int, action: InsulinAction, peak: Double, windowMs: Long, treatments: List<IsfTreatment>,
        glucose: List<IsfGlucose>, buckets: List<IsfBucketSpec>,
    ): IsfCheckOutcome.Computed {
        val durationMinutes = action.diaHours.value * 60
        val recentHypoFrom = now - IsfCheckRules.RECENT_HYPO_HOURS * MS_PER_HOUR
        val blockedRecentHypo = glucose.any { it.atEpochMs >= recentHypoFrom && it.mgDl < IsfCheckRules.HYPO_BELOW_MG_DL }

        /** Legacy `get_bg_at`: the closest reading strictly inside the window; the earlier one on a tie. */
        fun glucoseAt(at: Long): Int? {
            val window = IsfCheckRules.ENDPOINT_WINDOW_MINUTES * MS_PER_MINUTE
            var closest: IsfGlucose? = null
            var best = Long.MAX_VALUE
            for (reading in glucose) {
                val distance = abs(reading.atEpochMs - at)
                if (distance < best && distance < window) { best = distance; closest = reading }
            }
            return closest?.mgDl
        }

        val discarded = LinkedHashMap<String, Int>()
        fun discard(reason: String) { discarded[reason] = (discarded[reason] ?: 0) + 1 }

        // Legacy only fetches the treatments of the analysed days (`dt >= cutoff`); older ones are context here.
        val analysedFrom = now - days * 24L * MS_PER_HOUR
        val settled = now - IsfCheckRules.SETTLE_HOURS * MS_PER_HOUR
        val candidates = mutableListOf<IsfTreatment>()
        for (t in treatments) {
            if (t.atEpochMs < analysedFrom) continue
            val insulin = t.insulinU
            when {
                t.atEpochMs > settled -> discard("insulin_still_active")
                insulin == null || insulin == 0.0 || insulin < IsfCheckRules.MIN_DOSE_U -> discard("dose_too_small")
                t.carbsG != null && t.carbsG > 0 -> discard("meal_bolus")
                t.notes != null && t.notes.lowercase().let { notes -> IsfCheckRules.CONTEXT_WORDS.any { it in notes } } ->
                    discard("context_interference")
                else -> candidates += t
            }
        }

        val events = mutableListOf<IsfEvent>()
        for (t in candidates) {
            val insulin = t.insulinU!!
            val start = t.atEpochMs
            val end = start + windowMs
            val lookbackFrom = start - IsfCheckRules.CARBS_LOOKBACK_HOURS * MS_PER_HOUR
            val overlaps = treatments.any { other ->
                other !== t && (
                    (other.atEpochMs > start && other.atEpochMs < end &&
                        ((other.carbsG != null && other.carbsG > 0) ||
                            (other.insulinU != null && other.insulinU > IsfCheckRules.OVERLAP_INSULIN_ABOVE_U))) ||
                        (other.atEpochMs > lookbackFrom && other.atEpochMs < start && other.carbsG != null && other.carbsG > 0)
                    )
            }
            if (overlaps) { discard("overlapping_food_or_insulin"); continue }

            // Legacy `compute_iob` over the earlier doses, in list order.
            var iob = 0.0
            for (other in treatments) {
                val units = other.insulinU ?: continue
                if (other === t || other.atEpochMs > start || units <= 0) continue
                val elapsed = ((start - other.atEpochMs).toDouble() / 1000.0) / 60
                iob += units * InsulinCurves.remaining(action.curve, elapsed, durationMinutes, peak, other.ownPeakMinutes)
            }
            iob = max(iob, 0.0)
            if (iob > IsfCheckRules.MAX_IOB_AT_START_U) { discard("high_iob_at_start"); continue }

            val bgStart = glucoseAt(start)
            val bgEnd = glucoseAt(end)
            // Legacy `if not bg_start or not bg_end`: a zero reading counts as none.
            if (bgStart == null || bgStart == 0 || bgEnd == null || bgEnd == 0) { discard("missing_cgm_endpoints"); continue }
            if (bgStart < IsfCheckRules.MIN_START_MG_DL) { discard("start_bg_not_correction_range"); continue }

            val window = glucose.filter { it.atEpochMs in start..end }
            val flags = buildList {
                if (hasGap(window, start, end)) add("cgm_gap")
                if (hasUnreliableSlope(window)) add("unreliable_cgm")
                if (window.any { it.mgDl < IsfCheckRules.HYPO_BELOW_MG_DL }) add("hypo_in_window")
            }
            flags.forEach(::discard)

            val delta = bgStart - bgEnd
            val observed = delta / insulin
            if (observed <= 0 || observed > IsfCheckRules.MAX_OBSERVED_ISF) { discard("implausible_response"); continue }
            val bucket = buckets.first { t.localMinuteOfDay >= it.fromMinute && t.localMinuteOfDay < it.toMinute }
            events += IsfEvent(t.id, start, insulin, bgStart, bgEnd, delta, PythonRound.round(observed, 1),
                PythonRound.round(iob, 2), bucket.key, flags.isEmpty(), flags)
        }

        val stats = buckets.map { bucket -> stat(bucket, events.filter { it.bucketKey == bucket.key && it.qualityOk }, blockedRecentHypo) }
        val blocked = stats.firstOrNull { it.status == IsfBucketStatus.BLOCKED_RECENT_HYPO }
        val actionable = stats.filter { it.suggestion != null }
        val (recommendation, diffPercent) = when {
            blocked != null -> "blocked_recent_hypo" to PythonRound.round(blocked.changeRatio * 100, 1)
            actionable.isNotEmpty() -> {
                // Python `max`: the first of the largest.
                var bestStat = actionable.first()
                for (s in actionable) if (abs(s.changeRatio) > abs(bestStat.changeRatio)) bestStat = s
                bestStat.suggestion!!.code to PythonRound.round(bestStat.changeRatio * 100, 1)
            }
            else -> "none" to null
        }
        return IsfCheckOutcome.Computed(stats, events, blockedRecentHypo, discarded.values.sum(), discarded, recommendation,
            diffPercent)
    }

    private fun hasGap(window: List<IsfGlucose>, start: Long, end: Long): Boolean {
        if (window.isEmpty()) return true
        var previous = start
        for (reading in window) {
            if ((reading.atEpochMs - previous) / 60000.0 > IsfCheckRules.CGM_GAP_MINUTES) return true
            previous = reading.atEpochMs
        }
        return (end - previous) / 60000.0 > IsfCheckRules.CGM_GAP_MINUTES
    }

    private fun hasUnreliableSlope(window: List<IsfGlucose>): Boolean {
        var sustained = 0
        for ((previous, current) in window.zipWithNext()) {
            val minutes = (current.atEpochMs - previous.atEpochMs) / 60000.0
            if (minutes <= 0) continue
            if (abs((current.mgDl - previous.mgDl) / minutes) > IsfCheckRules.MAX_SLOPE_MG_DL_PER_MINUTE) {
                sustained += 1
                if (sustained >= IsfCheckRules.SUSTAINED_STEEP_STEPS) return true
            } else sustained = 0
        }
        return false
    }

    private fun stat(bucket: IsfBucketSpec, events: List<IsfEvent>, blockedRecentHypo: Boolean): IsfBucketStat {
        val count = events.size
        // A configured ISF that is not positive cannot be compared with; it is treated as absent, never replaced.
        val current = bucket.currentIsf?.takeIf { it > 0 }
        fun stat(
            status: IsfBucketStatus, median: Double? = null, range: Pair<Double, Double>? = null, ratio: Double = 0.0,
            suggestion: IsfSuggestion? = null, suggested: Double? = null, confidence: String = "low",
        ) = IsfBucketStat(bucket.key, bucket.fromMinute, bucket.toMinute, count, current, median, range, ratio, status,
            suggestion, suggested, confidence)

        if (count < IsfCheckRules.MIN_EVENTS) {
            return stat(if (current == null) IsfBucketStatus.ISF_NOT_CONFIGURED else IsfBucketStatus.INSUFFICIENT_DATA)
        }
        val values = events.map { it.isfObserved }.sorted()
        val median = if (count % 2 == 1) values[count / 2] else (values[count / 2 - 1] + values[count / 2]) / 2
        val range = PythonRound.round(quartile(values, 1), 1) to PythonRound.round(quartile(values, 3), 1)
        if (current == null) return stat(IsfBucketStatus.ISF_NOT_CONFIGURED, median, range)
        val diff = (median - current) / current
        val ratio = PythonRound.round(diff, 2)
        val confidence = if (count >= IsfCheckRules.HIGH_CONFIDENCE_EVENTS) "high" else "medium"
        return when {
            diff > IsfCheckRules.CHANGE_RATIO -> {
                val step = if (diff > IsfCheckRules.LARGE_CHANGE_RATIO) IsfCheckRules.LARGE_STEP_UP else IsfCheckRules.STEP_UP
                stat(IsfBucketStatus.STRONG_DROP, median, range, ratio, IsfSuggestion.INCREASE,
                    PythonRound.round(current * step, 1), confidence)
            }
            diff < -IsfCheckRules.CHANGE_RATIO ->
                if (blockedRecentHypo) stat(IsfBucketStatus.BLOCKED_RECENT_HYPO, median, range, ratio)
                else {
                    val step = if (diff < -IsfCheckRules.LARGE_CHANGE_RATIO) IsfCheckRules.LARGE_STEP_DOWN
                    else IsfCheckRules.STEP_DOWN
                    stat(IsfBucketStatus.WEAK_DROP, median, range, ratio, IsfSuggestion.DECREASE,
                        PythonRound.round(current * step, 1), confidence)
                }
            else -> stat(IsfBucketStatus.OK, median, range, ratio, confidence = "high")
        }
    }

    /** Python `statistics.quantiles(data, n=4, method="inclusive")[i - 1]` over sorted [values]. */
    private fun quartile(values: List<Double>, i: Int): Double {
        val m = values.size - 1
        val j = i * m / 4
        val delta = i * m - j * 4
        return (values[j] * (4 - delta) + values[j + 1] * delta) / 4
    }
}

/**
 * Python's `round(x, ndigits)`: the decimal nearest to the exact binary value of [x], ties to even. Multiplying by a
 * power of ten first would round twice (`0.35` is below 0.35 and must give 0.3), so the exact value is used.
 */
internal object PythonRound {
    fun round(x: Double, digits: Int): Double {
        require(digits in 0..2)
        if (x.isNaN() || x.isInfinite() || x == 0.0) return x
        val bits = x.toBits()
        val exponentBits = ((bits ushr 52) and 0x7ffL).toInt()
        val fraction = bits and 0xfffffffffffffL
        // x = mantissa * 2^exponent exactly.
        val mantissa = if (exponentBits == 0) fraction else fraction or (1L shl 52)
        val exponent = (if (exponentBits == 0) 1 else exponentBits) - 1075
        if (exponent >= 0) return x
        var scale = 1L
        repeat(digits) { scale *= 10 }
        val shift = -exponent
        // mantissa < 2^53 and scale <= 100, so the product fits in a Long.
        val scaled = mantissa * scale
        val quotient: Long
        if (shift >= 63) quotient = 0 else {
            val floor = scaled ushr shift
            val remainder = scaled and ((1L shl shift) - 1)
            val half = 1L shl (shift - 1)
            quotient = when {
                remainder > half -> floor + 1
                remainder < half -> floor
                else -> floor + (floor and 1L)
            }
        }
        val magnitude = quotient.toDouble() / scale.toDouble()
        return if (bits < 0) -magnitude else magnitude
    }
}
