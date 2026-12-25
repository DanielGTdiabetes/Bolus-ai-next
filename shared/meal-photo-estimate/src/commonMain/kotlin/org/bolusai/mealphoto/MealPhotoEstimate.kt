package org.bolusai.mealphoto

/**
 * Estimate of a meal from a photo of the plate (ADR 0062, LF-013).
 *
 * The estimate is never authoritative: it proposes foods for a meal draft that the user reviews and corrects, and
 * nothing here calculates or proposes a dose. A value the model does not give stays [Grams.Unknown], never `0`
 * (AGENTS.md section 3), and a response that does not meet the contract is rejected whole with a stable code.
 */
enum class EstimateProvider(val code: String) {
    /** Claude, Messages API. Default choice of the owner on 2026-12-05. */
    ANTHROPIC("anthropic"),
    /** ChatGPT models, Chat Completions API. */
    OPENAI("openai"),
    /** Any server that speaks the Chat Completions protocol at an address the user declares in the local network. */
    OPENAI_COMPATIBLE("openai_compatible");

    companion object {
        fun parse(code: String?): EstimateProvider? = entries.find { it.code == code }
    }
}

/** Image formats every adapter sends. The phone always prepares a JPEG; the others are for completeness of the port. */
enum class ImageMediaType(val mime: String) { JPEG("image/jpeg"), PNG("image/png"), WEBP("image/webp") }

/**
 * The photo to send. It lives in memory only for the time of one request. [weightGrams] is the weight of the food in
 * the photo when a scale has just given it (ADR 0075); null when there is none, which is never taken as zero.
 * [note] is what the person wrote about the meal (ADR 0094), already trimmed; null when they wrote nothing.
 */
class PlatePhoto(
    val bytes: ByteArray,
    val mediaType: ImageMediaType,
    val weightGrams: Int? = null,
    val note: String? = null,
    /** ADR 0121: the names of the foods already on the plate in progress, as [onPlate] leaves them; empty without one. */
    val alreadyOnPlate: List<String> = emptyList(),
) {
    init {
        require(weightGrams == null || weightGrams > 0) { "photo.weight.invalid" }
        require(note == null || (note.isNotBlank() && note == note.trim() && note.length <= MAX_NOTE_CHARS)) { "photo.note.invalid" }
    }

    fun weighing(grams: Int?): PlatePhoto = PlatePhoto(bytes, mediaType, grams, note, alreadyOnPlate)

    /** The same photo with the person's note: blank is no note; a note longer than [MAX_NOTE_CHARS] is refused. */
    fun noting(text: String?): PlatePhoto = PlatePhoto(bytes, mediaType, weightGrams, normalizeNote(text), alreadyOnPlate)

    /**
     * The same photo sent with [names] already on the plate, so they are not estimated again. A name is text of other
     * sources: it goes on one line, without tags, bounded and once.
     */
    fun onPlate(names: List<String>): PlatePhoto = PlatePhoto(bytes, mediaType, weightGrams, note, names
        .map { name -> name.map { if (it.isISOControl() || it in "<>") ' ' else it }.joinToString("").trim().take(MAX_NAME_CHARS).trim() }
        .filter { it.isNotEmpty() }.distinct())

    // The note is the person's own text: it stays out of logs like the photo.
    override fun toString(): String = "PlatePhoto(${bytes.size} bytes, ${mediaType.mime})"

    companion object {
        /** Longest note sent with a photo. Technical (the size of a request), not clinical. */
        const val MAX_NOTE_CHARS = 500

        /** Longest name of a food already on the plate. Technical as well. */
        const val MAX_NAME_CHARS = 80

        /** The note as it is sent: trimmed, and null when nothing is left. */
        fun normalizeNote(text: String?): String? = text?.trim()?.takeIf { it.isNotEmpty() }
    }
}

/**
 * bolus_ai (`vision.py::estimate_meal_from_image`, lines 146-147 at the audited SHA): an estimate made with a weight
 * given in the request has the scale as its size reference, with high confidence, whatever the model answered.
 */
internal fun EstimateResult.weighed(photo: PlatePhoto): EstimateResult =
    if (this is EstimateResult.Accepted && photo.weightGrams != null) {
        EstimateResult.Accepted(estimate.copy(reference = SizeReference(ReferenceKind.SCALE, ReferenceConfidence.HIGH,
            estimate.reference.penFullyVisible)))
    } else this

/**
 * An API key, as the user typed it in the settings form. [toString] never shows it, so a key cannot reach a log, a
 * message or a test report by accident.
 */
class ApiKey(val value: String) {
    init { require(value.isNotBlank()) { "photo.key.blank" } }

    /** The last four characters, the most the settings form shows of a saved key. */
    val lastFour: String get() = value.takeLast(4)

    override fun toString(): String = "ApiKey(redacted)"
    override fun equals(other: Any?): Boolean = other is ApiKey && other.value == value
    override fun hashCode(): Int = value.hashCode()
}

/** An amount of grams: an exact canonical decimal (as the meal drafts store it) or unknown. */
sealed interface Grams {
    /** [text] is a canonical non-negative decimal: no sign, at most three fraction digits, no trailing zeros. */
    data class Known(val text: String) : Grams

    data object Unknown : Grams
}

/** One food the model saw. [quantity] is free text that is shown and never interpreted (as in the meal form). */
data class EstimatedFood(
    val name: String,
    val quantity: String,
    val carbs: Grams.Known,
    val fiber: Grams,
    val fat: Grams,
    val protein: Grams,
)

/**
 * What the model says it used to judge sizes. Legacy (`app/models/vision.py`, `VisionEstimateResponse.reference_type`)
 * offers the same four values; [UNKNOWN] is Next's own: the response did not say.
 */
enum class ReferenceKind(val code: String?) {
    INSULIN_PEN("insulin_pen"), PLATE("plate"), SCALE("scale"), NONE("none"), UNKNOWN(null);

    companion object {
        fun parse(code: String): ReferenceKind? = entries.find { it.code != null && it.code == code }
    }
}

enum class ReferenceConfidence(val code: String) {
    LOW("low"), MEDIUM("medium"), HIGH("high");

    companion object {
        fun parse(code: String): ReferenceConfidence? = entries.find { it.code == code }
    }
}

/**
 * The size reference of the estimate. [confidence] and [penFullyVisible] are `null` when the model does not give them.
 */
data class SizeReference(
    val kind: ReferenceKind,
    val confidence: ReferenceConfidence?,
    val penFullyVisible: Boolean?,
) {
    companion object {
        val Unknown = SizeReference(ReferenceKind.UNKNOWN, null, null)
    }
}

/** Who estimated: provider, the model the user asked for, the model the provider says answered, and the prompt. */
data class EstimateProvenance(
    val provider: EstimateProvider,
    val requestedModel: String,
    val answeringModel: String?,
    val promptVersion: String,
) {
    /** The model to name on screen and in the draft. */
    val model: String get() = answeringModel ?: requestedModel
}

data class MealPhotoEstimate(
    val foods: List<EstimatedFood>,
    val reference: SizeReference,
    val provenance: EstimateProvenance,
) {
    init { require(foods.isNotEmpty()) { "photo.response.empty" } }

    /** Never usable for treatment: it only fills a draft the user reviews (ADR 0062). */
    val usableForTreatment: Boolean get() = false
}

/**
 * Why there is no estimate. Stable codes; none carries the key, the photo or the provider's own message (which can
 * repeat part of the key).
 */
enum class EstimateFailure(val code: String) {
    // Configuration: nothing was sent.
    NO_PROVIDER("photo.config.no_provider"),
    NO_KEY("photo.config.no_key"),
    NO_MODEL("photo.config.no_model"),
    NO_BASE_URL("photo.config.no_base_url"),
    BASE_URL_INVALID("photo.config.base_url_invalid"),
    ADDRESS_NOT_LOCAL("photo.config.address_not_local"),
    SETTINGS_UNREADABLE("photo.config.settings_unreadable"),

    // The photo: nothing was sent.
    PHOTO_EMPTY("photo.image.empty"),
    PHOTO_TOO_LARGE("photo.image.too_large"),
    PHOTO_UNREADABLE("photo.image.unreadable"),

    // The exchange with the provider.
    UNREACHABLE("photo.provider.unreachable"),
    TIMEOUT("photo.provider.timeout"),
    AUTHENTICATION("photo.provider.authentication"),
    FORBIDDEN("photo.provider.forbidden"),
    QUOTA("photo.provider.quota"),
    RATE_LIMITED("photo.provider.rate_limited"),
    OVERLOADED("photo.provider.overloaded"),
    SERVER_ERROR("photo.provider.server_error"),
    MODEL_NOT_FOUND("photo.provider.model_not_found"),
    REQUEST_REJECTED("photo.provider.request_rejected"),
    REQUEST_TOO_LARGE("photo.provider.request_too_large"),
    UNEXPECTED_STATUS("photo.provider.unexpected_status"),
    REFUSED("photo.provider.refused"),
    TRUNCATED("photo.provider.truncated"),

    // The answer.
    MALFORMED_ENVELOPE("photo.response.malformed_envelope"),
    NOT_JSON("photo.response.not_json"),
    SCHEMA("photo.response.schema"),
    EMPTY("photo.response.empty"),
    INCOHERENT("photo.response.incoherent"),
}

/**
 * [httpStatus] is the provider's status when there was one. [detail] is a short stable code of what exactly failed
 * (for example the field of the schema); never text from the provider.
 */
data class EstimateRejection(val failure: EstimateFailure, val httpStatus: Int? = null, val detail: String? = null)

sealed interface EstimateResult {
    data class Accepted(val estimate: MealPhotoEstimate) : EstimateResult
    data class Rejected(val rejection: EstimateRejection) : EstimateResult
}

/** The common port (ADR 0062): one photo in, an estimate or a rejection out. Adapters never throw for a failure. */
fun interface MealPhotoEstimator {
    fun estimate(photo: PlatePhoto): EstimateResult
}
