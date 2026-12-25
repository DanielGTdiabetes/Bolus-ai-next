package org.bolusai.backup

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ADR 0116 with synthetic stores, a private folder and a destination in memory. No file, no provider, no clock. */
class AutoBackupTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val now = 1_800_000_000_000L / day * day + 9 * hour

    /** UTC days: the calendar rule is what is tested, not a zone. */
    private object Days : LocalDays {
        private const val DAY = 24 * 3_600_000L
        override fun day(epochMs: Long) = epochMs.floorDiv(DAY).toString()
        override fun nextDayStart(epochMs: Long) = (epochMs.floorDiv(DAY) + 1) * DAY
    }

    private class Doses(var text: String = "4 U", var unreadable: Boolean = false) : BackupParticipant {
        override val id = "insulin-doses"
        override val kind = StoreKind.SQLITE
        override val schemaVersion = 1
        override fun export(writer: BackupWriter): StoreSummary {
            writer.beginStore(id, kind, 1, listOf(SqlObject("table", "t", "t", "CREATE TABLE t (a TEXT)")))
            writer.beginTable("t", listOf("rowid", "a"))
            writer.row(listOf(BackupValue.Integer(1), BackupValue.Text(text)))
            if (unreadable) throw IllegalStateException("synthetic")
            writer.endTable()
            return writer.endStore()
        }
        override fun occupancy() = Occupancy.HAS_DATA
        override fun stage(schemaVersion: Int, objects: List<SqlObject>): StoreStage = error("no restore here")
    }

    private class Source(private val stores: LocalBackup) : AutoBackupSource {
        var exports = 0
        override fun export(sink: ByteSink, createdAtEpochMs: Long): BackupSummary {
            exports++
            return stores.export(sink, BackupHeader(BackupFormat.VERSION, "0.1.0-test", createdAtEpochMs))
        }
        override fun inspect(source: ByteSource) = stores.inspect(source)
    }

    private class States(var state: AutoBackupState = AutoBackupState()) : AutoBackupStateStore {
        var unreadable = false
        var refuseWritesAfter = Int.MAX_VALUE
        val written = ArrayList<AutoBackupState>()
        override fun read() = if (unreadable) AutoBackupStateRead.Failed(AutoBackupCodes.STATE_UNREADABLE)
            else AutoBackupStateRead.Loaded(state)
        override fun write(state: AutoBackupState): Boolean {
            if (written.size >= refuseWritesAfter) return false
            written += state
            this.state = state
            return true
        }
    }

    private class Vault : AutoBackupVault {
        var provisional: ByteArray? = null
        var kept: ByteArray? = null
        var full = false
        var damageOnDisk = false
        override fun <T> writeProvisional(block: (ByteSink) -> T): T {
            val out = Bytes()
            val result = block { if (full) throw IllegalStateException("no space") else out.write(it) }
            provisional = out.bytes().also { if (damageOnDisk) it[it.size / 2] = 0 }
            return result
        }
        override fun <T> readProvisional(block: (ByteSource) -> T): T = block(source(provisional!!))
        override fun keepProvisional() { kept = provisional; provisional = null }
        override fun <T> readKept(block: (ByteSource) -> T): T = block(source(kept!!))
        override fun clearProvisional() { provisional = null }
        override fun dropKept() { kept = null }
    }

    private class Document(var content: ByteArray = ByteArray(0)) : AutoBackupDocument {
        var unreachable: String? = null
        var cutAfter: Int? = null
        /** A cut write fails, or says nothing when [silent]. */
        var silent = false
        var refuse = false
        /** Reads that still return the earlier content after a write: a slow provider. */
        var staleReads = 0
        private var stale = 0
        private var earlier: ByteArray? = null
        var writes = 0

        override fun <T> read(block: (ByteSource) -> T): T {
            unreachable?.let { throw AutoBackupRefused(it) }
            val old = earlier
            if (old != null && stale > 0) { stale--; return block(source(old)) }
            return block(source(content))
        }

        override fun replace(oldBytes: Long, newBytes: Long, block: (ByteSink) -> Unit) {
            unreachable?.let { throw AutoBackupRefused(it) }
            if (refuse) throw AutoBackupRefused(AutoBackupCodes.REPLACE_REFUSED)
            assertEquals(content.size.toLong(), oldBytes)
            writes++
            val out = Bytes()
            block(out::write)
            val whole = out.bytes()
            assertEquals(whole.size.toLong(), newBytes)
            earlier = content
            stale = staleReads
            val cut = cutAfter
            content = if (cut == null) whole else whole.copyOf(cut)
            if (cut != null && !silent) throw AutoBackupRefused(AutoBackupCodes.WRITE_CUT)
        }
    }

    private class Bytes {
        private val chunks = ArrayList<ByteArray>()
        fun write(bytes: ByteArray) { chunks += bytes.copyOf() }
        fun bytes(): ByteArray {
            val all = ByteArray(chunks.sumOf { it.size })
            var at = 0
            chunks.forEach { it.copyInto(all, at); at += it.size }
            return all
        }
    }

    private companion object {
        fun source(bytes: ByteArray): ByteSource {
            var at = 0
            return ByteSource { buffer, offset, length ->
                if (at == bytes.size) -1 else {
                    val n = minOf(length, bytes.size - at, 97)
                    bytes.copyInto(buffer, offset, at, at + n)
                    at += n
                    n
                }
            }
        }
    }

    private inner class Phone(state: AutoBackupState = AutoBackupState().choosing("content://x", "copia.json", now)) {
        val doses = Doses()
        val stores = LocalBackup(listOf(doses))
        val source = Source(stores)
        val states = States(state)
        val vault = Vault()
        var document = Document()
        var restoring = false
        var pauses = 0
        val copy = AutoBackup(states, source, vault, { document }, Days, { restoring }, { pauses++ })

        val state get() = states.state
        fun run(at: Long = now, force: Boolean = false) = copy.run(at, force)
        fun valid(bytes: ByteArray?): BackupSummary? =
            bytes?.let { (stores.inspect(source(it)) as? BackupInspection.Valid)?.summary }

        /** The promise of the ADR: whatever happened, one whole verified copy exists somewhere. */
        fun assertOneGoodCopy() = assertTrue(valid(document.content) != null || valid(vault.kept) != null)
    }

    @Test fun offByDefaultNothingIsMadeOrTouched() {
        val phone = Phone(AutoBackupState())
        assertEquals(AutoBackupRun.Off, phone.run())
        assertEquals(0, phone.source.exports)
        assertEquals(0, phone.document.writes)
        assertTrue(phone.states.written.isEmpty())
        assertNull(AutoBackupRules.nextAlarm(phone.state, now, Days))
        assertFalse(AutoBackupRules.noticeDue(phone.state, now + 30 * day, Days))
        // Enabled without a file, or a file without the switch, is not on either.
        assertFalse(AutoBackupState(enabled = true).active)
        assertFalse(AutoBackupState(destination = AutoBackupDestination("content://x", null, now)).active)
    }

    @Test fun theCopyIsVerifiedDeliveredReadBackAndOnlyThenRecorded() {
        val phone = Phone()
        assertEquals(AutoBackupRun.Copied, phone.run())
        val summary = assertNotNull(phone.valid(phone.document.content))
        assertEquals(now, summary.header.createdAtEpochMs)
        assertEquals(listOf("insulin-doses"), summary.stores.map { it.id })
        val good = assertNotNull(phone.state.lastGood)
        assertEquals(AutoBackupCopy(now, Sha256().apply { update(phone.document.content) }.hex(),
            phone.document.content.size.toLong()), good)
        assertTrue(phone.state.destination!!.proven)
        assertNull(phone.state.failure)
        assertNull(phone.state.startedAtEpochMs)
        assertNull(phone.vault.kept)
        assertNull(phone.vault.provisional)
        // Before the destination was touched its hash was on record, and nothing said «done» until the end.
        assertEquals(good.sha256, phone.states.written.first { it.attemptedSha256 != null }.attemptedSha256)
        assertTrue(phone.states.written.dropLast(1).all { it.lastGood == null })
    }

    @Test fun onceADayAndAgainTheNextLocalDay() {
        val phone = Phone()
        phone.run()
        assertEquals(AutoBackupRun.NotDue, phone.run(now + 5 * 60_000))
        assertEquals(AutoBackupRun.NotDue, phone.run(now + 14 * hour))
        assertEquals(1, phone.source.exports)
        assertEquals((now / day + 1) * day + AutoBackupRules.ALARM_AFTER_DAY_START_MS,
            AutoBackupRules.nextAlarm(phone.state, now + hour, Days))
        phone.doses.text = "5 U"
        // Fifteen hours later, but another day.
        assertEquals(AutoBackupRun.Copied, phone.run(now + 15 * hour))
        assertEquals(2, phone.source.exports)
        assertEquals(now + 15 * hour, phone.valid(phone.document.content)?.header?.createdAtEpochMs)
    }

    @Test fun aCutWriteLeavesTheVerifiedCopyKeptAndGoesAgainAtTheNextChance() {
        val phone = Phone()
        phone.run()
        phone.document.cutAfter = 40
        val next = now + day
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.WRITE_CUT), phone.run(next))
        assertNull(phone.valid(phone.document.content))
        assertEquals(next, phone.valid(phone.vault.kept)?.header?.createdAtEpochMs)
        assertEquals(now, phone.state.lastGood?.createdAtEpochMs)
        assertEquals(AutoBackupFailure(AutoBackupCodes.WRITE_CUT, null, next, next), phone.state.failure)
        phone.assertOneGoodCopy()
        // Not at once: the next chance comes with the next reading.
        assertEquals(AutoBackupRun.NotDue, phone.run(next + 5 * 60_000))
        assertEquals(next + AutoBackupRules.RETRY_AFTER_MS, AutoBackupRules.nextAlarm(phone.state, next + 5 * 60_000, Days))
        phone.document.cutAfter = null
        val exports = phone.source.exports
        assertEquals(AutoBackupRun.Copied, phone.run(next + AutoBackupRules.RETRY_AFTER_MS))
        // The kept copy went out: no second export.
        assertEquals(exports, phone.source.exports)
        assertEquals(next, phone.state.lastGood?.createdAtEpochMs)
        assertNull(phone.vault.kept)
        assertNull(phone.state.failure)
    }

    @Test fun theLongerItFailsTheLessOftenItTries() {
        val phone = Phone()
        phone.document.unreachable = AutoBackupCodes.PROVIDER_UNREACHABLE
        val attempts = ArrayList<Long>()
        // A reading every five minutes for two days.
        for (at in now until now + 2 * day step 5 * 60_000L) if (phone.run(at) is AutoBackupRun.Failed) attempts += (at - now) / hour
        assertEquals(listOf<Long>(0, 1, 2, 4, 8, 14, 20, 26, 32, 38, 44), attempts)
        // The person can always ask for it now.
        phone.document.unreachable = null
        assertEquals(AutoBackupRun.Copied, phone.run(now + 44 * hour + 1, force = true))
    }

    @Test fun aCutTheProviderHidesIsSeenByTheReadBack() {
        val phone = Phone()
        phone.document.cutAfter = 40
        phone.document.silent = true
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.READ_BACK_MISMATCH), phone.run())
        assertNull(phone.state.lastGood)
        assertFalse(phone.state.destination!!.proven)
        assertEquals(2, phone.pauses)
        phone.assertOneGoodCopy()
    }

    @Test fun aSlowProviderIsRecognisedLaterWithoutWritingAgain() {
        val phone = Phone()
        phone.document.staleReads = 1
        assertEquals(AutoBackupRun.Copied, phone.run())
        // One day later it takes longer than the reads of the same run.
        phone.document.staleReads = 3
        val next = now + day
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.READ_BACK_MISMATCH), phone.run(next))
        val writes = phone.document.writes
        assertEquals(AutoBackupRun.Copied, phone.run(next + hour))
        assertEquals(writes, phone.document.writes)
        assertEquals(next, phone.state.lastGood?.createdAtEpochMs)
    }

    @Test fun aLostPermissionKeepsTheCopySaysWhyAndSinceWhen() {
        val phone = Phone()
        phone.run()
        val earlier = phone.document.content.copyOf()
        phone.document.unreachable = AutoBackupCodes.PERMISSION_LOST
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.PERMISSION_LOST), phone.run(now + day))
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.PERMISSION_LOST), phone.run(now + 2 * day))
        assertEquals(AutoBackupFailure(AutoBackupCodes.PERMISSION_LOST, null, now + day, now + 2 * day), phone.state.failure)
        assertEquals(now, phone.state.lastGood?.createdAtEpochMs)
        // Unreachable is never written: what was there is still whole, and the newest copy waits in the phone.
        assertTrue(earlier.contentEquals(phone.document.content))
        assertEquals(now + 2 * day, phone.valid(phone.vault.kept)?.header?.createdAtEpochMs)
    }

    @Test fun aProviderThatRefusesToReplaceKeepsWhatItHad() {
        val phone = Phone()
        phone.run()
        phone.document.refuse = true
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.REPLACE_REFUSED), phone.run(now + day))
        assertEquals(now, phone.valid(phone.document.content)?.header?.createdAtEpochMs)
    }

    @Test fun anUnreadableStoreNeverReplacesAGoodCopy() {
        val phone = Phone()
        phone.run()
        phone.doses.unreadable = true
        assertEquals(AutoBackupRun.Failed(BackupCodes.EXPORT_FAILED, "insulin-doses"), phone.run(now + day))
        assertEquals("insulin-doses", phone.state.failure?.store)
        assertEquals(now, phone.valid(phone.document.content)?.header?.createdAtEpochMs)
        assertNull(phone.vault.provisional)
        assertNull(phone.vault.kept)
    }

    @Test fun anUnreadableStoreStillLetsTheKeptCopyOut() {
        val phone = Phone()
        phone.document.unreachable = AutoBackupCodes.PROVIDER_UNREACHABLE
        phone.run()
        phone.document.unreachable = null
        phone.doses.unreadable = true
        assertEquals(AutoBackupRun.Failed(BackupCodes.EXPORT_FAILED, "insulin-doses"), phone.run(now + day))
        assertEquals(now, phone.state.lastGood?.createdAtEpochMs)
        assertNotNull(phone.valid(phone.document.content))
        assertNull(phone.vault.kept)
        // The failure of today's copy stays, since the first day there was none.
        assertEquals(now, phone.state.failure?.sinceEpochMs)
    }

    @Test fun aCopyThatDoesNotReadBackFromThePhoneIsNotKept() {
        val damaged = Phone()
        damaged.vault.damageOnDisk = true
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.NOT_VERIFIED), damaged.run())
        assertNull(damaged.vault.kept)
        assertEquals(0, damaged.document.writes)
        val full = Phone()
        full.vault.full = true
        assertIs<AutoBackupRun.Failed>(full.run())
        assertEquals(0, full.document.writes)
    }

    @Test fun nothingRunsWhileARestoreRunsOrIsMarked() {
        val running = Phone().apply { restoring = true }
        assertEquals(AutoBackupRun.Skipped(AutoBackupCodes.RESTORE_PENDING), running.run(force = true))
        val marked = Phone(AutoBackupState().choosing("content://x", null, now).copy(restoreMarked = true))
        assertEquals(AutoBackupRun.Skipped(AutoBackupCodes.RESTORE_PENDING), marked.run(force = true))
        listOf(running, marked).forEach {
            assertEquals(0, it.source.exports)
            assertEquals(0, it.document.writes)
            assertTrue(it.states.written.isEmpty())
        }
        val after = AutoBackupState.AFTER_RESTORE
        assertFalse(after.active)
        assertNull(after.destination)
    }

    @Test fun aClockSetBackMakesANewCopyAndDoesNotRepeatIt() {
        val phone = Phone()
        phone.run(now + 10 * day)
        assertEquals(AutoBackupRun.Copied, phone.run(now))
        assertEquals(now, phone.state.lastGood?.createdAtEpochMs)
        assertEquals(AutoBackupRun.NotDue, phone.run(now + hour))
        // A failure «in the future» does not hold the next attempt until the clock gets there.
        phone.document.unreachable = AutoBackupCodes.FILE_MISSING
        phone.run(now + 20 * day)
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.FILE_MISSING), phone.run(now + day))
        assertEquals(now + day, phone.state.failure?.sinceEpochMs)
    }

    @Test fun aRunTheSystemKilledIsAFailedAttemptWithItsCause() {
        val phone = Phone(AutoBackupState().choosing("content://x", null, now).copy(startedAtEpochMs = now))
        assertEquals(AutoBackupRun.NotDue, phone.run(now + 5 * 60_000))
        assertEquals(AutoBackupCodes.INTERRUPTED, phone.state.failure?.code)
        assertNull(phone.state.startedAtEpochMs)
        assertEquals(AutoBackupRun.Copied, phone.run(now + AutoBackupRules.RETRY_AFTER_MS))
    }

    @Test fun withoutARecordNothingIsClaimedAndTheNextRunSettlesIt() {
        val none = Phone().apply { states.refuseWritesAfter = 0 }
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.STATE_NOT_SAVED), none.run())
        assertEquals(0, none.source.exports)
        // The end is not recorded: the private copy stays until the destination is found equal to it.
        val late = Phone().apply { states.refuseWritesAfter = 2 }
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.STATE_NOT_SAVED), late.run())
        assertNotNull(late.vault.kept)
        late.states.refuseWritesAfter = Int.MAX_VALUE
        assertEquals(AutoBackupRun.NotDue, late.run(now + 60_000))
        assertEquals(AutoBackupRun.Copied, late.run(now + hour))
        assertNull(late.vault.kept)
        val unreadable = Phone().apply { states.unreadable = true }
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.STATE_UNREADABLE), unreadable.run(force = true))
        assertEquals(0, unreadable.source.exports)
    }

    @Test fun aFileJustChosenThatHoldsAnotherCopyIsNotOverwritten() {
        val other = Phone()
        other.doses.text = "copia de otro teléfono"
        other.run(now - 5 * day)
        val phone = Phone().apply { document = Document(other.document.content.copyOf()) }
        assertEquals(AutoBackupRun.Failed(AutoBackupCodes.HOLDS_ANOTHER_COPY), phone.run(force = true))
        assertEquals(0, phone.document.writes)
        assertTrue(other.document.content.contentEquals(phone.document.content))
        // Anything that is not a copy was overwritten by the person's own choice in the system picker.
        val text = Phone().apply { document = Document("una nota".encodeToByteArray()) }
        assertEquals(AutoBackupRun.Copied, text.run(force = true))
    }

    @Test fun choosingTheSameFileAgainGoesOn() {
        val phone = Phone()
        phone.run()
        phone.states.state = phone.state.turnedOff()
        assertEquals(now, phone.state.lastGood?.createdAtEpochMs)
        assertEquals(AutoBackupRun.Off, phone.run(now + day))
        phone.states.state = phone.state.choosing("content://x", "copia.json", now + day)
        assertEquals(AutoBackupRun.Copied, phone.run(now + day, force = true))
        // Another file on the same day needs its own copy.
        phone.states.state = phone.state.choosing("content://y", "otra.json", now + day)
        phone.document = Document()
        assertEquals(AutoBackupRun.Copied, phone.run(now + day + hour))
        assertNotNull(phone.valid(phone.document.content))
    }

    @Test fun theNoticeComesAfterThreeDaysOnceADayAndNotBefore() {
        val phone = Phone()
        phone.run()
        phone.document.unreachable = AutoBackupCodes.PERMISSION_LOST
        phone.run(now + day)
        val limit = now + AutoBackupRules.NOTICE_AFTER_MS
        assertFalse(AutoBackupRules.noticeDue(phone.state, limit - 1, Days))
        assertTrue(AutoBackupRules.noticeDue(phone.state, limit, Days))
        val noticed = phone.state.copy(noticedAtEpochMs = limit)
        assertFalse(AutoBackupRules.noticeDue(noticed, limit + hour, Days))
        assertTrue(AutoBackupRules.noticeDue(noticed, limit + day, Days))
        // Never a good copy: it counts from the day the file was chosen. Off, never.
        val never = AutoBackupState().choosing("content://x", null, now)
        assertFalse(AutoBackupRules.noticeDue(never, limit - 1, Days))
        assertTrue(AutoBackupRules.noticeDue(never, limit, Days))
        assertFalse(AutoBackupRules.noticeDue(never.turnedOff(), limit + 9 * day, Days))
        // The clock set back does not hide the lack of a copy for ever: it counts from the first failure since.
        val back = phone.state.copy(lastGood = phone.state.lastGood!!.copy(createdAtEpochMs = now + 90 * day))
        assertFalse(AutoBackupRules.noticeDue(back, now + 2 * day, Days))
        assertTrue(AutoBackupRules.noticeDue(back, now + 4 * day, Days))
    }
}
