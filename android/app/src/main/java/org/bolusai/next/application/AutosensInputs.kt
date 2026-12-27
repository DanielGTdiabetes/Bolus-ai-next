package org.bolusai.next.application

import org.bolusai.basal.BasalLogRead
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.engine.autosens.AutosensReading
import org.bolusai.engine.autosens.AutosensTreatment
import org.bolusai.engine.autosens.DynamicIsf
import org.bolusai.engine.autosens.DynamicIsfRequest
import org.bolusai.engine.autosens.DynamicIsfResult
import org.bolusai.engine.autosens.DynamicIsfRules
import org.bolusai.engine.autosens.HybridAutosens
import org.bolusai.engine.autosens.HybridAutosensRequest
import org.bolusai.engine.autosens.HybridAutosensResult
import org.bolusai.engine.autosens.LocalAutosens
import org.bolusai.engine.autosens.LocalAutosensRequest
import org.bolusai.engine.autosens.LocalAutosensResult
import org.bolusai.engine.autosens.LocalAutosensRules
import org.bolusai.engine.autosens.TddBolus
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.SegmentValue
import org.bolusai.engine.candidate.SensitivityAdjustment
import org.bolusai.engine.candidate.SickDayTdd
import org.bolusai.engine.candidate.SickDayTddRule
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealLogRead
import org.bolusai.profile.AutosensProfile
import org.bolusai.profile.AutosensSettings
import org.bolusai.profile.GlucoseUnit
import org.bolusai.profile.ProfileGateState
import org.bolusai.profile.ProfileParameter
import org.bolusai.profile.ProfileValue
import org.bolusai.profile.Setting
import org.bolusai.profile.SettingRead
import java.time.Instant
import java.time.ZoneId

/**
 * One Autosens of this phone (ADR 0074): the dynamic ISF by TDD, the local Autosens and their hybrid, computed together
 * at one instant by the single engine. [adjustment] is what the bolus receives, as Legacy passes `autosens_ratio` and
 * `autosens_reason` to its core: the hybrid ratio, also when it is the neutral 1.0 with its reason.
 */
internal data class AutosensRun(
    val atEpochMs: Long,
    val settings: AutosensProfile.On,
    val dynamic: DynamicIsfResult,
    val local: LocalAutosensResult,
    val hybrid: HybridAutosensResult,
) {
    val adjustment: SensitivityAdjustment.Applied get() = hybrid.toSensitivityAdjustment()
}

/**
 * The registers an Autosens-on result read besides the dose ledger (ADR 0074), part of
 * [TestCalculationDependencies]: a new meal or basal dose makes Bolo calculate again.
 */
internal data class AutosensDependencies(val meals: MealLogRead?, val basal: BasalLogRead?)

/**
 * ADR 0074: what Autosens reads, all of it from this phone, modelled on «Comprobar ISF» (ADR 0059). Legacy reads its
 * Nightscout treatments and readings, its `basal_dose` table and its settings; Next reads its dose ledger, its meal
 * log, the readings the Dexcom log shows, its basal log and Ajustes → Cálculo. Nothing is filled in: a register that is
 * unread, unreadable or not started, a closed Dexcom gate, a missing zone or unit make the input unavailable with its
 * cause, and the engine says what that blocks. A register younger than a window computes with what it has (ADR 0055).
 *
 * This is the only calculation use case that reads the basal log (ADR 0046 keeps every other one away from it): the
 * dynamic ISF counts the basal doses in the daily dose, as Legacy's `_get_real_basal_doses`. Basal still never enters
 * the IOB, the COB, the forecast or a step of the bolus.
 */
internal object AutosensInputs {
    private const val MS_PER_MINUTE = 60_000L
    private const val MS_PER_HOUR = 3_600_000L
    private const val MS_PER_DAY = 86_400_000L

    /** Readings the local Autosens reads: its 24 hours and 15 minutes more (Legacy `start_calcs - 15 min`). */
    const val READINGS_WINDOW_MS: Long =
        LocalAutosensRules.WINDOW_HOURS * MS_PER_HOUR + LocalAutosensRules.READINGS_EXTRA_MINUTES * MS_PER_MINUTE

    /** Treatments the local Autosens reads: its 24 hours and 8 more (Legacy `data_start`). */
    const val TREATMENTS_WINDOW_MS: Long =
        (LocalAutosensRules.WINDOW_HOURS + LocalAutosensRules.TREATMENTS_EXTRA_HOURS) * MS_PER_HOUR

    /** Boluses the dynamic ISF reads: Legacy `start_7d`. */
    const val BOLUS_WINDOW_MS: Long = DynamicIsfRules.HISTORY_DAYS * MS_PER_DAY

    /** The readings are in mg/dL and nothing is converted: a profile in mmol/L leaves the local Autosens without ISF. */
    const val GLUCOSE_UNIT_NOT_MG_DL = "autosens.glucose_unit.not_mg_dl"
    const val BASAL_READ_PENDING = "autosens.basal.read_pending"
    const val BASAL_UNREADABLE = "autosens.basal.unreadable"

    /** Prefix of the register causes: `autosens.doses.unreadable`, `autosens.meals.tracking_not_started`… */
    const val CAUSE_PREFIX = "autosens"

    /**
     * The Autosens switch of the latest settings version (ADR 0072). A profile that is not read yet, unreadable or
     * missing is [AutosensProfile.Unavailable] with the profile's own cause: the bolus then runs without Autosens.
     */
    fun settings(profile: ProfileGateState?): AutosensProfile = when (profile) {
        null, ProfileGateState.ReadPending -> AutosensProfile.Unavailable("profile.read.pending")
        is ProfileGateState.Unreadable -> AutosensProfile.Unavailable("profile.unreadable")
        is ProfileGateState.Missing -> AutosensProfile.Unavailable("profile.missing")
        is ProfileGateState.Evaluated -> AutosensSettings.read(profile.latest.content)
    }

    /** The registers a Bolo result depends on through Autosens; null with the switch off or unknown. */
    fun dependencies(profile: ProfileGateState?, meals: MealLogRead?, basal: BasalLogRead?): AutosensDependencies? =
        if (settings(profile) is AutosensProfile.On) AutosensDependencies(meals, basal) else null

    /** What the bolus receives: the hybrid with Autosens on, [SensitivityAdjustment.Off] otherwise (off or unknown). */
    fun adjustment(run: AutosensRun?): SensitivityAdjustment = run?.adjustment ?: SensitivityAdjustment.Off

    /** The three rules at [nowEpochMs], or null when the switch is not on: nothing is computed then. */
    fun run(nowEpochMs: Long, profile: ProfileGateState?, doses: LedgerRead?, meals: MealLogRead?, basal: BasalLogRead?,
            chart: GlucoseChartPresentation): AutosensRun? {
        val settings = settings(profile) as? AutosensProfile.On ?: return null
        val dynamic = DynamicIsf.calculate(dynamic(nowEpochMs, profile, settings, doses, basal))
        val local = LocalAutosens.calculate(local(nowEpochMs, profile, settings, doses, meals, chart))
        val hybrid = HybridAutosens.combine(HybridAutosensRequest(dynamic, local, ratio(settings.minRatio.text),
            ratio(settings.maxRatio.text)))
        return AutosensRun(nowEpochMs, settings, dynamic, local, hybrid)
    }

    /**
     * The local Autosens request: the readings the Dexcom chart shows from 24 h 15 min ago, each with its minute in the
     * profile's zone; the dose ledger and the meal log as the treatments of «Comprobar ISF», from 32 h ago; the insulin
     * action, the ISF and carbohydrate-ratio segments of the profile and the absorption and limits of Autosens. Basal
     * lives in another register and never enters, so Legacy's exclusion of insulin notes with a basal word has nothing
     * to exclude here.
     */
    fun local(nowEpochMs: Long, profile: ProfileGateState?, settings: AutosensProfile.On, doses: LedgerRead?,
              meals: MealLogRead?, chart: GlucoseChartPresentation): LocalAutosensRequest {
        val zone = IsfCheckInputs.zone(profile)
        return LocalAutosensRequest(
            nowEpochMs = nowEpochMs,
            readings = readings(nowEpochMs, chart, zone),
            treatments = when (zone) {
                is Input.Unavailable -> zone
                is Input.Provided -> when (val read = IsfCheckInputs.treatments(doses, meals, zone.value,
                    TestCalculation.novoRapidPeak(profile), CAUSE_PREFIX)) {
                    is Input.Unavailable -> read
                    is Input.Provided -> Input.Provided(read.value.filter { it.atEpochMs >= nowEpochMs - TREATMENTS_WINDOW_MS }
                        .map { AutosensTreatment(it.id, it.atEpochMs, it.insulinU, it.carbsG, it.notes, it.ownPeakMinutes) })
                }
            },
            action = TestCalculation.insulinAction(profile),
            sensitivity = segments(profile, ProfileParameter.INSULIN_SENSITIVITY, needsMgDl = true),
            carbRatio = segments(profile, ProfileParameter.CARB_RATIO, needsMgDl = false),
            carbAbsorptionMinutes = Input.Provided(settings.carbAbsorptionMinutes.toDouble()),
            minRatio = ratio(settings.minRatio.text),
            maxRatio = ratio(settings.maxRatio.text),
        )
    }

    /**
     * The dynamic ISF request: the doses of the ledger of the last seven days; the basal doses of the basal log by day,
     * where day `d` is the date `d` days before today in the profile's zone and, when a day has several doses in force,
     * all of them are added (ADR 0082; Legacy keeps one entry per date, Next's basal log holds every dose of a split
     * basal); a day without a noted dose is absent. Next has no
     * basal schedule in units (the basal reminder of ADR 0051 keeps only a time), so the schedule is a declared `0`.
     * The typical daily dose left blank is a declared «none»: the engine then takes the week's average, as Legacy.
     */
    fun dynamic(nowEpochMs: Long, profile: ProfileGateState?, settings: AutosensProfile.On, doses: LedgerRead?,
                basal: BasalLogRead?): DynamicIsfRequest = DynamicIsfRequest(
        nowEpochMs = nowEpochMs,
        boluses = boluses(nowEpochMs, doses),
        realBasalByDaysAgo = basalByDaysAgo(nowEpochMs, IsfCheckInputs.zone(profile), basal),
        scheduleBasalSumU = Input.Provided(0.0),
        typicalTddU = when (val tdd = settings.typicalDailyDose) {
            is SettingRead.Provided -> Input.Provided(tdd.value.text.toDouble())
            is SettingRead.Unavailable -> if (tdd.cause.endsWith(".not_configured")) Input.Provided(null)
                else Input.Unavailable(tdd.cause)
        },
        minRatio = ratio(settings.minRatio.text),
        maxRatio = ratio(settings.maxRatio.text),
    )

    /** The readings the chart shows inside the window, with their minute in the profile's zone. */
    fun readings(nowEpochMs: Long, chart: GlucoseChartPresentation, zone: Input<ZoneId>): Input<List<AutosensReading>> {
        val shown = when (val glucose = IsfCheckInputs.glucose(chart)) {
            is Input.Unavailable -> return glucose
            is Input.Provided -> glucose.value
        }
        val inZone = when (zone) {
            is Input.Unavailable -> return zone
            is Input.Provided -> zone.value
        }
        return Input.Provided(shown.filter { it.atEpochMs in nowEpochMs - READINGS_WINDOW_MS..nowEpochMs }.map {
            AutosensReading(it.atEpochMs, Instant.ofEpochMilli(it.atEpochMs).atZone(inZone).let { local ->
                local.hour * 60 + local.minute
            }, it.mgDl)
        })
    }

    /** Every dose of the ledger of the last seven days, as Legacy counts `insulin or 0` of every treatment. */
    fun boluses(nowEpochMs: Long, doses: LedgerRead?): Input<List<TddBolus>> = when (doses) {
        null -> Input.Unavailable("$CAUSE_PREFIX.doses.read_pending")
        is LedgerRead.Failed -> Input.Unavailable("$CAUSE_PREFIX.doses.unreadable")
        is LedgerRead.Available -> if (doses.state.trackingSinceEpochMs == null) {
            Input.Unavailable("$CAUSE_PREFIX.doses.tracking_not_started")
        } else if (doses.state.doses.any { it.takenAtEpochMs > nowEpochMs }) {
            // ADR 0082: a dose dated after now would count in today's insulin; the IOB blocks on it too.
            Input.Unavailable("$CAUSE_PREFIX.doses.future_dose")
        } else Input.Provided(doses.state.doses.filter { it.takenAtEpochMs >= nowEpochMs - BOLUS_WINDOW_MS }
            .sortedBy { it.takenAtEpochMs }.map { TddBolus(it.takenAtEpochMs, it.unitsText.toDouble()) })
    }

    /**
     * Basal doses in force by `days_ago`. The basal log has no «started» mark: a log that reads answers for itself, and
     * a day without a dose is absent from the map (the engine then uses the schedule, the typical dose or nothing, as
     * Legacy). An unread or unreadable log, or a missing zone, is unavailable, never an empty map.
     */
    fun basalByDaysAgo(nowEpochMs: Long, zone: Input<ZoneId>, basal: BasalLogRead?): Input<Map<Int, Double>> {
        val state = when (basal) {
            null -> return Input.Unavailable(BASAL_READ_PENDING)
            is BasalLogRead.Failed -> return Input.Unavailable(BASAL_UNREADABLE)
            is BasalLogRead.Available -> basal.state
        }
        val today = when (zone) {
            is Input.Unavailable -> return zone
            is Input.Provided -> Instant.ofEpochMilli(nowEpochMs).atZone(zone.value).toLocalDate()
        }
        return Input.Provided(buildMap {
            for (daysAgo in 0 until DynamicIsfRules.HISTORY_DAYS) {
                val date = today.minusDays(daysAgo.toLong()).toString()
                // ADR 0082: the basal of a day is every dose in force noted for it, not only the latest one.
                state.doses.filter { it.effectiveDate == date }.takeIf { it.isNotEmpty() }
                    ?.let { doses -> put(daysAgo, doses.sumOf { it.unitsText.toDouble() }) }
            }
        })
    }

    /** ISF or carbohydrate-ratio segments of the latest version; the ISF only in mg/dL, the unit of the readings. */
    private fun segments(profile: ProfileGateState?, parameter: ProfileParameter, needsMgDl: Boolean): Input<List<SegmentValue>> {
        val content = when (profile) {
            null, ProfileGateState.ReadPending -> return Input.Unavailable("profile.read.pending")
            is ProfileGateState.Unreadable -> return Input.Unavailable("profile.unreadable")
            is ProfileGateState.Missing -> return Input.Unavailable("profile.missing")
            is ProfileGateState.Evaluated -> profile.latest.content
        }
        if (needsMgDl) when (val unit = content.glucoseUnit) {
            Setting.NotConfigured -> return Input.Unavailable("profile.glucose_unit.not_configured")
            is Setting.Declared -> if (unit.value != GlucoseUnit.MG_DL) return Input.Unavailable(GLUCOSE_UNIT_NOT_MG_DL)
        }
        return Input.Provided(TestCalculation.segments(content.schedule(parameter)))
    }

    /**
     * The ISF the profile applies at [atEpochMs] and the stretch of the day it covers, for the Autosens advisor:
     * Legacy takes the ISF of the current meal slot with a `30.0` default; Next takes the profile segment of that local
     * minute and has no default. Null with a cause when there is none.
     */
    fun currentIsf(profile: ProfileGateState?, atEpochMs: Long): Pair<Input<Double>, IntRange?> {
        val content = when (profile) {
            null, ProfileGateState.ReadPending -> return Input.Unavailable("profile.read.pending") to null
            is ProfileGateState.Unreadable -> return Input.Unavailable("profile.unreadable") to null
            is ProfileGateState.Missing -> return Input.Unavailable("profile.missing") to null
            is ProfileGateState.Evaluated -> profile.latest.content
        }
        when (val unit = content.glucoseUnit) {
            Setting.NotConfigured -> return Input.Unavailable("profile.glucose_unit.not_configured") to null
            is Setting.Declared -> if (unit.value != GlucoseUnit.MG_DL) return Input.Unavailable(GLUCOSE_UNIT_NOT_MG_DL) to null
        }
        val minute = when (val local = TestCalculation.localMinute(profile, atEpochMs)) {
            is Input.Unavailable -> return local to null
            is Input.Provided -> local.value
        }
        val segment = content.schedule(ProfileParameter.INSULIN_SENSITIVITY).segments
            .firstOrNull { minute >= it.startMinute && minute < it.endMinute }
            ?: return Input.Unavailable("profile.sensitivity.segments_invalid") to null
        val stretch = segment.startMinute until segment.endMinute
        return when (val value = segment.value) {
            ProfileValue.NotConfigured -> Input.Unavailable(ISF_NOT_CONFIGURED) to stretch
            is ProfileValue.Entered -> Input.Provided(value.decimal.text.toDouble()) to stretch
        }
    }

    const val ISF_NOT_CONFIGURED = "autosens.advisor.isf_not_configured"

    /**
     * ADR 0079: the TDD a sick-day supplement is a percentage of, read whatever the Autosens switch says: the usual
     * daily dose of Ajustes → Cálculo when declared, else the mean of the last seven days of the dose ledger and the
     * basal log, bucketed as the dynamic ISF does ([SickDayTddRule]). This is the basal reading of ADR 0074 §1 for one
     * more consumer, still inside this file. The register causes take the `sick.tdd` prefix; nothing is filled in.
     */
    fun sickDayTdd(nowEpochMs: Long, profile: ProfileGateState?, doses: LedgerRead?, basal: BasalLogRead?): Input<SickDayTdd> {
        val usual: Input<Double?> = when (profile) {
            null, ProfileGateState.ReadPending -> Input.Unavailable("profile.read.pending")
            is ProfileGateState.Unreadable -> Input.Unavailable("profile.unreadable")
            is ProfileGateState.Missing -> Input.Unavailable("profile.missing")
            is ProfileGateState.Evaluated -> when (val tdd = AutosensSettings.typicalDailyDose(profile.latest.content)) {
                is SettingRead.Provided -> Input.Provided(tdd.value.text.toDouble())
                // Not declared, or a version saved before the field existed: the week's mean decides.
                is SettingRead.Unavailable -> if (tdd.cause.endsWith(".not_configured") || tdd.cause.endsWith(".not_in_schema")) {
                    Input.Provided(null)
                } else Input.Unavailable(tdd.cause)
            }
        }
        return when (val resolved = SickDayTddRule.resolve(nowEpochMs, usual, boluses(nowEpochMs, doses),
            basalByDaysAgo(nowEpochMs, IsfCheckInputs.zone(profile), basal))) {
            is Input.Provided -> resolved
            is Input.Unavailable -> Input.Unavailable(resolved.cause.replaceFirst(Regex("^$CAUSE_PREFIX\\."), "sick.tdd."))
        }
    }

    private fun ratio(text: String): Input<Double> = Input.Provided(text.toDouble())
}
