package org.bolusai.next.ui

import android.os.Handler
import android.os.Looper
import androidx.lifecycle.ViewModel
import org.bolusai.dexcomg7.ApprovedPermissionSet
import org.bolusai.dexcomg7.AuthenticatedSender
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.DexcomReadingValidity
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.MessageProvenance
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.dexcomg7.ReadingFreshness
import org.bolusai.dexcomg7.WithheldCause
import org.bolusai.next.R
import org.bolusai.next.glucose.dexcom.DexcomScreenRead
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** One line of a composed block: a string resource and its arguments, resolved by the renderer. */
internal data class UiText(val id: Int, val args: List<Any> = emptyList())

/**
 * The "Glucosa actual" card. [value] is the number and is present only for a reading that is current at the instant
 * the view was composed (owner decision of 2026-11-28: up to 10 minutes after its measurement). Otherwise [status]
 * names why there is no current glucose and [detail], when present, says when the last measurement was. [trend] is the
 * sensor arrow of that same current reading (ADR 0090); null without a number or when the reading carries no direction.
 */
internal data class CurrentGlucoseView(val value: UiText?, val status: UiText, val detail: UiText?,
                                       val heading: GlucoseHeading = GlucoseHeading.IN_RANGE,
                                       val trend: org.bolusai.engine.candidate.SensorTrend? = null,
                                       val remaining: Double? = null)

/**
 * What Inicio and Bolo show about the latest Dexcom reading (ADR 0023, C1). [value] is null when no number is shown.
 * [current] feeds the "Glucosa actual" card.
 */
internal data class DexcomReadingView(val value: UiText?, val lines: List<UiText>, val current: CurrentGlucoseView)

/**
 * Pure composition of the presentation (ADR 0023, part II). The number of the technical block appears for every
 * [LatestReadingPresentation.Reading], with its measurement time, its age and whether it is current or expired. The
 * "Glucosa actual" card shows the number only while the reading is current at [nowEpochMs]. By owner decision of
 * 2026-11-28 the screens do not repeat policy notices (provenance of the approved set, clinical status); the real
 * causes of a missing or withheld number stay.
 */
internal object DexcomReadingBlock {
    /** ADR 0080: the colour of a current reading against the alert limits. */
    fun heading(valueMgDl: Int): GlucoseHeading = GlucoseHeading.of(valueMgDl.toDouble())

    private val clock = DateTimeFormatter.ofPattern("HH:mm")

    fun view(presentation: LatestReadingPresentation?, zone: ZoneId, nowEpochMs: Long): DexcomReadingView = when (presentation) {
        null -> DexcomReadingView(null, listOf(UiText(R.string.dexcom_reading_reading)),
            CurrentGlucoseView(null, UiText(R.string.dexcom_reading_reading), null))
        is LatestReadingPresentation.Reading -> {
            val current = presentation.freshnessAt(nowEpochMs) == ReadingFreshness.CURRENT
            // Whole minutes, rounded down. Before the measurement instant no age is stated as negative.
            val minutes = maxOf(0L, nowEpochMs - presentation.measuredAtEpochMs) / 60_000L
            val measured = UiText(R.string.dexcom_reading_measured, listOf(minutes, time(presentation.measuredAtEpochMs, zone)))
            DexcomReadingView(
                UiText(R.string.dexcom_reading_value, listOf(presentation.valueMgDl)),
                listOf(
                    measured,
                    UiText(if (current) R.string.dexcom_reading_current else R.string.dexcom_reading_expired),
                    UiText(R.string.dexcom_reading_withheld_received, listOf(time(presentation.receivedAtEpochMs, zone))),
                    *provenance(presentation.provenance).toTypedArray(),
                    UiText(R.string.dexcom_reading_details, listOf(presentation.transmitterShort, presentation.trendLiteral)),
                ),
                if (current) {
                    CurrentGlucoseView(UiText(R.string.dexcom_reading_value, listOf(presentation.valueMgDl)),
                        UiText(R.string.glucose_current_source), measured, DexcomReadingBlock.heading(presentation.valueMgDl),
                        // ADR 0090: the arrow of this same reading, only while its number is shown.
                        TrendArrows.of(presentation.trendLiteral),
                        // ADR 0102: the share of the approved validity still left, for the ring of Inicio.
                        remaining(nowEpochMs - presentation.measuredAtEpochMs))
                } else {
                    CurrentGlucoseView(null, UiText(R.string.glucose_status_expired), measured)
                },
            )
        }
        is LatestReadingPresentation.Withheld -> DexcomReadingView(null, listOfNotNull(
            UiText(when (presentation.cause) {
                WithheldCause.OUTSIDE_PRODUCER_INTERVAL -> R.string.dexcom_reading_withheld_outside
                WithheldCause.CONFLICT -> R.string.dexcom_reading_withheld_conflict
                WithheldCause.RECEPTION_AFTER_NOW -> R.string.dexcom_reading_withheld_clock
                WithheldCause.FUTURE_TIMESTAMP -> R.string.dexcom_reading_withheld_future
                WithheldCause.INVALID_TIMESTAMP -> R.string.dexcom_reading_withheld_invalid_time
            }),
            UiText(R.string.dexcom_reading_withheld_received, listOf(time(presentation.receivedAtEpochMs, zone))),
            provenance(presentation.provenance).singleOrNull(),
            UiText(R.string.dexcom_reading_code, listOf(presentation.cause.code)),
        ), CurrentGlucoseView(null, UiText(when (presentation.cause) {
            WithheldCause.OUTSIDE_PRODUCER_INTERVAL -> R.string.glucose_status_invalid
            WithheldCause.CONFLICT -> R.string.glucose_status_conflicting
            WithheldCause.RECEPTION_AFTER_NOW, WithheldCause.FUTURE_TIMESTAMP, WithheldCause.INVALID_TIMESTAMP ->
                R.string.glucose_status_clock_anomaly
        }), null))
        is LatestReadingPresentation.NoReading -> DexcomReadingView(null, buildList {
            add(UiText(when (presentation.cause) {
                NoReadingCause.RECEIVER_DISABLED -> R.string.dexcom_reading_receiver_disabled
                NoReadingCause.NEXT_PERMISSION_MISSING -> R.string.dexcom_reading_next_permission_missing
                NoReadingCause.POLICY_PENDING -> R.string.dexcom_reading_policy_pending
                NoReadingCause.DURABLE_BLOCK -> R.string.dexcom_reading_durable_block
                NoReadingCause.NO_READING_RECORDED -> R.string.dexcom_reading_no_reading
                NoReadingCause.LOG_UNREADABLE -> R.string.dexcom_reading_log_unreadable
                NoReadingCause.LAST_MESSAGE_REJECTED -> R.string.dexcom_reading_last_rejected
                NoReadingCause.SELECTION_PENDING_B1 -> R.string.dexcom_reading_selection_pending
            }))
            add(UiText(R.string.dexcom_reading_code, listOf(presentation.cause.code)))
            presentation.detail?.let { add(UiText(R.string.dexcom_reading_code, listOf(it))) }
        }, CurrentGlucoseView(null, UiText(when (presentation.cause) {
            NoReadingCause.NO_READING_RECORDED -> R.string.glucose_status_missing
            NoReadingCause.NEXT_PERMISSION_MISSING -> R.string.glucose_status_permission_denied
            NoReadingCause.RECEIVER_DISABLED, NoReadingCause.POLICY_PENDING, NoReadingCause.DURABLE_BLOCK,
            NoReadingCause.LOG_UNREADABLE -> R.string.glucose_status_source_unavailable
            NoReadingCause.LAST_MESSAGE_REJECTED -> R.string.glucose_status_parse_failed
            NoReadingCause.SELECTION_PENDING_B1 -> R.string.glucose_status_unknown
        }), null))
    }

    /**
     * ADR 0102: what is left of [DexcomReadingValidity.MAX_AGE_MS] after [ageMs], from 1 at the measurement to 0 when
     * the reading expires. Presentation only: whether the reading is current is decided by [ReadingFreshness].
     */
    fun remaining(ageMs: Long): Double =
        1.0 - ageMs.coerceIn(0L, DexcomReadingValidity.MAX_AGE_MS).toDouble() / DexcomReadingValidity.MAX_AGE_MS

    /** The approved permission set is the normal path and adds no line; an authenticated sender names its package. */
    /**
     * What Diagnóstico shows of [view]: its state lines without the number, the measurement time, the trend or the
     * transmitter, which Diagnóstico never shows (ADR 0021, F1).
     */
    fun diagnosticLines(view: DexcomReadingView): List<UiText> =
        view.lines.filter { it.id != R.string.dexcom_reading_measured && it.id != R.string.dexcom_reading_details }

    private fun provenance(provenance: MessageProvenance): List<UiText> = when (provenance) {
        is ApprovedPermissionSet -> emptyList()
        is AuthenticatedSender -> listOf(UiText(R.string.dexcom_reading_provenance_strict, listOf(provenance.packageName)))
    }

    private fun time(epochMs: Long, zone: ZoneId): String = clock.format(Instant.ofEpochMilli(epochMs).atZone(zone))
}

/**
 * Read-only access to the latest reading for Inicio and Bolo and to the chart window of Inicio. Reads run off the
 * main thread with the injected clock; a newer read supersedes an older one. It never writes or keeps state beyond
 * the activity.
 */
internal class DexcomReadingModel(
    /** Reads the latest reading and the chart of the given span (ms) at the given instant. */
    private val reader: (Long, Long) -> DexcomScreenRead,
    private val clock: () -> Long,
) : ViewModel() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val disposed = AtomicBoolean(false)
    private var token = 0

    /** Null while the first read runs. A new read keeps showing nothing older than its own result once it lands. */
    var state: LatestReadingPresentation? = null
        private set

    /** The chart window of the same read as [state]; null while the first read runs. */
    var chart: GlucoseChartPresentation? = null
        private set
    var changed: (() -> Unit)? = null

    /**
     * Span of the chart the next read asks for: 3 h for Inicio and Predicción, 24 h for Basal (ADR 0046). Set by the
     * activity on the main thread before a read; a read keeps the span it started with.
     */
    var windowMs: Long = org.bolusai.dexcomg7.PresentGlucoseChart.WINDOW_MS

    /**
     * ADR 0106: the span of a second window read with [state], for the time in range of Inicio; null on every other
     * screen, where it is not read. Set by the activity on the main thread before a read.
     */
    var dayWindowMs: Long? = null

    /** The readings of [dayWindowMs] of the same read as [state]; null while it runs or when it was not asked for. */
    var day: GlucoseChartPresentation? = null
        private set

    /** Entry and resume: nothing earlier stays on screen while the read runs. */
    fun load() = read(clearFirst = true)

    /**
     * Periodic re-read while the screen stays open, so a new reading appears and an old one stops being shown as
     * current without leaving the screen. The previous state stays until the new one lands; [changed] is always
     * invoked, because the age and the freshness shown depend on the instant even when the reading is the same.
     */
    fun refresh() = read(clearFirst = false)

    private fun read(clearFirst: Boolean) {
        if (disposed.get()) return
        val current = ++token
        if (clearFirst) { state = null; chart = null; day = null }
        val window = windowMs
        val dayWindow = dayWindowMs
        worker.execute {
            val at = clock()
            val nextDay = dayWindow?.let {
                try {
                    reader(at, it).chart
                } catch (_: Exception) {
                    GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "dexcom_presentation.read_failed")
                }
            }
            val next = try {
                reader(at, window)
            } catch (_: Exception) {
                DexcomScreenRead(
                    LatestReadingPresentation.NoReading(NoReadingCause.LOG_UNREADABLE, "dexcom_presentation.read_failed"),
                    GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "dexcom_presentation.read_failed"))
            }
            main.post {
                if (disposed.get() || current != token) return@post
                state = next.latest
                chart = next.chart
                day = nextDay
                changed?.invoke()
            }
        }
    }

    override fun onCleared() {
        disposed.set(true)
        worker.shutdown()
    }

    companion object {
        /** How often an open screen re-reads the log. Technical constant, not a clinical parameter. */
        const val REFRESH_INTERVAL_MS: Long = 30_000L
    }
}
