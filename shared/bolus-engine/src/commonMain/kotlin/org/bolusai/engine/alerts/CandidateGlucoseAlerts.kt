package org.bolusai.engine.alerts

import kotlin.math.max
import kotlin.math.round

/**
 * Provenance of the candidate glucose alerts (ADR 0053): bolus_ai's glucose companion, observed in Legacy and not
 * approved. [VALIDATION] stays pending. Owner decision of 2026-12-04: keep these alerts, delivered as local phone
 * notifications instead of Telegram. Every number below is a Legacy literal of [LEGACY_SOURCE]; none is Next's own.
 */
public object CandidateGlucoseAlertRules {
    public const val ID: String = "legacy-companion-candidate-v1"
    public const val LEGACY_REPOSITORY: String = "DanielGTdiabetes/bolus_ai"
    public const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    public const val LEGACY_SOURCE: String =
        "backend/app/services/companion_service.py::evaluate_companion_state, list_active_episodes, " +
            "episodes_due_for_notification, act_on_episode; backend/app/bot/proactive.py::companion_check"
    public const val VALIDATION: String = "pending"

    /** `client.get_sgv_range(now - timedelta(minutes=60), now, count=30)`. */
    public const val WINDOW_MS: Long = 3_600_000L
    /** `latest.date - item.date <= 30 * 60 * 1000`. */
    public const val SLOPE_SPAN_MS: Long = 1_800_000L
    /** `if elapsed >= 5`. */
    public const val SLOPE_MIN_ELAPSED_MINUTES: Double = 5.0
    /** `predicted = round(current_bg + slope * 20)`. */
    public const val PREDICTION_MINUTES: Double = 20.0
    /** `if age_min > 15`. */
    public const val STALE_AFTER_MINUTES: Double = 15.0
    /** `low_risk = current_bg <= 75 or predicted < 70`. */
    public const val LOW_AT_OR_BELOW_MGDL: Int = 75
    public const val PREDICTED_LOW_BELOW_MGDL: Int = 70
    /** `current_bg >= 80 and slope > -0.5`. */
    public const val RECOVERY_AT_OR_ABOVE_MGDL: Int = 80
    public const val RECOVERY_SLOPE_ABOVE: Double = -0.5
    /** `current_bg >= 180`, with `len(usable) >= 3` and at least 3 of `usable[-4:]` at or above 180. */
    public const val HIGH_AT_OR_ABOVE_MGDL: Int = 180
    public const val SUSTAINED_MIN_READINGS: Int = 3
    public const val SUSTAINED_LAST_READINGS: Int = 4
    public const val SUSTAINED_HIGH_READINGS: Int = 3
    /** `slope >= 1.5 and predicted >= 160`; `slope <= -1.5 and predicted <= 90`. */
    public const val RAPID_SLOPE_MGDL_PER_MIN: Double = 1.5
    public const val RISE_PREDICTED_AT_OR_ABOVE_MGDL: Int = 160
    public const val DROP_PREDICTED_AT_OR_BELOW_MGDL: Int = 90
    /** `carbs >= 15`, `90 <= meal_age <= 240`, expiry `created_at + timedelta(hours=5)`. */
    public const val POSTMEAL_MIN_CARBS_GRAMS: Double = 15.0
    public const val POSTMEAL_FROM_MINUTES: Double = 90.0
    public const val POSTMEAL_TO_MINUTES: Double = 240.0
    public const val POSTMEAL_EXPIRY_MS: Long = 18_000_000L
    /** Meals are grouped by `(round(created.timestamp() / 300), round(carbs))`. */
    public const val POSTMEAL_GROUP_SECONDS: Double = 300.0
    /** `expires_at=now + timedelta(minutes=45)`. */
    public const val RECOVERY_EXPIRY_MS: Long = 2_700_000L
    /** `_sustained_high_guidance`: `if iob_u >= 0.5`. */
    public const val ACTIVE_INSULIN_AT_OR_ABOVE_UNITS: Double = 0.5
    /** The "🔕 30 min" button of `companion_check` and the API default `snooze_minutes = 30`. */
    public const val SNOOZE_MINUTES: Int = 30
}

/** One shown reading: its measurement time and the producer value in mg/dL, never converted. */
public data class AlertReading(public val measuredAtEpochMs: Long, public val mgDl: Int)

/** The readings of the last [CandidateGlucoseAlertRules.WINDOW_MS], or why there are none to read. */
public sealed interface AlertGlucose {
    public data class Readings(public val readings: List<AlertReading>) : AlertGlucose
    public data class Unavailable(public val cause: String) : AlertGlucose {
        init { require(cause.isNotBlank() && '\n' !in cause) { "engine.alerts.invalid_cause" } }
    }
}

/** The active insulin at the instant, or why it is not known. Unknown is never `0 U`. */
public sealed interface AlertIob {
    public data class Known(public val units: Double) : AlertIob {
        init { require(units.isFinite() && units >= 0.0) { "engine.alerts.invalid_iob" } }
    }
    public data class Unknown(public val cause: String) : AlertIob {
        init { require(cause.isNotBlank() && '\n' !in cause) { "engine.alerts.invalid_cause" } }
    }
}

/** One recorded meal with its carbohydrates. */
public data class AlertMeal(public val id: String, public val eatenAtEpochMs: Long, public val carbsGrams: Double) {
    init {
        require(id.isNotBlank() && '\n' !in id && ':' !in id) { "engine.alerts.invalid_meal_id" }
        require(carbsGrams.isFinite() && carbsGrams >= 0.0) { "engine.alerts.invalid_carbs" }
    }
}

/** The recorded meals, or why they cannot be read. An unreadable log is never an empty one. */
public sealed interface AlertMeals {
    public data class Known(public val meals: List<AlertMeal>) : AlertMeals
    public data class Unknown(public val cause: String) : AlertMeals {
        init { require(cause.isNotBlank() && '\n' !in cause) { "engine.alerts.invalid_cause" } }
    }
}

/**
 * Everything one evaluation reads. [nowEpochMs] is injected: the engine has no clock.
 *
 * [raisedLowAtOrBelowMgDl] is the higher low limit in force at [nowEpochMs] when the user noted exercise and asked to be
 * warned earlier (ADR 0115). The caller decides it; null, the default, is exactly the rules of ADR 0053.
 */
public data class AlertInput(
    public val nowEpochMs: Long,
    public val glucose: AlertGlucose,
    public val iob: AlertIob,
    public val meals: AlertMeals,
    public val raisedLowAtOrBelowMgDl: Int? = null,
) {
    init {
        require(raisedLowAtOrBelowMgDl == null ||
            raisedLowAtOrBelowMgDl > CandidateGlucoseAlertRules.LOW_AT_OR_BELOW_MGDL) { "engine.alerts.raised_low_not_above_rule" }
    }
}

public enum class AlertKind(public val code: String) {
    HYPO_RISK("hypo_risk"),
    HYPO_RECOVERY("hypo_recovery"),
    SUSTAINED_HIGH("sustained_high"),
    RAPID_RISE("rapid_rise"),
    RAPID_DROP("rapid_drop"),
    POSTMEAL_HIGH("postmeal_high"),
    DATA_QUALITY("data_quality"),
}

/** `SEVERITY_ORDER`: lower [order] is more urgent. */
public enum class AlertSeverity(public val code: String, public val order: Int) {
    CRITICAL("critical", 0),
    HIGH("high", 1),
    MEDIUM("medium", 2),
    INFO("info", 3),
}

public enum class AlertStatus(public val code: String) {
    OPEN("open"),
    NOTIFIED("notified"),
    SNOOZED("snoozed"),
    MONITORING("monitoring"),
    DISMISSED("dismissed"),
    RESOLVED("resolved"),
    EXPIRED("expired");

    /** `ACTIVE_STATUSES`. */
    public val active: Boolean get() = this == OPEN || this == NOTIFIED || this == SNOOZED || this == MONITORING
}

/** Where the episode's action leads: Legacy's `route`. */
public enum class AlertRoute(public val code: String) {
    FORECAST("forecast"),
    BOLUS("bolus"),
    DIAGNOSTICS("diagnostics"),
}

/**
 * Which text the episode shows. Legacy keeps the text in the row; Next keeps this code and the platform writes the
 * words, so the engine carries no language.
 */
public enum class AlertVariant(public val code: String) {
    HYPO_RISK("hypo_risk"),
    /** Next only (ADR 0115): not yet low by the fixed rules, but at or below [AlertInput.raisedLowAtOrBelowMgDl]. */
    HYPO_RISK_EXERCISE("hypo_risk.exercise"),
    HYPO_RECOVERY("hypo_recovery"),
    /** Legacy, `iob_u >= 0.5`: do not add another correction now. */
    HIGH_WAIT_ACTIVE_INSULIN("sustained_high.wait_active_insulin"),
    /** Legacy, `iob_u < 0.5`: little active insulin, a correction may be reviewed in the calculator. */
    HIGH_REVIEW_POSSIBLE("sustained_high.review_possible"),
    /** Next only: the active insulin is not known, so neither of Legacy's two pieces of advice is given. */
    HIGH_ACTIVE_INSULIN_UNKNOWN("sustained_high.active_insulin_unknown"),
    RAPID_RISE("rapid_rise"),
    RAPID_DROP("rapid_drop"),
    POSTMEAL_HIGH("postmeal_high"),
    STALE_READING("data_quality.stale_cgm"),
    SOURCE_UNAVAILABLE("data_quality.source_unavailable"),
}

/**
 * One real-world situation across evaluations: Legacy's `CompanionEpisode`, unique by [fingerprint]. [detail] is the
 * age in whole minutes of a stale reading, the cause of an unavailable source or the raised low limit in mg/dL of
 * [AlertVariant.HYPO_RISK_EXERCISE]; nothing else.
 */
public data class AlertEpisode(
    public val id: String,
    public val fingerprint: String,
    public val kind: AlertKind,
    public val severity: AlertSeverity,
    public val status: AlertStatus,
    public val variant: AlertVariant,
    public val route: AlertRoute,
    public val detail: String?,
    public val openedAtEpochMs: Long,
    public val updatedAtEpochMs: Long,
    public val lastNotifiedAtEpochMs: Long?,
    public val acknowledgedAtEpochMs: Long?,
    public val snoozedUntilEpochMs: Long?,
    public val resolvedAtEpochMs: Long?,
    public val expiresAtEpochMs: Long?,
) {
    init {
        require(id.isNotBlank() && '\n' !in id) { "engine.alerts.invalid_episode_id" }
        require(fingerprint.startsWith(kind.code + ":")) { "engine.alerts.fingerprint_kind_mismatch" }
    }
}

/** `CompanionPreference.mode`: which severities reach the phone. */
public enum class AlertMode(public val code: String) {
    /** «Solo urgente»: critical only. */
    QUIET("quiet"),
    /** «Equilibrado»: critical and high. */
    BALANCED("balanced"),
    /** «Muy pendiente»: every severity. */
    ACTIVE("active"),
}

/**
 * `CompanionPreference`, declared by the user: there is no default. Quiet hours are minutes of the local day; an equal
 * start and end is refused (Legacy would read it as quiet all day). Repeats are whole minutes.
 */
public data class AlertPreferences(
    public val enabled: Boolean,
    public val mode: AlertMode,
    public val quietStartMinute: Int,
    public val quietEndMinute: Int,
    public val repeatCriticalMinutes: Int,
    public val repeatHighMinutes: Int,
) {
    init {
        require(quietStartMinute in 0 until MINUTES_PER_DAY && quietEndMinute in 0 until MINUTES_PER_DAY) {
            "engine.alerts.quiet_hours_out_of_day"
        }
        require(quietStartMinute != quietEndMinute) { "engine.alerts.quiet_hours_equal" }
        require(repeatCriticalMinutes > 0 && repeatHighMinutes > 0) { "engine.alerts.repeat_not_positive" }
    }

    public companion object {
        public const val MINUTES_PER_DAY: Int = 1440
    }
}

/** Legacy's `snapshot["state"]`. */
public enum class AlertState(public val code: String) {
    UNAVAILABLE("unavailable"),
    STABLE("stable"),
    WATCHING("watching"),
    NEEDS_ATTENTION("needs_attention"),
}

/**
 * What the evaluation saw. [currentMgDl], [slopeMgDlPerMinute], [predicted20MinMgDl] and [dataAgeMinutes] are null
 * without readings. [predicted20MinMgDl] is Legacy's straight-line value; it is shown nowhere as a forecast.
 */
public data class AlertSnapshot(
    public val state: AlertState,
    public val currentMgDl: Int?,
    public val slopeMgDlPerMinute: Double?,
    public val predicted20MinMgDl: Int?,
    public val dataAgeMinutes: Double?,
    public val latestMeasuredAtEpochMs: Long?,
)

/** One evaluation: every stored episode after it, what was seen and the one episode to notify now, if any. */
public data class AlertCycle(
    public val episodes: List<AlertEpisode>,
    public val snapshot: AlertSnapshot,
    public val notify: AlertEpisode?,
    public val ruleSetId: String = CandidateGlucoseAlertRules.ID,
) {
    /** The alerts are informative: they never become an input of a dose. */
    public val usableForTreatment: Boolean get() = false
}

public enum class AlertAction(public val code: String) {
    ACKNOWLEDGE("acknowledge"),
    SNOOZE("snooze"),
    DISMISS("dismiss"),
}

/**
 * Single implementation of bolus_ai's glucose companion (ADR 0053). Deterministic and pure: the clock, the local time
 * of day and the identities of new episodes are injected. One [cycle] is Legacy's `companion_check`: evaluate, update
 * the episodes, and deliver at most one, the most urgent that is due.
 *
 * Deliberate differences from Legacy, all documented in ADR 0053:
 * - a source that cannot be read is [AlertVariant.SOURCE_UNAVAILABLE] (Legacy names Nightscout);
 * - an unknown active insulin gives [AlertVariant.HIGH_ACTIVE_INSULIN_UNKNOWN] instead of computing advice from `0 U`;
 * - unreadable meals skip only the after-meal review;
 * - Legacy reads the clock again for every change, so of two episodes of the same severity the one changed last in
 *   the evaluation comes first; Next keeps one instant and an explicit order of change instead, and only then the
 *   fingerprint;
 * - an action on an episode that is no longer active changes nothing (Legacy reopens it as `monitoring`);
 * - with a raised low limit, and only then, an early warning is added (ADR 0115).
 */
public object CandidateGlucoseAlerts {
    public fun cycle(
        episodes: List<AlertEpisode>,
        preferences: AlertPreferences,
        input: AlertInput,
        localSecondOfDay: Int,
        newId: () -> String,
    ): AlertCycle {
        check(episodes, localSecondOfDay)
        val now = input.nowEpochMs
        if (!preferences.enabled) {
            val rows = episodes.toMutableList()
            resolveAbsent(rows, emptySet(), now)
            return AlertCycle(rows.toList(), UNAVAILABLE, null)
        }
        val seen = observe(episodes, input, newId)
        resolveAbsent(seen.rows, seen.observed, now)
        val due = listActive(seen.rows, now, seen.touched).firstOrNull { isDue(it, preferences, now, localSecondOfDay) }
        val notified = due?.copy(status = AlertStatus.NOTIFIED, lastNotifiedAtEpochMs = now, updatedAtEpochMs = now)
        if (notified != null) seen.rows[seen.rows.indexOfFirst { it.id == notified.id }] = notified
        return AlertCycle(seen.rows.toList(), seen.snapshot, notified)
    }

    internal fun check(episodes: List<AlertEpisode>, localSecondOfDay: Int) {
        require(localSecondOfDay in 0 until SECONDS_PER_DAY) { "engine.alerts.local_time_out_of_day" }
        require(episodes.map { it.fingerprint }.toSet().size == episodes.size) { "engine.alerts.duplicate_fingerprint" }
        require(episodes.map { it.id }.toSet().size == episodes.size) { "engine.alerts.duplicate_episode_id" }
    }

    /** What one evaluation observes, before anything is resolved or delivered. [rows] and [touched] are its own copies. */
    internal class Observation(
        val rows: MutableList<AlertEpisode>,
        val observed: Set<String>,
        val touched: MutableMap<String, Int>,
        val snapshot: AlertSnapshot,
    )

    /**
     * The first half of [cycle]: the rules over the readings, with every observed episode opened or updated. [cycle] is
     * Legacy's second half; [AlertEvents] has its own (ADR 0122), so both share these rules and these thresholds.
     */
    internal fun observe(episodes: List<AlertEpisode>, input: AlertInput, newId: () -> String): Observation {
        val now = input.nowEpochMs
        val rows = episodes.toMutableList()
        val observed = mutableSetOf<String>()
        val touched = mutableMapOf<String, Int>()

        fun upsert(fingerprint: String, kind: AlertKind, severity: AlertSeverity, variant: AlertVariant,
                   route: AlertRoute, detail: String?, expiresAt: Long?) {
            observed += fingerprint
            touched[fingerprint] = touched.size
            val index = rows.indexOfFirst { it.fingerprint == fingerprint }
            if (index < 0) {
                val id = newId()
                require(rows.none { it.id == id }) { "engine.alerts.duplicate_episode_id" }
                rows += AlertEpisode(id, fingerprint, kind, severity, AlertStatus.OPEN, variant, route, detail,
                    now, now, null, null, null, null, expiresAt)
                return
            }
            val row = rows[index]
            // ADR 0115: reaching the fixed rules after an early warning is the alert of ADR 0053 and starts as it would
            // without the early one, whatever was answered to it.
            val reopen = row.status == AlertStatus.RESOLVED || row.status == AlertStatus.EXPIRED ||
                (row.variant == AlertVariant.HYPO_RISK_EXERCISE && variant == AlertVariant.HYPO_RISK)
            rows[index] = row.copy(severity = severity, variant = variant, route = route, detail = detail,
                updatedAtEpochMs = now, expiresAtEpochMs = expiresAt,
                status = if (reopen) AlertStatus.OPEN else row.status,
                openedAtEpochMs = if (reopen) now else row.openedAtEpochMs,
                resolvedAtEpochMs = if (reopen) null else row.resolvedAtEpochMs,
                acknowledgedAtEpochMs = if (reopen) null else row.acknowledgedAtEpochMs,
                snoozedUntilEpochMs = if (reopen) null else row.snoozedUntilEpochMs,
                lastNotifiedAtEpochMs = if (reopen) null else row.lastNotifiedAtEpochMs)
        }

        var snapshot = UNAVAILABLE
        when (val glucose = input.glucose) {
            is AlertGlucose.Unavailable -> upsert(SOURCE_UNAVAILABLE, AlertKind.DATA_QUALITY, AlertSeverity.INFO,
                AlertVariant.SOURCE_UNAVAILABLE, AlertRoute.DIAGNOSTICS, glucose.cause, null)
            is AlertGlucose.Readings -> {
                val entries = glucose.readings.sortedBy { it.measuredAtEpochMs }
                if (entries.isNotEmpty()) {
                    snapshot = evaluate(entries, input, rows, ::upsert)
                }
            }
        }
        return Observation(rows, observed, touched, snapshot)
    }

    /** The episodes that are still active, most urgent first: what Compañero lists. Applies expiry and snooze end. */
    public fun active(episodes: List<AlertEpisode>, nowEpochMs: Long): List<AlertEpisode> =
        listActive(episodes.toMutableList(), nowEpochMs, mutableMapOf())

    /**
     * Legacy's `act_on_episode` for the three buttons of the notice. An unknown id is refused; an episode that is no
     * longer active is returned unchanged.
     */
    public fun act(episodes: List<AlertEpisode>, episodeId: String, action: AlertAction, nowEpochMs: Long): List<AlertEpisode> {
        val index = episodes.indexOfFirst { it.id == episodeId }
        require(index >= 0) { "engine.alerts.episode_not_found" }
        val row = episodes[index]
        if (!row.status.active) return episodes
        val changed = when (action) {
            AlertAction.ACKNOWLEDGE -> row.copy(status = AlertStatus.MONITORING, acknowledgedAtEpochMs = nowEpochMs,
                snoozedUntilEpochMs = null)
            AlertAction.SNOOZE -> row.copy(status = AlertStatus.SNOOZED, acknowledgedAtEpochMs = nowEpochMs,
                snoozedUntilEpochMs = nowEpochMs + CandidateGlucoseAlertRules.SNOOZE_MINUTES * 60_000L)
            AlertAction.DISMISS -> row.copy(status = AlertStatus.DISMISSED, acknowledgedAtEpochMs = nowEpochMs,
                snoozedUntilEpochMs = null)
        }.copy(updatedAtEpochMs = nowEpochMs)
        return episodes.toMutableList().also { it[index] = changed }
    }

    /**
     * Legacy's `usable`: the readings measured at most [CandidateGlucoseAlertRules.SLOPE_SPAN_MS] before the latest one.
     * [sortedEntries] are in ascending measurement time; the result keeps that order. Empty for no readings.
     */
    public fun slopeWindow(sortedEntries: List<AlertReading>): List<AlertReading> {
        val latest = sortedEntries.lastOrNull() ?: return emptyList()
        return sortedEntries.filter { latest.measuredAtEpochMs - it.measuredAtEpochMs <= CandidateGlucoseAlertRules.SLOPE_SPAN_MS }
    }

    /**
     * The slope of the alerts in mg/dL per minute, single implementation (ADR 0053; reused by Bolo's warnings, ADR 0087):
     * from the first to the last reading of [usable] ([slopeWindow]), when there are at least two and they are at least
     * [CandidateGlucoseAlertRules.SLOPE_MIN_ELAPSED_MINUTES] apart. Null when the readings do not allow a slope; the
     * alerts then keep Legacy's `0`, and every other caller states the slope as unknown.
     */
    public fun slope(usable: List<AlertReading>): Double? {
        if (usable.size < 2) return null
        val elapsed = (usable.last().measuredAtEpochMs - usable.first().measuredAtEpochMs) / 60_000.0
        if (elapsed < CandidateGlucoseAlertRules.SLOPE_MIN_ELAPSED_MINUTES) return null
        return (usable.last().mgDl - usable.first().mgDl) / elapsed
    }

    private fun evaluate(
        entries: List<AlertReading>,
        input: AlertInput,
        rows: List<AlertEpisode>,
        upsert: (String, AlertKind, AlertSeverity, AlertVariant, AlertRoute, String?, Long?) -> Unit,
    ): AlertSnapshot {
        val r = CandidateGlucoseAlertRules
        val now = input.nowEpochMs
        val latest = entries.last()
        val ageMinutes = max(0.0, (now - latest.measuredAtEpochMs) / 60_000.0)
        val current = latest.mgDl
        val usable = slopeWindow(entries)
        // Legacy starts from `slope = 0.0` and keeps it when the readings do not allow one.
        val slope = slope(usable) ?: 0.0
        val predicted = round(current + slope * r.PREDICTION_MINUTES).toInt()
        var state = AlertState.STABLE
        val priorHypo = rows.firstOrNull {
            it.kind == AlertKind.HYPO_RISK && (it.status.active || it.status == AlertStatus.DISMISSED)
        }
        if (ageMinutes > r.STALE_AFTER_MINUTES) {
            upsert(STALE_READING, AlertKind.DATA_QUALITY, AlertSeverity.INFO, AlertVariant.STALE_READING,
                AlertRoute.DIAGNOSTICS, round(ageMinutes).toLong().toString(), null)
        } else {
            val lowRisk = current <= r.LOW_AT_OR_BELOW_MGDL || predicted < r.PREDICTED_LOW_BELOW_MGDL
            val sustainedHigh = current >= r.HIGH_AT_OR_ABOVE_MGDL && usable.size >= r.SUSTAINED_MIN_READINGS &&
                usable.takeLast(r.SUSTAINED_LAST_READINGS).count { it.mgDl >= r.HIGH_AT_OR_ABOVE_MGDL } >=
                r.SUSTAINED_HIGH_READINGS
            // ADR 0115: the early warning is only added; every other rule below is evaluated as without it.
            val raised = input.raisedLowAtOrBelowMgDl
            val early = !lowRisk && raised != null &&
                (current <= raised || (priorHypo != null && current < recoveryAtOrAbove(raised)))
            if (early) {
                upsert(HYPO_RISK, AlertKind.HYPO_RISK, AlertSeverity.CRITICAL, AlertVariant.HYPO_RISK_EXERCISE,
                    AlertRoute.FORECAST, raised.toString(), null)
            }
            when {
                lowRisk -> {
                    state = AlertState.NEEDS_ATTENTION
                    upsert(HYPO_RISK, AlertKind.HYPO_RISK, AlertSeverity.CRITICAL, AlertVariant.HYPO_RISK,
                        AlertRoute.FORECAST, null, null)
                }
                !early && priorHypo != null && current >= recoveryAtOrAbove(raised, priorHypo) &&
                    slope > r.RECOVERY_SLOPE_ABOVE -> {
                    state = AlertState.WATCHING
                    upsert("${AlertKind.HYPO_RECOVERY.code}:${priorHypo.id}", AlertKind.HYPO_RECOVERY, AlertSeverity.HIGH,
                        AlertVariant.HYPO_RECOVERY, AlertRoute.FORECAST, null, now + r.RECOVERY_EXPIRY_MS)
                }
                sustainedHigh -> {
                    state = AlertState.NEEDS_ATTENTION
                    val (variant, route) = when (val iob = input.iob) {
                        is AlertIob.Unknown -> AlertVariant.HIGH_ACTIVE_INSULIN_UNKNOWN to AlertRoute.FORECAST
                        is AlertIob.Known -> if (iob.units >= r.ACTIVE_INSULIN_AT_OR_ABOVE_UNITS) {
                            AlertVariant.HIGH_WAIT_ACTIVE_INSULIN to AlertRoute.FORECAST
                        } else {
                            AlertVariant.HIGH_REVIEW_POSSIBLE to AlertRoute.BOLUS
                        }
                    }
                    upsert(SUSTAINED_HIGH, AlertKind.SUSTAINED_HIGH, AlertSeverity.HIGH, variant, route, null, null)
                }
                slope >= r.RAPID_SLOPE_MGDL_PER_MIN && predicted >= r.RISE_PREDICTED_AT_OR_ABOVE_MGDL -> {
                    state = AlertState.WATCHING
                    upsert(RAPID_RISE, AlertKind.RAPID_RISE, AlertSeverity.MEDIUM, AlertVariant.RAPID_RISE,
                        AlertRoute.FORECAST, null, null)
                }
                slope <= -r.RAPID_SLOPE_MGDL_PER_MIN && predicted <= r.DROP_PREDICTED_AT_OR_BELOW_MGDL -> {
                    state = AlertState.WATCHING
                    upsert(RAPID_DROP, AlertKind.RAPID_DROP, AlertSeverity.HIGH, AlertVariant.RAPID_DROP,
                        AlertRoute.FORECAST, null, null)
                }
            }
            if (early) state = AlertState.NEEDS_ATTENTION
            val meals = input.meals
            if (meals is AlertMeals.Known && current >= r.HIGH_AT_OR_ABOVE_MGDL) {
                latestMeal(meals.meals)?.let { meal ->
                    val mealAge = (now - meal.eatenAtEpochMs) / 60_000.0
                    if (mealAge >= r.POSTMEAL_FROM_MINUTES && mealAge <= r.POSTMEAL_TO_MINUTES) {
                        upsert("${AlertKind.POSTMEAL_HIGH.code}:${meal.id}", AlertKind.POSTMEAL_HIGH, AlertSeverity.HIGH,
                            AlertVariant.POSTMEAL_HIGH, AlertRoute.FORECAST, null, meal.eatenAtEpochMs + r.POSTMEAL_EXPIRY_MS)
                    }
                }
            }
        }
        return AlertSnapshot(state, current, slope, predicted, ageMinutes, latest.measuredAtEpochMs)
    }

    /**
     * ADR 0115: where a hypoglycaemia episode counts as recovered. Without a raised limit it is the fixed rule. With one
     * it keeps the distance the fixed rules have between risk and recovery, so an episode never swings between both; an
     * early warning keeps the limit it was given with, so a limit that ends is not announced as a recovery.
     */
    private fun recoveryAtOrAbove(raised: Int?, prior: AlertEpisode? = null): Int {
        val r = CandidateGlucoseAlertRules
        val given = prior?.takeIf { it.variant == AlertVariant.HYPO_RISK_EXERCISE }?.detail?.toIntOrNull()
        val limit = listOfNotNull(raised, given).maxOrNull() ?: return r.RECOVERY_AT_OR_ABOVE_MGDL
        return limit + (r.RECOVERY_AT_OR_ABOVE_MGDL - r.LOW_AT_OR_BELOW_MGDL)
    }

    /**
     * The most recent meal of at least 15 g, after Legacy's grouping: meals newest first, one per
     * `(round(seconds / 300), round(grams))`, the last one seen keeping the group.
     */
    private fun latestMeal(meals: List<AlertMeal>): AlertMeal? {
        val r = CandidateGlucoseAlertRules
        val groups = LinkedHashMap<Pair<Long, Long>, AlertMeal>()
        meals.filter { it.carbsGrams >= r.POSTMEAL_MIN_CARBS_GRAMS }
            .sortedWith(compareByDescending<AlertMeal> { it.eatenAtEpochMs }.thenBy { it.id })
            .forEach { meal ->
                groups[round(meal.eatenAtEpochMs / 1000.0 / r.POSTMEAL_GROUP_SECONDS).toLong() to
                    round(meal.carbsGrams).toLong()] = meal
            }
        return groups.values.maxWithOrNull(compareBy<AlertMeal> { it.eatenAtEpochMs }.thenByDescending { it.id })
    }

    /** `_resolve_absent`: an active or dismissed episode of a condition no longer observed is resolved. */
    private fun resolveAbsent(rows: MutableList<AlertEpisode>, observed: Set<String>, now: Long) {
        for (i in rows.indices) {
            val row = rows[i]
            if ((row.status.active || row.status == AlertStatus.DISMISSED) && row.fingerprint !in observed &&
                row.kind in RESOLVED_WHEN_ABSENT) {
                rows[i] = row.copy(status = AlertStatus.RESOLVED, resolvedAtEpochMs = now, updatedAtEpochMs = now)
            }
        }
    }

    /**
     * `list_active_episodes`: expiry, end of snooze, then most urgent and most recently updated first. [touched] is the
     * order in which this evaluation changed episodes (later is more recent); ending a snooze changes it too.
     */
    internal fun listActive(rows: MutableList<AlertEpisode>, now: Long, touched: MutableMap<String, Int>): List<AlertEpisode> {
        val visible = mutableListOf<AlertEpisode>()
        for (i in rows.indices) {
            val row = rows[i]
            if (!row.status.active) continue
            val expires = row.expiresAtEpochMs
            if (expires != null && expires <= now) {
                rows[i] = row.copy(status = AlertStatus.EXPIRED, resolvedAtEpochMs = now, updatedAtEpochMs = now)
                continue
            }
            val snoozed = row.snoozedUntilEpochMs
            val current = if (row.status == AlertStatus.SNOOZED && snoozed != null && snoozed <= now) {
                touched[row.fingerprint] = touched.size + (touched.values.maxOrNull() ?: 0) + 1
                row.copy(status = AlertStatus.OPEN, snoozedUntilEpochMs = null, updatedAtEpochMs = now)
            } else row
            rows[i] = current
            visible += current
        }
        return visible.sortedWith(compareBy<AlertEpisode> { it.severity.order }
            .thenByDescending { it.updatedAtEpochMs }.thenByDescending { touched[it.fingerprint] ?: -1 }
            .thenBy { it.fingerprint })
    }

    /** `episodes_due_for_notification` for one episode. */
    internal fun isDue(row: AlertEpisode, preferences: AlertPreferences, now: Long, localSecondOfDay: Int): Boolean {
        if (row.status == AlertStatus.SNOOZED || row.status == AlertStatus.MONITORING) return false
        val critical = row.severity == AlertSeverity.CRITICAL
        if (insideQuietHours(preferences, localSecondOfDay) && !critical) return false
        when (preferences.mode) {
            AlertMode.QUIET -> if (!critical) return false
            AlertMode.BALANCED -> if (!critical && row.severity != AlertSeverity.HIGH) return false
            AlertMode.ACTIVE -> Unit
        }
        val last = row.lastNotifiedAtEpochMs ?: return true
        val repeat = if (critical) preferences.repeatCriticalMinutes else preferences.repeatHighMinutes
        return now - last >= repeat * 60_000L
    }

    /** `_inside_quiet_hours`: `start <= now < end`, or across midnight `now >= start or now < end`. */
    public fun insideQuietHours(preferences: AlertPreferences, localSecondOfDay: Int): Boolean {
        val start = preferences.quietStartMinute * 60
        val end = preferences.quietEndMinute * 60
        return if (start < end) localSecondOfDay in start until end else localSecondOfDay >= start || localSecondOfDay < end
    }

    private val UNAVAILABLE = AlertSnapshot(AlertState.UNAVAILABLE, null, null, null, null, null)
    private const val SECONDS_PER_DAY = 86_400
    private const val SOURCE_UNAVAILABLE = "data_quality:source_unavailable"
    private const val STALE_READING = "data_quality:stale_cgm"
    private const val HYPO_RISK = "hypo_risk:active"
    private const val SUSTAINED_HIGH = "sustained_high:active"
    private const val RAPID_RISE = "rapid_rise:active"
    private const val RAPID_DROP = "rapid_drop:active"
    private val RESOLVED_WHEN_ABSENT = setOf(AlertKind.HYPO_RISK, AlertKind.SUSTAINED_HIGH, AlertKind.RAPID_RISE,
        AlertKind.RAPID_DROP, AlertKind.POSTMEAL_HIGH, AlertKind.DATA_QUALITY)
}
