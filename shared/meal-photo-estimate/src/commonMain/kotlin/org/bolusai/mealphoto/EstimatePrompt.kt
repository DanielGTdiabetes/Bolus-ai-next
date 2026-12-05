package org.bolusai.mealphoto

/**
 * The one prompt and response schema every adapter sends (ADR 0062). It lives here, not in the adapters, so Claude,
 * ChatGPT and a local model receive exactly the same instructions and are held to exactly the same contract.
 *
 * Sources (bolus_ai at e48c4ab896751091f323379b17c6211aff793487, see docs/LEGACY_SOURCE_MAP.md):
 * - `backend/app/services/vision.py::PROMPT_SYSTEM`, block «FIDUCIAL MARKER INSTRUCTION» (lines 27-33): the insulin
 *   pen as scale reference, its description and its length of 16.5 cm. The length is Legacy's literal, kept as
 *   observed; Next adds no other dimension.
 * - `backend/app/services/vision.py::_build_user_prompt` (lines 257-262): the user text, without the request of a
 *   carbohydrate interval per food, which has no field in a Next draft.
 * - `PROMPT_SYSTEM` lines 24 and 53: hidden fats and «Be conservative».
 *
 * Left out on purpose, and recorded in the ADR: the Warsaw method paragraph, `fat_score`, `slow_absorption_score`,
 * `needs_user_input`, the carbohydrate density of Christmas sweets (a nutritional value Next does not invent or
 * carry over without approval) and the free `assumptions`. Next asks for names and quantities in Spanish and for
 * `null` instead of an invented zero; both are its own contract, not Legacy's.
 *
 * A change of any text or of the schema is a new [VERSION], never a silent change: the version is part of the
 * provenance of every draft.
 *
 * v2 (ADR 0075): a weight given by the scale goes with the request, in the words of
 * `vision.py::_build_user_prompt` (lines 269-285) for `plate_weight_grams` without `existing_items`, and "scale" as a
 * reference also means that weight.
 */
object EstimatePrompt {
    const val VERSION = "meal-photo-prompt-v2"

    /** The literal of Legacy's fiducial marker block, kept together so a test can hold it. */
    const val PEN_REFERENCE =
        "If you detect a red insulin pen (NovoPen Echo Plus style, cylindrical, dark red metallic) in the image, " +
            "use it as a fiducial marker for scale.\n" +
            "- The pen measures exactly 16.5 cm (165 mm) in length.\n" +
            "- Only use it when the complete pen is visible and approximately on the same plane as the food.\n" +
            "- Perspective can distort scale: report low reference confidence instead of pretending precision.\n" +
            "- A kitchen scale is optional. Never assume a weight when none was supplied.\n" +
            "- A known plate or the pen can help, but never turn a single image into false certainty."

    val SYSTEM: String = listOf(
        "You estimate the foods on a plate from one photo. A person with type 1 diabetes reviews and corrects every " +
            "value before using it, so say only what the photo supports.",
        "For every food you can see give its name and the quantity you see, both written in Spanish, and its grams " +
            "of carbohydrate (carbs_g) in the portion shown.",
        "Give fiber_g, fat_g and protein_g when you can estimate them. When you cannot, write null. Never write 0 " +
            "for a value you do not know.",
        "Do not ignore hidden fats (oils, sauces, cheese).",
        "Size reference:\n$PEN_REFERENCE",
        "In \"reference\" say what you used to judge sizes: \"insulin_pen\", \"plate\", \"scale\" (a weight shown " +
            "in the photo or given in the request) or \"none\"; how confident you are of it; and whether the whole pen is visible " +
            "(null when there is no pen).",
        "Be conservative. Answer only with the JSON object of the schema, with no text before or after it.",
    ).joinToString("\n\n")

    const val USER: String =
        "Estimate this meal. First look for an explicit weight, a fully visible 16.5 cm red insulin pen, or a " +
            "clearly known plate. If none is reliable, use visual estimation and lower confidence. The user may not " +
            "have a scale, so weight is never required."

    /** Legacy's sentences for a weighed portion; `%d` is the weight in whole grams, twice. */
    private const val WEIGHED: String =
        " I am adding a SPECIFIC ingredient or items to a plate. The NET weight of the NEW item(s) I am adding is " +
            "exactly %d grams.  Ignore other items on the plate that might be visible in the background. Focus on " +
            "identifying the food item(s) corresponding to this %dg portion. If there are multiple distinct items " +
            "(e.g. mixed tapas, sushi, fruit chunks, or different pastries/cocas), list them separately and " +
            "distribute the total weight proportionally among them based on their visual size."

    /** The user text of a request: [USER], and the weight of the food when a scale gave one. */
    fun user(weightGrams: Int?): String =
        if (weightGrams == null) USER else USER + WEIGHED.replace("%d", weightGrams.toString())

    /** Field names of the contract, shared by the schema and the response reader. */
    internal object Field {
        const val FOODS = "foods"
        const val NAME = "name"
        const val QUANTITY = "quantity"
        const val CARBS = "carbs_g"
        const val FIBER = "fiber_g"
        const val FAT = "fat_g"
        const val PROTEIN = "protein_g"
        const val REFERENCE = "reference"
        const val TYPE = "type"
        const val CONFIDENCE = "confidence"
        const val PEN_FULLY_VISIBLE = "pen_fully_visible"
    }

    private fun type(name: String) = jsonObject("type" to jsonString(name))
    private fun nullable(schema: JsonValue) = jsonObject("anyOf" to jsonArray(schema, type("null")))
    private fun strictObject(vararg properties: Pair<String, JsonValue>) = jsonObject(
        "type" to jsonString("object"),
        "properties" to jsonObject(*properties),
        "required" to jsonStrings(*properties.map { it.first }.toTypedArray()),
        "additionalProperties" to JsonBoolean(false),
    )

    /**
     * JSON Schema of the answer, in the subset both providers accept for structured output: every object closed
     * with `additionalProperties: false`, every property required, an optional value written as `anyOf` with null,
     * and no numeric bounds (neither provider enforces them; [EstimateResponse] checks them).
     */
    val SCHEMA: JsonObject = strictObject(
        Field.FOODS to jsonObject(
            "type" to jsonString("array"),
            "items" to strictObject(
                Field.NAME to type("string"),
                Field.QUANTITY to type("string"),
                Field.CARBS to type("number"),
                Field.FIBER to nullable(type("number")),
                Field.FAT to nullable(type("number")),
                Field.PROTEIN to nullable(type("number")),
            ),
        ),
        Field.REFERENCE to strictObject(
            Field.TYPE to jsonObject("type" to jsonString("string"),
                "enum" to jsonStrings(*ReferenceKind.entries.mapNotNull { it.code }.toTypedArray())),
            Field.CONFIDENCE to nullable(jsonObject("type" to jsonString("string"),
                "enum" to jsonStrings(*ReferenceConfidence.entries.map { it.code }.toTypedArray()))),
            Field.PEN_FULLY_VISIBLE to nullable(type("boolean")),
        ),
    )

    /** Name of the schema where a provider asks for one (OpenAI `json_schema.name`). */
    const val SCHEMA_NAME = "meal_photo_estimate"
}
