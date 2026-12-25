package org.bolusai.plate

import org.bolusai.meals.DraftField
import org.bolusai.meals.MealFood
import org.bolusai.meals.MealFoods

/** Where a food of the plate comes from (ADR 0121). [code] is what the store keeps. */
enum class PlateOrigin(val code: String) {
    PHOTO("photo"), BARCODE("barcode"), CATALOG("catalog"), HAND("hand");

    companion object { fun of(code: String): PlateOrigin? = entries.firstOrNull { it.code == code } }
}

/** How much of a food there is: a canonical positive decimal, in grams or, for a drink, in millilitres. */
data class PlateAmount(val text: String, val unit: String = GRAMS) {
    init { require(PlateMath.positive(text) && (unit == GRAMS || unit == MILLILITRES)) { "plate.amount.invalid" } }

    companion object {
        const val GRAMS = "g"
        const val MILLILITRES = "ml"
    }
}

/**
 * One food of the plate: only what was added then, never what was already on it. [food] holds its nutrients for
 * [amount]; one that is not known stays [DraftField.Missing]. [per100] is what the label says per 100, when the food
 * came with it. [label] names the source in the meal made from the plate («Foto · Anthropic»), and [detail] is its
 * provenance in one line.
 */
data class PlateEntry(
    val id: String,
    val atEpochMs: Long,
    val origin: PlateOrigin,
    val food: MealFood,
    val amount: PlateAmount? = null,
    val per100: MealFood? = null,
    val label: String? = null,
    val detail: String? = null,
) {
    init { require(id.isNotBlank()) { "plate.entry.id_blank" } }
    val name: String get() = (food.name as DraftField.Entered).text
}

/** What happened to the plate, in order. Nothing is ever rewritten: the plate is what these say. */
sealed interface PlateEvent {
    val atEpochMs: Long

    data class Added(val entry: PlateEntry) : PlateEvent { override val atEpochMs get() = entry.atEpochMs }

    /** The person corrected how much of a food there is; [food] is the whole food for the new [amount]. */
    data class Corrected(override val atEpochMs: Long, val entryId: String, val food: MealFood, val amount: PlateAmount) : PlateEvent

    data class Removed(override val atEpochMs: Long, val entryId: String) : PlateEvent

    data class Emptied(override val atEpochMs: Long, val plateId: String) : PlateEvent

    /** The plate, as it was then, was saved as the meal draft [PlateRules.draftId] at [draftRevision]. */
    data class Used(override val atEpochMs: Long, val plateId: String, val draftRevision: Long) : PlateEvent

    /**
     * The dose [doseEventId] for [entryIds] is about to be noted. It closes them only if the dose ledger has that dose,
     * so a dose that was not stored closes nothing and one that was can never leave its food open.
     */
    data class Dosing(override val atEpochMs: Long, val plateId: String, val doseEventId: String, val entryIds: List<String>) : PlateEvent
}

/** The plate in progress. [id] is the identity of its first food; [usedRevision] is the last draft made from it. */
data class OpenPlate(
    val id: String,
    val entries: List<PlateEntry>,
    val usedRevision: Long? = null,
    /** The draft made from the plate still says what the plate says. */
    val draftCurrent: Boolean = false,
    /** The foods the last draft made from the plate holds; one added since is not among them. */
    val usedEntryIds: List<String> = emptyList(),
    /** Every food as it was added, so a corrected amount is always worked out from the first one. */
    val added: Map<String, PlateEntry> = entries.associateBy { it.id },
) {
    val startedAtEpochMs: Long get() = entries.first().atEpochMs
    val entryIds: List<String> get() = entries.map { it.id }
}

/**
 * [closed] maps every plate with its dose noted to when it was noted. [unverified] says that the dose ledger could not
 * be read, so foods whose dose may be noted are left out of [open] instead of being offered again.
 */
data class PlateState(val open: OpenPlate?, val closed: Map<String, Long> = emptyMap(), val unverified: Boolean = false)

sealed interface PlateRead {
    data class Available(val events: List<PlateEvent>) : PlateRead
    data class Failed(val code: String) : PlateRead
}

sealed interface PlateAppend {
    data object Appended : PlateAppend
    data class Rejected(val code: String) : PlateAppend
}

/** The local, append-only store of the plate. All the events of one [append] are stored, or none. */
interface PlateStore {
    fun read(): PlateRead
    fun append(events: List<PlateEvent>): PlateAppend
}

object PlateCodes {
    const val STATUS = "local_note_not_treatment_authority"
    const val READ_FAILED = "plate.storage.read_failed"
    const val WRITE_FAILED = "plate.storage.write_failed"
    const val UNSUPPORTED_SCHEMA = "plate.storage.unsupported_schema"
    const val CORRUPT_ROW = "plate.storage.corrupt_row"
    const val ALREADY_ADDED = "plate.entry.already_added"
    const val ENTRY_UNKNOWN = "plate.entry.unknown"
}

object PlateRules {
    const val DRAFT_PREFIX = "plate:"
    fun draftId(plateId: String): String = DRAFT_PREFIX + plateId
    fun plateOf(draftId: String?): String? = draftId?.takeIf { it.startsWith(DRAFT_PREFIX) }?.removePrefix(DRAFT_PREFIX)

    /** Why [added] cannot follow [stored], or null. A food is added once: a second touch of the same answer is not two. */
    fun defect(stored: List<PlateEvent>, added: List<PlateEvent> = emptyList()): String? {
        val known = HashSet<String>()
        val doses = HashSet<String>()
        (stored + added).forEach { event ->
            when (event) {
                is PlateEvent.Added -> if (!known.add(event.entry.id)) return PlateCodes.ALREADY_ADDED
                is PlateEvent.Corrected -> if (event.entryId !in known) return PlateCodes.ENTRY_UNKNOWN
                is PlateEvent.Removed -> if (event.entryId !in known) return PlateCodes.ENTRY_UNKNOWN
                is PlateEvent.Dosing ->
                    if (!doses.add(event.doseEventId) || !known.containsAll(event.entryIds)) return PlateCodes.ENTRY_UNKNOWN
                is PlateEvent.Emptied, is PlateEvent.Used -> Unit
            }
        }
        return null
    }

    /**
     * The plate that [events] leave. [notedDoses] are the ids of every dose ever noted, voided and corrected ones
     * included: food with its dose noted never comes back to the plate. Null is a ledger that could not be read.
     */
    fun state(events: List<PlateEvent>, notedDoses: Set<String>?): PlateState {
        val open = LinkedHashMap<String, PlateEntry>()
        val closed = LinkedHashMap<String, Long>()
        var plateId: String? = null
        var usedRevision: Long? = null
        var current = false
        var usedIds = emptyList<String>()
        val added = HashMap<String, PlateEntry>()
        var unverified = false
        fun left() {
            // Food added after the calculation of a dose is a plate of its own, with its own draft.
            plateId = open.keys.firstOrNull()
            usedRevision = null
            current = false
            usedIds = emptyList()
        }
        events.forEach { event ->
            when (event) {
                is PlateEvent.Added -> {
                    if (open.isEmpty()) { left(); plateId = event.entry.id }
                    added[event.entry.id] = event.entry
                    open[event.entry.id] = event.entry
                    current = false
                }
                is PlateEvent.Corrected -> open[event.entryId]?.let {
                    open[event.entryId] = it.copy(food = event.food, amount = event.amount)
                    current = false
                }
                is PlateEvent.Removed -> if (open.remove(event.entryId) != null) {
                    if (open.isEmpty()) left() else current = false
                }
                is PlateEvent.Emptied -> if (event.plateId == plateId) { open.clear(); left() }
                is PlateEvent.Used -> if (event.plateId == plateId) {
                    usedRevision = event.draftRevision
                    current = true
                    usedIds = open.keys.toList()
                }
                is PlateEvent.Dosing -> if (notedDoses == null || event.doseEventId in notedDoses) {
                    if (notedDoses == null) unverified = true
                    if (event.entryIds.count { open.remove(it) != null } > 0) left()
                    closed[event.plateId] = event.atEpochMs
                }
            }
        }
        return PlateState(plateId?.takeIf { open.isNotEmpty() }?.let {
            OpenPlate(it, open.values.toList(), usedRevision, current, usedIds.filter(open::containsKey), added.filterKeys(open::containsKey))
        },
            closed, unverified)
    }
}

/**
 * The total of one nutrient. [total] is null when a food lacks it, never a partial sum; then [missingIn] names those
 * foods and [atLeast] is the sum of the others, null when none has it.
 */
data class NutrientTotal(val total: String?, val atLeast: String?, val missingIn: List<String>)

data class PlateTotals(val carbs: NutrientTotal, val fiber: NutrientTotal, val fat: NutrientTotal, val protein: NutrientTotal) {
    companion object {
        fun of(entries: List<PlateEntry>): PlateTotals {
            fun sum(pick: (MealFood) -> DraftField): NutrientTotal {
                val known = entries.filter { pick(it.food) != DraftField.Missing }
                val missing = entries.filter { pick(it.food) == DraftField.Missing }.map { it.name }.distinct()
                return NutrientTotal((MealFoods.total(entries.map { pick(it.food) }) as? DraftField.Entered)?.text,
                    (MealFoods.total(known.map { pick(it.food) }) as? DraftField.Entered)?.text, missing)
            }
            return PlateTotals(sum { it.carbs }, sum { it.fiber }, sum { it.fat }, sum { it.protein })
        }
    }
}

/** Exact decimal arithmetic of the plate: portions are rounded to a tenth of a gram, halves up, as the food catalog. */
object PlateMath {
    private val CANONICAL = Regex("^(0|[1-9][0-9]{0,5})(\\.[0-9]{0,2}[1-9])?$")

    fun positive(text: String): Boolean = CANONICAL.matches(text) && text != "0"

    private fun thousandths(text: String): Long =
        text.substringBefore('.').toLong() * 1000 + text.substringAfter('.', "").padEnd(3, '0').toLong()

    private fun tenths(value: Long): DraftField.Entered =
        DraftField.Entered(if (value % 10 == 0L) "${value / 10}" else "${value / 10}.${value % 10}")

    /** [value] × [amount] ÷ [base]. An unknown value, or one that is not a canonical decimal, stays unknown. */
    fun scale(value: DraftField, amount: String, base: String): DraftField {
        val text = (value as? DraftField.Entered)?.text ?: return DraftField.Missing
        if (!CANONICAL.matches(text) || !positive(amount) || !positive(base)) return DraftField.Missing
        val divisor = thousandths(base) * 100
        return tenths((thousandths(text) * thousandths(amount) + divisor / 2) / divisor)
    }

    /** [food], whose nutrients are those of [base], for [amount]; the quantity shown is the new amount. */
    fun portion(food: MealFood, base: String, amount: PlateAmount): MealFood = food.copy(
        quantity = DraftField.Entered("${amount.text} ${amount.unit}"),
        carbs = scale(food.carbs, amount.text, base),
        fat = scale(food.fat, amount.text, base),
        protein = scale(food.protein, amount.text, base),
        fiber = scale(food.fiber, amount.text, base),
    )
}
