package org.bolusai.next.backup

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.net.toUri
import org.bolusai.backup.AutoBackupCodes
import org.bolusai.backup.AutoBackupDocument
import org.bolusai.backup.AutoBackupRefused
import org.bolusai.backup.ByteSink
import org.bolusai.backup.ByteSource
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * One call at a time to a document provider, never longer than its limit. A provider is another app: it can wait for the
 * network for as long as it likes, and Android cannot always interrupt it. A call that did not return keeps the lane
 * busy, so the next copy is refused instead of racing a late answer to the same document.
 */
internal class TimedLane {
    private val busy = AtomicBoolean(false)

    fun <T> run(limitMs: Long, cancel: () -> Unit, block: () -> T): T {
        if (!busy.compareAndSet(false, true)) throw AutoBackupRefused(AutoBackupCodes.PROVIDER_TOO_SLOW, "previous call")
        val task = FutureTask(Callable { try { block() } finally { busy.set(false) } })
        Thread(task, "auto-backup-document").apply { isDaemon = true }.start()
        try {
            return task.get(limitMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            cancel()
            throw AutoBackupRefused(AutoBackupCodes.PROVIDER_TOO_SLOW)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (_: InterruptedException) {
            cancel()
            Thread.currentThread().interrupt()
            throw AutoBackupRefused(AutoBackupCodes.INTERRUPTED)
        }
    }
}

/**
 * The document of the automatic copy through the system's document providers (ADR 0116): the phone's own files, Google
 * Drive or any other app that offers one. Next holds only the permission on that single document, given by the person in
 * the system picker; it has no storage permission and opens no connection. Never built under instrumentation.
 */
internal class SystemAutoBackupPlace(context: Context) : AutoBackupPlace {
    private val app = context.applicationContext
    private val resolver: ContentResolver = app.contentResolver

    init { check(!LocalBackupGuard.active) { LocalBackupGuard.REAL_STORES_DENIED } }

    override fun keep(address: String): String? {
        val uri = address.toUri()
        try {
            resolver.takePersistableUriPermission(uri, READ_WRITE)
        } catch (_: SecurityException) {
            return AutoBackupCodes.PERMISSION_NOT_KEPT
        }
        return if (held(uri)) null else AutoBackupCodes.PERMISSION_NOT_KEPT
    }

    override fun release(address: String) {
        try {
            resolver.releasePersistableUriPermission(address.toUri(), READ_WRITE)
        } catch (_: SecurityException) {
            // It was already gone.
        }
    }

    override fun name(address: String): String? = try {
        val uri = address.toUri()
        LANE.run(NAME_LIMIT_MS, {}) {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null
            }
        }
    } catch (_: Exception) {
        null // Only a label: the copy itself says what is wrong with the file.
    }

    override fun document(address: String): AutoBackupDocument = Document(address.toUri())

    private fun held(uri: Uri): Boolean =
        resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && it.isWritePermission }

    private inner class Document(private val uri: Uri) : AutoBackupDocument {
        override fun <T> read(block: (ByteSource) -> T): T = call(READ_LIMIT_MS) { signal, opened ->
            val file = named(whileOpen = false) {
                try {
                    open("r", signal, opened)
                } catch (e: IOException) {
                    // A provider may have nothing to open yet for a document it has just created: it is empty, not lost.
                    if (size() == 0L) null else throw e
                }
            }
            if (file == null) block(ByteSource { _, _, _ -> -1 }) else named(whileOpen = false) {
                BufferedInputStream(ParcelFileDescriptor.AutoCloseInputStream(file)).use { block(it.asSource()) }
            }
        }

        override fun replace(oldBytes: Long, newBytes: Long, block: (ByteSink) -> Unit) = call(WRITE_LIMIT_MS) { signal, opened ->
            val file = named(whileOpen = false) {
                try {
                    open("wt", signal, opened)
                } catch (e: RuntimeException) {
                    // A provider without «truncate»: writing over the file is whole only if nothing of the old one is left.
                    if (e !is IllegalArgumentException && e !is UnsupportedOperationException) throw e
                    if (newBytes < oldBytes) throw AutoBackupRefused(AutoBackupCodes.REPLACE_REFUSED)
                    open("w", signal, opened)
                }
            }
            named(whileOpen = true) {
                ParcelFileDescriptor.AutoCloseOutputStream(file).use { raw ->
                    val out = BufferedOutputStream(raw)
                    block(out.asSink())
                    out.flush()
                    // A pipe has no disk behind it; what arrived is checked by reading it back.
                    try { raw.fd.sync() } catch (_: IOException) { }
                }
            }
        }

        private fun open(mode: String, signal: CancellationSignal, opened: AtomicReference<ParcelFileDescriptor?>): ParcelFileDescriptor {
            val file = resolver.openFileDescriptor(uri, mode, signal) ?: throw FileNotFoundException()
            opened.set(file)
            if (signal.isCanceled) {
                file.close()
                throw AutoBackupRefused(AutoBackupCodes.PROVIDER_TOO_SLOW)
            }
            return file
        }

        private fun <T> call(limitMs: Long, block: (CancellationSignal, AtomicReference<ParcelFileDescriptor?>) -> T): T {
            if (!held(uri)) throw AutoBackupRefused(if (provided()) AutoBackupCodes.PERMISSION_LOST else AutoBackupCodes.PROVIDER_MISSING)
            val signal = CancellationSignal()
            val opened = AtomicReference<ParcelFileDescriptor?>()
            return LANE.run(limitMs, {
                signal.cancel()
                try { opened.get()?.close() } catch (_: IOException) { }
            }) { block(signal, opened) }
        }

        /** Every failure with the cause the system lets us know; [whileOpen]: the document was being written. */
        private fun <T> named(whileOpen: Boolean, block: () -> T): T = try {
            block()
        } catch (e: AutoBackupRefused) {
            throw e
        } catch (_: OperationCanceledException) {
            throw AutoBackupRefused(AutoBackupCodes.PROVIDER_TOO_SLOW)
        } catch (e: Exception) {
            throw AutoBackupRefused(when {
                whileOpen -> AutoBackupCodes.WRITE_CUT
                e is SecurityException -> AutoBackupCodes.PERMISSION_LOST
                !provided() -> AutoBackupCodes.PROVIDER_MISSING
                e is FileNotFoundException && missing() -> AutoBackupCodes.FILE_MISSING
                else -> AutoBackupCodes.PROVIDER_UNREACHABLE
            }, e::class.simpleName)
        }

        private fun provided(): Boolean =
            uri.authority?.let { app.packageManager.resolveContentProvider(it, 0) } != null

        /** The length the provider declares, or null when it does not say. */
        private fun size(): Long? = try {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
        } catch (_: Exception) {
            null
        }

        /** True only when the provider answers that it has no such document; no answer is not «deleted». */
        private fun missing(): Boolean = try {
            resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { !it.moveToFirst() } ?: true
        } catch (_: Exception) {
            false
        }
    }

    private companion object {
        const val READ_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        /** Technical limits of one call to a provider, which may be fetching or sending the file over the network. */
        const val NAME_LIMIT_MS = 5_000L
        const val READ_LIMIT_MS = 120_000L
        const val WRITE_LIMIT_MS = 120_000L

        /** One for the process: a call that never returned must be seen by every later copy. */
        val LANE = TimedLane()
    }
}
