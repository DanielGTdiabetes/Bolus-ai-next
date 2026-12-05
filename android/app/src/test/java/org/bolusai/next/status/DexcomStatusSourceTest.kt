package org.bolusai.next.status

import org.bolusai.dexcomg7.ObservationFailure
import org.bolusai.dexcomg7.ObservationSummary
import org.bolusai.dexcomg7.ObservationSummaryRead
import org.bolusai.status.DexcomLogFacts
import org.bolusai.status.DexcomStatus
import org.bolusai.status.LocalClockText
import org.bolusai.status.StatusLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** ADR 0065: Estado takes counts and instants of the Dexcom summary, never a reading. Synthetic summaries only. */
class DexcomStatusSourceTest {
    private val now = 1_800_000_000_000L

    @Test fun summaryBecomesCountsAndInstants() {
        val summary = ObservationSummary(5, 4, 1, mapOf("sender.untrusted" to 1), 3, 2, 0, 0, now - 120_000, null)
        assertEquals(DexcomLogFacts.Read(5, 3, 1, mapOf("sender.untrusted" to 1), now - 120_000),
            DexcomStatusSource.facts(ObservationSummaryRead.Loaded(summary)))
    }

    @Test fun aFailedReadKeepsItsCode() {
        val failure = ObservationFailure.entries.first()
        assertEquals(DexcomLogFacts.Unreadable(failure.code), DexcomStatusSource.facts(ObservationSummaryRead.Failed(failure)))
    }

    @Test fun theItemCarriesNoReadingValue() {
        val summary = ObservationSummary(2, 2, 0, emptyMap(), 2, 0, 0, 0, now - 60_000, null)
        val source = DexcomStatusSource({ DexcomStatusSource.facts(ObservationSummaryRead.Loaded(summary)) }, { true },
            LocalClockText { "t" })
        val item = source.items(now).single()
        assertEquals(DexcomStatus.ID, item.id)
        assertEquals(StatusLevel.OK, item.level)
        assertFalse(item.facts.any { it.key.contains("value") || it.key.contains("mg") })
    }

    @Test fun theDexcomLogIsAClinicalStoreNeverClearable() {
        assertFalse(DexcomStatusSource.STORE.file in LocalStores.clearable)
    }
}
