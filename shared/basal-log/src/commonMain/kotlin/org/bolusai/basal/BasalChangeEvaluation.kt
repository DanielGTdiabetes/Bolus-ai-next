package org.bolusai.basal

/**
 * «Impacto cambios» of bolus_ai (ADR 0049): did the last change of the daily basal dose improve the glucose on waking
 * and the nights? A candidate rule observed in Legacy `basal_engine.py::evaluate_change_service` and
 * `::scan_night_service` at [LEGACY_SHA], with its literals as they are there; the owner chose on 2026-12-04 to keep
 * them as in bolus_ai. It is never treatment authority: the result is a local reading aid, never a dose or advice,
 * and nothing derived from it reaches IOB, the forecast or the bolus.
 *
 * One deliberate difference, decided by the owner the same day: Legacy takes as the day of the change the latest
 * day with a dose, so with a dose noted every day the window after the change starts today and the result is almost
 * always «insufficient». Here the day of the change is the first day of the current dose, the intent written in
 * Legacy's own comment. Everything else (tolerance, windows, minimums, score and verdict) is Legacy's.
 */
object BasalChangeRules {
    const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    const val RULE_VERSION: String = "basal_change.legacy_e48c4ab8.first_day_of_dose.v1"
    const val STATUS: String = "candidate_rule_not_treatment_authority"

    /** Two daily totals differ when they are more than this apart (U), Legacy `abs(t - current_total) > 0.5`. */
    const val CHANGE_TOLERANCE_U: Double = 0.5

    /** The two windows Legacy offers, «Evaluar (7 días)» and «Evaluar (14 días)». */
    val WINDOW_DAYS: List<Int> = listOf(7, 14)

    /** Fewest check-ins in each window, Legacy `n < 4`. */
    const val MIN_CHECK_INS: Int = 4

    /** A waking glucose above this counts as high (mg/dL), Legacy `bg_mgdl > 130`. */
    const val WAKE_HIGH_ABOVE_MG_DL: Double = 130.0

    /** A waking glucose below this counts as low (mg/dL), Legacy `bg_mgdl < 80`. */
    const val WAKE_LOW_BELOW_MG_DL: Double = 80.0

    /** A night has a hypo when one reading is below this (mg/dL), Legacy `x < 70`. */
    const val NIGHT_HYPO_BELOW_MG_DL: Int = 70

    /** First and last hour of the night scanned, both inclusive at the minute (Legacy `00:00`–`06:00`, `$gte`/`$lte`). */
    const val NIGHT_FROM_HOUR: Int = 0
    const val NIGHT_TO_HOUR: Int = 6

    /** Nights with a hypo that add one point to the score, Legacy `night_hypos >= 2`. */
    const val HYPO_NIGHTS_FOR_FLAG: Int = 2

    /** Change of score that decides improved or worse, Legacy `delta = 0.15`. */
    const val SCORE_DELTA: Double = 0.15

    /** Drop of the mean waking glucose that counts as improved when the score does not decide (mg/dL), Legacy `>= 10`. */
    const val MEAN_WAKE_DROP_MG_DL: Double = 10.0
}

/** The last change of the daily dose: [day] is the first day of the current dose, `YYYY-MM-DD`. */
data class BasalChange(val day: String, val fromTotalU: Double, val toTotalU: Double)

sealed interface BasalChangeSearch {
    /** Fewer than two days with a dose in force, Legacy «No hay suficientes datos diarios.». */
    data object NotEnoughDays : BasalChangeSearch

    /** Every day has the dose of the latest one, Legacy «Dosis estable, sin cambios recientes.». */
    data object Stable : BasalChangeSearch
    data class Found(val change: BasalChange) : BasalChangeSearch
}

/** What one night between [BasalChangeRules.NIGHT_FROM_HOUR] and [BasalChangeRules.NIGHT_TO_HOUR] shows. */
data class BasalNight(val date: String, val minMgDl: Int, val readingsBelow: Int) {
    val hadHypo: Boolean get() = readingsBelow > 0
}

/** One window of the comparison, as Legacy's `get_stats`. Fractions are of the check-ins of the window. */
data class BasalWindowStats(
    val checkIns: Int,
    val meanWakeMgDl: Double,
    val fractionAbove130: Double,
    val fractionBelow80: Double,
    val nightHypos: Int,
)

enum class BasalChangeVerdict { IMPROVED, WORSE, NO_CHANGE }

/** Why the verdict is what it is, one per branch of Legacy. */
enum class BasalVerdictReason { SCORE_DOWN, SCORE_UP, MEAN_WAKE_DOWN, MEAN_WAKE_DOWN_MORE_NIGHT_HYPOS, NOT_SIGNIFICANT }

enum class BasalInsufficientReason { NOT_ENOUGH_DAYS, STABLE_DOSE, FEW_BEFORE, NONE_AFTER, FEW_AFTER }

sealed interface BasalChangeEvaluation {
    /** Nothing to compare yet; [checkIns] is the count of the short window when the reason has one. */
    data class Insufficient(val reason: BasalInsufficientReason, val checkIns: Int?, val change: BasalChange?) :
        BasalChangeEvaluation

    data class Evaluated(
        val change: BasalChange,
        val days: Int,
        val verdict: BasalChangeVerdict,
        val reason: BasalVerdictReason,
        val before: BasalWindowStats,
        val after: BasalWindowStats,
        val scoreBefore: Double,
        val scoreAfter: Double,
    ) : BasalChangeEvaluation
}

object EvaluateBasalChange {
    /**
     * Daily totals of the doses in force, summed in binary floating point in the order they were injected, as
     * Legacy sums `dose_u` per `effective_from`.
     */
    fun dailyTotals(doses: List<BasalEvent.Dose>): Map<String, Double> {
        val totals = LinkedHashMap<String, Double>()
        for (dose in doses.sortedBy { it.takenAtEpochMs }) {
            totals[dose.effectiveDate] = (totals[dose.effectiveDate] ?: 0.0) + dose.unitsText.toDouble()
        }
        return totals
    }

    /** The last change, walking back from the latest day with a dose; the change day is the first day of that dose. */
    fun findChange(totals: Map<String, Double>): BasalChangeSearch {
        val dates = totals.keys.sortedDescending()
        if (dates.size < 2) return BasalChangeSearch.NotEnoughDays
        val current = totals.getValue(dates[0])
        for (i in 1 until dates.size) {
            val total = totals.getValue(dates[i])
            if (kotlin.math.abs(total - current) > BasalChangeRules.CHANGE_TOLERANCE_U) {
                return BasalChangeSearch.Found(BasalChange(dates[i - 1], total, current))
            }
        }
        return BasalChangeSearch.Stable
    }

    /** The night of [date] from the readings between 00:00 and 06:00 of that day; null without readings (`no_data`). */
    fun night(date: String, valuesMgDl: List<Int>): BasalNight? {
        // Legacy keeps only truthy `sgv`: a zero is dropped.
        val values = valuesMgDl.filter { it != 0 }
        if (values.isEmpty()) return null
        return BasalNight(date, values.min(), values.count { it < BasalChangeRules.NIGHT_HYPO_BELOW_MG_DL })
    }

    /** First and last day (inclusive) whose check-ins and nights the comparison of [change] over [days] reads. */
    fun span(change: BasalChange, days: Int): Pair<String, String> =
        BasalDays.plus(change.day, -days) to BasalDays.plus(change.day, days - 1)

    /**
     * Compares the [days] before the change day with the [days] from it on. [wakeByDate] holds the glucose on waking
     * that counts for each day (mg/dL); [nights] the nights that were scanned. A night that is not in [nights] counts as
     * no hypo, as in Legacy; the caller must therefore pass every night it could read and fail closed when it cannot.
     */
    fun evaluate(change: BasalChange, days: Int, wakeByDate: Map<String, Double>, nights: List<BasalNight>):
        BasalChangeEvaluation {
        require(days > 0)
        val start = BasalDays.plus(change.day, -days)
        val end = BasalDays.plus(change.day, days)
        val before = stats(start, change.day, wakeByDate, nights)
        val after = stats(change.day, end, wakeByDate, nights)
        if (before == null || before.checkIns < BasalChangeRules.MIN_CHECK_INS) {
            return BasalChangeEvaluation.Insufficient(BasalInsufficientReason.FEW_BEFORE, before?.checkIns ?: 0, change)
        }
        if (after == null) return BasalChangeEvaluation.Insufficient(BasalInsufficientReason.NONE_AFTER, null, change)
        if (after.checkIns < BasalChangeRules.MIN_CHECK_INS) {
            return BasalChangeEvaluation.Insufficient(BasalInsufficientReason.FEW_AFTER, after.checkIns, change)
        }
        val scoreBefore = score(before)
        val scoreAfter = score(after)
        val (verdict, reason) = when {
            scoreAfter <= scoreBefore - BasalChangeRules.SCORE_DELTA -> BasalChangeVerdict.IMPROVED to BasalVerdictReason.SCORE_DOWN
            scoreAfter >= scoreBefore + BasalChangeRules.SCORE_DELTA -> BasalChangeVerdict.WORSE to BasalVerdictReason.SCORE_UP
            before.meanWakeMgDl - after.meanWakeMgDl >= BasalChangeRules.MEAN_WAKE_DROP_MG_DL ->
                if (after.nightHypos > before.nightHypos) {
                    BasalChangeVerdict.WORSE to BasalVerdictReason.MEAN_WAKE_DOWN_MORE_NIGHT_HYPOS
                } else {
                    BasalChangeVerdict.IMPROVED to BasalVerdictReason.MEAN_WAKE_DOWN
                }
            else -> BasalChangeVerdict.NO_CHANGE to BasalVerdictReason.NOT_SIGNIFICANT
        }
        return BasalChangeEvaluation.Evaluated(change, days, verdict, reason, before, after, scoreBefore, scoreAfter)
    }

    /** The whole comparison from the log: the change of its doses, then [evaluate]. */
    fun evaluate(state: BasalLogState, days: Int, nights: List<BasalNight>): BasalChangeEvaluation =
        when (val search = findChange(dailyTotals(state.doses))) {
            BasalChangeSearch.NotEnoughDays -> BasalChangeEvaluation.Insufficient(BasalInsufficientReason.NOT_ENOUGH_DAYS, null, null)
            BasalChangeSearch.Stable -> BasalChangeEvaluation.Insufficient(BasalInsufficientReason.STABLE_DOSE, null, null)
            is BasalChangeSearch.Found ->
                evaluate(search.change, days, state.wakeByDate.mapValues { it.value.mgDlText.toDouble() }, nights)
        }

    private fun stats(from: String, until: String, wakeByDate: Map<String, Double>, nights: List<BasalNight>):
        BasalWindowStats? {
        val wakes = wakeByDate.entries.filter { it.key >= from && it.key < until }.sortedBy { it.key }.map { it.value }
        if (wakes.isEmpty()) return null
        val n = wakes.size
        var sum = 0.0
        for (value in wakes) sum += value
        return BasalWindowStats(
            n,
            sum / n,
            wakes.count { it > BasalChangeRules.WAKE_HIGH_ABOVE_MG_DL }.toDouble() / n,
            wakes.count { it < BasalChangeRules.WAKE_LOW_BELOW_MG_DL }.toDouble() / n,
            nights.count { it.date >= from && it.date < until && it.hadHypo },
        )
    }

    private fun score(stats: BasalWindowStats): Double {
        val flag = if (stats.nightHypos >= BasalChangeRules.HYPO_NIGHTS_FOR_FLAG) 1.0 else 0.0
        return stats.fractionAbove130 + stats.fractionBelow80 + flag
    }
}

/** Calendar arithmetic on `YYYY-MM-DD` days of the proleptic Gregorian calendar, without a platform date library. */
object BasalDays {
    fun plus(date: String, days: Int): String = fromEpochDay(toEpochDay(date) + days)

    fun toEpochDay(date: String): Long {
        require(BasalEvents.isDate(date)) { "not a day: $date" }
        val year = date.substring(0, 4).toLong()
        val month = date.substring(5, 7).toLong()
        val day = date.substring(8, 10).toLong()
        val y = if (month <= 2) year - 1 else year
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (if (month > 2) month - 3 else month + 9) + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097 + doe - 719468
    }

    fun fromEpochDay(epochDay: Long): String {
        val z = epochDay + 719468
        val era = (if (z >= 0) z else z - 146096) / 146097
        val doe = z - era * 146097
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val day = doy - (153 * mp + 2) / 5 + 1
        val month = if (mp < 10) mp + 3 else mp - 9
        val year = yoe + era * 400 + if (month <= 2) 1 else 0
        return "${year.toString().padStart(4, '0')}-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}"
    }
}
