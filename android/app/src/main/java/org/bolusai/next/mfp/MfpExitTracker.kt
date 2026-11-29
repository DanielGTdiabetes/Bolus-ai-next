package org.bolusai.next.mfp

/**
 * ADR 0035: decides, from the activities that come to the front, when the user has left the MyFitnessPal app. Pure:
 * no Android type, no clock of its own. Times are monotonic milliseconds handed in by the caller.
 *
 * The rule is the one observed in Legacy `e48c4ab896751091f323379b17c6211aff793487`
 * (`android-companion/.../worker/NutritionActiveSyncService.kt`, `watchMyFitnessPalExit`): MyFitnessPal was in front,
 * another app came to the front, MyFitnessPal stayed away for the confirmation time, and no reading started from an
 * exit during the cooldown. Reading while MyFitnessPal is still open can bring a half-written meal.
 */
internal class MfpExitTracker {
    private var inFront = false
    private var candidate: Long? = null
    private var lastExitAt: Long? = null

    /** Whether an activity of [packageName] coming to the front could change anything now. */
    fun cares(packageName: String): Boolean = inFront || packageName == PACKAGE

    /**
     * An activity of [packageName] came to the front at [nowMs]. Returns the instant of an exit candidate that the
     * caller must confirm with [confirm] once [WAIT_BEFORE_READING_MS] have passed, or `null` when there is nothing
     * to confirm. MyFitnessPal coming back cancels a candidate.
     */
    fun shown(packageName: String, nowMs: Long): Long? {
        if (packageName == PACKAGE) {
            inFront = true
            candidate = null
            return null
        }
        if (!inFront) return null
        inFront = false
        candidate = nowMs
        return nowMs
    }

    /**
     * True when the exit that became a candidate at [candidateAt] still stands at [nowMs] and a reading may start:
     * MyFitnessPal did not come back, the wait has passed and no other exit started a reading within the cooldown.
     */
    fun confirm(candidateAt: Long, nowMs: Long): Boolean {
        if (candidate != candidateAt || nowMs - candidateAt < WAIT_BEFORE_READING_MS) return false
        candidate = null
        val last = lastExitAt
        if (last != null && nowMs - last <= COOLDOWN_MS) return false
        lastExitAt = nowMs
        return true
    }

    /** Forgets what was seen. Used while the automatic reading is switched off, so nothing is tracked then. */
    fun reset() {
        inFront = false
        candidate = null
    }

    companion object {
        const val PACKAGE = "com.myfitnesspal.android"

        /**
         * Observed in Legacy: two checks 2 s apart that MyFitnessPal stays closed, then 2 s for it to finish writing.
         * Technical timings of the transport kept as candidates, not clinical values.
         */
        const val CONFIRMATION_MS: Long = 4_000
        const val WRITE_DELAY_MS: Long = 2_000
        const val WAIT_BEFORE_READING_MS: Long = CONFIRMATION_MS + WRITE_DELAY_MS

        /** Observed in the same source: an exit within 30 s of the last one that started a reading is ignored. */
        const val COOLDOWN_MS: Long = 30_000
    }
}
