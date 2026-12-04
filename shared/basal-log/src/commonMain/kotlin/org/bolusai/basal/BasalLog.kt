package org.bolusai.basal

/**
 * Local log of long-acting (basal) doses the user says were injected (ADR 0046), the counterpart of `basal_dose` in
 * bolus_ai. Every entry is a local note: it grants no treatment authority, is never synchronised and never reaches
 * Legacy, Dexcom or Nightscout. No IOB, forecast or bolus calculation reads it.
 *
 * The log is append-only: a wrong dose is corrected by a new dose that names the one it replaces, or voided by a new
 * event, never edited or deleted (as the dose ledger, ADR 0045). No clinical value lives here: no duration of action,
 * no hourly rate, no usual dose, no maximum. Units are the canonical decimal text the user typed (at most 6 integer
 * and 3 fractional digits, a representation bound).
 */
object BasalLogCodes {
    const val STATUS = "local_note_not_treatment_authority"
    const val INVALID_EVENT_ID = "basal_log.invalid_event_id"
    const val INVALID_WRITER = "basal_log.invalid_writer"
    const val UNITS_NOT_CANONICAL = "basal_log.units_not_canonical"
    const val UNITS_NOT_POSITIVE = "basal_log.units_not_positive"
    const val INVALID_DATE = "basal_log.invalid_effective_date"
    const val OCCURRED_AFTER_NOTE = "basal_log.occurred_after_note"
    const val INVALID_NOTE = "basal_log.invalid_note"
    const val UNKNOWN_DOSE = "basal_log.unknown_dose"
    const val ALREADY_VOIDED = "basal_log.dose_already_voided"
    const val ALREADY_REPLACED = "basal_log.dose_already_replaced"
    const val EVENT_ID_CONFLICT = "basal_log.event_id_conflict"
    const val WRITE_FAILED = "basal_log.write_failed"
    const val READ_FAILED = "basal_log.read_failed"
    const val UNSUPPORTED_SCHEMA = "basal_log.unsupported_schema"
    const val CORRUPT_ROW = "basal_log.corrupt_row"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "basal_log.unavailable_in_instrumentation"
    const val GLUCOSE_NOT_CANONICAL = "basal_log.glucose_not_canonical"
    const val GLUCOSE_NOT_POSITIVE = "basal_log.glucose_not_positive"
    const val INVALID_SOURCE = "basal_log.invalid_check_in_source"
}

/** One appended fact. [eventId] is the idempotency key chosen once per user intent. [atEpochMs] is the injected clock. */
sealed interface BasalEvent {
    val eventId: String
    val atEpochMs: Long
    val writer: String

    /**
     * A basal dose noted at [atEpochMs], injected at [takenAtEpochMs] (never later than it is noted). [effectiveDate]
     * is the calendar day the user gave it, `YYYY-MM-DD`, as Legacy's `effective_from`: the app derives both from the
     * same date and time typed in the zone of the phone, so the day stays the one the user chose whatever the zone later.
     */
    data class Dose(
        override val eventId: String,
        override val atEpochMs: Long,
        override val writer: String,
        val unitsText: String,
        val takenAtEpochMs: Long,
        val effectiveDate: String,
        /** Free text of the user, or null. */
        val note: String? = null,
        /** The dose this one corrects, or null. */
        val replacesEventId: String? = null,
    ) : BasalEvent

    /**
     * The glucose on waking of [checkInDate] (ADR 0049), Legacy's `basal_checkin`: [mgDlText] is the canonical decimal
     * text of the value in mg/dL, measured at [measuredAtEpochMs] (never later than it is noted) and taken from
     * [source] ([SOURCE_DEXCOM] for the local reading as received, [SOURCE_MANUAL] for a typed value). As Legacy's
     * upsert, the last check-in noted for a day is the one that counts; the earlier ones stay in the log.
     */
    data class CheckIn(
        override val eventId: String,
        override val atEpochMs: Long,
        override val writer: String,
        val mgDlText: String,
        val measuredAtEpochMs: Long,
        val checkInDate: String,
        val source: String,
    ) : BasalEvent {
        companion object {
            const val SOURCE_DEXCOM = "dexcom"
            const val SOURCE_MANUAL = "manual"
        }
    }

    /** Voids the dose [doseEventId]; the dose row stays in the log. */
    data class Void(
        override val eventId: String,
        override val atEpochMs: Long,
        override val writer: String,
        val doseEventId: String,
    ) : BasalEvent
}

object BasalEvents {
    private val EVENT_ID = Regex("[A-Za-z0-9_-]{1,64}")
    private val UNITS = Regex("^(0|[1-9][0-9]{0,5})(\\.[0-9]{0,2}[1-9])?$")
    /** Representation bound of a glucose value, the same canonical form as units; not a clinical range. */
    private val GLUCOSE = Regex("^(0|[1-9][0-9]{0,3})(\\.[0-9]{0,1}[1-9])?$")
    private val DATE = Regex("^([0-9]{4})-([0-9]{2})-([0-9]{2})$")

    /** Technical storage bound of a note, not a clinical limit. */
    const val MAX_NOTE_LENGTH = 500

    /** A note is one line of visible text: not blank, bounded, without control characters. */
    fun isNote(text: String): Boolean = text.isNotBlank() && text.length <= MAX_NOTE_LENGTH && text.none { it.isISOControl() }

    /** True for an existing day of the proleptic Gregorian calendar written `YYYY-MM-DD`. */
    fun isDate(text: String): Boolean {
        val match = DATE.matchEntire(text) ?: return false
        val (year, month, day) = match.destructured.toList().map(String::toInt)
        if (year < 1 || month !in 1..12 || day < 1) return false
        val leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
        val days = when (month) {
            2 -> if (leap) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }
        return day <= days
    }

    /** Structural validation shared by the use case and the storage codec. Returns a stable code or null. */
    fun defect(event: BasalEvent): String? {
        if (!EVENT_ID.matches(event.eventId)) return BasalLogCodes.INVALID_EVENT_ID
        if (event.writer.isEmpty() || event.writer.length > 128 || event.writer.any { it.code !in 0x20..0x7e }) {
            return BasalLogCodes.INVALID_WRITER
        }
        return when (event) {
            is BasalEvent.Void -> if (EVENT_ID.matches(event.doseEventId)) null else BasalLogCodes.INVALID_EVENT_ID
            is BasalEvent.CheckIn -> when {
                !GLUCOSE.matches(event.mgDlText) -> BasalLogCodes.GLUCOSE_NOT_CANONICAL
                event.mgDlText == "0" -> BasalLogCodes.GLUCOSE_NOT_POSITIVE
                !isDate(event.checkInDate) -> BasalLogCodes.INVALID_DATE
                event.source != BasalEvent.CheckIn.SOURCE_DEXCOM && event.source != BasalEvent.CheckIn.SOURCE_MANUAL ->
                    BasalLogCodes.INVALID_SOURCE
                event.measuredAtEpochMs > event.atEpochMs -> BasalLogCodes.OCCURRED_AFTER_NOTE
                else -> null
            }
            is BasalEvent.Dose -> when {
                !UNITS.matches(event.unitsText) -> BasalLogCodes.UNITS_NOT_CANONICAL
                event.unitsText == "0" -> BasalLogCodes.UNITS_NOT_POSITIVE
                !isDate(event.effectiveDate) -> BasalLogCodes.INVALID_DATE
                event.note != null && !isNote(event.note) -> BasalLogCodes.INVALID_NOTE
                event.replacesEventId != null && (!EVENT_ID.matches(event.replacesEventId) ||
                    event.replacesEventId == event.eventId) -> BasalLogCodes.INVALID_EVENT_ID
                event.takenAtEpochMs > event.atEpochMs -> BasalLogCodes.OCCURRED_AFTER_NOTE
                else -> null
            }
        }
    }
}

/**
 * What the log holds. [doses] are the doses in force (neither voided nor replaced), in the order they were appended;
 * [voided] the voided ones and [replaced] the corrected ones, both kept for audit. [checkIns] are every check-in in
 * append order (ADR 0049).
 */
data class BasalLogState(
    val doses: List<BasalEvent.Dose>,
    val voided: List<BasalEvent.Dose>,
    val replaced: List<BasalEvent.Dose>,
    val checkIns: List<BasalEvent.CheckIn> = emptyList(),
) {
    /** The check-in that counts for each day: the last one noted, as Legacy's upsert on `(user_id, checkin_date)`. */
    val wakeByDate: Map<String, BasalEvent.CheckIn>
        get() = checkIns.associateBy { it.checkInDate }

    /**
     * The latest dose in force, ordered as Legacy's `get_latest_basal_dose`: by day, then by the instant it was
     * injected; null when there is none. It is only shown: no rate, remainder or action is derived from it.
     */
    val latest: BasalEvent.Dose?
        get() = doses.maxWithOrNull(compareBy<BasalEvent.Dose> { it.effectiveDate }.thenBy { it.takenAtEpochMs })

    companion object {
        val EMPTY = BasalLogState(emptyList(), emptyList(), emptyList())

        /** Folds events in append order. Returns null when they are inconsistent, which the store reports as corrupt. */
        fun fold(events: List<BasalEvent>): BasalLogState? {
            val doses = LinkedHashMap<String, BasalEvent.Dose>()
            val voided = LinkedHashMap<String, BasalEvent.Dose>()
            val replaced = LinkedHashMap<String, BasalEvent.Dose>()
            val checkIns = mutableListOf<BasalEvent.CheckIn>()
            val ids = HashSet<String>()
            for (event in events) {
                if (BasalEvents.defect(event) != null || !ids.add(event.eventId)) return null
                when (event) {
                    is BasalEvent.Dose -> {
                        event.replacesEventId?.let { replaced[it] = doses.remove(it) ?: return null }
                        doses[event.eventId] = event
                    }
                    is BasalEvent.Void -> voided[event.doseEventId] = doses.remove(event.doseEventId) ?: return null
                    is BasalEvent.CheckIn -> checkIns += event
                }
            }
            return BasalLogState(doses.values.toList(), voided.values.toList(), replaced.values.toList(), checkIns)
        }
    }
}

sealed interface BasalLogRead {
    data class Available(val state: BasalLogState) : BasalLogRead

    /** The log could not be read. An unknown log is never an empty one. */
    data class Failed(val code: String) : BasalLogRead
}

sealed interface BasalAppendOutcome {
    data object Appended : BasalAppendOutcome

    /** The same event was already stored: a retry, not a second dose. */
    data object Replayed : BasalAppendOutcome
    data class Rejected(val code: String) : BasalAppendOutcome
}

/**
 * Storage port. [append] stores the event durably and atomically, enforces the invariants against the stored events
 * and is idempotent on [BasalEvent.eventId]: an identical event is [BasalAppendOutcome.Replayed], a different event
 * with the same id is rejected with [BasalLogCodes.EVENT_ID_CONFLICT].
 */
interface BasalLogStore {
    fun read(): BasalLogRead
    fun append(event: BasalEvent): BasalAppendOutcome
}

fun interface BasalClock {
    fun nowEpochMs(): Long
}

/** Invariants of an append against the current state, shared by every store. */
object BasalLogRules {
    /** A retry carries the instant of its own attempt: the intent is everything but the instant. */
    fun sameIntent(stored: BasalEvent, event: BasalEvent): Boolean = when (stored) {
        is BasalEvent.Dose -> event is BasalEvent.Dose && stored.copy(atEpochMs = event.atEpochMs) == event
        is BasalEvent.Void -> event is BasalEvent.Void && stored.copy(atEpochMs = event.atEpochMs) == event
        is BasalEvent.CheckIn -> event is BasalEvent.CheckIn && stored.copy(atEpochMs = event.atEpochMs) == event
    }

    /** [stored] is the event already stored under the same id, if any. */
    fun check(state: BasalLogState, stored: BasalEvent?, event: BasalEvent): BasalAppendOutcome {
        BasalEvents.defect(event)?.let { return BasalAppendOutcome.Rejected(it) }
        if (stored != null) {
            return if (sameIntent(stored, event)) BasalAppendOutcome.Replayed
            else BasalAppendOutcome.Rejected(BasalLogCodes.EVENT_ID_CONFLICT)
        }
        val target = when (event) {
            is BasalEvent.Dose -> event.replacesEventId ?: return BasalAppendOutcome.Appended
            is BasalEvent.Void -> event.doseEventId
            is BasalEvent.CheckIn -> return BasalAppendOutcome.Appended
        }
        return when {
            state.voided.any { it.eventId == target } -> BasalAppendOutcome.Rejected(BasalLogCodes.ALREADY_VOIDED)
            state.replaced.any { it.eventId == target } -> BasalAppendOutcome.Rejected(BasalLogCodes.ALREADY_REPLACED)
            state.doses.none { it.eventId == target } -> BasalAppendOutcome.Rejected(BasalLogCodes.UNKNOWN_DOSE)
            else -> BasalAppendOutcome.Appended
        }
    }
}

/**
 * Use cases of the log. The caller passes one [eventId] per user intent and keeps it across retries. The instant a
 * dose is noted comes from the injected clock; when it was injected and its day are what the user states.
 */
class BasalDoseLog(private val store: BasalLogStore, private val clock: BasalClock, private val writer: String) {
    fun read(): BasalLogRead = store.read()

    fun noteDose(eventId: String, unitsText: String, takenAtEpochMs: Long, effectiveDate: String, note: String?):
        BasalAppendOutcome = store.append(BasalEvent.Dose(eventId, clock.nowEpochMs(), writer, unitsText, takenAtEpochMs,
            effectiveDate, note))

    /** Corrects [original] with what the user states now; [original] stays stored for audit and stops counting. */
    fun correctDose(eventId: String, original: BasalEvent.Dose, unitsText: String, takenAtEpochMs: Long,
                    effectiveDate: String, note: String?): BasalAppendOutcome =
        store.append(BasalEvent.Dose(eventId, clock.nowEpochMs(), writer, unitsText, takenAtEpochMs, effectiveDate, note,
            original.eventId))

    fun voidDose(eventId: String, doseEventId: String): BasalAppendOutcome =
        store.append(BasalEvent.Void(eventId, clock.nowEpochMs(), writer, doseEventId))

    /** Notes the glucose on waking of [checkInDate]; a later check-in of the same day takes its place (ADR 0049). */
    fun noteCheckIn(eventId: String, mgDlText: String, measuredAtEpochMs: Long, checkInDate: String, source: String):
        BasalAppendOutcome = store.append(BasalEvent.CheckIn(eventId, clock.nowEpochMs(), writer, mgDlText,
            measuredAtEpochMs, checkInDate, source))
}

/** In-memory log for tests and previews. Not durable. */
class InMemoryBasalLog : BasalLogStore {
    private val events = mutableListOf<BasalEvent>()

    override fun read(): BasalLogRead =
        BasalLogState.fold(events)?.let { BasalLogRead.Available(it) } ?: BasalLogRead.Failed(BasalLogCodes.CORRUPT_ROW)

    override fun append(event: BasalEvent): BasalAppendOutcome {
        val state = BasalLogState.fold(events) ?: return BasalAppendOutcome.Rejected(BasalLogCodes.CORRUPT_ROW)
        val outcome = BasalLogRules.check(state, events.firstOrNull { it.eventId == event.eventId }, event)
        if (outcome == BasalAppendOutcome.Appended) events += event
        return outcome
    }
}
