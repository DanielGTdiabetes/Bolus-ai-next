package org.bolusai.dexcomg7

/** A stored reading with the reception instant of the message that stored it. */
public data class MeasuredReading(val reading: StoredReading, val receivedAtEpochMs: Long)

/**
 * The stored readings whose measurement time (producer timestamp, B1 approved 2026-11-28) lies in
 * [fromSeconds]..[toSeconds], both inclusive, in storage order. Nothing is filtered here: conflicts and values outside
 * the producer interval are still present, so that [PresentGlucoseChart] decides and counts what it leaves out.
 */
public data class ObservationWindow(val fromSeconds: Long, val toSeconds: Long, val readings: List<MeasuredReading>) {
    init {
        require(fromSeconds <= toSeconds) { "dexcom_observation.window_reversed" }
        require(readings.all { it.reading.producerTimestamp in fromSeconds..toSeconds }) {
            "dexcom_observation.reading_outside_window"
        }
    }

    public companion object {
        /** Reference definition over a loaded log. */
        public fun of(read: ObservationRead.Loaded, fromSeconds: Long, toSeconds: Long): ObservationWindow {
            val receptions = read.messages.associate { it.messageId to it.receivedAtEpochMs }
            return ObservationWindow(fromSeconds, toSeconds, read.readings
                .filter { it.producerTimestamp in fromSeconds..toSeconds }
                .map { MeasuredReading(it, receptions.getValue(it.messageId)) })
        }
    }
}

public sealed interface ObservationWindowRead {
    public data class Loaded(val window: ObservationWindow) : ObservationWindowRead

    public data class Failed(val reason: ObservationFailure) : ObservationWindowRead
}

/** One real reading of the chart: its measurement time and the producer value in mg/dL, never converted. */
public data class GlucoseChartPoint(val measuredAtEpochMs: Long, val valueMgDl: Int)

/** A stretch of the window without a shown reading, longer than [PresentGlucoseChart.GAP_THRESHOLD_MS]. */
public data class GlucoseChartGap(val fromEpochMs: Long, val toEpochMs: Long)

/** What the chart of Inicio may show: only readings that were received and stored, never a predicted or filled value. */
public sealed interface GlucoseChartPresentation {
    /** No chart, for the same causes that leave "Glucosa actual" without a value (closed gate, unreadable log). */
    public data class Unavailable(val cause: NoReadingCause, val detail: String?) : GlucoseChartPresentation

    public data class Series(
        val fromEpochMs: Long,
        val toEpochMs: Long,
        /** By measurement time, ascending; one per instant. */
        val points: List<GlucoseChartPoint>,
        /** Ascending, inside the window. Empty stretches are reported, never filled. */
        val gaps: List<GlucoseChartGap>,
        /** Stored readings of the window that are not drawn: see [PresentGlucoseChart]. */
        val excludedReadings: Int,
    ) : GlucoseChartPresentation
}

/**
 * Pure use case of the glucose chart of Inicio. It draws nothing the sensor did not send: no interpolation, no trend,
 * no prediction and no unit conversion. A stored reading is left out, and counted, when its instant has more than one
 * stored reading (a conflict, ADR 0020 E2, or two transmitters), when its value is outside the producer interval
 * (B4 b) or when its measurement time is later than the reception of its own message (C4 a). A closed gate shows no
 * chart, as it shows no value (C6).
 */
public object PresentGlucoseChart {
    /** Span of the chart. Technical presentation constant, not a clinical parameter. */
    public const val WINDOW_MS: Long = 3L * 60L * 60L * 1000L

    /**
     * Span of the chart of Basal (ADR 0046): bolus_ai's `BasalGlucoseChart` asks for 288 readings, «Last 24h».
     * Technical presentation constant, not a clinical parameter.
     */
    public const val BASAL_WINDOW_MS: Long = 24L * 60L * 60L * 1000L

    /**
     * Longer than this without a shown reading is reported as a gap. Technical presentation constant: the sensor was
     * observed to send a reading every five minutes, so a single missing reading already makes a gap.
     */
    public const val GAP_THRESHOLD_MS: Long = 7L * 60L * 1000L

    /** First whole second of the window of [windowMs] that ends at [nowEpochMs]. */
    public fun fromSeconds(nowEpochMs: Long, windowMs: Long = WINDOW_MS): Long = floorSeconds(nowEpochMs - windowMs)

    /** Last whole second of the window that ends at [nowEpochMs]: nothing measured after now is read. */
    public fun toSeconds(nowEpochMs: Long): Long = floorSeconds(nowEpochMs)

    public fun present(
        gate: ReceptionGate,
        gateDetail: String?,
        log: ObservationWindowRead,
        nowEpochMs: Long,
        windowMs: Long = WINDOW_MS,
    ): GlucoseChartPresentation {
        require(windowMs > 0) { "glucose_chart.window_not_positive" }
        gate.closedCause()?.let { return GlucoseChartPresentation.Unavailable(it, gateDetail) }
        val window = when (log) {
            is ObservationWindowRead.Failed ->
                return GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, log.reason.code)
            is ObservationWindowRead.Loaded -> log.window
        }
        val from = fromSeconds(nowEpochMs, windowMs)
        val to = toSeconds(nowEpochMs)
        val inWindow = window.readings.filter { it.reading.producerTimestamp in from..to }
        val perInstant = inWindow.groupingBy { it.reading.producerTimestamp }.eachCount()
        val points = inWindow.filter {
            perInstant.getValue(it.reading.producerTimestamp) == 1 &&
                it.reading.conflictOf == null &&
                it.reading.producerGlucoseValue in
                PresentLatestDexcomReading.PRODUCER_INTERVAL_MIN..PresentLatestDexcomReading.PRODUCER_INTERVAL_MAX &&
                it.reading.producerTimestamp <= floorSeconds(it.receivedAtEpochMs)
        }.map { GlucoseChartPoint(it.reading.producerTimestamp * 1000L, it.reading.producerGlucoseValue) }
            .sortedBy { it.measuredAtEpochMs }
        val fromMs = nowEpochMs - windowMs
        val edges = listOf(fromMs) + points.map { it.measuredAtEpochMs } + nowEpochMs
        val gaps = edges.zipWithNext()
            .filter { (start, end) -> end - start > GAP_THRESHOLD_MS }
            .map { (start, end) -> GlucoseChartGap(start, end) }
        return GlucoseChartPresentation.Series(fromMs, nowEpochMs, points, gaps, inWindow.size - points.size)
    }
}
