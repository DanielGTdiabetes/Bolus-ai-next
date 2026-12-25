package org.bolusai.next.backup

import org.bolusai.backup.BackupCodes
import org.bolusai.backup.BackupFormat
import org.bolusai.backup.BackupParticipant
import org.bolusai.backup.BackupRejected
import org.bolusai.backup.BackupValue
import org.bolusai.backup.BackupWriter
import org.bolusai.backup.Occupancy
import org.bolusai.backup.SqlConnection
import org.bolusai.backup.SqlLoader
import org.bolusai.backup.SqlObject
import org.bolusai.backup.SqlStores
import org.bolusai.backup.StoreKind
import org.bolusai.backup.StoreStage
import org.bolusai.backup.StoreSummary
import java.io.File

/**
 * A local SQLite store in the backup (ADR 0070). Export copies the file as it is; restore builds a staging file next
 * to it, lets the store itself open that file ([openWithStore]: its own migrations, schema verification and a read)
 * and compares its schema with a file the store creates from nothing. Only [FileSwapCommit] puts it in place.
 */
internal class DatabaseParticipant(
    override val id: String,
    private val dir: File,
    val fileName: String,
    override val schemaVersion: Int,
    private val driver: SqlDriver,
    /** Opens [fileName]-like names in [dir] with the store's own code; throws when the store refuses the file. */
    private val openWithStore: (String) -> Unit,
    val ops: FileOps = FileOps.Default,
    /** Next writes it on its own just by being opened: its rows never keep a copy from being restored (ADR 0123). */
    private val selfWritten: Boolean = false,
) : BackupParticipant {
    override val kind = StoreKind.SQLITE

    val file: File get() = File(dir, fileName)
    private val stagingFile: File get() = File(dir, STAGING + fileName)
    private val baselineFile: File get() = File(dir, BASELINE + fileName)

    override fun export(writer: BackupWriter): StoreSummary? =
        if (!file.exists()) null else driver.open(file, OpenMode.READ).use { SqlStores.export(it, id, schemaVersion, writer) }

    override fun occupancy(): Occupancy = occupancyOf(file)

    /** Empty when the file is absent or holds only what the store writes on creating it. */
    fun occupancyOf(target: File): Occupancy {
        if (selfWritten || !target.exists()) return Occupancy.EMPTY
        return try {
            withBaseline { baseline ->
                driver.open(target, OpenMode.READ).use {
                    if (SqlStores.holdsOnlyBaseline(it, baseline)) Occupancy.EMPTY else Occupancy.HAS_DATA
                }
            }
        } catch (e: BackupRejected) {
            throw e
        } catch (e: RuntimeException) {
            throw BackupRejected(BackupCodes.STORE_UNREADABLE, id, e::class.simpleName)
        }
    }

    private fun <T> withBaseline(block: (SqlConnection) -> T): T {
        SqlFiles.delete(ops, baselineFile)
        try {
            openWithStore(baselineFile.name)
            return driver.open(baselineFile, OpenMode.READ).use(block)
        } finally {
            SqlFiles.delete(ops, baselineFile)
        }
    }

    override fun stage(schemaVersion: Int, objects: List<SqlObject>): StoreStage {
        SqlFiles.delete(ops, stagingFile)
        val connection = driver.open(stagingFile, OpenMode.CREATE)
        val loader = try {
            SqlLoader(connection, id, schemaVersion, objects)
        } catch (e: RuntimeException) {
            connection.close()
            SqlFiles.delete(ops, stagingFile)
            throw BackupRejected(BackupCodes.STAGING_FAILED, id, e::class.simpleName)
        }
        return Stage(connection, loader)
    }

    /** A store rebuilt in its staging file. */
    inner class Stage(private val connection: SqlConnection, private val loader: SqlLoader) : StoreStage {
        private var open = true
        val participant: DatabaseParticipant get() = this@DatabaseParticipant
        val staged: File get() = stagingFile
        val real: File get() = file

        override fun beginTable(name: String, columns: List<String>) = loader.beginTable(name, columns)
        override fun row(values: List<BackupValue>) = loader.row(values)
        override fun endTable() = loader.endTable()

        override fun complete() {
            try {
                loader.finish()
                close()
                // The store's own code: migrations of an earlier version, its schema verification and a full read.
                openWithStore(stagingFile.name)
                val shape = driver.open(stagingFile, OpenMode.READ).use { SqlStores.shape(it) }
                if (withBaseline { SqlStores.shape(it) } != shape) throw BackupRejected(BackupCodes.STAGING_FAILED, id, "schema")
            } catch (e: BackupRejected) {
                throw BackupRejected(BackupCodes.STAGING_FAILED, id, e.message)
            } catch (e: RuntimeException) {
                throw BackupRejected(BackupCodes.STAGING_FAILED, id, e::class.simpleName)
            }
        }

        private fun close() {
            if (open) {
                open = false
                connection.close()
            }
        }

        override fun discard() {
            loader.abort()
            close()
            SqlFiles.delete(ops, stagingFile)
        }
    }

    companion object {
        const val STAGING = "backup-staging-"
        const val BASELINE = "backup-baseline-"
        const val ASIDE = "backup-aside-"
    }
}

/** The private preferences file of the app a [PreferencesParticipant] reads and writes. */
internal interface PreferenceFile {
    fun read(): Map<String, Any?>

    /** Writes [values] durably; false when they were not stored. */
    fun write(values: Map<String, Any>): Boolean

    fun clear(): Boolean
}

/**
 * A preferences file in the backup (ADR 0070): only the [keys] declared here, each with its type. A key the file holds
 * and the declaration lacks fails the export, so a new preference is never dropped silently.
 */
internal class PreferencesParticipant(
    override val id: String,
    val fileName: String,
    private val keys: Map<String, String>,
    private val preferences: PreferenceFile,
) : BackupParticipant {
    override val kind = StoreKind.PREFERENCES
    override val schemaVersion = 1

    init { require(keys.values.all { it in BackupFormat.PREFERENCE_TYPES }) { "backup.preference_type" } }

    private fun typeOf(value: Any?): String? = when (value) {
        is String -> "string"
        is Boolean -> "boolean"
        is Int -> "int"
        is Long -> "long"
        is Float -> "float"
        else -> null
    }

    override fun export(writer: BackupWriter): StoreSummary? {
        val values = preferences.read()
        if (values.isEmpty()) return null
        values.forEach { (key, value) ->
            if (keys[key] == null || keys[key] != typeOf(value)) throw BackupRejected(BackupCodes.EXPORT_UNSUPPORTED, id, key)
        }
        writer.beginStore(id, kind, schemaVersion, emptyList())
        writer.beginTable(BackupFormat.ENTRIES, BackupFormat.PREFERENCE_COLUMNS)
        values.toSortedMap().forEach { (key, value) ->
            writer.row(listOf(BackupValue.Text(key), BackupValue.Text(typeOf(value)!!), when (value) {
                is String -> BackupValue.Text(value)
                is Boolean -> BackupValue.Integer(if (value) 1 else 0)
                is Int -> BackupValue.Integer(value.toLong())
                is Long -> BackupValue.Integer(value)
                is Float -> BackupValue.Real(value.toString())
                else -> error("unreachable")
            }))
        }
        writer.endTable()
        return writer.endStore()
    }

    override fun occupancy(): Occupancy = try {
        if (preferences.read().isEmpty()) Occupancy.EMPTY else Occupancy.HAS_DATA
    } catch (e: RuntimeException) {
        throw BackupRejected(BackupCodes.STORE_UNREADABLE, id, e::class.simpleName)
    }

    override fun stage(schemaVersion: Int, objects: List<SqlObject>): StoreStage = Stage()

    /** Values kept in memory until [FileSwapCommit] writes them. */
    inner class Stage : StoreStage {
        private val values = LinkedHashMap<String, Any>()
        val participant: PreferencesParticipant get() = this@PreferencesParticipant

        override fun beginTable(name: String, columns: List<String>) = Unit

        override fun row(values: List<BackupValue>) {
            val key = (values[0] as BackupValue.Text).value
            val type = (values[1] as BackupValue.Text).value
            if (keys[key] != type) throw BackupRejected(BackupCodes.STAGING_FAILED, id, key)
            this.values[key] = when (val value = values[2]) {
                is BackupValue.Text -> value.value
                is BackupValue.Integer -> when (type) {
                    "boolean" -> value.value == 1L
                    "int" -> value.value.toInt()
                    else -> value.value
                }
                is BackupValue.Real -> value.literal.toFloat()
                else -> throw BackupRejected(BackupCodes.STAGING_FAILED, id, key)
            }
        }

        override fun endTable() = Unit
        override fun complete() = Unit
        override fun discard() = Unit

        fun apply(): Boolean = preferences.write(values)
        fun revert(): Boolean = preferences.clear()
    }

    fun clear(): Boolean = preferences.clear()
}
