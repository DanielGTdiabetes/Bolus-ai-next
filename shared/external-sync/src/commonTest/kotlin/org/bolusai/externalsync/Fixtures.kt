package org.bolusai.externalsync

import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.DualPlan
import org.bolusai.insulin.DualPlanEvent
import org.bolusai.insulin.DualPlanOutcome
import org.bolusai.insulin.DualPlanRead
import org.bolusai.insulin.DualPlanState
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.LedgerState
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealLogState

/** Synthetic entries only: no real clinical data. Instants are fixed UTC epoch milliseconds. */
internal object Fx {
    const val T0 = 1_782_388_800_000L // 2026-06-25T12:00:00Z
    const val MIN = 60_000L
    const val HOUR = 3_600_000L
    const val WRITER = "test"

    fun dose(id: String, units: String, at: Long, replaces: String? = null, note: String? = null) =
        DoseEvent.Dose(id, at, WRITER, units, DoseOrigin.USER_NOTE, null, occurredAtEpochMs = at, note = note,
            replacesEventId = replaces)

    fun meal(id: String, carbs: String, at: Long, doseId: String? = null, fat: String? = null, protein: String? = null,
             fiber: String? = null, name: String? = null, replaces: String? = null) =
        MealEvent.Meal(id, at, WRITER, carbs, fiber, fat, protein, name, doseId, occurredAtEpochMs = at, replacesEventId = replaces)

    fun basal(id: String, units: String, at: Long, replaces: String? = null) = BasalEntry(id, units, at, replaces)

    fun plan(id: String, first: String, at: Long, second: String?) = DualPlan(
        DualPlanEvent.Opened(id, at, WRITER, first, "2", "1.5", 60, "3.5"),
        second?.let { DualPlanEvent.Closed("$id-c", at + HOUR, WRITER, id, DualPlanOutcome.GIVEN, it) })

    fun sources(
        doses: List<DoseEvent.Dose> = emptyList(),
        voidedDoses: List<DoseEvent.Dose> = emptyList(),
        replacedDoses: List<DoseEvent.Dose> = emptyList(),
        meals: List<MealEvent.Meal> = emptyList(),
        voidedMeals: List<MealEvent.Meal> = emptyList(),
        replacedMeals: List<MealEvent.Meal> = emptyList(),
        basal: List<BasalEntry> = emptyList(),
        voidedBasal: List<BasalEntry> = emptyList(),
        replacedBasal: List<BasalEntry> = emptyList(),
        plans: List<DualPlan> = emptyList(),
        readings: List<GlucoseReading> = emptyList(),
        glucose: GlucoseRead = GlucoseRead.Available(readings),
        doseRead: LedgerRead? = null,
    ) = SyncSources(
        doseRead ?: LedgerRead.Available(LedgerState(T0 - 30 * 24 * HOUR, doses, voidedDoses, replacedDoses)),
        MealLogRead.Available(MealLogState(T0 - 30 * 24 * HOUR, meals, voidedMeals, replacedMeals)),
        DualPlanRead.Available(DualPlanState(plans)),
        BasalEntriesRead.Available(basal, voidedBasal, replacedBasal),
        glucose,
    )

    /** Every switch on since [since], Nightscout configured. */
    fun allOn(since: Long) = ExternalSyncSettings(
        dexcom = WriteSwitch(true, since), dexcomRapid = WriteSwitch(true, since), dexcomBasal = WriteSwitch(true, since),
        dexcomCarbs = WriteSwitch(true, since), nightscoutTreatments = WriteSwitch(true, since),
        nightscoutGlucose = WriteSwitch(true, since), nightscoutConfigured = true)

    /** Applies a reconciliation to a map, as the store does. */
    fun apply(existing: Map<String, Delivery>, reconciled: Reconciled): Map<String, Delivery> =
        existing + reconciled.changed.associateBy { it.key }

    fun pass(now: Long, settings: ExternalSyncSettings, sources: SyncSources, existing: Map<String, Delivery> = emptyMap()) =
        apply(existing, ExternalSyncPlanner.reconcile(now, settings, sources, existing))

    fun rapidKey(id: String) = Delivery.key(DeliveryKind.DEXCOM_RAPID, id)
    fun carbsKey(id: String) = Delivery.key(DeliveryKind.DEXCOM_CARBS, id)
    fun basalKey(id: String) = Delivery.key(DeliveryKind.DEXCOM_BASAL, id)
    fun nsKey(id: String) = Delivery.key(DeliveryKind.NIGHTSCOUT_TREATMENT, id)
}

/** A fake Nightscout: records every request and answers from a script. */
internal class FakeNightscout(private val answer: (NsRequest) -> NsExchange) : NightscoutTransport {
    val requests = mutableListOf<NsRequest>()
    override fun send(request: NsRequest): NsExchange {
        requests += request
        return answer(request)
    }
}
