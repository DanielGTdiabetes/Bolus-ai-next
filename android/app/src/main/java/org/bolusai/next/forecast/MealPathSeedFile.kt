package org.bolusai.next.forecast

import org.bolusai.engine.forecast.MealPathCell
import org.bolusai.engine.forecast.MealPathRules
import org.bolusai.engine.forecast.MealPathSeed
import org.bolusai.engine.forecast.MealSlot

/** Stable codes of the seed of the meal path (ADR 0093). They never carry values. */
internal object MealPathSeedCodes {
    const val STATUS = "informative_not_treatment"
    const val FILE_UNREADABLE = "meal_path_seed.file_unreadable"
    const val FILE_TOO_LARGE = "meal_path_seed.file_too_large"
    const val FILE_MALFORMED = "meal_path_seed.file_malformed"
    const val FILE_CHECK_FAILED = "meal_path_seed.file_check_failed"
    const val FILE_CHECK_MISSING = "meal_path_seed.file_check_missing"
    const val ALREADY_SEEDED = "meal_path_seed.already_seeded"
    const val READ_FAILED = "meal_path_seed.read_failed"
    const val WRITE_FAILED = "meal_path_seed.write_failed"
    const val UNSUPPORTED_SCHEMA = "meal_path_seed.unsupported_schema"
    const val CORRUPT_ROW = "meal_path_seed.corrupt_row"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "meal_path_seed.unavailable_in_instrumentation"
    /** The screens have not read the seed store yet. */
    const val READ_PENDING = "meal_path_seed.read_pending"
}

internal sealed interface MealPathSeedFileRead {
    data class Parsed(val seed: MealPathSeed) : MealPathSeedFileRead

    /** [line] is the 1-based line that was rejected, or null when the whole file was. */
    data class Rejected(val code: String, val line: Int?) : MealPathSeedFileRead
}

/**
 * The text file the seed of the meal path arrives in (ADR 0093). It holds aggregates only: for each meal slot, stretch
 * since the meal and horizon, how many meals and readings there were and the sums the phone needs to measure the path
 * against its own line. Every sum is a whole number. The last line checks the others, so a file altered on the way is
 * rejected instead of imported.
 *
 * ```
 * bolus-ai-next-meal-path-seed 1
 * origin <token>
 * source <token>
 * period <first instant, epoch ms> <last instant, epoch ms>
 * path <slot> <since minutes> <horizon minutes> <meals> <anchors> <sum change> <sum level> <sum short> <sum long>
 *      <sum carbs> <sum carbs squared> <sum carbs x change> <sum carbs x level> <sum carbs x short> <sum carbs x long>
 * check <number of path lines> <sum of the anchors column> <sum of the sum-change column> <sum of the carbs x change column>
 * ```
 */
internal object MealPathSeedFile {
    const val HEADER = "bolus-ai-next-meal-path-seed 1"
    const val NAME = "meal-path-seed.txt"

    /** Technical bound of the file, far above any real seed (72 cells). Not a clinical limit. */
    const val MAX_CHARS = 1_000_000

    private val TOKEN = Regex("[A-Za-z0-9._@/-]{1,80}")
    private val WHOLE = Regex("-?[0-9]{1,15}")

    fun parse(text: String): MealPathSeedFileRead {
        if (text.length > MAX_CHARS) return MealPathSeedFileRead.Rejected(MealPathSeedCodes.FILE_TOO_LARGE, null)
        var origin: String? = null
        var source: String? = null
        var period: Pair<Long, Long>? = null
        var checked = false
        val cells = ArrayList<MealPathCell>()
        val seen = HashSet<Triple<MealSlot, Int, Int>>()
        var anchorsTotal = 0L
        var changeTotal = 0L
        var carbsChangeTotal = 0L
        val lines = text.split('\n').map { it.trimEnd('\r') }
        if (lines.firstOrNull() != HEADER) return MealPathSeedFileRead.Rejected(MealPathSeedCodes.FILE_MALFORMED, 1)
        lines.forEachIndexed { index, line ->
            fun malformed() = MealPathSeedFileRead.Rejected(MealPathSeedCodes.FILE_MALFORMED, index + 1)
            if (index == 0 || line.isEmpty()) return@forEachIndexed
            // Nothing follows the check: a line after it was not checked.
            if (checked) return malformed()
            val parts = line.split(' ')
            when (parts[0]) {
                "origin" -> if (origin != null || parts.size != 2 || !TOKEN.matches(parts[1])) return malformed() else origin = parts[1]
                "source" -> if (source != null || parts.size != 2 || !TOKEN.matches(parts[1])) return malformed() else source = parts[1]
                "period" -> {
                    val from = parts.getOrNull(1)?.let(::whole)
                    val to = parts.getOrNull(2)?.let(::whole)
                    if (period != null || parts.size != 3 || from == null || to == null || from > to) return malformed()
                    period = from to to
                }
                "path" -> {
                    if (parts.size != 16) return malformed()
                    val slot = MealSlot.fromCode(parts[1]) ?: return malformed()
                    val since = whole(parts[2])?.takeIf { it in MealPathRules.SINCE_MINUTES.map(Int::toLong) } ?: return malformed()
                    val horizon = whole(parts[3])?.takeIf { it in MealPathRules.HORIZONS_MINUTES.map(Int::toLong) } ?: return malformed()
                    val numbers = parts.subList(4, 16).map { whole(it) ?: return malformed() }
                    val meals = numbers[0]
                    val anchors = numbers[1]
                    // meals, anchors, sum change, level, short, long, carbs, carbs², carbs x change, x level, x short, x long.
                    if (meals < 1 || meals > anchors || anchors > Int.MAX_VALUE || numbers[3] < 0 || numbers[6] < 0 ||
                        numbers[7] < 0 || numbers[9] < 0) return malformed()
                    if (!seen.add(Triple(slot, since.toInt(), horizon.toInt()))) return malformed()
                    cells += MealPathCell(slot, since.toInt(), horizon.toInt(), meals.toInt(), anchors.toInt(),
                        numbers[2].toDouble(), numbers[3].toDouble(), numbers[4].toDouble(), numbers[5].toDouble(),
                        numbers[6].toDouble(), numbers[7].toDouble(), numbers[8].toDouble(), numbers[9].toDouble(),
                        numbers[10].toDouble(), numbers[11].toDouble())
                    anchorsTotal += anchors
                    changeTotal += numbers[2]
                    carbsChangeTotal += numbers[8]
                }
                "check" -> {
                    val values = parts.drop(1).map { whole(it) ?: return malformed() }
                    if (parts.size != 5) return malformed()
                    if (values != listOf(cells.size.toLong(), anchorsTotal, changeTotal, carbsChangeTotal)) {
                        return MealPathSeedFileRead.Rejected(MealPathSeedCodes.FILE_CHECK_FAILED, index + 1)
                    }
                    checked = true
                }
                else -> return malformed()
            }
        }
        val o = origin
        val s = source
        val p = period
        if (o == null || s == null || p == null || cells.isEmpty()) return MealPathSeedFileRead.Rejected(MealPathSeedCodes.FILE_MALFORMED, null)
        if (!checked) return MealPathSeedFileRead.Rejected(MealPathSeedCodes.FILE_CHECK_MISSING, null)
        return MealPathSeedFileRead.Parsed(MealPathSeed(o, s, p.first, p.second, cells))
    }

    /** A whole number of up to 15 digits, which a double holds exactly; anything else is not a number of this file. */
    private fun whole(text: String): Long? = if (WHOLE.matches(text)) text.toLong() else null
}
