package org.bolusai.backup

/** One stored value, typed as SQLite stores it (ADR 0063). Nothing is converted, rounded or reinterpreted. */
sealed interface BackupValue {
    data object Null : BackupValue
    data class Integer(val value: Long) : BackupValue
    data class Text(val value: String) : BackupValue

    /** A floating point value kept as its decimal literal, so the hash does not depend on how a platform prints it. */
    data class Real(val literal: String) : BackupValue {
        init { require(REAL.matches(literal) && literal.toDouble().isFinite()) { BackupCodes.INVALID_STRUCTURE } }

        companion object {
            private val REAL = Regex("-?[0-9]+(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
            fun of(value: Double): Real = Real(value.toString())
        }
    }

    class Blob(val bytes: ByteArray) : BackupValue {
        override fun equals(other: Any?): Boolean = other is Blob && other.bytes.contentEquals(bytes)
        override fun hashCode(): Int = bytes.contentHashCode()
        override fun toString(): String = "Blob(${bytes.size})"
    }
}

/** How a participant keeps its data: a SQLite file or a small set of declared preferences. */
enum class StoreKind(val code: String) {
    SQLITE("sqlite"), PREFERENCES("preferences");

    companion object {
        fun of(code: String): StoreKind? = entries.firstOrNull { it.code == code }
    }
}

/** One schema object of a SQLite store, with the SQL text SQLite keeps for it in `sqlite_master`. */
data class SqlObject(val type: String, val name: String, val table: String, val sql: String)

/** The header of a backup file. */
data class BackupHeader(val formatVersion: Int, val appVersion: String, val createdAtEpochMs: Long)

/** What a validated store section holds: its identity, its schema version, its row count and its content hash. */
data class StoreSummary(val id: String, val kind: StoreKind, val schemaVersion: Int, val rows: Long, val sha256: String)

/** Everything validated in a backup file: shown to the user before restoring (ADR 0063). */
data class BackupSummary(val header: BackupHeader, val stores: List<StoreSummary>)

/** A backup file or a restore refused with a stable code; [store] names the store concerned when there is one. */
class BackupRejected(val code: String, val store: String? = null, detail: String? = null) :
    RuntimeException(listOfNotNull(code, store, detail).joinToString(": "))

/** Stable codes of ADR 0063. They are shown as causes and kept in tests; never renamed. */
object BackupCodes {
    const val TRUNCATED = "backup.file.truncated"
    const val MALFORMED = "backup.file.malformed"
    const val NOT_A_BACKUP = "backup.file.not_a_backup"
    const val TRAILING_DATA = "backup.file.trailing_data"
    const val FUTURE_FORMAT = "backup.format.future_version"
    const val INVALID_STRUCTURE = "backup.store.invalid_structure"
    const val UNKNOWN_STORE = "backup.store.unknown"
    const val DUPLICATE_STORE = "backup.store.duplicate"
    const val FUTURE_SCHEMA = "backup.store.future_schema"
    const val HASH_MISMATCH = "backup.store.hash_mismatch"
    const val COUNT_MISMATCH = "backup.store.count_mismatch"
    const val EXPORT_FAILED = "backup.export.failed"
    const val EXPORT_UNSUPPORTED = "backup.export.unsupported_content"
    const val NOT_EMPTY = "backup.restore.not_empty"
    const val STORE_UNREADABLE = "backup.restore.store_unreadable"
    const val STAGING_FAILED = "backup.restore.staging_failed"
    const val CHANGED_DURING_RESTORE = "backup.restore.file_changed"
    const val COMMIT_FAILED = "backup.restore.commit_failed"
    const val WRITTEN_DURING_RESTORE = "backup.restore.written_during_restore"
}

/** Constants of the file format (ADR 0063). Technical, not clinical. */
object BackupFormat {
    const val FORMAT = "bolus-ai-next-local-backup"
    const val VERSION = 1
    const val ROWID = "rowid"
    const val ENTRIES = "entries"
    val PREFERENCE_COLUMNS = listOf("key", "type", "value")
    val PREFERENCE_TYPES = setOf("string", "boolean", "int", "long", "float")
    internal val ID = Regex("[a-z0-9][a-z0-9-]{0,63}")
    internal val IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]{0,127}")
    internal val OBJECT_TYPES = setOf("table", "index", "trigger", "view")

    /** A name SQLite or Android own: never exported, never accepted from a file. */
    fun reserved(name: String): Boolean = name.lowercase().startsWith("sqlite_") || name == "android_metadata"

    /** Calendar date and time in UTC of [epochMs], ISO 8601 to the second; only for the human reader of the file. */
    fun utc(epochMs: Long): String {
        val seconds = epochMs.floorDiv(1000L)
        val days = seconds.floorDiv(86_400L)
        val secondOfDay = seconds - days * 86_400L
        // Howard Hinnant's civil_from_days.
        val z = days + 719_468L
        val era = z.floorDiv(146_097L)
        val doe = z - era * 146_097L
        val yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val day = doy - (153 * mp + 2) / 5 + 1
        val month = if (mp < 10) mp + 3 else mp - 9
        val year = yoe + era * 400 + if (month <= 2) 1 else 0
        fun two(v: Long) = v.toString().padStart(2, '0')
        return "${year.toString().padStart(4, '0')}-${two(month)}-${two(day)}T${two(secondOfDay / 3600)}:" +
            "${two(secondOfDay % 3600 / 60)}:${two(secondOfDay % 60)}Z"
    }
}
