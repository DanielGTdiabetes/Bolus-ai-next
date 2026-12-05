package org.bolusai.next.status

import org.bolusai.next.ui.LocalStatusText
import org.bolusai.status.StatusGroup
import org.bolusai.status.StatusItem
import org.bolusai.status.StatusLevel
import org.bolusai.status.StoreKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalStatusScreenTest {
    @Test fun clearingReachesOnlyTheTechnicalLog() {
        assertEquals(setOf(SqliteDiagnosticLog.DATABASE_NAME), LocalStores.clearable)
        val clinical = LocalStores.all.filter { it.kind == StoreKind.CLINICAL }.map { it.file }
        // Every clinical register of the phone is listed, and none of them can be cleared from Estado.
        assertTrue(clinical.containsAll(listOf("meal-drafts.db", "clinical-profile.db", DexcomStatusSource.STORE.file,
            "insulin-doses.db", "meal-log.db", "basal-doses.db", "dual-plans.db", "injection-sites.db")))
        assertTrue(clinical.none { it in LocalStores.clearable })
    }

    @Test fun everyStoreIsListedOnceWithAStableId() {
        val files = LocalStores.all.map { it.file }
        assertEquals(files.size, files.toSet().size)
        assertTrue(LocalStores.all.all { it.expectedVersion > 0 })
        assertTrue(LocalStores.all.map { it.id }.all { org.bolusai.status.DiagnosticTokens.valid(it) })
    }

    @Test fun anElementShowsStateCauseCodeAndInstants() {
        val item = StatusItem("notice.x", StatusGroup.NOTICES, "Aviso", StatusLevel.ERROR, "Las notificaciones están desactivadas.",
            "status.notice.notifications_blocked", listOf("Última ejecución: 05/12 10:00 (hace 5 min)."))
        assertEquals(listOf("Error · Las notificaciones están desactivadas.", "Código: status.notice.notifications_blocked",
            "Última ejecución: 05/12 10:00 (hace 5 min)."), LocalStatusText.lines(item))
        val ok = StatusItem("a", StatusGroup.APP, "A", StatusLevel.OK, "Bien.")
        assertFalse(LocalStatusText.lines(ok).any { it.startsWith("Código") })
    }

    @Test fun noPolicyNoticeIsAState() {
        val texts = StatusLevel.entries.map(LocalStatusText::level)
        assertFalse(texts.any { it.contains("aprobad", ignoreCase = true) || it.contains("bloquead", ignoreCase = true) })
        assertEquals("bolus-next-diagnostico-20261205-1042.json", LocalStatusText.fileName("20261205-1042"))
    }
}
