package org.bolusai.meals

/** Capture only. No clinical validation, numeric conversion, rounding or calculation. */
sealed interface DraftField {
    data object Missing : DraftField
    data class Entered(val text: String) : DraftField {
        init { require(text.isNotBlank()) }
    }
}

fun draftField(text: String): DraftField =
    if (text.isBlank()) DraftField.Missing else DraftField.Entered(text)

fun DraftField.editText(): String = when (this) {
    DraftField.Missing -> ""
    is DraftField.Entered -> text
}

enum class MealKind { DRAFT, DISH }
enum class NutritionBasis { UNSPECIFIED, TOTAL_GRAMS }

data class MealContent(
    val name: DraftField = DraftField.Missing,
    val carbs: DraftField = DraftField.Missing,
    val fat: DraftField = DraftField.Missing,
    val protein: DraftField = DraftField.Missing,
    val fiber: DraftField = DraftField.Missing,
    val notes: DraftField = DraftField.Missing,
    val basis: NutritionBasis = NutritionBasis.UNSPECIFIED,
    /**
     * ADR 0043: the foods of a meal that is made of them (a MyFitnessPal meal), or `null` for a meal typed as totals.
     * When present, [carbs], [fat], [protein] and [fiber] are their sum ([MealFoods.withFoods]) and are not typed.
     */
    val foods: List<MealFood>? = null,
) {
    val fields: List<DraftField> get() = listOf(name, carbs, fat, protein, fiber, notes)

    /** What the form still lacks, in form order. Notes are optional; nothing is ever filled in. */
    val missingCaptureFields: List<MealCaptureField> get() = buildList {
        listOf(MealCaptureField.NAME to name, MealCaptureField.CARBS to carbs, MealCaptureField.FAT to fat,
            MealCaptureField.PROTEIN to protein, MealCaptureField.FIBER to fiber)
            .forEach { (field, value) -> if (value == DraftField.Missing) add(field) }
        if (basis == NutritionBasis.UNSPECIFIED) add(MealCaptureField.BASIS)
    }
    val hasMissingCaptureFields: Boolean get() = missingCaptureFields.isNotEmpty()
}

/** A capture field the incomplete-state line names. [BASIS] is the declaration that the macros are total grams. */
enum class MealCaptureField { NAME, CARBS, FAT, PROTEIN, FIBER, BASIS }

/**
 * Provenance of a copied draft: the dish and the revision it was copied from, kept as a recorded fact. It is never a
 * foreign key: since ADR 0034 only the current revision of a dish is stored, so the named revision may no longer exist
 * and nothing resolves or validates it against stored revisions.
 */
data class DishReference(val id: String, val revision: Long) {
    init { require(id.isNotBlank() && revision > 0) }
}

/**
 * Revision zero is an unsaved form. Persisted revisions start at one and are never reused: the next one is always the
 * latest plus one (ADR 0034). Since ADR 0034 only the current revision of each meal is stored (plus the one pinned for
 * Bolo, while it stays pinned) and no revision number is shown. [restoredFrom] is a legacy fact only: revisions saved
 * from a restoration (ADR 0011, withdrawn by ADR 0034) keep the number they were restored from; it names a revision that
 * may no longer exist and no new save carries it.
 */
data class MealRecord(
    val id: String,
    val revision: Long,
    val kind: MealKind,
    val content: MealContent,
    val copiedFrom: DishReference? = null,
    val restoredFrom: Long? = null,
    val schemaVersion: Int = 1,
) {
    init {
        require(id.isNotBlank() && revision >= 0 && schemaVersion == 1)
        require(kind != MealKind.DISH || copiedFrom == null)
        require(restoredFrom == null || restoredFrom in 1 until revision)
    }
    /** Persisted-revision invariant: the source predates the revision this one replaced. */
    val hasValidSavedProvenance: Boolean get() = restoredFrom == null || restoredFrom < revision - 1
    val clinicalBlockCode: String get() = "meal.draft.not_clinically_validated"
    val allowsCalculation: Boolean get() = false
    val allowsTreatment: Boolean get() = false
}

enum class MealFailure(val code: String) {
    READ_FAILED("meal.storage.read_failed"), SAVE_FAILED("meal.storage.save_failed"),
    CONFLICT("meal.storage.revision_conflict"), INVALID_RECORD("meal.storage.invalid_record"),
    UNSUPPORTED_SCHEMA("meal.storage.unsupported_schema"), CORRUPT_STORAGE("meal.storage.corrupt"),
}

sealed interface MealRead {
    data class Loaded(val records: List<MealRecord>) : MealRead
    data class Failed(val reason: MealFailure) : MealRead
}

sealed interface MealSave {
    data class Saved(val record: MealRecord) : MealSave
    data class Failed(val reason: MealFailure) : MealSave
}

interface MealRepository {
    fun read(kind: MealKind): MealRead
    /**
     * Compare revision, append atomically and keep only the current revision (ADR 0034), return only after commit;
     * identical retries are idempotent.
     */
    fun save(editor: MealRecord): MealSave
}

fun interface MealIds { fun next(): String }

class MealDrafts(private val repository: MealRepository, private val ids: MealIds) {
    fun new(kind: MealKind): MealRecord = MealRecord(ids.next(), 0, kind, MealContent())
    fun read(kind: MealKind): MealRead = repository.read(kind)
    fun save(editor: MealRecord): MealSave = repository.save(editor)
    fun copyDish(dish: MealRecord): MealRecord {
        require(dish.kind == MealKind.DISH && dish.revision > 0)
        return MealRecord(ids.next(), 0, MealKind.DRAFT, dish.content,
            DishReference(dish.id, dish.revision))
    }

    /**
     * Applies a form change. Returning to the content the form was opened with yields exactly that record again, so an
     * untouched form is never dirty; any other content is a new unsaved state without legacy restoration provenance.
     */
    fun change(editor: MealRecord, content: MealContent, opened: MealRecord?): MealRecord =
        if (opened != null && opened.id == editor.id && content == opened.content) opened
        else editor.copy(content = content, restoredFrom = null)
}
