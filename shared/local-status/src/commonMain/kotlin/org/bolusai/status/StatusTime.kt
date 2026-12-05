package org.bolusai.status

/** The platform's wall-clock text of an instant in the phone's zone, for example `05/12 10:42`. */
fun interface LocalClockText {
    fun text(epochMs: Long): String
}

/**
 * Instants of «Estado» as text, always with their age (AGENTS.md §3: never an old instant without its age). The age is
 * counted from the injected [nowEpochMs]; an instant later than now beyond [FUTURE_TOLERANCE_MS] says so instead of a
 * negative age, because that is a clock problem, not a recent event.
 */
class StatusTimes(val nowEpochMs: Long, private val clock: LocalClockText) {
    fun local(epochMs: Long): String = clock.text(epochMs)

    /** `05/12 10:42 (hace 5 min)`. */
    fun past(epochMs: Long): String = "${local(epochMs)} (${age(epochMs)})"

    /** `05/12 22:00 (dentro de 3 h 10 min)`. */
    fun future(epochMs: Long): String = if (epochMs < nowEpochMs) past(epochMs)
        else "${local(epochMs)} (dentro de ${span(epochMs - nowEpochMs)})"

    fun inFuture(epochMs: Long): Boolean = epochMs - nowEpochMs > FUTURE_TOLERANCE_MS

    fun age(epochMs: Long): String = when {
        inFuture(epochMs) -> "posterior a la hora del móvil"
        nowEpochMs - epochMs < MINUTE -> "hace menos de 1 min"
        else -> "hace ${span(nowEpochMs - epochMs)}"
    }

    companion object {
        /**
         * Technical tolerance for small differences between clocks before an instant counts as «in the future». Not a
         * clinical limit: it never decides whether a reading is current.
         */
        const val FUTURE_TOLERANCE_MS = 60_000L
        private const val MINUTE = 60_000L
        private const val HOUR = 60 * MINUTE
        private const val DAY = 24 * HOUR

        /** `3 min`, `2 h 5 min`, `3 días`. Whole units, rounded down. */
        fun span(ms: Long): String {
            val positive = if (ms < 0) 0 else ms
            return when {
                positive < HOUR -> "${positive / MINUTE} min"
                positive < 2 * DAY -> {
                    val minutes = (positive % HOUR) / MINUTE
                    "${positive / HOUR} h" + if (minutes > 0) " $minutes min" else ""
                }
                else -> "${positive / DAY} días"
            }
        }

        /** `0 B`, `12 KB`, `1,2 MB`: size on disk with a decimal comma. */
        fun size(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            else -> {
                val tenths = bytes * 10 / (1024 * 1024)
                "${tenths / 10},${tenths % 10} MB"
            }
        }
    }
}
