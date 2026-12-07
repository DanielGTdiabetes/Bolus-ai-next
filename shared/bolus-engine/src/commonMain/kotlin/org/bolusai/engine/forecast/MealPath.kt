package org.bolusai.engine.forecast

import org.bolusai.engine.EngineIdentity
import org.bolusai.engine.candidate.EngineSha256
import org.bolusai.engine.candidate.Input

/**
 * The path of a meal on the trend line (ADR 0093). The line of ADR 0076 never shows the rise or the fall after a meal;
 * after a logged meal with known carbohydrates this adds to it what, on average, glucose departed from that same line
 * in the same meal slot and the same stretch after the meal, moved up or down by the carbohydrates of that meal against
 * the usual ones of that slot and stretch. It is descriptive statistics of the stored readings and of the meal log,
 * computed against the line this phone fitted: no coefficient is copied from anywhere, no dose, fat or protein enters
 * it, it cannot simulate a bolus and it does not announce lows. Informative only.
 *
 * Provenance of every constant (`docs/audit/legacy-meal-response-2026-12-07-e48c4ab8.md`, §7 and §9):
 * - the meal slots by the local hour of the meal, 05-11 breakfast, 11-17 lunch and the rest dinner: the groups of that
 *   measurement. They are statistical groups, not clinical periods, and nothing is dosed by them;
 * - stretches of [MealPathRules.STRETCH_MINUTES] after the meal up to [MealPathRules.WINDOW_MINUTES]: the groups of the
 *   measurement (k = 0..5); a meal three hours ago or more is no recent meal;
 * - the carbohydrates slope per stretch and horizon pooled over the slots: §9.2, where it changes sign with the stretch
 *   and pooled over the stretches it cancels;
 * - at least [MealPathRules.MIN_MEALS] meals in a cell: owner decision 4 of `docs/FORECAST_CHART_PLAN.md`;
 * - horizons and fit window: those of the trend line ([GlucoseTrendRules]).
 */
public object MealPathRules {
    public const val ID: String = "meal-path-v1"
    public const val VALIDATION: String = "pending"

    public val HORIZONS_MINUTES: List<Int> = GlucoseTrendRules.HORIZONS_MINUTES

    public const val STRETCH_MINUTES: Int = 30
    public const val WINDOW_MINUTES: Int = 180
    public val SINCE_MINUTES: List<Int> = (0 until WINDOW_MINUTES step STRETCH_MINUTES).toList()

    public const val BREAKFAST_FROM_HOUR: Int = 5
    public const val LUNCH_FROM_HOUR: Int = 11
    public const val DINNER_FROM_HOUR: Int = 17

    public const val MIN_MEALS: Int = GlucoseOutcomeRules.MIN_CASES
    public const val FIT_WINDOW_MS: Long = GlucoseTrendRules.FIT_WINDOW_MS

    /**
     * Technical: the within-cell variance of the carbohydrates, in grams squared, at or below which they count as not
     * varying, so that no slope is computed from rounding noise.
     */
    public const val CARBS_DO_NOT_VARY_AT_OR_BELOW: Double = 1e-9

    internal const val STRETCH_MS: Long = STRETCH_MINUTES * 60_000L
    internal const val WINDOW_MS: Long = WINDOW_MINUTES * 60_000L
}

/** Stable causes of this file. Causes of an unavailable input pass through unchanged. */
public object MealPathCauses {
    /** No logged meal in the three hours before: the line is the one of ADR 0076. */
    public const val NO_RECENT_MEAL: String = "meal_path.no_recent_meal"

    /** The last meal has carbohydrates that cannot be read: never the usual ones, never 0 g. */
    public const val MEAL_CARBS_UNKNOWN: String = "meal_path.meal_carbs_unknown"

    /** The last meal was noted with 0 g of carbohydrates: the cells only hold meals with carbohydrates. */
    public const val MEAL_WITHOUT_CARBS: String = "meal_path.meal_without_carbs"

    /** Two meals noted at the same instant: which one is the last is not known. */
    public const val MEALS_AT_SAME_INSTANT: String = "meal_path.meals_at_same_instant"

    /** The meal log started less than three hours before: whether a meal is missing in between is not known. */
    public const val MEAL_LOG_SHORT: String = "meal_path.meal_log_shorter_than_window"

    /** The local hour given for the meal is not an hour of the day. */
    public const val LOCAL_HOUR_INVALID: String = "meal_path.local_hour_invalid"

    /** Some horizon of the slot and stretch of the meal has fewer than [MealPathRules.MIN_MEALS] meals. */
    public const val TOO_FEW_MEALS: String = "meal_path.too_few_meals"

    /** The carbohydrates of the meals of that stretch do not vary: no slope is measured, never a slope of 0. */
    public const val CARBS_DO_NOT_VARY: String = "meal_path.carbs_do_not_vary"
}

/** The slot of a meal by its local hour, a statistical group of the measurement (see [MealPathRules]). */
public enum class MealSlot(public val code: String) {
    BREAKFAST("breakfast"),
    LUNCH("lunch"),
    DINNER("dinner"),
    ;

    public companion object {
        public fun fromCode(code: String): MealSlot? = entries.firstOrNull { it.code == code }

        /** The slot of a meal eaten at the local [hour], 0 to 23; null for anything else. */
        public fun ofLocalHour(hour: Int): MealSlot? = when (hour) {
            in MealPathRules.BREAKFAST_FROM_HOUR until MealPathRules.LUNCH_FROM_HOUR -> BREAKFAST
            in MealPathRules.LUNCH_FROM_HOUR until MealPathRules.DINNER_FROM_HOUR -> LUNCH
            in 0..23 -> DINNER
            else -> null
        }
    }
}

/** A meal in force of the local log: its instant and its carbohydrates in grams, or null when they cannot be read. */
public data class MealCarbs(public val eatenAtEpochMs: Long, public val carbsGrams: Double?) {
    init {
        require(carbsGrams == null || (carbsGrams.isFinite() && carbsGrams >= 0.0)) { "engine.meal_path.invalid_carbs" }
    }
}

/** The meals in force of a log that vouches for everything from [coveredFromEpochMs] on. Before it, nothing is known. */
public data class MealCarbsLog(public val coveredFromEpochMs: Long, public val meals: List<MealCarbs>)

/**
 * The aggregates of one slot, stretch and horizon: [meals] distinct meals, [anchors] readings, and the sums over the
 * anchors of the change at the horizon, the glucose of the anchor (mg/dL as stored), its change in the last 15 and
 * 30 minutes (as in [GlucoseTrend]) and of the grams of the anchor's last meal times each of them. Sums only.
 */
public data class MealPathCell(
    public val slot: MealSlot,
    public val sinceMinutes: Int,
    public val horizonMinutes: Int,
    public val meals: Int,
    public val anchors: Int,
    public val sumChange: Double,
    public val sumLevel: Double,
    public val sumShortChange: Double,
    public val sumLongChange: Double,
    public val sumCarbs: Double,
    public val sumCarbsSquared: Double,
    public val sumCarbsChange: Double,
    public val sumCarbsLevel: Double,
    public val sumCarbsShortChange: Double,
    public val sumCarbsLongChange: Double,
) {
    init {
        require(sinceMinutes in MealPathRules.SINCE_MINUTES && horizonMinutes in MealPathRules.HORIZONS_MINUTES) {
            "engine.meal_path.cell_key_invalid"
        }
        require(meals >= 1 && anchors >= meals) { "engine.meal_path.cell_counts_invalid" }
        require(listOf(sumChange, sumLevel, sumShortChange, sumLongChange, sumCarbs, sumCarbsSquared, sumCarbsChange,
            sumCarbsLevel, sumCarbsShortChange, sumCarbsLongChange).all { it.isFinite() } &&
            sumCarbs >= 0.0 && sumCarbsSquared >= 0.0) {
            "engine.meal_path.cell_sums_invalid"
        }
    }

    /** The usual grams of the cell: the mean over its anchors of the carbohydrates of their meal. */
    public val usualCarbsGrams: Double get() = sumCarbs / anchors

    internal val key: CellKey get() = CellKey(slot, sinceMinutes, horizonMinutes)

    internal operator fun plus(other: MealPathCell): MealPathCell = MealPathCell(slot, sinceMinutes, horizonMinutes,
        meals + other.meals, anchors + other.anchors, sumChange + other.sumChange, sumLevel + other.sumLevel,
        sumShortChange + other.sumShortChange, sumLongChange + other.sumLongChange, sumCarbs + other.sumCarbs,
        sumCarbsSquared + other.sumCarbsSquared, sumCarbsChange + other.sumCarbsChange, sumCarbsLevel + other.sumCarbsLevel,
        sumCarbsShortChange + other.sumCarbsShortChange, sumCarbsLongChange + other.sumCarbsLongChange)
}

internal data class CellKey(val slot: MealSlot, val sinceMinutes: Int, val horizonMinutes: Int)

/**
 * Cells aggregated once from another history (owner decision of 2026-12-07, «Sí, siembra»; ADR 0093). It holds no
 * reading, no meal and no treatment, only sums. Local anchors up to [periodToEpochMs] are left out so that no moment
 * counts twice.
 */
public data class MealPathSeed(
    public val origin: String,
    public val sourceId: String,
    public val periodFromEpochMs: Long,
    public val periodToEpochMs: Long,
    public val cells: List<MealPathCell>,
) {
    init {
        require(origin.isNotBlank() && sourceId.isNotBlank()) { "engine.meal_path.seed_without_origin" }
        require(periodFromEpochMs <= periodToEpochMs) { "engine.meal_path.seed_period_reversed" }
        require(cells.map { it.key }.toSet().size == cells.size) { "engine.meal_path.seed_cell_repeated" }
    }
}

public sealed interface MealPathSeedInput {
    /** Nothing was ever seeded: a fact, zero seeded meals. */
    public data object None : MealPathSeedInput

    public data class Loaded(public val seed: MealPathSeed) : MealPathSeedInput

    /** The seed store could not be read: whether local anchors would count twice is unknown, so nothing is computed. */
    public data class Unavailable(public val cause: String) : MealPathSeedInput
}

/**
 * The local records at [nowEpochMs]: the stored readings, the meal log with its carbohydrates and [localHourAt], the
 * local hour (0 to 23) of an instant in the declared time zone, resolved by the platform. Unreadable sources are
 * [Input.Unavailable], never empty.
 */
public class MealPathRecords(
    public val nowEpochMs: Long,
    public val samples: Input<List<GlucoseSample>>,
    public val meals: Input<MealCarbsLog>,
    public val localHourAt: (Long) -> Input<Int>,
)

/** What was left out and why, counted, never silently dropped. */
public data class MealPathExclusions(
    public val futureSamples: Int,
    public val duplicateSamples: Int,
    public val beforeWindow: Int,
    /** Anchors inside the period the seed already covers. */
    public val insideSeedPeriod: Int,
    /** Anchors whose last meal is three hours old or more, or that have none: they are not meal anchors. */
    public val withoutRecentMeal: Int,
    /** Anchors whose last meal cannot be told because the log started too late, or two meals share its instant. */
    public val lastMealUnknown: Int,
    public val mealCarbsUnknown: Int,
    public val mealWithoutCarbs: Int,
    /** Anchors whose meal has no known local hour, hence no slot. */
    public val slotUnknown: Int,
    /** Meal anchors without a stored reading 15 or 30 minutes before. */
    public val withoutEarlierReadings: Int,
    /** Horizons of a meal anchor without a reading within the tolerance: a gap, never filled. */
    public val outcomesMissing: Int,
)

public sealed interface MealPathStatistics {
    public data class Computed(
        public val engineVersion: String,
        public val ruleSetId: String,
        public val calculationAtEpochMs: Long,
        /** Own and seeded cells summed, by slot, stretch and horizon. */
        public val cells: List<MealPathCell>,
        /** The cells of this phone's own records only. */
        public val ownCells: List<MealPathCell>,
        /** Origin, source, period and cells of the seed; null when nothing was seeded. */
        public val seed: MealPathSeed?,
        /** Distinct meals of the own anchors. */
        public val ownMeals: Int,
        /** First and last own anchor; null without any. */
        public val ownPeriod: OutcomePeriod?,
        public val exclusions: MealPathExclusions,
        public val inputFingerprintSha256: String,
    ) : MealPathStatistics {
        public val usableForTreatment: Boolean get() = false

        public fun cell(slot: MealSlot, sinceMinutes: Int, horizonMinutes: Int): MealPathCell? =
            cells.firstOrNull { it.slot == slot && it.sinceMinutes == sinceMinutes && it.horizonMinutes == horizonMinutes }
    }

    public data class Blocked(public val causes: List<String>) : MealPathStatistics {
        init { require(causes.isNotEmpty()) { "engine.blocked_without_cause" } }
    }
}

/**
 * The path added to the line: the slot and stretch of the last meal, the meals of its cell with the fewest (own and
 * seeded), the grams of that meal and the usual grams of that cell, and what was added at each horizon of
 * [MealPathRules.HORIZONS_MINUTES], in that order. Nothing is rounded or clamped.
 */
public data class MealPathApplied(
    public val slot: MealSlot,
    public val sinceMinutes: Int,
    public val meals: Int,
    public val ownMeals: Int,
    public val seededMeals: Int,
    public val carbsGrams: Double,
    public val usualCarbsGrams: Double,
    public val addedMgDl: List<Double>,
)

/** What the line needs to add the path: the statistics, the meal log with its carbohydrates and the local hour. */
public class MealPathInput(
    public val statistics: MealPathStatistics,
    public val meals: Input<MealCarbsLog>,
    public val localHourAt: (Long) -> Input<Int>,
)

/** Single implementation of the meal path, its statistics and its bench candidate. Pure and deterministic. */
public object MealPath {
    /** Identifier of the candidate of [holdout] in the bench. */
    public const val HOLDOUT_ID: String = "trend_meal_path_holdout"

    /**
     * The cells from the local records within [MealPathRules.FIT_WINDOW_MS] and after the seeded period, plus the
     * seed's. An unreadable seed, readings or meal log block: nothing is computed from half the records.
     */
    public fun collect(records: MealPathRecords, seed: MealPathSeedInput): MealPathStatistics {
        val loaded = when (seed) {
            is MealPathSeedInput.Unavailable -> return MealPathStatistics.Blocked(listOf(seed.cause))
            is MealPathSeedInput.Loaded -> seed.seed
            MealPathSeedInput.None -> null
        }
        val all = when (val s = records.samples) {
            is Input.Unavailable -> return MealPathStatistics.Blocked(listOf(s.cause))
            is Input.Provided -> s.value
        }
        val log = when (val m = records.meals) {
            is Input.Unavailable -> return MealPathStatistics.Blocked(listOf(m.cause))
            is Input.Provided -> m.value
        }
        val readings = GlucoseTrend.Readings(all, records.nowEpochMs)
        val from = records.nowEpochMs - MealPathRules.FIT_WINDOW_MS
        val index = MealIndex(log, records.localHourAt)
        val own = gather(readings, from, records.nowEpochMs, loaded?.periodToEpochMs, index)
        val table = Table(own.cells, loaded?.cells.orEmpty())
        val exclusions = own.exclusions.copy(futureSamples = readings.future, duplicateSamples = readings.duplicates,
            beforeWindow = readings.samples.count { it.atEpochMs < from })
        return MealPathStatistics.Computed(EngineIdentity.VERSION, MealPathRules.ID, records.nowEpochMs,
            table.combined.values.sortedWith(ORDER), own.cells.values.sortedWith(ORDER), loaded, own.meals, own.period,
            exclusions, fingerprint(records.nowEpochMs, readings, from, log, index, loaded))
    }

    /**
     * The trend line with the path as a candidate of the bench (ADR 0093): the line fitted on the older part of the
     * window as [GlucoseTrend.holdout], the cells of the seed plus those of the own anchors of that older part. It
     * states nothing where the plain candidate states nothing and states the plain line where no path applies, also
     * for an anchor inside the seeded period, whose readings the seed may have seen.
     */
    public fun holdout(records: MealPathRecords, seed: MealPathSeedInput): ForecastCandidate {
        val parts = GlucoseTrend.holdoutParts(records.nowEpochMs, records.samples)
            ?: return ForecastCandidate(HOLDOUT_ID) { _, _ -> null }
        val plain = ForecastCandidate(HOLDOUT_ID) { anchor, horizon -> parts.state(anchor.sample, horizon) }
        val log = (records.meals as? Input.Provided)?.value ?: return plain
        val loaded = when (seed) {
            is MealPathSeedInput.Unavailable -> return plain
            is MealPathSeedInput.Loaded -> seed.seed
            MealPathSeedInput.None -> null
        }
        val lines = MealPathRules.HORIZONS_MINUTES.map { parts.lines[it] ?: return plain }
            .map { Coefficients(it.intercept, it.level, it.shortChange, it.longChange) }
        val index = MealIndex(log, records.localHourAt)
        val own = gather(parts.readings, parts.fromEpochMs, parts.splitEpochMs, loaded?.periodToEpochMs, index)
        val table = Table(own.cells, loaded?.cells.orEmpty())
        var memoAt = Long.MIN_VALUE
        var memo: On? = null
        return ForecastCandidate(HOLDOUT_ID) predict@{ anchor, horizon ->
            val stated = parts.state(anchor.sample, horizon) ?: return@predict null
            val at = anchor.sample.atEpochMs
            val position = MealPathRules.HORIZONS_MINUTES.indexOf(horizon)
            if (position < 0 || (loaded != null && at <= loaded.periodToEpochMs)) return@predict stated
            if (at != memoAt) {
                memoAt = at
                memo = table.on(lines, index.lastAt(at))
            }
            (memo as? On.Applied)?.let { stated + it.addedMgDl[position] } ?: stated
        }
    }

    /** What the path adds to a line, or why it adds nothing. */
    internal sealed interface On {
        class Applied(val addedMgDl: List<Double>, val applied: MealPathApplied) : On
        class NotApplied(val cause: String) : On
    }

    /** The path for the line of [horizons] from a reading at [anchorEpochMs]. Never mixes horizons with and without it. */
    internal fun on(horizons: List<TrendHorizon>, input: MealPathInput, anchorEpochMs: Long): On {
        val log = when (val m = input.meals) {
            is Input.Unavailable -> return On.NotApplied(m.cause)
            is Input.Provided -> m.value
        }
        val last = MealIndex(log, input.localHourAt).lastAt(anchorEpochMs)
        if (last !is Last.Recent) return On.NotApplied(last.cause())
        val statistics = when (val s = input.statistics) {
            is MealPathStatistics.Blocked -> return On.NotApplied(s.causes.first())
            is MealPathStatistics.Computed -> s
        }
        val lines = MealPathRules.HORIZONS_MINUTES.map { horizon ->
            val h = horizons.firstOrNull { it.horizonMinutes == horizon } ?: return On.NotApplied(MealPathCauses.TOO_FEW_MEALS)
            Coefficients(h.intercept, h.level, h.shortChange, h.longChange)
        }
        return Table(statistics.ownCells.associateBy { it.key }, statistics.seed?.cells.orEmpty()).on(lines, last)
    }

    /** One fitted line of a horizon: change = intercept + level x L + short x S + long x G. */
    private class Coefficients(val intercept: Double, val level: Double, val short: Double, val long: Double)

    /** Within-cell sums of one cell against a line: mean residual, cross product with the carbs and spread of the carbs. */
    private class Residual(cell: MealPathCell, line: Coefficients) {
        val offset: Double
        val crossProduct: Double
        val carbsSpread: Double

        init {
            val n = cell.anchors.toDouble()
            offset = (cell.sumChange - line.intercept * n - line.level * cell.sumLevel - line.short * cell.sumShortChange -
                line.long * cell.sumLongChange) / n
            crossProduct = (cell.sumCarbsChange - line.intercept * cell.sumCarbs - line.level * cell.sumCarbsLevel -
                line.short * cell.sumCarbsShortChange - line.long * cell.sumCarbsLongChange) - cell.sumCarbs * offset
            carbsSpread = cell.sumCarbsSquared - cell.sumCarbs * cell.sumCarbs / n
        }
    }

    /** The own and seeded cells, apart and summed. */
    private class Table(own: Map<CellKey, MealPathCell>, seeded: List<MealPathCell>) {
        val own: Map<CellKey, MealPathCell> = own
        val seeded: Map<CellKey, MealPathCell> = seeded.associateBy { it.key }
        val combined: Map<CellKey, MealPathCell> = (own.keys + this.seeded.keys).associateWith { key ->
            val a = own[key]
            val b = this.seeded[key]
            if (a != null && b != null) a + b else a ?: checkNotNull(b)
        }

        /**
         * The path of [last] against [lines], one per horizon of [MealPathRules.HORIZONS_MINUTES]: every horizon needs
         * its cell with enough meals and a slope of its stretch, or nothing is added.
         */
        fun on(lines: List<Coefficients>, last: Last): On {
            if (last !is Last.Recent) return On.NotApplied(last.cause())
            val cells = MealPathRules.HORIZONS_MINUTES.map { horizon ->
                combined[CellKey(last.slot, last.sinceMinutes, horizon)]?.takeIf { it.meals >= MealPathRules.MIN_MEALS }
                    ?: return On.NotApplied(MealPathCauses.TOO_FEW_MEALS)
            }
            val added = cells.mapIndexed { index, cell ->
                val line = lines[index]
                // The slope of the stretch and horizon, pooled over the slots whose cell has enough meals.
                var cross = 0.0
                var spread = 0.0
                var anchors = 0L
                MealSlot.entries.forEach { slot ->
                    val pooled = combined[CellKey(slot, cell.sinceMinutes, cell.horizonMinutes)]
                    if (pooled != null && pooled.meals >= MealPathRules.MIN_MEALS) {
                        val residual = Residual(pooled, line)
                        cross += residual.crossProduct
                        spread += residual.carbsSpread
                        anchors += pooled.anchors
                    }
                }
                if (spread / anchors <= MealPathRules.CARBS_DO_NOT_VARY_AT_OR_BELOW) return On.NotApplied(MealPathCauses.CARBS_DO_NOT_VARY)
                Residual(cell, line).offset + cross / spread * (last.carbsGrams - cell.usualCarbsGrams)
            }
            val fewest = cells.minBy { it.meals }
            return On.Applied(added, MealPathApplied(last.slot, last.sinceMinutes, fewest.meals, own[fewest.key]?.meals ?: 0,
                seeded[fewest.key]?.meals ?: 0, last.carbsGrams, fewest.usualCarbsGrams, added))
        }
    }

    /** The last meal of an instant, as far as the log can tell it. */
    private sealed interface Last {
        fun cause(): String = when (this) {
            is Recent -> error("engine.meal_path.recent_has_no_cause")
            NoneRecent -> MealPathCauses.NO_RECENT_MEAL
            LogShort -> MealPathCauses.MEAL_LOG_SHORT
            SameInstant -> MealPathCauses.MEALS_AT_SAME_INSTANT
            CarbsUnknown -> MealPathCauses.MEAL_CARBS_UNKNOWN
            WithoutCarbs -> MealPathCauses.MEAL_WITHOUT_CARBS
            is HourUnknown -> code
        }

        class Recent(val eatenAtEpochMs: Long, val carbsGrams: Double, val slot: MealSlot, val sinceMinutes: Int) : Last
        data object NoneRecent : Last
        data object LogShort : Last
        data object SameInstant : Last
        data object CarbsUnknown : Last
        data object WithoutCarbs : Last
        class HourUnknown(val code: String) : Last
    }

    /** The meals of a log in order, with the local hour of each resolved once. */
    private class MealIndex(private val log: MealCarbsLog, private val localHourAt: (Long) -> Input<Int>) {
        private val sorted = log.meals.sortedBy { it.eatenAtEpochMs }
        private val times = LongArray(sorted.size) { sorted[it].eatenAtEpochMs }
        private val hours = HashMap<Long, Input<Int>>()

        fun hourAt(atEpochMs: Long): Input<Int> = hours.getOrPut(atEpochMs) { localHourAt(atEpochMs) }

        /**
         * The latest meal at or before [atEpochMs], whatever its carbohydrates. It is known when it lies within the
         * coverage of the log (nothing noted can be missing after it); no recent meal needs the log to vouch for the
         * whole three hours. A meal three hours old or more is no recent meal.
         */
        fun lastAt(atEpochMs: Long): Last {
            val index = upperBound(times, atEpochMs) - 1
            val recentFrom = atEpochMs - MealPathRules.WINDOW_MS
            if (index < 0 || times[index] <= recentFrom || times[index] < log.coveredFromEpochMs) {
                return if (log.coveredFromEpochMs <= recentFrom) Last.NoneRecent else Last.LogShort
            }
            if (index > 0 && times[index - 1] == times[index]) return Last.SameInstant
            val meal = sorted[index]
            val carbs = meal.carbsGrams ?: return Last.CarbsUnknown
            if (carbs == 0.0) return Last.WithoutCarbs
            val slot = when (val hour = hourAt(meal.eatenAtEpochMs)) {
                is Input.Unavailable -> return Last.HourUnknown(hour.cause)
                is Input.Provided -> MealSlot.ofLocalHour(hour.value) ?: return Last.HourUnknown(MealPathCauses.LOCAL_HOUR_INVALID)
            }
            val since = ((atEpochMs - meal.eatenAtEpochMs) / MealPathRules.STRETCH_MS).toInt() * MealPathRules.STRETCH_MINUTES
            return Last.Recent(meal.eatenAtEpochMs, carbs, slot, since)
        }

        fun fingerprint(fromEpochMs: Long, nowEpochMs: Long): String = buildString {
            append(log.coveredFromEpochMs).append(':')
            sorted.forEach {
                append(it.eatenAtEpochMs).append('=').append(it.carbsGrams?.let { grams -> bits(grams) } ?: "unknown")
                // The slot follows the declared time zone: its hour is part of what the cells were computed from.
                if (it.eatenAtEpochMs in fromEpochMs - MealPathRules.WINDOW_MS..nowEpochMs) {
                    append('@').append(when (val hour = hourAt(it.eatenAtEpochMs)) {
                        is Input.Unavailable -> "unavailable:${hour.cause}"
                        is Input.Provided -> hour.value.toString()
                    })
                }
                append(',')
            }
        }
    }

    /** Running sums of one cell of the own records. */
    private class Sums(val key: CellKey) {
        val meals = HashSet<Long>()
        var anchors = 0
        val s = DoubleArray(10)

        fun add(meal: Long, change: Double, level: Double, short: Double, long: Double, carbs: Double) {
            meals += meal
            anchors++
            s[0] += change; s[1] += level; s[2] += short; s[3] += long; s[4] += carbs; s[5] += carbs * carbs
            s[6] += carbs * change; s[7] += carbs * level; s[8] += carbs * short; s[9] += carbs * long
        }

        fun cell() = MealPathCell(key.slot, key.sinceMinutes, key.horizonMinutes, meals.size, anchors, s[0], s[1], s[2], s[3],
            s[4], s[5], s[6], s[7], s[8], s[9])
    }

    private class Own(val cells: Map<CellKey, MealPathCell>, val meals: Int, val period: OutcomePeriod?,
                      val exclusions: MealPathExclusions)

    /**
     * The cells of the anchors from [fromEpochMs] on, after [afterEpochMs] when a seed covers up to it, whose horizon
     * falls at [untilEpochMs] at the latest. The window counts of the readings are filled in by the caller.
     */
    private fun gather(readings: GlucoseTrend.Readings, fromEpochMs: Long, untilEpochMs: Long, afterEpochMs: Long?,
                       index: MealIndex): Own {
        val sums = HashMap<CellKey, Sums>()
        val meals = HashSet<Long>()
        var first = Long.MAX_VALUE
        var lastAnchor = Long.MIN_VALUE
        var insideSeed = 0
        var withoutRecent = 0
        var lastUnknown = 0
        var carbsUnknown = 0
        var withoutCarbs = 0
        var slotUnknown = 0
        var withoutEarlier = 0
        var missing = 0
        for (sample in readings.samples) {
            if (sample.atEpochMs < fromEpochMs) continue
            if (afterEpochMs != null && sample.atEpochMs <= afterEpochMs) { insideSeed++; continue }
            val last = index.lastAt(sample.atEpochMs)
            if (last !is Last.Recent) {
                when (last) {
                    Last.NoneRecent -> withoutRecent++
                    Last.LogShort, Last.SameInstant -> lastUnknown++
                    Last.CarbsUnknown -> carbsUnknown++
                    Last.WithoutCarbs -> withoutCarbs++
                    else -> slotUnknown++
                }
                continue
            }
            val earlier = readings.earlier(sample.atEpochMs)
            if (earlier == null) { withoutEarlier++; continue }
            val level = sample.mgDl.toDouble()
            val short = (sample.mgDl - earlier.first).toDouble()
            val long = (sample.mgDl - earlier.second).toDouble()
            var used = false
            MealPathRules.HORIZONS_MINUTES.forEach { horizon ->
                val target = sample.atEpochMs + horizon * 60_000L
                if (target > untilEpochMs) return@forEach
                val match = GlucoseOutcomes.nearest(readings.times, target)
                if (match < 0) { missing++; return@forEach }
                val key = CellKey(last.slot, last.sinceMinutes, horizon)
                sums.getOrPut(key) { Sums(key) }.add(last.eatenAtEpochMs, (readings.samples[match].mgDl - sample.mgDl).toDouble(),
                    level, short, long, last.carbsGrams)
                used = true
            }
            if (used) {
                meals += last.eatenAtEpochMs
                first = minOf(first, sample.atEpochMs)
                lastAnchor = maxOf(lastAnchor, sample.atEpochMs)
            }
        }
        return Own(sums.mapValues { it.value.cell() }, meals.size,
            if (meals.isEmpty()) null else OutcomePeriod(first, lastAnchor),
            MealPathExclusions(0, 0, 0, insideSeed, withoutRecent, lastUnknown, carbsUnknown, withoutCarbs, slotUnknown,
                withoutEarlier, missing))
    }

    /** A double as its exact bits: the same text on every platform, which a decimal rendering does not promise. */
    private fun bits(value: Double): String = value.toRawBits().toString(16)

    private val ORDER: Comparator<MealPathCell> =
        compareBy({ it.slot.ordinal }, { it.sinceMinutes }, { it.horizonMinutes })

    /** First index whose value is greater than [value]. */
    private fun upperBound(sorted: LongArray, value: Long): Int {
        var low = 0
        var high = sorted.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (sorted[middle] <= value) low = middle + 1 else high = middle
        }
        return low
    }

    private fun fingerprint(nowEpochMs: Long, readings: GlucoseTrend.Readings, fromEpochMs: Long, log: MealCarbsLog,
                            index: MealIndex, seed: MealPathSeed?): String {
        val text = buildString {
            append(MealPathRules.ID).append('\n').append(nowEpochMs).append('\n')
            readings.samples.forEach {
                if (it.atEpochMs >= fromEpochMs - GlucoseTrendRules.LONG_LOOK_BACK_MS - GlucoseOutcomeRules.MATCH_TOLERANCE_MS) {
                    append(it.atEpochMs).append('=').append(it.mgDl).append(';')
                }
            }
            append('\n').append(index.fingerprint(fromEpochMs, nowEpochMs)).append('\n')
            if (seed == null) append("seed:none") else {
                append("seed:").append(seed.origin).append('|').append(seed.sourceId).append('|')
                    .append(seed.periodFromEpochMs).append('|').append(seed.periodToEpochMs).append('|')
                seed.cells.sortedWith(ORDER).forEach {
                    append(it.slot.code).append(',').append(it.sinceMinutes).append(',').append(it.horizonMinutes).append(',')
                        .append(it.meals).append(',').append(it.anchors)
                    listOf(it.sumChange, it.sumLevel, it.sumShortChange, it.sumLongChange, it.sumCarbs, it.sumCarbsSquared,
                        it.sumCarbsChange, it.sumCarbsLevel, it.sumCarbsShortChange, it.sumCarbsLongChange).forEach { v ->
                        append(',').append(bits(v))
                    }
                    append(';')
                }
            }
        }
        return EngineSha256.hex(text.encodeToByteArray())
    }
}
