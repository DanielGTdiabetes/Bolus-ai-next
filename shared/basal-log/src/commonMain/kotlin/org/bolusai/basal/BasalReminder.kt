package org.bolusai.basal

/**
 * The daily basal reminder (ADR 0051), the counterpart of bolus_ai's `proactive.basal_reminder` and its buttons
 * `basal_later` and `basal_no` at `e48c4ab896751091f323379b17c6211aff793487`, as a local notice of the phone instead of
 * a Telegram message. It decides only whether to show the notice now and when to look again; it never notes a dose,
 * suggests units or changes anything in the basal log.
 *
 * There is no default time: without the time the user declared, nothing is ever scheduled (Legacy keeps the reminder
 * off by default and skips it with `missing_schedule`).
 */
object BasalReminderRules {
    /** Legacy `proactive_rules.SILENCE_WINDOWS_MINUTES["basal"]`: once asked, the next notice waits 180 minutes. */
    const val REASK_MS: Long = 180L * 60_000L

    /** Legacy `basal_later`: «⏰ 15 min» snoozes for 15 minutes. */
    const val SNOOZE_MS: Long = 15L * 60_000L

    /** True when the log holds a basal dose in force for the local day [day] (`YYYY-MM-DD`), as Legacy's check of
     *  `basal_dose` for today. Voided and replaced doses do not count. */
    fun takenOn(state: BasalLogState, day: String): Boolean = state.doses.any { it.effectiveDate == day }

    /**
     * What to do at [now] for the day it falls on. [dueMs] is the declared time of that day, [dayEndMs] the start of
     * the next local day and [dueTomorrowMs] the declared time of the next day, all computed by the caller in the zone
     * of the phone. [status] is what the user did with today's notice, if anything.
     */
    fun step(now: Long, dueMs: Long, dayEndMs: Long, dueTomorrowMs: Long, taken: Boolean, status: BasalReminderStatus?):
        BasalReminderStep {
        fun after(at: Long) = if (at < dayEndMs) at else dueTomorrowMs
        return when {
            taken || status is BasalReminderStatus.Dismissed -> BasalReminderStep(false, dueTomorrowMs)
            now < dueMs -> BasalReminderStep(false, dueMs)
            status is BasalReminderStatus.Snoozed && status.untilMs > now -> BasalReminderStep(false, status.untilMs)
            status is BasalReminderStatus.Asked && status.atMs + REASK_MS > now ->
                BasalReminderStep(false, after(status.atMs + REASK_MS))
            else -> BasalReminderStep(true, after(now + REASK_MS))
        }
    }
}

/** What the user did with the notice of one day; Legacy's `basal_daily_status`. */
sealed interface BasalReminderStatus {
    /** The notice was shown at [atMs]. */
    data class Asked(val atMs: Long) : BasalReminderStatus

    /** «15 min»: ask again at [untilMs]. */
    data class Snoozed(val untilMs: Long) : BasalReminderStatus

    /** «Omitir hoy»: nothing more that day. */
    data object Dismissed : BasalReminderStatus
}

/** Whether to show the notice now, and the instant of the next alarm. */
data class BasalReminderStep(val notifyNow: Boolean, val nextAlarmMs: Long)

/** The declared time of the reminder, minutes after local midnight. Parsed strictly from `HH:mm`. */
data class BasalReminderTime(val minuteOfDay: Int) {
    val text: String get() = "${(minuteOfDay / 60).toString().padStart(2, '0')}:${(minuteOfDay % 60).toString().padStart(2, '0')}"

    companion object {
        private val TIME = Regex("^([01][0-9]|2[0-3]):([0-5][0-9])$")

        /** `H:mm` is accepted too and read as `0H:mm`; anything else is null. */
        fun parse(text: String): BasalReminderTime? {
            val trimmed = text.trim().let { if (it.length == 4 && it[1] == ':') "0$it" else it }
            val match = TIME.matchEntire(trimmed) ?: return null
            return BasalReminderTime(match.groupValues[1].toInt() * 60 + match.groupValues[2].toInt())
        }
    }
}
