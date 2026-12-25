package org.bolusai.next.backup

import android.content.Context
import androidx.core.content.edit
import org.bolusai.backup.BackupFormat
import org.bolusai.backup.BackupHeader
import org.bolusai.backup.BackupInspection
import org.bolusai.backup.BackupSummary
import org.bolusai.backup.ByteSink
import org.bolusai.backup.ByteSource
import org.bolusai.backup.LocalBackup
import org.bolusai.backup.RestoreOutcome
import org.bolusai.next.ui.LocalBackupOperations
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Barrier for instrumentation, like the storage guards of every store: once the test runner activates it, the backup
 * can only be built over prefixed test files, never over the real stores of the phone.
 */
internal object LocalBackupGuard {
    const val REAL_STORES_DENIED = "local_backup.real_stores_denied_in_instrumentation"

    @Volatile
    var active = false
        private set

    fun activateForInstrumentation() {
        active = true
    }

    fun check(prefix: String) {
        check(!active || prefix.isNotEmpty()) { REAL_STORES_DENIED }
    }
}

/**
 * The stores of the app as backup participants, over the files in [databaseDir] (ADR 0070). Independent of Android
 * except for what [driver], [openWithStore] and [preferenceFile] provide, so the JVM tests run it over real SQLite files.
 */
internal class BackupStores(
    private val databaseDir: File,
    databases: List<BackupRegistry.DatabaseSpec>,
    preferences: List<BackupRegistry.PreferencesSpec>,
    driver: SqlDriver,
    openWithStore: (BackupRegistry.DatabaseSpec, String) -> Unit,
    preferenceFile: (String) -> PreferenceFile,
    private val ops: FileOps = FileOps.Default,
    private val prefix: String = "",
) {
    val databaseParticipants = databases.map { spec ->
        DatabaseParticipant(spec.id, databaseDir, prefix + spec.fileName, spec.schemaVersion, driver,
            { name -> openWithStore(spec, name) }, ops, spec.selfWritten)
    }
    val preferenceParticipants = preferences.map { spec ->
        PreferencesParticipant(spec.id, prefix + spec.fileName, spec.keys, preferenceFile(prefix + spec.fileName))
    }
    private val backup = LocalBackup(databaseParticipants + preferenceParticipants)
    private val swap get() = FileSwapCommit(File(databaseDir, prefix + FileSwapCommit.JOURNAL), preferenceParticipants.associateBy { it.id }, ops)

    /** Finishes a restore a dead process left halfway. Run before any store is opened. */
    fun recover() {
        if (databaseDir.isDirectory) swap.recover()
    }

    fun export(sink: ByteSink, header: BackupHeader): BackupSummary = backup.export(sink, header)

    fun inspect(source: ByteSource): BackupInspection = backup.inspect(source)

    fun occupied(): List<String> = backup.occupied()

    fun restore(open: () -> ByteSource): RestoreOutcome {
        databaseDir.mkdirs()
        return backup.restore(open, swap)
    }
}

/**
 * A part of the app that must know a restore is replacing its files (ADR 0092, review S1): [begin] runs before any file
 * is touched and may refuse the restore with a stable code; [end] runs after it with `true` (the files were replaced),
 * `false` (nothing was replaced) or `null` (unknown: the restore threw).
 */
internal interface RestoreParticipant {
    /** What a refusal is reported under, as the store of the backup. */
    val id: String get() = EXTERNAL_WRITES

    fun begin(): String?
    fun end(restored: Boolean?)

    companion object {
        /** The id a refusal of the external writes is reported under, as the store of the backup. */
        const val EXTERNAL_WRITES = "external-sync"
    }
}

/** Runs a restore between [RestoreParticipant.begin] and [RestoreParticipant.end]; pure, so the JVM tests check it. */
internal object GuardedRestore {
    fun run(participant: RestoreParticipant, restore: () -> RestoreOutcome): RestoreOutcome {
        participant.begin()?.let { return RestoreOutcome.Rejected(it, listOf(participant.id)) }
        var restored: Boolean? = null
        try {
            return restore().also { restored = it is RestoreOutcome.Restored }
        } finally {
            participant.end(restored)
        }
    }
}

internal fun OutputStream.asSink(): ByteSink = ByteSink { bytes -> write(bytes) }

internal fun InputStream.asSource(): ByteSource = ByteSource { buffer, offset, length -> read(buffer, offset, length) }

/** The backup of this phone: the registry over the app's real files, and the record of the last copy made. */
internal class LocalBackups(
    context: Context,
    private val prefix: String = "",
    /** ADR 0092: the external writes stop and are turned off around a restore. */
    private val externalWrites: RestoreParticipant = org.bolusai.next.externalsync.ExternalSync.restoreParticipant(context),
    /** ADR 0116: so does the automatic copy. */
    private val automaticCopy: RestoreParticipant = AutoBackups.restoreParticipant(context),
) : LocalBackupOperations {
    private val app = context.applicationContext
    private val record = app.getSharedPreferences(prefix + PREFERENCES, Context.MODE_PRIVATE)

    init { LocalBackupGuard.check(prefix) }

    val stores: BackupStores = BackupStores(
        databaseDir = app.getDatabasePath(prefix + "probe").parentFile!!,
        databases = BackupRegistry.databases,
        preferences = BackupRegistry.preferences,
        driver = AndroidSqlDriver,
        openWithStore = { spec, name -> spec.open(app, name) },
        preferenceFile = { name -> SharedPreferencesFile(app, name) },
        prefix = prefix,
    )

    private fun appVersion(): String = try {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: UNKNOWN_VERSION
    } catch (_: Exception) {
        UNKNOWN_VERSION
    }

    /** Writes the copy to [out] and remembers when; a copy that failed is not remembered. */
    override fun export(out: OutputStream, nowEpochMs: Long): BackupSummary {
        val buffered = BufferedOutputStream(out)
        val summary = stores.export(buffered.asSink(), BackupHeader(BackupFormat.VERSION, appVersion(), nowEpochMs))
        buffered.flush()
        record.edit(commit = true) { putLong(LAST_EXPORT, nowEpochMs) }
        return summary
    }

    /** ADR 0116: the same file for the automatic copy, which keeps its own record of when. */
    fun exportAutomatic(sink: ByteSink, nowEpochMs: Long): BackupSummary =
        stores.export(sink, BackupHeader(BackupFormat.VERSION, appVersion(), nowEpochMs))

    override fun lastExportEpochMs(): Long? = if (record.contains(LAST_EXPORT)) record.getLong(LAST_EXPORT, 0) else null

    override fun occupied(): List<String> = stores.occupied()

    override fun inspect(open: () -> InputStream): BackupInspection =
        open().use { stores.inspect(BufferedInputStream(it).asSource()) }

    /**
     * Restores the copy [open] reads twice (validation, then staging). On success the app must restart at once: the
     * open stores of the running screens still point at the files that were moved aside.
     */
    override fun restore(open: () -> InputStream): RestoreOutcome {
        val streams = ArrayList<InputStream>()
        try {
            val outcome = GuardedRestore.run(externalWrites) {
                GuardedRestore.run(automaticCopy) {
                    stores.restore { BufferedInputStream(open()).also { streams += it }.asSource() }
                }
            }
            if (outcome is RestoreOutcome.Restored) {
                record.edit(commit = true) {
                    putLong(RESTORED_FROM, outcome.summary.header.createdAtEpochMs)
                    putBoolean(RESCHEDULE, true)
                }
            }
            return outcome
        } finally {
            streams.forEach { runCatching { it.close() } }
        }
    }

    /** Date of the copy restored on this phone, to tell the user after the restart; null when none was. */
    override fun restoredFromEpochMs(): Long? = if (record.contains(RESTORED_FROM)) record.getLong(RESTORED_FROM, 0) else null

    /** True once after a restore: reminders and local alerts must be scheduled again from the restored stores. */
    fun takeReschedule(): Boolean {
        if (!record.getBoolean(RESCHEDULE, false)) return false
        record.edit(commit = true) { remove(RESCHEDULE) }
        return true
    }

    fun recover() = stores.recover()

    companion object {
        /** The backup of the phone; under instrumentation an object that refuses every operation with its cause. */
        fun forApp(context: Context): LocalBackupOperations =
            if (LocalBackupGuard.active) UnavailableLocalBackups else LocalBackups(context)

        /** Run first in the activity, before any store is opened: finishes a restore a dead process left halfway. */
        fun recoverApp(context: Context) {
            if (!LocalBackupGuard.active) LocalBackups(context).recover()
        }

        /** True once after a restore, to schedule reminders and alerts again from the restored stores. */
        fun takeRescheduleApp(context: Context): Boolean = !LocalBackupGuard.active && LocalBackups(context).takeReschedule()

        const val PREFERENCES = "local-backup"
        private const val LAST_EXPORT = "last_export_epoch_ms"
        private const val RESTORED_FROM = "restored_from_epoch_ms"
        private const val RESCHEDULE = "reschedule_pending"
        private const val UNKNOWN_VERSION = "unknown"
    }
}

/** Instrumentation without an injected backup: nothing is read or written, and each operation says why. */
internal object UnavailableLocalBackups : LocalBackupOperations {
    override fun lastExportEpochMs(): Long? = null
    override fun restoredFromEpochMs(): Long? = null
    override fun export(out: OutputStream, nowEpochMs: Long): BackupSummary = deny()
    override fun inspect(open: () -> InputStream): BackupInspection = deny()
    override fun occupied(): List<String> = deny()
    override fun restore(open: () -> InputStream): RestoreOutcome = deny()

    private fun deny(): Nothing = throw IllegalStateException(LocalBackupGuard.REAL_STORES_DENIED)
}