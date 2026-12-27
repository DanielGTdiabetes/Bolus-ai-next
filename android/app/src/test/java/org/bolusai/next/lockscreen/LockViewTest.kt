package org.bolusai.next.lockscreen

import org.bolusai.dexcomg7.ApprovedPermissionSet
import org.bolusai.dexcomg7.DexcomReadingValidity
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.engine.alerts.AlertIob
import org.bolusai.next.ui.GlucoseHeading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val MINUTE = 60_000L
internal const val LAST_AT = 1_800_000_000_000L

/** Synthetic readings every five minutes, the last at [LAST_AT]. */
internal fun chart(vararg values: Int): GlucoseChartPresentation.Series {
    val points = values.mapIndexed { i, value -> GlucoseChartPoint(LAST_AT - (values.lastIndex - i) * 5 * MINUTE, value) }
    return GlucoseChartPresentation.Series(LAST_AT - 180 * MINUTE, LAST_AT, points, emptyList(), 0)
}

internal fun reading(value: Int, trend: String = "Flat") = LatestReadingPresentation.Reading(value, LAST_AT, 0L,
    LAST_AT, ApprovedPermissionSet("synthetic", "c".repeat(64)), "ab12cd34", trend)

internal fun view(vararg values: Int, now: Long = LAST_AT + MINUTE, insulin: Double? = null) =
    LockView(reading(values.last()), chart(*values), insulin, "", now)

class LockViewTest {
    @Test fun aCurrentReadingShowsItsNumberItsArrowAndItsAge() {
        val view = view(120, 124, insulin = 1.84)
        assertEquals("124 →", view.headline(hideNumber = false))
        assertEquals("hace 1 min · 1,8 U activas", view.detail(hideNumber = false))
    }

    @Test fun anExpiredReadingIsNeverTheHeadlineNorHasColourOrArrow() {
        val limit = LAST_AT + DexcomReadingValidity.MAX_AGE_MS
        assertTrue(view(60, 60, now = limit).current)
        val old = view(60, 60, now = limit + 1)
        assertFalse(old.current)
        assertNull(old.valueMgDl)
        assertEquals("hace 10 min", old.headline(false))
        assertEquals("sin dato actual · última 60", old.detail(false))
        assertNull(old.heading(60.0))
        assertEquals(listOf(HeadingPiece(0.0, 1.0, null)), old.pieces(old.points[0], old.points[1]))
        assertEquals("hace 1 h 5 min", view(60, now = LAST_AT + 65 * MINUTE).headline(false))
    }

    @Test fun itIsDrawnAgainWhenItsAgeChangesAndWhenItExpires() {
        assertEquals(40_000L, view(100, now = LAST_AT + MINUTE + 20_000).nextChangeMs())
        assertEquals(1L, view(100, now = LAST_AT + DexcomReadingValidity.MAX_AGE_MS).nextChangeMs())
    }

    @Test fun withoutAReadingItSaysWhyAndShowsNoNumber() {
        val none = LockView(LatestReadingPresentation.NoReading(NoReadingCause.LOG_UNREADABLE, null),
            GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, null), null, "la causa", LAST_AT)
        assertEquals("Sin glucosa", none.headline(false))
        assertEquals("la causa", none.detail(false))
        assertTrue(none.points.isEmpty() && none.runs.isEmpty() && !none.endsOnReading)
    }

    @Test fun hidingTheNumberHidesEveryFigureOfGlucoseAndInsulin() {
        val view = view(120, 124, insulin = 1.8)
        assertEquals("→", view.headline(hideNumber = true))
        assertEquals("hace 1 min", view.detail(hideNumber = true))
        assertEquals("sin dato actual", view(124, now = LAST_AT + 30 * MINUTE, insulin = 1.8).detail(true))
        val noArrow = LockView(reading(124, "None"), chart(124), null, "", LAST_AT)
        assertEquals(LockView.CURRENT_HIDDEN, noArrow.headline(true))
    }

    @Test fun anUnknownActiveInsulinIsAbsentAndNeverZero() {
        assertNull(LockView.insulin(null))
        assertNull(LockView.insulin(AlertIob.Unknown("iob.blocked")))
        assertEquals(0.0, LockView.insulin(AlertIob.Known(0.0))!!, 0.0)
        assertEquals("hace 1 min", view(124).detail(false))
        assertEquals("0 U activas", LockView.insulinText(0.0))
        assertEquals("menos de 0,1 U activas", LockView.insulinText(0.04))
        assertEquals("2,3 U activas", LockView.insulinText(2.26))
    }

    @Test fun theColoursAreTheLimitsOfTheAppAndChangeWhereTheLineCrossesThem() {
        val view = view(160, 200)
        val pieces = view.pieces(view.points[0], view.points[1])
        assertEquals(listOf(GlucoseHeading.NEAR_LIMIT, GlucoseHeading.OUT_OF_RANGE), pieces.map { it.heading })
        assertEquals(0.5, pieces[0].to, 1e-9)
        (40..400).forEach { assertEquals(GlucoseHeading.of(it.toDouble()), view.heading(it.toDouble())) }
    }

    @Test fun aGapCutsTheLineAndNothingIsAdded() {
        val points = listOf(0L, 5L, 25L, 30L).map { GlucoseChartPoint(LAST_AT - (30 - it) * MINUTE, 120) }
        val view = LockView(reading(120), GlucoseChartPresentation.Series(LAST_AT - 180 * MINUTE, LAST_AT, points,
            emptyList(), 0), null, "", LAST_AT)
        assertEquals(listOf(0..1, 2..3), view.runs)
        assertEquals(points, view.points)
    }

    @Test fun noValueOfTheSensorLeavesTheStrip() {
        (40..400).forEach { assertTrue("$it", it in view(120, it).scale) }
        assertEquals(50..200, view(120, 124).scale)
        assertEquals(50..400, view(182, 400).scale)
    }

    /** The outer screen of the Pixel 10 Pro Fold without notices, measured on a photo: date down to 0.693, padlock from 0.874. */
    @Test fun itFitsBetweenTheDateAndThePadlock() {
        val height = 2364f
        val density = 390f / 160f
        val top = height * LockPainter.CHART_TOP - (LockPainter.HEADLINE_ABOVE + 0.73f * LockPainter.HEADLINE_SIZE) * density
        assertTrue(top - 0.693f * height >= 12 * density)
        assertTrue(height * LockPainter.CHART_BOTTOM + 2 * LockPainter.DOT_RADIUS * density < 0.874f * height)
    }
}
