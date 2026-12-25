package org.bolusai.next.backup

import org.bolusai.backup.AutoBackupCodes
import org.bolusai.backup.AutoBackupCopy
import org.bolusai.backup.AutoBackupDestination
import org.bolusai.backup.AutoBackupFailure
import org.bolusai.backup.AutoBackupState
import org.bolusai.backup.AutoBackupStateRead
import org.bolusai.backup.AutoBackupStateStore
import org.bolusai.backup.AutoBackupVault
import org.bolusai.backup.ByteSink
import org.bolusai.backup.ByteSource
import org.bolusai.backup.LocalDays
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.util.Properties

/** The private folder of the automatic copy (ADR 0116). In the app, under `noBackupFilesDir`: the system never copies it. */
internal class AutoBackupFolder(private val dir: File, private val ops: FileOps = FileOps.Default) {
    fun file(name: String) = File(dir, name)

    /** Writes the whole of [name]; when it returns the bytes are on disk. */
    fun <T> write(name: String, block: (OutputStream) -> T): T {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("auto_backup.no_folder")
        FileOutputStream(file(name)).use { raw ->
            val out = BufferedOutputStream(raw)
            val result = block(out)
            out.flush()
            raw.fd.sync()
            return result
        }
    }

    /** [from] takes the place of [to] in one step. */
    fun replace(from: String, to: String) = ops.rename(file(from), file(to))

    fun delete(name: String) = ops.delete(file(name))

    companion object {
        /** Name of the folder; it is also the name the backup registry leaves it out by. */
        const val NAME = "auto-backup"
    }
}

/** The provisional and the kept copy as two files of the private folder. */
internal class FileAutoBackupVault(private val folder: AutoBackupFolder) : AutoBackupVault {
    override fun <T> writeProvisional(block: (ByteSink) -> T): T = folder.write(PROVISIONAL) { block(it.asSink()) }
    override fun <T> readProvisional(block: (ByteSource) -> T): T = read(PROVISIONAL, block)
    override fun keepProvisional() = folder.replace(PROVISIONAL, KEPT)
    override fun <T> readKept(block: (ByteSource) -> T): T = read(KEPT, block)
    override fun clearProvisional() = folder.delete(PROVISIONAL)
    override fun dropKept() = folder.delete(KEPT)

    private fun <T> read(name: String, block: (ByteSource) -> T): T =
        BufferedInputStream(FileInputStream(folder.file(name))).use { block(it.asSource()) }

    companion object {
        const val PROVISIONAL = "copy.provisional"
        const val KEPT = "copy.kept"
    }
}

/**
 * [AutoBackupState] as a small private file, replaced whole. An absent file is «never turned on»; one that cannot be
 * read or does not hold a coherent state is unknown, never «off».
 */
internal class FileAutoBackupStateStore(private val folder: AutoBackupFolder) : AutoBackupStateStore {
    override fun read(): AutoBackupStateRead {
        val file = folder.file(FILE)
        if (!file.exists()) return AutoBackupStateRead.Loaded(AutoBackupState())
        return try {
            val values = Properties().apply { FileInputStream(file).use(::load) }
            AutoBackupStateRead.Loaded(state(values.stringPropertyNames().associateWith(values::getProperty)))
        } catch (_: IOException) {
            AutoBackupStateRead.Failed(AutoBackupCodes.STATE_UNREADABLE)
        } catch (_: RuntimeException) {
            AutoBackupStateRead.Failed(AutoBackupCodes.STATE_UNREADABLE)
        }
    }

    override fun write(state: AutoBackupState): Boolean = try {
        val values = Properties().apply { values(state).forEach { (key, value) -> setProperty(key, value) } }
        folder.write(TEMPORARY) { values.store(it, null) }
        folder.replace(TEMPORARY, FILE)
        true
    } catch (_: IOException) {
        false
    } catch (_: RuntimeException) {
        false
    }

    private fun values(state: AutoBackupState): Map<String, String> = buildMap {
        put("version", VERSION)
        put("enabled", state.enabled.toString())
        put("restore_marked", state.restoreMarked.toString())
        put("off_after_restore", state.offAfterRestore.toString())
        state.destination?.let { destination ->
            put("destination.address", destination.address)
            destination.name?.let { put("destination.name", it) }
            put("destination.chosen_at_ms", destination.chosenAtEpochMs.toString())
            put("destination.proven", destination.proven.toString())
        }
        copy("last_good", state.lastGood)
        copy("kept", state.kept)
        state.attemptedSha256?.let { put("attempted_sha256", it) }
        state.startedAtEpochMs?.let { put("started_at_ms", it.toString()) }
        state.failure?.let { failure ->
            put("failure.code", failure.code)
            failure.store?.let { put("failure.store", it) }
            put("failure.since_ms", failure.sinceEpochMs.toString())
            put("failure.last_attempt_ms", failure.lastAttemptEpochMs.toString())
        }
        state.noticedAtEpochMs?.let { put("noticed_at_ms", it.toString()) }
    }

    private fun MutableMap<String, String>.copy(key: String, copy: AutoBackupCopy?) {
        if (copy == null) return
        put("$key.created_at_ms", copy.createdAtEpochMs.toString())
        put("$key.sha256", copy.sha256)
        put("$key.bytes", copy.bytes.toString())
    }

    /** Throws for a missing or malformed value: half a state is not a state. */
    private fun state(values: Map<String, String>): AutoBackupState {
        fun text(key: String) = requireNotNull(values[key]) { key }
        fun flag(key: String) = text(key).toBooleanStrict()
        fun copy(key: String) = values["$key.sha256"]?.let {
            require(SHA256.matches(it)) { key }
            AutoBackupCopy(text("$key.created_at_ms").toLong(), it, text("$key.bytes").toLong())
        }
        require(text("version") == VERSION) { "version" }
        return AutoBackupState(
            enabled = flag("enabled"),
            destination = values["destination.address"]?.let {
                AutoBackupDestination(it, values["destination.name"], text("destination.chosen_at_ms").toLong(), flag("destination.proven"))
            },
            lastGood = copy("last_good"),
            kept = copy("kept"),
            attemptedSha256 = values["attempted_sha256"]?.also { require(SHA256.matches(it)) { "attempted_sha256" } },
            startedAtEpochMs = values["started_at_ms"]?.toLong(),
            failure = values["failure.code"]?.let {
                AutoBackupFailure(it, values["failure.store"], text("failure.since_ms").toLong(), text("failure.last_attempt_ms").toLong())
            },
            noticedAtEpochMs = values["noticed_at_ms"]?.toLong(),
            restoreMarked = flag("restore_marked"),
            offAfterRestore = flag("off_after_restore"),
        )
    }

    companion object {
        const val FILE = "state.properties"
        private const val TEMPORARY = "state.provisional"
        private const val VERSION = "1"
        private val SHA256 = Regex("[0-9a-f]{64}")
    }
}

/** The local calendar in the zone the phone has at each call. */
internal class ZoneDays(private val zone: () -> ZoneId) : LocalDays {
    private fun date(epochMs: Long) = Instant.ofEpochMilli(epochMs).atZone(zone()).toLocalDate()
    override fun day(epochMs: Long): String = date(epochMs).toString()
    override fun nextDayStart(epochMs: Long): Long = date(epochMs).plusDays(1).atStartOfDay(zone()).toInstant().toEpochMilli()
}
