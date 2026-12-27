package org.bolusai.next

import org.bolusai.next.status.StorageKind
import org.bolusai.next.status.StorageUse
import org.bolusai.next.ui.StorageText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** ADR 0131: what the data take, by kind. */
class StorageUseTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun everyFileIsCountedOnceUnderWhatItHolds() {
        val databases = folder.newFolder("databases")
        fun file(parent: File, name: String, size: Int) = File(parent, name).writeBytes(ByteArray(size))
        file(databases, "dexcom-observations.db", 100); file(databases, "dexcom-observations.db-wal", 7)
        file(databases, "insulin-doses.db", 20); file(databases, "basal-doses.db", 3); file(databases, "dual-plans.db", 1)
        file(databases, "meal-log.db", 10); file(databases, "meal-drafts.db", 2)
        file(databases, "clinical-profile.db", 5)
        // The same name outside the databases is not the log.
        file(folder.newFolder("files", "old"), "meal-log.db", 40)
        val use = StorageUse.of(folder.root, databases, 900)
        assertEquals(mapOf(StorageKind.GLUCOSE to 107L, StorageKind.INSULIN to 24L, StorageKind.MEALS to 12L, StorageKind.REST to 45L), use.bytes)
        assertEquals(188L, use.totalBytes)
        assertEquals(900L, use.freeBytes)
    }

    @Test fun aFolderThatCannotBeListedIsNotAnEmptyOne() {
        assertThrows(IOException::class.java) { StorageUse.of(File(folder.root, "missing"), folder.root, 1) }
    }

    @Test fun sizesAreShortAndNeverZeroForSomething() {
        assertEquals(listOf("0 MB", "menos de 0,1 MB", "0,1 MB", "0,7 MB", "9,9 MB", "10 MB", "13 MB", "999 MB", "1 GB", "1,2 GB", "138 GB"),
            listOf(0L, 400L, 50_000L, 660_000L, 9_940_000L, 9_960_000L, 13_200_000L, 999_400_000L, 999_600_000L, 1_240_000_000L,
                138_000_000_000L).map(StorageText::size))
    }
}
