package org.bolusai.status

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DiagnosticExportTest {
    private val now = 1_800_000_000_000L
    private val clock = LocalClockText { "t$it" }

    /** Synthetic secrets: none of these characters may ever appear in an export. */
    private val secret = "synthetic-secret-value"
    /** A long opaque run with no label, the only shape a bare secret is recognised by; built here, not a literal. */
    private val opaque = "ab12".repeat(8)
    private val leaks = listOf(
        "Cookie: mfp_session=$secret; remember=$secret",
        "access_token=$secret",
        "Authorization: Bearer $secret",
        "https://www.example.invalid/diary?session=$secret",
        "nombre.apellido@example.invalid",
        "Authorization: Basic $secret",
        "sesión $opaque",
    )

    @Test fun sanitizerRemovesEverySecretShape() {
        leaks.forEach { leak ->
            val clean = DiagnosticSanitizer.clean(leak)
            assertFalse(clean.contains(secret), clean)
            assertFalse(clean.contains(opaque), clean)
            assertFalse(clean.contains("@example.invalid"), clean)
            assertFalse(clean.contains("www.example.invalid"), clean)
        }
    }

    @Test fun sanitizerKeepsCodesCountsAndInstants() {
        listOf("status.store.unavailable_in_instrumentation", "mfp.page.session_rejected", "1800000000000",
            "Versión 2 · 12 KB.", "05/12 10:42 (hace 5 min)", "dexcom_reception.visible_holders").forEach {
            assertEquals(it, DiagnosticSanitizer.clean(it))
        }
    }

    @Test fun aSyntheticSecretPlantedEverywhereNeverReachesTheExport() {
        val planted = StatusItem("mfp.link", StatusGroup.SOURCES, "Título ${leaks[0]}", StatusLevel.WARNING,
            "Resumen ${leaks[1]}", "status.mfp.last_read_failed", lines = leaks,
            facts = leaks.mapIndexed { i, leak -> StatusFact("fact_$i", leak) })
        val report = LocalStatusReport(now, listOf(planted))
        val text = DiagnosticExport.compose(report, DiagnosticLogRead.Available(listOf(
            DiagnosticEvent(now, "mfp_link", DiagnosticOutcome.FAILED, "mfp.page.challenge"))), clock)
        assertFalse(text.contains(secret), text)
        assertFalse(text.contains(opaque), text)
        assertFalse(text.contains("example.invalid"), text)
        assertTrue(text.contains("mfp.page.challenge"))
        assertTrue(text.contains("\"format\":\"${DiagnosticExport.FORMAT}\""))
    }

    @Test fun exportCarriesTheStatusAndTheLogAsJson() {
        val report = LocalStatusReport(now, listOf(
            StoreStatus.item(StoreSpec("meal-log.db", "Registro de comidas", 2, StoreKind.CLINICAL), StoreFacts.Present(2048, 2)),
            AppStatus.version("0.1.0-dev", 1, "android-36")))
        val text = DiagnosticExport.compose(report, DiagnosticLogRead.Failed("technical_log.read_failed"), clock)
        assertTrue(text.startsWith("{") && text.endsWith("}"))
        assertTrue(text.contains("\"id\":\"store.meal-log\""))
        assertTrue(text.contains("\"level\":\"ok\""))
        assertTrue(text.contains("\"technical_log\":{\"error\":\"technical_log.read_failed\"}"))
        assertTrue(text.contains("\"data_policy\""))
        // Balanced structure: as many openings as closings outside strings (no quote or brace in the values here).
        assertEquals(text.count { it == '{' }, text.count { it == '}' })
        assertEquals(text.count { it == '[' }, text.count { it == ']' })
    }

    @Test fun quotesAndNewlinesAreEscaped() {
        val report = LocalStatusReport(now, listOf(StatusItem("x", StatusGroup.APP, "a\"b", StatusLevel.OK, "l1\nl2")))
        val text = DiagnosticExport.compose(report, DiagnosticLogRead.Available(emptyList()), clock)
        assertTrue(text.contains("a\\\"b"))
        assertTrue(text.contains("l1\\nl2"))
    }
}
