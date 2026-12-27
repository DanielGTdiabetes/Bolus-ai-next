package org.bolusai.meallog

/**
 * Local log of what the user says was eaten and when (ADR 0037). It is the producer of the carbohydrate history the
 * candidate COB reads and of the meal lines of Historial. Every entry is a local note: it grants no treatment
 * authority, is never synchronised and never reaches Legacy. The log is append-only: a wrong meal is voided by a new
 * event, never edited or deleted.
 *
 * No clinical value lives here: no absorption time, no window, no maximum. Quantities are the canonical decimal text
 * the user confirmed (at most 6 integer and 3 fractional digits, a representation bound). A nutrient that was not
 * stated is null: unknown, never zero.
 *
 * ADR 0045: a meal is corrected by a new meal that names the one it replaces ([MealEvent.Meal.replacesEventId]); the
 * replaced meal stays stored and leaves every total and COB. A meal may declare when it was eaten
 * ([MealEvent.Meal.occurredAtEpochMs]), never after the instant it is noted and never before the log started.
 */
/**
 * ADR 0079: a temporary mode that was on when a meal was noted. It travels with the meal so later analyses (the ISF
 * check and Autosens) leave it out, as they leave out notes that say it.
 */
enum class MealMode(val code: String) {
    SICK("sick"),
    ALCOHOL("alcohol"),
    ;

    companion object {
        fun fromCode(code: String): MealMode? = entries.firstOrNull { it.code == code }

        /** Storage text: the codes in declaration order, comma separated; null for none. */
        fun encode(modes: Set<MealMode>): String? = entries.filter { it in modes }.joinToString(",") { it.code }.ifEmpty { null }

        /** Strict inverse of [encode]: null when the text is not exactly what [encode] writes. */
        fun decode(text: String?): Set<MealMode>? {
            if (text == null) return emptySet()
            val modes = text.split(",").map { fromCode(it) ?: return null }.toSet()
            return if (modes.isNotEmpty() && encode(modes) == text) modes else null
        }
    }
}

object MealLogCodes {
    const val STATUS = "local_note_not_treatment_authority"
    const val INVALID_EVENT_ID = "meal_log.invalid_event_id"
    const val QUANTITY_NOT_CANONICAL = "meal_log.quantity_not_canonical"
    const val INVALID_NAME = "meal_log.invalid_name"
    const val INVALID_WRITER = "meal_log.invalid_writer"
    const val TRACKING_NOT_STARTED = "meal_log.tracking_not_started"
    const val TRACKING_ALREADY_STARTED = "meal_log.tracking_already_started"
    const val CLOCK_BEFORE_TRACKING = "meal_log.clock_before_tracking_start"
    const val UNKNOWN_MEAL = "meal_log.unknown_meal"
    const val ALREADY_VOIDED = "meal_log.meal_already_voided"
    const val ALREADY_REPLACED = "meal_log.meal_already_replaced"
    const val CORRECTION_DOSE_MISMATCH = "meal_log.correction_dose_mismatch"

    /** ADR 0113: a correction never turns a meal into a rescue nor a rescue into a meal. */
    const val CORRECTION_RESCUE_MISMATCH = "meal_log.correction_rescue_mismatch"

    /** ADR 0113: the carbohydrates taken for a low glucose are never noted together with a dose. */
    const val RESCUE_WITH_DOSE = "meal_log.rescue_with_dose"
    const val OCCURRED_AFTER_NOTE = "meal_log.occurred_after_note"
    const val OCCURRED_BEFORE_TRACKING = "meal_log.occurred_before_tracking_start"
    const val INVALID_NOTE = "meal_log.invalid_note"
    const val EVENT_ID_CONFLICT = "meal_log.event_id_conflict"
    const val WRITE_FAILED = "meal_log.write_failed"
    const val READ_FAILED = "meal_log.read_failed"
    const val UNSUPPORTED_SCHEMA = "meal_log.unsupported_schema"
    const val CORRUPT_ROW = "meal_log.corrupt_row"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "meal_log.unavailable_in_instrumentation"
}

/** One appended fact. [eventId] is the idempotency key chosen once per user intent. [atEpochMs] is the injected clock. */
sealed interface MealEvent {
    val eventId: String
    val atEpochMs: Long
    val writer: String

    /**
     * From [atEpochMs] on, the user vouches that everything eaten with carbohydrates is noted here. Before it the log
     * knows nothing, so the history can never claim an earlier coverage.
     */
    data class TrackingStarted(override val eventId: String, override val atEpochMs: Long, override val writer: String) :
        MealEvent

    /**
     * Something eaten at [atEpochMs]. [carbsText] is always stated, and may be `0`. [fiberText], [fatText] and
     * [proteinText] are null when they were not stated. [doseEventId] names the dose of the local dose ledger noted
     * in the same act, when there was one; it is a reference for the history only.
     */
    data class Meal(
        override val eventId: String,
        override val atEpochMs: Long,
        override val writer: String,
        val carbsText: String,
        val fiberText: String?,
        val fatText: String?,
        val proteinText: String?,
        val name: String?,
        val doseEventId: String?,
        /** When it was eaten, if the user stated it (ADR 0045); null means at [atEpochMs]. */
        val occurredAtEpochMs: Long? = null,
        /** Free text of the user, or null. */
        val note: String? = null,
        /** The meal this one corrects (ADR 0045), or null. */
        val replacesEventId: String? = null,
        /** ADR 0079: the temporary modes on when the meal was noted; a correction keeps them. */
        val modes: Set<MealMode> = emptySet(),
        /**
         * ADR 0113: the person noted it as the carbohydrates taken for a low glucose. They count in every total and in
         * COB as those of any meal; only what expects a meal to have a dose leaves it out. A correction keeps it.
         */
        val rescue: Boolean = false,
    ) : MealEvent {
        /** The instant it was eaten: the one COB, totals, days and marks use. */
        val takenAtEpochMs: Long get() = occurredAtEpochMs ?: atEpochMs
    }

    /** Voids the meal [mealEventId]; the meal row stays in the log. */
    data class Void(
        override val eventId: String,
        override val atEpochMs: Long,
        override val writer: String,
        val mealEventId: String,
    ) : MealEvent
}

object MealEvents {
    private val EVENT_ID = Regex("[A-Za-z0-9_-]{1,64}")

    /** Technical storage bound of a meal name, not a clinical limit. */
    const val MAX_NAME_LENGTH = 200

    /** Technical storage bound of a note, not a clinical limit. */
    const val MAX_NOTE_LENGTH = 500

    /** A note is one line of visible text: not blank, bounded, without control characters. */
    fun isNote(text: String): Boolean = text.isNotBlank() && text.length <= MAX_NOTE_LENGTH && text.none { it.isISOControl() }

    /** `(0|[1-9][0-9]{0,5})(\.[0-9]{0,2}[1-9])?`, read by hand: a long log checks thousands (ADR 0131). */
    fun isQuantity(text: String): Boolean {
        val dot = text.indexOf('.')
        val whole = if (dot < 0) text.length else dot
        if (whole !in 1..6 || (whole > 1 && text[0] == '0')) return false
        if (dot >= 0 && (text.length - dot - 1 !in 1..3 || text.last() == '0')) return false
        return text.indices.all { it == dot || text[it] in '0'..'9' }
    }

    /** Structural validation shared by the use case and the storage codec. Returns a stable code or null. */
    fun defect(event: MealEvent): String? {
        if (!EVENT_ID.matches(event.eventId)) return MealLogCodes.INVALID_EVENT_ID
        if (event.writer.isEmpty() || event.writer.length > 128 || event.writer.any { it.code !in 0x20..0x7e }) {
            return MealLogCodes.INVALID_WRITER
        }
        return when (event) {
            is MealEvent.TrackingStarted -> null
            is MealEvent.Void -> if (EVENT_ID.matches(event.mealEventId)) null else MealLogCodes.INVALID_EVENT_ID
            is MealEvent.Meal -> when {
                listOfNotNull(event.carbsText, event.fiberText, event.fatText, event.proteinText).any { !isQuantity(it) } ->
                    MealLogCodes.QUANTITY_NOT_CANONICAL
                event.name != null && (event.name.isBlank() || event.name.length > MAX_NAME_LENGTH ||
                    event.name.any { it.isISOControl() }) -> MealLogCodes.INVALID_NAME
                event.doseEventId != null && !EVENT_ID.matches(event.doseEventId) -> MealLogCodes.INVALID_EVENT_ID
                event.note != null && !isNote(event.note) -> MealLogCodes.INVALID_NOTE
                event.replacesEventId != null && (!EVENT_ID.matches(event.replacesEventId) ||
                    event.replacesEventId == event.eventId) -> MealLogCodes.INVALID_EVENT_ID
                event.occurredAtEpochMs != null && event.occurredAtEpochMs > event.atEpochMs -> MealLogCodes.OCCURRED_AFTER_NOTE
                event.rescue && event.doseEventId != null -> MealLogCodes.RESCUE_WITH_DOSE
                else -> null
            }
        }
    }
}

/**
 * What the log holds. [trackingSinceEpochMs] is null until the user starts the log. [meals] are the meals in force
 * (neither voided nor replaced), in the order they were appended; [voided] the voided ones and [replaced] the corrected
 * ones (ADR 0045), both kept for audit.
 */
data class MealLogState(
    val trackingSinceEpochMs: Long?,
    val meals: List<MealEvent.Meal>,
    val voided: List<MealEvent.Meal>,
    val replaced: List<MealEvent.Meal> = emptyList(),
) {
    companion object {
        /** Folds events in append order. Returns null when they are inconsistent, which the store reports as corrupt. */
        fun fold(events: List<MealEvent>): MealLogState? {
            var since: Long? = null
            val meals = LinkedHashMap<String, MealEvent.Meal>()
            val voided = LinkedHashMap<String, MealEvent.Meal>()
            val replaced = LinkedHashMap<String, MealEvent.Meal>()
            val ids = HashSet<String>()
            for (event in events) {
                if (MealEvents.defect(event) != null || !ids.add(event.eventId)) return null
                when (event) {
                    is MealEvent.TrackingStarted -> if (since != null) return null else since = event.atEpochMs
                    is MealEvent.Meal -> {
                        if (since == null) return null
                        event.replacesEventId?.let { replaced[it] = meals.remove(it) ?: return null }
                        meals[event.eventId] = event
                    }
                    is MealEvent.Void -> voided[event.mealEventId] = meals.remove(event.mealEventId) ?: return null
                }
            }
            return MealLogState(since, meals.values.toList(), voided.values.toList(), replaced.values.toList())
        }
    }
}

sealed interface MealLogRead {
    data class Available(val state: MealLogState) : MealLogRead

    /** The log could not be read. Unknown history is never an empty history. */
    data class Failed(val code: String) : MealLogRead
}

sealed interface MealAppendOutcome {
    data object Appended : MealAppendOutcome

    /** The same event was already stored: a retry, not a second meal. */
    data object Replayed : MealAppendOutcome
    data class Rejected(val code: String) : MealAppendOutcome
}

/**
 * Storage port. [append] stores the event durably and atomically, enforces the invariants against the stored events
 * and is idempotent on [MealEvent.eventId]: an identical event is [MealAppendOutcome.Replayed], a different event with
 * the same id is rejected with [MealLogCodes.EVENT_ID_CONFLICT].
 */
interface MealLog {
    fun read(): MealLogRead
    fun append(event: MealEvent): MealAppendOutcome
}

fun interface MealClock {
    fun nowEpochMs(): Long
}

/** Invariants of an append against the current state, shared by every store. */
object MealLogRules {
    /** A retry carries the instant of its own attempt: the intent is everything but the instant. */
    fun sameIntent(stored: MealEvent, event: MealEvent): Boolean = when (stored) {
        is MealEvent.TrackingStarted -> stored.copy(atEpochMs = event.atEpochMs) == event
        is MealEvent.Meal -> stored.copy(atEpochMs = event.atEpochMs) == event
        is MealEvent.Void -> stored.copy(atEpochMs = event.atEpochMs) == event
    }

    fun check(state: MealLogState, stored: MealEvent?, event: MealEvent): MealAppendOutcome {
        MealEvents.defect(event)?.let { return MealAppendOutcome.Rejected(it) }
        if (stored != null) {
            return if (sameIntent(stored, event)) MealAppendOutcome.Replayed
            else MealAppendOutcome.Rejected(MealLogCodes.EVENT_ID_CONFLICT)
        }
        val since = state.trackingSinceEpochMs
        return when (event) {
            is MealEvent.TrackingStarted -> if (since != null) MealAppendOutcome.Rejected(MealLogCodes.TRACKING_ALREADY_STARTED)
                else MealAppendOutcome.Appended
            is MealEvent.Meal -> when {
                since == null -> MealAppendOutcome.Rejected(MealLogCodes.TRACKING_NOT_STARTED)
                event.atEpochMs < since -> MealAppendOutcome.Rejected(MealLogCodes.CLOCK_BEFORE_TRACKING)
                event.takenAtEpochMs < since -> MealAppendOutcome.Rejected(MealLogCodes.OCCURRED_BEFORE_TRACKING)
                event.replacesEventId != null -> correction(state, event)
                else -> MealAppendOutcome.Appended
            }
            is MealEvent.Void -> when {
                state.voided.any { it.eventId == event.mealEventId } -> MealAppendOutcome.Rejected(MealLogCodes.ALREADY_VOIDED)
                state.replaced.any { it.eventId == event.mealEventId } -> MealAppendOutcome.Rejected(MealLogCodes.ALREADY_REPLACED)
                state.meals.none { it.eventId == event.mealEventId } -> MealAppendOutcome.Rejected(MealLogCodes.UNKNOWN_MEAL)
                else -> MealAppendOutcome.Appended
            }
        }
    }

    /**
     * A correction replaces a meal in force and keeps the dose it was noted with, its modes (ADR 0079) and whether it
     * was a rescue (ADR 0113).
     */
    private fun correction(state: MealLogState, event: MealEvent.Meal): MealAppendOutcome {
        val target = event.replacesEventId
        val original = state.meals.firstOrNull { it.eventId == target } ?: return MealAppendOutcome.Rejected(when {
            state.voided.any { it.eventId == target } -> MealLogCodes.ALREADY_VOIDED
            state.replaced.any { it.eventId == target } -> MealLogCodes.ALREADY_REPLACED
            else -> MealLogCodes.UNKNOWN_MEAL
        })
        return if (original.doseEventId != event.doseEventId || original.modes != event.modes) {
            MealAppendOutcome.Rejected(MealLogCodes.CORRECTION_DOSE_MISMATCH)
        }
        else if (original.rescue != event.rescue) MealAppendOutcome.Rejected(MealLogCodes.CORRECTION_RESCUE_MISMATCH)
        else MealAppendOutcome.Appended
    }
}

/** What the user states about a meal. A blank nutrient is passed as null: unknown, never zero. */
data class MealNote(
    val carbsText: String,
    val fiberText: String? = null,
    val fatText: String? = null,
    val proteinText: String? = null,
    val name: String? = null,
)

/**
 * Use cases of the log. The caller passes one [eventId] per user intent and keeps it across retries. The instant
 * a meal is noted comes from the injected clock; only a correction states when it was eaten (ADR 0045).
 */
class MealHistoryLog(private val log: MealLog, private val clock: MealClock, private val writer: String) {
    fun read(): MealLogRead = log.read()

    fun startTracking(eventId: String): MealAppendOutcome =
        log.append(MealEvent.TrackingStarted(eventId, clock.nowEpochMs(), writer))

    /** ADR 0079: [modes] are the temporary modes on now. */
    fun noteMeal(eventId: String, note: MealNote, doseEventId: String? = null, modes: Set<MealMode> = emptySet()):
        MealAppendOutcome = log.append(MealEvent.Meal(eventId, clock.nowEpochMs(), writer, note.carbsText, note.fiberText,
            note.fatText, note.proteinText, note.name, doseEventId, modes = modes))

    /**
     * ADR 0113: notes [carbsText] grams taken at [takenAtEpochMs] for a low glucose. It is a meal without a dose, marked
     * as a rescue; what was not stated (fibre, fat, protein) stays unknown.
     */
    fun noteRescue(eventId: String, carbsText: String, takenAtEpochMs: Long, modes: Set<MealMode> = emptySet()):
        MealAppendOutcome = log.append(MealEvent.Meal(eventId, clock.nowEpochMs(), writer, carbsText, null, null, null, null,
            null, occurredAtEpochMs = takenAtEpochMs, modes = modes, rescue = true))

    fun voidMeal(eventId: String, mealEventId: String): MealAppendOutcome =
        log.append(MealEvent.Void(eventId, clock.nowEpochMs(), writer, mealEventId))

    /**
     * ADR 0045: corrects [original] with what the user states now, the instant it was eaten and a note. The correction
     * keeps the dose [original] was noted with and whether it was a rescue; [original] stays stored for audit.
     */
    fun correctMeal(eventId: String, original: MealEvent.Meal, meal: MealNote, takenAtEpochMs: Long, note: String?):
        MealAppendOutcome = log.append(MealEvent.Meal(eventId, clock.nowEpochMs(), writer, meal.carbsText, meal.fiberText,
            meal.fatText, meal.proteinText, meal.name, original.doseEventId, takenAtEpochMs, note, original.eventId,
            original.modes, original.rescue))
}

/** In-memory log for tests and previews. Not durable. */
class InMemoryMealLog : MealLog {
    private val events = mutableListOf<MealEvent>()

    override fun read(): MealLogRead =
        MealLogState.fold(events)?.let { MealLogRead.Available(it) } ?: MealLogRead.Failed(MealLogCodes.CORRUPT_ROW)

    override fun append(event: MealEvent): MealAppendOutcome {
        val state = MealLogState.fold(events) ?: return MealAppendOutcome.Rejected(MealLogCodes.CORRUPT_ROW)
        val outcome = MealLogRules.check(state, events.firstOrNull { it.eventId == event.eventId }, event)
        if (outcome == MealAppendOutcome.Appended) events += event
        return outcome
    }
}
