package org.bolusai.next.application

import org.bolusai.mfp.MfpDate
import org.bolusai.mfp.MfpFailure
import org.bolusai.mfp.MfpImportKind
import org.bolusai.mfp.MfpMeal
import org.bolusai.mfp.MfpMealId
import org.bolusai.mfp.MfpStableReading

/** What a reading started by leaving MyFitnessPal did. Every case is told to the user; none is silent. */
internal sealed interface MfpExitRead {
    /** The phone's day could not be expressed as a diary day. Nothing was loaded. */
    data object DayUnknown : MfpExitRead

    /** The diary could not be read. Nothing was imported and no earlier reading is used. */
    data class NotRead(val failure: MfpFailure) : MfpExitRead

    /**
     * The diary was read. [saved] are the drafts written now, new or replaced; a meal whose same revision was already
     * imported is in neither list. [notSaved] are the meals the store refused, with its stable code. [changed] kept
     * changing while it was read and was not imported.
     */
    data class Read(
        val saved: List<Saved>,
        val notSaved: List<NotSaved>,
        val changed: List<MfpMealId>,
    ) : MfpExitRead

    data class Saved(val meal: MfpMeal, val kind: MfpImportKind)
    data class NotSaved(val meal: MfpMeal, val code: String)
}

/**
 * ADR 0035: the automatic counterpart of the «Leer el diario» and «Importar al borrador» buttons. It reads today's
 * diary with the same stable reading, and imports every stable meal with the same import, so a meal already imported
 * in the same revision writes nothing. Like them it only writes meal drafts: nothing is calculated, selected for Bolo
 * or sent anywhere, and the user reviews the draft before using it.
 *
 * Ports are functions so the JVM tests need no session, storage or clock.
 */
internal class ReadMfpOnExit(
    /** The phone's current day as `AAAA-MM-DD`. Legacy reads the current day only. */
    private val today: () -> String,
    private val read: (MfpDate) -> MfpStableReading,
    private val clock: () -> Long,
    private val import: (MfpMeal, Long) -> MfpImportOutcome,
) {
    fun run(): MfpExitRead {
        val date = MfpDate.parse(today()) ?: return MfpExitRead.DayUnknown
        val stable = when (val reading = read(date)) {
            is MfpStableReading.Failed -> return MfpExitRead.NotRead(reading.failure)
            is MfpStableReading.Stable -> reading
        }
        val readAt = clock()
        val saved = mutableListOf<MfpExitRead.Saved>()
        val notSaved = mutableListOf<MfpExitRead.NotSaved>()
        stable.meals.forEach { meal ->
            when (val outcome = import(meal, readAt)) {
                is MfpImportOutcome.Imported -> saved += MfpExitRead.Saved(meal, outcome.kind)
                is MfpImportOutcome.AlreadyImported -> Unit
                is MfpImportOutcome.Failed -> notSaved += MfpExitRead.NotSaved(meal, outcome.code)
            }
        }
        return MfpExitRead.Read(saved, notSaved, stable.changed)
    }
}
