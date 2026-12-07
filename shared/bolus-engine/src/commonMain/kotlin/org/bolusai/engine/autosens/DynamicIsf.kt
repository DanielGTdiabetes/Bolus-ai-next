package org.bolusai.engine.autosens

import org.bolusai.engine.EngineIdentity
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.isfcheck.PythonRound
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Dynamic ISF by total daily dose of bolus_ai (ADR 0071): the last 24 hours of insulin against the week, as a
 * sensitivity ratio. A candidate rule observed in Legacy `dynamic_isf_service.py::DynamicISFService.calculate_dynamic_ratio`
 * at [LEGACY_SHA], with its literals as they are there. [VALIDATION] stays pending.
 *
 * Differences with Legacy: `min_ratio` and `max_ratio` are inputs without default; the real basal doses come from the
 * caller per day (it resolves the calendar days, Legacy reads its `basal_dose` table); Legacy's catch-all
 * `except → 1.0` is not ported: an absent or invalid input is unavailable with its causes.
 */
public object DynamicIsfRules {
    /** v2 since ADR 0084: bounds that leave out the neutral ratio 1 are refused, as invalid bounds were. */
    public const val ID: String = "legacy-dynamic-isf-tdd-candidate-v2"
    public const val LEGACY_REPOSITORY: String = "DanielGTdiabetes/bolus_ai"
    public const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    public const val LEGACY_SOURCE: String =
        "backend/app/services/dynamic_isf_service.py::DynamicISFService.calculate_dynamic_ratio"
    public const val VALIDATION: String = "pending"

    /** Legacy `start_7d = now_utc - timedelta(days=7)` and buckets `days_ago` clamped to `0..6`. */
    public const val HISTORY_DAYS: Int = 7

    /** Legacy `settings.tdd_u * 0.45`: «basal ~ 45% of TDD». */
    public const val BASAL_FRACTION_OF_TDD: Double = 0.45

    /** Legacy `total_seconds() <= 86400` for the recent sum. */
    public const val RECENT_SECONDS: Long = 86_400L

    /** Legacy safety guardrail: `if week_tdd_avg > 5.0` and `deviation > 0.30`. */
    public const val GUARD_WEEK_AVERAGE_ABOVE_U: Double = 5.0
    public const val GUARD_DEVIATION_ABOVE: Double = 0.30

    /** Legacy `(recent_tdd * 0.6) + (week_tdd_avg * 0.4)`. */
    public const val RECENT_WEIGHT: Double = 0.6
    public const val WEEK_WEIGHT: Double = 0.4

    /** Legacy `if baseline_tdd <= 5.0`. */
    public const val MIN_BASELINE_ABOVE_U: Double = 5.0

    public const val SOURCE_REAL: String = "real_doses"
    public const val SOURCE_SCHEDULE: String = "schedule"
    public const val SOURCE_TDD: String = "tdd_heuristic"
    public const val SOURCE_NONE: String = "none"
    public const val SOURCE_UNKNOWN: String = "unknown"
    public const val SAFETY_NO_HISTORY: String = "no_tdd_history"
    public const val SAFETY_BASELINE_TOO_LOW: String = "baseline_too_low"
}

/** One insulin note of the history with its units; Legacy counts every treatment's `insulin or 0`. */
public data class TddBolus(public val atEpochMs: Long, public val units: Double)

/**
 * Everything one dynamic ISF reads. [realBasalByDaysAgo] maps `days_ago` (0 = the UTC day of [nowEpochMs], as Legacy's
 * `now_utc.date()`) to the basal dose noted that day; a day without a noted dose is absent from the map.
 * [scheduleBasalSumU] is the sum of the basal schedule, a declared `0` meaning none. [typicalTddU] is Legacy
 * `settings.tdd_u`: `Provided(null)` is a declared «none» (Legacy then takes the week average, its own rule).
 */
public data class DynamicIsfRequest(
    public val nowEpochMs: Long,
    public val boluses: Input<List<TddBolus>>,
    public val realBasalByDaysAgo: Input<Map<Int, Double>>,
    public val scheduleBasalSumU: Input<Double>,
    public val typicalTddU: Input<Double?>,
    public val minRatio: Input<Double>,
    public val maxRatio: Input<Double>,
)

/** Legacy `TDDDebugInfo`, field by field. [bolusByDay] keeps Legacy's order: the first appearance of each day. */
public data class TddDebug(
    public val bolusByDay: Map<Int, Double>,
    public val basalByDay: Map<Int, Double>,
    public val basalSource: String,
    public val recentTdd: Double,
    public val weekAvgTdd: Double,
    public val weightedTdd: Double,
    public val baselineTdd: Double,
    public val finalRatio: Double,
    public val safetyTriggered: Boolean,
    public val safetyReason: String?,
)

public sealed interface DynamicIsfOutcome {
    public data class Computed(public val ratio: Double, public val debug: TddDebug) : DynamicIsfOutcome

    public data class Unavailable(public val causes: List<String>) : DynamicIsfOutcome {
        init { require(causes.isNotEmpty()) { "engine.blocked_without_cause" } }
    }
}

/** Output of one dynamic ISF. [usableForTreatment] is always false. */
public data class DynamicIsfResult(
    public val engineVersion: String,
    public val ruleSetId: String,
    public val legacySha: String,
    public val calculatedAtEpochMs: Long,
    public val inputFingerprintSha256: String,
    public val outcome: DynamicIsfOutcome,
) {
    public val usableForTreatment: Boolean get() = false
    public val ruleValidation: String get() = DynamicIsfRules.VALIDATION
}

/** Single implementation of the dynamic ISF by TDD. Deterministic and pure. */
public object DynamicIsf {
    public fun calculate(request: DynamicIsfRequest): DynamicIsfResult {
        val causes = mutableListOf<String>()
        val boluses = request.boluses.orCause(causes)
        val real = request.realBasalByDaysAgo.orCause(causes)
        val schedule = request.scheduleBasalSumU.orCause(causes)
        val typical = when (val t = request.typicalTddU) {
            is Input.Unavailable -> { causes += t.cause; null }
            is Input.Provided -> t
        }
        val bounds = ratioBounds(request.minRatio, request.maxRatio, causes)
        if (boluses != null && boluses.any { !it.units.isFinite() || it.units < 0 }) causes += AutosensCauses.BOLUS_INVALID
        if (real != null && real.any { (day, dose) -> day !in 0 until DynamicIsfRules.HISTORY_DAYS || !dose.isFinite() || dose < 0 }) {
            causes += AutosensCauses.REAL_BASAL_INVALID
        }
        if (schedule != null && (!schedule.isFinite() || schedule < 0)) causes += AutosensCauses.SCHEDULE_BASAL_INVALID
        if (typical?.value?.isFinite() == false) causes += AutosensCauses.TYPICAL_TDD_INVALID
        val outcome = if (causes.isNotEmpty()) DynamicIsfOutcome.Unavailable(causes.distinct())
        else compute(request.nowEpochMs, boluses!!, real!!, schedule!!, typical!!.value, bounds!!)
        return DynamicIsfResult(EngineIdentity.VERSION, DynamicIsfRules.ID, DynamicIsfRules.LEGACY_SHA, request.nowEpochMs,
            AutosensCodec.sha256(encode(request)), outcome)
    }

    public fun encode(request: DynamicIsfRequest): String = buildString {
        fun line(key: String, value: String) { append(key).append('=').append(value).append('\n') }
        line("codec", "bolus-ai-next/dynamic-isf-request/v1")
        line("engine", EngineIdentity.VERSION)
        line("rule_set", DynamicIsfRules.ID)
        line("now_ms", request.nowEpochMs.toString())
        line("boluses", inputText(request.boluses) { list ->
            list.joinToString(",") { "${it.atEpochMs}/${AutosensCodec.double(it.units)}" }
        })
        line("real_basal", inputText(request.realBasalByDaysAgo) { map ->
            map.entries.sortedBy { it.key }.joinToString(",") { "${it.key}/${AutosensCodec.double(it.value)}" }
        })
        line("schedule_basal", inputText(request.scheduleBasalSumU, AutosensCodec::double))
        line("typical_tdd", inputText(request.typicalTddU) { it?.let(AutosensCodec::double) ?: "none" })
        line("min_ratio", inputText(request.minRatio, AutosensCodec::double))
        line("max_ratio", inputText(request.maxRatio, AutosensCodec::double))
    }

    /**
     * The insulin of each of the last seven days as Legacy buckets it (`daily_bolus`, `daily_basal` and the basal
     * source): bolus by `(now_utc - dt).days`, basal from the real doses, else the schedule, else the typical dose,
     * else 0. Shared by the dynamic ISF and the sick-day TDD (ADR 0079), so the daily dose is computed in one place.
     */
    internal class DailyTotals(
        val bolus: LinkedHashMap<Int, Double>,
        val basal: LinkedHashMap<Int, Double>,
        val source: String,
        val rows: List<TddBolus>,
    ) {
        /** Legacy `sum_7d / day_count` over the days whose insulin is above 0, and those days; null without any. */
        fun weekAverage(): Pair<Double, List<Int>>? {
            var sum7d = 0.0
            val days = mutableListOf<Int>()
            for (d in 0 until DynamicIsfRules.HISTORY_DAYS) {
                val total = (bolus[d] ?: 0.0) + (basal[d] ?: 0.0)
                if (total > 0) { sum7d += total; days += d }
            }
            return if (days.isEmpty()) null else sum7d / days.size to days
        }
    }

    internal fun dailyTotals(now: Long, allBoluses: List<TddBolus>, real: Map<Int, Double>, scheduleBasal: Double,
                             tddU: Double?): DailyTotals {
        val start7d = now - DynamicIsfRules.HISTORY_DAYS * MS_PER_DAY
        val rows = allBoluses.filter { it.atEpochMs >= start7d }

        val dailyBolus = LinkedHashMap<Int, Double>()
        for (r in rows) {
            // Legacy `(now_utc - dt).days`: floor division by whole days, then clamped to 0..6.
            val daysAgo = (now - r.atEpochMs).floorDiv(MS_PER_DAY).toInt().coerceIn(0, DynamicIsfRules.HISTORY_DAYS - 1)
            dailyBolus[daysAgo] = (dailyBolus[daysAgo] ?: 0.0) + r.units
        }

        val dailyBasal = LinkedHashMap<Int, Double>()
        var source = DynamicIsfRules.SOURCE_UNKNOWN
        for (daysAgo in 0 until DynamicIsfRules.HISTORY_DAYS) {
            val dose = real[daysAgo]
            when {
                dose != null -> { dailyBasal[daysAgo] = dose; source = DynamicIsfRules.SOURCE_REAL }
                scheduleBasal > 0 -> {
                    dailyBasal[daysAgo] = scheduleBasal
                    if (source == DynamicIsfRules.SOURCE_UNKNOWN) source = DynamicIsfRules.SOURCE_SCHEDULE
                }
                tddU != null && tddU > 0 -> {
                    dailyBasal[daysAgo] = tddU * DynamicIsfRules.BASAL_FRACTION_OF_TDD
                    if (source == DynamicIsfRules.SOURCE_UNKNOWN) source = DynamicIsfRules.SOURCE_TDD
                }
                else -> {
                    dailyBasal[daysAgo] = 0.0
                    if (source == DynamicIsfRules.SOURCE_UNKNOWN) source = DynamicIsfRules.SOURCE_NONE
                }
            }
        }
        return DailyTotals(dailyBolus, dailyBasal, source, rows)
    }

    private fun compute(
        now: Long, allBoluses: List<TddBolus>, real: Map<Int, Double>, scheduleBasal: Double, tddU: Double?,
        bounds: Pair<Double, Double>,
    ): DynamicIsfOutcome.Computed {
        val totals = dailyTotals(now, allBoluses, real, scheduleBasal, tddU)
        val rows = totals.rows
        val dailyBolus = totals.bolus
        val dailyBasal = totals.basal
        val source = totals.source

        fun debug(
            recent: Double = 0.0, week: Double = 0.0, weighted: Double = 0.0, baseline: Double = 0.0, final: Double = 1.0,
            safety: String? = null,
        ) = TddDebug(dailyBolus.toMap(), dailyBasal.toMap(), source, recent, week, weighted, baseline, final,
            safety != null, safety)

        val week = totals.weekAverage()?.first
            ?: return DynamicIsfOutcome.Computed(1.0, debug(safety = DynamicIsfRules.SAFETY_NO_HISTORY))

        // Legacy `sum(...)` in row order (Python 3.11, left to right).
        var recentBolus = 0.0
        for (r in rows) if (now - r.atEpochMs <= DynamicIsfRules.RECENT_SECONDS * 1000) recentBolus += r.units
        val recent = recentBolus + dailyBasal.getValue(0)

        if (week > DynamicIsfRules.GUARD_WEEK_AVERAGE_ABOVE_U) {
            val deviation = abs(recent - week) / week
            if (deviation > DynamicIsfRules.GUARD_DEVIATION_ABOVE) {
                return DynamicIsfOutcome.Computed(1.0,
                    debug(recent = recent, week = week, safety = "deviation_${PythonText.percent2(deviation)}"))
            }
        }
        val weighted = (recent * DynamicIsfRules.RECENT_WEIGHT) + (week * DynamicIsfRules.WEEK_WEIGHT)
        val baseline = if (tddU == null || tddU <= 0) week else tddU
        if (baseline <= DynamicIsfRules.MIN_BASELINE_ABOVE_U) {
            return DynamicIsfOutcome.Computed(1.0, debug(recent, week, weighted, baseline,
                safety = DynamicIsfRules.SAFETY_BASELINE_TOO_LOW))
        }
        val ratio = weighted / baseline
        val clamped = max(bounds.first, min(bounds.second, ratio))
        val rounded = PythonRound.round(clamped, 2)
        return DynamicIsfOutcome.Computed(rounded, debug(recent, week, weighted, baseline, rounded))
    }
}
