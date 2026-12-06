package org.bolusai.next.widget

import org.bolusai.dexcomg7.ApprovedPermissionSet
import org.bolusai.dexcomg7.DexcomReadingValidity
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.dexcomg7.WithheldCause
import org.bolusai.next.R
import org.bolusai.next.ui.DexcomReadingBlock
import org.bolusai.next.ui.GlucoseHeading
import org.bolusai.next.ui.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId

/** ADR 0083: what the home-screen widget shows, at explicit instants. Synthetic values only. */
class GlucoseWidgetBlockTest {
    private val utc = ZoneId.of("UTC")
    private val set = ApprovedPermissionSet("adr0023-i2b-2026-10-12", "c".repeat(64))

    /** Measured at 01:00:00 UTC, received three seconds later. */
    private val measuredAt = 3_600_000L
    private val reading = LatestReadingPresentation.Reading(123, measuredAt, 3_000L, measuredAt + 3_000L, set, "ab12cd34",
        "SYNTHETIC_TREND")

    private fun measured(minutes: Long) = UiText(R.string.dexcom_reading_measured, listOf(minutes, "01:00"))
    private fun updated(clock: String) = UiText(R.string.widget_updated, listOf(clock))

    @Test fun aCurrentReadingShowsItsNumberUnitAgeAndClockTime() {
        val now = measuredAt + 3 * 60_000L + 20_000L
        val view = GlucoseWidgetBlock.view(reading, utc, now)
        assertEquals(UiText(R.string.dexcom_reading_value, listOf(123)), view.value)
        assertEquals(UiText(R.string.glucose_current_source), view.status)
        assertEquals(measured(3L), view.measured)
        assertEquals(updated("01:03"), view.updated)
        assertEquals(GlucoseHeading.IN_RANGE, view.heading)
        assertEquals(measuredAt + DexcomReadingValidity.MAX_AGE_MS + 1L, view.expiresAtEpochMs)
        // Next redraw one minute later: well before the expiry.
        assertEquals(now + GlucoseWidgetBlock.REFRESH_INTERVAL_MS, GlucoseWidgetBlock.nextRefreshAt(view, now))
    }

    @Test fun aboutToExpireItIsStillCurrentAndTheNextRedrawIsTheExpiry() {
        // Exactly 10 minutes after the measurement it is still current (ADR 0023, C5).
        val atLimit = measuredAt + DexcomReadingValidity.MAX_AGE_MS
        val view = GlucoseWidgetBlock.view(reading, utc, atLimit)
        assertEquals(UiText(R.string.dexcom_reading_value, listOf(123)), view.value)
        assertEquals(measured(10L), view.measured)
        assertEquals(atLimit + 1L, GlucoseWidgetBlock.nextRefreshAt(view, atLimit))
        // Thirty seconds before the expiry the redraw is the expiry, not a minute later.
        val before = atLimit - 30_000L
        assertEquals(atLimit + 1L, GlucoseWidgetBlock.nextRefreshAt(GlucoseWidgetBlock.view(reading, utc, before), before))
    }

    @Test fun anExpiredReadingSaysSoWithItsAgeAndShowsNoNumber() {
        val now = measuredAt + DexcomReadingValidity.MAX_AGE_MS + 1L
        val view = GlucoseWidgetBlock.view(reading, utc, now)
        assertNull(view.value)
        assertEquals(UiText(R.string.glucose_status_expired), view.status)
        assertEquals(measured(10L), view.measured)
        assertEquals(GlucoseHeading.IN_RANGE, view.heading)
        assertNull(view.expiresAtEpochMs)
        assertEquals(now + GlucoseWidgetBlock.REFRESH_INTERVAL_MS, GlucoseWidgetBlock.nextRefreshAt(view, now))
        // Much later the age keeps counting from the same measurement.
        val late = GlucoseWidgetBlock.view(reading, utc, measuredAt + 95 * 60_000L)
        assertEquals(UiText(R.string.dexcom_reading_measured, listOf(95L, "01:00")), late.measured)
        assertEquals(updated("02:35"), late.updated)
        // A low expired reading has no colour, as on Inicio: nothing old looks current.
        assertEquals(GlucoseHeading.IN_RANGE, GlucoseWidgetBlock.view(reading.copy(valueMgDl = 50), utc, now).heading)
    }

    @Test fun withoutAnyReadingItSaysSoAndShowsNoNumberNorAge() {
        val view = GlucoseWidgetBlock.view(LatestReadingPresentation.NoReading(NoReadingCause.NO_READING_RECORDED, null),
            utc, measuredAt)
        assertNull(view.value)
        assertEquals(UiText(R.string.glucose_status_missing), view.status)
        assertNull(view.measured)
        assertNull(view.expiresAtEpochMs)
        assertEquals(updated("01:00"), view.updated)
    }

    @Test fun anUnavailableSourceNamesItsCause() {
        mapOf(
            NoReadingCause.RECEIVER_DISABLED to R.string.glucose_status_source_unavailable,
            NoReadingCause.POLICY_PENDING to R.string.glucose_status_source_unavailable,
            NoReadingCause.DURABLE_BLOCK to R.string.glucose_status_source_unavailable,
            NoReadingCause.LOG_UNREADABLE to R.string.glucose_status_source_unavailable,
            NoReadingCause.NEXT_PERMISSION_MISSING to R.string.glucose_status_permission_denied,
            NoReadingCause.LAST_MESSAGE_REJECTED to R.string.glucose_status_parse_failed,
            NoReadingCause.SELECTION_PENDING_B1 to R.string.glucose_status_unknown,
        ).forEach { (cause, text) ->
            val view = GlucoseWidgetBlock.view(LatestReadingPresentation.NoReading(cause, "detail"), utc, measuredAt)
            assertNull(cause.code, view.value)
            assertEquals(cause.code, UiText(text), view.status)
            assertNull(cause.code, view.measured)
        }
    }

    @Test fun aReadingWithAFutureOrAnomalousTimeShowsNoNumberAndNamesTheClock() {
        listOf(WithheldCause.FUTURE_TIMESTAMP, WithheldCause.RECEPTION_AFTER_NOW, WithheldCause.INVALID_TIMESTAMP).forEach {
            val view = GlucoseWidgetBlock.view(LatestReadingPresentation.Withheld(it, measuredAt, set), utc, measuredAt)
            assertNull(it.code, view.value)
            assertEquals(it.code, UiText(R.string.glucose_status_clock_anomaly), view.status)
            assertNull(it.code, view.measured)
            assertNull(it.code, view.expiresAtEpochMs)
        }
        // A conflict and a value outside the producer's interval name their own cause.
        assertEquals(UiText(R.string.glucose_status_conflicting), GlucoseWidgetBlock.view(
            LatestReadingPresentation.Withheld(WithheldCause.CONFLICT, measuredAt, set), utc, measuredAt).status)
        assertEquals(UiText(R.string.glucose_status_invalid), GlucoseWidgetBlock.view(
            LatestReadingPresentation.Withheld(WithheldCause.OUTSIDE_PRODUCER_INTERVAL, measuredAt, set), utc, measuredAt).status)
        // Composed before its measurement instant, a stored reading is never current and states no negative age.
        val early = GlucoseWidgetBlock.view(reading, utc, measuredAt - 60_000L)
        assertNull(early.value)
        assertEquals(UiText(R.string.glucose_status_expired), early.status)
        assertEquals(measured(0L), early.measured)
    }

    @Test fun itIsInicioCardWithTheSameColour() {
        val now = measuredAt + 60_000L
        mapOf(69 to GlucoseHeading.OUT_OF_RANGE, 70 to GlucoseHeading.NEAR_LIMIT, 120 to GlucoseHeading.IN_RANGE,
            179 to GlucoseHeading.NEAR_LIMIT, 180 to GlucoseHeading.OUT_OF_RANGE).forEach { (value, heading) ->
            val shown = reading.copy(valueMgDl = value)
            val card = DexcomReadingBlock.view(shown, utc, now).current
            val widget = GlucoseWidgetBlock.view(shown, utc, now)
            assertEquals("$value mg/dL", heading, widget.heading)
            assertEquals(card.value, widget.value)
            assertEquals(card.status, widget.status)
            assertEquals(card.detail, widget.measured)
            assertEquals(card.heading, widget.heading)
        }
    }

    @Test fun theClockTimesFollowTheGivenZone() {
        val madrid = ZoneId.of("Europe/Madrid")
        val view = GlucoseWidgetBlock.view(reading, madrid, measuredAt + 120_000L)
        // 01:00 UTC on 1970-01-01 is 02:00 in Madrid (CET).
        assertEquals(UiText(R.string.dexcom_reading_measured, listOf(2L, "02:00")), view.measured)
        assertEquals(updated("02:02"), view.updated)
    }
}
