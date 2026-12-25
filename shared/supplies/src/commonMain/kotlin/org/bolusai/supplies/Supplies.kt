package org.bolusai.supplies

/**
 * Local stock of supplies (ADR 0052), the counterpart of bolus_ai's `supply_items` (`api/user_data.py`,
 * `SuppliesPage.jsx`) at `e48c4ab896751091f323379b17c6211aff793487`: how many needles and sensors are left, one needle
 * less for each injection noted, and a local notice when fewer remain than the user said. Nothing here is clinical and
 * nothing leaves the phone.
 *
 * The log is append-only: a count says how many there are now, a use takes one away, a threshold says below how many
 * to warn, a notice records that the user was warned on a day. There is no default: an item never counted has an
 * unknown quantity, never zero, and without a threshold nothing is ever said about it. Legacy's literal thresholds
 * (50/20 and 4/2 on its page, 20/50 in its notifications page, 10 and 3 in its bot) and box sizes are not carried over.
 */
enum class SupplyItem(val key: String) {
    /** Legacy's `supplies_needles`; one is used by every injection Legacy notes from the web. */
    NEEDLES("supplies_needles"),

    /** Legacy's `supplies_sensors`; counted by hand, never used up by Legacy. */
    SENSORS("supplies_sensors"),
    ;

    companion object {
        fun of(key: String): SupplyItem? = entries.firstOrNull { it.key == key }
    }
}

object SupplyCodes {
    const val STATUS = "local_inventory_not_clinical"
    const val INVALID_EVENT_ID = "supplies.invalid_event_id"
    const val INVALID_WRITER = "supplies.invalid_writer"
    const val INVALID_QUANTITY = "supplies.invalid_quantity"
    const val INVALID_THRESHOLD = "supplies.invalid_threshold"
    const val INVALID_DAY = "supplies.invalid_day"
    const val INVALID_DECLARATION = "supplies.invalid_declaration"
    const val INVALID_LABEL = "supplies.invalid_label"
    const val INVALID_DURATION = "supplies.invalid_duration"
    const val INVALID_NOTICE_DAYS = "supplies.invalid_notice_days"
    const val DOSE_ALREADY_USED = "supplies.dose_already_used"
    const val ALREADY_NOTIFIED = "supplies.already_notified"
    const val EVENT_ID_CONFLICT = "supplies.event_id_conflict"
    const val WRITE_FAILED = "supplies.write_failed"
    const val READ_FAILED = "supplies.read_failed"
    const val UNSUPPORTED_SCHEMA = "supplies.unsupported_schema"
    const val CORRUPT_ROW = "supplies.corrupt_row"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "supplies.unavailable_in_instrumentation"
}

/** One appended fact about [item]. [eventId] is the idempotency key; [atEpochMs] the injected clock. */
sealed interface SupplyEvent {
    val eventId: String
    val atEpochMs: Long
    val writer: String
    val item: SupplyItem

    /** There are [quantity] now, as the user counted them (Legacy's «Corregir»). */
    data class Count(override val eventId: String, override val atEpochMs: Long, override val writer: String,
                     override val item: SupplyItem, val quantity: Int) : SupplyEvent

    /** Warn when fewer than [threshold] remain; null stops warning. The user's value, never a default. */
    data class Threshold(override val eventId: String, override val atEpochMs: Long, override val writer: String,
                         override val item: SupplyItem, val threshold: Int?) : SupplyEvent

    /**
     * One is used by the dose [doseEventId] (Legacy decrements one needle per dose noted). It takes one away only
     * from a known quantity above zero, as Legacy's `if (needles && needles.quantity > 0)`.
     */
    data class Use(override val eventId: String, override val atEpochMs: Long, override val writer: String,
                   override val item: SupplyItem, val doseEventId: String) : SupplyEvent

    /** The low-stock notice of [item] was shown on the local day [day] (`YYYY-MM-DD`); one per day at most. */
    data class Notice(override val eventId: String, override val atEpochMs: Long, override val writer: String,
                      override val item: SupplyItem, val day: String, val quantity: Int) : SupplyEvent
}

object SupplyEvents {
    private val EVENT_ID = Regex("[A-Za-z0-9_-]{1,64}")
    private val DAY = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$")

    /** Representation bound of a count or threshold, not a clinical limit. */
    const val MAX_QUANTITY = 99_999

    internal fun identityDefect(eventId: String, writer: String): String? = when {
        !EVENT_ID.matches(eventId) -> SupplyCodes.INVALID_EVENT_ID
        writer.isEmpty() || writer.length > 128 || writer.any { it.code !in 0x20..0x7e } -> SupplyCodes.INVALID_WRITER
        else -> null
    }

    fun defect(event: SupplyEvent): String? {
        identityDefect(event.eventId, event.writer)?.let { return it }
        return when (event) {
            is SupplyEvent.Count -> if (event.quantity in 0..MAX_QUANTITY) null else SupplyCodes.INVALID_QUANTITY
            is SupplyEvent.Threshold ->
                if (event.threshold == null || event.threshold in 1..MAX_QUANTITY) null else SupplyCodes.INVALID_THRESHOLD
            is SupplyEvent.Use -> if (EVENT_ID.matches(event.doseEventId)) null else SupplyCodes.INVALID_EVENT_ID
            is SupplyEvent.Notice -> when {
                !DAY.matches(event.day) -> SupplyCodes.INVALID_DAY
                event.quantity !in 0..MAX_QUANTITY -> SupplyCodes.INVALID_QUANTITY
                else -> null
            }
        }
    }
}

/** What is known of one item: its quantity (null = never counted), the user's threshold and the days warned. */
data class SupplyStock(val item: SupplyItem, val quantity: Int?, val threshold: Int?, val noticeDays: Set<String>,
                       val uses: Set<String>) {
    /** Fewer than the threshold remain (Legacy compares with a strict `<`). Unknown quantity or no threshold: false. */
    val low: Boolean get() = quantity != null && threshold != null && quantity < threshold
}

/** The counts of needles and sensors and, apart, what expires ([expiry], ADR 0118). */
data class SupplyState(val events: List<SupplyEvent>, private val stocks: Map<SupplyItem, SupplyStock>,
                       val expiry: ExpiryState = ExpiryState.EMPTY) {
    fun stock(item: SupplyItem): SupplyStock = stocks.getValue(item)

    /** The low-stock notice of [item] is due on [day]: the stock is low and it was not shown that day. */
    fun noticeDue(item: SupplyItem, day: String): Boolean = stock(item).let { it.low && day !in it.noticeDays }

    companion object {
        val EMPTY: SupplyState = checkNotNull(fold(emptyList()))

        /** Folds events in append order; null when they are inconsistent, which the store reports as corrupt. */
        fun fold(events: List<SupplyEvent>, expiryEvents: List<ExpiryEvent> = emptyList()): SupplyState? {
            val expiry = ExpiryState.fold(expiryEvents) ?: return null
            val ids = HashSet<String>()
            val stocks = SupplyItem.entries.associateWith { SupplyStock(it, null, null, emptySet(), emptySet()) }
                .toMutableMap()
            for (event in events) {
                if (SupplyEvents.defect(event) != null || !ids.add(event.eventId)) return null
                val stock = stocks.getValue(event.item)
                stocks[event.item] = when (event) {
                    is SupplyEvent.Count -> stock.copy(quantity = event.quantity)
                    is SupplyEvent.Threshold -> stock.copy(threshold = event.threshold)
                    is SupplyEvent.Use -> {
                        if (event.doseEventId in stock.uses) return null
                        stock.copy(quantity = stock.quantity?.let { if (it > 0) it - 1 else it },
                            uses = stock.uses + event.doseEventId)
                    }
                    is SupplyEvent.Notice -> {
                        if (event.day in stock.noticeDays) return null
                        stock.copy(noticeDays = stock.noticeDays + event.day)
                    }
                }
            }
            if (expiryEvents.any { it.eventId in ids }) return null
            return SupplyState(events.toList(), stocks, expiry)
        }
    }
}

sealed interface SupplyRead {
    data class Available(val state: SupplyState) : SupplyRead

    /** The stock could not be read. Unknown, never empty. */
    data class Failed(val code: String) : SupplyRead
}

sealed interface SupplyAppendOutcome {
    data object Appended : SupplyAppendOutcome

    /** The same event was already stored: a retry, not a second use. */
    data object Replayed : SupplyAppendOutcome
    data class Rejected(val code: String) : SupplyAppendOutcome
}

/** Storage port: durable, atomic and idempotent on [SupplyEvent.eventId]. A dose uses an item once; a day warns once. */
interface SupplyStore {
    fun read(): SupplyRead

    /** Appends [events] and [expiry] together or none of them. */
    fun append(events: List<SupplyEvent>, expiry: List<ExpiryEvent> = emptyList()): SupplyAppendOutcome
}

fun interface SupplyClock {
    fun nowEpochMs(): Long
}

object SupplyRules {
    /** A retry carries the instant of its own attempt: the intent is everything but the instant. */
    private fun sameIntent(stored: SupplyEvent, event: SupplyEvent): Boolean = when (stored) {
        is SupplyEvent.Count -> event is SupplyEvent.Count && stored.copy(atEpochMs = event.atEpochMs) == event
        is SupplyEvent.Threshold -> event is SupplyEvent.Threshold && stored.copy(atEpochMs = event.atEpochMs) == event
        is SupplyEvent.Use -> event is SupplyEvent.Use && stored.copy(atEpochMs = event.atEpochMs) == event
        is SupplyEvent.Notice -> event is SupplyEvent.Notice && stored.copy(atEpochMs = event.atEpochMs) == event
    }

    private fun sameIntent(stored: ExpiryEvent, event: ExpiryEvent): Boolean = when (stored) {
        is ExpiryEvent.Declared -> event is ExpiryEvent.Declared && stored.copy(atEpochMs = event.atEpochMs) == event
        is ExpiryEvent.Notice -> event is ExpiryEvent.Notice && stored.copy(atEpochMs = event.atEpochMs) == event
    }

    /**
     * Checks a batch against [state]: all new and valid ([SupplyAppendOutcome.Appended]), all already stored with the
     * same intent ([SupplyAppendOutcome.Replayed]), or rejected with the first defect.
     */
    fun check(state: SupplyState, events: List<SupplyEvent>, expiry: List<ExpiryEvent> = emptyList()): SupplyAppendOutcome {
        if (events.isEmpty() && expiry.isEmpty()) return SupplyAppendOutcome.Replayed
        var replayed = 0
        var current = state
        for (event in events) {
            SupplyEvents.defect(event)?.let { return SupplyAppendOutcome.Rejected(it) }
            val stored = current.events.firstOrNull { it.eventId == event.eventId }
            if (stored != null) {
                if (!sameIntent(stored, event)) return SupplyAppendOutcome.Rejected(SupplyCodes.EVENT_ID_CONFLICT)
                replayed++
                continue
            }
            val stock = current.stock(event.item)
            if (event is SupplyEvent.Use && event.doseEventId in stock.uses) {
                return SupplyAppendOutcome.Rejected(SupplyCodes.DOSE_ALREADY_USED)
            }
            if (event is SupplyEvent.Notice && event.day in stock.noticeDays) {
                return SupplyAppendOutcome.Rejected(SupplyCodes.ALREADY_NOTIFIED)
            }
            current = SupplyState.fold(current.events + event, current.expiry.events)
                ?: return SupplyAppendOutcome.Rejected(SupplyCodes.EVENT_ID_CONFLICT)
        }
        for (event in expiry) {
            ExpiryEvents.defect(event)?.let { return SupplyAppendOutcome.Rejected(it) }
            val stored = current.expiry.events.firstOrNull { it.eventId == event.eventId }
            if (stored != null) {
                if (!sameIntent(stored, event)) return SupplyAppendOutcome.Rejected(SupplyCodes.EVENT_ID_CONFLICT)
                replayed++
                continue
            }
            if (event is ExpiryEvent.Notice && current.expiry.noticedOn(event.item, event.day)) {
                return SupplyAppendOutcome.Rejected(SupplyCodes.ALREADY_NOTIFIED)
            }
            current = SupplyState.fold(current.events, current.expiry.events + event)
                ?: return SupplyAppendOutcome.Rejected(SupplyCodes.EVENT_ID_CONFLICT)
        }
        return when (replayed) {
            0 -> SupplyAppendOutcome.Appended
            events.size + expiry.size -> SupplyAppendOutcome.Replayed
            else -> SupplyAppendOutcome.Rejected(SupplyCodes.EVENT_ID_CONFLICT)
        }
    }
}

/** What the form of Suministros states for one item: the quantity and threshold typed, null when left blank. */
data class SupplyEntry(val item: SupplyItem, val quantity: Int?, val threshold: Int?)

/** Use cases. One event id per user intent, kept across retries. */
class SupplyLog(private val store: SupplyStore, private val clock: SupplyClock, private val writer: String) {
    fun read(): SupplyRead = store.read()

    /**
     * Saves the form: a count for each item whose quantity changed and a threshold for each one whose threshold
     * changed, all together. A blank quantity of an item already counted is not a valid answer: the count stays.
     * [ids] gives one event id per event of this save.
     */
    fun save(state: SupplyState, entries: List<SupplyEntry>, ids: () -> String): SupplyAppendOutcome =
        save(state, entries, emptyMap(), ids)

    /** The same, with what was typed about the items that expire: one declaration for each one that changed. */
    fun save(state: SupplyState, entries: List<SupplyEntry>, declared: Map<ExpiryItem, ExpiryDeclaration>,
             ids: () -> String): SupplyAppendOutcome {
        val now = clock.nowEpochMs()
        val events = entries.flatMap { entry ->
            val stock = state.stock(entry.item)
            listOfNotNull(
                entry.quantity?.takeIf { it != stock.quantity }?.let { SupplyEvent.Count(ids(), now, writer, entry.item, it) },
                if (entry.threshold != stock.threshold) SupplyEvent.Threshold(ids(), now, writer, entry.item, entry.threshold)
                else null,
            )
        }
        val expiry = declared.filter { (item, declaration) -> declaration != state.expiry.of(item) }
            .map { (item, declaration) -> ExpiryEvent.Declared(ids(), now, writer, item, declaration) }
        if (events.isEmpty() && expiry.isEmpty()) return SupplyAppendOutcome.Replayed
        return store.append(events, expiry)
    }

    /** One [item] used by the dose [doseEventId]; the event id derives from the dose, so a retry replays. */
    fun use(item: SupplyItem, doseEventId: String): SupplyAppendOutcome =
        store.append(listOf(SupplyEvent.Use(useId(item, doseEventId), clock.nowEpochMs(), writer, item, doseEventId)))

    /** Records that the low-stock notice of [item] was shown on [day] with [quantity] left. */
    fun noticed(item: SupplyItem, day: String, quantity: Int): SupplyAppendOutcome =
        store.append(listOf(SupplyEvent.Notice(noticeId(item, day), clock.nowEpochMs(), writer, item, day, quantity)))

    /** Records that the expiry notice of [item] is given on [day]; its id derives from both, so a retry replays. */
    fun expiryNoticed(item: ExpiryItem, day: String): SupplyAppendOutcome = store.append(emptyList(),
        listOf(ExpiryEvent.Notice("x-${item.key}-$day", clock.nowEpochMs(), writer, item, day)))

    companion object {
        /** Deterministic ids: a short prefix of the item and the dose id or day, inside the 64-character bound. */
        fun useId(item: SupplyItem, doseEventId: String) = "u${item.ordinal}-${doseEventId.take(60)}"
        fun noticeId(item: SupplyItem, day: String) = "n${item.ordinal}-$day"
    }
}

/** In-memory store for tests and previews. Not durable. */
class InMemorySupplyStore : SupplyStore {
    private val events = mutableListOf<SupplyEvent>()
    private val expiry = mutableListOf<ExpiryEvent>()

    override fun read(): SupplyRead =
        SupplyState.fold(events, expiry)?.let { SupplyRead.Available(it) } ?: SupplyRead.Failed(SupplyCodes.CORRUPT_ROW)

    override fun append(events: List<SupplyEvent>, expiry: List<ExpiryEvent>): SupplyAppendOutcome {
        val state = SupplyState.fold(this.events, this.expiry) ?: return SupplyAppendOutcome.Rejected(SupplyCodes.CORRUPT_ROW)
        val outcome = SupplyRules.check(state, events, expiry)
        if (outcome == SupplyAppendOutcome.Appended) {
            this.events += events
            this.expiry += expiry
        }
        return outcome
    }
}
