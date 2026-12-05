package org.bolusai.mealphoto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class EstimateResponseTest {
    private val provenance = EstimateProvenance(EstimateProvider.ANTHROPIC, "m", null, EstimatePrompt.VERSION)
    private fun read(text: String) = EstimateResponse.read(text, provenance)

    @Test fun anAnswerThatDeclaresThePenKeepsItAsTheSizeReference() {
        val estimate = read(Fixtures.PEN_ANSWER).accepted()

        assertEquals(SizeReference(ReferenceKind.INSULIN_PEN, ReferenceConfidence.MEDIUM, true), estimate.reference)
        assertEquals(listOf("Arroz blanco", "Pollo a la plancha"), estimate.foods.map { it.name })
        assertEquals(Grams.Known("52.5"), estimate.foods[0].carbs)
        assertEquals(Grams.Known("5.25"), estimate.foods[0].protein)
        assertFalse(estimate.usableForTreatment)
    }

    @Test fun anAnswerWithoutReferenceSaysNone() {
        val estimate = read(Fixtures.NO_REFERENCE_ANSWER).accepted()

        assertEquals(SizeReference(ReferenceKind.NONE, null, null), estimate.reference)
    }

    @Test fun anAnswerThatDoesNotMentionTheReferenceLeavesItUnknownNotNone() {
        val estimate = read("""{"foods":[{"name":"Pan","quantity":"1 rebanada","carbs_g":15}]}""").accepted()

        assertEquals(SizeReference.Unknown, estimate.reference)
        assertEquals(ReferenceKind.UNKNOWN, estimate.reference.kind)
    }

    @Test fun nullOrAbsentNutrientsStayUnknownNeverZero() {
        val estimate = read(Fixtures.PEN_ANSWER).accepted()

        assertEquals(Grams.Unknown, estimate.foods[0].fiber)
        assertEquals(Grams.Unknown, estimate.foods[1].fat)
        assertEquals(Grams.Known("0"), estimate.foods[1].fiber, "an explicit zero from the model is kept as given")
        val absent = read("""{"foods":[{"name":"Pan","quantity":"1","carbs_g":15}],"reference":null}""")
        assertEquals(EstimateFailure.SCHEMA, absent.rejection().failure, "reference must be an object when present")
        val noFat = read("""{"foods":[{"name":"Pan","quantity":"1","carbs_g":15}]}""").accepted().foods.single()
        assertEquals(listOf(Grams.Unknown, Grams.Unknown, Grams.Unknown), listOf(noFat.fiber, noFat.fat, noFat.protein))
    }

    @Test fun textOutsideTheJsonIsRejectedNotRepaired() {
        listOf(
            "Aquí tienes la estimación: " + Fixtures.PEN_ANSWER,
            Fixtures.PEN_ANSWER + "\nEspero que sirva.",
            "```json\n" + Fixtures.PEN_ANSWER + "\n```",
            "No puedo ver bien el plato.",
        ).forEach { text -> assertEquals(EstimateFailure.NOT_JSON, read(text).rejection().failure, text) }
        assertEquals(EstimateFailure.NOT_JSON, read("   ").rejection().failure)
    }

    @Test fun aBrokenSchemaIsRejectedWithTheFieldThatBrokeIt() {
        mapOf(
            """[]""" to "root",
            """{"foods":{}}""" to "foods",
            """{"foods":[],"extra":1}""" to "root.extra",
            """{"foods":[{"name":"Pan","quantity":"1"}]}""" to "foods[0].carbs_g",
            """{"foods":[{"name":"Pan","quantity":"1","carbs_g":null}]}""" to "foods[0].carbs_g",
            """{"foods":[{"name":"Pan","quantity":"1","carbs_g":"15"}]}""" to "foods[0].carbs_g",
            """{"foods":[{"name":"Pan","carbs_g":15}]}""" to "foods[0].quantity",
            """{"foods":[{"name":"Pan","quantity":"1","carbs_g":15,"kcal":80}]}""" to "foods[0].kcal",
            """{"foods":[{"name":"Pan","quantity":"1","carbs_g":15}],"reference":{"type":"ruler"}}""" to "reference.type",
            """{"foods":[{"name":"Pan","quantity":"1","carbs_g":15}],"reference":{"type":"plate","confidence":"sure"}}""" to "reference.confidence",
            """{"foods":[{"name":"Pan","quantity":"1","carbs_g":15}],"reference":{"type":"plate","pen_fully_visible":"yes"}}""" to "reference.pen_fully_visible",
        ).forEach { (text, detail) ->
            val rejection = read(text).rejection()
            assertEquals(EstimateFailure.SCHEMA, rejection.failure, text)
            assertEquals(detail, rejection.detail, text)
        }
    }

    @Test fun anEmptyListOfFoodsIsRejected() {
        assertEquals(EstimateFailure.EMPTY, read("""{"foods":[],"reference":{"type":"none","confidence":null,"pen_fully_visible":null}}""").rejection().failure)
    }

    @Test fun incoherentValuesAreRejected() {
        listOf(
            """{"foods":[{"name":"Pan","quantity":"1","carbs_g":-1}]}""",
            """{"foods":[{"name":"Pan","quantity":"1","carbs_g":15,"fat_g":-0.5}]}""",
            """{"foods":[{"name":"  ","quantity":"1","carbs_g":15}]}""",
            """{"foods":[{"name":"Pan","quantity":"","carbs_g":15}]}""",
            """{"foods":[{"name":"Pan","quantity":"1","carbs_g":15.1234}]}""",
            """{"foods":[{"name":"Pan","quantity":"1","carbs_g":1e12}]}""",
        ).forEach { text -> assertEquals(EstimateFailure.INCOHERENT, read(text).rejection().failure, text) }
        val many = (1..EstimateResponse.MAX_FOODS + 1).joinToString(",") { """{"name":"x$it","quantity":"1","carbs_g":1}""" }
        assertEquals(EstimateFailure.INCOHERENT, read("""{"foods":[$many]}""").rejection().failure)
    }

    @Test fun textsAreKeptOnOneLine() {
        val food = read("""{"foods":[{"name":"Arroz\ncon leche","quantity":" 1\tcuenco ","carbs_g":30}]}""").accepted().foods.single()
        assertEquals("Arroz con leche", food.name)
        assertEquals("1 cuenco", food.quantity)
    }

    @Test fun amountsAreExactCanonicalDecimals() {
        mapOf("0" to "0", "-0" to "0", "12" to "12", "12.50" to "12.5", "12.125" to "12.125", "1.5e1" to "15",
            "25E-1" to "2.5", "0.0012e3" to "1.2", "100e-2" to "1", "999999999" to "999999999")
            .forEach { (json, expected) -> assertEquals(expected, Amounts.canonical(json), json) }
        listOf("-1", "-0.5", "12.0001", "1e-4", "1000000000", "1.2.3", "abc", "01")
            .forEach { assertNull(Amounts.canonical(it), it) }
    }

    @Test fun anEstimateNeedsAFood() {
        assertFailsWith<IllegalArgumentException> { MealPhotoEstimate(emptyList(), SizeReference.Unknown, provenance) }
    }
}
