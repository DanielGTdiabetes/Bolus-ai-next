package org.bolusai.next.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every local file of the app is either in the backup or expressly left out with its reason (ADR 0070). A new
 * database, preferences file, private file or key store fails here until it is added to [BackupRegistry]: one line
 * and its case in the store round trip.
 */
class BackupRegistryCoverageTest {
    private val root = listOf(File("src/main/java"), File("android/app/src/main/java")).first { it.isDirectory }

    private val sources: List<Pair<String, String>> by lazy {
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(root).invariantSeparatorsPath to it.readText() }.toList()
    }

    private val covered: Set<String> = BackupRegistry.databases.map { it.fileName }.toSet() +
        BackupRegistry.preferences.map { it.fileName } + BackupRegistry.excluded.keys

    /** Preferences named by a constant, resolved per file; the backup's own adapter passes any name through. */
    private val namedByConstant: Map<String, Map<String, String?>> = mapOf(
        "org/bolusai/next/ui/AppearanceBlock.kt" to mapOf("FILE" to org.bolusai.next.ui.ThemePreference.FILE),
        "org/bolusai/next/lockscreen/LockScreenSettings.kt" to
            mapOf("FILE" to org.bolusai.next.lockscreen.StoredLockScreenChoice.FILE),
        "org/bolusai/next/stats/GlucoseStatsRange.kt" to mapOf("FILE" to org.bolusai.next.stats.StoredStatsRange.FILE),
        "org/bolusai/next/mealreview/MealReviewLimitsStore.kt" to
            mapOf("FILE" to org.bolusai.next.mealreview.StoredReviewLimits.FILE),
        "org/bolusai/next/doses/RapidInsulinStore.kt" to mapOf("FILE" to org.bolusai.next.doses.StoredRapidInsulin.FILE),
        "org/bolusai/next/ui/IsfCheckBlock.kt" to mapOf("FILE" to org.bolusai.next.ui.StoredIsfRuns.FILE),
        "org/bolusai/next/mealphoto/KeystorePhotoSettingsStore.kt" to
            mapOf("FILE" to org.bolusai.next.mealphoto.KeystorePhotoSettingsStore.FILE),
        "org/bolusai/next/externalsync/ExternalSyncSettingsStore.kt" to
            mapOf("FILE" to org.bolusai.next.externalsync.KeystoreExternalSettingsStore.FILE),
        "org/bolusai/next/doses/DualReminder.kt" to mapOf("FILE" to org.bolusai.next.doses.PreferencesDualReminderRecord.FILE),
        "org/bolusai/next/alerts/HypoFullScreen.kt" to mapOf("FILE" to org.bolusai.next.alerts.StoredFullScreenAlertSwitch.FILE),
        // ADR 0104: the last choice of the box of the basal form.
        "org/bolusai/next/basal/BasalWakeChoice.kt" to mapOf("FILE" to org.bolusai.next.basal.StoredBasalWakeChoice.FILE),
        // ADR 0120: the pairs of time zones already notified.
        "org/bolusai/next/zone/ZoneNotices.kt" to mapOf("FILE" to org.bolusai.next.zone.PreferencesZoneNoticeRecord.FILE),
        // ADR 0115: the switch of the earlier low warning with exercise.
        "org/bolusai/next/exercise/ExerciseLowAlert.kt" to
            mapOf("FILE" to org.bolusai.next.exercise.StoredExerciseLowAlertSwitch.FILE),
        "org/bolusai/next/backup/AndroidSql.kt" to mapOf("name" to null),
        "org/bolusai/next/backup/LocalBackups.kt" to mapOf("prefix + PREFERENCES" to LocalBackups.PREFERENCES),
    )

    /** Uses of storage other than databases and preferences, each with the excluded name it writes. */
    private val otherStorage: Map<String, String> =
        mapOf("org/bolusai/next/forecast/SqliteOutcomeSeedStore.kt" to org.bolusai.next.forecast.OutcomeSeedFile.NAME,
            // ADR 0093: the input file of the seed of the meal path, deleted once imported.
            "org/bolusai/next/forecast/SqliteMealPathSeedStore.kt" to org.bolusai.next.forecast.MealPathSeedFile.NAME,
            // ADR 0062: the Keystore key that encrypts the photo API keys; it belongs to the excluded photo settings.
            "org/bolusai/next/mealphoto/KeystorePhotoSettingsStore.kt" to org.bolusai.next.mealphoto.KeystorePhotoSettingsStore.FILE,
            // ADR 0092: the Keystore key that encrypts the Nightscout secret; it belongs to the excluded write settings.
            "org/bolusai/next/externalsync/ExternalSyncSettingsStore.kt" to
                org.bolusai.next.externalsync.KeystoreExternalSettingsStore.FILE,
            // ADR 0116: the private folder of the automatic copy; the files of the folder only take its name from there.
            "org/bolusai/next/backup/AutoBackups.kt" to AutoBackupFolder.NAME,
            "org/bolusai/next/backup/AutoBackupFiles.kt" to AutoBackupFolder.NAME)

    /**
     * ADR 0092: reads the system certificate authorities (the read-only `AndroidCAStore`) into a key store held in memory
     * for one connection. It stores nothing of the app, so there is nothing to copy or exclude.
     */
    private val readsSystemAuthoritiesOnly = setOf("org/bolusai/next/externalsync/NightscoutTransport.kt")

    private val otherStoragePattern = Regex("\\bfilesDir\\b|openFileOutput|noBackupFilesDir|getDir\\(|cacheDir|dataStore|" +
        "DataStore|Room\\.databaseBuilder|openOrCreateDatabase|getDefaultSharedPreferences|EncryptedSharedPreferences|" +
        "KeyStore|AndroidKeyStore")

    /** Every file name or use of storage in [files] that the registry does not account for. */
    private fun uncovered(files: List<Pair<String, String>>): List<String> {
        val problems = ArrayList<String>()
        for ((path, text) in files) {
            Regex("\"([A-Za-z0-9_.-]+\\.db)\"").findAll(text).map { it.groupValues[1] }
                .filterNot { it in covered }.forEach { problems += "$path: database $it" }
            // A helper is a database even if its name is not a literal in the same file.
            if ("SQLiteOpenHelper(" in text && Regex("\"[A-Za-z0-9_.-]+\\.db\"").find(text) == null &&
                "DATABASE_NAME" !in text) problems += "$path: database without a declared name"
            Regex("getSharedPreferences\\(\\s*([^,]+),").findAll(text).map { it.groupValues[1].trim() }.forEach { argument ->
                if (argument.startsWith("\"")) {
                    val name = argument.trim('"')
                    if (name !in covered) problems += "$path: preferences $name"
                } else {
                    val known = namedByConstant[path]
                    if (known == null || !known.containsKey(argument)) problems += "$path: preferences named by $argument"
                    else known.getValue(argument)?.let { if (it !in covered) problems += "$path: preferences $it" }
                }
            }
            if (otherStoragePattern.containsMatchIn(text) && path !in otherStorage && path !in readsSystemAuthoritiesOnly) {
                problems += "$path: other storage"
            }
        }
        return problems
    }

    @Test fun everyLocalFileOfTheAppIsRegisteredOrExcluded() {
        assertTrue(sources.size > 50)
        assertEquals(emptyList<String>(), uncovered(sources))
        assertTrue(otherStorage.values.all { it in BackupRegistry.excluded })
        // The registered names are really used by the app.
        val text = sources.joinToString("\n") { it.second }
        assertTrue(BackupRegistry.databases.all { "\"${it.fileName}\"" in text })
    }

    @Test fun aNewStoreThatIsNotRegisteredFails() {
        val synthetic = listOf(
            "org/bolusai/next/diagnostics/DiagnosticLog.kt" to "const val DATABASE_NAME = \"not-registered-example.db\"",
            "org/bolusai/next/photo/PhotoSettings.kt" to "context.getSharedPreferences(\"plate-photo\", Context.MODE_PRIVATE)",
            "org/bolusai/next/photo/PhotoKeys.kt" to "context.getSharedPreferences(FILE, Context.MODE_PRIVATE)",
            "org/bolusai/next/photo/PhotoCipher.kt" to "KeyStore.getInstance(\"AndroidKeyStore\")",
            "org/bolusai/next/cache/Notes.kt" to "File(context.filesDir, \"notes.txt\")",
            "org/bolusai/next/x/Helper.kt" to "object : SQLiteOpenHelper(context, name, null, 1) {}",
        )
        assertEquals(listOf(
            "org/bolusai/next/diagnostics/DiagnosticLog.kt: database not-registered-example.db",
            "org/bolusai/next/photo/PhotoSettings.kt: preferences plate-photo",
            "org/bolusai/next/photo/PhotoKeys.kt: preferences named by FILE",
            "org/bolusai/next/photo/PhotoCipher.kt: other storage",
            "org/bolusai/next/cache/Notes.kt: other storage",
            "org/bolusai/next/x/Helper.kt: database without a declared name",
        ), uncovered(synthetic))
    }

    @Test fun idsAreUniqueAndEveryExclusionHasAReason() {
        val ids = BackupRegistry.databases.map { it.id } + BackupRegistry.preferences.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        val names = BackupRegistry.databases.map { it.fileName } + BackupRegistry.preferences.map { it.fileName }
        assertEquals(names.size, names.toSet().size)
        assertTrue(BackupRegistry.excluded.values.all { it.length > 20 })
        assertTrue((names.toSet() intersect BackupRegistry.excluded.keys).isEmpty())
    }
}
