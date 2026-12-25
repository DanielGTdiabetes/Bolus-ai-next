package org.bolusai.backup

/** Stable codes of the automatic copy (ADR 0116). They are shown as causes and kept in tests; never renamed. */
object AutoBackupCodes {
    const val DONE = "backup.auto.done"
    const val NONE_YET = "backup.auto.none_yet"

    /** Days without a good copy and without a failed attempt either: Next had no chance to run. */
    const val OVERDUE = "backup.auto.overdue"

    /** The choice of this phone cannot be read, or could not be stored: nothing is copied and nothing is touched. */
    const val STATE_UNREADABLE = "backup.auto.state_unreadable"
    const val STATE_NOT_SAVED = "backup.auto.state_not_saved"

    /** The system does not let Next open the chosen file any more, or never let it keep the permission. */
    const val PERMISSION_LOST = "backup.auto.permission_lost"
    const val PERMISSION_NOT_KEPT = "backup.auto.permission_not_kept"
    const val FILE_MISSING = "backup.auto.file_missing"
    const val PROVIDER_MISSING = "backup.auto.provider_missing"
    const val PROVIDER_UNREACHABLE = "backup.auto.provider_unreachable"
    const val PROVIDER_TOO_SLOW = "backup.auto.provider_too_slow"
    const val REPLACE_REFUSED = "backup.auto.replace_refused"
    const val WRITE_CUT = "backup.auto.write_cut"
    const val READ_BACK_MISMATCH = "backup.auto.read_back_mismatch"

    /** The file just chosen already holds a copy this phone did not write there: it is never overwritten. */
    const val HOLDS_ANOTHER_COPY = "backup.auto.holds_another_copy"

    const val PRIVATE_WRITE_FAILED = "backup.auto.private_write_failed"
    const val NOT_VERIFIED = "backup.auto.not_verified"

    /** The process ended in the middle of a copy. */
    const val INTERRUPTED = "backup.auto.interrupted"
    const val RUN_FAILED = "backup.auto.run_failed"
    const val RESTORE_PENDING = "backup.auto.restore_pending"
    const val RESTORE_BUSY = "backup.auto.restore_busy"
    const val OFF_AFTER_RESTORE = "backup.auto.off_after_restore"
}

/**
 * The document the person chose once in the system picker. [address] is what the platform needs to open it again;
 * [name] is only shown. [proven] is true once a copy was written there and read back equal.
 */
data class AutoBackupDestination(
    val address: String,
    val name: String?,
    val chosenAtEpochMs: Long,
    val proven: Boolean = false,
)

/** One whole copy, verified: the instant of its data and the SHA-256 and length of its file. */
data class AutoBackupCopy(val createdAtEpochMs: Long, val sha256: String, val bytes: Long)

/** Why there is no copy, since when it has been failing without a good one in between, and the last attempt. */
data class AutoBackupFailure(val code: String, val store: String?, val sinceEpochMs: Long, val lastAttemptEpochMs: Long)

/**
 * Choice and record of the automatic copy on this phone (ADR 0116). Off unless the person chose a file. It is not in the
 * copy: a restored phone holds no permission on the file, so there it starts off.
 */
data class AutoBackupState(
    val enabled: Boolean = false,
    val destination: AutoBackupDestination? = null,
    /** The last copy read back equal from its destination. */
    val lastGood: AutoBackupCopy? = null,
    /** A verified copy kept in private storage because the destination does not hold it yet. */
    val kept: AutoBackupCopy? = null,
    /** Hash of the last copy the destination was asked to take, stored before it is touched. */
    val attemptedSha256: String? = null,
    /** Stored before any work and removed after it: still there at the next run, the process died in between. */
    val startedAtEpochMs: Long? = null,
    val failure: AutoBackupFailure? = null,
    val noticedAtEpochMs: Long? = null,
    /** A restore is about to replace the stores, or died doing it: nothing is copied. */
    val restoreMarked: Boolean = false,
    /** Turned off by a restore: the person has to choose the file again. */
    val offAfterRestore: Boolean = false,
) {
    val active: Boolean get() = enabled && destination != null && !restoreMarked

    /** The person chose [address]: on, with everything of the previous destination forgotten except its last copy. */
    fun choosing(address: String, name: String?, nowEpochMs: Long): AutoBackupState = AutoBackupState(
        enabled = true,
        destination = AutoBackupDestination(address, name, nowEpochMs),
        lastGood = lastGood,
        kept = kept,
        attemptedSha256 = attemptedSha256,
    )

    /** Off. The date of the last copy stays: its file is still where the person put it. */
    fun turnedOff(): AutoBackupState = AutoBackupState(lastGood = lastGood, attemptedSha256 = attemptedSha256)

    companion object {
        /** After a restore replaced the stores of this phone, or may have: off until a file is chosen again. */
        val AFTER_RESTORE = AutoBackupState(offAfterRestore = true)
    }
}

/** The local calendar of the phone, injected. */
interface LocalDays {
    /** The local day of [epochMs], as any text that is equal only for the same day. */
    fun day(epochMs: Long): String

    /** The first instant of the local day after the one of [epochMs]. */
    fun nextDayStart(epochMs: Long): Long
}

/** When the automatic copy runs, tries again and warns (ADR 0116). Pure. Every constant is technical, not clinical. */
object AutoBackupRules {
    /**
     * Between two attempts while the copy fails: as long as it has been failing, within these bounds. A chance comes
     * with every reading, about every five minutes, and a file that never reads back equal must not be sent each time.
     */
    const val RETRY_AFTER_MS = 60 * 60_000L
    const val RETRY_AT_MOST_MS = 6 * 60 * 60_000L

    /** The alarm looks a little after the day begins: a reading of the new day usually made the copy already. */
    const val ALARM_AFTER_DAY_START_MS = 10 * 60_000L

    /** Without a good copy for this long, a local notice, at most one a day. */
    const val NOTICE_AFTER_DAYS = 3
    const val NOTICE_AFTER_MS = NOTICE_AFTER_DAYS * 24 * 60 * 60_000L

    sealed interface Step {
        data object Off : Step
        data object NotDue : Step

        /** [export]: a new copy is made first; otherwise the kept one is only taken to its destination. */
        data class Due(val export: Boolean) : Step
    }

    /**
     * One copy per local day. A day other than today is never today's, also when the clock went back and the last copy
     * looks later than now: the date is replaced by the one of a new copy instead of waiting for the clock to reach it.
     */
    fun step(state: AutoBackupState, nowEpochMs: Long, days: LocalDays, force: Boolean = false): Step {
        val destination = state.destination
        if (!state.active || destination == null) return Step.Off
        if (force) return Step.Due(export = true)
        val today = days.day(nowEpochMs)
        fun ofToday(copy: AutoBackupCopy?) = copy != null && days.day(copy.createdAtEpochMs) == today
        val delivered = destination.proven && ofToday(state.lastGood)
        if (delivered && state.kept == null && state.failure == null) return Step.NotDue
        if (state.failure != null && nowEpochMs - state.failure.lastAttemptEpochMs in 0 until wait(state.failure)) return Step.NotDue
        return Step.Due(export = !delivered && !ofToday(state.kept))
    }

    private fun wait(failure: AutoBackupFailure): Long =
        (failure.lastAttemptEpochMs - failure.sinceEpochMs).coerceIn(RETRY_AFTER_MS, RETRY_AT_MOST_MS)

    /** When the alarm looks again; null while the copy is off. Always later than [nowEpochMs]. */
    fun nextAlarm(state: AutoBackupState, nowEpochMs: Long, days: LocalDays): Long? = when (step(state, nowEpochMs, days)) {
        Step.Off -> null
        is Step.Due -> nowEpochMs + RETRY_AFTER_MS
        Step.NotDue -> state.failure?.let { it.lastAttemptEpochMs + wait(it) }
            ?: (days.nextDayStart(nowEpochMs) + ALARM_AFTER_DAY_START_MS)
    }

    /**
     * Since when there is no good copy: the last one, or the choice of the file if it is later. With the clock set back
     * both can look later than now; then it counts from the first failure, or from now.
     */
    fun withoutCopySince(state: AutoBackupState, nowEpochMs: Long): Long? {
        val chosen = state.destination?.chosenAtEpochMs ?: return null
        val reference = maxOf(chosen, state.lastGood?.createdAtEpochMs ?: chosen)
        return if (reference <= nowEpochMs) reference
        else state.failure?.sinceEpochMs?.takeIf { it <= nowEpochMs } ?: nowEpochMs
    }

    fun noticeDue(state: AutoBackupState, nowEpochMs: Long, days: LocalDays): Boolean {
        if (!state.active) return false
        if (state.noticedAtEpochMs != null && days.day(state.noticedAtEpochMs) == days.day(nowEpochMs)) return false
        val since = withoutCopySince(state, nowEpochMs) ?: return false
        return nowEpochMs - since >= NOTICE_AFTER_MS
    }
}
