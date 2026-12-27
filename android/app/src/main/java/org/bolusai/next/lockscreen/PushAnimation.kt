package org.bolusai.next.lockscreen

import org.bolusai.dexcomg7.GlucoseChartPoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The new readings arriving at the line: the dot rises, hits the end of the line at [from] and pushes it to the last
 * reading, and a wave runs back along the line and dies. Pure timing, without Android (ADR 0132).
 */
internal class PushAnimation(private val from: GlucoseChartPoint, private val last: GlucoseChartPoint) {

    /** Faster when the glucose changes faster. */
    val riseMs: Long = run {
        val minutes = (last.measuredAtEpochMs - from.measuredAtEpochMs) / 60_000.0
        val perMinute = abs(last.valueMgDl - from.valueMgDl) / minutes
        (SLOW_RISE_MS - perMinute * FASTER_PER_UNIT_MS).toLong().coerceIn(FAST_RISE_MS, SLOW_RISE_MS)
    }

    fun rising(elapsedMs: Long): Boolean = elapsedMs < riseMs

    /** 0 at the bottom, 1 on the end of the line; it arrives accelerating. */
    fun rise(elapsedMs: Long): Double {
        val t = (elapsedMs.toDouble() / riseMs).coerceIn(0.0, 1.0)
        return t * t * (1.6 - 0.6 * t)
    }

    /** How far along the time from [from] to the last reading the end of the line has been pushed. */
    fun tipAtMs(elapsedMs: Long): Long {
        return from.measuredAtEpochMs + ((last.measuredAtEpochMs - from.measuredAtEpochMs) * pushed(elapsedMs)).toLong()
    }

    /** 0 until the hit, 1 once the end of the line is on the last reading. The figures count with it. */
    fun pushed(elapsedMs: Long): Double {
        val t = ((elapsedMs - riseMs).toDouble() / PUSH_MS).coerceIn(0.0, 1.0)
        return 1 - (1 - t) * (1 - t) * (1 - t)
    }

    /** The figure on its way from the last seen value to the new one: a visual effect, never a reading. */
    fun countedMgDl(elapsedMs: Long): Int = from.valueMgDl + ((last.valueMgDl - from.valueMgDl) * pushed(elapsedMs)).roundToInt()

    /**
     * Displacement of the line, -1..1, at [distance] from its end (0 the end, 1 the whole width). It is zero before the
     * hit, ahead of the wave, on the dot and at the end of the animation.
     */
    fun wave(elapsedMs: Long, distance: Double): Double {
        val t = (elapsedMs - riseMs).toDouble() / (TOTAL_MS - riseMs)
        if (t <= 0.0 || t >= 1.0) return 0.0
        val behind = t * WAVE_SPEED - distance
        if (behind <= 0.0) return 0.0
        val held = (distance / HELD_BY_DOT).coerceAtMost(1.0)
        return held * sin(2 * PI * behind / WAVE_LENGTH) * exp(-WAVE_DAMPING * behind) * (1 - t) * (1 - t)
    }

    companion object {
        const val TOTAL_MS = 1_700L
        const val PUSH_MS = 380L
        const val SLOW_RISE_MS = 760L
        const val FAST_RISE_MS = 340L
        private const val FASTER_PER_UNIT_MS = 120.0
        /** The dot holds the end of the line: the wave grows over this stretch behind it. */
        private const val HELD_BY_DOT = 0.12
        private const val WAVE_SPEED = 1.7
        private const val WAVE_LENGTH = 0.22
        private const val WAVE_DAMPING = 3.0

        /**
         * The animation for the readings of [view] after [seenAtMs], or null when there is nothing new, nothing to push
         * or no current reading. Without a [seenAtMs], after Next starts, only the last reading is new.
         */
        fun of(view: LockView, seenAtMs: Long?): PushAnimation? {
            if (!view.endsOnReading) return null
            val last = view.points.last()
            val before = view.points.dropLast(1)
            if (seenAtMs == null) return before.lastOrNull()?.let { PushAnimation(it, last) }
            if (last.measuredAtEpochMs <= seenAtMs) return null
            val from = before.lastOrNull { it.measuredAtEpochMs <= seenAtMs } ?: before.firstOrNull() ?: return null
            return PushAnimation(from, last)
        }
    }
}
