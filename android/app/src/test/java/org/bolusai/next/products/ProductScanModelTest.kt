package org.bolusai.next.products

import org.bolusai.meals.DraftField
import org.bolusai.next.ui.ProductScanModel
import org.bolusai.next.ui.ProductScanText
import org.bolusai.products.CodeRead
import org.bolusai.products.Nutrient
import org.bolusai.products.ProductBasis
import org.bolusai.products.ProductCauses
import org.bolusai.products.ProductCode
import org.bolusai.products.ProductCodes
import org.bolusai.products.ProductExchange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR 0117: from the code to the food of the plate, with a synthetic answer. No network, camera or database. */
class ProductScanModelTest {
    private class Store : ProductStore {
        val saved = mutableListOf<SavedProduct>()
        var failure: String? = null
        override fun find(code: ProductCode): SavedProductRead =
            failure?.let(SavedProductRead::Failed) ?: SavedProductRead.Available(saved.lastOrNull { it.code == code })
        override fun save(product: SavedProduct): String? = failure ?: run { saved += product; null }
        override fun check(): String? = failure
        override fun close() = Unit
    }

    private val nutella = "3017620422003"
    private val store = Store()
    private val asked = mutableListOf<String>()
    private var exchange: ProductExchange = answer("57.5")
    private val pending = ArrayDeque<Runnable>()
    private var direct = true
    private val model = ProductScanModel(store, { asked += it.text; exchange }, { 1_000L }, { "id" },
        worker = { if (direct) it.run() else pending += it }, main = { it() })

    private fun answer(carbs: String, per: String = "100g") = ProductExchange.Answered(200,
        """{"code":"$nutella","product":{"product_name":"Crema de cacao","nutrition_data_per":"$per","nutriments":{
            "carbohydrates_100g":$carbs,"carbohydrates_unit":"g","fat_100g":30.9,"fat_unit":"g",
            "proteins_100g":6.3,"proteins_unit":"g"}}}""")

    private fun search(number: String = nutella) { model.number = number; model.search() }

    @Test fun aProductIsAskedOnceAndItsPortionIsTheLabelScaledToTheWeight() {
        search()
        assertEquals(listOf(nutella), asked)
        val form = requireNotNull(model.form)
        assertEquals("57.5", form.carbs)
        assertEquals("Without a figure, the fibre stays blank", "", form.fiber)
        form.amount = "62,5"
        val portion = requireNotNull(model.portion())
        // 57.5 × 0.625 = 35.9375 and 30.9 × 0.625 = 19.3125, to tenths with halves up.
        assertEquals(DraftField.Entered("35.9"), portion.entry.food.carbs)
        assertEquals(DraftField.Entered("19.3"), portion.entry.food.fat)
        assertEquals(DraftField.Missing, portion.entry.food.fiber)
        assertEquals("62.5", portion.entry.amount?.text)
    }

    @Test fun aCorrectedProductIsKeptAndAnswersWithoutAConnection() {
        search()
        model.form!!.carbs = "56"
        model.form!!.amount = "100"
        model.done(requireNotNull(model.portion()), "Añadido.")
        assertEquals("Añadido.", model.notice)
        assertNull(model.form)
        exchange = ProductExchange.Failed(ProductCauses.OFFLINE)
        search()
        assertEquals("56", model.form!!.carbs)
        assertEquals(1_000L, model.form!!.savedAt)
        assertEquals("The amount is never remembered", "", model.form!!.amount)
        assertEquals(1, asked.size)
        // «Volver a buscar» without a connection says so and leaves the values that were there.
        model.searchAgain()
        assertEquals(2, asked.size)
        assertEquals(ProductCauses.OFFLINE, model.failure)
        assertEquals("56", model.form!!.carbs)
    }

    @Test fun everyFailureSaysItsCauseAndLeavesTheLabelAtHand() {
        for (cause in listOf(ProductCauses.OFFLINE, ProductCauses.TIMED_OUT, ProductCauses.CONNECTION_FAILED)) {
            exchange = ProductExchange.Failed(cause)
            search()
            assertEquals(cause, model.failure)
            assertNull(model.form)
        }
        exchange = ProductExchange.Answered(429, "")
        search()
        assertEquals(ProductCauses.RATE_LIMITED, model.failure)
        model.byHand()
        model.form!!.apply { name = "Crema"; carbs = "57"; amount = "20" }
        val portion = requireNotNull(model.portion())
        assertEquals(DraftField.Entered("11.4"), portion.entry.food.carbs)
        assertEquals(ProductSource.LABEL, portion.saved?.source)
    }

    @Test fun aWrongNumberIsNotAsked() {
        search("3017620422004")
        assertEquals(ProductCauses.CODE_CHECK_DIGIT, model.failure)
        assertTrue(asked.isEmpty())
    }

    @Test fun aNumberOfTheShopIsNeitherAskedNorKept() {
        search("2350929006439")
        assertEquals(ProductCauses.CODE_IN_STORE, model.failure)
        assertTrue(asked.isEmpty())
        model.byHand()
        model.form!!.apply { name = "Queso"; carbs = "0.7"; amount = "50" }
        assertNull(requireNotNull(model.portion()).saved)
    }

    @Test fun nothingIncompleteOrImpossibleReachesThePlate() {
        model.byHand()
        fun error() = model.portion().let { assertNull(it); model.formError }
        assertEquals(ProductScanText.NAME_MISSING, error())
        model.form!!.name = "Pan"
        assertEquals(ProductScanText.CARBS_MISSING, error())
        model.form!!.carbs = "-4"
        assertEquals(ProductScanText.NOT_NUMBERS, error())
        model.form!!.carbs = "101"
        assertTrue(error()!!.contains(ProductCauses.OVER_100))
        model.form!!.apply { carbs = "60"; fat = "40"; protein = "2" }
        assertTrue(error()!!.contains(ProductCauses.SUM_OVER_100))
        model.form!!.apply { fat = ""; protein = "" }
        assertEquals(ProductScanText.AMOUNT_MISSING, error())
        model.form!!.amount = "0"
        assertNotNull(error())
        model.form!!.amount = "30"
        assertNotNull(model.portion())
        assertNull(model.formError)
    }

    @Test fun impossibleDataIsLeftBlankWithItsReason() {
        exchange = answer("80")
        search()
        assertEquals("", model.form!!.carbs)
        assertTrue(model.form!!.lines.any { it.startsWith("Hidratos:") && it.contains(ProductCauses.SUM_OVER_100) })
    }

    @Test fun aDrinkIsMeasuredInMillilitres() {
        exchange = answer("4.9", per = "100ml")
        search()
        assertEquals(ProductBasis.MILLILITRES, model.form!!.basis)
        model.form!!.amount = "250"
        assertEquals("ml", requireNotNull(model.portion()).entry.amount?.unit)
    }

    @Test fun anAnswerThatArrivesAfterLeavingIsIgnored() {
        direct = false
        search()
        assertTrue(model.searching)
        model.clear()
        pending.removeFirst().run()
        assertNull(model.form)
        assertFalse(model.searching)
    }

    @Test fun aStoreThatCannotBeReadIsSaidAndTheSearchGoesOn() {
        store.failure = ProductStoreCodes.READ_FAILED
        direct = false
        search()
        assertTrue(model.notice!!.contains(ProductStoreCodes.READ_FAILED))
        pending.removeFirst().run()
        assertEquals("57.5", model.form!!.carbs)
        model.form!!.amount = "10"
        model.done(requireNotNull(model.portion()), "Añadido.")
        assertTrue(model.notice!!.contains(ProductStoreCodes.READ_FAILED))
    }

    @Test fun theCodeIsAskedOnlyAfterTwoEqualFrames() {
        val bars = com.google.zxing.MultiFormatWriter().encode(nutella, com.google.zxing.BarcodeFormat.EAN_13, 420, 160)
        val frame = LumaFrame(ByteArray(bars.width * bars.height) { if (bars.get(it % bars.width, it / bars.width)) 0x20 else 0x7F },
            bars.width, bars.height)
        model.frame(frame)
        model.frame(frame)
        assertTrue("With the camera closed nothing is asked", asked.isEmpty())
        model.openCamera()
        model.frame(frame)
        assertTrue(asked.isEmpty())
        model.frame(frame)
        assertEquals(listOf(nutella), asked)
        assertFalse(model.scanning)
    }

    @Test fun everyCauseHasItsOwnTextWithItsCode() {
        val causes = listOf(ProductCauses.CODE_BLANK, ProductCauses.CODE_NOT_DIGITS, ProductCauses.CODE_LENGTH,
            ProductCauses.CODE_CHECK_DIGIT, ProductCauses.CODE_IN_STORE, ProductCauses.UNKNOWN, ProductCauses.RATE_LIMITED,
            ProductCauses.SERVER_ERROR, ProductCauses.OFFLINE, ProductCauses.TIMED_OUT, ProductCauses.CONNECTION_FAILED,
            ProductCauses.OTHER_PRODUCT, ProductCauses.NOT_JSON)
        val texts = causes.map(ProductScanText::cause)
        causes.zip(texts).forEach { (cause, text) -> assertTrue(text, text.endsWith("($cause).") && !text.startsWith("No se ha podido completar")) }
        assertEquals(texts.size, texts.toSet().size)
        assertNull(ProductScanText.rejected("Fibra", Nutrient.Missing))
        assertTrue(ProductCodes.typed(nutella) is CodeRead.Valid)
    }
}
