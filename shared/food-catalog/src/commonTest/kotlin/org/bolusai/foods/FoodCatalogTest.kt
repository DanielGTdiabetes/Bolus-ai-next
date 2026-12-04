package org.bolusai.foods

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FoodCatalogTest {
    private val food = Food("Prueba", "Alimento de prueba", 12.5, null, null)

    @Test
    fun catalogIsTheAuditedLegacyFile() {
        assertEquals("e48c4ab896751091f323379b17c6211aff793487", FoodCatalog.LEGACY_SHA)
        assertEquals(335, FoodCatalog.foods.size)
        assertEquals(FoodCatalog.foods.size, FoodCatalog.foods.map { it.name }.toSet().size)
        assertEquals(listOf("Bebidas", "Cereales y Tubérculos", "Frutas", "Grasas y Frutos Secos", "Lácteos",
            "Otros / Platos Preparados", "Proteínas", "Verduras y Hortalizas", "Comida Rápida").toSet(),
            FoodCatalog.categories.toSet())
        assertEquals("Bebidas", FoodCatalog.categories.first())
    }

    @Test
    fun absentIndexAndMeasureStayAbsent() {
        val coco = requireNotNull(FoodCatalog.find("Agua de coco"))
        assertEquals(5.0, coco.carbsPer100g)
        assertNull(coco.glycemicIndex)
        assertEquals("Vaso de 200cc", coco.measure)
        assertTrue(FoodCatalog.foods.any { it.measure == null })
    }

    @Test
    fun searchIsCaseInsensitiveContainsWithinCategory() {
        val beers = FoodCatalog.search("CERVEZA")
        assertTrue(beers.isNotEmpty() && beers.all { it.name.lowercase().contains("cerveza") })
        assertEquals(beers, FoodCatalog.search("cerveza", "Bebidas"))
        assertTrue(FoodCatalog.search("cerveza", "Frutas").isEmpty())
        assertEquals(FoodCatalog.foods, FoodCatalog.search(""))
    }

    @Test
    fun gramsAreStrictPositiveDecimals() {
        assertEquals(GramsInput.Blank, FoodPortions.grams("  "))
        assertEquals(GramsInput.Valid(150.0, "150"), FoodPortions.grams("150"))
        assertEquals(GramsInput.Valid(12.5, "12.5"), FoodPortions.grams("12,5"))
        listOf("0", "0.0", "-5", "1.2.3", "abc", ".5", "5.", "1e3", "1234567890").forEach {
            assertIs<GramsInput.Invalid>(FoodPortions.grams(it), it)
        }
    }

    /** Values of bolus_ai's `Math.round((ch * g / 100) * 10) / 10`, including halves and binary noise. */
    @Test
    fun portionCarbsRoundAsBolusAi() {
        assertEquals(188L, FoodPortions.carbsTenths(food, 150.0))   // 18.75 -> 18.8
        assertEquals(41L, FoodPortions.carbsTenths(food, 33.0))     // 4.125 -> 41.25 -> 4.1
        assertEquals(1L, FoodPortions.carbsTenths(Food("c", "n", 0.5, null, null), 10.0)) // 0.05 -> 0.1
        assertEquals(0L, FoodPortions.carbsTenths(Food("c", "n", 0.0, null, null), 200.0))
    }

    @Test
    fun rationsShowAsBolusAi() {
        assertEquals("2", FoodPortions.rations(Food("c", "n", 10.0, null, null), 200.0))
        assertEquals("1.9", FoodPortions.rations(food, 150.0)) // 1.875
    }

    @Test
    fun plateTotalIsTheSumOfTheItemsAsShown() {
        var plate = FoodPlate()
        plate = requireNotNull(plate.add(food, "150"))
        plate = requireNotNull(plate.add(food, "33"))
        assertEquals(listOf(188L, 41L), plate.items.map { it.carbsTenths })
        assertEquals("22.9", plate.totalText)
        assertNull(plate.add(food, "0"))
        assertEquals("4.1", plate.remove(0).totalText)
        assertEquals(plate, plate.remove(5))
        assertEquals("0", FoodPlate().totalText)
        assertEquals("12", FoodPortions.tenthsText(120))
    }
}
