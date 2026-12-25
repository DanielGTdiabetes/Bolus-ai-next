package org.bolusai.backup

sealed interface AutoBackupStateRead {
    data class Loaded(val state: AutoBackupState) : AutoBackupStateRead

    /** Unknown is never «off»: the person is told the choice cannot be read. */
    data class Failed(val code: String) : AutoBackupStateRead
}

/** Where the platform keeps [AutoBackupState]. Neither call throws. */
interface AutoBackupStateStore {
    fun read(): AutoBackupStateRead

    /** Replaces the whole state durably; false when it was not stored. */
    fun write(state: AutoBackupState): Boolean
}

/** What is copied: the stores of [LocalBackup], in the same file format as the copy made by hand. */
interface AutoBackupSource {
    fun export(sink: ByteSink, createdAtEpochMs: Long): BackupSummary
    fun inspect(source: ByteSource): BackupInspection
}

/** Private files of the app, out of the system's own backup: one provisional copy being made and one kept copy. */
interface AutoBackupVault {
    /** Creates the provisional file; when it returns, the bytes are on disk. */
    fun <T> writeProvisional(block: (ByteSink) -> T): T
    fun <T> readProvisional(block: (ByteSource) -> T): T

    /** The provisional file takes the place of the kept one in a single step. */
    fun keepProvisional()
    fun <T> readKept(block: (ByteSource) -> T): T

    /** Removes every private file except the kept copy. */
    fun clearProvisional()
    fun dropKept()
}

/** The document the person chose. Every failure is an [AutoBackupRefused] with its real cause. */
interface AutoBackupDocument {
    fun <T> read(block: (ByteSource) -> T): T

    /** Replaces the whole content, [oldBytes] long now, with [newBytes] bytes that [block] writes. */
    fun replace(oldBytes: Long, newBytes: Long, block: (ByteSink) -> Unit)
}

/** The automatic copy could not go on, with a code of [AutoBackupCodes]. */
class AutoBackupRefused(val code: String, detail: String? = null) :
    RuntimeException(listOfNotNull(code, detail).joinToString(": "))

/** How one chance to run ended. */
sealed interface AutoBackupRun {
    data object Off : AutoBackupRun
    data object NotDue : AutoBackupRun
    data class Skipped(val code: String) : AutoBackupRun
    data object Copied : AutoBackupRun
    data class Failed(val code: String, val store: String? = null) : AutoBackupRun
}

/**
 * The automatic daily copy (ADR 0116), independent of the platform. At every instant one whole verified copy exists:
 *
 * 1. the copy is made in a private file, read again with the strict reader and kept there;
 * 2. only then the destination is touched, and only if it can be read at that moment;
 * 3. the destination is read back whole and compared by length and SHA-256;
 * 4. only then the copy counts, and only after that is recorded the private one is removed.
 *
 * A write that is cut leaves the kept copy, which goes to the destination at the next chance. A provider that finishes
 * writing after the read-back is recognised then by its content, without writing again. One run at a time.
 */
class AutoBackup(
    private val store: AutoBackupStateStore,
    private val source: AutoBackupSource,
    private val vault: AutoBackupVault,
    private val document: (AutoBackupDestination) -> AutoBackupDocument,
    private val days: LocalDays,
    /** True while a restore runs or waits to be finished: its files are not the stores of the phone yet. */
    private val restoring: () -> Boolean,
    /** Waits a moment between two read-backs of a slow provider. */
    private val pause: () -> Unit,
    /** Told when a run is going to work, so a screen can say so. */
    private val working: () -> Unit = {},
) {
    /** [force]: the person has just chosen the file; the copy is made now. */
    fun run(nowEpochMs: Long, force: Boolean = false): AutoBackupRun {
        if (restoring()) return AutoBackupRun.Skipped(AutoBackupCodes.RESTORE_PENDING)
        val stored = when (val read = store.read()) {
            is AutoBackupStateRead.Failed -> return AutoBackupRun.Failed(read.code)
            is AutoBackupStateRead.Loaded -> read.state
        }
        if (stored.restoreMarked) return AutoBackupRun.Skipped(AutoBackupCodes.RESTORE_PENDING)
        if (!stored.active) return AutoBackupRun.Off
        val state = afterInterruption(stored, nowEpochMs)
        val step = AutoBackupRules.step(state, nowEpochMs, days, force)
        if (step !is AutoBackupRules.Step.Due) {
            if (state != stored && !store.write(state)) return AutoBackupRun.Failed(AutoBackupCodes.STATE_NOT_SAVED)
            return AutoBackupRun.NotDue
        }
        working()
        return Attempt(state.copy(startedAtEpochMs = nowEpochMs), nowEpochMs).run(step.export)
    }

    /** A run that never recorded its end: the process died in it. It counts as a failed attempt, with its cause. */
    private fun afterInterruption(state: AutoBackupState, now: Long): AutoBackupState {
        val started = state.startedAtEpochMs ?: return state
        return state.copy(startedAtEpochMs = null, failure = failed(state, AutoBackupCodes.INTERRUPTED, null, minOf(started, now)))
    }

    private fun failed(state: AutoBackupState, code: String, store: String?, at: Long) =
        AutoBackupFailure(code, store, state.failure?.sinceEpochMs?.takeIf { it <= at } ?: at, at)

    private class Cause(val code: String, val store: String?)

    private inner class Attempt(private var state: AutoBackupState, private val now: Long) {
        fun run(export: Boolean): AutoBackupRun {
            // Without a durable record nothing is made: a dead process could not be told from a finished one.
            if (!store.write(state)) return AutoBackupRun.Failed(AutoBackupCodes.STATE_NOT_SAVED)
            var cause = if (export) attempt(AutoBackupCodes.PRIVATE_WRITE_FAILED) { state = state.copy(kept = makeCopy()) } else null
            // Even when today's copy cannot be made, the last verified one still goes where the person can reach it.
            state.kept?.let { kept ->
                val undelivered = attempt(AutoBackupCodes.WRITE_CUT) { deliver(kept) }
                cause = cause ?: undelivered
            }
            return finish(cause)
        }

        private fun attempt(otherwise: String, block: () -> Unit): Cause? = try {
            block()
            null
        } catch (e: AutoBackupRefused) {
            Cause(e.code, null)
        } catch (e: BackupRejected) {
            Cause(e.code, e.store)
        } catch (_: Exception) {
            Cause(otherwise, null)
        }

        private fun finish(cause: Cause?): AutoBackupRun {
            state = if (cause == null) state.copy(startedAtEpochMs = null, failure = null, noticedAtEpochMs = null)
                else state.copy(startedAtEpochMs = null, failure = failed(state, cause.code, cause.store, now))
            // Not recorded, the kept copy stays: the next run finds the destination equal to it and records it then.
            if (!store.write(state)) return AutoBackupRun.Failed(AutoBackupCodes.STATE_NOT_SAVED)
            if (state.kept == null) attempt(AutoBackupCodes.PRIVATE_WRITE_FAILED) { vault.dropKept() }
            return if (cause == null) AutoBackupRun.Copied else AutoBackupRun.Failed(cause.code, cause.store)
        }

        /** Step 1: written whole to a private file, read again by the strict reader, and only then kept. */
        private fun makeCopy(): AutoBackupCopy {
            vault.clearProvisional()
            try {
                val written = Fingerprint()
                val summary = vault.writeProvisional { sink ->
                    source.export({ bytes -> written.update(bytes, 0, bytes.size); sink.write(bytes) }, now)
                }
                val read = Fingerprint()
                val inspection = vault.readProvisional { source.inspect(read.over(it)) }
                val copy = written.copy(now)
                if (inspection != BackupInspection.Valid(summary) || read.copy(now) != copy) {
                    throw AutoBackupRefused(AutoBackupCodes.NOT_VERIFIED, (inspection as? BackupInspection.Invalid)?.code)
                }
                vault.keepProvisional()
                return copy
            } finally {
                attempt(AutoBackupCodes.PRIVATE_WRITE_FAILED) { vault.clearProvisional() }
            }
        }

        /** Steps 2 to 4. Returns only when the destination holds [kept], byte for byte. */
        private fun deliver(kept: AutoBackupCopy) {
            val destination = checkNotNull(state.destination)
            val whole = try { vault.readKept { Fingerprint.of(it, kept) } } catch (_: Exception) { false }
            if (!whole) {
                state = state.copy(kept = null)
                throw AutoBackupRefused(AutoBackupCodes.NOT_VERIFIED, "kept")
            }
            val target = document(destination)
            val before = target.read { Fingerprint.whole(it).copy(kept.createdAtEpochMs) }
            if (before != kept) {
                if (!destination.proven && holdsAnotherCopy(target, before)) {
                    throw AutoBackupRefused(AutoBackupCodes.HOLDS_ANOTHER_COPY)
                }
                state = state.copy(attemptedSha256 = kept.sha256)
                if (!store.write(state)) throw AutoBackupRefused(AutoBackupCodes.STATE_NOT_SAVED)
                target.replace(before.bytes, kept.bytes) { sink -> vault.readKept { it.copyTo(sink) } }
                if (!readBack(target, kept)) throw AutoBackupRefused(AutoBackupCodes.READ_BACK_MISMATCH)
            }
            state = state.copy(lastGood = kept, kept = null, destination = destination.copy(proven = true))
        }

        private fun readBack(target: AutoBackupDocument, kept: AutoBackupCopy): Boolean {
            repeat(READ_BACKS) { round ->
                if (round > 0) pause()
                if (target.read { Fingerprint.of(it, kept) }) return true
            }
            return false
        }

        /**
         * A file just chosen may be the copy of another phone, or one made by hand: the system picker lets the person tap
         * it. A copy of a newer Next is a copy too. What this phone wrote there itself is not another copy.
         */
        private fun holdsAnotherCopy(target: AutoBackupDocument, before: AutoBackupCopy): Boolean {
            if (before.bytes == 0L || before.sha256 == state.attemptedSha256 || before.sha256 == state.lastGood?.sha256) return false
            return when (val inspection = target.read { source.inspect(it) }) {
                is BackupInspection.Valid -> true
                is BackupInspection.Invalid -> inspection.code in NEWER_COPY
            }
        }
    }

    private companion object {
        /** Reads of the destination after writing, with a pause between them, before it counts as different. */
        const val READ_BACKS = 3
        val NEWER_COPY = setOf(BackupCodes.FUTURE_FORMAT, BackupCodes.FUTURE_SCHEMA, BackupCodes.UNKNOWN_STORE)
    }
}

private fun ByteSource.copyTo(sink: ByteSink) {
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val n = read(buffer, 0, buffer.size)
        if (n < 0) return
        sink.write(if (n == buffer.size) buffer else buffer.copyOf(n))
    }
}

/** Length and SHA-256 of the bytes of a file, whatever they are. */
private class Fingerprint {
    private val sha = Sha256()
    private var bytes = 0L
    private var hex: String? = null

    fun update(data: ByteArray, offset: Int, length: Int) {
        sha.update(data, offset, length)
        bytes += length
    }

    /** [source], counted and hashed as it is read by someone else. */
    fun over(source: ByteSource) = ByteSource { buffer, offset, length ->
        source.read(buffer, offset, length).also { if (it > 0) update(buffer, offset, it) }
    }

    fun copy(createdAtEpochMs: Long): AutoBackupCopy =
        AutoBackupCopy(createdAtEpochMs, hex ?: sha.hex().also { hex = it }, bytes)

    companion object {
        fun whole(source: ByteSource): Fingerprint = Fingerprint().also { print ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = source.read(buffer, 0, buffer.size)
                if (n < 0) break
                print.update(buffer, 0, n)
            }
        }

        fun of(source: ByteSource, expected: AutoBackupCopy): Boolean =
            whole(source).copy(expected.createdAtEpochMs) == expected
    }
}
