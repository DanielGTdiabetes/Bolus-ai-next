package org.bolusai.next.application

import org.bolusai.engine.candidate.CandidateRequest
import org.bolusai.engine.candidate.CandidateResult
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.coverage.CandidateMealCoverage
import org.bolusai.engine.coverage.CoverageDose
import org.bolusai.engine.coverage.CoverageRecord
import org.bolusai.engine.coverage.CoverageRecordCodec
import org.bolusai.engine.coverage.IncrementalNutrition
import org.bolusai.engine.coverage.MealNutrients
import org.bolusai.engine.coverage.NutrientGrams
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.LedgerState
import org.bolusai.insulin.MealLink
import org.bolusai.meals.DraftField
import org.bolusai.meals.MealContent
import org.bolusai.meals.MealRecord
import org.bolusai.meals.MealSelection
import org.bolusai.meals.NutritionBasis
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs

/** What the doses noted for an imported meal already cover (ADR 0064). */
internal sealed interface MealCoverageState {
    /** Not an imported meal, or not one Bolo can take: its amounts are used as they are. */
    data object NotApplicable : MealCoverageState

    /** [incremental] holds the meal now, what is covered and what is new; [doses] is how many doses are linked to it. */
    data class Known(val mealId: String, val mealRevision: Long, val incremental: IncrementalNutrition, val doses: Int) :
        MealCoverageState

    /** The coverage cannot be shown as reliable: [cause] says why. It is never taken as zero. */
    data class Unknown(val mealId: String, val mealRevision: Long, val cause: String) : MealCoverageState
}

/**
 * ADR 0064: the coverage of an imported meal (draft id `mfp:<date>:<meal>`), derived every time from the doses in force
 * in the local ledger, so a voided dose stops covering and a corrected one covers with its corrected units. The rule
 * itself is the single one of the engine ([CandidateMealCoverage]); this only translates the meal and the ledger.
 */
internal object MealCoverage {
    /** The id prefix of a meal imported from MyFitnessPal (ADR 0035). One meal, one identity, one coverage. */
    const val IMPORTED_PREFIX = "mfp:"

    const val READ_PENDING = "meal_coverage.history.read_pending"
    const val UNREADABLE = "meal_coverage.history.unreadable"
    const val RECORD_UNREADABLE = "meal_coverage.record.unreadable"
    const val LINK_AHEAD = "meal_coverage.link.ahead_of_meal"
    const val LINK_UNAVAILABLE = "meal_coverage.link.unavailable"
    const val CHANGED = "meal_coverage.changed_since_calculation"

    fun applies(record: MealRecord): Boolean = record.id.startsWith(IMPORTED_PREFIX)

    /** The coverage Bolo uses: only for a current, imported selection in total grams. */
    fun state(selection: MealSelection?, doses: LedgerRead?): MealCoverageState {
        val reviewed = selection as? MealSelection.Reviewed ?: return MealCoverageState.NotApplicable
        if (reviewed.obsolete || reviewed.snapshot.content.basis != NutritionBasis.TOTAL_GRAMS) {
            return MealCoverageState.NotApplicable
        }
        return of(reviewed.snapshot, doses)
    }

    /** The coverage of [record] given the ledger as read; [MealCoverageState.NotApplicable] for a meal not imported. */
    fun of(record: MealRecord, doses: LedgerRead?): MealCoverageState {
        if (!applies(record)) return MealCoverageState.NotApplicable
        fun unknown(cause: String) = MealCoverageState.Unknown(record.id, record.revision, cause)
        val state = when (doses) {
            null -> return unknown(READ_PENDING)
            is LedgerRead.Failed -> return unknown(UNREADABLE)
            is LedgerRead.Available -> doses.state
        }
        val linked = inNoteOrder(state).filter { it.meal?.mealId == record.id }
        val allocated = ArrayList<CoverageDose>(linked.size)
        for (dose in linked) {
            val link = checkNotNull(dose.meal)
            if (link.mealRevision > record.revision) return unknown(LINK_AHEAD)
            val stored = CoverageRecordCodec.decode(link.coverageText) ?: return unknown(RECORD_UNREADABLE)
            val units = dose.unitsText.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
                ?: return unknown(RECORD_UNREADABLE)
            allocated += stored.dose(units)
        }
        val covered = CandidateMealCoverage.covered(allocated)
        return MealCoverageState.Known(record.id, record.revision,
            CandidateMealCoverage.incremental(nutrients(record.content), covered), linked.size)
    }

    /**
     * The doses in force in the order they were first noted: a correction keeps the place of the dose it corrects, so
     * correcting an earlier dose re-allocates it where it was.
     */
    private fun inNoteOrder(state: LedgerState): List<DoseEvent.Dose> {
        val replaced = state.replaced.associateBy { it.eventId }
        fun firstNoted(dose: DoseEvent.Dose): Long {
            var current = dose
            val seen = HashSet<String>()
            while (seen.add(current.eventId)) current = current.replacesEventId?.let(replaced::get) ?: break
            return current.atEpochMs
        }
        return state.doses.withIndex().sortedWith(compareBy({ firstNoted(it.value) }, { it.index })).map { it.value }
    }

    /** The amounts of a meal as the coverage rule holds them; a missing or invalid one stays unknown with its cause. */
    fun nutrients(content: MealContent): MealNutrients = MealNutrients(
        grams("carbs", content.carbs), grams("fat", content.fat), grams("protein", content.protein),
        grams("fiber", content.fiber))

    private fun grams(name: String, field: DraftField): NutrientGrams = when (field) {
        DraftField.Missing -> NutrientGrams.Unknown("meal.$name.missing")
        is DraftField.Entered -> when (val parsed = DecimalInputs.parse(field.text)) {
            is DecimalInput.Valid -> NutrientGrams.parse(parsed.value.text)
            else -> null
        } ?: NutrientGrams.Unknown("meal.$name.invalid")
    }

    /** What Bolo doses of one nutrient: the new grams, or the cause that blocks them. */
    fun input(state: MealCoverageState, pick: (MealNutrients) -> NutrientGrams): Input<Quantity>? = when (state) {
        MealCoverageState.NotApplicable -> null
        is MealCoverageState.Unknown -> Input.Unavailable(state.cause)
        is MealCoverageState.Known -> when (val grams = pick(state.incremental.delta)) {
            is NutrientGrams.Unknown -> Input.Unavailable(grams.cause)
            is NutrientGrams.Known -> canonical(grams)?.let { Input.Provided(Quantity(it)) }
                ?: Input.Unavailable("meal_coverage.delta.not_representable")
        }
    }

    /** `45.0` is `45`, as [Quantity] writes it; null beyond what a quantity can hold. */
    fun canonical(grams: NutrientGrams.Known): String? {
        val text = if (grams.tenths % 10 == 0L) "${grams.tenths / 10}" else grams.text
        return text.takeIf { Quantity.isCanonical(it) }
    }

    /**
     * The link a dose noted from [request] and [result] stores (ADR 0064): the meal revision and the record the
     * allocation needs. [recommendedUpfrontUnits] is the total, or the part given now of a dual plan. Null when the
     * calculation does not say the correction left after the IOB or the rounding step: the dose is then not noted.
     */
    fun link(state: MealCoverageState.Known, request: CandidateRequest, result: CandidateResult,
             recommendedUpfrontUnits: Double): MealLink? {
        val correction = CandidateMealCoverage.positiveCorrectionAfterIob(result) ?: return null
        val profile = request.profile as? Input.Provided ?: return null
        val step = (profile.value.roundStep as? Input.Provided)?.value?.value ?: return null
        if (!recommendedUpfrontUnits.isFinite() || recommendedUpfrontUnits < 0.0) return null
        val incremental = state.incremental
        val record = CoverageRecord(incremental.current, incremental.covered, incremental.delta, recommendedUpfrontUnits,
            correction, step)
        return MealLink(state.mealId, state.mealRevision, CoverageRecordCodec.encode(record))
    }
}
