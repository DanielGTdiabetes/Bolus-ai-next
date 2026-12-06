package org.bolusai.next

import org.bolusai.meals.DraftField
import org.bolusai.meals.MealContent
import org.bolusai.meals.MealKind
import org.bolusai.meals.MealRecord
import org.bolusai.next.ui.MealListing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR 0081: «Comidas guardadas» and «Mis platos» show the ten last saved and find the rest by name. Synthetic only. */
class MealListingTest {
    private fun meal(id: String, name: String?) = MealRecord(id, 1, MealKind.DRAFT,
        MealContent(name = name?.let { DraftField.Entered(it) } ?: DraftField.Missing))

    /** As the store gives them: last saved first. */
    private val records = (1..25).map { meal("m$it", "Comida $it") } +
        listOf(meal("p1", "Plátano con yogur"), meal("p2", "PLATANO frito"), meal("x", null))

    @Test fun withoutASearchOnlyTheTenFirstAreShown() {
        val view = MealListing.view(records, null, 1_000)
        assertEquals((1..10).map { "m$it" }, view.records.map { it.id })
        assertEquals(28, view.total)
        assertEquals(28, view.matching)
        assertFalse(view.searched)
        assertTrue(view.hidden)
        // A blank search is no search.
        assertEquals(view, MealListing.view(records, "   ", 1_000))
        // A short list is shown whole.
        val few = MealListing.view(records.take(3), null, MealListing.PAGE)
        assertEquals(3, few.records.size)
        assertFalse(few.hidden)
    }

    @Test fun aSearchFindsByNameIgnoringCaseAndAccentsAndPages() {
        val bananas = MealListing.view(records, " platano ", MealListing.PAGE)
        assertEquals(listOf("p1", "p2"), bananas.records.map { it.id })
        assertEquals("platano", bananas.query)
        assertEquals(2, bananas.matching)
        assertFalse(bananas.hidden)

        val many = MealListing.view(records, "comida", MealListing.PAGE)
        assertEquals(10, many.records.size)
        assertEquals(25, many.matching)
        assertTrue(many.hidden)
        assertEquals(25, MealListing.view(records, "comida", 3 * MealListing.PAGE).records.size)

        val none = MealListing.view(records, "lentejas", MealListing.PAGE)
        assertTrue(none.records.isEmpty())
        assertEquals(0, none.matching)
        assertTrue(none.searched)
        assertNull(MealListing.view(records, null, MealListing.PAGE).query)
        assertEquals("platano", MealListing.folded("PLÁTANO"))
    }
}
