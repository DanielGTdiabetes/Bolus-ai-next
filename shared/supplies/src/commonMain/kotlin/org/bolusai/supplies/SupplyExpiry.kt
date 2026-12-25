package org.bolusai.supplies

/**
 * Until when the insulin in use and the stored rescue supplies last (ADR 0118): two rapid cartridges open at once, one
 * basal pen, the glucagon and the ketone strips. The person types every date and duration; nothing is supposed, and
 * what was never typed is unknown. It is inventory: no dose, no advice, and no calculation reads it.
 *
 * Days are local calendar days (`YYYY-MM-DD`), never instants, so a change of time zone or of summer time moves no
 * date. «Today» is always handed in by the caller.
 */
enum class ExpiryKind {
    /** In use since a day, for a number of days: the last one is counted from the opening. */
    OPENED,

    /** Stored, with the date printed on its package. */
    DATED,
}

/** [key] is stored: it never changes. */
enum class ExpiryItem(val key: String, val kind: ExpiryKind) {
    /** The two reusable rapid pens take turns, each with its own cartridge and the name the person gives it. */
    RAPID_PEN_1("supplies_rapid_pen_1", ExpiryKind.OPENED),
    RAPID_PEN_2("supplies_rapid_pen_2", ExpiryKind.OPENED),
    BASAL_PEN("supplies_basal_pen", ExpiryKind.OPENED),
    GLUCAGON("supplies_glucagon", ExpiryKind.DATED),
    KETONE_STRIPS("supplies_ketone_strips", ExpiryKind.DATED),
    ;

    /** Only the rapid pens need a name, to tell one from the other. */
    val named: Boolean get() = this == RAPID_PEN_1 || this == RAPID_PEN_2

    companion object {
        fun of(key: String): ExpiryItem? = entries.firstOrNull { it.key == key }
    }
}

/**
 * How long an opened insulin lasts according to its official leaflet. The form offers them as buttons that fill the
 * field; nothing uses them by itself. Any other insulin: the person types its days.
 */
enum class InUsePeriod(val days: Int) {
    /** «below 30°C for up to 4 weeks»: https://www.medicines.org.uk/emc/product/4779/pil (read on 2026-12-25). */
    NOVORAPID_PENFILL(28),

    /**
     * «un máximo de 6 semanas por debajo de 30 °C», §6.3:
     * https://www.ema.europa.eu/es/documents/product-information/toujeo-epar-product-information_es.pdf (2026-12-25).
     */
    TOUJEO(42),
    ;

    companion object {
        /** The leaflet to offer for [item], or null when none applies. */
        fun offered(item: ExpiryItem): InUsePeriod? = when (item) {
            ExpiryItem.RAPID_PEN_1, ExpiryItem.RAPID_PEN_2 -> NOVORAPID_PENFILL
            ExpiryItem.BASAL_PEN -> TOUJEO
            ExpiryItem.GLUCAGON, ExpiryItem.KETONE_STRIPS -> null
        }
    }
}

/** Arithmetic of local calendar days as text. From 1970 to 9999: a bound of the representation. */
object SupplyDays {
    private val DAY = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$")
    private const val FIRST_YEAR = 1970

    /** The last day that can be written, 9999-12-31. */
    private const val LAST_EPOCH_DAY = 2_932_896L

    /** True when [day] is a day of the calendar: 2027-02-29 is not. */
    fun valid(day: String): Boolean {
        if (!DAY.matches(day)) return false
        val year = day.substring(0, 4).toInt()
        val month = day.substring(5, 7).toInt()
        val leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
        val length = when (month) {
            2 -> if (leap) 29 else 28
            4, 6, 9, 11 -> 30
            in 1..12 -> 31
            else -> return false
        }
        return year >= FIRST_YEAR && day.substring(8, 10).toInt() in 1..length
    }

    /** Days since 1970-01-01 (proleptic Gregorian). */
    fun toEpochDay(day: String): Long {
        require(valid(day)) { "not a day: $day" }
        val month = day.substring(5, 7).toLong()
        val y = day.substring(0, 4).toLong() - if (month <= 2) 1 else 0
        val era = y / 400
        val yoe = y - era * 400
        val doy = (153 * (if (month > 2) month - 3 else month + 9) + 2) / 5 + day.substring(8, 10).toLong() - 1
        return era * 146_097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719_468
    }

    fun fromEpochDay(epochDay: Long): String {
        require(epochDay in 0..LAST_EPOCH_DAY) { "out of range: $epochDay" }
        val z = epochDay + 719_468
        val era = z / 146_097
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val month = if (mp < 10) mp + 3 else mp - 9
        val year = yoe + era * 400 + if (month <= 2) 1 else 0
        fun pad(value: Long, size: Int) = value.toString().padStart(size, '0')
        return "${pad(year, 4)}-${pad(month, 2)}-${pad(doy - (153 * mp + 2) / 5 + 1, 2)}"
    }

    /** [day] and [days] more, or null when it cannot be written. */
    fun plus(day: String, days: Int): String? =
        (toEpochDay(day) + days).takeIf { it in 0..LAST_EPOCH_DAY }?.let(::fromEpochDay)

    /** Days from [from] to [to]; negative when [to] is earlier. */
    fun between(from: String, to: String): Long = toEpochDay(to) - toEpochDay(from)
}

/**
 * All that the person typed about one item; null is what they left blank. An [ExpiryKind.OPENED] item uses [label],
 * [openedDay] and [lastsDays]; an [ExpiryKind.DATED] one [expiresDay] and [quantity]. [noticeDays]: warn that many days
 * before too; null, only on the day itself.
 */
data class ExpiryDeclaration(
    val label: String? = null,
    val openedDay: String? = null,
    val lastsDays: Int? = null,
    val expiresDay: String? = null,
    val quantity: Int? = null,
    val noticeDays: Int? = null,
) {
    /**
     * The day it expires: the printed one, or [lastsDays] after the opening (opened on the 1st for 28 days, the 29th).
     * Null while something is missing.
     */
    val dueDay: String? get() = expiresDay ?: openedDay?.let { opened -> lastsDays?.let { SupplyDays.plus(opened, it) } }

    companion object {
        val NONE = ExpiryDeclaration()
    }
}

/** One appended fact about [item], as [SupplyEvent]: idempotent on [eventId], which no [SupplyEvent] may share. */
sealed interface ExpiryEvent {
    val eventId: String
    val atEpochMs: Long
    val writer: String
    val item: ExpiryItem

    /** What the person has typed about [item], whole: it replaces the previous declaration, which stays in the log. */
    data class Declared(override val eventId: String, override val atEpochMs: Long, override val writer: String,
                        override val item: ExpiryItem, val declaration: ExpiryDeclaration) : ExpiryEvent

    /** The notice of [item] was given on the local day [day]; one per day at most. */
    data class Notice(override val eventId: String, override val atEpochMs: Long, override val writer: String,
                      override val item: ExpiryItem, val day: String) : ExpiryEvent
}

object ExpiryEvents {
    /** Bounds of the representation, not clinical limits. */
    const val MAX_DAYS = 9_999
    const val MAX_LABEL = 24

    fun defect(event: ExpiryEvent): String? {
        SupplyEvents.identityDefect(event.eventId, event.writer)?.let { return it }
        return when (event) {
            is ExpiryEvent.Declared -> defect(event.item, event.declaration)
            is ExpiryEvent.Notice -> if (SupplyDays.valid(event.day)) null else SupplyCodes.INVALID_DAY
        }
    }

    fun defect(item: ExpiryItem, declared: ExpiryDeclaration): String? {
        val foreign = when (item.kind) {
            ExpiryKind.OPENED -> declared.expiresDay != null || declared.quantity != null || (declared.label != null && !item.named)
            ExpiryKind.DATED -> declared.label != null || declared.openedDay != null || declared.lastsDays != null
        }
        return when {
            foreign -> SupplyCodes.INVALID_DECLARATION
            declared.label != null && !labelValid(declared.label) -> SupplyCodes.INVALID_LABEL
            listOfNotNull(declared.openedDay, declared.expiresDay).any { !SupplyDays.valid(it) } -> SupplyCodes.INVALID_DAY
            declared.lastsDays != null && declared.lastsDays !in 1..MAX_DAYS -> SupplyCodes.INVALID_DURATION
            declared.noticeDays != null && declared.noticeDays !in 0..MAX_DAYS -> SupplyCodes.INVALID_NOTICE_DAYS
            declared.quantity != null && declared.quantity !in 0..SupplyEvents.MAX_QUANTITY -> SupplyCodes.INVALID_QUANTITY
            // An opening so late that its last day cannot be written.
            declared.openedDay != null && declared.lastsDays != null && declared.dueDay == null -> SupplyCodes.INVALID_DAY
            else -> null
        }
    }

    private fun labelValid(label: String) = label.isNotBlank() && label == label.trim() && label.length <= MAX_LABEL &&
        label.none { it.isISOControl() }
}

/** What is known of the items that expire. An item never declared, or cleared, is [ExpiryDeclaration.NONE]. */
data class ExpiryState(val events: List<ExpiryEvent>, private val declared: Map<ExpiryItem, ExpiryDeclaration>,
                       private val noticed: Map<ExpiryItem, Set<String>>, private val since: Map<ExpiryItem, Long>) {
    fun of(item: ExpiryItem): ExpiryDeclaration = declared[item] ?: ExpiryDeclaration.NONE

    fun noticedOn(item: ExpiryItem, day: String): Boolean = day in noticed[item].orEmpty()

    /** Whether a notice of [item] was given on [day] or later. */
    fun noticedSince(item: ExpiryItem, day: String): Boolean = noticed[item].orEmpty().any { it >= day }

    /** When the person first noted the day [item] expires now; saving its other fields again does not move it. */
    fun dueDaySince(item: ExpiryItem): Long? = since[item]

    /** Days from [today] until [item] expires: 0 on the day itself, negative after it. Null when it is not known. */
    fun daysLeft(item: ExpiryItem, today: String): Long? = of(item).dueDay?.let { SupplyDays.between(today, it) }

    companion object {
        val EMPTY = ExpiryState(emptyList(), emptyMap(), emptyMap(), emptyMap())

        /** Folds events in append order; null when they are inconsistent. */
        internal fun fold(events: List<ExpiryEvent>): ExpiryState? {
            val ids = HashSet<String>()
            val declared = HashMap<ExpiryItem, ExpiryDeclaration>()
            val noticed = HashMap<ExpiryItem, Set<String>>()
            val since = HashMap<ExpiryItem, Long>()
            for (event in events) {
                if (ExpiryEvents.defect(event) != null || !ids.add(event.eventId)) return null
                when (event) {
                    is ExpiryEvent.Declared -> {
                        val before = declared.put(event.item, event.declaration)
                        if (before == null || before.dueDay != event.declaration.dueDay) since[event.item] = event.atEpochMs
                    }
                    is ExpiryEvent.Notice -> {
                        val days = noticed[event.item].orEmpty()
                        if (event.day in days) return null
                        noticed[event.item] = days + event.day
                    }
                }
            }
            return ExpiryState(events.toList(), declared, noticed, since)
        }
    }
}

/**
 * What the notices do now: the items to warn about today and the next local day to look again, if any, once those of
 * [notifyNow] are given.
 */
data class ExpiryStep(val notifyNow: List<ExpiryItem>, val nextDay: String?)

object ExpiryRules {
    /**
     * The local hour of the notice: the hour of bolus_ai's daily supplies check (`proactive.check_supplies_status`,
     * ADR 0052). Technical, not clinical.
     */
    const val NOTICE_HOUR = 9

    /**
     * From the declared days before (none, the day itself) up to the day it expires, one notice a day at most. A day it
     * expired without a notice then or later (phone off, notifications off) gets a single late one, unless it was noted
     * when that day had already come. [hourReached]: whether [NOTICE_HOUR] has passed [today]. [dayOf]: the local day of
     * an instant.
     */
    fun step(state: ExpiryState, today: String, hourReached: Boolean, dayOf: (Long) -> String): ExpiryStep {
        val now = mutableListOf<ExpiryItem>()
        var next: Long? = null
        for (item in ExpiryItem.entries) {
            val left = state.daysLeft(item, today) ?: continue
            if (left < 0) {
                if (late(state, item, dayOf)) if (hourReached) now += item else next = 0L
                continue
            }
            val before = state.of(item).noticeDays ?: 0
            val given = state.noticedOn(item, today)
            if (left <= before && hourReached && !given) now += item
            // Days from today until this item asks for attention again.
            val wait = when {
                left > before -> left - before
                hourReached || given -> if (left >= 1) 1L else null
                else -> 0L
            } ?: continue
            next = minOf(next ?: wait, wait)
        }
        return ExpiryStep(now, next?.let { SupplyDays.fromEpochDay(SupplyDays.toEpochDay(today) + it) })
    }

    /** Whether the day [item] expired, already past, still has to be told. */
    private fun late(state: ExpiryState, item: ExpiryItem, dayOf: (Long) -> String): Boolean {
        val due = state.of(item).dueDay ?: return false
        val noted = state.dueDaySince(item) ?: return false
        return dayOf(noted) < due && !state.noticedSince(item, due)
    }

    /** Whether a notice of [item] on screen still tells the truth on [today]: it is inside its days or already past. */
    fun stands(state: ExpiryState, item: ExpiryItem, today: String): Boolean =
        state.daysLeft(item, today)?.let { it <= (state.of(item).noticeDays ?: 0) } ?: false
}
