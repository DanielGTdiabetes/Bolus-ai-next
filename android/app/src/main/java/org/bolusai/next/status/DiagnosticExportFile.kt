package org.bolusai.next.status

import android.content.Context
import android.net.Uri
import org.bolusai.status.LocalClockText
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The phone's wall clock for «Estado»: `05/12 10:42` in the system zone. */
internal object AndroidClockText : LocalClockText {
    private val format = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")

    override fun text(epochMs: Long): String = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(format)

    /** `20261205-1042`, for the name the document picker proposes. */
    fun stamp(epochMs: Long): String =
        Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))
}

/**
 * Writes an export into the document the user picked with the system's document picker (ADR 0065). Only that one
 * document is written: Next asks for no storage permission and sends nothing anywhere.
 */
internal object DiagnosticExportFile {
    const val MIME = "application/json"
    const val WRITE_FAILED = "status.export.write_failed"
    const val NOT_OPENED = "status.export.not_opened"

    fun write(context: Context, document: Uri, text: String): String? = try {
        context.contentResolver.openOutputStream(document, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)); null }
            ?: NOT_OPENED
    } catch (_: IOException) {
        WRITE_FAILED
    } catch (_: SecurityException) {
        WRITE_FAILED
    } catch (_: IllegalArgumentException) {
        WRITE_FAILED
    }
}
