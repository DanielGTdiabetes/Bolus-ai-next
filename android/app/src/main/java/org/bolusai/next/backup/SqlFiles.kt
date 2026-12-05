package org.bolusai.next.backup

import org.bolusai.backup.SqlConnection
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** How the backup opens a SQLite file: [READ] an existing one without creating it; [CREATE] a new one to build. */
internal enum class OpenMode { READ, CREATE }

/** Opens SQLite files for the backup: Android's SQLite in the app, JDBC in the JVM tests. */
internal fun interface SqlDriver {
    fun open(file: File, mode: OpenMode): SqlConnection
}

internal inline fun <T> SqlConnection.use(block: (SqlConnection) -> T): T = try {
    block(this)
} finally {
    close()
}

/** File operations of the backup; tests inject failures through it. */
internal interface FileOps {
    fun rename(from: File, to: File)
    fun delete(file: File)

    object Default : FileOps {
        /** An atomic rename that replaces [to] if it exists (the journal is rewritten this way). */
        override fun rename(from: File, to: File) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }

        override fun delete(file: File) {
            if (file.exists() && !file.delete()) throw IOException("backup.delete_failed")
        }
    }
}

/** A SQLite database is its main file plus the journal or WAL files SQLite keeps next to it. */
internal object SqlFiles {
    private val SUFFIXES = listOf("", "-journal", "-wal", "-shm")

    fun parts(file: File): List<File> = SUFFIXES.map { File(file.path + it) }

    /** Moves the main file and every companion present; the main file last, so a half move never looks complete. */
    fun move(ops: FileOps, from: File, to: File) {
        for (suffix in SUFFIXES.reversed()) {
            val source = File(from.path + suffix)
            if (source.exists()) {
                ops.delete(File(to.path + suffix))
                ops.rename(source, File(to.path + suffix))
            }
        }
    }

    fun delete(ops: FileOps, file: File) = parts(file).forEach(ops::delete)
}
