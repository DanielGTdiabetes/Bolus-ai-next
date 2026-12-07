package org.bolusai.engine.forecast

import org.bolusai.engine.EngineIdentity
import org.bolusai.engine.candidate.EngineSha256
import org.bolusai.engine.candidate.Input
import kotlin.math.abs

/**
 * Where glucose is heading, fitted to the stored readings of this device (ADR 0076). For each horizon the change of
 * glucose is a least-squares line of three things a reading already knows: the glucose of now and how much it changed
 * in the last 15 and 30 minutes. It is the model the measurement of 2026-12-05 found to beat «glucose stays as it is»
 * at 30, 60 and 120 minutes (`docs/audit/legacy-forecast-candidates-2026-12-05-e48c4ab8.md`, model B). Its
 * coefficients are descriptive statistics of the readings, never a clinical parameter: no dose, no meal, no
 * sensitivity and no ratio enters it, it cannot simulate a bolus and it does not announce lows. Informative only.
 *
 * Provenance of every constant:
 * - the three terms and the 15 and 30 min looks back: model B of that measurement;
 * - horizons: those of the band (owner decision 5 of `docs/FORECAST_CHART_PLAN.md`, 2 h);
 * - [GlucoseTrendRules.FIT_WINDOW_MS], 90 days: the measurement fitted 88 days and measured the 30 that followed; a
 *   moving window also lets the usual level follow the readings, which the measurement saw drift;
 * - [GlucoseTrendRules.MIN_CASES], one week of readings every five minutes: a statistical floor for four
 *   coefficients, not a clinical limit (ADR 0076), below which nothing is stated;
 * - percentiles 10 and 90 of the margin and at least 20 cases for the margin of one context: owner decisions 3 and 4;
 * - [GlucoseTrendRules.HOLDOUT_PERCENT]: technical, the share of the fitted span the bench keeps apart to measure on
 *   readings the fit did not see.
 */
public object GlucoseTrendRules {
    public const val ID: String = "glucose-trend-v1"
    public const val VALIDATION: String = "pending"

    public val HORIZONS_MINUTES: List<Int> = GlucoseOutcomeRules.BAND_HORIZONS_MINUTES

    public const val SHORT_LOOK_BACK_MS: Long = 15L * 60_000L
    public const val LONG_LOOK_BACK_MS: Long = 30L * 60_000L
    public const val FIT_WINDOW_MS: Long = 90L * 24L * 3_600_000L
    public const val MIN_CASES: Int = 7 * 288
    public const val MIN_CONTEXT_CASES: Int = GlucoseOutcomeRules.MIN_CASES
    public const val HOLDOUT_PERCENT: Int = 25
}

/** Stable causes of this file. Causes of an unavailable input pass through unchanged. */
public object GlucoseTrendCauses {
    /** The readings of the window do not vary enough to tell the three terms apart: no line is fitted. */
    public const val FIT_DEGENERATE: String = "trend.fit.readings_do_not_vary"

    /** No stored reading 15 or 30 minutes before the current one: a gap is never filled. */
    public const val EARLIER_READING_MISSING: String = "trend.current.earlier_reading_missing"
}

/** Percentiles 10 and 90, in mg/dL, of what glucose really did minus what the line stated, over [cases] cases. */
public data class TrendMargin(public val cases: Int, public val lowMgDl: Double, public val highMgDl: Double)

/**
 * The fitted line of one horizon: change of glucose in mg/dL =
 * [intercept] + [level] x glucose now + [shortChange] x change of the last 15 min + [longChange] x change of the last
 * 30 min. [margin] is over every case; [marginByContext] only holds the contexts with enough cases of their own.
 */
public data class TrendHorizon(
    public val horizonMinutes: Int,
    public val cases: Int,
    public val intercept: Double,
    public val level: Double,
    public val shortChange: Double,
    public val longChange: Double,
    public val margin: TrendMargin,
    public val marginByContext: Map<OutcomeContext, TrendMargin>,
) {
    /** The glucose stated for a reading of [mgDl] that was [shortAgoMgDl] 15 min and [longAgoMgDl] 30 min before. */
    public fun stateMgDl(mgDl: Int, shortAgoMgDl: Int, longAgoMgDl: Int): Double =
        mgDl + intercept + level * mgDl + shortChange * (mgDl - shortAgoMgDl) + longChange * (mgDl - longAgoMgDl)
}

/** What was left out of the fit and why, counted, never silently dropped. */
public data class TrendExclusions(
    /** Readings measured after the calculation instant. */
    public val futureSamples: Int,
    /** Readings that share their instant with another one: none of them is used. */
    public val duplicateSamples: Int,
    /** Readings older than the window of the fit. */
    public val beforeWindow: Int,
    /** Anchors without a stored reading 15 or 30 minutes before. */
    public val anchorsWithoutEarlierReadings: Int,
    /** Horizons of an anchor without a reading within the tolerance: a gap, never filled. */
    public val outcomesMissing: Int,
)

public sealed interface TrendFit {
    public data class Fitted(
        public val engineVersion: String,
        public val ruleSetId: String,
        public val calculationAtEpochMs: Long,
        /** One per horizon of [GlucoseTrendRules.HORIZONS_MINUTES], in that order. */
        public val horizons: List<TrendHorizon>,
        /** First and last anchor of the fit. */
        public val period: OutcomePeriod,
        public val exclusions: TrendExclusions,
        public val inputFingerprintSha256: String,
    ) : TrendFit {
        public val usableForTreatment: Boolean get() = false

        public fun of(horizonMinutes: Int): TrendHorizon = horizons.first { it.horizonMinutes == horizonMinutes }
    }

    /** Some horizon has fewer cases than [GlucoseTrendRules.MIN_CASES]: nothing is fitted. Counts of that horizon. */
    public data class TooFewCases(public val cases: Int, public val missing: Int) : TrendFit

    public data class Blocked(public val causes: List<String>) : TrendFit {
        init { require(causes.isNotEmpty()) { "engine.blocked_without_cause" } }
    }
}

/** What the line needs at its instant. [current] is provided only for a reading that is current under the approved validity. */
public data class TrendRequest(
    public val nowEpochMs: Long,
    public val current: Input<GlucoseSample>,
    public val samples: Input<List<GlucoseSample>>,
    public val doses: Input<EventLog>,
    public val meals: Input<EventLog>,
)

public sealed interface TrendOutcome {
    /**
     * The line from [start], the current reading at its own instant, to the last horizon; each point carries the
     * stated glucose as its median and the margin around it. [marginContext] is the context whose own margin was
     * used, or null when the margin is the one of every case: then [context] is the context of now when it is known
     * (it has too few cases of its own) and [contextCause] why it is not. Nothing is rounded or clamped;
     * [outOfScale] says some value leaves the scale, where the drawing cuts it and says so.
     *
     * ADR 0093: [mealPath] is the path of the last meal added to every point, or null; then [mealPathCause] is the
     * stable cause it was not added. Both are null when the line was asked without the meal path.
     */
    public data class Drawn(
        public val start: GlucoseSample,
        public val points: List<BandPoint>,
        public val cases: Int,
        public val period: OutcomePeriod,
        public val marginContext: OutcomeContext?,
        public val context: OutcomeContext?,
        public val contextCause: String?,
        public val outOfScale: Boolean,
        public val mealPath: MealPathApplied? = null,
        public val mealPathCause: String? = null,
    ) : TrendOutcome

    public data class TooFewCases(public val cases: Int, public val missing: Int) : TrendOutcome

    /** Stable causes, never a value: without current glucose, its earlier readings or a fit there is no line. */
    public data class Blocked(public val causes: List<String>) : TrendOutcome {
        init { require(causes.isNotEmpty()) { "engine.blocked_without_cause" } }
    }
}

public data class GlucoseTrendLine(
    public val engineVersion: String,
    public val ruleSetId: String,
    public val calculationAtEpochMs: Long,
    public val outcome: TrendOutcome,
    /** Fingerprint of the fit the line was read from; null when there was none. */
    public val fitFingerprintSha256: String?,
) {
    public val usableForTreatment: Boolean get() = false
}

/** Single implementation of the fit, the line and its bench candidate. Pure and deterministic. */
public object GlucoseTrend {
    /** Identifier of the candidate of [holdout] in the bench. */
    public const val HOLDOUT_ID: String = "trend_holdout"

    /** The fit over the readings of the last [GlucoseTrendRules.FIT_WINDOW_MS] before the instant of [records]. */
    public fun fit(records: OutcomeRecords): TrendFit {
        val all = when (val s = records.samples) {
            is Input.Unavailable -> return TrendFit.Blocked(listOf(s.cause))
            is Input.Provided -> s.value
        }
        val readings = Readings(all, records.nowEpochMs)
        val from = records.nowEpochMs - GlucoseTrendRules.FIT_WINDOW_MS
        val gathered = gather(readings, from, records.nowEpochMs, GlucoseOutcomes.Events(records.doses),
            GlucoseOutcomes.Events(records.meals))
        val fewest = gathered.byHorizon.minBy { it.size }
        if (fewest.size < GlucoseTrendRules.MIN_CASES) {
            return TrendFit.TooFewCases(fewest.size, GlucoseTrendRules.MIN_CASES - fewest.size)
        }
        val horizons = GlucoseTrendRules.HORIZONS_MINUTES.mapIndexed { index, horizon ->
            val cases = gathered.byHorizon[index]
            val line = solve(cases) ?: return TrendFit.Blocked(listOf(GlucoseTrendCauses.FIT_DEGENERATE))
            val residuals = cases.map { it.changeMgDl - line.change(it.anchor) }
            TrendHorizon(
                horizonMinutes = horizon,
                cases = cases.size,
                intercept = line.intercept,
                level = line.level,
                shortChange = line.shortChange,
                longChange = line.longChange,
                margin = margin(residuals),
                marginByContext = OutcomeContext.entries.mapNotNull { context ->
                    val own = cases.indices.filter { cases[it].anchor.context == context }.map { residuals[it] }
                    if (own.size < GlucoseTrendRules.MIN_CONTEXT_CASES) null else context to margin(own)
                }.toMap(),
            )
        }
        val anchors = gathered.byHorizon.flatMap { cases -> cases.map { it.anchor.atEpochMs } }
        return TrendFit.Fitted(EngineIdentity.VERSION, GlucoseTrendRules.ID, records.nowEpochMs, horizons,
            OutcomePeriod(anchors.min(), anchors.max()),
            TrendExclusions(readings.future, readings.duplicates, readings.samples.count { it.atEpochMs < from },
                gathered.withoutEarlier, gathered.missing),
            fingerprint(records, readings, from))
    }

    /**
     * The line from the current glucose. Blocks on anything unknown; a gap in the earlier readings is never filled.
     * ADR 0093: with [mealPath], the path of the last meal is added to every horizon when it applies to all of them;
     * otherwise the line is exactly the one without it and [TrendOutcome.Drawn.mealPathCause] says why.
     */
    public fun line(fit: TrendFit, request: TrendRequest, mealPath: MealPathInput? = null): GlucoseTrendLine {
        val fitted = fit as? TrendFit.Fitted
        fun result(outcome: TrendOutcome) = GlucoseTrendLine(EngineIdentity.VERSION, GlucoseTrendRules.ID,
            request.nowEpochMs, outcome, fitted?.inputFingerprintSha256)
        val current = when (val c = request.current) {
            is Input.Unavailable -> return result(TrendOutcome.Blocked(listOf(c.cause)))
            is Input.Provided -> c.value
        }
        if (current.atEpochMs > request.nowEpochMs) {
            return result(TrendOutcome.Blocked(listOf(GlucoseOutcomeCauses.CURRENT_AFTER_NOW)))
        }
        when (fit) {
            is TrendFit.Blocked -> return result(TrendOutcome.Blocked(fit.causes))
            is TrendFit.TooFewCases -> return result(TrendOutcome.TooFewCases(fit.cases, fit.missing))
            is TrendFit.Fitted -> Unit
        }
        val all = when (val s = request.samples) {
            is Input.Unavailable -> return result(TrendOutcome.Blocked(listOf(s.cause)))
            is Input.Provided -> s.value
        }
        val earlier = Readings(all, request.nowEpochMs).earlier(current.atEpochMs)
            ?: return result(TrendOutcome.Blocked(listOf(GlucoseTrendCauses.EARLIER_READING_MISSING)))
        val at = GlucoseOutcomes.contextAt(request.nowEpochMs, GlucoseOutcomes.Events(request.doses),
            GlucoseOutcomes.Events(request.meals))
        val context = (at as? GlucoseOutcomes.ContextAt.Known)?.context
        val horizons = checkNotNull(fitted).horizons
        // The margin of the context only when every horizon has it: a line never mixes two kinds of margin.
        val marginContext = context?.takeIf { c -> horizons.all { c in it.marginByContext } }
        // ADR 0093: the same amount the path adds to the stated value moves its margin with it.
        val path = mealPath?.let { MealPath.on(horizons, it, current.atEpochMs) }
        val added = (path as? MealPath.On.Applied)?.addedMgDl
        val points = horizons.mapIndexed { index, h ->
            val line = h.stateMgDl(current.mgDl, earlier.first, earlier.second)
            val stated = if (added == null) line else line + added[index]
            val margin = marginContext?.let { c -> h.marginByContext.getValue(c) } ?: h.margin
            BandPoint(h.horizonMinutes, current.atEpochMs + h.horizonMinutes * 60_000L, stated + margin.lowMgDl, stated,
                stated + margin.highMgDl)
        }
        val scale = GlucoseOutcomeRules.SCALE_MIN_MG_DL.toDouble()..GlucoseOutcomeRules.SCALE_MAX_MG_DL.toDouble()
        return result(TrendOutcome.Drawn(
            start = current,
            points = points,
            cases = horizons.minOf { it.cases },
            period = fitted.period,
            marginContext = marginContext,
            context = context,
            contextCause = (at as? GlucoseOutcomes.ContextAt.Unknown)?.cause,
            outOfScale = current.mgDl.toDouble() !in scale ||
                points.any { it.lowMgDl !in scale || it.medianMgDl !in scale || it.highMgDl !in scale },
            mealPath = (path as? MealPath.On.Applied)?.applied,
            mealPathCause = (path as? MealPath.On.NotApplied)?.cause,
        ))
    }

    /**
     * The line as a candidate of the bench, measured on readings its fit did not see: it is fitted with the cases
     * whose outcome falls in the older part of the window and states nothing for an anchor up to that instant, for an
     * anchor without earlier readings, or for a horizon whose older part has too few cases or cannot be fitted.
     */
    public fun holdout(records: OutcomeRecords): ForecastCandidate {
        val parts = holdoutParts(records.nowEpochMs, records.samples) ?: return ForecastCandidate(HOLDOUT_ID) { _, _ -> null }
        return ForecastCandidate(HOLDOUT_ID) { anchor, horizon -> parts.state(anchor.sample, horizon) }
    }

    /**
     * What the bench candidates of the line share (ADR 0076, ADR 0093): the readings, the instant that splits the older
     * part of the window from the newest quarter and the line of each horizon fitted on the older part. Null without
     * readings in the window.
     */
    internal class HoldoutParts(val readings: Readings, val fromEpochMs: Long, val splitEpochMs: Long, val lines: Map<Int, Line>) {
        /** The plain line at [horizonMinutes] from [sample], or null where the plain candidate states nothing. */
        fun state(sample: GlucoseSample, horizonMinutes: Int): Double? {
            val line = lines[horizonMinutes] ?: return null
            if (sample.atEpochMs <= splitEpochMs) return null
            val earlier = readings.earlier(sample.atEpochMs) ?: return null
            val mgDl = sample.mgDl
            return mgDl + line.intercept + line.level * mgDl + line.shortChange * (mgDl - earlier.first) +
                line.longChange * (mgDl - earlier.second)
        }
    }

    internal fun holdoutParts(nowEpochMs: Long, samples: Input<List<GlucoseSample>>): HoldoutParts? {
        val all = (samples as? Input.Provided)?.value ?: return null
        val readings = Readings(all, nowEpochMs)
        val from = nowEpochMs - GlucoseTrendRules.FIT_WINDOW_MS
        val first = readings.samples.firstOrNull { it.atEpochMs >= from }?.atEpochMs ?: return null
        val split = nowEpochMs - (nowEpochMs - first) * GlucoseTrendRules.HOLDOUT_PERCENT / 100
        val none = GlucoseOutcomes.Events(Input.Unavailable("trend.holdout.context_not_needed"))
        val gathered = gather(readings, from, split, none, none)
        val lines = GlucoseTrendRules.HORIZONS_MINUTES.mapIndexedNotNull { index, horizon ->
            gathered.byHorizon[index].takeIf { it.size >= GlucoseTrendRules.MIN_CASES }?.let(::solve)?.let { horizon to it }
        }.toMap()
        return HoldoutParts(readings, from, split, lines)
    }

    /** The readings up to an instant, one per instant and in order, with what was set aside counted. */
    internal class Readings(all: List<GlucoseSample>, nowEpochMs: Long) {
        val samples: List<GlucoseSample>
        val times: LongArray
        val future: Int
        val duplicates: Int

        init {
            val past = all.filter { it.atEpochMs <= nowEpochMs }
            val perInstant = past.groupingBy { it.atEpochMs }.eachCount()
            samples = past.filter { perInstant.getValue(it.atEpochMs) == 1 }.sortedBy { it.atEpochMs }
            times = LongArray(samples.size) { samples[it].atEpochMs }
            future = all.size - past.size
            duplicates = past.size - samples.size
        }

        /** The readings 15 and 30 minutes before [atEpochMs], or null when either is missing. */
        fun earlier(atEpochMs: Long): Pair<Int, Int>? {
            val short = GlucoseOutcomes.nearest(times, atEpochMs - GlucoseTrendRules.SHORT_LOOK_BACK_MS)
            val long = GlucoseOutcomes.nearest(times, atEpochMs - GlucoseTrendRules.LONG_LOOK_BACK_MS)
            return if (short < 0 || long < 0) null else samples[short].mgDl to samples[long].mgDl
        }
    }

    /** An anchor with its three terms; [context] is null when the logs cannot tell it. */
    internal class Anchor(val atEpochMs: Long, val level: Double, val shortChange: Double, val longChange: Double,
                         val context: OutcomeContext?)

    private class Case(val anchor: Anchor, val changeMgDl: Double)

    private class Gathered(val byHorizon: List<List<Case>>, val withoutEarlier: Int, val missing: Int)

    /** The cases of the anchors from [fromEpochMs] on whose horizon falls at [untilEpochMs] at the latest. */
    private fun gather(readings: Readings, fromEpochMs: Long, untilEpochMs: Long, doses: GlucoseOutcomes.Events,
                       meals: GlucoseOutcomes.Events): Gathered {
        val byHorizon = GlucoseTrendRules.HORIZONS_MINUTES.map { ArrayList<Case>() }
        var withoutEarlier = 0
        var missing = 0
        for (sample in readings.samples) {
            if (sample.atEpochMs < fromEpochMs) continue
            val earlier = readings.earlier(sample.atEpochMs)
            if (earlier == null) { withoutEarlier++; continue }
            val anchor = Anchor(sample.atEpochMs, sample.mgDl.toDouble(), (sample.mgDl - earlier.first).toDouble(),
                (sample.mgDl - earlier.second).toDouble(),
                (GlucoseOutcomes.contextAt(sample.atEpochMs, doses, meals) as? GlucoseOutcomes.ContextAt.Known)?.context)
            GlucoseTrendRules.HORIZONS_MINUTES.forEachIndexed { index, horizon ->
                val target = sample.atEpochMs + horizon * 60_000L
                if (target > untilEpochMs) return@forEachIndexed
                val match = GlucoseOutcomes.nearest(readings.times, target)
                if (match < 0) missing++ else byHorizon[index] += Case(anchor, (readings.samples[match].mgDl - sample.mgDl).toDouble())
            }
        }
        return Gathered(byHorizon, withoutEarlier, missing)
    }

    internal class Line(val intercept: Double, val level: Double, val shortChange: Double, val longChange: Double) {
        fun change(anchor: Anchor): Double =
            intercept + level * anchor.level + shortChange * anchor.shortChange + longChange * anchor.longChange
    }

    /**
     * Least squares of the change on the three terms, by the normal equations of the centred variables solved with
     * partial pivoting. Null when the terms do not vary enough to be told apart.
     */
    private fun solve(cases: List<Case>): Line? {
        if (cases.isEmpty()) return null
        val n = cases.size
        val means = DoubleArray(4)
        for (case in cases) {
            means[0] += case.anchor.level; means[1] += case.anchor.shortChange; means[2] += case.anchor.longChange
            means[3] += case.changeMgDl
        }
        for (i in 0..3) means[i] /= n
        // Rows 0..2 hold the covariances of the terms; column 3, their covariance with the change.
        val m = Array(3) { DoubleArray(4) }
        val x = DoubleArray(4)
        for (case in cases) {
            x[0] = case.anchor.level - means[0]; x[1] = case.anchor.shortChange - means[1]
            x[2] = case.anchor.longChange - means[2]; x[3] = case.changeMgDl - means[3]
            for (i in 0..2) for (j in 0..3) m[i][j] += x[i] * x[j] / n
        }
        for (column in 0..2) {
            val pivot = (column..2).maxBy { abs(m[it][column]) }
            if (abs(m[pivot][column]) < DEGENERATE_BELOW) return null
            val swap = m[column]; m[column] = m[pivot]; m[pivot] = swap
            for (row in 0..2) {
                if (row == column) continue
                val factor = m[row][column] / m[column][column]
                for (k in column..3) m[row][k] -= factor * m[column][k]
            }
        }
        val b = DoubleArray(3) { m[it][3] / m[it][it] }
        return Line(means[3] - b[0] * means[0] - b[1] * means[1] - b[2] * means[2], b[0], b[1], b[2])
    }

    /** Technical: a pivot of the covariances, in (mg/dL) squared, below which the terms count as not varying. */
    private const val DEGENERATE_BELOW: Double = 1e-9

    private fun margin(residuals: List<Double>): TrendMargin {
        val sorted = residuals.sorted()
        return TrendMargin(sorted.size, percentile(sorted, GlucoseOutcomeRules.LOW_PERCENTILE),
            percentile(sorted, GlucoseOutcomeRules.HIGH_PERCENTILE))
    }

    /** Percentile [percent] of [sorted], linear between the two nearest ranks (as PostgreSQL's `percentile_cont`). */
    private fun percentile(sorted: List<Double>, percent: Int): Double {
        val position = percent / 100.0 * (sorted.size - 1)
        val below = position.toInt()
        val above = minOf(below + 1, sorted.size - 1)
        return sorted[below] + (position - below) * (sorted[above] - sorted[below])
    }

    private fun fingerprint(records: OutcomeRecords, readings: Readings, fromEpochMs: Long): String {
        fun log(input: Input<EventLog>) = when (input) {
            is Input.Unavailable -> "unavailable:${input.cause}"
            is Input.Provided -> "${input.value.coveredFromEpochMs}:${input.value.eventsAtEpochMs.sorted().joinToString(",")}"
        }
        val text = buildString {
            append(GlucoseTrendRules.ID).append('\n').append(records.nowEpochMs).append('\n')
            // The readings the fit can reach: the window and the look back of its first anchor.
            readings.samples.forEach {
                if (it.atEpochMs >= fromEpochMs - GlucoseTrendRules.LONG_LOOK_BACK_MS - GlucoseOutcomeRules.MATCH_TOLERANCE_MS) {
                    append(it.atEpochMs).append('=').append(it.mgDl).append(';')
                }
            }
            append('\n').append(log(records.doses)).append('\n').append(log(records.meals))
        }
        return EngineSha256.hex(text.encodeToByteArray())
    }
}
