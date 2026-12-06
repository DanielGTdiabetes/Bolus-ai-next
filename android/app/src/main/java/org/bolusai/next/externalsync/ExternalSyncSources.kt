package org.bolusai.next.externalsync

import android.content.Context
import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalLogRead
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.externalsync.BasalEntriesRead
import org.bolusai.externalsync.BasalEntry
import org.bolusai.externalsync.ExternalSyncLimits
import org.bolusai.externalsync.GlucoseRead
import org.bolusai.externalsync.GlucoseReading
import org.bolusai.externalsync.GlucoseUpload
import org.bolusai.externalsync.SyncSources
import org.bolusai.next.MainActivity
import org.bolusai.next.glucose.dexcom.readDexcomScreen
import org.bolusai.next.ui.TrendArrows

/** The stored readings of the outbox's window and the direction of the latest one, when it has one. */
internal data class SyncReadings(val glucose: GlucoseRead, val latestAtEpochMs: Long?, val latestTrendName: String?) {
    /** Nightscout's `direction` of [reading]: only the latest reading carries the sensor's arrow; any other has none. */
    fun directionOf(reading: GlucoseReading): String? =
        if (reading.measuredAtEpochMs == latestAtEpochMs) GlucoseUpload.direction(latestTrendName) else null
}

/**
 * Reads what the outbox needs, each from its own store and never written: the dose ledger, the meal log, the dual
 * plans, the basal log (translated here into the module's neutral [BasalEntry], ADR 0046) and the Dexcom readings as
 * the chart presents them (the gate, the units and the producer's own instants are those of Inicio, ADR 0023).
 */
internal object ExternalSyncSources {
    /** Window of readings: the 48 h of the Dexcom notes and of the glucose backfill, plus the 15 min of a match. */
    val READINGS_WINDOW_MS = maxOf(ExternalSyncLimits.DEXCOM_LOOKBACK_MS, GlucoseUpload.BACKFILL_MS) +
        ExternalSyncLimits.DEXCOM_GLUCOSE_WINDOW_MS

    fun read(context: Context, nowEpochMs: Long): Pair<SyncSources, SyncReadings> {
        val app = context.applicationContext
        val doses = MainActivity.doseLedger(app).use { it.read() }
        val meals = MainActivity.mealLogStore(app).use { it.read() }
        val plans = MainActivity.dualPlanStore(app).use { it.read() }
        val basal = basal(MainActivity.basalLog(app).use { it.read() })
        val readings = readings(app, nowEpochMs)
        return SyncSources(doses, meals, plans, basal, readings.glucose) to readings
    }

    fun basal(read: BasalLogRead): BasalEntriesRead = when (read) {
        is BasalLogRead.Failed -> BasalEntriesRead.Failed(read.code)
        is BasalLogRead.Available -> BasalEntriesRead.Available(read.state.doses.map(::entry), read.state.voided.map(::entry),
            read.state.replaced.map(::entry))
    }

    private fun entry(dose: BasalEvent.Dose) = BasalEntry(dose.eventId, dose.unitsText, dose.takenAtEpochMs, dose.replacesEventId)

    /** Seam for tests: (now, window) → what the chart and the latest reading present. */
    @Volatile var reader: ((Long, Long) -> Pair<LatestReadingPresentation, GlucoseChartPresentation>)? = null

    fun readings(context: Context, nowEpochMs: Long): SyncReadings {
        val (latest, chart) = reader?.invoke(nowEpochMs, READINGS_WINDOW_MS)
            ?: readDexcomScreen(context, nowEpochMs, windowMs = READINGS_WINDOW_MS).let { it.latest to it.chart }
        return present(latest, chart)
    }

    fun present(latest: LatestReadingPresentation, chart: GlucoseChartPresentation): SyncReadings {
        val glucose = when (chart) {
            is GlucoseChartPresentation.Unavailable -> GlucoseRead.Unavailable(chart.cause.code)
            is GlucoseChartPresentation.Series -> GlucoseRead.Available(chart.points.map { GlucoseReading(it.measuredAtEpochMs, it.valueMgDl) })
        }
        val reading = latest as? LatestReadingPresentation.Reading
        return SyncReadings(glucose, reading?.measuredAtEpochMs, reading?.let { TrendArrows.of(it.trendLiteral)?.name })
    }
}
