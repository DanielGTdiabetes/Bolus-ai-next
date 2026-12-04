package org.bolusai.dexcomg7

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/** Synthetic data only. No real glucose value or transmitter identifier. */
class GlucoseChartPresentationTest {
    private val permissionSet = ApprovedPermissionSet("adr0023-i2b-2026-11-28", "c".repeat(64))
    private val tx = TransmitterFingerprint("ab12cd34" + "0".repeat(56))
    private val otherTx = TransmitterFingerprint("ef56ab78" + "0".repeat(56))

    /** 04:00:00 after the epoch; the window starts at 01:00:00. */
    private val now = 14_400_000L
    private val from = 3_600L
    private val to = 14_400L

    /** Received three seconds after its measurement unless stated. */
    private fun measured(id: String, atSeconds: Long, value: Int = 120, conflictOf: String? = null,
                         transmitter: TransmitterFingerprint = tx, receivedAtEpochMs: Long = atSeconds * 1000L + 3_000L) =
        MeasuredReading(StoredReading(id, "m-$id", 0, transmitter, atSeconds, value, "SYNTHETIC_TREND", 7L, conflictOf),
            receivedAtEpochMs)

    private fun present(vararg readings: MeasuredReading, gate: ReceptionGate = ReceptionGate.OPEN) =
        PresentGlucoseChart.present(gate, null,
            ObservationWindowRead.Loaded(ObservationWindow(from, to, readings.toList())), now)

    private fun series(vararg readings: MeasuredReading) = assertIs<GlucoseChartPresentation.Series>(present(*readings))

    @Test fun theWindowIsThreeHoursEndingNowInWholeSeconds() {
        assertEquals(10_800_000L, PresentGlucoseChart.WINDOW_MS)
        assertEquals(from, PresentGlucoseChart.fromSeconds(now))
        assertEquals(to, PresentGlucoseChart.toSeconds(now))
        // Never rounded towards the future: 999 ms into a second is still that second.
        assertEquals(to, PresentGlucoseChart.toSeconds(now + 999L))
        val shown = series()
        assertEquals(3_600_000L, shown.fromEpochMs)
        assertEquals(now, shown.toEpochMs)
    }

    /** ADR 0046: the chart of Basal is the same use case over the last 24 hours. */
    @Test fun theBasalWindowIsTwentyFourHoursWithTheSameRules() {
        assertEquals(86_400_000L, PresentGlucoseChart.BASAL_WINDOW_MS)
        val dayNow = 90_000_000L
        val dayFrom = PresentGlucoseChart.fromSeconds(dayNow, PresentGlucoseChart.BASAL_WINDOW_MS)
        assertEquals(3_600L, dayFrom)
        val readings = listOf(measured("first", dayFrom, value = 95), measured("old", dayFrom - 1L),
            measured("late", 89_700L, value = 140), measured("conflict", 89_700L, value = 141))
        val inWindow = readings.filter { it.reading.producerTimestamp >= dayFrom }
        val shown = assertIs<GlucoseChartPresentation.Series>(PresentGlucoseChart.present(ReceptionGate.OPEN, null,
            ObservationWindowRead.Loaded(ObservationWindow(dayFrom, 90_000L, inWindow)), dayNow,
            PresentGlucoseChart.BASAL_WINDOW_MS))
        assertEquals(3_600_000L, shown.fromEpochMs)
        assertEquals(dayNow, shown.toEpochMs)
        // Two readings at one instant are a conflict: neither is drawn, both are counted.
        assertEquals(listOf(GlucoseChartPoint(3_600_000L, 95)), shown.points)
        assertEquals(2, shown.excludedReadings)
        assertEquals(listOf(GlucoseChartGap(3_600_000L, dayNow)), shown.gaps)
        assertFailsWith<IllegalArgumentException> {
            PresentGlucoseChart.present(ReceptionGate.OPEN, null, ObservationWindowRead.Loaded(ObservationWindow(0, 0,
                emptyList())), dayNow, 0L)
        }
    }

    @Test fun pointsAreTheRealReadingsAtTheirMeasurementTimeInMgDlSortedByTime() {
        val shown = series(measured("b", 14_100L, value = 131), measured("a", 13_800L, value = 127),
            measured("edge-first", from, value = 1), measured("edge-last", to, value = 400, receivedAtEpochMs = now))
        assertEquals(listOf(
            GlucoseChartPoint(3_600_000L, 1),
            GlucoseChartPoint(13_800_000L, 127),
            GlucoseChartPoint(14_100_000L, 131),
            GlucoseChartPoint(14_400_000L, 400),
        ), shown.points)
        assertEquals(0, shown.excludedReadings)
    }

    @Test fun gapsAreReportedAndNeverFilled() {
        assertEquals(420_000L, PresentGlucoseChart.GAP_THRESHOLD_MS)
        // Readings every five minutes for the last 20 minutes, with the one at 03:50 missing.
        val shown = series(measured("a", 13_200L), measured("b", 13_500L), measured("d", 14_100L), measured("e", 14_400L,
            receivedAtEpochMs = now))
        assertEquals(listOf(
            GlucoseChartGap(3_600_000L, 13_200_000L),
            GlucoseChartGap(13_500_000L, 14_100_000L),
        ), shown.gaps)
        // No point exists for the missing instant.
        assertEquals(listOf(13_200_000L, 13_500_000L, 14_100_000L, 14_400_000L), shown.points.map { it.measuredAtEpochMs })
        // Exactly the threshold is not a gap; one millisecond more is.
        val atThreshold = series(measured("x", from + 420L), measured("y", to - 420L))
        assertEquals(listOf(GlucoseChartGap(4_020_000L, 13_980_000L)), atThreshold.gaps)
        val pastThreshold = series(measured("x", from + 421L), measured("y", to - 421L))
        assertEquals(3, pastThreshold.gaps.size)
        // The last reading being old is a gap up to now.
        assertEquals(GlucoseChartGap(13_200_000L, now), series(measured("a", 13_200L)).gaps.last())
    }

    @Test fun anEmptyWindowIsOneGapAndNoPoint() {
        val shown = series()
        assertEquals(emptyList(), shown.points)
        assertEquals(listOf(GlucoseChartGap(3_600_000L, now)), shown.gaps)
        assertEquals(0, shown.excludedReadings)
    }

    @Test fun conflictsTiesValuesOutsideTheProducerIntervalAndFutureTimestampsAreCountedNotDrawn() {
        val shown = series(
            measured("ok", 13_800L, value = 127),
            // A conflict: neither the first observation nor the conflicting one is drawn.
            measured("first", 13_500L, value = 120), measured("second", 13_500L, value = 99, conflictOf = "first"),
            // Two transmitters at the same instant.
            measured("one", 13_200L), measured("two", 13_200L, transmitter = otherTx),
            measured("zero", 12_900L, value = 0), measured("high", 12_600L, value = 401),
            // Measured one second after the reception of its own message (C4 a).
            measured("future", 12_300L, receivedAtEpochMs = 12_299_999L),
        )
        assertEquals(listOf(GlucoseChartPoint(13_800_000L, 127)), shown.points)
        assertEquals(7, shown.excludedReadings)
        // The same second as the reception is not future.
        assertEquals(1, series(measured("same", 12_300L, receivedAtEpochMs = 12_300_000L)).points.size)
    }

    @Test fun aClosedGateOrAnUnreadableLogShowsNoChart() {
        mapOf(
            ReceptionGate.RECEIVER_DISABLED to NoReadingCause.RECEIVER_DISABLED,
            ReceptionGate.NEXT_PERMISSION_MISSING to NoReadingCause.NEXT_PERMISSION_MISSING,
            ReceptionGate.POLICY_PENDING to NoReadingCause.POLICY_PENDING,
            ReceptionGate.DURABLE_BLOCK to NoReadingCause.DURABLE_BLOCK,
        ).forEach { (gate, cause) ->
            assertEquals(GlucoseChartPresentation.Unavailable(cause, "detail"), PresentGlucoseChart.present(gate, "detail",
                ObservationWindowRead.Loaded(ObservationWindow(from, to, listOf(measured("a", 13_800L)))), now))
        }
        assertEquals(GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "dexcom_observation.corrupt_storage"),
            PresentGlucoseChart.present(ReceptionGate.OPEN, null,
                ObservationWindowRead.Failed(ObservationFailure.CORRUPT_STORAGE), now))
    }

    @Test fun aWindowReadForAnotherInstantNeverShowsWhatLiesOutsideThisOne() {
        // The log was read for a wider window: only what lies in the three hours before now is drawn or counted.
        val wide = ObservationWindowRead.Loaded(ObservationWindow(0L, 20_000L,
            listOf(measured("before", from - 1L), measured("in", 13_800L), measured("after", to + 1L))))
        val shown = assertIs<GlucoseChartPresentation.Series>(PresentGlucoseChart.present(ReceptionGate.OPEN, null, wide, now))
        assertEquals(listOf(GlucoseChartPoint(13_800_000L, 120)), shown.points)
        assertEquals(0, shown.excludedReadings)
    }

    @Test fun theWindowOfALoadedLogIsItsReadingsByMeasurementTimeWithTheirReception() {
        fun message(id: String, receivedAt: Long) = StoredMessage(id, receivedAt, permissionSet, StoredMessageOutcome.OBSERVED,
            null, 1, 0, 0, 0, emptyList(), emptyList(), 0)
        fun reading(id: String, messageId: String, atSeconds: Long) =
            StoredReading(id, messageId, 0, tx, atSeconds, 120, "SYNTHETIC_TREND", 7L, null)
        val read = ObservationRead.Loaded(listOf(message("m1", 5_000L), message("m2", 9_000L)),
            listOf(reading("late", "m1", 30L), reading("a", "m1", 10L), reading("b", "m2", 20L), reading("c", "m2", 9L)))
        // Inclusive bounds, storage order.
        assertEquals(ObservationWindow(10L, 20L, listOf(
            MeasuredReading(reading("a", "m1", 10L), 5_000L), MeasuredReading(reading("b", "m2", 20L), 9_000L))),
            ObservationWindow.of(read, 10L, 20L))
        assertEquals(ObservationWindow(40L, 50L, emptyList()), ObservationWindow.of(read, 40L, 50L))
        assertFailsWith<IllegalArgumentException> { ObservationWindow(20L, 10L, emptyList()) }
        assertFailsWith<IllegalArgumentException> {
            ObservationWindow(10L, 20L, listOf(MeasuredReading(reading("x", "m1", 21L), 1L)))
        }
    }
}
