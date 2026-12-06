package org.bolusai.next.ui

import org.bolusai.meals.MealRecord
import org.bolusai.meals.editText
import java.text.Normalizer
import java.util.Locale

/**
 * What a list of «Comidas guardadas» or «Mis platos» shows (ADR 0081). [records] are the cards to draw; [total] the
 * meals of the list and [matching] those the search finds (all of them without a search). Only a search pages.
 */
internal data class MealListView(val records: List<MealRecord>, val total: Int, val matching: Int, val query: String?) {
    val searched: Boolean get() = query != null
    val hidden: Boolean get() = records.size < matching
}

/**
 * Pure selection of the cards of a meal list. Without a search, the [RecentList.SIZE] first of the list, which the
 * store gives last saved first; with one, the meals whose name contains it, ignoring case and accents, [limit] at a
 * time. It only chooses what to draw: nothing is stored, merged or dropped.
 */
internal object MealListing {
    /** Entries per page of a search by name; a display size (ADR 0081). */
    const val PAGE = RecentList.SIZE

    fun view(records: List<MealRecord>, query: String?, limit: Int): MealListView {
        val wanted = query?.trim()?.takeIf { it.isNotEmpty() }
            ?: return MealListView(records.take(RecentList.SIZE), records.size, records.size, null)
        val key = folded(wanted)
        val found = records.filter { folded(it.content.name.editText()).contains(key) }
        return MealListView(found.take(limit), records.size, found.size, wanted)
    }

    /** Lower case without accents, so «platano» finds «Plátano». */
    fun folded(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
}
