package org.bolusai.next.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every local file of the app is either in the backup or expressly left out with its reason (ADR 0063). A new
 * database, preferences file or private file fails here until it is added to [BackupRegistry]: one line and the store
 * round trip of its test.
 */
class BackupRegistryCoverageTest {
    private val sources: List<Pair<String, String>> by lazy {
        val root = listOf(File("src/main/java"), File("android/app/src/main/java")).first { it.isDirectory }
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(root).invariantSeparatorsPath to it.readText() }.toList()
    }

    private val registered: Set<String> =
        BackupRegistry.databases.map { it.fileName }.toSet() + BackupRegistry.preferences.map { it.fileName }

    private val covered: Set<String> = registered + BackupRegistry.excluded.keys

    @Test fun everyDatabaseFileIsRegisteredOrExcluded() {
        val names = sources.flatMap { (_, text) -> Regex("\"([A-Za-z0-9_.-]+\\.db)\"").findAll(text).map { it.groupValues[1] } }
            .filterNot { it.startsWith("test-") }
            .toSet()
        assertTrue(names.isNotEmpty())
        assertEquals("databases neither in the backup nor excluded", emptySet<String>(), names - covered)
    }

    @Test fun everyPreferencesFileIsRegisteredOrExcluded() {
        val calls = sources.flatMap { (path, text) ->
            Regex("getSharedPreferences\\(\\s*([^,]+),").findAll(text).map { path to it.groupValues[1].trim() }
        }
        assertTrue(calls.isNotEmpty())
        // A name given by a constant is resolved here; the backup's own files pass their name through.
        val known = mapOf(
            "org/bolusai/next/ui/AppearanceBlock.kt" to mapOf("FILE" to org.bolusai.next.ui.ThemePreference.FILE),
            "org/bolusai/next/backup/AndroidSql.kt" to mapOf("name" to null),
            "org/bolusai/next/backup/LocalBackups.kt" to mapOf("prefix + PREFERENCES" to LocalBackups.PREFERENCES),
        )
        for ((path, argument) in calls) {
            val name = if (argument.startsWith("\"")) argument.trim('"') else {
                assertTrue("$path: preferences named by $argument; resolve it here", known[path]?.containsKey(argument) == true)
                known.getValue(path).getValue(argument) ?: continue
            }
            assertTrue("$path: preferences file $name neither in the backup nor excluded", name in covered)
        }
    }

    @Test fun privateFilesAndOtherStorageAreAccountedFor() {
        // Files of the app outside its databases and preferences. Each use is listed with the excluded name it writes.
        val allowed = mapOf("org/bolusai/next/forecast/SqliteOutcomeSeedStore.kt" to org.bolusai.next.forecast.OutcomeSeedFile.NAME)
        val uses = sources.filter { (_, text) ->
            Regex("\\bfilesDir\\b|openFileOutput|noBackupFilesDir|getDir\\(|dataStore|Room\\.databaseBuilder").containsMatchIn(text)
        }.map { it.first }
        assertEquals(allowed.keys, uses.toSet())
        assertTrue(allowed.values.all { it in BackupRegistry.excluded })
    }

    @Test fun idsAreUniqueAndEveryExclusionHasAReason() {
        val ids = BackupRegistry.databases.map { it.id } + BackupRegistry.preferences.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(registered.size, BackupRegistry.databases.size + BackupRegistry.preferences.size)
        assertTrue(BackupRegistry.excluded.values.all { it.length > 20 })
        assertTrue((registered intersect BackupRegistry.excluded.keys).isEmpty())
    }
}
