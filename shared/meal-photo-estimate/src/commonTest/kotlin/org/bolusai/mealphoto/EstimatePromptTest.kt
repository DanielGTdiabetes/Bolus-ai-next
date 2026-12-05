package org.bolusai.mealphoto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The common prompt keeps Legacy's insulin pen as size reference (owner, 2026-12-05) and the schema stays within the
 * subset both providers accept.
 */
class EstimatePromptTest {
    @Test fun thePenInstructionIsLegacysLiteralAndIsInThePromptEveryAdapterSends() {
        // bolus_ai e48c4ab8, backend/app/services/vision.py, PROMPT_SYSTEM lines 28-33.
        listOf(
            "RED INSULIN PEN".lowercase(), "NovoPen Echo Plus style, cylindrical, dark red metallic",
            "fiducial marker for scale", "The pen measures exactly 16.5 cm (165 mm) in length.",
            "Only use it when the complete pen is visible and approximately on the same plane as the food.",
            "report low reference confidence instead of pretending precision",
            "Never assume a weight when none was supplied.",
            "never turn a single image into false certainty",
        ).forEach { assertTrue(EstimatePrompt.SYSTEM.lowercase().contains(it.lowercase()), it) }
        // _build_user_prompt, line 259.
        assertTrue(EstimatePrompt.USER.contains("a fully visible 16.5 cm red insulin pen"))
        assertTrue(EstimatePrompt.SYSTEM.contains("\"insulin_pen\""))
    }

    @Test fun noOtherDimensionOrNutritionalValueIsAddedToThePrompt() {
        val numbers = Regex("[0-9]+(?:[.,][0-9]+)?").findAll(EstimatePrompt.SYSTEM + EstimatePrompt.USER).map { it.value }.toSet()
        // «type 1 diabetes», «never write 0» and the pen's length: no other number.
        assertEquals(setOf("1", "0", "16.5", "165"), numbers)
        listOf("Warsaw", "Turrón", "g carbs/100g", "fat_score").forEach { assertFalse(EstimatePrompt.SYSTEM.contains(it), it) }
    }

    @Test fun theSchemaRequiresEveryFieldClosesEveryObjectAndHasNoNumericBounds() {
        fun walk(value: JsonValue, visit: (JsonObject) -> Unit) {
            when (value) {
                is JsonObject -> { visit(value); value.members.values.forEach { walk(it, visit) } }
                is JsonArray -> value.items.forEach { walk(it, visit) }
                else -> Unit
            }
        }
        var objects = 0
        walk(EstimatePrompt.SCHEMA) { node ->
            if (node["type"] == JsonString("object")) {
                objects++
                assertEquals(JsonBoolean(false), node["additionalProperties"])
                val properties = (node["properties"] as JsonObject).members.keys
                assertEquals(properties, (node["required"] as JsonArray).items.map { (it as JsonString).value }.toSet())
            }
            listOf("minimum", "maximum", "minLength", "maxLength", "minItems", "maxItems", "pattern")
                .forEach { assertFalse(it in node.members, it) }
        }
        assertEquals(3, objects)
        val reference = ((EstimatePrompt.SCHEMA["properties"] as JsonObject)["reference"] as JsonObject)["properties"] as JsonObject
        assertEquals(jsonStrings("insulin_pen", "plate", "scale", "none"), (reference["type"] as JsonObject)["enum"])
    }

    @Test fun theSchemaReadsBackTheAnswersItDescribes() {
        val provenance = EstimateProvenance(EstimateProvider.OPENAI, "m", null, EstimatePrompt.VERSION)
        EstimateResponse.read(Fixtures.PEN_ANSWER, provenance).accepted()
        EstimateResponse.read(Fixtures.NO_REFERENCE_ANSWER, provenance).accepted()
    }

    @Test fun theJsonCodecIsStrict() {
        assertEquals(Fixtures.PEN_ANSWER.let(Json::parse), Json.parse(Json.write(Json.parse(Fixtures.PEN_ANSWER))))
        assertEquals(JsonString("a\"b\\c\nd\u0001é"), Json.parse(Json.write(JsonString("a\"b\\c\nd\u0001é"))))
        assertEquals(JsonString("é/"), Json.parse("\"\\u00e9\\/\""))
        listOf("", "{", "{\"a\":1,}", "[1,]", "{\"a\":1,\"a\":2}", "// x\n{}", "{} {}", "01", "1.", "-", "'a'",
            "\"a\nb\"", "\"\\x\"", "tru", "nul", "{\"a\" 1}", "[1 2]")
            .forEach { assertFailsWith<JsonSyntaxException>(it) { Json.parse(it) } }
        assertEquals(JsonNumber("-1.5e+3"), Json.parse(" -1.5e+3 "))
        val deep = "[".repeat(40) + "]".repeat(40)
        assertFailsWith<JsonSyntaxException> { Json.parse(deep) }
    }
}
