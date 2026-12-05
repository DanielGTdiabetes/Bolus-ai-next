package org.bolusai.next.stats

import android.annotation.SuppressLint
import android.content.Context

/**
 * The limits the user declared for «Estadísticas» (ADR 0060), in mg/dL as typed. Null is "not declared": nothing is
 * born with a value. The structure is checked where they are used (`GlucoseStatsThresholds.of`), not here.
 */
internal data class StatsRangeValues(val rangeLowMgDl: Int?, val rangeHighMgDl: Int?, val veryHighAboveMgDl: Int?) {
    companion object {
        val NONE = StatsRangeValues(null, null, null)
    }
}

internal sealed interface StatsRangeRead {
    data class Read(val values: StatsRangeValues) : StatsRangeRead

    /** What is stored cannot be read as whole numbers: shown as such, never as "not declared". */
    data class Unreadable(val code: String) : StatsRangeRead
}

internal interface StatsRangeStore {
    fun read(): StatsRangeRead

    /** Returns false when the values could not be stored; the earlier ones are then kept. */
    fun save(values: StatsRangeValues): Boolean
}

/** The limits of the installed app, in its private preferences (no backup, no synchronisation: allowBackup=false). */
internal class StoredStatsRange(context: Context) : StatsRangeStore {
    private val preferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun read(): StatsRangeRead = try {
        fun value(key: String): Int? = if (preferences.contains(key)) preferences.getInt(key, 0) else null
        StatsRangeRead.Read(StatsRangeValues(value(LOW), value(HIGH), value(VERY_HIGH)))
    } catch (_: ClassCastException) {
        StatsRangeRead.Unreadable(UNREADABLE)
    }

    @SuppressLint("UseKtx") // The KTX form drops the result of commit(); limits that were not stored must say so.
    override fun save(values: StatsRangeValues): Boolean = preferences.edit().apply {
        fun put(key: String, value: Int?) { if (value == null) remove(key) else putInt(key, value) }
        put(LOW, values.rangeLowMgDl)
        put(HIGH, values.rangeHighMgDl)
        put(VERY_HIGH, values.veryHighAboveMgDl)
    }.commit()

    companion object {
        const val FILE = "glucose-stats"
        const val UNREADABLE = "stats.range.unreadable"
        private const val LOW = "range_low_mg_dl"
        private const val HIGH = "range_high_mg_dl"
        private const val VERY_HIGH = "very_high_above_mg_dl"
    }
}

/** Limits that forget: what instrumentation gets, so no test reads or changes the limits of the installed app. */
internal class VolatileStatsRange(@Volatile private var values: StatsRangeValues = StatsRangeValues.NONE) : StatsRangeStore {
    override fun read(): StatsRangeRead = StatsRangeRead.Read(values)

    override fun save(values: StatsRangeValues): Boolean {
        this.values = values
        return true
    }
}

/** Activated by the instrumentation runner before any test: the stored limits are never used under a test. */
internal object StatsRangeGuard {
    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }
}
