package org.bolusai.engine.forecast

import org.bolusai.engine.EngineIdentity
import org.bolusai.engine.candidate.EngineSha256
import org.bolusai.engine.candidate.Input

/**
 * What glucose really did after situations like the present one (ADR 0057, phases 2 and 3 of
 * `docs/FORECAST_CHART_PLAN.md`). Nothing here is a formula of future glucose: a case is a stored reading (the anchor)
 * and the stored reading found a horizon later, and the only arithmetic is their difference, its percentiles and, for
 * the bench, the error of a candidate against it. The band is informative and enters no dose.
 *
 * Provenance of every constant:
 * - contexts and their 15 min / 3 h limits: the measurement of 2026-12-03
 *   (`docs/audit/legacy-forecast-review-2026-12-03-e48c4ab8.md`, section 7.1);
 * - percentiles 10, 50 and 90 and the 2 h horizon: owner decisions 3 and 5 of the plan, 2026-12-05;
 * - at least 20 cases per context: owner decision 4, 2026-12-05;
 * - scale 40-400 mg/dL where the band is cut: section 3 of the plan (the range the sensor reports);
 * - [MATCH_TOLERANCE_MS]: technical, half the five minutes between readings, so a horizon matches one reading at most.
 */
public object GlucoseOutcomeRules {
    public const val ID: String = "glucose-outcomes-v1"
    public const val VALIDATION: String = "pending"

    public val BAND_HORIZONS_MINUTES: List<Int> = listOf(30, 60, 90, 120)
    public val BENCH_HORIZONS_MINUTES: List<Int> = listOf(30, 60, 120)

    public const val JUST_AFTER_EVENT_MS: Long = 15L * 60_000L
    public const val EVENT_WINDOW_MS: Long = 3L * 3_600_000L
    public const val MATCH_TOLERANCE_MS: Long = 150_000L

    public const val MIN_CASES: Int = 20

    /**
     * Below this a stated or real glucose counts as a low in the bench (ADR 0063). It is the cut of the measurement of
     * Legacy's forecast (`docs/audit/legacy-forecast-review-2026-12-03-e48c4ab8.md`, §7), kept so that the figures can
     * be compared; it is a cut of a measurement, never a treatment threshold or an alert.
     */
    public const val BENCH_LOW_BELOW_MG_DL: Int = 70
    public const val LOW_PERCENTILE: Int = 10
    public const val MEDIAN_PERCENTILE: Int = 50
    public const val HIGH_PERCENTILE: Int = 90

    public const val SCALE_MIN_MG_DL: Int = 40
    public const val SCALE_MAX_MG_DL: Int = 400
}

/** Stable causes of this file. Causes of an unavailable input pass through unchanged. */
public object GlucoseOutcomeCauses {
    /** The dose or meal log started too late to tell which context an instant belongs to. */
    public const val CONTEXT_HISTORY_SHORT: String = "outcomes.context.history_shorter_than_window"
    public const val CURRENT_AFTER_NOW: String = "outcomes.current.after_now"
}

/**
 * The situation of an instant, by the logged doses and meals before it (measurement of 2026-12-03, section 7.1): an
 * event in the last 15 minutes, an event between 15 minutes and 3 hours before, or none in 3 hours.
 */
public enum class OutcomeContext(public val code: String) {
    JUST_AFTER_EVENT("just_after_event"),
    EVENT_WITHIN_3H("event_within_3h"),
    QUIET("quiet"),
    ;

    public companion object {
        public fun fromCode(code: String): OutcomeContext? = entries.firstOrNull { it.code == code }
    }
}

/** A stored reading: its measurement instant and its value in mg/dL as the producer stated it. */
public data class GlucoseSample(public val atEpochMs: Long, public val mgDl: Int)

/**
 * The instants of the doses or of the meals in force of a local log that vouches for everything from
 * [coveredFromEpochMs] on. Before that instant the log knows nothing: never "no events".
 */
public data class EventLog(public val coveredFromEpochMs: Long, public val eventsAtEpochMs: List<Long>)

/**
 * The local records at [nowEpochMs]. Unreadable readings and an unreadable or unstarted log are [Input.Unavailable],
 * never an empty list.
 */
public data class OutcomeRecords(
    public val nowEpochMs: Long,
    public val samples: Input<List<GlucoseSample>>,
    public val doses: Input<EventLog>,
    public val meals: Input<EventLog>,
)

/** [cases] cases of the seed whose glucose changed [deltaMgDl] in [horizonMinutes] in [context]. An aggregate. */
public data class SeedBucket(
    public val context: OutcomeContext,
    public val horizonMinutes: Int,
    public val deltaMgDl: Int,
    public val cases: Int,
)

/**
 * Cases aggregated once from another history (owner decision 6 of the plan, 2026-12-05: bolus_ai, read-only). It holds
 * no reading and no treatment: only how many cases had each change. [origin] and [sourceId] name where it came from
 * and the period it covers; local anchors up to [periodToEpochMs] are left out so that no moment counts twice.
 */
public data class OutcomeSeed(
    public val origin: String,
    public val sourceId: String,
    public val periodFromEpochMs: Long,
    public val periodToEpochMs: Long,
    public val buckets: List<SeedBucket>,
) {
    init {
        require(origin.isNotBlank() && sourceId.isNotBlank()) { "engine.outcomes.seed_without_origin" }
        require(periodFromEpochMs <= periodToEpochMs) { "engine.outcomes.seed_period_reversed" }
        require(buckets.all { it.cases > 0 && it.horizonMinutes in GlucoseOutcomeRules.BAND_HORIZONS_MINUTES }) {
            "engine.outcomes.seed_bucket_invalid"
        }
        require(buckets.map { Triple(it.context, it.horizonMinutes, it.deltaMgDl) }.toSet().size == buckets.size) {
            "engine.outcomes.seed_bucket_repeated"
        }
    }
}

public sealed interface SeedInput {
    /** Nothing was ever seeded: a fact, zero seeded cases. */
    public data object None : SeedInput

    public data class Loaded(public val seed: OutcomeSeed) : SeedInput

    /** The seed store could not be read: whether local anchors would count twice is unknown, so nothing is computed. */
    public data class Unavailable(public val cause: String) : SeedInput
}

public data class OutcomePeriod(public val fromEpochMs: Long, public val toEpochMs: Long)

public sealed interface OutcomePercentiles {
    /** Change of glucose in mg/dL at the three percentiles of [GlucoseOutcomeRules], linear between ranks. */
    public data class Known(public val low: Double, public val median: Double, public val high: Double) : OutcomePercentiles

    /** Fewer than [GlucoseOutcomeRules.MIN_CASES] cases: no percentile is stated; [missing] more are needed. */
    public data class TooFew(public val missing: Int) : OutcomePercentiles
}

/** What happened in [context] at [horizonMinutes], with the cases of each origin counted apart. */
public data class OutcomeDistribution(
    public val context: OutcomeContext,
    public val horizonMinutes: Int,
    public val ownCases: Int,
    public val seededCases: Int,
    /** First and last anchor of the local cases; null when there is none. */
    public val ownPeriod: OutcomePeriod?,
    public val percentiles: OutcomePercentiles,
) {
    public val cases: Int get() = ownCases + seededCases
}

/** What was left out and why, counted, never silently dropped. */
public data class OutcomeExclusions(
    /** Readings measured after the calculation instant. */
    public val futureSamples: Int,
    /** Readings that share their instant with another one: none of them is used. */
    public val duplicateSamples: Int,
    /** Anchors whose context cannot be told because a log is unavailable or started too late. */
    public val anchorsWithoutContext: Int,
    /** Anchors inside the period the seed already covers. */
    public val anchorsInsideSeedPeriod: Int,
    /** Horizons of an anchor without a reading within the tolerance: a gap, never filled. */
    public val outcomesMissing: Int,
)

public sealed interface OutcomeStatistics {
    public data class Computed(
        public val engineVersion: String,
        public val ruleSetId: String,
        public val calculationAtEpochMs: Long,
        /** One per context and band horizon, in that order. */
        public val distributions: List<OutcomeDistribution>,
        /** Origin, source and period of the seed; null when nothing was seeded. */
        public val seed: OutcomeSeed?,
        public val exclusions: OutcomeExclusions,
        public val inputFingerprintSha256: String,
    ) : OutcomeStatistics {
        public val usableForTreatment: Boolean get() = false

        public fun of(context: OutcomeContext, horizonMinutes: Int): OutcomeDistribution =
            distributions.first { it.context == context && it.horizonMinutes == horizonMinutes }
    }

    public data class Blocked(public val causes: List<String>) : OutcomeStatistics {
        init { require(causes.isNotEmpty()) { "engine.blocked_without_cause" } }
    }
}

/** The band at one horizon, in mg/dL, as computed: nothing is rounded, clamped or flattened. */
public data class BandPoint(
    public val horizonMinutes: Int,
    public val atEpochMs: Long,
    public val lowMgDl: Double,
    public val medianMgDl: Double,
    public val highMgDl: Double,
)

public sealed interface BandOutcome {
    /**
     * The band from [start] (the current glucose, placed at the calculation instant) to the last horizon. The case
     * counts are those of the horizon with the fewest cases. [outOfScale] says some value lies outside
     * [GlucoseOutcomeRules.SCALE_MIN_MG_DL]..[GlucoseOutcomeRules.SCALE_MAX_MG_DL]: the drawing cuts it there and says so.
     */
    public data class Drawn(
        public val context: OutcomeContext,
        public val start: GlucoseSample,
        public val points: List<BandPoint>,
        public val ownCases: Int,
        public val seededCases: Int,
        public val ownPeriod: OutcomePeriod?,
        public val outOfScale: Boolean,
    ) : BandOutcome

    /** Some horizon of [context] has fewer cases than needed. No band; the counts are of the horizon with the fewest. */
    public data class TooFewCases(
        public val context: OutcomeContext,
        public val ownCases: Int,
        public val seededCases: Int,
        public val missing: Int,
    ) : BandOutcome

    /** Stable causes, never a value: without current glucose, context or statistics there is no band. */
    public data class Blocked(public val causes: List<String>) : BandOutcome {
        init { require(causes.isNotEmpty()) { "engine.blocked_without_cause" } }
    }
}

/** What the band needs at its instant. [current] is provided only for a reading that is current under the approved validity. */
public data class BandRequest(
    public val nowEpochMs: Long,
    public val current: Input<GlucoseSample>,
    public val doses: Input<EventLog>,
    public val meals: Input<EventLog>,
)

public data class GlucoseBand(
    public val engineVersion: String,
    public val ruleSetId: String,
    public val calculationAtEpochMs: Long,
    public val outcome: BandOutcome,
    public val seed: OutcomeSeed?,
    /** Fingerprint of the statistics the band was read from; null when they were blocked. */
    public val statisticsFingerprintSha256: String?,
) {
    public val usableForTreatment: Boolean get() = false
}

/** An anchor of the bench: a stored reading and the context of its instant. */
public data class BenchAnchor(public val sample: GlucoseSample, public val context: OutcomeContext)

/**
 * A model under measurement. It states the glucose it expects [horizonMinutes] after the anchor, or null when it has
 * nothing to state. Being measured draws nothing: a candidate is drawn only after passing the criterion of the plan.
 */
public class ForecastCandidate(public val id: String, private val predict: (BenchAnchor, Int) -> Double?) {
    public fun predictMgDl(anchor: BenchAnchor, horizonMinutes: Int): Double? = predict(anchor, horizonMinutes)
}

/**
 * Lows of the cases a candidate stated: how many it announced (stated below [GlucoseOutcomeRules.BENCH_LOW_BELOW_MG_DL]),
 * how many of those did not happen, how many happened and how many of those it did not announce. Counts, never a rate
 * over no cases.
 */
public data class BenchLows(
    public val announced: Int,
    public val announcedNotHappened: Int,
    public val happened: Int,
    public val happenedNotAnnounced: Int,
)

/** Mean absolute error and mean signed error (predicted minus real), in mg/dL, over the same cases, and their lows. */
public data class BenchErrors(
    public val candidateMae: Double,
    public val persistenceMae: Double,
    public val candidateBias: Double,
    public val lows: BenchLows,
)

/**
 * One row of the bench. [context] null is every context together. [errors] is null when no case was predicted: an
 * error over no cases is unknown, never zero. [unpredicted] cases had no statement of the candidate and count in neither.
 */
public data class BenchRow(
    public val context: OutcomeContext?,
    public val horizonMinutes: Int,
    public val cases: Int,
    public val unpredicted: Int,
    public val errors: BenchErrors?,
)

public sealed interface BenchOutcome {
    public data class Measured(
        /** By horizon, every context together first and then each context. */
        public val rows: List<BenchRow>,
        /** First and last anchor measured; null without cases. */
        public val period: OutcomePeriod?,
        public val exclusions: OutcomeExclusions,
    ) : BenchOutcome

    /** The readings could not be read: nothing is measured. */
    public data class Blocked(public val causes: List<String>) : BenchOutcome {
        init { require(causes.isNotEmpty()) { "engine.blocked_without_cause" } }
    }
}

public data class ForecastBench(
    public val engineVersion: String,
    public val ruleSetId: String,
    public val candidateId: String,
    public val calculationAtEpochMs: Long,
    public val outcome: BenchOutcome,
) {
    public val usableForTreatment: Boolean get() = false
}

/** Single implementation of the statistics, the band and the bench. Pure and deterministic. */
public object GlucoseOutcomes {
    /** «Glucose stays as it is»: the reference every candidate is measured against. */
    public val PERSISTENCE: ForecastCandidate = ForecastCandidate("persistence") { anchor, _ -> anchor.sample.mgDl.toDouble() }

    /**
     * The median of the band as a candidate: the anchor plus the median change of its context. Where the band has too
     * few cases it states nothing. Its statistics include the anchors it is measured on, so its error is optimistic.
     */
    public fun bandMedian(statistics: OutcomeStatistics.Computed): ForecastCandidate =
        ForecastCandidate("band_median") { anchor, horizon ->
            (statistics.distributions.firstOrNull { it.context == anchor.context && it.horizonMinutes == horizon }
                ?.percentiles as? OutcomePercentiles.Known)?.let { anchor.sample.mgDl + it.median }
        }

    /**
     * Percentiles of the real change of glucose per context and band horizon, from the local records and the seed.
     * Local anchors up to the end of the seeded period are not counted: the seed already covers those moments.
     */
    public fun collect(records: OutcomeRecords, seed: SeedInput): OutcomeStatistics {
        val loaded = when (seed) {
            is SeedInput.Unavailable -> return OutcomeStatistics.Blocked(listOf(seed.cause))
            is SeedInput.Loaded -> seed.seed
            SeedInput.None -> null
        }
        val samples = when (val s = records.samples) {
            is Input.Unavailable -> return OutcomeStatistics.Blocked(listOf(s.cause))
            is Input.Provided -> s.value
        }
        val extraction = extract(records, samples, GlucoseOutcomeRules.BAND_HORIZONS_MINUTES, loaded?.periodToEpochMs)
        val distributions = OutcomeContext.entries.flatMap { context ->
            GlucoseOutcomeRules.BAND_HORIZONS_MINUTES.map { horizon ->
                val own = extraction.cases.filter { it.context == context && it.horizonMinutes == horizon }
                val seeded = loaded?.buckets.orEmpty().filter { it.context == context && it.horizonMinutes == horizon }
                val deltas = (own.map { it.actualMgDl - it.anchor.mgDl } +
                    seeded.flatMap { bucket -> List(bucket.cases) { bucket.deltaMgDl } }).sorted()
                OutcomeDistribution(
                    context = context,
                    horizonMinutes = horizon,
                    ownCases = own.size,
                    seededCases = seeded.sumOf { it.cases },
                    ownPeriod = period(own),
                    percentiles = if (deltas.size < GlucoseOutcomeRules.MIN_CASES) {
                        OutcomePercentiles.TooFew(GlucoseOutcomeRules.MIN_CASES - deltas.size)
                    } else OutcomePercentiles.Known(
                        percentile(deltas, GlucoseOutcomeRules.LOW_PERCENTILE),
                        percentile(deltas, GlucoseOutcomeRules.MEDIAN_PERCENTILE),
                        percentile(deltas, GlucoseOutcomeRules.HIGH_PERCENTILE)),
                )
            }
        }
        return OutcomeStatistics.Computed(EngineIdentity.VERSION, GlucoseOutcomeRules.ID, records.nowEpochMs, distributions,
            loaded, extraction.exclusions, fingerprint(records, samples, loaded))
    }

    /** The band of the context of [request]'s instant, from the current glucose. Blocks on anything unknown. */
    public fun band(statistics: OutcomeStatistics, request: BandRequest): GlucoseBand {
        val computed = statistics as? OutcomeStatistics.Computed
        fun result(outcome: BandOutcome) = GlucoseBand(EngineIdentity.VERSION, GlucoseOutcomeRules.ID, request.nowEpochMs,
            outcome, computed?.seed, computed?.inputFingerprintSha256)
        val current = when (val c = request.current) {
            is Input.Unavailable -> return result(BandOutcome.Blocked(listOf(c.cause)))
            is Input.Provided -> c.value
        }
        if (current.atEpochMs > request.nowEpochMs) {
            return result(BandOutcome.Blocked(listOf(GlucoseOutcomeCauses.CURRENT_AFTER_NOW)))
        }
        if (computed == null) return result(BandOutcome.Blocked((statistics as OutcomeStatistics.Blocked).causes))
        val context = when (val c = contextAt(request.nowEpochMs, Events(request.doses), Events(request.meals))) {
            is ContextAt.Unknown -> return result(BandOutcome.Blocked(listOf(c.cause)))
            is ContextAt.Known -> c.context
        }
        val distributions = GlucoseOutcomeRules.BAND_HORIZONS_MINUTES.map { computed.of(context, it) }
        val fewest = distributions.minBy { it.cases }
        if (fewest.percentiles is OutcomePercentiles.TooFew) {
            return result(BandOutcome.TooFewCases(context, fewest.ownCases, fewest.seededCases,
                (fewest.percentiles as OutcomePercentiles.TooFew).missing))
        }
        val points = distributions.map {
            val p = it.percentiles as OutcomePercentiles.Known
            BandPoint(it.horizonMinutes, request.nowEpochMs + it.horizonMinutes * 60_000L, current.mgDl + p.low,
                current.mgDl + p.median, current.mgDl + p.high)
        }
        val scale = GlucoseOutcomeRules.SCALE_MIN_MG_DL.toDouble()..GlucoseOutcomeRules.SCALE_MAX_MG_DL.toDouble()
        val periods = distributions.mapNotNull { it.ownPeriod }
        return result(BandOutcome.Drawn(
            context = context,
            start = GlucoseSample(request.nowEpochMs, current.mgDl),
            points = points,
            ownCases = fewest.ownCases,
            seededCases = fewest.seededCases,
            ownPeriod = if (periods.isEmpty()) null else OutcomePeriod(periods.minOf { it.fromEpochMs }, periods.maxOf { it.toEpochMs }),
            outOfScale = current.mgDl.toDouble() !in scale ||
                points.any { it.lowMgDl !in scale || it.medianMgDl !in scale || it.highMgDl !in scale },
        ))
    }

    /**
     * Error of [candidate] against what happened at each bench horizon, per context, next to «stays as it is» over
     * the same cases. It reads the local records only, all of them: a seed has no anchors a model could be asked about.
     */
    public fun bench(records: OutcomeRecords, candidate: ForecastCandidate): ForecastBench {
        fun result(outcome: BenchOutcome) =
            ForecastBench(EngineIdentity.VERSION, GlucoseOutcomeRules.ID, candidate.id, records.nowEpochMs, outcome)
        val samples = when (val s = records.samples) {
            is Input.Unavailable -> return result(BenchOutcome.Blocked(listOf(s.cause)))
            is Input.Provided -> s.value
        }
        val extraction = extract(records, samples, GlucoseOutcomeRules.BENCH_HORIZONS_MINUTES, null)
        // Each case is asked once, in the order of the anchors, whatever rows it counts in.
        val stated = extraction.cases.map { case -> candidate.predictMgDl(BenchAnchor(case.anchor, case.context), case.horizonMinutes) }
        val low = GlucoseOutcomeRules.BENCH_LOW_BELOW_MG_DL
        val rows = GlucoseOutcomeRules.BENCH_HORIZONS_MINUTES.flatMap { horizon ->
            (listOf<OutcomeContext?>(null) + OutcomeContext.entries).map { context ->
                val cases = extraction.cases.indices.filter {
                    extraction.cases[it].horizonMinutes == horizon && (context == null || extraction.cases[it].context == context)
                }
                val predicted = cases.mapNotNull { index -> stated[index]?.let { extraction.cases[index] to it } }
                BenchRow(context, horizon, predicted.size, cases.size - predicted.size, if (predicted.isEmpty()) null else BenchErrors(
                    candidateMae = predicted.sumOf { (case, p) -> kotlin.math.abs(p - case.actualMgDl) } / predicted.size,
                    persistenceMae = predicted.sumOf { (case, _) -> kotlin.math.abs(case.anchor.mgDl - case.actualMgDl).toDouble() } /
                        predicted.size,
                    candidateBias = predicted.sumOf { (case, p) -> p - case.actualMgDl } / predicted.size,
                    lows = BenchLows(
                        announced = predicted.count { (_, p) -> p < low },
                        announcedNotHappened = predicted.count { (case, p) -> p < low && case.actualMgDl >= low },
                        happened = predicted.count { (case, _) -> case.actualMgDl < low },
                        happenedNotAnnounced = predicted.count { (case, p) -> case.actualMgDl < low && p >= low },
                    ),
                ))
            }
        }
        return result(BenchOutcome.Measured(rows, period(extraction.cases), extraction.exclusions))
    }

    private class Case(val anchor: GlucoseSample, val context: OutcomeContext, val horizonMinutes: Int, val actualMgDl: Int)

    private class Extraction(val cases: List<Case>, val exclusions: OutcomeExclusions)

    private fun period(cases: List<Case>): OutcomePeriod? =
        if (cases.isEmpty()) null else OutcomePeriod(cases.minOf { it.anchor.atEpochMs }, cases.maxOf { it.anchor.atEpochMs })

    internal sealed interface ContextAt {
        data class Known(val context: OutcomeContext) : ContextAt
        data class Unknown(val cause: String) : ContextAt
    }

    /** A log as the context needs it: sorted instants and since when it vouches, or why it is unknown. */
    internal class Events(log: Input<EventLog>) {
        private val provided = (log as? Input.Provided)?.value
        private val sorted: LongArray = provided?.eventsAtEpochMs.orEmpty().sorted().toLongArray()
        private val unavailable: String? = (log as? Input.Unavailable)?.cause

        fun covers(fromEpochMs: Long): Boolean = provided != null && provided.coveredFromEpochMs <= fromEpochMs

        fun cause(): String = unavailable ?: GlucoseOutcomeCauses.CONTEXT_HISTORY_SHORT

        /** Whether an event lies in [fromEpochMs]..[toEpochMs], both inclusive. */
        fun any(fromEpochMs: Long, toEpochMs: Long): Boolean {
            val index = lowerBound(sorted, fromEpochMs)
            return index < sorted.size && sorted[index] <= toEpochMs
        }
    }

    /**
     * An event seen in the last 15 minutes settles the context whatever else is unknown. The other two need both logs
     * to vouch for the stretch they rule out: an unknown stretch is never read as «no events».
     */
    internal fun contextAt(at: Long, doses: Events, meals: Events): ContextAt {
        val recent = at - GlucoseOutcomeRules.JUST_AFTER_EVENT_MS
        val window = at - GlucoseOutcomeRules.EVENT_WINDOW_MS
        if (doses.any(recent, at) || meals.any(recent, at)) return ContextAt.Known(OutcomeContext.JUST_AFTER_EVENT)
        listOf(doses, meals).firstOrNull { !it.covers(recent) }?.let { return ContextAt.Unknown(it.cause()) }
        if (doses.any(window, at) || meals.any(window, at)) return ContextAt.Known(OutcomeContext.EVENT_WITHIN_3H)
        listOf(doses, meals).firstOrNull { !it.covers(window) }?.let { return ContextAt.Unknown(it.cause()) }
        return ContextAt.Known(OutcomeContext.QUIET)
    }

    private fun extract(records: OutcomeRecords, all: List<GlucoseSample>, horizons: List<Int>, afterEpochMs: Long?): Extraction {
        val past = all.filter { it.atEpochMs <= records.nowEpochMs }
        val perInstant = past.groupingBy { it.atEpochMs }.eachCount()
        val samples = past.filter { perInstant.getValue(it.atEpochMs) == 1 }.sortedBy { it.atEpochMs }
        val times = LongArray(samples.size) { samples[it].atEpochMs }
        val doses = Events(records.doses)
        val meals = Events(records.meals)
        val cases = ArrayList<Case>()
        var withoutContext = 0
        var insideSeed = 0
        var missing = 0
        for (anchor in samples) {
            if (afterEpochMs != null && anchor.atEpochMs <= afterEpochMs) { insideSeed++; continue }
            val context = when (val c = contextAt(anchor.atEpochMs, doses, meals)) {
                is ContextAt.Unknown -> { withoutContext++; continue }
                is ContextAt.Known -> c.context
            }
            for (horizon in horizons) {
                val match = nearest(times, anchor.atEpochMs + horizon * 60_000L)
                if (match < 0) missing++ else cases += Case(anchor, context, horizon, samples[match].mgDl)
            }
        }
        return Extraction(cases, OutcomeExclusions(all.size - past.size, past.size - samples.size, withoutContext,
            insideSeed, missing))
    }

    /** First index whose value is at least [value]. */
    private fun lowerBound(sorted: LongArray, value: Long): Int {
        var low = 0
        var high = sorted.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (sorted[middle] < value) low = middle + 1 else high = middle
        }
        return low
    }

    /** Index of the reading nearest to [target] within the tolerance, the earlier one on a tie; -1 when there is none. */
    internal fun nearest(times: LongArray, target: Long): Int {
        val after = lowerBound(times, target)
        val before = after - 1
        val afterGap = if (after < times.size) times[after] - target else Long.MAX_VALUE
        val beforeGap = if (before >= 0) target - times[before] else Long.MAX_VALUE
        val best = if (beforeGap <= afterGap) before else after
        return if (minOf(beforeGap, afterGap) <= GlucoseOutcomeRules.MATCH_TOLERANCE_MS) best else -1
    }

    /** Percentile [percent] of [sorted], linear between the two nearest ranks (as PostgreSQL's `percentile_cont`). */
    private fun percentile(sorted: List<Int>, percent: Int): Double {
        val position = percent / 100.0 * (sorted.size - 1)
        val below = position.toInt()
        val above = minOf(below + 1, sorted.size - 1)
        return sorted[below] + (position - below) * (sorted[above] - sorted[below])
    }

    private fun fingerprint(records: OutcomeRecords, samples: List<GlucoseSample>, seed: OutcomeSeed?): String {
        fun log(input: Input<EventLog>) = when (input) {
            is Input.Unavailable -> "unavailable:${input.cause}"
            is Input.Provided -> "${input.value.coveredFromEpochMs}:${input.value.eventsAtEpochMs.sorted().joinToString(",")}"
        }
        val text = buildString {
            append(GlucoseOutcomeRules.ID).append('\n').append(records.nowEpochMs).append('\n')
            samples.sortedWith(compareBy({ it.atEpochMs }, { it.mgDl })).forEach {
                append(it.atEpochMs).append('=').append(it.mgDl).append(';')
            }
            append('\n').append(log(records.doses)).append('\n').append(log(records.meals)).append('\n')
            if (seed == null) append("seed:none") else {
                append("seed:").append(seed.origin).append('|').append(seed.sourceId).append('|')
                    .append(seed.periodFromEpochMs).append('|').append(seed.periodToEpochMs).append('|')
                seed.buckets.sortedWith(compareBy({ it.context.ordinal }, { it.horizonMinutes }, { it.deltaMgDl })).forEach {
                    append(it.context.code).append(',').append(it.horizonMinutes).append(',').append(it.deltaMgDl).append(',')
                        .append(it.cases).append(';')
                }
            }
        }
        return EngineSha256.hex(text.encodeToByteArray())
    }
}
