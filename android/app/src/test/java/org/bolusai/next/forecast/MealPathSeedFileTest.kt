package org.bolusai.next.forecast

import org.bolusai.engine.forecast.MealPathCell
import org.bolusai.engine.forecast.MealPathSeed
import org.bolusai.engine.forecast.MealSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** ADR 0093: the seed of the meal path arrives as whole sums in a checked text file and gets in once. Synthetic figures only. */
class MealPathSeedFileTest {
    @get:Rule val folder = TemporaryFolder()

    private val lunch = "path lunch 0 30 21 63 210 7560 63 126 2520 105840 8820 302400 2205 4410"
    private val dinner = "path dinner 30 120 22 66 -330 9900 0 -66 1980 66000 -9900 297000 0 -1980"
    private val check = "check 2 129 -120 -1080"

    private val valid = listOf(
        MealPathSeedFile.HEADER,
        "origin synthetic",
        "source synthetic-0001",
        "period 1000 2000",
        lunch,
        dinner,
        check,
        "",
    ).joinToString("\n")

    private val seed = MealPathSeed("synthetic", "synthetic-0001", 1000, 2000, listOf(
        MealPathCell(MealSlot.LUNCH, 0, 30, 21, 63, 210.0, 7560.0, 63.0, 126.0, 2520.0, 105840.0, 8820.0, 302400.0, 2205.0, 4410.0),
        MealPathCell(MealSlot.DINNER, 30, 120, 22, 66, -330.0, 9900.0, 0.0, -66.0, 1980.0, 66000.0, -9900.0, 297000.0, 0.0, -1980.0)))

    private class MemoryStore : MealPathSeedStore {
        var stored: MealPathSeedRead = MealPathSeedRead.None
        override fun read(): MealPathSeedRead = stored
        override fun import(seed: MealPathSeed, atEpochMs: Long): SeedImport =
            if (stored is MealPathSeedRead.Loaded) SeedImport.Rejected(MealPathSeedCodes.ALREADY_SEEDED)
            else SeedImport.Imported.also { stored = MealPathSeedRead.Loaded(seed, atEpochMs) }
    }

    private fun rejected(text: String) = MealPathSeedFile.parse(text) as MealPathSeedFileRead.Rejected

    @Test fun aValidFileParsesToItsSums() {
        assertEquals(MealPathSeedFileRead.Parsed(seed), MealPathSeedFile.parse(valid))
        assertEquals(MealPathSeedFileRead.Parsed(seed), MealPathSeedFile.parse(valid.replace("\n", "\r\n")))
    }

    @Test fun aLineAlteredOnTheWayFailsTheCheck() {
        // The check line is the one named: the altered line cannot know it was altered.
        assertEquals(MealPathSeedFileRead.Rejected(MealPathSeedCodes.FILE_CHECK_FAILED, 7),
            rejected(valid.replace("path lunch 0 30 21 63 210", "path lunch 0 30 21 63 211")))
        assertEquals(MealPathSeedFileRead.Rejected(MealPathSeedCodes.FILE_CHECK_FAILED, 7),
            rejected(valid.replace(" -9900 297000", " -9901 297000")))
        assertEquals(MealPathSeedFileRead.Rejected(MealPathSeedCodes.FILE_CHECK_FAILED, 6), rejected(valid.replace("$dinner\n", "")))
        assertEquals(MealPathSeedFileRead.Rejected(MealPathSeedCodes.FILE_CHECK_MISSING, null), rejected(valid.replace("$check\n", "")))
    }

    @Test fun anythingUnexpectedIsRejectedWithItsLine() {
        assertEquals(MealPathSeedFileRead.Rejected(MealPathSeedCodes.FILE_MALFORMED, 1), rejected("something else\n"))
        assertEquals(MealPathSeedFileRead.Rejected(MealPathSeedCodes.FILE_MALFORMED, 1),
            rejected(valid.replace(MealPathSeedFile.HEADER, "bolus-ai-next-meal-path-seed 2")))
        assertEquals(2, rejected(valid.replace("origin synthetic", "origin synthetic other")).line)
        assertEquals(3, rejected(valid.replace("source synthetic-0001", "source synthetic 0001")).line)
        assertEquals(4, rejected(valid.replace("source synthetic-0001", "source synthetic-0001\nsource synthetic-0002")).line)
        assertEquals(4, rejected(valid.replace("period 1000 2000", "period 2000 1000")).line)
        assertEquals(4, rejected(valid.replace("period 1000 2000", "period 1000 2000.5")).line)
        // A cell: its slot, stretch and horizon, its counts, its sums and that it is not repeated.
        assertEquals(5, rejected(valid.replace("path lunch", "path brunch")).line)
        assertEquals(5, rejected(valid.replace("path lunch 0 30", "path lunch 45 30")).line)
        assertEquals(5, rejected(valid.replace("path lunch 0 30", "path lunch 0 45")).line)
        assertEquals(5, rejected(valid.replace("path lunch 0 30 21 63", "path lunch 0 30 0 63")).line)
        assertEquals(5, rejected(valid.replace("path lunch 0 30 21 63", "path lunch 0 30 64 63")).line)
        assertEquals(5, rejected(valid.replace("21 63 210 7560", "21 63 210 -7560")).line)
        assertEquals(5, rejected(valid.replace("126 2520 105840", "126 -2520 105840")).line)
        assertEquals(5, rejected(valid.replace("2520 105840", "2520 -105840")).line)
        assertEquals(5, rejected(valid.replace("8820 302400", "8820 -302400")).line)
        assertEquals(5, rejected(valid.replace("21 63 210", "21 63 210.5")).line)
        assertEquals(5, rejected(valid.replace(" 4410", "")).line)
        assertEquals(6, rejected(valid.replace("path dinner 30 120", "path lunch 0 30")).line)
        // Nothing after the check, and nothing unknown.
        assertEquals(8, rejected(valid + "$lunch\n").line)
        assertEquals(5, rejected(valid.replace(lunch, "reading 2026-10-12T10:00 120\n$lunch")).line)
        // A seed without its origin, source, period or cells is not a seed.
        listOf("origin synthetic\n", "source synthetic-0001\n", "period 1000 2000\n").forEach {
            assertEquals(MealPathSeedFileRead.Rejected(MealPathSeedCodes.FILE_MALFORMED, null), rejected(valid.replace(it, "")))
        }
        assertEquals(MealPathSeedFileRead.Rejected(MealPathSeedCodes.FILE_MALFORMED, null),
            rejected(listOf(MealPathSeedFile.HEADER, "origin synthetic", "source synthetic-0001", "period 1000 2000", "check 0 0 0 0").joinToString("\n")))
        assertEquals(MealPathSeedCodes.FILE_TOO_LARGE, rejected("x".repeat(MealPathSeedFile.MAX_CHARS + 1)).code)
    }

    @Test fun aWaitingFileIsImportedOnceAndRemoved() {
        val store = MemoryStore()
        val file = folder.newFile(MealPathSeedFile.NAME).apply { writeText(valid) }
        assertEquals(MealPathSeedIntake(MealPathSeedRead.Loaded(seed, 5000), importedNow = true), MealPathSeeds.intake(store, file, 5000))
        assertFalse(file.exists())
        // Nothing waiting: the stored seed is read as it is.
        assertEquals(MealPathSeedIntake(MealPathSeedRead.Loaded(seed, 5000)), MealPathSeeds.intake(store, file, 6000))
        assertEquals(MealPathSeedIntake(MealPathSeedRead.Loaded(seed, 5000)), MealPathSeeds.intake(store, null, 6000))
    }

    @Test fun aSecondSeedIsNeverImportedAndItsFileIsLeftAlone() {
        val store = MemoryStore().apply { stored = MealPathSeedRead.Loaded(seed, 5000) }
        val file = folder.newFile(MealPathSeedFile.NAME).apply { writeText(valid.replace("period 1000 2000", "period 1000 3000")) }
        assertEquals(MealPathSeedIntake(MealPathSeedRead.Loaded(seed, 5000), MealPathSeedCodes.ALREADY_SEEDED),
            MealPathSeeds.intake(store, file, 7000))
        assertTrue(file.exists())
    }

    @Test fun aRejectedFileStaysAndNothingIsSeeded() {
        val store = MemoryStore()
        val file = folder.newFile(MealPathSeedFile.NAME).apply { writeText(valid.replace(" -9900 297000", " -9901 297000")) }
        assertEquals(MealPathSeedIntake(MealPathSeedRead.None, MealPathSeedCodes.FILE_CHECK_FAILED, 7), MealPathSeeds.intake(store, file, 5000))
        assertTrue(file.exists())
        assertEquals(MealPathSeedRead.None, store.stored)
        // An unreadable store is unknown: the file is not even tried.
        store.stored = MealPathSeedRead.Failed(MealPathSeedCodes.READ_FAILED)
        assertEquals(MealPathSeedIntake(MealPathSeedRead.Failed(MealPathSeedCodes.READ_FAILED)), MealPathSeeds.intake(store, file, 5000))
        assertTrue(file.exists())
    }

    @Test fun onlyWholeSumsAreStored() {
        assertEquals(listOf(210L, 7560L, 63L, 126L, 2520L, 105840L, 8820L, 302400L, 2205L, 4410L),
            MealPathSeedSchema.wholeSums(seed.cells.first()))
        assertNull(MealPathSeedSchema.wholeSums(seed.cells.first().copy(sumChange = 210.5)))
    }
}