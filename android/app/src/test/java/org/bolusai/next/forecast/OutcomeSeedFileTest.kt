package org.bolusai.next.forecast

import org.bolusai.engine.forecast.OutcomeContext
import org.bolusai.engine.forecast.OutcomeSeed
import org.bolusai.engine.forecast.SeedBucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** ADR 0057: the seed arrives as aggregates in a checked text file and gets in exactly once. Synthetic figures only. */
class OutcomeSeedFileTest {
    @get:Rule val folder = TemporaryFolder()

    private val valid = listOf(
        OutcomeSeedFile.HEADER,
        "origin bolus_ai",
        "source e48c4ab896751091f323379b17c6211aff793487",
        "period 1000 2000",
        "cases quiet 30 5 -4 -10:1,0:3,6:1",
        "cases just_after_event 120 2 55 20:1,35:1",
        "",
    ).joinToString("\n")

    private val seed = OutcomeSeed("bolus_ai", "e48c4ab896751091f323379b17c6211aff793487", 1000, 2000, listOf(
        SeedBucket(OutcomeContext.QUIET, 30, -10, 1), SeedBucket(OutcomeContext.QUIET, 30, 0, 3),
        SeedBucket(OutcomeContext.QUIET, 30, 6, 1), SeedBucket(OutcomeContext.JUST_AFTER_EVENT, 120, 20, 1),
        SeedBucket(OutcomeContext.JUST_AFTER_EVENT, 120, 35, 1)))

    private class MemoryStore : OutcomeSeedStore {
        var stored: SeedRead = SeedRead.None
        override fun read(): SeedRead = stored
        override fun import(seed: OutcomeSeed, atEpochMs: Long): SeedImport =
            if (stored is SeedRead.Loaded) SeedImport.Rejected(OutcomeSeedCodes.ALREADY_SEEDED)
            else SeedImport.Imported.also { stored = SeedRead.Loaded(seed, atEpochMs) }
    }

    private fun rejected(text: String) = OutcomeSeedFile.parse(text) as SeedFileRead.Rejected

    @Test fun aValidFileParsesToItsAggregates() {
        assertEquals(SeedFileRead.Parsed(seed), OutcomeSeedFile.parse(valid))
        assertEquals(SeedFileRead.Parsed(seed), OutcomeSeedFile.parse(valid.replace("\n", "\r\n")))
    }

    @Test fun aLineAlteredOnTheWayFailsItsCheck() {
        assertEquals(SeedFileRead.Rejected(OutcomeSeedCodes.FILE_CHECK_FAILED, 5), rejected(valid.replace("0:3", "0:4")))
        assertEquals(SeedFileRead.Rejected(OutcomeSeedCodes.FILE_CHECK_FAILED, 6), rejected(valid.replace("35:1", "36:1")))
    }

    @Test fun anythingUnexpectedIsRejectedWithItsLine() {
        assertEquals(SeedFileRead.Rejected(OutcomeSeedCodes.FILE_MALFORMED, 1), rejected("something else\n"))
        assertEquals(5, rejected(valid.replace("cases quiet 30", "cases quiet 45")).line)
        assertEquals(5, rejected(valid.replace("cases quiet", "cases calm")).line)
        assertEquals(5, rejected(valid.replace("-10:1", "-10:0")).line)
        assertEquals(5, rejected(valid.replace("0:3,6:1", "0:3,0:1")).line)
        assertEquals(4, rejected(valid.replace("period 1000 2000", "period 2000 1000")).line)
        assertEquals(3, rejected(valid.replace("source e48c", "source e48c e48c")).line)
        assertEquals(6, rejected(valid.replace("just_after_event 120", "quiet 30")).line)
        assertEquals(7, rejected(valid + "reading 2026-10-12T10:00 120\n").line)
        // A seed without its origin, source, period or cases is not a seed.
        listOf("origin bolus_ai\n", "source e48c4ab896751091f323379b17c6211aff793487\n", "period 1000 2000\n").forEach {
            assertEquals(SeedFileRead.Rejected(OutcomeSeedCodes.FILE_MALFORMED, null), rejected(valid.replace(it, "")))
        }
        assertEquals(OutcomeSeedCodes.FILE_TOO_LARGE, rejected("x".repeat(OutcomeSeedFile.MAX_CHARS + 1)).code)
    }

    @Test fun aWaitingFileIsImportedOnceAndRemoved() {
        val store = MemoryStore()
        val file = folder.newFile(OutcomeSeedFile.NAME).apply { writeText(valid) }
        val first = OutcomeSeeds.intake(store, file, 5000)
        assertEquals(SeedIntake(SeedRead.Loaded(seed, 5000), importedNow = true), first)
        assertFalse(file.exists())
        // Nothing waiting: the stored seed is read as it is.
        assertEquals(SeedIntake(SeedRead.Loaded(seed, 5000)), OutcomeSeeds.intake(store, file, 6000))
        assertEquals(SeedIntake(SeedRead.Loaded(seed, 5000)), OutcomeSeeds.intake(store, null, 6000))
    }

    @Test fun aSecondSeedIsNeverImportedAndItsFileIsLeftAlone() {
        val store = MemoryStore().apply { stored = SeedRead.Loaded(seed, 5000) }
        val file = folder.newFile(OutcomeSeedFile.NAME).apply { writeText(valid.replace("period 1000 2000", "period 1000 3000")) }
        assertEquals(SeedIntake(SeedRead.Loaded(seed, 5000), OutcomeSeedCodes.ALREADY_SEEDED), OutcomeSeeds.intake(store, file, 7000))
        assertTrue(file.exists())
    }

    @Test fun aRejectedFileStaysAndNothingIsSeeded() {
        val store = MemoryStore()
        val file = folder.newFile(OutcomeSeedFile.NAME).apply { writeText(valid.replace("0:3", "0:4")) }
        assertEquals(SeedIntake(SeedRead.None, OutcomeSeedCodes.FILE_CHECK_FAILED, 5), OutcomeSeeds.intake(store, file, 5000))
        assertTrue(file.exists())
        assertEquals(SeedRead.None, store.stored)
        // An unreadable store is unknown: the file is not even tried.
        store.stored = SeedRead.Failed(OutcomeSeedCodes.READ_FAILED)
        assertEquals(SeedIntake(SeedRead.Failed(OutcomeSeedCodes.READ_FAILED)), OutcomeSeeds.intake(store, file, 5000))
    }
}
