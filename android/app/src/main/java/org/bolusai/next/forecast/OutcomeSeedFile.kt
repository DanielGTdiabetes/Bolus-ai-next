package org.bolusai.next.forecast

import org.bolusai.engine.forecast.GlucoseOutcomeRules
import org.bolusai.engine.forecast.OutcomeContext
import org.bolusai.engine.forecast.OutcomeSeed
import org.bolusai.engine.forecast.SeedBucket

/** Stable codes of the seed of the band (ADR 0057). They never carry values. */
internal object OutcomeSeedCodes {
    const val STATUS = "informative_not_treatment"
    const val FILE_UNREADABLE = "forecast_seed.file_unreadable"
    const val FILE_TOO_LARGE = "forecast_seed.file_too_large"
    const val FILE_MALFORMED = "forecast_seed.file_malformed"
    const val FILE_CHECK_FAILED = "forecast_seed.file_check_failed"
    const val ALREADY_SEEDED = "forecast_seed.already_seeded"
    const val READ_FAILED = "forecast_seed.read_failed"
    const val WRITE_FAILED = "forecast_seed.write_failed"
    const val UNSUPPORTED_SCHEMA = "forecast_seed.unsupported_schema"
    const val CORRUPT_ROW = "forecast_seed.corrupt_row"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "forecast_seed.unavailable_in_instrumentation"
}

internal sealed interface SeedFileRead {
    data class Parsed(val seed: OutcomeSeed) : SeedFileRead

    /** [line] is the 1-based line that was rejected, or null when the whole file was. */
    data class Rejected(val code: String, val line: Int?) : SeedFileRead
}

/**
 * The text file a seed arrives in (ADR 0057). It holds aggregates only: for each context and horizon, how many cases
 * had each change of glucose. Every `cases` line carries its own total and the sum of its changes, so a line altered
 * on the way is rejected instead of imported.
 *
 * ```
 * bolus-ai-next-forecast-seed 1
 * origin bolus_ai
 * source <identifier of the source, for example the Legacy commit>
 * period <first instant, epoch ms> <last instant, epoch ms>
 * cases <context> <horizon minutes> <total cases> <sum of change x cases> <change>:<cases>,<change>:<cases>,...
 * ```
 */
internal object OutcomeSeedFile {
    const val HEADER = "bolus-ai-next-forecast-seed 1"
    const val NAME = "forecast-seed.txt"

    /** Technical bound of the file, far above any real seed. Not a clinical limit. */
    const val MAX_CHARS = 1_000_000

    private val TOKEN = Regex("[A-Za-z0-9._@/-]{1,80}")
    private val BUCKET = Regex("(-?[0-9]{1,4}):([1-9][0-9]{0,8})")

    fun parse(text: String): SeedFileRead {
        if (text.length > MAX_CHARS) return SeedFileRead.Rejected(OutcomeSeedCodes.FILE_TOO_LARGE, null)
        var origin: String? = null
        var source: String? = null
        var period: Pair<Long, Long>? = null
        val buckets = ArrayList<SeedBucket>()
        val seen = HashSet<Pair<OutcomeContext, Int>>()
        val lines = text.split('\n').map { it.trimEnd('\r') }
        if (lines.firstOrNull() != HEADER) return SeedFileRead.Rejected(OutcomeSeedCodes.FILE_MALFORMED, 1)
        lines.forEachIndexed { index, line ->
            fun malformed() = SeedFileRead.Rejected(OutcomeSeedCodes.FILE_MALFORMED, index + 1)
            if (index == 0 || line.isEmpty()) return@forEachIndexed
            val parts = line.split(' ')
            when (parts[0]) {
                "origin" -> if (origin != null || parts.size != 2 || !TOKEN.matches(parts[1])) return malformed() else origin = parts[1]
                "source" -> if (source != null || parts.size != 2 || !TOKEN.matches(parts[1])) return malformed() else source = parts[1]
                "period" -> {
                    val from = parts.getOrNull(1)?.toLongOrNull()
                    val to = parts.getOrNull(2)?.toLongOrNull()
                    if (period != null || parts.size != 3 || from == null || to == null || from > to) return malformed()
                    period = from to to
                }
                "cases" -> {
                    val context = parts.getOrNull(1)?.let(OutcomeContext::fromCode)
                    val horizon = parts.getOrNull(2)?.toIntOrNull()
                    val total = parts.getOrNull(3)?.toLongOrNull()
                    val sum = parts.getOrNull(4)?.toLongOrNull()
                    if (parts.size != 6 || context == null || horizon == null || total == null || sum == null ||
                        horizon !in GlucoseOutcomeRules.BAND_HORIZONS_MINUTES || !seen.add(context to horizon)) return malformed()
                    val parsed = parts[5].split(',').map { item ->
                        val match = BUCKET.matchEntire(item) ?: return malformed()
                        SeedBucket(context, horizon, match.groupValues[1].toInt(), match.groupValues[2].toInt())
                    }
                    if (parsed.map { it.deltaMgDl }.toSet().size != parsed.size) return malformed()
                    if (parsed.sumOf { it.cases.toLong() } != total ||
                        parsed.sumOf { it.deltaMgDl.toLong() * it.cases } != sum) {
                        return SeedFileRead.Rejected(OutcomeSeedCodes.FILE_CHECK_FAILED, index + 1)
                    }
                    buckets += parsed
                }
                else -> return malformed()
            }
        }
        val o = origin
        val s = source
        val p = period
        if (o == null || s == null || p == null || buckets.isEmpty()) return SeedFileRead.Rejected(OutcomeSeedCodes.FILE_MALFORMED, null)
        return SeedFileRead.Parsed(OutcomeSeed(o, s, p.first, p.second, buckets))
    }
}
