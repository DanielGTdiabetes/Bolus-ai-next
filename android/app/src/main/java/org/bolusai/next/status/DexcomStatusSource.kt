package org.bolusai.next.status

import android.content.Context
import org.bolusai.dexcomg7.ObservationSummaryRead
import org.bolusai.next.glucose.dexcom.nextHoldsDexcomPermission
import org.bolusai.next.glucose.dexcom.storage.DexcomObservationSchema
import org.bolusai.next.glucose.dexcom.storage.SqliteDexcomObservationStore
import org.bolusai.next.glucose.dexcom.storage.readDexcomObservationLog
import org.bolusai.status.DexcomLogFacts
import org.bolusai.status.DexcomStatus
import org.bolusai.status.LocalClockText
import org.bolusai.status.StatusGroup
import org.bolusai.status.StatusItem
import org.bolusai.status.StatusProvider
import org.bolusai.status.StatusTimes
import org.bolusai.status.StoreKind
import org.bolusai.status.StoreSpec

/**
 * Dexcom in «Estado» (ADR 0065): the summary Diagnóstico already reads (ADR 0021, counts and instants, never a glucose
 * value) and whether Next holds the producer's permission (ADR 0023). The only status file that names the Dexcom log.
 */
internal class DexcomStatusSource(
    private val read: () -> DexcomLogFacts,
    private val permission: () -> Boolean?,
    private val clock: LocalClockText,
) : StatusProvider {
    override val id = DexcomStatus.ID
    override val group = StatusGroup.SOURCES
    override val title = DexcomStatus.TITLE

    override fun items(nowEpochMs: Long): List<StatusItem> =
        listOf(DexcomStatus.item(read(), permission(), StatusTimes(nowEpochMs, clock)))

    companion object {
        val STORE = StoreSpec(SqliteDexcomObservationStore.DATABASE_NAME, "Lecturas de Dexcom", DexcomObservationSchema.V2,
            StoreKind.CLINICAL)
        const val UNAVAILABLE_IN_INSTRUMENTATION = "status.dexcom.unavailable_in_instrumentation"

        fun facts(read: ObservationSummaryRead): DexcomLogFacts = when (read) {
            is ObservationSummaryRead.Failed -> DexcomLogFacts.Unreadable(read.reason.code)
            is ObservationSummaryRead.Loaded -> with(read.summary) {
                DexcomLogFacts.Read(messages, storedReadings, unreadable, rejectedByCode, lastReceivedAtEpochMs)
            }
        }

        /**
         * The production source, through the guarded read-only summary of Diagnóstico. [injected] is the test seam of
         * Diagnóstico; without it, during instrumentation nothing is read and the item says so.
         */
        fun of(context: Context, injected: (() -> ObservationSummaryRead)?, clock: LocalClockText): DexcomStatusSource {
            val app = context.applicationContext
            val permission = { nextHoldsDexcomPermission(app) }
            return when {
                injected != null -> DexcomStatusSource({ facts(injected()) }, permission, clock)
                LocalStatusGuard.active ->
                    DexcomStatusSource({ DexcomLogFacts.Unreadable(UNAVAILABLE_IN_INSTRUMENTATION) }, { null }, clock)
                else -> DexcomStatusSource({ facts(readDexcomObservationLog(app)) }, permission, clock)
            }
        }
    }
}
