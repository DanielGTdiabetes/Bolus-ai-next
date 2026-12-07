package org.bolusai.next.report

import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.next.report.ClinicReportFixtures.at
import org.bolusai.next.report.ClinicReportFixtures.declared
import org.bolusai.next.report.ClinicReportFixtures.firstWeek
import org.bolusai.next.report.ClinicReportFixtures.meal
import org.bolusai.next.report.ClinicReportFixtures.now
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR 0099: the CSV and the PDF layout of the clinic report. Synthetic data only. */
class ClinicReportFilesTest {
    /** RFC 4180 reading of the CSV with `;`, to check that every cell comes back whole. */
    private fun parse(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                quoted && c == '"' && text.getOrNull(i + 1) == '"' -> { cell.append('"'); i++ }
                quoted && c == '"' -> quoted = false
                quoted -> cell.append(c)
                c == '"' -> quoted = true
                c == ';' -> { row += cell.toString(); cell.clear() }
                c == '\r' && text.getOrNull(i + 1) == '\n' -> { row += cell.toString(); cell.clear(); rows += row; row = mutableListOf(); i++ }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row += cell.toString(); rows += row }
        return rows
    }

    private val awkward = listOf(
        meal("30", at(2026, 12, 3, 9, 0), "Tostada, aceite y \"tomate\""),
        meal("45.5", at(2026, 12, 3, 14, 0), "Línea uno\nlínea dos; con punto y coma", fiber = "6.25"),
        meal("12", at(2026, 12, 4, 20, 0), "=HYPERLINK(\"x\")"),
        meal("0", at(2026, 12, 5, 11, 0), null, fat = "3"),
    )

    @Test fun theCsvIsUtf8WithBomSemicolonsCommaDecimalsAndCrlf() {
        val csv = ClinicReportCsv.write(ClinicReportFixtures.report())
        assertTrue(csv.startsWith("\uFEFF${ClinicReportText.TITLE}\r\n"))
        assertFalse(csv.replace("\r\n", "").contains('\n'))
        val bytes = ClinicReportCsv.bytes(csv)
        assertEquals(listOf(0xEF, 0xBB, 0xBF), bytes.take(3).map { it.toInt() and 0xFF })
        val rows = parse(csv.removePrefix("\uFEFF"))
        assertTrue(rows.contains(listOf("Periodo desde", "2026-12-01T00:00:00+01:00")))
        assertTrue(rows.contains(listOf("Periodo hasta (sin incluir)", "2026-12-06T10:00:00+01:00")))
        assertTrue(rows.contains(listOf("Zona horaria", "Europe/Madrid")))
        assertTrue(rows.contains(listOf("Métrica", "Valor", "Unidad", "Calculado sobre", "Sin dato porque")))
        assertTrue(rows.contains(listOf("Hora", "Lecturas", "P5 (mg/dL)", "P25 (mg/dL)", "Mediana (mg/dL)", "P75 (mg/dL)",
            "P95 (mg/dL)")))
        assertTrue(rows.contains(listOf("Fecha", "Insulina rápida (U)", "Dosis rápidas", "Registro de dosis",
            "Insulina basal (U)", "Dosis basales", "Insulina total (U)")))
        assertTrue(rows.contains(listOf("2026-12-03", "4,5", "1", "completo", "20", "1", "24,5")))
        assertTrue(rows.contains(listOf("2026-12-05", "0", "0", "completo", "", "", "")))
        assertTrue(rows.contains(listOf("2026-12-06", "0", "0", "día en curso", "", "", "")))
        assertTrue(rows.contains(listOf("Glucosa media", "150", "mg/dL", rows.single { it.firstOrNull() == "Glucosa media" }[3], "")))
        assertTrue(rows.contains(listOf("08:00", "72", "150", "150", "150", "150", "150")))
        assertTrue(rows.contains(listOf("Insulina rápida: media diaria", "0,9", "U/día",
            "media de 5 de 6 días: los días con el registro de dosis completo", "")))
        listOf("bolus_ai", "Legacy", "Hermes").forEach { assertFalse(csv.contains(it)) }
    }

    @Test fun cellsWithSeparatorsQuotesAndLineBreaksComeBackWholeAndFormulasStayText() {
        assertEquals("Tostada, aceite", ClinicReportCsv.cell("Tostada, aceite"))
        assertEquals("\"a;b\"", ClinicReportCsv.cell("a;b"))
        assertEquals("\"di \"\"hola\"\"\"", ClinicReportCsv.cell("di \"hola\""))
        assertEquals("\"uno\ndos\"", ClinicReportCsv.cell("uno\ndos"))
        assertEquals("\" espacio\"", ClinicReportCsv.cell(" espacio"))
        assertEquals("'=1+1", ClinicReportCsv.text("=1+1"))
        assertEquals("'-2", ClinicReportCsv.text("-2"))
        assertEquals("'@x", ClinicReportCsv.text("@x"))
        val csv = ClinicReportCsv.write(ClinicReportFixtures.report(mealList = awkward))
        val rows = parse(csv.removePrefix("\uFEFF"))
        val start = rows.indexOf(listOf("Fecha y hora", "Nombre", "Hidratos (g)", "Fibra (g)", "Grasa (g)", "Proteína (g)"))
        assertEquals(listOf(
            listOf("2026-12-03T09:00:00+01:00", "Tostada, aceite y \"tomate\"", "30", "", "", ""),
            listOf("2026-12-03T14:00:00+01:00", "Línea uno\nlínea dos; con punto y coma", "45,5", "6,25", "", ""),
            listOf("2026-12-04T20:00:00+01:00", "'=HYPERLINK(\"x\")", "12", "", "", ""),
            // Unstated nutrients are empty cells, never 0; a stated 0 is 0.
            listOf("2026-12-05T11:00:00+01:00", "", "0", "", "3", ""),
        ), rows.subList(start + 1, start + 5))
        assertEquals(start + 5, rows.size)
    }

    @Test fun aMissingFigureIsAnEmptyCellWithItsCause() {
        val report = BuildClinicReport.build(firstWeek, now,
            GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "x"), declared, null, null, null)
        val rows = parse(ClinicReportCsv.write(report).removePrefix("\uFEFF"))
        val mean = rows.single { it.firstOrNull() == "Glucosa media" }
        assertEquals("", mean[1])
        assertTrue(mean[4].startsWith("sin datos suficientes: no se pueden leer las lecturas del sensor"))
        assertTrue(rows.single { it.firstOrNull() == "Sin dato porque" && it[1].contains("lecturas") }.isNotEmpty())
    }

    private fun texts(pages: List<ReportPage>) = pages.flatMap { page -> page.ops.filterIsInstance<DrawOp.Text>() }

    @Test fun thePdfLayoutHasTheTitleTheFiguresTheProfileAndAFooterOnEveryPage() {
        val pages = ClinicReportLayout.pages(ClinicReportFixtures.report(chartValue = { 100 + ((it / 300_000L) % 60).toInt() }))
        val first = pages.first().ops.filterIsInstance<DrawOp.Text>().map { it.text }
        assertEquals(ClinicReportText.TITLE, first.first())
        assertTrue(first.contains("Del 01/12/2026 al 06/12/2026 (6 días), el último hasta las 10:00"))
        assertTrue(first.any { it.startsWith("Glucosa media: ") })
        assertTrue(pages.first().ops.any { it is DrawOp.Fill })
        assertTrue(pages.first().ops.any { it is DrawOp.Path })
        pages.forEach { page ->
            assertTrue(page.ops.filterIsInstance<DrawOp.Text>().last().text.endsWith("página ${page.number} de ${pages.size}"))
            page.ops.filterIsInstance<DrawOp.Text>().forEach {
                assertTrue(it.text, it.x >= 0f && it.y in 0f..ClinicReportLayout.HEIGHT)
            }
        }
        texts(pages).forEach { op -> listOf("bolus_ai", "Legacy", "Hermes").forEach { assertFalse(op.text.contains(it)) } }
    }

    @Test fun aLongMealListContinuesOnNewPagesWithItsHeader() {
        val many = (0 until 150).map { meal("10", at(2026, 12, 2, 10, 0) + it * 60_000L, "Plato $it") }
        val pages = ClinicReportLayout.pages(ClinicReportFixtures.report(mealList = many))
        assertTrue(pages.size >= 3)
        val headed = pages.count { page -> page.ops.filterIsInstance<DrawOp.Text>().any { it.text == "Fecha y hora" } }
        assertTrue(headed >= 2)
        assertEquals(150, texts(pages).count { it.text.startsWith("Plato ") })
    }

    @Test fun withoutReadingsTheProfileSaysWhyAndNothingIsDrawn() {
        val report = BuildClinicReport.build(firstWeek, now,
            GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "x"), declared, null, null, null)
        val pages = ClinicReportLayout.pages(report)
        assertFalse(pages.any { page -> page.ops.any { it is DrawOp.Fill || it is DrawOp.Path } })
        assertTrue(texts(pages).any { it.text.startsWith(ClinicReportText.AGP + ": sin datos suficientes") })
    }

    @Test fun textIsWrappedOnWordsAndCellsAreCut() {
        assertEquals(listOf("uno dos", "tres"), ClinicReportLayout.wrap("uno dos tres", 7))
        assertEquals(listOf("abcd…"), ClinicReportLayout.wrap("abcdefgh", 5))
        assertEquals("abcd…", ClinicReportLayout.fit("abcdefgh", 5))
        assertEquals("abc", ClinicReportLayout.fit("abc", 5))
    }
}
