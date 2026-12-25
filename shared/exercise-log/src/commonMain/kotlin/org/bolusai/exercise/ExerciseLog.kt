package org.bolusai.exercise

/**
 * Local log of the exercise the user says was done and when (ADR 0115). Every entry is a local note: it grants no
 * treatment authority, never enters a bolus, the IOB, the COB, Autosens or the ISF check, is never synchronised and
 * never leaves the phone. The log is append-only, as the meal log (ADR 0045): a wrong session is corrected by a new one
 * that names it ([ExerciseEvent.Session.replacesEventId]) or voided by a new event, never edited or deleted.
 *
 * A session without minutes is still running: its end is not known, and it is never guessed.
 */
enum class ExerciseIntensity(val code: String) {
    LOW("low"),
    MODERATE("moderate"),
    HIGH("high"),
    ;

    companion object {
        fun fromCode(code: String): ExerciseIntensity? = entries.firstOrNull { it.code == code }
    }
}

object ExerciseLogCodes {
    const val STATUS = "local_note_not_treatment_authority"
    const val INVALID_EVENT_ID = "exercise_log.invalid_event_id"
    const val INVALID_WRITER = "exercise_log.invalid_writer"
    const val INVALID_NOTE = "exercise_log.invalid_note"
    const val INVALID_DURATION = "exercise_log.invalid_duration"
    const val STARTED_AFTER_NOTE = "exercise_log.started_after_note"
    const val ALREADY_RUNNING = "exercise_log.already_running"
    const val NOT_RUNNING = "exercise_log.not_running"
    const val UNKNOWN_SESSION = "exercise_log.unknown_session"
    const val ALREADY_VOIDED = "exercise_log.session_already_voided"
    const val ALREADY_REPLACED = "exercise_log.session_already_replaced"
    const val EVENT_ID_CONFLICT = "exercise_log.event_id_conflict"
    const val WRITE_FAILED = "exercise_log.write_failed"
    const val READ_FAILED = "exercise_log.read_failed"
    const val UNSUPPORTED_SCHEMA = "exercise_log.unsupported_schema"
    const val CORRUPT_ROW = "exercise_log.corrupt_row"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "exercise_log.unavailable_in_instrumentation"
}

/** One appended fact. [eventId] is the idempotency key chosen once per user intent. [atEpochMs] is the injected clock. */
sealed interface ExerciseEvent {
    val eventId: String
    val atEpochMs: Long
    val writer: String

    /**
     * Exercise from [startedAtEpochMs], never after the instant it is noted. [durationMinutes] are the whole minutes the
     * user stated; null means it is still running.
     */
    data class Session(
        override val eventId: String,
        override val atEpochMs: Long,
        override val writer: String,
        val startedAtEpochMs: Long,
        val durationMinutes: Int?,
        val intensity: ExerciseIntensity,
        /** Free text of the user, or null. */
        val note: String? = null,
        /** The session this one corrects or ends, or null. */
        val replacesEventId: String? = null,
    ) : ExerciseEvent {
        val running: Boolean get() = durationMinutes == null

        /** The end the user stated; null while running. */
        val endedAtEpochMs: Long? get() = durationMinutes?.let { startedAtEpochMs + it * ExerciseEvents.MINUTE_MS }
    }

    /** Voids the session [sessionEventId]; its row stays in the log. */
    data class Void(
        override val eventId: String,
        override val atEpochMs: Long,
        override val writer: String,
        val sessionEventId: String,
    ) : ExerciseEvent
}

object ExerciseEvents {
    private val EVENT_ID = Regex("[A-Za-z0-9_-]{1,64}")
    const val MINUTE_MS: Long = 60_000L

    /** Four digits, as the minutes of the planned exercise of Bolo: a bound of the field, not a clinical limit. */
    const val MAX_MINUTES: Int = 9_999

    /** Technical storage bound of a note, not a clinical limit. */
    const val MAX_NOTE_LENGTH: Int = 500

    /** A note is one line of visible text: not blank, bounded, without control characters. */
    fun isNote(text: String): Boolean = text.isNotBlank() && text.length <= MAX_NOTE_LENGTH && text.none { it.isISOControl() }

    /** Structural validation shared by the use case and the storage codec. Returns a stable code or null. */
    fun defect(event: ExerciseEvent): String? {
        if (!EVENT_ID.matches(event.eventId)) return ExerciseLogCodes.INVALID_EVENT_ID
        if (event.writer.isEmpty() || event.writer.length > 128 || event.writer.any { it.code !in 0x20..0x7e }) {
            return ExerciseLogCodes.INVALID_WRITER
        }
        return when (event) {
            is ExerciseEvent.Void -> if (EVENT_ID.matches(event.sessionEventId)) null else ExerciseLogCodes.INVALID_EVENT_ID
            is ExerciseEvent.Session -> when {
                event.durationMinutes != null && event.durationMinutes !in 1..MAX_MINUTES -> ExerciseLogCodes.INVALID_DURATION
                event.startedAtEpochMs > event.atEpochMs -> ExerciseLogCodes.STARTED_AFTER_NOTE
                event.note != null && !isNote(event.note) -> ExerciseLogCodes.INVALID_NOTE
                event.replacesEventId != null && (!EVENT_ID.matches(event.replacesEventId) ||
                    event.replacesEventId == event.eventId) -> ExerciseLogCodes.INVALID_EVENT_ID
                else -> null
            }
        }
    }
}

/**
 * What the log holds. [sessions] are the ones in force (neither voided nor replaced), in the order they were appended;
 * [voided] and [replaced] are kept for audit.
 */
data class ExerciseLogState(
    val sessions: List<ExerciseEvent.Session>,
    val voided: List<ExerciseEvent.Session> = emptyList(),
    val replaced: List<ExerciseEvent.Session> = emptyList(),
) {
    /** The session still running, if any: there is never more than one. */
    val running: ExerciseEvent.Session? get() = sessions.firstOrNull { it.running }

    companion object {
        /** Folds events in append order. Returns null when they are inconsistent, which the store reports as corrupt. */
        fun fold(events: List<ExerciseEvent>): ExerciseLogState? {
            val sessions = LinkedHashMap<String, ExerciseEvent.Session>()
            val voided = LinkedHashMap<String, ExerciseEvent.Session>()
            val replaced = LinkedHashMap<String, ExerciseEvent.Session>()
            val ids = HashSet<String>()
            for (event in events) {
                if (ExerciseEvents.defect(event) != null || !ids.add(event.eventId)) return null
                when (event) {
                    is ExerciseEvent.Session -> {
                        event.replacesEventId?.let { replaced[it] = sessions.remove(it) ?: return null }
                        if (event.running && sessions.values.any { it.running }) return null
                        sessions[event.eventId] = event
                    }
                    is ExerciseEvent.Void -> voided[event.sessionEventId] = sessions.remove(event.sessionEventId) ?: return null
                }
            }
            return ExerciseLogState(sessions.values.toList(), voided.values.toList(), replaced.values.toList())
        }
    }
}

sealed interface ExerciseLogRead {
    data class Available(val state: ExerciseLogState) : ExerciseLogRead

    /** The log could not be read. An unknown log is never an empty one. */
    data class Failed(val code: String) : ExerciseLogRead
}

sealed interface ExerciseAppendOutcome {
    data object Appended : ExerciseAppendOutcome

    /** The same event was already stored: a retry, not a second session. */
    data object Replayed : ExerciseAppendOutcome
    data class Rejected(val code: String) : ExerciseAppendOutcome
}

/**
 * Storage port. [append] stores the event durably and atomically, enforces [ExerciseLogRules] against the stored events
 * and is idempotent on [ExerciseEvent.eventId].
 */
interface ExerciseLog {
    fun read(): ExerciseLogRead
    fun append(event: ExerciseEvent): ExerciseAppendOutcome
}

fun interface ExerciseClock {
    fun nowEpochMs(): Long
}

/** Invariants of an append against the current state, shared by every store. */
object ExerciseLogRules {
    /** A retry carries the instant of its own attempt, also as the start of a session begun «now». */
    fun sameIntent(stored: ExerciseEvent, event: ExerciseEvent): Boolean = when (stored) {
        is ExerciseEvent.Void -> stored.copy(atEpochMs = event.atEpochMs) == event
        is ExerciseEvent.Session -> stored.copy(
            atEpochMs = event.atEpochMs,
            startedAtEpochMs = if (stored.startedAtEpochMs == stored.atEpochMs) event.atEpochMs else stored.startedAtEpochMs,
        ) == event
    }

    fun check(state: ExerciseLogState, stored: ExerciseEvent?, event: ExerciseEvent): ExerciseAppendOutcome {
        ExerciseEvents.defect(event)?.let { return ExerciseAppendOutcome.Rejected(it) }
        if (stored != null) {
            return if (sameIntent(stored, event)) ExerciseAppendOutcome.Replayed
            else ExerciseAppendOutcome.Rejected(ExerciseLogCodes.EVENT_ID_CONFLICT)
        }
        val target = when (event) {
            is ExerciseEvent.Session -> event.replacesEventId
            is ExerciseEvent.Void -> event.sessionEventId
        }
        if (target != null && state.sessions.none { it.eventId == target }) return ExerciseAppendOutcome.Rejected(when {
            state.voided.any { it.eventId == target } -> ExerciseLogCodes.ALREADY_VOIDED
            state.replaced.any { it.eventId == target } -> ExerciseLogCodes.ALREADY_REPLACED
            else -> ExerciseLogCodes.UNKNOWN_SESSION
        })
        val running = state.running
        return if (event is ExerciseEvent.Session && event.running && running != null && running.eventId != target) {
            ExerciseAppendOutcome.Rejected(ExerciseLogCodes.ALREADY_RUNNING)
        } else ExerciseAppendOutcome.Appended
    }
}

/**
 * Use cases of the log. The caller passes one `eventId` per user intent and keeps it across retries. The instant of a
 * note comes from the injected clock.
 */
class ExerciseHistory(private val log: ExerciseLog, private val clock: ExerciseClock, private val writer: String) {
    fun read(): ExerciseLogRead = log.read()

    /** Exercise that began at [startedAtEpochMs] and lasts [durationMinutes]. */
    fun note(eventId: String, startedAtEpochMs: Long, durationMinutes: Int, intensity: ExerciseIntensity, note: String? = null):
        ExerciseAppendOutcome = log.append(ExerciseEvent.Session(eventId, clock.nowEpochMs(), writer, startedAtEpochMs,
            durationMinutes, intensity, note))

    /** «Empezar ahora»: a session that runs until [finish]. */
    fun start(eventId: String, intensity: ExerciseIntensity, note: String? = null): ExerciseAppendOutcome {
        val now = clock.nowEpochMs()
        return log.append(ExerciseEvent.Session(eventId, now, writer, now, null, intensity, note))
    }

    /** «Terminar»: corrects the running [session] with the minutes it has lasted, a started minute counting whole. */
    fun finish(eventId: String, session: ExerciseEvent.Session): ExerciseAppendOutcome {
        if (!session.running) return ExerciseAppendOutcome.Rejected(ExerciseLogCodes.NOT_RUNNING)
        val now = clock.nowEpochMs()
        val elapsed = now - session.startedAtEpochMs
        if (elapsed < 0) return ExerciseAppendOutcome.Rejected(ExerciseLogCodes.STARTED_AFTER_NOTE)
        val minutes = ((elapsed + ExerciseEvents.MINUTE_MS - 1) / ExerciseEvents.MINUTE_MS).coerceAtLeast(1)
        if (minutes > ExerciseEvents.MAX_MINUTES) return ExerciseAppendOutcome.Rejected(ExerciseLogCodes.INVALID_DURATION)
        return log.append(ExerciseEvent.Session(eventId, now, writer, session.startedAtEpochMs, minutes.toInt(),
            session.intensity, session.note, session.eventId))
    }

    /** Corrects [original] with what the user states now; null minutes leave it running. */
    fun correct(eventId: String, original: ExerciseEvent.Session, startedAtEpochMs: Long, durationMinutes: Int?,
                intensity: ExerciseIntensity, note: String?): ExerciseAppendOutcome =
        log.append(ExerciseEvent.Session(eventId, clock.nowEpochMs(), writer, startedAtEpochMs, durationMinutes, intensity,
            note, original.eventId))

    fun void(eventId: String, sessionEventId: String): ExerciseAppendOutcome =
        log.append(ExerciseEvent.Void(eventId, clock.nowEpochMs(), writer, sessionEventId))
}

/** In-memory log for tests and previews. Not durable. */
class InMemoryExerciseLog : ExerciseLog {
    private val events = mutableListOf<ExerciseEvent>()

    override fun read(): ExerciseLogRead =
        ExerciseLogState.fold(events)?.let { ExerciseLogRead.Available(it) } ?: ExerciseLogRead.Failed(ExerciseLogCodes.CORRUPT_ROW)

    override fun append(event: ExerciseEvent): ExerciseAppendOutcome {
        val state = ExerciseLogState.fold(events) ?: return ExerciseAppendOutcome.Rejected(ExerciseLogCodes.CORRUPT_ROW)
        val outcome = ExerciseLogRules.check(state, events.firstOrNull { it.eventId == event.eventId }, event)
        if (outcome == ExerciseAppendOutcome.Appended) events += event
        return outcome
    }
}
