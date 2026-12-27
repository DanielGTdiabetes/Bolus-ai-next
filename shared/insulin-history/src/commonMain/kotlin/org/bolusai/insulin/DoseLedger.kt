package org.bolusai.insulin

/**
 * Local ledger of rapid-acting doses the user says were administered (ADR 0028). It is the producer of the dose
 * history the candidate IOB reads. Every entry is a local note: it grants no treatment authority, is never
 * synchronised and never reaches Legacy. The ledger is append-only: a wrong dose is voided by a new event, never
 * edited or deleted.
 *
 * No clinical value lives here: no DIA, no window, no maximum dose. Units are the canonical decimal text the user
 * confirmed (at most 6 integer and 3 fractional digits, a representation bound).
 *
 * ADR 0045: a dose is corrected by a new dose that names the one it replaces ([DoseEvent.Dose.replacesEventId]); the
 * replaced dose stays stored and leaves every total and IOB. A dose may declare when it was given
 * ([DoseEvent.Dose.occurredAtEpochMs]), never after the instant it is noted and never before the ledger started.
 */
enum class DoseOrigin(val code: String) {
    /** The total of a test calculation that the user confirmed as administered. */
    TEST_CALCULATION("test_calculation"),

    /** A dose typed by the user, not tied to a calculation. */
    USER_NOTE("user_note"),
    ;

    companion object {
        fun fromCode(code: String): DoseOrigin? = entries.firstOrNull { it.code == code }
    }
}

/**
 * ADR 0079: a temporary mode that was on when a dose was noted. It travels with the dose so later analyses (the
 * ISF check and Autosens) leave it out, as they leave out notes that say it.
 */
enum class DoseMode(val code: String) {
    SICK("sick"),
    ALCOHOL("alcohol"),
    ;

    companion object {
        fun fromCode(code: String): DoseMode? = entries.firstOrNull { it.code == code }

        /** Storage text: the codes in declaration order, comma separated; null for none. */
        fun encode(modes: Set<DoseMode>): String? = entries.filter { it in modes }.joinToString(",") { it.code }.ifEmpty { null }

        /** Strict inverse of [encode]: null when the text is not exactly what [encode] writes. */
        fun decode(text: String?): Set<DoseMode>? {
            if (text == null) return emptySet()
            val modes = text.split(",").map { fromCode(it) ?: return null }.toSet()
            return if (modes.isNotEmpty() && encode(modes) == text) modes else null
        }
    }
}

/**
 * ADR 0129: the rapid-acting insulin of a dose, one of the two the owner has prescribed. It is only noted: the IOB, the
 * calculation and what is sent elsewhere do not read it.
 */
enum class RapidInsulin(val code: String) {
    FIASP("fiasp"),
    NOVORAPID("novorapid"),
    ;

    companion object {
        /** The usual one (owner, 2026-12-27: «por defecto fiasp»); the one in use until another is saved in Ajustes. */
        val USUAL = FIASP

        fun fromCode(code: String): RapidInsulin? = entries.firstOrNull { it.code == code }
    }
}

/** Stable codes of the ledger. They never carry values. */
object DoseLedgerCodes {
    const val STATUS = "local_note_not_treatment_authority"
    const val INVALID_EVENT_ID = "dose_ledger.invalid_event_id"
    const val UNITS_NOT_CANONICAL = "dose_ledger.units_not_canonical"
    const val UNITS_NOT_POSITIVE = "dose_ledger.units_not_positive"
    const val INVALID_FINGERPRINT = "dose_ledger.invalid_calculation_fingerprint"
    const val INVALID_CALCULATION_RECORD = "dose_ledger.invalid_calculation_record"
    const val FINGERPRINT_ORIGIN_MISMATCH = "dose_ledger.calculation_fingerprint_origin_mismatch"
    const val INVALID_WRITER = "dose_ledger.invalid_writer"
    const val TRACKING_NOT_STARTED = "dose_ledger.tracking_not_started"
    const val TRACKING_ALREADY_STARTED = "dose_ledger.tracking_already_started"
    const val CLOCK_BEFORE_TRACKING = "dose_ledger.clock_before_tracking_start"
    const val UNKNOWN_DOSE = "dose_ledger.unknown_dose"
    const val ALREADY_VOIDED = "dose_ledger.dose_already_voided"
    const val ALREADY_REPLACED = "dose_ledger.dose_already_replaced"
    const val CORRECTION_ORIGIN_MISMATCH = "dose_ledger.correction_origin_mismatch"
    const val OCCURRED_AFTER_NOTE = "dose_ledger.occurred_after_note"
    const val OCCURRED_BEFORE_TRACKING = "dose_ledger.occurred_before_tracking_start"
    const val INVALID_NOTE = "dose_ledger.invalid_note"
    const val INVALID_CALCULATED_UNITS = "dose_ledger.invalid_calculated_units"
    const val INVALID_MEAL_LINK = "dose_ledger.invalid_meal_link"
    const val INVALID_SICK_SUPPLEMENT = "dose_ledger.invalid_sick_supplement"
    const val EVENT_ID_CONFLICT = "dose_ledger.event_id_conflict"
    const val WRITE_FAILED = "dose_ledger.write_failed"
    const val READ_FAILED = "dose_ledger.read_failed"
    const val UNSUPPORTED_SCHEMA = "dose_ledger.unsupported_schema"
    const val CORRUPT_ROW = "dose_ledger.corrupt_row"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "dose_ledger.unavailable_in_instrumentation"
}

/**
 * Immutable audit record of the test calculation a dose came from, stored with the dose so it survives the process
 * (AGENTS.md section 6). [requestText] is the canonical text of the engine request (normalised inputs, profile version
 * and fingerprint, engine and rule set) whose SHA-256 is [inputSha256]; [resultText] is the breakdown, total, warnings
 * and identities of the result, including the IOB used. The ledger stores them verbatim and never interprets them.
 *
 * ADR 0131: [DoseLedger.read] may return the fingerprint alone ([unread]): the texts are stored and
 * [DoseLedger.calculation] reads them. Asking an unread record for a text is a programming error, never an empty text.
 */
class CalculationRecord private constructor(val inputSha256: String, private val texts: Texts?) {
    private data class Texts(val request: String, val result: String)

    constructor(inputSha256: String, requestText: String, resultText: String) : this(inputSha256, Texts(requestText, resultText))

    val hasTexts: Boolean get() = texts != null
    val requestText: String get() = checkNotNull(texts) { "dose_ledger.calculation_not_read" }.request
    val resultText: String get() = checkNotNull(texts) { "dose_ledger.calculation_not_read" }.result

    fun copy(inputSha256: String = this.inputSha256, requestText: String = this.requestText, resultText: String = this.resultText) =
        CalculationRecord(inputSha256, requestText, resultText)

    override fun equals(other: Any?) = other is CalculationRecord && inputSha256 == other.inputSha256 && texts == other.texts
    override fun hashCode() = inputSha256.hashCode()
    override fun toString() = "CalculationRecord($inputSha256, read=$hasTexts)"

    companion object {
        /** Technical storage bound of each text, not a clinical limit. */
        const val MAX_TEXT_LENGTH = 65_536

        fun unread(inputSha256: String) = CalculationRecord(inputSha256, null)
    }
}

/**
 * ADR 0064: the imported meal a dose was calculated for. [mealId] is the meal's identity (`mfp:<date>:<meal>`),
 * [mealRevision] the revision of the meal the calculation used and [coverageText] the engine's coverage record of that
 * calculation, stored verbatim and never interpreted here.
 */
data class MealLink(val mealId: String, val mealRevision: Long, val coverageText: String) {
    companion object {
        /** Technical storage bounds, not clinical limits. */
        const val MAX_ID_LENGTH = 200
        const val MAX_TEXT_LENGTH = 2_048
    }
}

/** One appended fact. [eventId] is the idempotency key chosen once per user intent. [atEpochMs] is the injected clock. */
sealed interface DoseEvent {
    val eventId: String
    val atEpochMs: Long
    val writer: String

    /**
     * From [atEpochMs] on, the user vouches that every rapid-acting dose is noted here. Before it the ledger knows
     * nothing, so the history can never claim an earlier coverage.
     */
    data class TrackingStarted(override val eventId: String, override val atEpochMs: Long, override val writer: String) :
        DoseEvent

    /**
     * A dose noted at [atEpochMs] and administered at [takenAtEpochMs]. Extended boluses are not recorded yet: every
     * dose is an ordinary bolus.
     */
    data class Dose(
        override val eventId: String,
        override val atEpochMs: Long,
        override val writer: String,
        val unitsText: String,
        val origin: DoseOrigin,
        /** The test calculation the dose came from; present exactly for [DoseOrigin.TEST_CALCULATION]. */
        val calculation: CalculationRecord?,
        /** When it was given, if the user stated it (ADR 0045); null means at [atEpochMs]. */
        val occurredAtEpochMs: Long? = null,
        /** Free text of the user, or null. */
        val note: String? = null,
        /** The dose this one corrects (ADR 0045), or null. */
        val replacesEventId: String? = null,
        /**
         * ADR 0064: the units the calculation proposed for this dose, when it came from one: the total, the first part of
         * a dual plan or its planned second part. [unitsText] is what the user says was given, the one IOB uses.
         */
        val calculatedUnitsText: String? = null,
        /** ADR 0064: the imported meal the dose was calculated for, or null. */
        val meal: MealLink? = null,
        /** ADR 0079: the temporary modes on when the dose was noted. */
        val modes: Set<DoseMode> = emptySet(),
        /**
         * ADR 0079: the sick-day supplement the calculation of this dose added, when it added one. It marks the dose as a
         * supplement for the two-hour interval; only a dose of a calculation in sick mode carries it.
         */
        val sickSupplementUnitsText: String? = null,
        /** ADR 0129: the insulin stated for the dose; null in the doses noted before it could be stated. */
        val insulin: RapidInsulin? = null,
    ) : DoseEvent {
        /** Every dose noted before the choice existed was Fiasp (owner, 2026-12-27); the row itself is never rewritten. */
        val insulinUsed: RapidInsulin get() = insulin ?: RapidInsulin.FIASP

        /** The instant the insulin was given: the one IOB, totals, days and marks use. */
        val takenAtEpochMs: Long get() = occurredAtEpochMs ?: atEpochMs
    }

    /** Voids the dose [doseEventId]; the dose row stays in the ledger. */
    data class Void(
        override val eventId: String,
        override val atEpochMs: Long,
        override val writer: String,
        val doseEventId: String,
    ) : DoseEvent
}

object DoseEvents {
    private val EVENT_ID = Regex("[A-Za-z0-9_-]{1,64}")
    private val UNITS = Regex("^(0|[1-9][0-9]{0,5})(\\.[0-9]{0,2}[1-9])?$")
    private val SHA256 = Regex("[0-9a-f]{64}")

    /** Technical storage bound of a note, not a clinical limit. */
    const val MAX_NOTE_LENGTH = 500

    /** A note is one line of visible text: not blank, bounded, without control characters. */
    fun isNote(text: String): Boolean = text.isNotBlank() && text.length <= MAX_NOTE_LENGTH && text.none { it.isISOControl() }

    private fun mealLink(link: MealLink): Boolean = link.mealRevision > 0 &&
        link.mealId.isNotBlank() && link.mealId.length <= MealLink.MAX_ID_LENGTH && link.mealId.none { it.isISOControl() } &&
        link.coverageText.isNotEmpty() && link.coverageText.length <= MealLink.MAX_TEXT_LENGTH &&
        link.coverageText.none { it.isISOControl() }

    /** Structural validation shared by the use case and the storage codec. Returns a stable code or null. */
    fun defect(event: DoseEvent): String? {
        if (!EVENT_ID.matches(event.eventId)) return DoseLedgerCodes.INVALID_EVENT_ID
        if (event.writer.isEmpty() || event.writer.length > 128 || event.writer.any { it.code !in 0x20..0x7e }) {
            return DoseLedgerCodes.INVALID_WRITER
        }
        return when (event) {
            is DoseEvent.TrackingStarted -> null
            is DoseEvent.Void -> if (EVENT_ID.matches(event.doseEventId)) null else DoseLedgerCodes.INVALID_EVENT_ID
            is DoseEvent.Dose -> when {
                !UNITS.matches(event.unitsText) -> DoseLedgerCodes.UNITS_NOT_CANONICAL
                event.unitsText == "0" -> DoseLedgerCodes.UNITS_NOT_POSITIVE
                event.calculation != null && !SHA256.matches(event.calculation.inputSha256) ->
                    DoseLedgerCodes.INVALID_FINGERPRINT
                event.calculation != null && event.calculation.hasTexts &&
                    listOf(event.calculation.requestText, event.calculation.resultText)
                        .any { it.isEmpty() || it.length > CalculationRecord.MAX_TEXT_LENGTH } ->
                    DoseLedgerCodes.INVALID_CALCULATION_RECORD
                (event.origin == DoseOrigin.TEST_CALCULATION) != (event.calculation != null) ->
                    DoseLedgerCodes.FINGERPRINT_ORIGIN_MISMATCH
                event.note != null && !isNote(event.note) -> DoseLedgerCodes.INVALID_NOTE
                event.replacesEventId != null && (!EVENT_ID.matches(event.replacesEventId) ||
                    event.replacesEventId == event.eventId) -> DoseLedgerCodes.INVALID_EVENT_ID
                event.occurredAtEpochMs != null && event.occurredAtEpochMs > event.atEpochMs ->
                    DoseLedgerCodes.OCCURRED_AFTER_NOTE
                event.calculatedUnitsText != null && !UNITS.matches(event.calculatedUnitsText) ->
                    DoseLedgerCodes.INVALID_CALCULATED_UNITS
                event.meal != null && !mealLink(event.meal) -> DoseLedgerCodes.INVALID_MEAL_LINK
                event.sickSupplementUnitsText != null && (!UNITS.matches(event.sickSupplementUnitsText) ||
                    event.sickSupplementUnitsText == "0" || event.origin != DoseOrigin.TEST_CALCULATION ||
                    DoseMode.SICK !in event.modes) -> DoseLedgerCodes.INVALID_SICK_SUPPLEMENT
                else -> null
            }
        }
    }
}

/**
 * What the ledger holds. [trackingSinceEpochMs] is null until the user starts the ledger. [doses] are the doses in
 * force (neither voided nor replaced), in the order they were appended; [voided] the voided ones and [replaced] the
 * corrected ones (ADR 0045), both kept for audit.
 */
data class LedgerState(
    val trackingSinceEpochMs: Long?,
    val doses: List<DoseEvent.Dose>,
    val voided: List<DoseEvent.Dose>,
    val replaced: List<DoseEvent.Dose> = emptyList(),
) {
    companion object {
        /** Folds events in append order. Returns null when they are inconsistent, which the store reports as corrupt. */
        fun fold(events: List<DoseEvent>): LedgerState? {
            var since: Long? = null
            val doses = LinkedHashMap<String, DoseEvent.Dose>()
            val voided = LinkedHashMap<String, DoseEvent.Dose>()
            val replaced = LinkedHashMap<String, DoseEvent.Dose>()
            val ids = HashSet<String>()
            for (event in events) {
                if (DoseEvents.defect(event) != null || !ids.add(event.eventId)) return null
                when (event) {
                    is DoseEvent.TrackingStarted -> if (since != null) return null else since = event.atEpochMs
                    is DoseEvent.Dose -> {
                        if (since == null) return null
                        event.replacesEventId?.let { replaced[it] = doses.remove(it) ?: return null }
                        doses[event.eventId] = event
                    }
                    is DoseEvent.Void -> voided[event.doseEventId] = doses.remove(event.doseEventId) ?: return null
                }
            }
            return LedgerState(since, doses.values.toList(), voided.values.toList(), replaced.values.toList())
        }
    }
}

sealed interface LedgerRead {
    data class Available(val state: LedgerState) : LedgerRead

    /** The ledger could not be read. Unknown history is never an empty history. */
    data class Failed(val code: String) : LedgerRead
}

sealed interface AppendOutcome {
    data object Appended : AppendOutcome

    /** The same event was already stored: a retry, not a second dose. */
    data object Replayed : AppendOutcome
    data class Rejected(val code: String) : AppendOutcome
}

/**
 * Storage port. [append] stores the event durably and atomically, enforces the ledger invariants against the stored
 * events and is idempotent on [DoseEvent.eventId]: an identical event is [AppendOutcome.Replayed], a different event
 * with the same id is rejected with [DoseLedgerCodes.EVENT_ID_CONFLICT].
 */
interface DoseLedger {
    /** The records of the calculations may come without their texts (ADR 0131). */
    fun read(): LedgerRead

    /** The whole record of the calculation of the dose [eventId], or null when it has none or it cannot be read. */
    fun calculation(eventId: String): CalculationRecord?

    /** A correction of a dose read without its texts is stored with them: the store fills them from the corrected dose. */
    fun append(event: DoseEvent): AppendOutcome
}

fun interface DoseClock {
    fun nowEpochMs(): Long
}

/**
 * Invariants of an append against the current state, shared by every store. [stored] is the event already stored
 * under the same id, if any.
 */
object DoseLedgerRules {
    /** A retry carries the instant of its own attempt: the intent is everything but the instant. */
    fun sameIntent(stored: DoseEvent, event: DoseEvent): Boolean = when (stored) {
        is DoseEvent.TrackingStarted -> stored.copy(atEpochMs = event.atEpochMs) == event
        is DoseEvent.Dose -> stored.copy(atEpochMs = event.atEpochMs) == event
        is DoseEvent.Void -> stored.copy(atEpochMs = event.atEpochMs) == event
    }

    fun check(state: LedgerState, stored: DoseEvent?, event: DoseEvent): AppendOutcome {
        DoseEvents.defect(event)?.let { return AppendOutcome.Rejected(it) }
        if (event is DoseEvent.Dose && event.calculation?.hasTexts == false) {
            return AppendOutcome.Rejected(DoseLedgerCodes.INVALID_CALCULATION_RECORD)
        }
        if (stored != null) {
            return if (sameIntent(stored, event)) AppendOutcome.Replayed
            else AppendOutcome.Rejected(DoseLedgerCodes.EVENT_ID_CONFLICT)
        }
        val since = state.trackingSinceEpochMs
        return when (event) {
            is DoseEvent.TrackingStarted ->
                if (since != null) AppendOutcome.Rejected(DoseLedgerCodes.TRACKING_ALREADY_STARTED) else AppendOutcome.Appended
            is DoseEvent.Dose -> when {
                since == null -> AppendOutcome.Rejected(DoseLedgerCodes.TRACKING_NOT_STARTED)
                event.atEpochMs < since -> AppendOutcome.Rejected(DoseLedgerCodes.CLOCK_BEFORE_TRACKING)
                event.takenAtEpochMs < since -> AppendOutcome.Rejected(DoseLedgerCodes.OCCURRED_BEFORE_TRACKING)
                event.replacesEventId != null -> correction(state, event)
                else -> AppendOutcome.Appended
            }
            is DoseEvent.Void -> when {
                state.voided.any { it.eventId == event.doseEventId } -> AppendOutcome.Rejected(DoseLedgerCodes.ALREADY_VOIDED)
                state.replaced.any { it.eventId == event.doseEventId } -> AppendOutcome.Rejected(DoseLedgerCodes.ALREADY_REPLACED)
                state.doses.none { it.eventId == event.doseEventId } -> AppendOutcome.Rejected(DoseLedgerCodes.UNKNOWN_DOSE)
                else -> AppendOutcome.Appended
            }
        }
    }

    /**
     * A correction replaces a dose in force and keeps its origin, calculation record, calculated units and meal
     * (ADR 0064), and its modes and sick-day supplement (ADR 0079): only what was given (units and
     * insulin, ADR 0129), when and the note change.
     */
    private fun correction(state: LedgerState, event: DoseEvent.Dose): AppendOutcome {
        val target = event.replacesEventId
        val original = state.doses.firstOrNull { it.eventId == target } ?: return AppendOutcome.Rejected(when {
            state.voided.any { it.eventId == target } -> DoseLedgerCodes.ALREADY_VOIDED
            state.replaced.any { it.eventId == target } -> DoseLedgerCodes.ALREADY_REPLACED
            else -> DoseLedgerCodes.UNKNOWN_DOSE
        })
        return if (original.origin != event.origin || original.calculation != event.calculation ||
            original.calculatedUnitsText != event.calculatedUnitsText || original.meal != event.meal ||
            original.modes != event.modes || original.sickSupplementUnitsText != event.sickSupplementUnitsText) {
            AppendOutcome.Rejected(DoseLedgerCodes.CORRECTION_ORIGIN_MISMATCH)
        } else AppendOutcome.Appended
    }
}

/**
 * Use cases of the ledger. The caller passes one [eventId] per user intent and keeps it across retries. The instant
 * a dose is noted comes from the injected clock; only a correction states when it was given (ADR 0045).
 */
class DoseHistoryLog(private val ledger: DoseLedger, private val clock: DoseClock, private val writer: String) {
    fun read(): LedgerRead = ledger.read()

    fun startTracking(eventId: String): AppendOutcome =
        ledger.append(DoseEvent.TrackingStarted(eventId, clock.nowEpochMs(), writer))

    /**
     * ADR 0064: [unitsText] is what the user says was given; [calculatedUnitsText] what the calculation proposed and
     * [meal] the imported meal it was calculated for, when there are. ADR 0079: [modes] the temporary modes on now and
     * [sickSupplementUnitsText] the sick-day supplement of its calculation, if any.
     */
    fun noteDose(eventId: String, unitsText: String, origin: DoseOrigin, calculation: CalculationRecord?,
                 calculatedUnitsText: String? = null, meal: MealLink? = null, modes: Set<DoseMode> = emptySet(),
                 sickSupplementUnitsText: String? = null, insulin: RapidInsulin? = null): AppendOutcome =
        ledger.append(DoseEvent.Dose(eventId, clock.nowEpochMs(), writer, unitsText, origin, calculation,
            calculatedUnitsText = calculatedUnitsText, meal = meal, modes = modes,
            sickSupplementUnitsText = sickSupplementUnitsText, insulin = insulin))

    fun voidDose(eventId: String, doseEventId: String): AppendOutcome =
        ledger.append(DoseEvent.Void(eventId, clock.nowEpochMs(), writer, doseEventId))

    /**
     * ADR 0045: corrects [original] with the units, the instant it was given and the note the user states now. The
     * correction keeps the origin and the calculation record of [original]; [original] stays stored for audit.
     */
    fun correctDose(eventId: String, original: DoseEvent.Dose, unitsText: String, takenAtEpochMs: Long, note: String?,
                    insulin: RapidInsulin? = original.insulin): AppendOutcome =
        ledger.append(DoseEvent.Dose(eventId, clock.nowEpochMs(), writer, unitsText, original.origin,
            original.calculation, takenAtEpochMs, note, original.eventId, original.calculatedUnitsText, original.meal,
            original.modes, original.sickSupplementUnitsText, insulin))
}

/** In-memory ledger for tests and previews. Not durable. */
class InMemoryDoseLedger : DoseLedger {
    private val events = mutableListOf<DoseEvent>()

    override fun read(): LedgerRead =
        LedgerState.fold(events)?.let { LedgerRead.Available(it) } ?: LedgerRead.Failed(DoseLedgerCodes.CORRUPT_ROW)

    override fun calculation(eventId: String): CalculationRecord? =
        events.filterIsInstance<DoseEvent.Dose>().firstOrNull { it.eventId == eventId }?.calculation

    override fun append(event: DoseEvent): AppendOutcome {
        val state = LedgerState.fold(events) ?: return AppendOutcome.Rejected(DoseLedgerCodes.CORRUPT_ROW)
        val outcome = DoseLedgerRules.check(state, events.firstOrNull { it.eventId == event.eventId }, event)
        if (outcome == AppendOutcome.Appended) events += event
        return outcome
    }
}
