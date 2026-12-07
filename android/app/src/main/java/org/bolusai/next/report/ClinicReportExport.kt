package org.bolusai.next.report

import android.content.Context
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import org.bolusai.basal.BasalLogRead
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealLogRead
import org.bolusai.next.stats.StatsRangeRead
import java.io.IOException
import java.io.OutputStream
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The two files of the clinic report (ADR 0099). */
internal enum class ReportFormat(val mime: String, val extension: String) {
    PDF("application/pdf", "pdf"),
    CSV(ClinicReportCsv.MIME, "csv"),
}

/** Draws the pure layout with [PdfDocument] of the platform: no library, nothing but the pages. */
internal object ClinicReportPdf {
    fun write(pages: List<ReportPage>, output: OutputStream) {
        val document = PdfDocument()
        try {
            pages.forEach { page ->
                val info = PdfDocument.PageInfo.Builder(ClinicReportLayout.WIDTH.toInt(), ClinicReportLayout.HEIGHT.toInt(),
                    page.number).create()
                val pdfPage = document.startPage(info)
                val canvas = pdfPage.canvas
                page.ops.forEach { op ->
                    when (op) {
                        is DrawOp.Text -> canvas.drawText(op.text, op.x, op.y, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            textSize = op.size
                            color = op.color
                            typeface = if (op.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                        })
                        is DrawOp.Line -> canvas.drawLine(op.x1, op.y1, op.x2, op.y2, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            strokeWidth = op.width
                            color = op.color
                        })
                        is DrawOp.Fill -> canvas.drawPath(path(op.points, close = true), Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            style = Paint.Style.FILL
                            color = op.color
                        })
                        is DrawOp.Path -> canvas.drawPath(path(op.points, close = false), Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            style = Paint.Style.STROKE
                            strokeWidth = op.width
                            strokeJoin = Paint.Join.ROUND
                            color = op.color
                        })
                    }
                }
                document.finishPage(pdfPage)
            }
            document.writeTo(output)
        } finally {
            document.close()
        }
    }

    private fun path(points: List<Pair<Float, Float>>, close: Boolean) = Path().apply {
        points.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x, y) else lineTo(x, y) }
        if (close) close()
    }
}

/**
 * Makes the clinic report from the local reads and writes it into the document the user created with the system's
 * document picker (ADR 0099, as the export of ADR 0065). Only that document is written: no storage permission, no
 * network, nothing sent. Nothing of the report goes to a log.
 */
internal class ClinicReportExport(
    /** The readings of the window of the given length that ends at the given instant, as the charts present them. */
    private val readings: (endEpochMs: Long, windowMs: Long) -> GlucoseChartPresentation,
    private val range: () -> StatsRangeRead?,
    private val doses: () -> LedgerRead?,
    private val basal: () -> BasalLogRead?,
    private val meals: () -> MealLogRead?,
) {
    /** Writes the report of [choice] at [nowEpochMs]; null when it was written, else the stable code of why not. */
    fun write(context: Context, document: Uri, format: ReportFormat, choice: ReportPeriodChoice, nowEpochMs: Long,
              zone: ZoneId): String? {
        val period = when (val resolution = ReportPeriod.resolve(choice, nowEpochMs, zone)) {
            is ReportPeriod.Companion.Resolution.Rejected -> return resolution.code
            is ReportPeriod.Companion.Resolution.Resolved -> resolution.period
        }
        val report = BuildClinicReport.build(period, nowEpochMs,
            readings(period.toEpochMs, period.toEpochMs - period.fromEpochMs), range(), doses(), basal(), meals())
        return try {
            context.contentResolver.openOutputStream(document, "wt")?.use { output ->
                when (format) {
                    ReportFormat.PDF -> ClinicReportPdf.write(ClinicReportLayout.pages(report), output)
                    ReportFormat.CSV -> output.write(ClinicReportCsv.bytes(ClinicReportCsv.write(report)))
                }
                null
            } ?: NOT_OPENED
        } catch (_: IOException) {
            WRITE_FAILED
        } catch (_: SecurityException) {
            WRITE_FAILED
        } catch (_: IllegalArgumentException) {
            WRITE_FAILED
        }
    }

    companion object {
        const val WRITE_FAILED = "report.export.write_failed"
        const val NOT_OPENED = "report.export.not_opened"
        /** The picker answered after the activity was recreated: the chosen period is gone and is never guessed. */
        const val PERIOD_LOST = "report.period.lost"
        private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd")

        /** The name the document picker proposes: `informe-consulta-20261129-20261205.pdf`. */
        fun fileName(period: ReportPeriod, format: ReportFormat): String =
            "informe-consulta-${STAMP.format(period.from)}-${STAMP.format(period.to)}.${format.extension}"
    }
}
