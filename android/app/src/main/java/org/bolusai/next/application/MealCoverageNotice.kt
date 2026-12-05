package org.bolusai.next.application

import android.content.Context
import org.bolusai.insulin.LedgerRead
import org.bolusai.meals.MealKind
import org.bolusai.meals.MealRead
import org.bolusai.next.MainActivity
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.ui.MealCoverageText

/**
 * ADR 0064: the «Ya cubiertos / nuevos» line of the notice of a meal read again from MyFitnessPal. It only reads the
 * drafts and the dose ledger, after the reading has saved the drafts; it writes nothing and calculates no dose. The
 * reading and its notice (ADR 0035) stay free of the engine and the ledger: they receive the lines already written.
 */
internal object MealCoverageNotice {
    /** Draft id to its line, for the drafts in [ids] that a noted dose already covers in part, or whose coverage is unknown. */
    fun lines(drafts: MealRead, doses: LedgerRead?, ids: Collection<String>): Map<String, String> {
        val records = (drafts as? MealRead.Loaded)?.records.orEmpty().associateBy { it.id }
        return ids.mapNotNull { id ->
            val record = records[id] ?: return@mapNotNull null
            MealCoverageText.notice(MealCoverage.of(record, doses))?.let { id to it }
        }.toMap()
    }

    /** Reads the drafts and the ledger of the app for [ids]; nothing for a meal it cannot find. */
    fun read(context: Context, ids: Collection<String>): Map<String, String> {
        if (ids.none { it.startsWith(MealCoverage.IMPORTED_PREFIX) }) return emptyMap()
        val drafts = (MainActivity.mealRepositoryFactory?.invoke(context) ?: SqliteMealRepository(context)).use {
            it.read(MealKind.DRAFT)
        }
        val doses = MainActivity.doseLedger(context).use { it.read() }
        return lines(drafts, doses, ids)
    }
}
