package org.bolusai.next.backup

import org.bolusai.backup.AutoBackup
import org.bolusai.backup.AutoBackupCodes
import org.bolusai.backup.AutoBackupDocument
import org.bolusai.backup.AutoBackupRules
import org.bolusai.backup.AutoBackupRun
import org.bolusai.backup.AutoBackupSource
import org.bolusai.backup.AutoBackupState
import org.bolusai.backup.AutoBackupStateRead
import org.bolusai.backup.AutoBackupStateStore
import org.bolusai.backup.AutoBackupVault
import org.bolusai.backup.LocalDays

/** Where the document of the automatic copy lives: the system's document providers, or a fake in the tests. */
internal interface AutoBackupPlace {
    /** Keeps the right to open [address] after a restart; the stable code of the cause when the system refuses. */
    fun keep(address: String): String?
    fun release(address: String)
    fun name(address: String): String?
    fun document(address: String): AutoBackupDocument
}

/** Everything the automatic copy needs from outside, injected whole. */
internal class AutoBackupPorts(
    val store: AutoBackupStateStore,
    val source: AutoBackupSource,
    val vault: AutoBackupVault,
    val place: AutoBackupPlace,
    val days: LocalDays,
    /** True while the files of a restore a dead process left halfway wait to be finished or undone. */
    val restoreUnfinished: () -> Boolean,
    val pause: () -> Unit,
)

/**
 * What the person and the phone ask of the automatic copy (ADR 0116), independent of Android. Every call comes from one
 * thread, so a choice never crosses a copy in progress and the state has a single writer.
 */
internal class AutoBackupControl(
    private val ports: AutoBackupPorts,
    /** True while a restore runs in this process. */
    private val restoring: () -> Boolean,
    private val working: () -> Unit = {},
) {
    fun read(): AutoBackupStateRead = ports.store.read()

    fun run(nowEpochMs: Long, force: Boolean = false): AutoBackupRun {
        settleRestore()
        return AutoBackup(ports.store, ports.source, ports.vault, { ports.place.document(it.address) }, ports.days,
            { restoring() || ports.restoreUnfinished() }, ports.pause, working).run(nowEpochMs, force)
    }

    /** The document the person has just chosen: on, and the copy made now. */
    fun choose(address: String, nowEpochMs: Long): AutoBackupRun {
        if (restoring()) return AutoBackupRun.Failed(AutoBackupCodes.RESTORE_PENDING)
        settleRestore()
        // A state that cannot be read is replaced by this choice: it is the way out the person has.
        val before = (ports.store.read() as? AutoBackupStateRead.Loaded)?.state ?: AutoBackupState()
        ports.place.keep(address)?.let { return AutoBackupRun.Failed(it) }
        if (!ports.store.write(before.choosing(address, ports.place.name(address), nowEpochMs))) {
            if (before.destination?.address != address) ports.place.release(address)
            return AutoBackupRun.Failed(AutoBackupCodes.STATE_NOT_SAVED)
        }
        before.destination?.address?.takeIf { it != address }?.let(ports.place::release)
        return run(nowEpochMs, force = true)
    }

    /** Off; null when stored, else the code. The document stays where it is, with its last copy. */
    fun turnOff(): String? {
        val state = (ports.store.read() as? AutoBackupStateRead.Loaded)?.state ?: AutoBackupState()
        if (!ports.store.write(state.turnedOff())) return AutoBackupCodes.STATE_NOT_SAVED
        forget(state)
        return null
    }

    /** Records and returns the state to say in the notice, at most once a day; null when there is nothing to say. */
    fun takeNotice(nowEpochMs: Long): AutoBackupState? {
        val state = (ports.store.read() as? AutoBackupStateRead.Loaded)?.state ?: return null
        if (!AutoBackupRules.noticeDue(state, nowEpochMs, ports.days)) return null
        // Recorded before it is shown: a failure after this point never shows it twice in a day.
        return state.takeIf { ports.store.write(it.copy(noticedAtEpochMs = nowEpochMs)) }
    }

    /** True when a notice on screen is no longer true: off, or a good copy since. */
    fun noticeOver(nowEpochMs: Long): Boolean {
        val state = (ports.store.read() as? AutoBackupStateRead.Loaded)?.state ?: return false
        val since = AutoBackupRules.withoutCopySince(state, nowEpochMs)
        return !state.active || since == null || nowEpochMs - since < AutoBackupRules.NOTICE_AFTER_MS
    }

    fun nextAlarm(nowEpochMs: Long): Long? =
        (ports.store.read() as? AutoBackupStateRead.Loaded)?.state?.let { AutoBackupRules.nextAlarm(it, nowEpochMs, ports.days) }

    /** Before a restore touches any file: null when marked, else the code that refuses the restore. */
    fun beginRestore(): String? {
        val state = (ports.store.read() as? AutoBackupStateRead.Loaded)?.state ?: AutoBackupState()
        return if (ports.store.write(state.copy(restoreMarked = true))) null else AutoBackupCodes.STATE_NOT_SAVED
    }

    /** After it: nothing replaced leaves everything as it was; otherwise off until a file is chosen again. */
    fun endRestore(restored: Boolean?) {
        val state = (ports.store.read() as? AutoBackupStateRead.Loaded)?.state
        if (restored == false && state != null) ports.store.write(state.copy(restoreMarked = false)) else turnOffAfterRestore(state)
    }

    /** The mark of a restore whose process died: whether it was put in place is not known here, so it counts as done. */
    private fun settleRestore() {
        if (restoring() || ports.restoreUnfinished()) return
        val state = (ports.store.read() as? AutoBackupStateRead.Loaded)?.state ?: return
        if (state.restoreMarked) turnOffAfterRestore(state)
    }

    private fun turnOffAfterRestore(state: AutoBackupState?) {
        // Not stored, the mark stays and keeps the copy off; the next run settles it.
        if (ports.store.write(AutoBackupState.AFTER_RESTORE)) state?.let(::forget)
    }

    private fun forget(state: AutoBackupState) {
        try {
            ports.vault.dropKept()
            ports.vault.clearProvisional()
        } catch (_: Exception) {
            // A file left in the private folder is replaced by the next copy.
        }
        state.destination?.let { ports.place.release(it.address) }
    }
}
