package org.bolusai.next.application

import org.bolusai.insulin.LedgerRead

/**
 * ADR 0107, owner decision of 2026-12-12 («Añade la sugerencia»): with a dose noted a short while ago, Bolo suggests
 * declaring what is dosed now as an addition to that meal. It is only a suggestion: it never sets the declaration, and
 * ignoring it leaves the calculation exactly as it was.
 */
internal object MealAdditionHint {
    /**
     * How recent the dose must be. Not a published rule: the owner chose 90 minutes on 2026-12-12 («90 minutos», out
     * of 60, 90 or 120) so that the suggestion covers a whole meal, dessert included; the 20 minutes first accepted
     * (the margin of the Fiasp summary of product characteristics for a dose after starting to eat) left the dessert
     * out. It selects when a line is shown and nothing else; no dose, limit or block reads it.
     */
    const val WINDOW_MS: Long = 90 * 60_000L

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
