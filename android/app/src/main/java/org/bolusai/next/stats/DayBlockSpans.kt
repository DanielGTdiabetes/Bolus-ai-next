package org.bolusai.next.stats

import org.bolusai.dexcomg7.GlucoseDayBlock
import org.bolusai.dexcomg7.GlucoseDayBlockSpan
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The stretches of a period inside each block of the local day (ADR 0119), for `ComputeGlucoseStatsDetail`. The hours
 * are those of the clock in [ZoneId], so on a day with a clock change the block of the change lasts one hour less or
 * more. The result always covers the whole period, in order and without holes.
 */
internal object DayBlockSpans {
    fun of(fromEpochMs: Long, toEpochMs: Long, zone: ZoneId): List<GlucoseDayBlockSpan> = buildList {
        var reached = fromEpochMs
        var date = Instant.ofEpochMilli(fromEpochMs).atZone(zone).toLocalDate()
        while (reached < toEpochMs) {
            GlucoseDayBlock.entries.forEach { block ->
                val end = minOf(at(date, block.toHour, zone), toEpochMs)
                if (end > reached) {
                    add(GlucoseDayBlockSpan(block, reached, end))
                    reached = end
                }
            }
            date = date.plusDays(1)
        }
    }

    private fun at(date: LocalDate, hour: Int, zone: ZoneId): Long =
        (if (hour == 24) date.plusDays(1).atStartOfDay(zone) else date.atTime(hour, 0).atZone(zone)).toInstant().toEpochMilli()
}
