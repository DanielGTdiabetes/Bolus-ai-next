package org.bolusai.engine.candidate

import org.bolusai.engine.autosens.DynamicIsf
import org.bolusai.engine.autosens.TddBolus

/**
 * Provenance of the sick-day and alcohol rules (ADR 0079). They do not come from Legacy: `bolus_ai` `main`
 * `e48c4ab896751091f323379b17c6211aff793487` never changes a dose in its sick or sport modes and its alcohol mode only
 * switches off Techne rounding, which Next follows since ADR 0090 (the alcohol mode keeps the nearest step there too). By owner decision of 2026-12-06 the rules follow published
 * adult guidance read that day, cited in the ADR: DAFNE «Sick day rules» (2018), TREND-UK «Type 1 diabetes: what to do
 * when you are ill» (2018), NHS Scotland «Sick day guidance for type 1 diabetes» (2025) and the Leeds Teaching
 * Hospitals leaflet «Alcohol and type 1 diabetes» (2025). Candidate rules: [VALIDATION] stays pending and every result
 * keeps `usableForTreatment = false`. Since `v2` (ADR 0082, owner decision of 2026-12-06) a ketone supplement also waits
 * two hours after the last quick-acting dose of any kind.
 */
public object TemporaryModeRules {
    public const val ID: String = "guideline-sick-day-alcohol-candidate-v2"
    public const val VALIDATION: String = "pending"

    /** DAFNE: ketones below 1.5 mmol/L are a minor illness, with the usual ratio and corrections. */
    public const val KETONES_SUPPLEMENT_FROM_MMOL_L: Double = 1.5

    /** DAFNE and TREND-UK: ketones above 3.0 mmol/L take 20 % of the TDD instead of 10 %. */
    public const val KETONES_HIGH_ABOVE_MMOL_L: Double = 3.0

    /** TREND-UK: «3 mmol/L or higher means you have a very high risk of DKA and should get emergency help». */
    public const val KETONES_URGENT_FROM_MMOL_L: Double = 3.0

    /**
     * DAFNE «BG above target (usually >13 mmol/L)» and TREND-UK «blood glucose above 11 mmol/L»: ADR 0079 takes the
     * TREND-UK 11 mmol/L, the lower one. The engine works in mg/dL and the repository has no unit conversion; 11 mmol/L
     * is written as 198 mg/dL (11 × 18; the molar factor 18,016 gives 198,2, a difference below the 1 mg/dL resolution
     * of the readings). Glucose must be strictly above it.
     */
    public const val GLUCOSE_ABOVE_MG_DL: Double = 198.0

    /** DAFNE, TREND-UK and NHS Scotland: 10 % of the TDD with ketones 1.5–3.0 and 20 % above 3.0. */
    public const val SUPPLEMENT_FRACTION_MODERATE: Double = 0.10
    public const val SUPPLEMENT_FRACTION_HIGH: Double = 0.20

    /** DAFNE «every 2 hours» and NHS Scotland «Always wait 2 hours between insulin doses». */
    public const val SUPPLEMENT_INTERVAL_MINUTES: Int = 120

    /**
     * ADR 0082, NHS Scotland «Always wait 2 hours between insulin doses»: a ketone supplement is not reduced by the IOB,
     * so it is withheld while the last quick-acting dose of any kind, not only the last supplement, is more recent.
     */
    public const val SUPPLEMENT_LAST_DOSE_MINUTES: Int = 120

    /**
     * DAFNE: with ketones of 1.5 or more, glucose and ketones are checked every 2 hours. A ketone reading older than that
     * no longer decides a supplement: the calculation runs as if ketones were not measured and asks for a new one.
     */
    public const val KETONES_RECHECK_MINUTES: Int = 120

    /** TREND-UK: its table stops at 54 U a day; above it says «contact your diabetes team». */
    public const val TREND_TABLE_MAX_TDD_U: Double = 54.0

    /**
     * NHS Scotland «Advice if you have no way to measure ketones» (four or more injections a day): «If your blood glucose
     * is greater than 12 mmol/L then take a STAT dose of quick-acting insulin (10% of your total daily dose …) (ensure it
     * is at least 2 hours since your last quick-acting insulin injection)». 12 mmol/L is written as 216 mg/dL
     * (12 × 18), as [GLUCOSE_ABOVE_MG_DL]; glucose must be strictly above it.
     */
    public const val NO_METER_GLUCOSE_ABOVE_MG_DL: Double = 216.0

    /** NHS Scotland, no meter: the STAT dose is 10 % of the TDD. */
    public const val NO_METER_STAT_FRACTION: Double = 0.10

    /** NHS Scotland, no meter: «ensure it is at least 2 hours since your last quick-acting insulin injection». */
    public const val NO_METER_LAST_DOSE_MINUTES: Int = 120

    /** Leeds and HSE Ireland: the risk of a late hypo lasts up to 24 hours after drinking. */
    public const val ALCOHOL_DURATION_MS: Long = 24L * 60 * 60 * 1000

    /** The alcohol mode started at [startedAtEpochMs] is still on at [atEpochMs]. */
    public fun alcoholActiveAt(startedAtEpochMs: Long, atEpochMs: Long): Boolean =
        atEpochMs >= startedAtEpochMs && atEpochMs < startedAtEpochMs + ALCOHOL_DURATION_MS
}

/** Stable codes of the temporary modes (ADR 0079). They never carry values. */
public object TemporaryModeCodes {
    public const val SICK_ACTIVE: String = "sick_mode.active"
    public const val ALCOHOL_ACTIVE: String = "alcohol_mode.active"

    /** Ketones left blank: not measured, never 0. */
    public const val KETONES_NOT_MEASURED: String = "sick.ketones.not_measured"
    public const val KETONES_OLDER_THAN_RECHECK: String = "sick.ketones.older_than_recheck_interval"
    public const val KETONES_IN_THE_FUTURE: String = "sick.ketones.measured_after_calculation"
    public const val KETONES_BELOW_SUPPLEMENT: String = "sick.ketones.below_supplement_band"

    /** Glucose above 11 mmol/L and ketones not measured (or too old): measure them. */
    public const val MEASURE_KETONES: String = "sick.advice.measure_ketones"

    /** Ketones of 1.5 or more with glucose at or below 11 mmol/L or unusable (ISPAD 2022 Table 2, paediatric). */
    public const val CARBS_AND_FLUIDS: String = "sick.advice.carbs_and_fluids"
    public const val CONTACT_TEAM: String = "sick.notice.contact_team"
    public const val URGENT_HELP: String = "sick.notice.urgent_help"

    /** TREND-UK stops its table at 54 U: contact the team. The supplement is still the DAFNE percentage. */
    public const val TDD_ABOVE_TREND_TABLE: String = "sick.notice.tdd_above_trend_table"

    public const val SUPPLEMENT_APPLIED: String = "sick.supplement.applied"
    public const val SUPPLEMENT_GLUCOSE_NOT_ABOVE: String = "sick.supplement.glucose_not_above_threshold"
    public const val SUPPLEMENT_GLUCOSE_UNAVAILABLE: String = "sick.supplement.glucose_unavailable"
    public const val SUPPLEMENT_INTERVAL: String = "sick.supplement.interval_not_elapsed"
    public const val SUPPLEMENT_LAST_UNKNOWN: String = "sick.supplement.last_unknown"
    public const val SUPPLEMENT_WITHHELD_BY_ALCOHOL: String = "sick.supplement.withheld_by_alcohol"

    /** ADR 0082: the last quick-acting dose of any kind is less than two hours old, or when it was is not known. */
    public const val SUPPLEMENT_LAST_DOSE_TOO_RECENT: String = "sick.supplement.last_dose_too_recent"
    public const val SUPPLEMENT_LAST_DOSE_UNKNOWN: String = "sick.supplement.last_dose_unknown"

    /** The TDD the supplement needs is unknown: the correction component, and so the total, is blocked. */
    public const val TDD_NOT_CONFIGURED: String = "sick.tdd.unavailable"
    public const val TDD_NO_HISTORY: String = "sick.tdd.no_history"
    public const val TDD_BASAL_MISSING: String = "sick.tdd.basal_missing_days"

    /**
     * NHS Scotland, no way to measure ketones: one STAT dose of 10 % of the TDD replaced the ISF correction, or why not.
     * Once one was given since sick mode was switched on, the ordinary correction follows («take additional insulin as
     * correction doses»).
     */
    public const val NO_METER_STAT_APPLIED: String = "sick.no_meter.stat_applied"
    public const val NO_METER_STAT_ALREADY_GIVEN: String = "sick.no_meter.stat_already_given"
    public const val NO_METER_LAST_DOSE_TOO_RECENT: String = "sick.no_meter.last_dose_too_recent"
    public const val NO_METER_LAST_DOSE_UNKNOWN: String = "sick.no_meter.last_dose_unknown"

    /**
     * The glucose or the profile is not in mg/dL: the sick-mode thresholds (198 and 216 mg/dL) are never converted
     * (as Autosens and «Comprobar ISF»), so the correction component is blocked with this cause.
     */
    public const val GLUCOSE_UNIT_NOT_MG_DL: String = "sick.glucose_unit_not_mg_dl"

    /** NHS Scotland, no meter: recheck glucose every 2–4 h, get ketones checked, emergency signs. */
    public const val NO_METER_ADVICE: String = "sick.advice.no_meter"

    public const val ALCOHOL_CORRECTION_WITHHELD: String = "alcohol.correction_withheld"
}

/**
 * A urine ketone strip reading (DAFNE 2018 and NHS Scotland Table 1). Negative or trace is below the supplement band;
 * «+» and «++» are the 10 % band (blood 1.5–3.0); «+++» and «++++» the 20 % band with the urgent notice.
 */
public enum class UrineKetoneLevel(public val code: String) {
    NEGATIVE_OR_TRACE("negative_or_trace"), PLUS_1("plus_1"), PLUS_2("plus_2"), PLUS_3("plus_3"), PLUS_4("plus_4");

    public companion object {
        public fun fromCode(code: String): UrineKetoneLevel? = entries.firstOrNull { it.code == code }
    }
}

/** What an external ketone test said: a blood meter in mmol/L, or a urine strip. */
public sealed interface KetoneMeasure {
    public data class Blood(public val mmolPerL: Quantity) : KetoneMeasure
    public data class Urine(public val level: UrineKetoneLevel) : KetoneMeasure
}

/** An external ketone test entered for this calculation and when it was measured. */
public data class KetoneReading(public val measure: KetoneMeasure, public val measuredAtEpochMs: Long)

/**
 * The total daily dose a sick-day supplement is a percentage of, and where it comes from: [USUAL] is the usual daily
 * dose of Ajustes (DAFNE «typical TDD»), [WEEK_MEAN] the mean of the last seven days of bolus and basal from the phone
 * logs, computed as Autosens computes it. [daysCounted] is the number of days of that mean (0 for [USUAL]).
 */
public data class SickDayTdd(public val units: Double, public val origin: String, public val daysCounted: Int) {
    init {
        require(units.isFinite() && units > 0.0) { "engine.sick_day.invalid_tdd" }
        require(origin == USUAL || origin == WEEK_MEAN) { "engine.sick_day.invalid_tdd_origin" }
    }

    public companion object {
        public const val USUAL: String = "usual_daily_dose"
        public const val WEEK_MEAN: String = "seven_day_mean"
    }
}

/** What the dose ledger says about the last recorded sick-day supplement, as [LastBolus] does for any bolus. */
public sealed interface LastSupplement {
    public data class MinutesAgo(public val minutes: Int) : LastSupplement {
        init { require(minutes >= 0) { "engine.last_supplement.negative_minutes" } }
    }

    /** The ledger covers the last [minutes] minutes and holds no supplement in them. */
    public data class NoneInLast(public val minutes: Int) : LastSupplement {
        init { require(minutes >= 0) { "engine.last_supplement.negative_minutes" } }
    }
}

/** Sick mode of this calculation (ADR 0079). [Off] leaves the calculation, its fingerprint and its facts as before. */
public sealed interface SickDayMode {
    public data object Off : SickDayMode

    public data class On(
        public val startedAtEpochMs: Long,
        /** Unavailable with `sick.ketones.not_measured` when left blank; never 0. */
        public val ketones: Input<KetoneReading>,
        public val tdd: Input<SickDayTdd>,
        public val lastSupplement: Input<LastSupplement>,
    ) : SickDayMode
}

/** Alcohol mode of this calculation (ADR 0079): on from [On.startedAtEpochMs] for 24 hours. */
public sealed interface AlcoholMode {
    public data object Off : AlcoholMode

    public data class On(public val startedAtEpochMs: Long) : AlcoholMode
}

public data class TemporaryModes(
    public val sick: SickDayMode = SickDayMode.Off,
    public val alcohol: AlcoholMode = AlcoholMode.Off,
) {
    public val anyOn: Boolean get() = sick != SickDayMode.Off || alcohol != AlcoholMode.Off

    public companion object {
        public val OFF: TemporaryModes = TemporaryModes()
    }
}

/**
 * The TDD a sick-day supplement is a percentage of (ADR 0079). The usual daily dose wins, as DAFNE asks for the
 * «typical» TDD. Without it, the mean of the last seven days of bolus and basal, bucketed by the very code of the
 * dynamic ISF (`DynamicIsf.dailyTotals`): a TDD is bolus plus basal, so every day of the mean must have a basal dose
 * noted, otherwise the mean would be bolus only and the supplement too small. Nothing is filled in.
 */
public object SickDayTddRule {
    public fun resolve(
        nowEpochMs: Long,
        usual: Input<Double?>,
        boluses: Input<List<TddBolus>>,
        realBasalByDaysAgo: Input<Map<Int, Double>>,
    ): Input<SickDayTdd> {
        when (usual) {
            is Input.Unavailable -> return usual
            is Input.Provided -> usual.value?.let { if (it.isFinite() && it > 0.0) return Input.Provided(SickDayTdd(it, SickDayTdd.USUAL, 0)) }
        }
        val bolusList = when (boluses) {
            is Input.Unavailable -> return boluses
            is Input.Provided -> boluses.value
        }
        val real = when (realBasalByDaysAgo) {
            is Input.Unavailable -> return realBasalByDaysAgo
            is Input.Provided -> realBasalByDaysAgo.value
        }
        val totals = DynamicIsf.dailyTotals(nowEpochMs, bolusList, real, 0.0, null)
        val (mean, days) = totals.weekAverage() ?: return Input.Unavailable(TemporaryModeCodes.TDD_NO_HISTORY)
        if (days.any { it !in real.keys }) return Input.Unavailable(TemporaryModeCodes.TDD_BASAL_MISSING)
        return Input.Provided(SickDayTdd(mean, SickDayTdd.WEEK_MEAN, days.size))
    }
}
