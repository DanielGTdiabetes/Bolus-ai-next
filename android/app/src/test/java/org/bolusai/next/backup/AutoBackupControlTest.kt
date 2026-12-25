package org.bolusai.next.backup

import org.bolusai.backup.AutoBackupCodes
import org.bolusai.backup.AutoBackupCopy
import org.bolusai.backup.AutoBackupDestination
import org.bolusai.backup.AutoBackupDocument
import org.bolusai.backup.AutoBackupFailure
import org.bolusai.backup.AutoBackupRefused
import org.bolusai.backup.AutoBackupRules
import org.bolusai.backup.AutoBackupRun
import org.bolusai.backup.AutoBackupSource
import org.bolusai.backup.AutoBackupState
import org.bolusai.backup.AutoBackupStateRead
import org.bolusai.backup.BackupCodes
import org.bolusai.backup.BackupFormat
import org.bolusai.backup.BackupHeader
import org.bolusai.backup.BackupInspection
import org.bolusai.backup.BackupValue
import org.bolusai.backup.ByteSink
import org.bolusai.backup.ByteSource
import org.bolusai.backup.RestoreOutcome
import org.bolusai.next.doses.DoseLedgerSchema
import org.bolusai.next.missedbolus.MissedBolusSchema
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * ADR 0116 over real files: SQLite stores with the app's own schemas, the private folder of the app and destinations
 * that are plain files, all in a temporary directory. The document providers of Android are the only thing faked.
 */
class AutoBackupControlTest {
    private lateinit var root: File
    private val madrid = ZoneId.of("Europe/Madrid")
    private val now = ZonedDateTime.of(2026, 12, 25, 9, 0, 0, 0, madrid).toInstant().toEpochMilli()
    private val hour = 3_600_000L
    private val day = 24 * hour

    @Before fun setUp() { root = Files.createTempDirectory("auto-backup-test").toFile() }
    @After fun tearDown() { root.deleteRecursively() }

    private val stores = mapOf(
        "insulin-doses" to JvmStore(mapOf(1 to DoseLedgerSchema.V1, 2 to DoseLedgerSchema.V2)),
        "missed-bolus" to JvmStore(mapOf(1 to MissedBolusSchema.V1)),
    )

    private fun stores(dir: File) = BackupStores(dir,
        stores.map { (id, store) -> BackupRegistry.DatabaseSpec(id, "$id.db", store.current) { _, _ -> error("android") } },
        emptyList(), JdbcDriver, { spec, name -> stores.getValue(spec.id).open(dir, name) }, { error("no preferences") })

    /** Documents are files; [refusals] is what the provider of an address answers instead. */
    private inner class Place : AutoBackupPlace {
        val held = LinkedHashSet<String>()
        val refusals = HashMap<String, String>()
        var cutAfter: Int? = null
        var keepRefused: String? = null
        fun file(address: String) = File(root, address)

        override fun keep(address: String): String? = keepRefused ?: null.also { held += address }
        override fun release(address: String) { held -= address }
        override fun name(address: String): String = address
        override fun document(address: String): AutoBackupDocument = object : AutoBackupDocument {
            private fun check() {
                if (address !in held) throw AutoBackupRefused(AutoBackupCodes.PERMISSION_LOST)
                refusals[address]?.let { throw AutoBackupRefused(it) }
                if (!file(address).exists()) throw AutoBackupRefused(AutoBackupCodes.FILE_MISSING)
            }
            override fun <T> read(block: (ByteSource) -> T): T {
                check()
                return file(address).inputStream().use { block(it.asSource()) }
            }
            override fun replace(oldBytes: Long, newBytes: Long, block: (ByteSink) -> Unit) {
                check()
                file(address).outputStream().use { block(it.asSink()) }
                cutAfter?.let {
                    file(address).writeBytes(file(address).readBytes().copyOf(it))
                    throw AutoBackupRefused(AutoBackupCodes.WRITE_CUT)
                }
            }
        }
    }

    private inner class Phone(name: String) {
        val databases = File(root, "$name-databases").apply { mkdirs() }
        val private = File(root, "$name-private")
        val backup = stores(databases)
        val place = Place()
        var restoring = false
        var unfinished = false
        val folder = AutoBackupFolder(private)
        val store = FileAutoBackupStateStore(folder)
        val control = AutoBackupControl(AutoBackupPorts(store, object : AutoBackupSource {
            override fun export(sink: ByteSink, createdAtEpochMs: Long) =
                backup.export(sink, BackupHeader(BackupFormat.VERSION, "0.0.0-test", createdAtEpochMs))
            override fun inspect(source: ByteSource) = backup.inspect(source)
        }, FileAutoBackupVault(folder), place, ZoneDays { madrid }, { unfinished }, {}), { restoring })

        init { stores.forEach { (id, store) -> store.open(databases, "$id.db") } }

        val state get() = (store.read() as AutoBackupStateRead.Loaded).state
        fun note(id: String) = JdbcDriver.open(File(databases, "missed-bolus.db"), OpenMode.READ).use {
            it.execute("INSERT INTO reminder_meals (meal_id, status, at_ms) VALUES ('$id', 'notified', 3000)")
        }
        fun document(name: String) = File(root, name).apply { createNewFile() }.name
        fun valid(file: File) = file.takeIf(File::exists)?.inputStream()?.use { (backup.inspect(it.asSource()) as? BackupInspection.Valid)?.summary }
        val privateFiles get() = private.list().orEmpty().toSet()
    }

    @Test fun offByDefaultAndNoFileIsCreated() {
        val phone = Phone("a")
        assertEquals(AutoBackupState(), phone.state)
        assertEquals(AutoBackupRun.Off, phone.control.run(now))
        assertNull(phone.control.nextAlarm(now))
        assertNull(phone.control.takeNotice(now + 30 * day))
        assertFalse(phone.private.exists())
    }

    @Test fun choosingAFileMakesTheCopyAndItRestoresWithTheExistingRestore() {
        val phone = Phone("a")
        phone.note("m-1")
        val file = phone.document("copia.json")
        assertEquals(AutoBackupRun.Copied, phone.control.choose(file, now))
        assertEquals(AutoBackupDestination(file, file, now, proven = true), phone.state.destination)
        assertEquals(now, phone.state.lastGood?.createdAtEpochMs)
        // Nothing private is left but the state itself.
        assertEquals(setOf(FileAutoBackupStateStore.FILE), phone.privateFiles)

        val target = File(root, "restored").apply { mkdirs() }
        val outcome = stores(target).restore { File(root, file).inputStream().buffered().asSource() }
        assertTrue(outcome.toString(), outcome is RestoreOutcome.Restored)
        val meals = ArrayList<List<BackupValue>>()
        JdbcDriver.open(File(target, "missed-bolus.db"), OpenMode.READ).use { c -> c.query("SELECT meal_id FROM reminder_meals") { meals += it } }
        assertEquals(listOf(listOf(BackupValue.Text("m-1"))), meals)
    }

    @Test fun oncePerLocalDayAlsoWhenTheClockChanges() {
        val phone = Phone("a")
        phone.control.choose(phone.document("copia.json"), now)
        assertEquals(AutoBackupRun.NotDue, phone.control.run(now + 14 * hour))
        // 00:30 in Madrid is another local day although it is still the 25th in UTC.
        assertEquals(AutoBackupRun.Copied, phone.control.run(now + 15 * hour + 30 * 60_000))
        assertEquals(ZonedDateTime.of(2026, 12, 27, 0, 10, 0, 0, madrid).toInstant().toEpochMilli(),
            phone.control.nextAlarm(now + 16 * hour))
        // Set back two days: a new copy with the date the phone has now, once.
        assertEquals(AutoBackupRun.Copied, phone.control.run(now - 2 * day))
        assertEquals(AutoBackupRun.NotDue, phone.control.run(now - 2 * day + hour))
        assertEquals(now - 2 * day, phone.state.lastGood?.createdAtEpochMs)
    }

    @Test fun aCutWriteKeepsTheWholeCopyInThePhoneAcrossARestart() {
        val phone = Phone("a")
        val file = phone.document("copia.json")
        phone.control.choose(file, now)
        phone.note("m-2")
        phone.place.cutAfter = 100
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.WRITE_CUT), phone.control.run(now + day))
        assertNull(phone.valid(File(root, file)))
        val kept = File(phone.private, FileAutoBackupVault.KEPT)
        assertEquals(now + day, phone.valid(kept)?.header?.createdAtEpochMs)
        // Another process: the state and the copy are read back from the private folder.
        phone.place.cutAfter = null
        assertEquals(phone.state, (FileAutoBackupStateStore(AutoBackupFolder(phone.private)).read() as AutoBackupStateRead.Loaded).state)
        assertEquals(AutoBackupRun.Copied, phone.control.run(now + day + hour))
        assertEquals(now + day, phone.valid(File(root, file))?.header?.createdAtEpochMs)
        assertFalse(kept.exists())
    }

    @Test fun aLostPermissionOrADeletedFileSaysSoAndLeavesTheCopyInThePhone() {
        val phone = Phone("a")
        val file = phone.document("copia.json")
        phone.control.choose(file, now)
        phone.place.held.clear()
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.PERMISSION_LOST), phone.control.run(now + day))
        assertEquals(now, phone.valid(File(root, file))?.header?.createdAtEpochMs)
        phone.place.held += file
        File(root, file).delete()
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.FILE_MISSING), phone.control.run(now + 2 * day))
        assertEquals(AutoBackupFailure(AutoBackupCodes.FILE_MISSING, null, now + day, now + 2 * day), phone.state.failure)
        assertEquals(now + 2 * day, phone.valid(File(phone.private, FileAutoBackupVault.KEPT))?.header?.createdAtEpochMs)
        // The way out: another file, which gets the copy at once; the right on the first one is given back.
        assertEquals(AutoBackupRun.Copied, phone.control.choose(phone.document("otra.json"), now + 2 * day))
        assertEquals(setOf("otra.json"), phone.place.held)
        assertNull(phone.state.failure)
    }

    @Test fun aFileTheSystemDoesNotLetKeepChangesNothing() {
        val phone = Phone("a")
        phone.control.choose(phone.document("copia.json"), now)
        val before = phone.state
        phone.place.keepRefused = AutoBackupCodes.PERMISSION_NOT_KEPT
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.PERMISSION_NOT_KEPT), phone.control.choose(phone.document("otra.json"), now + hour))
        assertEquals(before, phone.state)
        assertEquals(setOf("copia.json"), phone.place.held)
    }

    @Test fun aStoreThatCannotBeReadStopsTheCopyAndNamesIt() {
        val phone = Phone("a")
        val file = phone.document("copia.json")
        phone.control.choose(file, now)
        val good = File(root, file).readBytes()
        File(phone.databases, "insulin-doses.db").writeBytes(ByteArray(4_096) { 7 })
        val run = phone.control.run(now + day) as AutoBackupRun.Failed
        assertEquals("insulin-doses", run.store)
        assertEquals(BackupCodes.EXPORT_FAILED, run.code)
        assertTrue(good.contentEquals(File(root, file).readBytes()))
        assertEquals(setOf(FileAutoBackupStateStore.FILE), phone.privateFiles)
    }

    @Test fun aRestoreStopsItAndLeavesItOff() {
        val phone = Phone("a")
        val file = phone.document("copia.json")
        phone.control.choose(file, now)
        val before = phone.state
        // Refused, nothing changes afterwards; meanwhile nothing runs.
        assertNull(phone.control.beginRestore())
        phone.restoring = true
        assertEquals(AutoBackupRun.Skipped(AutoBackupCodes.RESTORE_PENDING), phone.control.run(now + day))
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.RESTORE_PENDING), phone.control.choose(file, now + day))
        phone.control.endRestore(false)
        phone.restoring = false
        assertEquals(before, phone.state)
        // Done, it is off and asks for a file.
        assertNull(phone.control.beginRestore())
        phone.control.endRestore(true)
        assertEquals(AutoBackupState.AFTER_RESTORE, phone.state)
        assertTrue(phone.place.held.isEmpty())
        assertEquals(AutoBackupRun.Off, phone.control.run(now + day))
    }

    @Test fun aRestoreWhoseProcessDiedIsWaitedForAndThenLeavesItOff() {
        val phone = Phone("a")
        phone.control.choose(phone.document("copia.json"), now)
        phone.control.beginRestore()
        phone.unfinished = true
        assertEquals(AutoBackupRun.Skipped(AutoBackupCodes.RESTORE_PENDING), phone.control.run(now + day))
        assertTrue(phone.state.restoreMarked)
        phone.unfinished = false
        assertEquals(AutoBackupRun.Off, phone.control.run(now + day))
        assertEquals(AutoBackupState.AFTER_RESTORE, phone.state)
    }

    @Test fun turningItOffForgetsThePrivateCopyAndKeepsTheDocument() {
        val phone = Phone("a")
        val file = phone.document("copia.json")
        phone.control.choose(file, now)
        phone.place.refusals[file] = AutoBackupCodes.PROVIDER_UNREACHABLE
        phone.control.run(now + day)
        assertNull(phone.control.turnOff())
        assertFalse(phone.state.active)
        assertEquals(now, phone.state.lastGood?.createdAtEpochMs)
        assertEquals(setOf(FileAutoBackupStateStore.FILE), phone.privateFiles)
        assertNotNull(phone.valid(File(root, file)))
        assertTrue(phone.place.held.isEmpty())
    }

    @Test fun theNoticeIsTakenOnceADayAndIsOverWithAGoodCopy() {
        val phone = Phone("a")
        val file = phone.document("copia.json")
        phone.control.choose(file, now)
        phone.place.refusals[file] = AutoBackupCodes.PROVIDER_UNREACHABLE
        phone.control.run(now + day)
        assertNull(phone.control.takeNotice(now + 2 * day))
        assertTrue(phone.control.noticeOver(now + 2 * day))
        val late = now + AutoBackupRules.NOTICE_AFTER_MS
        phone.control.run(late)
        assertEquals(AutoBackupCodes.PROVIDER_UNREACHABLE, phone.control.takeNotice(late)?.failure?.code)
        assertNull(phone.control.takeNotice(late + hour))
        assertFalse(phone.control.noticeOver(late + hour))
        assertNotNull(phone.control.takeNotice(late + day))
        phone.place.refusals.clear()
        assertEquals(AutoBackupRun.Copied, phone.control.run(late + 2 * day))
        assertTrue(phone.control.noticeOver(late + 2 * day))
        assertNull(phone.control.takeNotice(late + 2 * day))
    }

    @Test fun theStateIsStoredWholeAndHalfAStateIsNotAState() {
        val folder = AutoBackupFolder(File(root, "state"))
        val store = FileAutoBackupStateStore(folder)
        val copy = AutoBackupCopy(now, "a".repeat(64), 1_234)
        val full = AutoBackupState(true, AutoBackupDestination("content://x/a%3A1?b=c", "copia «ñ» = 1.json", now, true), copy,
            copy.copy(sha256 = "b".repeat(64)), "c".repeat(64), now + 1, AutoBackupFailure("x.y", "meal-log", now, now + 2), now + 3,
            restoreMarked = true, offAfterRestore = true)
        assertTrue(store.write(full))
        assertEquals(AutoBackupStateRead.Loaded(full), store.read())
        val file = folder.file(FileAutoBackupStateStore.FILE)
        val text = file.readText()
        for (broken in listOf("", text.replace("version=1", "version=2"), text.replace("enabled=true", "enabled=maybe"),
                text.lines().filterNot { it.startsWith("destination.chosen_at_ms") }.joinToString("\n"),
                text.replace("c".repeat(64), "c".repeat(63)))) {
            file.writeText(broken)
            assertEquals(AutoBackupStateRead.Failed(AutoBackupCodes.STATE_UNREADABLE), store.read())
        }
        // Unreadable is never «off»; choosing a file again is the way out.
        val phone = Phone("a")
        phone.private.mkdirs()
        File(phone.private, FileAutoBackupStateStore.FILE).writeText("")
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.STATE_UNREADABLE), phone.control.run(now))
        assertEquals(AutoBackupRun.Copied, phone.control.choose(phone.document("copia.json"), now))
    }

    @Test fun aProviderThatNeverAnswersIsLeftBehindAndNotCalledTwice() {
        val lane = TimedLane()
        val answer = CountDownLatch(1)
        val left = CountDownLatch(1)
        var cancelled = 0
        fun refused(block: () -> Unit): String = try { block(); "none" } catch (e: AutoBackupRefused) { e.code }
        assertEquals(AutoBackupCodes.PROVIDER_TOO_SLOW, refused { lane.run(50, { cancelled++ }) { answer.await(); left.countDown() } })
        assertEquals(1, cancelled)
        assertEquals(AutoBackupCodes.PROVIDER_TOO_SLOW, refused { lane.run(50, { cancelled++ }) { error("must not run") } })
        assertEquals(1, cancelled)
        answer.countDown()
        assertTrue(left.await(5, TimeUnit.SECONDS))
        // Once it left, the lane is free again; a cause passes through as it is.
        val end = System.nanoTime() + 5_000_000_000
        var result: String? = null
        while (result == null && System.nanoTime() < end) result = try { lane.run(1_000, {}) { "free" } } catch (_: AutoBackupRefused) { null }
        assertEquals("free", result)
        assertEquals(AutoBackupCodes.FILE_MISSING, refused { lane.run(1_000, {}) { throw AutoBackupRefused(AutoBackupCodes.FILE_MISSING) } })
    }
}
