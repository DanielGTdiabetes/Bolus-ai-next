package org.bolusai.next.mealreview

import android.annotation.SuppressLint
import android.content.Context
import org.bolusai.engine.mealreview.MealReviewLimits

internal sealed interface ReviewLimitsRead {
    /** The limits in use: the ones the person saved or, while none were, the ones the owner approved (ADR 0128). */
    data class Read(val limits: MealReviewLimits) : ReviewLimitsRead

    /** Something is stored and is not five whole numbers above zero: said as such, never taken as the approved ones. */
    data class Unreadable(val code: String) : ReviewLimitsRead
}

internal interface ReviewLimitsStore {
    fun read(): ReviewLimitsRead

    /** Returns false when they could not be stored. */
    fun save(limits: MealReviewLimits): Boolean
}

/** The limits of «Cómo fue» of the installed app, in its private preferences. No calculation reads them. */
internal class StoredReviewLimits(context: Context) : ReviewLimitsStore {
    private val preferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun read(): ReviewLimitsRead {
        val keys = listOf(LOW, END, EARLY, LATE, PEAK)
        if (keys.none(preferences::contains)) return ReviewLimitsRead.Read(MealReviewLimits.APPROVED)
        val values = try {
            keys.map { if (preferences.contains(it)) preferences.getInt(it, 0) else 0 }
        } catch (_: ClassCastException) {
            return ReviewLimitsRead.Unreadable(UNREADABLE)
        }
        if (!MealReviewLimits.valid(*values.toIntArray())) return ReviewLimitsRead.Unreadable(UNREADABLE)
        return ReviewLimitsRead.Read(MealReviewLimits(values[0], values[1], values[2], values[3], values[4]))
    }

    @SuppressLint("UseKtx") // The KTX form drops the result of commit(); limits that were not stored must say so.
    override fun save(limits: MealReviewLimits): Boolean = preferences.edit()
        .putInt(LOW, limits.lowBelowMgDl).putInt(END, limits.endAboveTargetMgDl)
        .putInt(EARLY, limits.earlyRiseMgDl).putInt(LATE, limits.lateRiseMgDl)
        .putInt(PEAK, limits.peakAboveMgDl).commit()

    companion object {
        const val FILE = "meal-review"
        const val UNREADABLE = "meal_review.limits_unreadable"
        const val LOW = "low_below_mg_dl"
        const val END = "end_above_target_mg_dl"
        const val EARLY = "early_rise_mg_dl"
        const val LATE = "late_rise_mg_dl"
        const val PEAK = "peak_above_mg_dl"
    }
}

/** Limits that forget: what instrumentation gets, so no test reads or changes the ones of the installed app. */
internal class VolatileReviewLimits(@Volatile private var limits: MealReviewLimits = MealReviewLimits.APPROVED) : ReviewLimitsStore {
    override fun read(): ReviewLimitsRead = ReviewLimitsRead.Read(limits)

    override fun save(limits: MealReviewLimits): Boolean {
        this.limits = limits
        return true
    }
}

/** Activated by the instrumentation runner before any test. */
internal object ReviewLimitsGuard {
    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }
}
