package org.bolusai.next.status

import android.content.Context
import android.os.storage.StorageManager
import org.bolusai.next.backup.BackupRegistry
import org.bolusai.next.basal.SqliteBasalLog
import org.bolusai.next.doses.SqliteDoseLedger
import org.bolusai.next.doses.SqliteDualPlans
import org.bolusai.next.glucose.dexcom.storage.SqliteDexcomObservationStore
import org.bolusai.next.injection.SqliteInjectionSiteLog
import org.bolusai.next.meallog.SqliteMealLog
import org.bolusai.next.plate.SqlitePlateStore
import org.bolusai.next.products.SqliteProductStore
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** What a file of the app holds, as Ajustes → Datos groups it (ADR 0131). */
internal enum class StorageKind { GLUCOSE, INSULIN, MEALS, REST }

/** Bytes of the app's own files by what they hold, and what is left on the phone. */
internal data class StorageUse(val bytes: Map<StorageKind, Long>, val freeBytes: Long) {
    val totalBytes: Long get() = bytes.values.sum()

    companion object {
        private val DATABASES = mapOf(
            StorageKind.GLUCOSE to listOf(SqliteDexcomObservationStore.DATABASE_NAME),
            StorageKind.INSULIN to listOf(SqliteDoseLedger.DATABASE_NAME, SqliteDualPlans.DATABASE_NAME,
                SqliteBasalLog.DATABASE_NAME, SqliteInjectionSiteLog.DATABASE_NAME),
            StorageKind.MEALS to listOf(SqliteMealLog.DATABASE_NAME, BackupRegistry.MEAL_DRAFTS, SqlitePlateStore.DATABASE_NAME,
                SqliteProductStore.DATABASE_NAME),
        )
        /** What SQLite keeps next to a database while it writes; it belongs to the same data. */
        private val COMPANIONS = listOf("", "-journal", "-wal", "-shm")

        private val KINDS = DATABASES.flatMap { (kind, names) -> names.flatMap { name -> COMPANIONS.map { name + it to kind } } }.toMap()

        /** Everything under [data], the app's private folder; the databases are those directly in [databases]. */
        fun of(data: File, databases: File, freeBytes: Long): StorageUse {
            val bytes = StorageKind.entries.associateWith { 0L }.toMutableMap()
            fun add(folder: File) {
                // A folder that cannot be listed is not an empty one: the whole measure fails.
                for (file in folder.listFiles() ?: throw IOException("storage.folder_unreadable")) {
                    when {
                        Files.isSymbolicLink(file.toPath()) -> Unit
                        file.isDirectory -> add(file)
                        else -> {
                            val kind = if (folder == databases) KINDS[file.name] ?: StorageKind.REST else StorageKind.REST
                            bytes[kind] = bytes.getValue(kind) + file.length()
                        }
                    }
                }
            }
            add(data)
            return StorageUse(bytes, freeBytes)
        }

        /** Null when the files cannot be measured. It only looks: no file is opened, changed or deleted. */
        fun read(context: Context): StorageUse? = try {
            // What Android would let the app take, as it counts it: free space and caches it can clear.
            val free = context.getSystemService(StorageManager::class.java).run { getAllocatableBytes(getUuidForPath(context.dataDir)) }
            of(context.dataDir, requireNotNull(context.getDatabasePath(BackupRegistry.MEAL_DRAFTS).parentFile), free)
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }
}
