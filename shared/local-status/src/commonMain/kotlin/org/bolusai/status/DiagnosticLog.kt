package org.bolusai.status

/**
 * Stable codes, ids and sources: lowercase, digits and `_ . : -`, at most 80 characters. Free text can never enter
 * the technical log or an item code, so a cookie, a session, a name or a value cannot either (ADR 0065).
 */
object DiagnosticTokens {
    const val MAX_LENGTH = 80
    private val pattern = Regex("[a-z0-9][a-z0-9_.:-]*")

    fun valid(value: String): Boolean = value.length <= MAX_LENGTH && pattern.matches(value)
}

/** Whether a run of a background job did what it should. */
enum class DiagnosticOutcome(val code: String) {
    OK("ok"),
    FAILED("failed"),

    /** Ran and decided to do nothing, for example a reminder whose dose is already noted. */
    SKIPPED("skipped"),
    ;

    companion object {
        fun of(code: String): DiagnosticOutcome? = entries.firstOrNull { it.code == code }
    }
}

/**
 * One entry of the technical log: when, which job, how it ended and its stable code. Nothing else: no value, no text,
 * no identifier of a meal, dose or person.
 */
data class DiagnosticEvent(val atEpochMs: Long, val source: String, val outcome: DiagnosticOutcome, val code: String) {
    init {
        require(DiagnosticTokens.valid(source)) { DiagnosticLogCodes.INVALID_EVENT }
        require(DiagnosticTokens.valid(code)) { DiagnosticLogCodes.INVALID_EVENT }
    }

    companion object {
        /** The event, or null when a part is not a stable token; the caller then records nothing. */
        fun of(atEpochMs: Long, source: String, outcome: DiagnosticOutcome, code: String): DiagnosticEvent? =
            if (DiagnosticTokens.valid(source) && DiagnosticTokens.valid(code)) DiagnosticEvent(atEpochMs, source, outcome, code)
            else null
    }
}

/** The jobs that write to the technical log. */
object DiagnosticSources {
    const val GLUCOSE_ALERTS = "glucose_alerts"
    const val BASAL_REMINDER = "basal_reminder"
    const val DUAL_REMINDER = "dual_reminder"

    /** The reminder of sick mode every two hours (ADR 0079). */
    const val SICK_REMINDER = "sick_reminder"

    /** The reminder of a meal noted without a dose (ADR 0086). */
    const val MISSED_BOLUS = "missed_bolus"

    /** The reminder to look at the glucose again after a rescue (ADR 0113). */
    const val HYPO_RESCUE = "hypo_rescue"

    /** The notice of «Estado basal» (ADR 0096). */
    const val BASAL_STATUS_NOTICE = "basal_status_notice"

    /** The notice that the phone is in another time zone than the settings (ADR 0120). */
    const val ZONE_NOTICE = "zone_notice"

    /** The notes sent to the Dexcom app and the writes to Nightscout (ADR 0092). */
    const val EXTERNAL_SYNC = "external_sync"

    /** The automatic daily copy (ADR 0116). */
    const val AUTO_BACKUP = "auto_backup"
    const val SUPPLIES_NOTICE = "supplies_notice"

    /** The notices of what expires in Suministros (ADR 0118). */
    const val SUPPLIES_EXPIRY = "supplies_expiry"
    const val MORNING_SUMMARY = "morning_summary"
    const val MFP_LINK = "mfp_link"
    const val MFP_EXIT = "mfp_exit"

    /** The Autosens advisor after a noted dose (ADR 0074): whether it stored a suggestion, and why not. */
    const val AUTOSENS_ADVISOR = "autosens_advisor"
    const val TECHNICAL_LOG = "technical_log"
}

object DiagnosticLogCodes {
    const val INVALID_EVENT = "technical_log.invalid_event"
    const val READ_FAILED = "technical_log.read_failed"
    const val WRITE_FAILED = "technical_log.write_failed"
    const val UNSUPPORTED_SCHEMA = "technical_log.unsupported_schema"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "technical_log.unavailable_in_instrumentation"
    const val CLEARED = "technical_log.cleared"

    /**
     * Entries kept per source: the oldest of that source are dropped in the same write. A technical bound of a
     * diagnostic log, not clinical; the clinical registers are never pruned by it.
     */
    const val MAX_EVENTS = 200
}

/** What the technical log answers: its entries, oldest first, or why it cannot be read. Unknown is never «empty». */
sealed interface DiagnosticLogRead {
    data class Available(val events: List<DiagnosticEvent>) : DiagnosticLogRead {
        fun latest(source: String): DiagnosticEvent? = events.lastOrNull { it.source == source }
        fun latest(source: String, outcome: DiagnosticOutcome): DiagnosticEvent? =
            events.lastOrNull { it.source == source && it.outcome == outcome }
    }

    data class Failed(val code: String) : DiagnosticLogRead
}

/**
 * Port of the technical log. It is the only store «Borrar registro técnico» empties; the clinical registers (doses,
 * meals, basal, readings, calculations) are other stores this port cannot reach.
 */
interface DiagnosticLogStore {
    fun read(): DiagnosticLogRead

    /** Null when stored, else a stable code. Never throws. */
    fun append(event: DiagnosticEvent): String?

    /** Deletes every entry of this log only. Null when done, else a stable code. Never throws. */
    fun clear(): String?
}

/**
 * «Borrar registro técnico» (ADR 0065): empties the technical log and then notes that it was emptied, so the export
 * shows when the earlier entries went away. It reaches the technical log and nothing else.
 */
class ClearTechnicalLog(private val log: DiagnosticLogStore, private val clock: () -> Long) {
    /** Null when the log was emptied, else the stable code of the failure. */
    fun run(): String? {
        log.clear()?.let { return it }
        log.append(DiagnosticEvent(clock(), DiagnosticSources.TECHNICAL_LOG, DiagnosticOutcome.OK, DiagnosticLogCodes.CLEARED))
        return null
    }
}
