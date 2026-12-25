package org.bolusai.products

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProductLookupTest {
    private fun code(text: String) = assertIs<CodeRead.Valid>(ProductCodes.typed(text), text).code
    private fun cause(text: String) = assertIs<CodeRead.Invalid>(ProductCodes.typed(text), text).cause
    private fun found(asked: String, body: String) = assertIs<LookupResult.Found>(ProductAnswers.read(code(asked), 200, body)).product
    private fun failed(status: Int, body: String, asked: String = "3017620422003") =
        assertIs<LookupResult.Failed>(ProductAnswers.read(code(asked), status, body)).cause
    private fun known(text: String) = Nutrient.Known(text)

    @Test fun everySymbologyIsReadAndItsCheckDigitVerified() {
        assertEquals("3017620422003", code("3017620422003").text)
        assertEquals("3017620422003", code("3 017620-422003").text)
        assertEquals("0049000006346", code("049000006346").text)
        assertEquals("96385074", code("96385074").text)
        // The UPC-E of the GS1 specification: 0 123456 5 is 0 12345 00006 5.
        assertEquals("0012345000065", code("01234565").text)
        assertEquals("0012345000065", assertIs<CodeRead.Valid>(ProductCodes.scanned("01234565", upcE = true)).code.text)
        assertEquals(ProductCauses.CODE_CHECK_DIGIT, cause("3017620422004"))
        assertEquals(ProductCauses.CODE_CHECK_DIGIT, cause("96385075"))
        assertEquals(ProductCauses.CODE_LENGTH, cause("30176204220031"))
        assertEquals(ProductCauses.CODE_NOT_DIGITS, cause("30176204220O3"))
        assertEquals(ProductCauses.CODE_BLANK, cause("  "))
        assertIs<CodeRead.Invalid>(ProductCodes.scanned("96385074", upcE = true))
    }

    @Test fun everyShortUpcExpandsToItsLongNumber() {
        // (UPC-E, UPC-A): one for each rule of the last digit.
        mapOf("04252614" to "042100005264", "01234531" to "012300000451", "01234543" to "012340000053",
            "01234505" to "012000003455").forEach { (short, long) ->
            assertEquals(ProductCodes.typed(long), ProductCodes.scanned(short, upcE = true), short)
        }
    }

    @Test fun aNumberOfTheShopIsNeverLookedUp() {
        val weighed = code("2350929006439")
        assertTrue(weighed.inStore)
        val result = LookUpProduct { error("the network must not be reached") }.find(weighed)
        assertEquals(LookupResult.Failed(ProductCauses.CODE_IN_STORE), result)
        assertTrue(!code("3017620422003").inStore && !code("96385074").chainOwn)
    }

    @Test fun twoFramesMustAgree() {
        val scan = ScanAgreement()
        val first = ProductCodes.typed("3017620422003")
        val other = ProductCodes.typed("96385074")
        assertNull(scan.offer(first))
        assertNull(scan.offer(other))
        assertNull(scan.offer(first))
        assertNull(scan.offer(CodeRead.Invalid(ProductCauses.CODE_CHECK_DIGIT)))
        assertEquals("3017620422003", scan.offer(first)?.text)
    }

    @Test fun aCompleteProductIsReadAsTheLabelSaysIt() {
        val product = found("8480000094742", ProductFixtures.GRANOLA)
        assertEquals(ProductValues(known("50.2"), known("8.5"), known("22.7"), known("13.6")), product.values)
        assertEquals(ProductBasis.GRAMS, product.basis)
        assertTrue(product.notices.isEmpty())
        assertEquals("Nutella", found("3017620422003", ProductFixtures.NUTELLA).name)
        assertEquals(known("0"), found("3017620422003", ProductFixtures.NUTELLA).values.fiber)
    }

    @Test fun whatIsMissingStaysMissing() {
        assertEquals(Nutrient.Missing, found("8402001032813", ProductFixtures.WITHOUT_FIBRE).values.fiber)
        val empty = found("8480000593566", ProductFixtures.EMPTY)
        assertEquals(ProductValues(Nutrient.Missing, Nutrient.Missing, Nutrient.Missing, Nutrient.Missing), empty.values)
        assertNull(empty.name)
    }

    @Test fun aDrinkKeepsItsMillilitres() {
        val milk = found("8480000108487", ProductFixtures.MILK)
        assertEquals(ProductBasis.MILLILITRES, milk.basis)
        assertEquals(known("4.9"), milk.values.carbs)
        assertEquals(listOf(ProductNotice.PACKAGE_IN_MILLILITRES), found("5449000000996", ProductFixtures.COLA).notices)
    }

    @Test fun binaryNoiseIsRoundedAndAnAlmostZeroIsNotZero() {
        // Read directly: the number belongs to a shop, so the lookup itself never asks for it.
        assertEquals(known("0.69"), found("2350929006439", ProductFixtures.NOISE).values.carbs)
        assertEquals(Nutrient.Rejected(ProductCauses.NOT_USABLE),
            // The number of this record does not even check out, so no phone would ask for it.
            assertIs<LookupResult.Found>(ProductAnswers.read(ProductCode("50046979"), 200, ProductFixtures.EXPONENTS)).product.values.carbs)
    }

    private fun with(nutriments: String, extra: String = "") =
        """{"code":"3017620422003","product":{"code":"3017620422003","nutrition_data_per":"100g",$extra"nutriments":{$nutriments}}}"""

    private fun carbs(value: String, more: String = ""","carbohydrates_unit":"g"""") =
        found("3017620422003", with(""""carbohydrates_100g":$value$more""")).values.carbs

    @Test fun impossibleValuesAreRejectedAndNotRepaired() {
        assertEquals(Nutrient.Rejected(ProductCauses.NEGATIVE), carbs("-1"))
        assertEquals(Nutrient.Rejected(ProductCauses.OVER_100), carbs("100.001"))
        assertEquals(Nutrient.Rejected(ProductCauses.OVER_100), carbs("1e300"))
        assertEquals(known("100"), carbs("100"))
        assertEquals(known("12.346"), carbs("12.3456"))
        assertEquals(known("12.5"), carbs("\"12.5\""))
        assertEquals(Nutrient.Rejected(ProductCauses.NOT_USABLE), carbs("\"12,5 aprox\""))
        assertEquals(Nutrient.Rejected(ProductCauses.NOT_USABLE), carbs("true"))
        assertEquals(Nutrient.Rejected(ProductCauses.WRONG_UNIT), carbs("5", ""","carbohydrates_unit":"mg""""))
        assertEquals(Nutrient.Rejected(ProductCauses.WRONG_UNIT), carbs("5", ""))
        assertEquals(Nutrient.Rejected(ProductCauses.NOT_USABLE), carbs("5", ""","carbohydrates_unit":"g","carbohydrates_modifier":">""""))
        assertEquals(known("0.5"), carbs("0.5", ""","carbohydrates_unit":"g","carbohydrates_modifier":"<""""))
        assertEquals(Nutrient.Missing, carbs("null"))
    }

    @Test fun partsThatAddUpToMoreThanTheWholeAreAllRejected() {
        fun values(carbs: String, fat: String, protein: String) = found("3017620422003", with(
            """"carbohydrates_100g":$carbs,"carbohydrates_unit":"g","fat_100g":$fat,"fat_unit":"g","proteins_100g":$protein,"proteins_unit":"g","fiber_100g":8,"fiber_unit":"g"""")).values
        assertEquals(known("60"), values("60", "30", "11.5").carbs)
        val over = values("60", "30", "11.501")
        val rejected = Nutrient.Rejected(ProductCauses.SUM_OVER_100)
        assertEquals(ProductValues(rejected, known("8"), rejected, rejected), over)
    }

    @Test fun anAnswerForAnotherProductIsRefused() {
        assertEquals(ProductCauses.OTHER_PRODUCT, failed(200, ProductFixtures.GRANOLA))
        assertEquals("0049000006346", found("049000006346", """{"code":"49000006346","product":{}}""").code.text)
    }

    @Test fun everyFailureHasItsOwnCause() {
        assertEquals(ProductCauses.UNKNOWN, failed(404, ProductFixtures.NOT_FOUND))
        assertEquals(ProductCauses.UNEXPECTED_STATUS, failed(404, "<html>"))
        assertEquals(ProductCauses.UNEXPECTED_STATUS, failed(302, ""))
        assertEquals(ProductCauses.RATE_LIMITED, failed(429, ""))
        assertEquals(ProductCauses.SERVER_ERROR, failed(503, "<html>"))
        assertEquals(ProductCauses.UNEXPECTED_ANSWER, failed(200, "{}"))
        assertEquals(ProductCauses.UNEXPECTED_ANSWER, failed(200, """{"code":"3017620422003","product":{"nutriments":"x"}}"""))
        listOf("", "<html>", "[1,]", """{"a":1,"a":2}""", """{"a":1} x""", "{\"a\":\"\\x\"}", "[".repeat(100))
            .forEach { assertEquals(ProductCauses.NOT_JSON, failed(200, it), it) }
        assertEquals(LookupResult.Failed(ProductCauses.OFFLINE),
            LookUpProduct { ProductExchange.Failed(ProductCauses.OFFLINE) }.find(code("3017620422003")))
    }

    @Test fun theBasisIsNeverGuessedInSilence() {
        fun notices(per: String, serving: String = "30 g") = found("3017620422003",
            """{"code":"3017620422003","product":{"nutrition_data_per":$per,"serving_size":"$serving"}}""").let { it.basis to it.notices }
        assertEquals(ProductBasis.GRAMS to listOf(ProductNotice.PER_SERVING), notices("\"serving\""))
        assertEquals(ProductBasis.MILLILITRES to listOf(ProductNotice.PER_SERVING), notices("\"serving\"", "250 ml"))
        assertEquals(ProductBasis.GRAMS to listOf(ProductNotice.BASIS_UNKNOWN), notices("null"))
    }

    @Test fun onlyTheCodeAndAGenericAgentLeaveThePhone() {
        assertEquals("/api/v3/product/3017620422003.json?fields=code,product_name,brands,nutriments,nutrition_data_per,quantity,serving_size",
            ProductEndpoint.path(code("3017620422003")))
        assertEquals("BolusAINext/0.1.0-dev", ProductEndpoint.userAgent("0.1.0-dev"))
        assertEquals("BolusAINext/1userx.y", ProductEndpoint.userAgent("1\r\nuser@x.y"))
    }

    @Test fun typedValuesFollowTheSameLimits() {
        assertEquals(Nutrient.Missing, ProductChecks.typed(null))
        assertEquals(known("0"), ProductChecks.typed("0"))
        assertEquals(Nutrient.Rejected(ProductCauses.OVER_100), ProductChecks.typed("101"))
    }
}
