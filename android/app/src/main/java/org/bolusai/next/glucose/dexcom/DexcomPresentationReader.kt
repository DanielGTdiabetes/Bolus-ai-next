package org.bolusai.next.glucose.dexcom

import android.content.Context
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.dexcomg7.ObservationIds
import org.bolusai.dexcomg7.ObservationLatest
import org.bolusai.dexcomg7.ObservationLatestRead
import org.bolusai.dexcomg7.ObservationWindow
import org.bolusai.dexcomg7.ObservationWindowRead
import org.bolusai.dexcomg7.PresentGlucoseChart
import org.bolusai.dexcomg7.PresentLatestDexcomReading
import org.bolusai.dexcomg7.ReceptionGate
import org.bolusai.next.glucose.dexcom.storage.AndroidTransmitterHasher
import org.bolusai.next.glucose.dexcom.storage.DexcomStorageGuard
import org.bolusai.next.glucose.dexcom.storage.SqliteDexcomObservationStore

/**
 * What the platform establishes about the reception barrier, without writing anything. Inicio and Bolo re-check the
 * holders on every read so a change shows without a new message (ADR 0023, part I, "Visibilidad y ventana"); only
 * the receiver persists a durable block.
 */
internal data class ReceptionGateStatus(val gate: ReceptionGate, val detail: String?) {
    companion object {
        fun of(component: DexcomReceiverComponent, nextHoldsPermission: Boolean, block: GateCause?,
               decision: PermissionGate): ReceptionGateStatus = when {
            component != DexcomReceiverComponent.ENABLED -> ReceptionGateStatus(ReceptionGate.RECEIVER_DISABLED, component.code)
            !nextHoldsPermission -> ReceptionGateStatus(ReceptionGate.NEXT_PERMISSION_MISSING, null)
            block != null -> ReceptionGateStatus(ReceptionGate.DURABLE_BLOCK, block.code)
            decision is PermissionGate.Closed -> when {
                decision.cause == GateCause.NEXT_PERMISSION_MISSING ->
                    ReceptionGateStatus(ReceptionGate.NEXT_PERMISSION_MISSING, null)
                decision.cause.durable -> ReceptionGateStatus(ReceptionGate.DURABLE_BLOCK, decision.cause.code)
                else -> ReceptionGateStatus(ReceptionGate.POLICY_PENDING, decision.cause.code)
            }
            else -> ReceptionGateStatus(ReceptionGate.OPEN, null)
        }
    }
}

/** What one read of the log gives Inicio and Bolo: the latest reading and the chart window, at the same instant. */
internal data class DexcomScreenRead(val latest: LatestReadingPresentation, val chart: GlucoseChartPresentation)

/**
 * Production reader of the latest reading and of the chart window for Inicio and Bolo (ADR 0023, plan steps 5 and 6).
 * Read-only: an absent log is empty without creating the file, an existing one is checked on a read-only connection
 * first. During instrumentation the app's own log is never touched (DexcomStorageGuard): the read reports the denial
 * instead. The gate is established once and applies to both: a closed gate shows neither a value nor a chart (C6).
 */
internal fun readDexcomScreen(
    context: Context,
    nowEpochMs: Long,
    name: String = SqliteDexcomObservationStore.DATABASE_NAME,
    /** Span of the chart: Inicio and Predicción use [PresentGlucoseChart.WINDOW_MS], Basal its 24 h (ADR 0046). */
    windowMs: Long = PresentGlucoseChart.WINDOW_MS,
): DexcomScreenRead {
    fun unreadable(detail: String) = DexcomScreenRead(
        LatestReadingPresentation.NoReading(NoReadingCause.LOG_UNREADABLE, detail),
        GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, detail))
    val from = PresentGlucoseChart.fromSeconds(nowEpochMs, windowMs)
    val to = PresentGlucoseChart.toSeconds(nowEpochMs)
    val emptyLatest = ObservationLatestRead.Loaded(ObservationLatest(null, emptyList()))
    val emptyWindow = ObservationWindowRead.Loaded(ObservationWindow(from, to, emptyList()))
    fun present(status: ReceptionGateStatus, latest: ObservationLatestRead, window: ObservationWindowRead) = DexcomScreenRead(
        PresentLatestDexcomReading.present(status.gate, status.detail, latest, nowEpochMs),
        PresentGlucoseChart.present(status.gate, status.detail, window, nowEpochMs, windowMs))
    val app = context.applicationContext
    val component = DexcomReceiverStatus.read(app).component
    val holdsPermission = nextHoldsDexcomPermission(app)
    if (component != DexcomReceiverComponent.ENABLED || !holdsPermission) {
        return present(ReceptionGateStatus.of(component, holdsPermission, null,
            PermissionGate.Closed(GateCause.VISIBILITY_UNPROVEN)), emptyLatest, emptyWindow)
    }
    try {
        DexcomStorageGuard.checkDatabase(app, name)
    } catch (_: IllegalStateException) {
        return unreadable(DexcomStorageGuard.REAL_DATABASE_DENIED)
    }
    val exists = app.getDatabasePath(name).exists()
    val store = if (exists) SqliteDexcomObservationStore(app, name, ObservationIds { error("dexcom_log.read_only") },
        AndroidTransmitterHasher) else null
    return try {
        val block = try {
            store?.activeBlockOfExisting(DexcomApprovedPermissionSet.POLICY_VERSION)
        } catch (_: Exception) {
            return unreadable(GateCause.BLOCK_STORAGE_FAILED.code)
        }
        val decision = DexcomPermissionSetPolicy.evaluate(AndroidHolderSnapshotSource(app)())
        val status = ReceptionGateStatus.of(component, true, block, decision)
        // A closed gate reads nothing from the log.
        if (status.gate != ReceptionGate.OPEN) return present(status, emptyLatest, emptyWindow)
        present(status, store?.latestOfExisting() ?: emptyLatest, store?.windowOfExisting(from, to) ?: emptyWindow)
    } finally {
        store?.close()
    }
}
