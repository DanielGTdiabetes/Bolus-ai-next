package org.bolusai.next.application

import org.bolusai.insulin.LedgerRead

/**
 * ADR 0107, owner decision of 2026-12-12 («Añade la sugerencia»): with a dose noted a short while ago, Bolo suggests
 * declaring what is dosed now as an addition to that meal. It is only a suggestion: it never sets the declaration, and
 * ignoring it leaves the calculation exactly as it was.
 */
internal object MealAdditionHint {
    /**
     * How recent the dose must be. Not a published rule for this: the owner accepted the 20 minutes proposed from the
     * Fiasp summary of product characteristics (a dose «up to 20 minutes after starting the meal»). It selects when a
     * line is shown and nothing else; no dose, limit or block reads it.
     */
    const val WINDOW_MS: Long = 20 * 60_000L

    /**
     * When the newest dose of the last [WINDOW_MS] was taken, or null when nothing is suggested: the form is already an
     * addition or a correction bolus, the ledger is unread or unreadable, or it holds no dose that recent. A dose with
     * a later hour than now is not one.
     */
    fun doseAt(nowEpochMs: Long, doses: LedgerRead?, form: TestCalculationForm): Long? {
        if (form.mealAddition || form.carbsChoice == CarbsChoice.CORRECTION) return null
        val state = (doses as? LedgerRead.Available)?.state ?: return null
        return state.doses.map { it.takenAtEpochMs }.filter { nowEpochMs - it in 0..WINDOW_MS }.maxOrNull()
    }
}
