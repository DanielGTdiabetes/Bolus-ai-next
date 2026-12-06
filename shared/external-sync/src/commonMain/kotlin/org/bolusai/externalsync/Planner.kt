package org.bolusai.externalsync

import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DualPlanOutcome
import org.bolusai.insulin.DualPlanRead
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealLogRead

/** Everything a pass reads, as the stores answered. A failed read is unknown: it never cancels a delivery. */
class SyncSources(
    val doses: LedgerRead,
    val meals: MealLogRead,
    val plans: DualPlanRead,
    val basal: BasalEntriesRead,
    val glucose: GlucoseRead,
)

/** The deliveries a pass changed or created, and the codes of the sources it could not read. */
data class Reconciled(val changed: List<Delivery>, val unreadable: List<String>)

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
 */
object ExternalSyncPlanner {
    private val SENT_LIKE = setOf(DeliveryState.SENT, DeliveryState.SENDING)
    private val NS_WRITTEN = setOf(DeliveryState.SENT, DeliveryState.SENDING, DeliveryState.WITHDRAWING, DeliveryState.WITHDRAWN)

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

    // ---------------------------------------------------------------------------------------------------------------
    // Reconciliation

    fun reconcile(nowEpochMs: Long, settings: ExternalSyncSettings, sources: SyncSources,
                  existing: Map<String, Delivery>): Reconciled {
        val changed = LinkedHashMap<String, Delivery>()
        val unreadable = mutableListOf<String>()
        fun current(key: String): Delivery? = changed[key] ?: existing[key]
        fun put(delivery: Delivery) {
            if (existing[delivery.key] != delivery) changed[delivery.key] = delivery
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

        val candidates = dexcomCandidates(sources, unreadable)
        for (candidate in candidates) {
            val key = Delivery.key(candidate.kind, candidate.eventId)
            val delivery = current(key)
            if (candidate.ended != null) {
                if (delivery != null && delivery.state.open) put(delivery.cancelled(candidate.ended, nowEpochMs))
                continue
            }
            val activation = settings.activation(candidate.kind)
            if (delivery == null) {
                if (activation == null) continue
                val originalSent = candidate.ancestors.any { current(Delivery.key(candidate.kind, it))?.state in SENT_LIKE }
                when {
                    originalSent -> put(fresh(key, candidate.kind, candidate.eventId, candidate.occurredAtEpochMs, nowEpochMs,
                        manual = false).cancelled(ExternalSyncCodes.DEXCOM_ORIGINAL_SENT, nowEpochMs))
                    candidate.occurredAtEpochMs >= activation -> put(readiness(
                        fresh(key, candidate.kind, candidate.eventId, candidate.occurredAtEpochMs, nowEpochMs, false),
                        candidate, sources.glucose, nowEpochMs))
                }
                continue
            }
            if (!delivery.state.open || delivery.state == DeliveryState.ATTENTION || delivery.state == DeliveryState.RETRY) {
                // A retry of the platform keeps its state until it is due; the pass only re-reads the glucose then.
                if (delivery.state == DeliveryState.RETRY && activation == null) {
                    put(delivery.cancelled(ExternalSyncCodes.SWITCH_OFF, nowEpochMs))
                }
                continue
            }
            if (activation == null) put(delivery.cancelled(ExternalSyncCodes.SWITCH_OFF, nowEpochMs))
            else put(readiness(delivery, candidate, sources.glucose, nowEpochMs))
        }

        reconcileNightscout(nowEpochMs, settings, sources, ::current, ::put, unreadable)
        return Reconciled(changed.values.toList(), unreadable.distinct())
    }

    private fun Delivery.cancelled(code: String, nowEpochMs: Long) =
        copy(state = DeliveryState.CANCELLED, code = code, detail = null, nextAttemptAtEpochMs = null, updatedAtEpochMs = nowEpochMs)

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
                    ?: return delivery.copy(state = DeliveryState.ATTENTION, code = ExternalSyncCodes.UNITS_UNKNOWN,
                        updatedAtEpochMs = nowEpochMs)
                DexcomNote(DexcomContract.ACTION_INSULIN,
                    if (candidate.kind == DeliveryKind.DEXCOM_RAPID) DexcomContract.FAST_ACTING else DexcomContract.LONG_ACTING,
                    units, null, candidate.occurredAtEpochMs, reading.mgDl)
            }
            DeliveryKind.DEXCOM_CARBS -> {
                val grams = candidate.carbsText?.let(DecimalText::gramsHalfUp)
                    ?: return delivery.copy(state = DeliveryState.ATTENTION, code = ExternalSyncCodes.CARBS_UNKNOWN,
                        updatedAtEpochMs = nowEpochMs)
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

    private fun dexcomCandidates(sources: SyncSources, unreadable: MutableList<String>): List<DexcomCandidate> {
        val out = mutableListOf<DexcomCandidate>()
        when (val doses = sources.doses) {
            is LedgerRead.Failed -> unreadable += doses.code
            is LedgerRead.Available -> {
                val state = doses.state
                val all = (state.doses + state.voided + state.replaced).associateBy { it.eventId }
                fun add(dose: DoseEvent.Dose, ended: String?) = out.add(DexcomCandidate(DeliveryKind.DEXCOM_RAPID, dose.eventId,
                    dose.takenAtEpochMs, ended, chain(dose.eventId, all) { it.replacesEventId }, dose.unitsText, null))
                state.doses.forEach { add(it, null) }
                state.voided.forEach { add(it, ExternalSyncCodes.ENTRY_VOIDED) }
                state.replaced.forEach { add(it, ExternalSyncCodes.ENTRY_REPLACED) }
            }
        }
        when (val meals = sources.meals) {
            is MealLogRead.Failed -> unreadable += meals.code
            is MealLogRead.Available -> {
                val state = meals.state
                val all = (state.meals + state.voided + state.replaced).associateBy { it.eventId }
                fun add(meal: MealEvent.Meal, ended: String?) {
                    // As bolus_ai, only carbohydrates that round to at least one gram become a Dexcom note.
                    val grams = DecimalText.gramsHalfUp(meal.carbsText)
                    if (grams != null && grams <= 0) return
                    out.add(DexcomCandidate(DeliveryKind.DEXCOM_CARBS, meal.eventId, meal.takenAtEpochMs, ended,
                        chain(meal.eventId, all) { it.replacesEventId }, null, meal.carbsText))
                }
                state.meals.forEach { add(it, null) }
                state.voided.forEach { add(it, ExternalSyncCodes.ENTRY_VOIDED) }
                state.replaced.forEach { add(it, ExternalSyncCodes.ENTRY_REPLACED) }
            }
        }
        when (val basal = sources.basal) {
            is BasalEntriesRead.Failed -> unreadable += basal.code
            is BasalEntriesRead.Available -> {
                val all = (basal.inForce + basal.voided + basal.replaced).associateBy { it.eventId }
                fun add(dose: BasalEntry, ended: String?) = out.add(DexcomCandidate(DeliveryKind.DEXCOM_BASAL, dose.eventId,
                    dose.takenAtEpochMs, ended, chain(dose.eventId, all) { it.replacesEventId }, dose.unitsText, null))
                basal.inForce.forEach { add(it, null) }
                basal.voided.forEach { add(it, ExternalSyncCodes.ENTRY_VOIDED) }
                basal.replaced.forEach { add(it, ExternalSyncCodes.ENTRY_REPLACED) }
            }
        }
        return out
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
        val replacedBy = (doseState.doses + doseState.replaced + doseState.voided)
            .mapNotNull { dose -> dose.replacesEventId?.let { it to dose.eventId } }.toMap()
        val inForce = doseState.doses.associateBy { it.eventId }
        fun resolve(id: String): String? {
            var at = id
            var hops = 0
            while (hops++ < 1_000) {
                if (at in inForce) return at
                at = replacedBy[at] ?: return null
            }
            return null
        }
        val secondParts = plans.plans.mapNotNull { plan ->
            plan.closed?.takeIf { it.outcome == DualPlanOutcome.GIVEN }?.secondDoseEventId?.let(::resolve)
        }.toSet()
        val joined = LinkedHashMap<String, MealEvent.Meal>()
        val alone = mutableListOf<MealEvent.Meal>()
        for (meal in mealState.meals) {
            val dose = meal.doseEventId?.let(::resolve)
            if (dose != null && dose !in secondParts && dose !in joined) joined[dose] = meal else alone += meal
        }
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

    private fun reconcileNightscout(nowEpochMs: Long, settings: ExternalSyncSettings, sources: SyncSources,
                                    current: (String) -> Delivery?, put: (Delivery) -> Unit, unreadable: MutableList<String>) {
        val desired = desiredTreatments(sources)
        if (desired == null) {
            (sources.plans as? DualPlanRead.Failed)?.let { unreadable += it.code }
            return
        }
        val activation = settings.activation(DeliveryKind.NIGHTSCOUT_TREATMENT)
        for (want in desired.values) {
            val delivery = current(want.key)
            if (delivery == null) {
                if (activation == null || !settings.nightscoutConfigured) continue
                val written = want.ancestors.any { current(it)?.state in NS_WRITTEN }
                if (want.occurredAtEpochMs >= activation || written) {
                    put(Delivery(want.key, DeliveryKind.NIGHTSCOUT_TREATMENT, want.sourceEventId, want.occurredAtEpochMs,
                        DeliveryState.PENDING, payload = want.body, createdAtEpochMs = nowEpochMs, updatedAtEpochMs = nowEpochMs))
                }
                continue
            }
            when (delivery.state) {
                DeliveryState.SENT -> if (delivery.sentPayload != want.body) {
                    put(delivery.copy(state = DeliveryState.WITHDRAWING, payload = want.body, code = null, detail = null,
                        nextAttemptAtEpochMs = null, updatedAtEpochMs = nowEpochMs))
                }
                DeliveryState.PENDING, DeliveryState.WAITING, DeliveryState.RETRY, DeliveryState.ATTENTION ->
                    if (activation == null) put(delivery.cancelled(ExternalSyncCodes.SWITCH_OFF, nowEpochMs))
                    else if (!settings.nightscoutConfigured) put(delivery.copy(state = DeliveryState.WAITING,
                        code = ExternalSyncCodes.NS_NOT_CONFIGURED, payload = want.body, updatedAtEpochMs = nowEpochMs))
                    else if (delivery.state == DeliveryState.WAITING) put(delivery.copy(state = DeliveryState.PENDING, code = null,
                        detail = null, payload = want.body, updatedAtEpochMs = nowEpochMs))
                    else if (delivery.payload != want.body) put(delivery.copy(payload = want.body, updatedAtEpochMs = nowEpochMs))
                DeliveryState.WITHDRAWING -> if (delivery.payload != want.body) {
                    put(delivery.copy(payload = want.body, updatedAtEpochMs = nowEpochMs))
                }
                DeliveryState.WITHDRAWN -> put(delivery.copy(state = DeliveryState.PENDING, payload = want.body, code = null,
                    detail = null, updatedAtEpochMs = nowEpochMs))
                DeliveryState.SENDING, DeliveryState.EXPIRED, DeliveryState.CANCELLED -> Unit
            }
        }
        val doseIds = (sources.doses as LedgerRead.Available).state.let { s -> s.voided.map { it.eventId }.toSet() }
        val mealVoided = (sources.meals as MealLogRead.Available).state.voided.map { it.eventId }.toSet()
        // Treatments of entries no longer in force (voided, corrected, or now joined to another treatment).
        val stale = desired.keys
        val candidates = (sources.doses as LedgerRead.Available).state.let { it.doses + it.voided + it.replaced }.map { it.eventId } +
            (sources.meals as MealLogRead.Available).state.let { it.meals + it.voided + it.replaced }.map { it.eventId }
        for (eventId in candidates.distinct()) {
            val key = Delivery.key(DeliveryKind.NIGHTSCOUT_TREATMENT, eventId)
            if (key in stale) continue
            val delivery = current(key) ?: continue
            val why = if (eventId in doseIds || eventId in mealVoided) ExternalSyncCodes.ENTRY_VOIDED else ExternalSyncCodes.ENTRY_REPLACED
            when {
                delivery.state == DeliveryState.SENT -> put(delivery.copy(state = DeliveryState.WITHDRAWING, payload = null,
                    code = null, detail = null, nextAttemptAtEpochMs = null, updatedAtEpochMs = nowEpochMs))
                delivery.state == DeliveryState.WITHDRAWING && delivery.payload != null ->
                    put(delivery.copy(payload = null, updatedAtEpochMs = nowEpochMs))
                delivery.state.open -> put(delivery.cancelled(why, nowEpochMs))
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Sending order, manual requests and retries

    /**
     * What the platform sends now, in order: Nightscout deletions first (so a corrected treatment is never merged with
     * the old one), then every pending delivery by the instant of its entry.
     */
    fun due(deliveries: Collection<Delivery>, nowEpochMs: Long): List<Delivery> {
        val withdrawals = deliveries.filter {
            it.state == DeliveryState.WITHDRAWING && (it.nextAttemptAtEpochMs?.let { at -> at <= nowEpochMs } ?: (it.code == null))
        }
        val sends = deliveries.filter {
            it.state == DeliveryState.PENDING ||
                (it.state == DeliveryState.RETRY && (it.nextAttemptAtEpochMs ?: Long.MIN_VALUE) <= nowEpochMs)
        }
        return withdrawals.sortedBy { it.occurredAtEpochMs } + sends.sortedWith(compareBy({ it.occurredAtEpochMs }, { it.key }))
    }

    /**
     * ADR 0092, owner request of 2026-12-06: an entry that occurred before a switch was turned on is never sent on its
     * own, but the user may send it by hand. The delivery has the same key as an automatic one, so a second tap finds it
     * and creates nothing; every other rule applies unchanged (48 h and a real reading near the entry for Dexcom).
     */
    fun requestManual(kind: DeliveryKind, eventId: String, nowEpochMs: Long, settings: ExternalSyncSettings,
                      sources: SyncSources, existing: Map<String, Delivery>): ManualOutcome {
        val key = if (kind == DeliveryKind.NIGHTSCOUT_TREATMENT) {
            nightscoutKeyFor(sources, eventId) ?: return ManualOutcome.Refused(ExternalSyncCodes.ENTRY_NOT_FOUND)
        } else Delivery.key(kind, eventId)
        existing[key]?.let { delivery ->
            return if (delivery.state == DeliveryState.CANCELLED && delivery.code == ExternalSyncCodes.SWITCH_OFF &&
                settings.enabled(kind)) {
                ManualOutcome.Created(delivery.copy(state = DeliveryState.PENDING, code = null, manual = true,
                    updatedAtEpochMs = nowEpochMs))
            } else ManualOutcome.Existing(delivery)
        }
        if (!settings.enabled(kind)) return ManualOutcome.Refused(ExternalSyncCodes.SWITCH_OFF)
        if (kind == DeliveryKind.NIGHTSCOUT_TREATMENT) {
            if (!settings.nightscoutConfigured) return ManualOutcome.Refused(ExternalSyncCodes.NS_NOT_CONFIGURED)
            val want = desiredTreatments(sources)?.get(key) ?: return ManualOutcome.Refused(ExternalSyncCodes.ENTRY_NOT_FOUND)
            return ManualOutcome.Created(Delivery(key, kind, want.sourceEventId, want.occurredAtEpochMs, DeliveryState.PENDING,
                payload = want.body, manual = true, createdAtEpochMs = nowEpochMs, updatedAtEpochMs = nowEpochMs))
        }
        val unreadable = mutableListOf<String>()
        val candidate = dexcomCandidates(sources, unreadable).firstOrNull { it.kind == kind && it.eventId == eventId }
            ?: return ManualOutcome.Refused(unreadable.firstOrNull() ?: ExternalSyncCodes.ENTRY_NOT_FOUND)
        candidate.ended?.let { return ManualOutcome.Refused(it) }
        if (nowEpochMs - candidate.occurredAtEpochMs > ExternalSyncLimits.DEXCOM_LOOKBACK_MS) {
            return ManualOutcome.Refused(ExternalSyncCodes.DEXCOM_WINDOW_PASSED)
        }
        val originalSent = candidate.ancestors.any { existing[Delivery.key(kind, it)]?.state in SENT_LIKE }
        if (originalSent) return ManualOutcome.Refused(ExternalSyncCodes.DEXCOM_ORIGINAL_SENT)
        return ManualOutcome.Created(readiness(fresh(key, kind, eventId, candidate.occurredAtEpochMs, nowEpochMs, true),
            candidate, sources.glucose, nowEpochMs))
    }

    /** «Reintentar»: a waiting, failed or uncertain delivery goes back to pending with the same key. */
    fun retry(delivery: Delivery, nowEpochMs: Long): Delivery? = when (delivery.state) {
        DeliveryState.WAITING, DeliveryState.RETRY, DeliveryState.ATTENTION ->
            delivery.copy(state = DeliveryState.PENDING, code = null, detail = null, nextAttemptAtEpochMs = null,
                updatedAtEpochMs = nowEpochMs)
        DeliveryState.WITHDRAWING -> delivery.copy(code = null, detail = null, nextAttemptAtEpochMs = null,
            updatedAtEpochMs = nowEpochMs)
        else -> null
    }
}

/** An answer of Nightscout as the platform transport saw it; never carries the secret, the address or a body sent. */
sealed interface NsExchange {
    data class Answered(val status: Int, val body: String) : NsExchange
    data object TimedOut : NsExchange

    /** No answer: [cause] is a short stable code of the platform (dns, tls, connection_refused, io…). */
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

    fun withoutRemoteId(delivery: Delivery, nowEpochMs: Long): Delivery = delivery.copy(code = ExternalSyncCodes.NS_NO_REMOTE_ID,
        detail = null, nextAttemptAtEpochMs = null, updatedAtEpochMs = nowEpochMs)
}
