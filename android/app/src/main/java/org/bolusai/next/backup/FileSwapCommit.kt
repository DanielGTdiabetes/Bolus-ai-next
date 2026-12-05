package org.bolusai.next.backup

import org.bolusai.backup.BackupCodes
import org.bolusai.backup.BackupParticipant
import org.bolusai.backup.BackupRejected
import org.bolusai.backup.Occupancy
import org.bolusai.backup.RestoreCommit
import org.bolusai.backup.StoreStage
import java.io.File
import java.io.FileOutputStream

/**
 * Puts the restored stores in place all at once or not at all (ADR 0063). A journal is written before the first file
 * moves; every original file (empty, since restore only runs on a phone without data) is moved aside, each staging
 * file takes its name, the originals are checked again for writes that raced the swap, and the preferences are
 * written. Any failure moves everything back. A process that dies halfway leaves the journal, and [recover] undoes or
 * finishes the swap before any store is opened again.
 */
internal class FileSwapCommit(
    private val journal: File,
    private val preferenceFiles: Map<String, PreferencesParticipant>,
    private val ops: FileOps = FileOps.Default,
) : RestoreCommit {
    private class Entry(val real: File, val aside: File, val staged: File, val hadOriginal: Boolean)

    override fun commit(stages: List<Pair<BackupParticipant, StoreStage>>) {
        val databases = stages.mapNotNull { it.second as? DatabaseParticipant.Stage }
        val preferences = stages.mapNotNull { it.second as? PreferencesParticipant.Stage }
        check(databases.size + preferences.size == stages.size) { "backup.unknown_stage" }
        val entries = databases.map {
            Entry(it.real, File(it.real.parentFile, DatabaseParticipant.ASIDE + it.real.name), it.staged, it.real.exists())
        }
        writeJournal(entries, preferences.map { it.participant.id }, committed = false)
        try {
            for (entry in entries) {
                SqlFiles.delete(ops, entry.aside)
                if (entry.hadOriginal) SqlFiles.move(ops, entry.real, entry.aside)
                SqlFiles.move(ops, entry.staged, entry.real)
            }
            // A write that reached an original while it was moved aside would be lost: refuse instead.
            databases.zip(entries).forEach { (stage, entry) ->
                if (entry.hadOriginal && stage.participant.occupancyOf(entry.aside) == Occupancy.HAS_DATA) {
                    throw BackupRejected(BackupCodes.WRITTEN_DURING_RESTORE, stage.participant.id)
                }
            }
            preferences.forEach { if (!it.apply()) throw BackupRejected(BackupCodes.COMMIT_FAILED, it.participant.id) }
            writeJournal(entries, preferences.map { it.participant.id }, committed = true)
        } catch (e: Exception) {
            try {
                rollback(entries)
                preferences.forEach { it.revert() }
                ops.delete(journal)
            } catch (_: Exception) {
                // The journal stays: recover() finishes the rollback before any store is opened again.
            }
            throw e as? BackupRejected ?: BackupRejected(BackupCodes.COMMIT_FAILED, detail = e::class.simpleName)
        }
        cleanUp(entries)
    }

    private fun rollback(entries: List<Entry>) {
        for (entry in entries.reversed()) {
            if (!entry.hadOriginal) {
                // There was no file: whatever is under the name now came from the copy.
                SqlFiles.delete(ops, entry.real)
            } else {
                // The main file moves last, so an original main file aside means the whole original is there and
                // whatever is under the name came from the copy. Companions aside without it go back next to it.
                if (entry.aside.exists()) SqlFiles.delete(ops, entry.real)
                SqlFiles.move(ops, entry.aside, entry.real)
            }
            SqlFiles.delete(ops, entry.staged)
        }
    }

    private fun cleanUp(entries: List<Entry>) {
        try {
            entries.forEach { SqlFiles.delete(ops, it.aside) }
            ops.delete(journal)
        } catch (_: Exception) {
            // Only empty originals and the journal are left; recover() removes them later.
        }
    }

    private fun writeJournal(entries: List<Entry>, preferences: List<String>, committed: Boolean) {
        val text = buildString {
            appendLine(HEADER)
            entries.forEach { appendLine("db|${it.real.path}|${it.aside.path}|${it.staged.path}|${if (it.hadOriginal) 1 else 0}") }
            preferences.forEach { appendLine("prefs|$it") }
            if (committed) appendLine(COMMITTED)
        }
        val temporary = File(journal.path + ".tmp")
        FileOutputStream(temporary).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        ops.rename(temporary, journal)
    }

    /**
     * Run before any store is opened: a journal left by a process that died during the swap is finished. Committed,
     * only the empty originals are removed; otherwise every file goes back and the restored preferences are cleared.
     */
    fun recover() {
        File(journal.path + ".tmp").delete()
        if (!journal.exists()) return
        val lines = journal.readLines(Charsets.UTF_8)
        if (lines.firstOrNull() != HEADER) return
        val entries = lines.filter { it.startsWith("db|") }.map { line ->
            val p = line.split('|')
            Entry(File(p[1]), File(p[2]), File(p[3]), p[4] == "1")
        }
        if (lines.lastOrNull() == COMMITTED) {
            cleanUp(entries)
            return
        }
        rollback(entries)
        lines.filter { it.startsWith("prefs|") }.forEach { preferenceFiles[it.removePrefix("prefs|")]?.clear() }
        ops.delete(journal)
    }

    companion object {
        const val JOURNAL = "backup-restore.journal"
        private const val HEADER = "bolus-ai-next-restore-journal 1"
        private const val COMMITTED = "committed"
    }
}
