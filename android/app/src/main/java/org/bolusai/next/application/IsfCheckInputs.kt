package org.bolusai.next.application

import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.isfcheck.IsfBucketSpec
import org.bolusai.engine.isfcheck.IsfCheck
import org.bolusai.engine.isfcheck.IsfCheckRequest
import org.bolusai.engine.isfcheck.IsfCheckResult
import org.bolusai.engine.isfcheck.IsfCheckRules
import org.bolusai.engine.isfcheck.IsfGlucose
import org.bolusai.engine.isfcheck.IsfTreatment
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealLogRead
import org.bolusai.profile.GlucoseUnit
import org.bolusai.profile.ProfileGateState
import org.bolusai.profile.ProfileParameter
import org.bolusai.profile.ProfileValue
import org.bolusai.profile.Setting
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId

/**
 * ADR 0059: what «Comprobar ISF» reads, all of it from this phone. Legacy reads Nightscout treatments and readings;
 * Next reads its dose ledger, its meal log, the readings the Dexcom log shows and the calculation settings. Nothing is
 * filled in: a register that is unread, unreadable or not started, a closed Dexcom gate, a missing zone, unit or
 * insulin action make the check unavailable with their cause. A register that is younger than the analysed days
 * computes with what it has (ADR 0055).
 */
internal object IsfCheckInputs {
    private const val MS_PER_HOUR = 3_600_000L

    /** Span of readings the check asks for: the analysed days and four more hours, as Legacy's `sgv_start`. */
    fun glucoseWindowMs(days: Int): Long = (days * 24L + IsfCheckRules.SETTLE_HOURS) * MS_PER_HOUR

    fun run(nowEpochMs: Long, days: Int, profile: ProfileGateState?, doses: LedgerRead?, meals: MealLogRead?,
            chart: GlucoseChartPresentation): IsfCheckResult = IsfCheck.run(request(nowEpochMs, days, profile, doses, meals, chart))

    fun request(nowEpochMs: Long, days: Int, profile: ProfileGateState?, doses: LedgerRead?, meals: MealLogRead?,
                chart: GlucoseChartPresentation): IsfCheckRequest {
        val zone = zone(profile)
        return IsfCheckRequest(nowEpochMs, days, TestCalculation.insulinAction(profile),
            when (zone) {
                is Input.Unavailable -> zone
                is Input.Provided -> treatments(doses, meals, zone.value, TestCalculation.novoRapidPeak(profile))
            },
            glucose(chart), buckets(profile))
    }

    /** The zone of the profile, the one its schedules are written in. Never the phone's, never a default. */
    fun zone(profile: ProfileGateState?): Input<ZoneId> = when (profile) {
        null, ProfileGateState.ReadPending -> Input.Unavailable("profile.read.pending")
        is ProfileGateState.Unreadable -> Input.Unavailable("profile.unreadable")
        is ProfileGateState.Missing -> Input.Unavailable("profile.missing")
        is ProfileGateState.Evaluated -> when (val declared = profile.latest.content.timeZone) {
            Setting.NotConfigured -> Input.Unavailable("profile.time_zone.not_configured")
            is Setting.Declared -> try {
                Input.Provided(ZoneId.of(declared.value.id))
            } catch (_: DateTimeException) {
                Input.Unavailable("profile.time_zone.unrecognized")
            }
        }
    }

    /**
     * Doses and meals as the treatments Legacy reads, newest first. A dose carries the carbohydrates of the meals
     * noted with it (bolus_ai's «meal bolus»); a meal noted alone, or moved to another instant than its dose, is a
     * note of carbohydrates of its own. Voided and replaced notes are not read. Basal lives in another register and
     * never enters. [causePrefix] names the reader in the causes (`isf_check.doses.unreadable`); ADR 0074 reads the
     * same treatments for Autosens with `autosens`.
     */
    fun treatments(doses: LedgerRead?, meals: MealLogRead?, zone: ZoneId, novoRapidPeak: Int,
                   causePrefix: String = "isf_check"):
        Input<List<IsfTreatment>> {
        val ledger = when (doses) {
            null -> return Input.Unavailable("$causePrefix.doses.read_pending")
            is LedgerRead.Failed -> return Input.Unavailable("$causePrefix.doses.unreadable")
            is LedgerRead.Available -> doses.state
        }
        val log = when (meals) {
            null -> return Input.Unavailable("$causePrefix.meals.read_pending")
            is MealLogRead.Failed -> return Input.Unavailable("$causePrefix.meals.unreadable")
            is MealLogRead.Available -> meals.state
        }
        if (ledger.trackingSinceEpochMs == null) return Input.Unavailable("$causePrefix.doses.tracking_not_started")
        if (log.trackingSinceEpochMs == null) return Input.Unavailable("$causePrefix.meals.tracking_not_started")
        fun minute(epochMs: Long): Int = Instant.ofEpochMilli(epochMs).atZone(zone).let { it.hour * 60 + it.minute }
        val doseIds = ledger.doses.map { it.eventId }.toSet()
        val withDose = log.meals.filter { it.doseEventId in doseIds }.groupBy { it.doseEventId }
        val fromDoses = ledger.doses.map { dose ->
            val carbs = withDose[dose.eventId]?.let { linked -> linked.fold(0.0) { sum, meal -> sum + meal.carbsText.toDouble() } }
            IsfTreatment(dose.eventId, dose.takenAtEpochMs, minute(dose.takenAtEpochMs), dose.unitsText.toDouble(), carbs,
                notes(dose.note, dose.modes.map { it.code }), TestCalculation.ownPeak(dose.insulinUsed, novoRapidPeak))
        }
        val doseAt = ledger.doses.associate { it.eventId to it.takenAtEpochMs }
        val fromMeals = log.meals.filter { it.doseEventId !in doseIds || doseAt[it.doseEventId] != it.takenAtEpochMs }.map { meal ->
            IsfTreatment("meal:${meal.eventId}", meal.takenAtEpochMs, minute(meal.takenAtEpochMs), null,
                meal.carbsText.toDouble(), notes(meal.note, meal.modes.map { it.code }))
        }
        return Input.Provided((fromDoses + fromMeals).sortedByDescending { it.atEpochMs })
    }

    /**
     * ADR 0079: the note of a record and the codes of the temporary modes it was noted under (`sick`, `alcohol`). They
     * are the very words Legacy looks for in its notes, so a record of a sick or alcohol day is left out of «Comprobar
     * ISF» and Autosens by the rules the engine already ports, without a rule of its own. Without modes the note is
     * exactly the user's.
     */
    fun notes(note: String?, modes: List<String>): String? =
        if (modes.isEmpty()) note else (listOfNotNull(note) + modes).joinToString(" ")

    /** The readings the chart shows: conflicts and values outside the producer interval are already left out. */
    fun glucose(chart: GlucoseChartPresentation): Input<List<IsfGlucose>> = when (chart) {
        is GlucoseChartPresentation.Unavailable -> Input.Unavailable("glucose.${chart.cause.code}")
        is GlucoseChartPresentation.Series -> Input.Provided(chart.points.map { IsfGlucose(it.measuredAtEpochMs, it.valueMgDl) })
    }

    /**
     * Legacy's four stretches of the day, each with the ISF the profile applies in it. Next has no meal slots: where
     * the profile changes its ISF inside a stretch, the stretch is cut there, so every piece is compared with one
     * value. A piece without a configured ISF stays without one. The comparison is in mg/dL, the unit of the readings:
     * a profile in another unit is not converted.
     */
    fun buckets(profile: ProfileGateState?): Input<List<IsfBucketSpec>> {
        val content = when (profile) {
            null, ProfileGateState.ReadPending -> return Input.Unavailable("profile.read.pending")
            is ProfileGateState.Unreadable -> return Input.Unavailable("profile.unreadable")
            is ProfileGateState.Missing -> return Input.Unavailable("profile.missing")
            is ProfileGateState.Evaluated -> profile.latest.content
        }
        when (val unit = content.glucoseUnit) {
            Setting.NotConfigured -> return Input.Unavailable("profile.glucose_unit.not_configured")
            is Setting.Declared -> if (unit.value != GlucoseUnit.MG_DL) return Input.Unavailable("isf_check.glucose_unit.not_mg_dl")
        }
        val segments = content.schedule(ProfileParameter.INSULIN_SENSITIVITY).segments
        return Input.Provided(IsfCheckRules.LEGACY_BUCKETS.flatMap { (key, from, to) ->
            val pieces = mutableListOf<Triple<Int, Int, Double?>>()
            for (segment in segments.filter { it.startMinute < to && it.endMinute > from }) {
                val isf = when (val value = segment.value) {
                    ProfileValue.NotConfigured -> null
                    is ProfileValue.Entered -> value.decimal.text.toDouble()
                }
                val start = maxOf(from, segment.startMinute)
                val end = minOf(to, segment.endMinute)
                val last = pieces.lastOrNull()
                // Two neighbouring segments with the same value are one stretch for the comparison.
                if (last != null && last.second == start && last.third == isf) pieces[pieces.size - 1] = Triple(last.first, end, isf)
                else pieces += Triple(start, end, isf)
            }
            pieces.map { (start, end, isf) -> IsfBucketSpec(bucketKey(key, start, end), start, end, isf) }
        })
    }

    /** `madrugada_0_360`: the Legacy stretch it belongs to and its own minutes. */
    fun bucketKey(legacyKey: String, fromMinute: Int, toMinute: Int): String = "${legacyKey}_${fromMinute}_$toMinute"
}
