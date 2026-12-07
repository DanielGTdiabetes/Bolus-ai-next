package org.bolusai.externalsync

import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DualPlanOutcome
import org.bolusai.insulin.DualPlanRead
import org.bolusai.insulin.DualPlanState
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.LedgerState
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealLogState

/** Everything a pass reads, as the stores answered. A failed read is unknown: it never cancels a delivery. */
class SyncSources(
    val doses: LedgerRead,
    val meals: MealLogRead,
    val plans: DualPlanRead,
    val basal: BasalEntriesRead,
    val glucose: GlucoseRead,
)

/**
 * The deliveries a pass changed or created, the codes of the sources it could not read and the kinds that depend on
 * one of them: nothing of those kinds is sent in this pass, since a void or a correction could be unseen (ADR 0092).
 */
data class Reconciled(val changed: List<Delivery>, val unreadable: List<String>, val blocked: Set<DeliveryKind> = emptySet())

sealed interface ManualOutcome {
    /** A new delivery was created for the entry; the pass decides when it can go. */
    data class Created(val delivery: Delivery) : ManualOutcome

    /** The entry already has a delivery to that destination: nothing new is created or sent. */
    data class Existing(val delivery: Delivery) : ManualOutcome

    data class Refused(val code: String) : ManualOutcome
}

/**
 * The pure rules of the writes (ADR 0092). [reconcile] derives from the ledgers what each destination must hold and
 * moves every delivery to its state; the platform then sends the ones [due] returns and records each outcome with
 * [SendOutcomes]. Nothing here sends, reads a clock or touches storage.
 *
 * Safety rules, in this order: nothing goes out with its switch off or with a source it depends on unreadable; a
 * delivery that may already be at its destination ([possiblySent]) is never cancelled, never sent again on its own and
 * never replaced on its own; a Nightscout replacement never goes while the treatment it replaces is being deleted.
 */
object ExternalSyncPlanner {
    private val SENT_LIKE = setOf(DeliveryState.SENT, DeliveryState.SENDING)
    private val NS_WRITTEN = setOf(DeliveryState.SENT, DeliveryState.SENDING, DeliveryState.WITHDRAWING, DeliveryState.WITHDRAWN)

    /** Codes that say the delivery may be (or is) at its destination although it is not recorded as sent. */
    private val MAYBE_SENT_CODES = setOf(
        ExternalSyncCodes.DEXCOM_OUTCOME_UNKNOWN, ExternalSyncCodes.DEXCOM_MAYBE_SENT_ENDED, ExternalSyncCodes.RESTORED_MAYBE_SENT,
        ExternalSyncCodes.NS_RESPONSE_LOST, ExternalSyncCodes.NS_TIMEOUT, ExternalSyncCodes.NS_MAYBE_EXISTS,
        ExternalSyncCodes.NS_OLD_STAYS,
    )

    /** Causes of an unreachable Nightscout that prove the request never left the phone. */
    private val NOT_SENT_CAUSES = setOf("dns", "connection_refused", "tls", "trust_store", "permission")

    /**
     * Whether [delivery] may be at its destination: sent, being sent or deleted, or failed in a way that does not prove
     * the destination did not take it (an unknown outcome, a lost answer, a time-out, a server error other than 429, a
     * restored copy). Such a delivery is never cancelled and never sent again without the user.
     */
    fun possiblySent(delivery: Delivery): Boolean = when (delivery.state) {
        DeliveryState.SENT, DeliveryState.SENDING, DeliveryState.WITHDRAWING -> true
        DeliveryState.RETRY, DeliveryState.ATTENTION -> delivery.code in MAYBE_SENT_CODES ||
            (delivery.code == ExternalSyncCodes.NS_UNREACHABLE && delivery.detail !in NOT_SENT_CAUSES) ||
            (delivery.code == ExternalSyncCodes.NS_SERVER_ERROR && delivery.detail != "429")
        else -> false
    }

    /** One entry of a ledger as a Dexcom note would copy it. */
    private class DexcomCandidate(
        val kind: DeliveryKind,
        val eventId: String,
        val occurredAtEpochMs: Long,
        /** Null while the entry is in force; else why it is not. */
        val ended: String?,
        val ancestors: List<String>,
        val unitsText: String?,
        val carbsText: String?,
    )

    /** The Nightscout treatment an entry in force must have. */
    class Desired(val key: String, val sourceEventId: String, val occurredAtEpochMs: Long, val body: String,
                  val ancestors: List<String>)

    /** The kinds that depend on a source that could not be read, and the codes of those sources. */
    fun blocked(sources: SyncSources): Pair<Set<DeliveryKind>, List<String>> {
        val kinds = mutableSetOf<DeliveryKind>()
        val codes = mutableListOf<String>()
        (sources.doses as? LedgerRead.Failed)?.let {
            codes += it.code; kinds += DeliveryKind.DEXCOM_RAPID; kinds += DeliveryKind.NIGHTSCOUT_TREATMENT
        }
        (sources.meals as? MealLogRead.Failed)?.let {
            codes += it.code; kinds += DeliveryKind.DEXCOM_CARBS; kinds += DeliveryKind.NIGHTSCOUT_TREATMENT
        }
        (sources.plans as? DualPlanRead.Failed)?.let { codes += it.code; kinds += DeliveryKind.NIGHTSCOUT_TREATMENT }
        (sources.basal as? BasalEntriesRead.Failed)?.let { codes += it.code; kinds += DeliveryKind.DEXCOM_BASAL }
        return kinds to codes
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Reconciliation

    fun reconcile(nowEpochMs: Long, settings: ExternalSyncSettings, sources: SyncSources,
                  existing: Map<String, Delivery>): Reconciled {
        val changed = LinkedHashMap<String, Delivery>()
        fun current(key: String): Delivery? = changed[key] ?: existing[key]
        fun put(delivery: Delivery) {
            if (existing[delivery.key] != delivery) changed[delivery.key] = delivery else changed.remove(delivery.key)
        }

        // A send whose outcome was lost when the process died.
        for (delivery in existing.values) if (delivery.state == DeliveryState.SENDING) {
            put(if (delivery.kind.destination == Destination.DEXCOM) {
                delivery.copy(state = DeliveryState.ATTENTION, code = ExternalSyncCodes.DEXCOM_OUTCOME_UNKNOWN, detail = null,
                    updatedAtEpochMs = nowEpochMs)
            } else {
                delivery.copy(state = DeliveryState.RETRY, code = ExternalSyncCodes.NS_RESPONSE_LOST, detail = null,
                    nextAttemptAtEpochMs = null, updatedAtEpochMs = nowEpochMs)
            })
        }

        val (blocked, unreadable) = blocked(sources)
        for (candidate in dexcomCandidates(sources)) reconcileDexcom(nowEpochMs, settings, sources.glucose, candidate,
            ::current, ::put)
        reconcileNightscout(nowEpochMs, settings, sources, ::current, ::put)
        return Reconciled(changed.values.toList(), unreadable.distinct(), blocked)
    }

    private fun reconcileDexcom(nowEpochMs: Long, settings: ExternalSyncSettings, glucose: GlucoseRead,
                                candidate: DexcomCandidate, current: (String) -> Delivery?, put: (Delivery) -> Unit) {
        val key = Delivery.key(candidate.kind, candidate.eventId)
        val delivery = current(key)
        if (candidate.ended != null) {
            if (delivery == null) return
            if (possiblySent(delivery)) {
                // It may be in Dexcom, which cannot delete a note: it stays visible for the user to check there.
                if (delivery.state == DeliveryState.ATTENTION && delivery.code != ExternalSyncCodes.DEXCOM_MAYBE_SENT_ENDED) {
                    put(delivery.copy(code = ExternalSyncCodes.DEXCOM_MAYBE_SENT_ENDED, detail = null, nextAttemptAtEpochMs = null,
                        updatedAtEpochMs = nowEpochMs))
                }
            } else if (delivery.state.open) put(delivery.cancelled(candidate.ended, nowEpochMs))
            return
        }
        val activation = settings.activation(candidate.kind)
        if (delivery == null) {
            if (activation == null) return
            when (val original = dexcomOriginal(candidate, current)) {
                null -> if (candidate.occurredAtEpochMs >= activation) {
                    put(readiness(fresh(key, candidate.kind, candidate.eventId, candidate.occurredAtEpochMs, nowEpochMs, false),
                        candidate, glucose, nowEpochMs))
                }
                else -> put(fresh(key, candidate.kind, candidate.eventId, candidate.occurredAtEpochMs, nowEpochMs, false)
                    .cancelled(original, nowEpochMs))
            }
            return
        }
        if (possiblySent(delivery) || !delivery.state.open) return
        if (activation == null) { put(delivery.cancelled(ExternalSyncCodes.SWITCH_OFF, nowEpochMs)); return }
        // A retry of the platform keeps its state until it is due; one that needs the user waits for the user.
        if (delivery.state == DeliveryState.RETRY || delivery.state == DeliveryState.ATTENTION) return
        put(readiness(delivery, candidate, glucose, nowEpochMs))
    }

    /** Why a corrected Dexcom entry cannot be sent: its original was sent, or may have been; null when it can. */
    private fun dexcomOriginal(candidate: DexcomCandidate, current: (String) -> Delivery?): String? {
        val ancestors = candidate.ancestors.mapNotNull { current(Delivery.key(candidate.kind, it)) }
        return when {
            ancestors.any { it.state in SENT_LIKE } -> ExternalSyncCodes.DEXCOM_ORIGINAL_SENT
            ancestors.any(::possiblySent) -> ExternalSyncCodes.DEXCOM_ORIGINAL_MAYBE_SENT
            else -> null
        }
    }

    private fun Delivery.cancelled(code: String, nowEpochMs: Long) =
        copy(state = DeliveryState.CANCELLED, code = code, detail = null, nextAttemptAtEpochMs = null, updatedAtEpochMs = nowEpochMs)

    private fun Delivery.attention(code: String, payload: String?, nowEpochMs: Long) = copy(state = DeliveryState.ATTENTION,
        code = code, detail = null, payload = payload, nextAttemptAtEpochMs = null, updatedAtEpochMs = nowEpochMs)

    private fun fresh(key: String, kind: DeliveryKind, eventId: String, occurredAtEpochMs: Long, nowEpochMs: Long,
                      manual: Boolean) = Delivery(key, kind, eventId, occurredAtEpochMs, DeliveryState.PENDING, manual = manual,
        createdAtEpochMs = nowEpochMs, updatedAtEpochMs = nowEpochMs)

    /** The nearest real reading within ±15 minutes of [atEpochMs], 1..400 mg/dL; null when there is none. */
    fun matchGlucose(readings: List<GlucoseReading>, atEpochMs: Long): GlucoseReading? = readings
        .filter { it.mgDl in ExternalSyncLimits.DEXCOM_GLUCOSE_RANGE }
        .filter { kotlin.math.abs(it.measuredAtEpochMs - atEpochMs) <= ExternalSyncLimits.DEXCOM_GLUCOSE_WINDOW_MS }
        .minWithOrNull(compareBy<GlucoseReading> { kotlin.math.abs(it.measuredAtEpochMs - atEpochMs) }
            .thenByDescending { it.measuredAtEpochMs })

    /** Whether a Dexcom note can go now: inside 48 h, with a real reading near the entry and a valid amount. */
    private fun readiness(delivery: Delivery, candidate: DexcomCandidate, glucose: GlucoseRead, nowEpochMs: Long): Delivery {
        fun waiting(code: String, detail: String? = null) = delivery.copy(state = DeliveryState.WAITING, code = code,
            detail = detail, payload = null, nextAttemptAtEpochMs = null, updatedAtEpochMs = nowEpochMs)
        if (nowEpochMs - candidate.occurredAtEpochMs > ExternalSyncLimits.DEXCOM_LOOKBACK_MS) {
            return delivery.copy(state = DeliveryState.EXPIRED, code = ExternalSyncCodes.DEXCOM_WINDOW_PASSED, detail = null,
                payload = null, updatedAtEpochMs = nowEpochMs)
        }
        val reading = when (glucose) {
            is GlucoseRead.Unavailable -> return waiting(ExternalSyncCodes.DEXCOM_GLUCOSE_UNREADABLE, glucose.code)
            is GlucoseRead.Available -> matchGlucose(glucose.readings, candidate.occurredAtEpochMs)
                ?: return waiting(ExternalSyncCodes.DEXCOM_NO_GLUCOSE)
        }
        val note = when (candidate.kind) {
            DeliveryKind.DEXCOM_RAPID, DeliveryKind.DEXCOM_BASAL -> {
                val units = candidate.unitsText?.let(DecimalText::units)
                    ?: return delivery.attention(ExternalSyncCodes.UNITS_UNKNOWN, null, nowEpochMs)
                DexcomNote(DexcomContract.ACTION_INSULIN,
                    if (candidate.kind == DeliveryKind.DEXCOM_RAPID) DexcomContract.FAST_ACTING else DexcomContract.LONG_ACTING,
                    units, null, candidate.occurredAtEpochMs, reading.mgDl)
            }
            DeliveryKind.DEXCOM_CARBS -> {
                val grams = candidate.carbsText?.let(DecimalText::gramsHalfUp)
                    ?: return delivery.attention(ExternalSyncCodes.CARBS_UNKNOWN, null, nowEpochMs)
                DexcomNote(DexcomContract.ACTION_MEAL, null, null, grams, candidate.occurredAtEpochMs, reading.mgDl)
            }
            DeliveryKind.NIGHTSCOUT_TREATMENT -> error("external_sync.not_dexcom")
        }
        return delivery.copy(state = DeliveryState.PENDING, code = null, detail = null, payload = note.canonical(),
            nextAttemptAtEpochMs = null, updatedAtEpochMs = nowEpochMs)
    }

    private fun <T> chain(id: String, byId: Map<String, T>, replaces: (T) -> String?): List<String> {
        val ancestors = mutableListOf<String>()
        var next = byId[id]?.let(replaces)
        while (next != null && next !in ancestors && ancestors.size < 1_000) {
            ancestors += next
            next = byId[next]?.let(replaces)
        }
        return ancestors
    }

    /** The entries every readable ledger holds; an unreadable one adds nothing (its kinds are [blocked]). */
    private fun dexcomCandidates(sources: SyncSources): List<DexcomCandidate> {
        val out = mutableListOf<DexcomCandidate>()
        (sources.doses as? LedgerRead.Available)?.state?.let { state ->
            val all = (state.doses + state.voided + state.replaced).associateBy { it.eventId }
            fun add(dose: DoseEvent.Dose, ended: String?) = out.add(DexcomCandidate(DeliveryKind.DEXCOM_RAPID, dose.eventId,
                dose.takenAtEpochMs, ended, chain(dose.eventId, all) { it.replacesEventId }, dose.unitsText, null))
            state.doses.forEach { add(it, null) }
            state.voided.forEach { add(it, ExternalSyncCodes.ENTRY_VOIDED) }
            state.replaced.forEach { add(it, ExternalSyncCodes.ENTRY_REPLACED) }
        }
        (sources.meals as? MealLogRead.Available)?.state?.let { state ->
            val all = (state.meals + state.voided + state.replaced).associateBy { it.eventId }
            val boluses = bolusInstants(sources, state)
            fun add(meal: MealEvent.Meal, ended: String?) {
                // As bolus_ai, only carbohydrates that round to at least one gram become a Dexcom note.
                val grams = DecimalText.gramsHalfUp(meal.carbsText)
                if (grams != null && grams <= 0) return
                out.add(DexcomCandidate(DeliveryKind.DEXCOM_CARBS, meal.eventId, boluses[meal.eventId] ?: meal.takenAtEpochMs, ended,
                    chain(meal.eventId, all) { it.replacesEventId }, null, meal.carbsText))
            }
            state.meals.forEach { add(it, null) }
            state.voided.forEach { add(it, ExternalSyncCodes.ENTRY_VOIDED) }
            state.replaced.forEach { add(it, ExternalSyncCodes.ENTRY_REPLACED) }
        }
        (sources.basal as? BasalEntriesRead.Available)?.let { basal ->
            val all = (basal.inForce + basal.voided + basal.replaced).associateBy { it.eventId }
            fun add(dose: BasalEntry, ended: String?) = out.add(DexcomCandidate(DeliveryKind.DEXCOM_BASAL, dose.eventId,
                dose.takenAtEpochMs, ended, chain(dose.eventId, all) { it.replacesEventId }, dose.unitsText, null))
            basal.inForce.forEach { add(it, null) }
            basal.voided.forEach { add(it, ExternalSyncCodes.ENTRY_VOIDED) }
            basal.replaced.forEach { add(it, ExternalSyncCodes.ENTRY_REPLACED) }
        }
        return out
    }

    /**
     * The instant of the dose of each meal in force that makes a meal bolus with it. bolus_ai sent both notes of a meal
     * bolus with the one instant of its treatment, insulin first; the Dexcom app uploads a pair recorded apart by
     * milliseconds without the insulin (owner's report of 2026-12-07), so the meal's note takes its dose's instant.
     * Empty when the doses or the dual plans cannot be read: each meal keeps its own instant.
     */
    private fun bolusInstants(sources: SyncSources, mealState: MealLogState): Map<String, Long> {
        val doseState = (sources.doses as? LedgerRead.Available)?.state ?: return emptyMap()
        val plans = (sources.plans as? DualPlanRead.Available)?.state ?: return emptyMap()
        val doses = doseState.doses.associateBy { it.eventId }
        return mealBoluses(doseState, mealState, plans).first.entries
            .mapNotNull { (doseId, meal) -> doses[doseId]?.let { meal.eventId to it.takenAtEpochMs } }.toMap()
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Nightscout

    /**
     * The treatments Nightscout must hold for the entries in force: a rapid dose with its meal (the meal names the
     * dose, followed through its corrections), a dose alone, the second part of a dual plan with bolus_ai's note, and a
     * meal without a dose in force. Null when a ledger it needs could not be read.
     */
    fun desiredTreatments(sources: SyncSources): Map<String, Desired>? {
        val doseState = (sources.doses as? LedgerRead.Available)?.state ?: return null
        val mealState = (sources.meals as? MealLogRead.Available)?.state ?: return null
        val plans = (sources.plans as? DualPlanRead.Available)?.state ?: return null
        val allDoses = (doseState.doses + doseState.voided + doseState.replaced).associateBy { it.eventId }
        val allMeals = (mealState.meals + mealState.voided + mealState.replaced).associateBy { it.eventId }
        val replacedBy = replacedBy(doseState)
        val (joined, secondParts) = mealBoluses(doseState, mealState, plans)
        val joinedMeals = joined.values.toSet()
        val alone = mealState.meals.filter { it !in joinedMeals }
        val desired = LinkedHashMap<String, Desired>()
        fun key(id: String) = Delivery.key(DeliveryKind.NIGHTSCOUT_TREATMENT, id)
        for (dose in doseState.doses) {
            val meal = joined[dose.eventId]
            val second = dose.eventId in secondParts
            val treatment = Treatment(
                eventType = if (!second && meal != null && meal.carbsText != "0") NightscoutContract.MEAL_BOLUS
                    else NightscoutContract.CORRECTION_BOLUS,
                createdAtEpochMs = dose.takenAtEpochMs,
                insulinText = dose.unitsText,
                carbsText = meal?.carbsText, fatText = meal?.fatText, proteinText = meal?.proteinText, fiberText = meal?.fiberText,
                notes = if (second) NightscoutContract.SPLIT_NOTE
                    else listOfNotNull(meal?.name, meal?.note, dose.note).joinToString(" · ").ifEmpty { null },
            )
            val ancestors = chain(dose.eventId, allDoses) { it.replacesEventId }.map(::key) +
                (meal?.let { chain(it.eventId, allMeals) { m -> m.replacesEventId } + it.eventId }.orEmpty()).map(::key)
            desired[key(dose.eventId)] = Desired(key(dose.eventId), dose.eventId, dose.takenAtEpochMs,
                NightscoutContract.treatmentBody(treatment), ancestors)
        }
        for (meal in alone) {
            val treatment = Treatment(NightscoutContract.MEAL_BOLUS, meal.takenAtEpochMs, "0", meal.carbsText, meal.fatText,
                meal.proteinText, meal.fiberText, listOfNotNull(meal.name, meal.note).joinToString(" · ").ifEmpty { null })
            // The doses the meal was sent with, back and forth through their corrections: if one of them was written,
            // the meal alone replaces it in Nightscout whatever the activation instant.
            val doseChain = meal.doseEventId?.let { id ->
                val forward = generateSequence(id) { replacedBy[it] }.take(1_000).toList()
                forward + chain(id, allDoses) { d -> d.replacesEventId }
            }.orEmpty()
            val ancestors = (chain(meal.eventId, allMeals) { it.replacesEventId } + doseChain).map(::key)
            desired[key(meal.eventId)] = Desired(key(meal.eventId), meal.eventId, meal.takenAtEpochMs,
                NightscoutContract.treatmentBody(treatment), ancestors)
        }
        return desired
    }

    private fun replacedBy(doseState: LedgerState): Map<String, String> = (doseState.doses + doseState.replaced + doseState.voided)
        .mapNotNull { dose -> dose.replacesEventId?.let { it to dose.eventId } }.toMap()

    /** Follows a dose through its corrections to the one in force; null when it ended. */
    private class DoseResolver(doseState: LedgerState) {
        private val inForce = doseState.doses.mapTo(HashSet()) { it.eventId }
        private val replacedBy = replacedBy(doseState)

        fun resolve(id: String): String? {
            var at = id
            var hops = 0
            while (hops++ < 1_000) {
                if (at in inForce) return at
                at = replacedBy[at] ?: return null
            }
            return null
        }
    }

    /**
     * The meal bolus of each dose in force: the first meal in force that names it (through its corrections), unless the
     * dose is the second part of a given dual plan; and the doses that are such second parts. Nightscout sends each
     * pair as one treatment and Dexcom gives both notes the dose's instant, as bolus_ai's one treatment did.
     */
    private fun mealBoluses(doseState: LedgerState, mealState: MealLogState,
                            plans: DualPlanState): Pair<Map<String, MealEvent.Meal>, Set<String>> {
        val doses = DoseResolver(doseState)
        val secondParts = plans.plans.mapNotNull { plan ->
            plan.closed?.takeIf { it.outcome == DualPlanOutcome.GIVEN }?.secondDoseEventId?.let(doses::resolve)
        }.toSet()
        val joined = LinkedHashMap<String, MealEvent.Meal>()
        for (meal in mealState.meals) {
            val dose = meal.doseEventId?.let(doses::resolve)
            if (dose != null && dose !in secondParts && dose !in joined) joined[dose] = meal
        }
        return joined to secondParts
    }

    /** The Nightscout key an entry of Historial maps to: a meal joined to a dose is sent with that dose. */
    fun nightscoutKeyFor(sources: SyncSources, eventId: String): String? {
        val desired = desiredTreatments(sources) ?: return null
        val direct = Delivery.key(DeliveryKind.NIGHTSCOUT_TREATMENT, eventId)
        if (direct in desired) return direct
        val meal = (sources.meals as? MealLogRead.Available)?.state?.meals?.firstOrNull { it.eventId == eventId } ?: return null
        return desired.values.firstOrNull { desiredOf ->
            Delivery.key(DeliveryKind.NIGHTSCOUT_TREATMENT, meal.eventId) in desiredOf.ancestors
        }?.key
    }

    /**
     * Where a Nightscout delivery of [want] starts or goes back to, before it is posted: it waits while a treatment it
     * replaces is being deleted (the deletion barrier, always), and needs the user when one it replaces may still be in
     * Nightscout without a way to delete it. [accepted] says the user accepted that risk explicitly, or that the
     * delivery already passed this check (a pending one is only held back by the barrier).
     */
    private fun nightscoutGate(want: Desired, current: (String) -> Delivery?, accepted: Boolean): Pair<DeliveryState, String?> {
        val ancestors = want.ancestors.mapNotNull(current)
        return when {
            ancestors.any { it.state == DeliveryState.WITHDRAWING } -> DeliveryState.WAITING to ExternalSyncCodes.NS_AFTER_DELETION
            !accepted && ancestors.any { it.state != DeliveryState.SENT && possiblySent(it) } ->
                DeliveryState.ATTENTION to ExternalSyncCodes.NS_REPLACES_UNCERTAIN
            else -> DeliveryState.PENDING to null
        }
    }

    private fun reconcileNightscout(nowEpochMs: Long, settings: ExternalSyncSettings, sources: SyncSources,
                                    current: (String) -> Delivery?, put: (Delivery) -> Unit) {
        val desired = desiredTreatments(sources) ?: return
        val activation = settings.activation(DeliveryKind.NIGHTSCOUT_TREATMENT)
        val canSend = settings.canSend(DeliveryKind.NIGHTSCOUT_TREATMENT)

        // 1. Treatments of entries no longer in force (voided, corrected, or now joined to another treatment). First, so
        //    the replacements below see their originals already moved to deletion.
        val doses = (sources.doses as LedgerRead.Available).state
        val meals = (sources.meals as MealLogRead.Available).state
        val voided = (doses.voided.map { it.eventId } + meals.voided.map { it.eventId }).toSet()
        val entries = (doses.doses + doses.voided + doses.replaced).map { it.eventId } +
            (meals.meals + meals.voided + meals.replaced).map { it.eventId }
        for (eventId in entries.distinct()) {
            val key = Delivery.key(DeliveryKind.NIGHTSCOUT_TREATMENT, eventId)
            if (key in desired) continue
            val delivery = current(key) ?: continue
            val why = if (eventId in voided) ExternalSyncCodes.ENTRY_VOIDED else ExternalSyncCodes.ENTRY_REPLACED
            when {
                delivery.state == DeliveryState.SENT || delivery.state == DeliveryState.WITHDRAWING -> put(
                    if (delivery.remoteId != null) {
                        if (delivery.state == DeliveryState.SENT) delivery.copy(state = DeliveryState.WITHDRAWING, payload = null,
                            code = null, detail = null, nextAttemptAtEpochMs = null, updatedAtEpochMs = nowEpochMs)
                        else delivery.copy(payload = null, updatedAtEpochMs = nowEpochMs)
                    } else delivery.attention(ExternalSyncCodes.NS_OLD_STAYS, null, nowEpochMs))
                delivery.state == DeliveryState.ATTENTION && delivery.code == ExternalSyncCodes.NS_OLD_STAYS ->
                    put(delivery.copy(payload = null, updatedAtEpochMs = nowEpochMs))
                possiblySent(delivery) -> if (delivery.state != DeliveryState.ATTENTION || delivery.payload != null ||
                    delivery.code != ExternalSyncCodes.NS_MAYBE_EXISTS) {
                    put(delivery.attention(ExternalSyncCodes.NS_MAYBE_EXISTS, null, nowEpochMs))
                }
                delivery.state.open -> put(delivery.cancelled(why, nowEpochMs))
            }
        }

        // 2. Treatments of the entries in force.
        for (want in desired.values) {
            val delivery = current(want.key)
            if (delivery == null) {
                if (!canSend || activation == null) continue
                val written = want.ancestors.any { ancestor -> current(ancestor)?.let { it.state in NS_WRITTEN || possiblySent(it) } == true }
                if (want.occurredAtEpochMs >= activation || written) {
                    val (state, code) = nightscoutGate(want, current, accepted = false)
                    put(Delivery(want.key, DeliveryKind.NIGHTSCOUT_TREATMENT, want.sourceEventId, want.occurredAtEpochMs,
                        state, code = code, payload = want.body, createdAtEpochMs = nowEpochMs, updatedAtEpochMs = nowEpochMs))
                }
                continue
            }
            when (delivery.state) {
                DeliveryState.SENT -> if (delivery.sentPayload != want.body) put(
                    if (delivery.remoteId != null) delivery.copy(state = DeliveryState.WITHDRAWING, payload = want.body, code = null,
                        detail = null, nextAttemptAtEpochMs = null, updatedAtEpochMs = nowEpochMs)
                    else delivery.attention(ExternalSyncCodes.NS_OLD_STAYS, want.body, nowEpochMs))
                DeliveryState.WITHDRAWING -> when {
                    delivery.remoteId == null -> put(delivery.attention(ExternalSyncCodes.NS_OLD_STAYS, want.body, nowEpochMs))
                    delivery.payload != want.body -> put(delivery.copy(payload = want.body, updatedAtEpochMs = nowEpochMs))
                }
                DeliveryState.WITHDRAWN -> if (canSend) {
                    val (state, code) = nightscoutGate(want, current, accepted = false)
                    put(delivery.copy(state = state, payload = want.body, code = code, detail = null, updatedAtEpochMs = nowEpochMs))
                }
                DeliveryState.PENDING, DeliveryState.WAITING, DeliveryState.RETRY, DeliveryState.ATTENTION -> when {
                    // It may already be in Nightscout: never cancelled, never posted with another body on its own.
                    possiblySent(delivery) -> when {
                        delivery.payload == want.body -> Unit
                        delivery.state == DeliveryState.RETRY ->
                            put(delivery.attention(ExternalSyncCodes.NS_MAYBE_EXISTS, want.body, nowEpochMs))
                        else -> put(delivery.copy(payload = want.body, updatedAtEpochMs = nowEpochMs))
                    }
                    activation == null -> put(delivery.cancelled(ExternalSyncCodes.SWITCH_OFF, nowEpochMs))
                    !settings.nightscoutConfigured -> put(delivery.copy(state = DeliveryState.WAITING,
                        code = ExternalSyncCodes.NS_NOT_CONFIGURED, detail = null, payload = want.body, updatedAtEpochMs = nowEpochMs))
                    delivery.state == DeliveryState.ATTENTION && delivery.code != ExternalSyncCodes.NS_REPLACES_UNCERTAIN ->
                        if (delivery.payload != want.body) put(delivery.copy(payload = want.body, updatedAtEpochMs = nowEpochMs))
                    else -> {
                        // A pending or retried one already passed the check (or the user accepted it): only the
                        // barrier holds it. A waiting or uncertain one is checked again in full.
                        val checked = delivery.state == DeliveryState.PENDING || delivery.state == DeliveryState.RETRY
                        val (gated, code) = nightscoutGate(want, current, accepted = checked)
                        val state = if (gated == DeliveryState.PENDING && delivery.state == DeliveryState.RETRY) DeliveryState.RETRY else gated
                        val next = if (state == delivery.state && (state != DeliveryState.WAITING || code == delivery.code)) {
                            delivery.copy(payload = want.body)
                        } else delivery.copy(state = state, code = code, detail = null, payload = want.body,
                            nextAttemptAtEpochMs = null)
                        if (next != delivery) put(next.copy(updatedAtEpochMs = nowEpochMs))
                    }
                }
                DeliveryState.SENDING, DeliveryState.EXPIRED, DeliveryState.CANCELLED -> Unit
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Sending order, manual requests and retries

    /**
     * What the platform sends now, in order: Nightscout deletions first (so a corrected treatment is never merged with
     * the old one), then every pending delivery by the instant of its entry. Nothing goes with its switch off, without
     * the Nightscout address and secret, or of a kind whose source could not be read in this pass ([blocked]).
     */
    fun due(deliveries: Collection<Delivery>, nowEpochMs: Long, settings: ExternalSyncSettings,
            blocked: Set<DeliveryKind> = emptySet()): List<Delivery> {
        val allowed = deliveries.filter { it.kind !in blocked && settings.canSend(it.kind) }
        val withdrawals = allowed.filter {
            it.state == DeliveryState.WITHDRAWING && it.remoteId != null &&
                (it.nextAttemptAtEpochMs?.let { at -> at <= nowEpochMs } ?: (it.code == null))
        }
        val sends = allowed.filter {
            it.state == DeliveryState.PENDING ||
                (it.state == DeliveryState.RETRY && (it.nextAttemptAtEpochMs ?: Long.MIN_VALUE) <= nowEpochMs)
        }
        return withdrawals.sortedBy { it.occurredAtEpochMs } + sends.sortedWith(compareBy({ it.occurredAtEpochMs }, { it.kind.ordinal }, { it.key }))
    }

    /**
     * ADR 0092, owner request of 2026-12-06: an entry that occurred before a switch was turned on is never sent on its
     * own, but the user may send it by hand. The delivery has the same key as an automatic one, so a second tap finds it
     * and creates nothing; every other rule applies unchanged (48 h and a real reading near the entry for Dexcom). A
     * delivery cancelled before (switch off) is checked as a new request, with a fresh payload and glucose.
     */
    fun requestManual(kind: DeliveryKind, eventId: String, nowEpochMs: Long, settings: ExternalSyncSettings,
                      sources: SyncSources, existing: Map<String, Delivery>): ManualOutcome {
        if (!settings.enabled(kind)) return ManualOutcome.Refused(ExternalSyncCodes.SWITCH_OFF)
        val (blocked, unreadable) = blocked(sources)
        if (kind in blocked) return ManualOutcome.Refused(unreadable.first())
        val key = if (kind == DeliveryKind.NIGHTSCOUT_TREATMENT) {
            if (!settings.nightscoutConfigured) return ManualOutcome.Refused(ExternalSyncCodes.NS_NOT_CONFIGURED)
            nightscoutKeyFor(sources, eventId) ?: return ManualOutcome.Refused(ExternalSyncCodes.ENTRY_NOT_FOUND)
        } else Delivery.key(kind, eventId)
        val prior = existing[key]
        if (prior != null && prior.state != DeliveryState.CANCELLED) return ManualOutcome.Existing(prior)
        val created = fresh(key, kind, eventId, 0L, nowEpochMs, manual = true)
            .copy(createdAtEpochMs = prior?.createdAtEpochMs ?: nowEpochMs, attempts = prior?.attempts ?: 0)
        return when (val outcome = prepare(created, nowEpochMs, sources, existing, acceptDuplicate = false)) {
            is Prepared.Ready -> ManualOutcome.Created(outcome.delivery)
            is Prepared.Refused -> ManualOutcome.Refused(outcome.code)
        }
    }

    private sealed interface Prepared {
        data class Ready(val delivery: Delivery) : Prepared
        data class Refused(val code: String) : Prepared
    }

    /**
     * The delivery [base] (its key, kind and counters) rebuilt from the ledgers now, as a manual request or a retry sees
     * it: the entry in force, inside 48 h with its original not possibly in Dexcom, or with its Nightscout body and the
     * deletion barrier; a replacement of a treatment that may still be in Nightscout comes back as needing the user
     * unless [acceptDuplicate]. Never reuses an old payload or glucose.
     */
    private fun prepare(base: Delivery, nowEpochMs: Long, sources: SyncSources, existing: Map<String, Delivery>,
                        acceptDuplicate: Boolean): Prepared {
        fun current(key: String) = existing[key]
        if (base.kind == DeliveryKind.NIGHTSCOUT_TREATMENT) {
            val desired = desiredTreatments(sources) ?: return Prepared.Refused(ExternalSyncCodes.ENTRY_NOT_FOUND)
            val want = desired[base.key] ?: return Prepared.Refused(ExternalSyncCodes.ENTRY_NOT_IN_FORCE)
            val (state, code) = nightscoutGate(want, ::current, acceptDuplicate)
            if (state == DeliveryState.WAITING) return Prepared.Refused(code!!)
            return Prepared.Ready(base.copy(sourceEventId = want.sourceEventId, occurredAtEpochMs = want.occurredAtEpochMs,
                state = state, code = code, detail = null, payload = want.body, nextAttemptAtEpochMs = null,
                manual = true, updatedAtEpochMs = nowEpochMs))
        }
        val candidate = dexcomCandidates(sources).firstOrNull { it.kind == base.kind && it.eventId == base.sourceEventId }
            ?: return Prepared.Refused(ExternalSyncCodes.ENTRY_NOT_FOUND)
        candidate.ended?.let { return Prepared.Refused(it) }
        if (nowEpochMs - candidate.occurredAtEpochMs > ExternalSyncLimits.DEXCOM_LOOKBACK_MS) {
            return Prepared.Refused(ExternalSyncCodes.DEXCOM_WINDOW_PASSED)
        }
        dexcomOriginal(candidate, ::current)?.let { return Prepared.Refused(it) }
        return Prepared.Ready(readiness(base.copy(occurredAtEpochMs = candidate.occurredAtEpochMs, manual = true),
            candidate, sources.glucose, nowEpochMs))
    }

    /**
     * «Reintentar» on a waiting, failed or uncertain delivery, or on a failed deletion: same key, rebuilt from the
     * ledgers now. It respects the switch, the Nightscout address and secret, the sources and the 48 h of Dexcom. A
     * delivery that may already be at its destination ([possiblySent]) is sent again only when the user accepts that it
     * may be left twice ([acceptDuplicate], the «Enviar otra vez aunque pueda quedar repetido» button).
     */
    fun retry(key: String, nowEpochMs: Long, settings: ExternalSyncSettings, sources: SyncSources,
              existing: Map<String, Delivery>, acceptDuplicate: Boolean): ManualOutcome {
        val delivery = existing[key] ?: return ManualOutcome.Refused(ExternalSyncCodes.ENTRY_NOT_FOUND)
        if (!settings.enabled(delivery.kind)) return ManualOutcome.Refused(ExternalSyncCodes.SWITCH_OFF)
        if (!settings.canSend(delivery.kind)) return ManualOutcome.Refused(ExternalSyncCodes.NS_NOT_CONFIGURED)
        val (blocked, unreadable) = blocked(sources)
        if (delivery.kind in blocked) return ManualOutcome.Refused(unreadable.first())
        if (delivery.state == DeliveryState.WITHDRAWING) {
            if (delivery.remoteId == null) return ManualOutcome.Refused(ExternalSyncCodes.NS_OLD_STAYS)
            return ManualOutcome.Created(delivery.copy(code = null, detail = null, nextAttemptAtEpochMs = null,
                updatedAtEpochMs = nowEpochMs))
        }
        if (delivery.state != DeliveryState.WAITING && delivery.state != DeliveryState.RETRY &&
            delivery.state != DeliveryState.ATTENTION) return ManualOutcome.Refused(ExternalSyncCodes.NOT_RETRYABLE)
        val maybe = possiblySent(delivery) || delivery.code == ExternalSyncCodes.NS_REPLACES_UNCERTAIN
        if (maybe && !acceptDuplicate) return ManualOutcome.Refused(ExternalSyncCodes.DUPLICATE_NEEDS_CONFIRMATION)
        // A treatment sent with an `_id` whose body changed is deleted first, then posted again (never two at once).
        val others = existing - key
        return when (val prepared = prepare(delivery, nowEpochMs, sources, others, acceptDuplicate)) {
            is Prepared.Refused -> ManualOutcome.Refused(prepared.code)
            is Prepared.Ready -> ManualOutcome.Created(
                if (prepared.delivery.state == DeliveryState.PENDING && delivery.kind == DeliveryKind.NIGHTSCOUT_TREATMENT &&
                    delivery.remoteId != null && delivery.sentPayload != null) prepared.delivery.copy(state = DeliveryState.WITHDRAWING)
                else prepared.delivery)
        }
    }

    /**
     * A copy of the phone was restored over this outbox (ADR 0092): every delivery that was not settled when the copy
     * was made may have been sent after it, so it needs the user and is never sent again on its own. A pure deletion
     * by its `_id` is kept: deleting again is harmless (404 is «already gone»).
     */
    fun quarantineRestored(deliveries: Collection<Delivery>, nowEpochMs: Long): List<Delivery> = deliveries
        .filter { it.state.open || it.state == DeliveryState.SENDING || (it.state == DeliveryState.WITHDRAWING && it.payload != null) }
        .filterNot { it.state == DeliveryState.ATTENTION && possiblySent(it) }
        .map { it.attention(ExternalSyncCodes.RESTORED_MAYBE_SENT, it.payload, nowEpochMs) }
}

/** An answer of Nightscout as the platform transport saw it; never carries the secret, the address or a body sent. */
sealed interface NsExchange {
    data class Answered(val status: Int, val body: String) : NsExchange
    data object TimedOut : NsExchange

    /** No answer: [cause] is a short stable code of the platform (dns, tls, connection_refused, ioâ€¦). */
    data class Unreachable(val cause: String) : NsExchange

    /** The platform refused to send it (address not allowed, instrumentation barrier). */
    data class Refused(val code: String) : NsExchange
}

/** Records what happened to a send. Every outcome keeps the delivery's key, so a retry is the same delivery. */
object SendOutcomes {
    fun sending(delivery: Delivery, nowEpochMs: Long): Delivery =
        delivery.copy(state = DeliveryState.SENDING, attempts = delivery.attempts + 1, updatedAtEpochMs = nowEpochMs)

    fun dexcomSent(delivery: Delivery, nowEpochMs: Long): Delivery = delivery.copy(state = DeliveryState.SENT, code = null,
        detail = null, sentPayload = delivery.payload, nextAttemptAtEpochMs = null, updatedAtEpochMs = nowEpochMs)

    /** The Dexcom app cannot take notes now: waits and is looked at again on the next pass, never counted as sent. */
    fun dexcomUnavailable(delivery: Delivery, nowEpochMs: Long): Delivery = delivery.copy(state = DeliveryState.WAITING,
        code = ExternalSyncCodes.DEXCOM_RECEIVER_UNAVAILABLE, detail = null, updatedAtEpochMs = nowEpochMs)

    fun dexcomFailed(delivery: Delivery, detail: String, nowEpochMs: Long): Delivery = delivery.copy(
        state = DeliveryState.RETRY, code = ExternalSyncCodes.DEXCOM_BROADCAST_FAILED, detail = detail,
        nextAttemptAtEpochMs = ExternalSyncLimits.retryAt(nowEpochMs, delivery.attempts), updatedAtEpochMs = nowEpochMs)

    private class Failure(val code: String, val detail: String?, val retryable: Boolean)

    private fun failure(exchange: NsExchange): Failure? = when (exchange) {
        is NsExchange.Answered -> when (exchange.status) {
            in 200..299 -> null
            401, 403 -> Failure(ExternalSyncCodes.NS_UNAUTHORIZED, exchange.status.toString(), false)
            408, 429, in 500..599 -> Failure(ExternalSyncCodes.NS_SERVER_ERROR, exchange.status.toString(), true)
            else -> Failure(ExternalSyncCodes.NS_HTTP_STATUS, exchange.status.toString(), false)
        }
        NsExchange.TimedOut -> Failure(ExternalSyncCodes.NS_TIMEOUT, null, true)
        is NsExchange.Unreachable -> Failure(ExternalSyncCodes.NS_UNREACHABLE, exchange.cause, true)
        is NsExchange.Refused -> Failure(exchange.code, null, false)
    }

    fun nightscoutPosted(delivery: Delivery, exchange: NsExchange, nowEpochMs: Long): Delivery {
        val failed = failure(exchange)
            ?: return delivery.copy(state = DeliveryState.SENT, sentPayload = delivery.payload,
                remoteId = NightscoutContract.remoteId((exchange as NsExchange.Answered).body),
                code = null, detail = null, nextAttemptAtEpochMs = null, updatedAtEpochMs = nowEpochMs).let {
                    if (it.remoteId == null) it.copy(code = ExternalSyncCodes.NS_NO_REMOTE_ID) else it
                }
        return delivery.copy(state = if (failed.retryable) DeliveryState.RETRY else DeliveryState.ATTENTION,
            code = failed.code, detail = failed.detail, updatedAtEpochMs = nowEpochMs,
            nextAttemptAtEpochMs = if (failed.retryable) ExternalSyncLimits.retryAt(nowEpochMs, delivery.attempts) else null)
    }

    /**
     * A sent treatment whose entry was voided or corrected is deleted by its `_id`; a 404 means it is already gone.
     * Corrected, it is sent again with the new body; voided, it ends withdrawn. Without an `_id` it cannot be deleted.
     */
    fun nightscoutDeleted(delivery: Delivery, exchange: NsExchange, nowEpochMs: Long): Delivery {
        val gone = exchange is NsExchange.Answered && exchange.status == 404
        val failed = if (gone) null else failure(exchange)
        if (failed == null) {
            return if (delivery.payload != null) delivery.copy(state = DeliveryState.PENDING, sentPayload = null, remoteId = null,
                code = null, detail = null, nextAttemptAtEpochMs = null, updatedAtEpochMs = nowEpochMs)
            else delivery.copy(state = DeliveryState.WITHDRAWN, remoteId = null, code = null, detail = null,
                nextAttemptAtEpochMs = null, updatedAtEpochMs = nowEpochMs)
        }
        return delivery.copy(code = failed.code, detail = failed.detail, attempts = delivery.attempts + 1,
            updatedAtEpochMs = nowEpochMs,
            nextAttemptAtEpochMs = if (failed.retryable) ExternalSyncLimits.retryAt(nowEpochMs, delivery.attempts + 1) else null)
    }

    /**
     * A treatment to delete that has no `_id`: Next cannot delete it, so it stays in Nightscout for the user to delete
     * there; its new body (if any) waits for the user's explicit decision. It never holds back other deliveries.
     */
    fun withoutRemoteId(delivery: Delivery, nowEpochMs: Long): Delivery = delivery.copy(state = DeliveryState.ATTENTION,
        code = ExternalSyncCodes.NS_OLD_STAYS, detail = null, nextAttemptAtEpochMs = null, updatedAtEpochMs = nowEpochMs)
}
