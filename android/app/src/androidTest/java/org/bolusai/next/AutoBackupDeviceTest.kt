package org.bolusai.next

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.backup.AutoBackupCodes
import org.bolusai.backup.AutoBackupDocument
import org.bolusai.backup.AutoBackupRefused
import org.bolusai.backup.AutoBackupSource
import org.bolusai.backup.AutoBackupState
import org.bolusai.backup.AutoBackupStateRead
import org.bolusai.backup.BackupInspection
import org.bolusai.backup.ByteSink
import org.bolusai.backup.ByteSource
import org.bolusai.backup.RestoreOutcome
import org.bolusai.next.backup.AutoBackupFolder
import org.bolusai.next.backup.AutoBackupPlace
import org.bolusai.next.backup.AutoBackupPorts
import org.bolusai.next.backup.AutoBackups
import org.bolusai.next.backup.FileAutoBackupStateStore
import org.bolusai.next.backup.FileAutoBackupVault
import org.bolusai.next.backup.LocalBackupGuard
import org.bolusai.next.backup.LocalBackups
import org.bolusai.next.backup.SystemAutoBackupPlace
import org.bolusai.next.backup.ZoneDays
import org.bolusai.next.backup.asSink
import org.bolusai.next.backup.asSource
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.ui.AutoBackupText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneId

/**
 * ADR 0116 on the device with an injected destination in memory: the card of Ajustes → Datos, the copy over the
 * phone's own file system and the way in from the notice. The document picker, a document provider, the app's own
 * stores, its private folder, its alarm and its notice are never used.
 */
@RunWith(AndroidJUnit4::class)
class AutoBackupDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefix = "synthetic-auto-backup-"
    private val target = "synthetic-auto-restored-"
    private val folder = File(context.cacheDir, prefix + "folder")
    private val at = 1_798_185_600_000L

    /** One document in memory; [refused] is what its provider answers instead of opening it. */
    private class MemoryPlace : AutoBackupPlace {
        @Volatile var content = ByteArray(0)
        @Volatile var refused: String? = null
        override fun keep(address: String): String? = null
        override fun release(address: String) = Unit
        override fun name(address: String) = "sintética.json"
        override fun document(address: String) = object : AutoBackupDocument {
            override fun <T> read(block: (ByteSource) -> T): T {
                refused?.let { throw AutoBackupRefused(it) }
                return block(ByteArrayInputStream(content).asSource())
            }
            override fun replace(oldBytes: Long, newBytes: Long, block: (ByteSink) -> Unit) {
                content = ByteArrayOutputStream().also { block(it.asSink()) }.toByteArray()
            }
        }
    }

    private val place = MemoryPlace()

    @Before fun isolate() {
        folder.deleteRecursively()
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { SqliteClinicalProfileRepository(it, null) }
        AutoBackups.portsFactory = {
            val files = AutoBackupFolder(folder)
            val backups = LocalBackups(it, prefix)
            AutoBackupPorts(FileAutoBackupStateStore(files), object : AutoBackupSource {
                override fun export(sink: ByteSink, createdAtEpochMs: Long) = backups.exportAutomatic(sink, createdAtEpochMs)
                override fun inspect(source: ByteSource) = backups.stores.inspect(source)
            }, FileAutoBackupVault(files), place, ZoneDays { ZoneId.of("Europe/Madrid") }, { false }, {})
        }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        AutoBackups.portsFactory = null
        AutoBackups.load(context)
        until("released") { AutoBackups.view.read is AutoBackupStateRead.Failed && !AutoBackups.view.working }
        folder.deleteRecursively()
        listOf(prefix, target).forEach { context.deleteSharedPreferences(it + LocalBackups.PREFERENCES) }
    }

    private fun until(what: String, check: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < end) {
            if (check()) return
            SystemClock.sleep(25)
        }
        fail("Missing state: $what")
    }

    private fun view(activity: MainActivity, tag: String): View? =
        activity.findViewById<View>(R.id.app_shell).findViewWithTag(tag)

    private fun text(activity: MainActivity, tag: String): String? = (view(activity, tag) as? TextView)?.text?.toString()

    private fun await(scenario: ActivityScenario<MainActivity>, what: String, check: (MainActivity) -> Boolean) = until(what) {
        var done = false
        scenario.onActivity { done = check(it) }
        done
    }

    /** Through the action of the notice, which must land in Ajustes → Datos. */
    private fun launch(): ActivityScenario<MainActivity> = ActivityScenario.launch<MainActivity>(
        Intent(context, MainActivity::class.java).setAction(AutoBackups.ACTION_OPEN)).also { scenario ->
        await(scenario, "Ajustes → Datos") { view(it, "settings:DATA")?.isSelected == true && view(it, "auto_backup") != null }
    }

    private fun state() = (FileAutoBackupStateStore(AutoBackupFolder(folder)).read() as AutoBackupStateRead.Loaded).state

    @Test fun offByDefaultWithItsWarningsAndTheManualCopyAsBefore() {
        launch().use { scenario ->
            await(scenario, "read") { AutoBackups.view.read is AutoBackupStateRead.Loaded && !AutoBackups.view.working }
            scenario.onActivity { activity ->
                assertEquals(AutoBackupText.CHOOSE, text(activity, "auto_backup:choose"))
                assertEquals(AutoBackupText.WARNING, text(activity, "auto_backup:warning"))
                assertNull(view(activity, "auto_backup:last"))
                assertNull(view(activity, "auto_backup:off"))
                assertNotNull(view(activity, "backup:export"))
            }
            assertEquals(AutoBackupState(), state())
            assertEquals(0, place.content.size)
        }
    }

    @Test fun aChosenFileGetsAWholeCopyAFailureSaysWhyAndItCanBeTurnedOff() {
        launch().use { scenario ->
            AutoBackups.choose(context, "synthetic://document", at)
            await(scenario, "copied") { text(it, "auto_backup:last") == AutoBackupText.last(state(), ZoneId.systemDefault()) &&
                view(it, "auto_backup:off")?.isEnabled == true && view(it, "auto_backup:failure") == null }
            assertEquals(at, state().lastGood?.createdAtEpochMs)
            val inspection = LocalBackups(context, prefix).inspect { ByteArrayInputStream(place.content) }
            assertEquals(at, (inspection as BackupInspection.Valid).summary.header.createdAtEpochMs)
            assertEquals(setOf(FileAutoBackupStateStore.FILE), folder.list().orEmpty().toSet())

            place.refused = AutoBackupCodes.PERMISSION_LOST
            AutoBackups.retry(context, at + 60_000)
            await(scenario, "failure") { text(it, "auto_backup:failure")?.contains(AutoBackupText.cause(AutoBackupCodes.PERMISSION_LOST)) == true }
            assertTrue(File(folder, FileAutoBackupVault.KEPT).exists())

            await(scenario, "idle") { view(it, "auto_backup:off")?.isEnabled == true }
            scenario.onActivity { assertTrue(requireNotNull(view(it, "auto_backup:off")).performClick()) }
            await(scenario, "off") { text(it, "auto_backup:choose") == AutoBackupText.CHOOSE && view(it, "auto_backup:off") == null }
            assertFalse(state().active)
            assertFalse(File(folder, FileAutoBackupVault.KEPT).exists())
        }
    }

    @Test fun theExistingRestoreTakesTheAutomaticFileAndLeavesTheCopyOff() {
        launch().use { scenario ->
            AutoBackups.choose(context, "synthetic://document", at)
            until("copied") { state().lastGood != null && !AutoBackups.view.working }
            val outcome = LocalBackups(context, target).restore { ByteArrayInputStream(place.content) }
            assertTrue(outcome.toString(), outcome is RestoreOutcome.Restored)
            assertEquals(AutoBackupState.AFTER_RESTORE, state())
            AutoBackups.check(context)
            await(scenario, "off after the restore") {
                text(it, "auto_backup:off_after_restore") == AutoBackupText.OFF_AFTER_RESTORE && view(it, "auto_backup:off") == null
            }
        }
    }

    @Test fun withoutAnInjectedDestinationInstrumentationReachesNothing() {
        AutoBackups.portsFactory = null
        try {
            SystemAutoBackupPlace(context)
            fail("the document providers were reachable under instrumentation")
        } catch (e: IllegalStateException) {
            assertEquals(LocalBackupGuard.REAL_STORES_DENIED, e.message)
        }
        assertEquals(AutoBackupStateRead.Failed(LocalBackupGuard.REAL_STORES_DENIED), AutoBackups.read(context))
        var done = false
        AutoBackups.check(context) { done = true }
        until("ended") { done }
        assertFalse(File(context.noBackupFilesDir, AutoBackupFolder.NAME + "/" + FileAutoBackupVault.PROVISIONAL).exists())
    }
}
