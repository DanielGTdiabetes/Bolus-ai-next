package org.bolusai.engine.autosens

import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.candidate.SegmentValue
import org.bolusai.engine.iob.InsulinAction
import org.bolusai.engine.iob.InsulinCurve

internal const val FINGERPRINT: String = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
internal const val NOW: Long = 1_768_910_400_000L // 2026-01-20T12:00:00Z
internal const val HOUR: Long = 3_600_000L

internal fun quantity(value: Double): Quantity =
    Quantity(if (value == kotlin.math.floor(value)) value.toLong().toString() else value.toString())

internal fun action(curve: InsulinCurve = InsulinCurve.WALSH, dia: String = "4", peak: Input<Int> = Input.Provided(75),
                    confirmed: Boolean = true) = InsulinAction(1, FINGERPRINT, confirmed, curve, Quantity(dia), peak)

internal fun utcMinute(epochMs: Long): Int = (((epochMs / 60_000L) % 1440 + 1440) % 1440).toInt()

/** Legacy meal slots by start hour as profile segments: breakfast, lunch, and dinner for the rest of the day. */
internal fun slotSegments(breakfastHour: Int, lunchHour: Int, dinnerHour: Int, values: List<Double>): List<SegmentValue> {
    val (breakfast, lunch, dinner) = values
    return listOf(
        Triple(0, breakfastHour * 60, dinner), Triple(breakfastHour * 60, lunchHour * 60, breakfast),
        Triple(lunchHour * 60, dinnerHour * 60, lunch), Triple(dinnerHour * 60, 1440, dinner),
    ).filter { it.first < it.second }.map { (from, to, v) -> SegmentValue(from, to, Input.Provided(quantity(v))) }
}

internal fun allDay(value: Double?): List<SegmentValue> =
    listOf(SegmentValue(0, 1440, if (value == null) Input.Unavailable("profile.sensitivity.not_configured")
    else Input.Provided(quantity(value))))
