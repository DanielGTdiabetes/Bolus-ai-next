package org.bolusai.backup

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Synthetic in-memory stores: the format, the validation and the all-or-nothing order, without any database. */
class LocalBackupTest {
    private class Fake(
        override val id: String,
        override val kind: StoreKind,
        override val schemaVersion: Int,
        var objects: List<SqlObject> = emptyList(),
        var tables: Map<String, List<List<BackupValue>>> = emptyMap(),
        var storedVersion: Int = schemaVersion,
        val failComplete: Boolean = false,
    ) : BackupParticipant {
        val discarded = ArrayList<String>()
        var staged: Pair<Int, Map<String, List<List<BackupValue>>>>? = null

        override fun export(writer: BackupWriter): StoreSummary? {
            if (tables.isEmpty()) return null
            writer.beginStore(id, kind, storedVersion, objects)
            tables.forEach { (name, rows) ->
                writer.beginTable(name, if (kind == StoreKind.PREFERENCES) BackupFormat.PREFERENCE_COLUMNS else listOf("rowid", "a"))
                rows.forEach(writer::row)
                writer.endTable()
            }
            return writer.endStore()
        }

        override fun occupancy(): Occupancy = if (tables.isEmpty()) Occupancy.EMPTY else Occupancy.HAS_DATA

        override fun stage(schemaVersion: Int, objects: List<SqlObject>): StoreStage = object : StoreStage {
            val built = LinkedHashMap<String, MutableList<List<BackupValue>>>()
            var table: String? = null
            override fun beginTable(name: String, columns: List<String>) { table = name; built[name] = ArrayList() }
            override fun row(values: List<BackupValue>) { built.getValue(table!!) += values }
            override fun endTable() { table = null }
            override fun complete() {
                check(!failComplete) { "synthetic failure" }
                staged = schemaVersion to built
            }
            override fun discard() { discarded += id }
        }
    }

    private val table = SqlObject("table", "t", "t", "CREATE TABLE t (a TEXT)")

    private fun sqlite(id: String = "doses", version: Int = 2) = Fake(id, StoreKind.SQLITE, version, listOf(table),
        mapOf("t" to listOf(
            listOf(BackupValue.Integer(1), BackupValue.Text("primera \"línea\"\n")),
            listOf(BackupValue.Integer(3), BackupValue.Null),
            listOf(BackupValue.Integer(4), BackupValue.Real("2.5")),
            listOf(BackupValue.Integer(5), BackupValue.Blob(byteArrayOf(0, 1, -1))),
        )))

    private fun prefs() = Fake("appearance", StoreKind.PREFERENCES, 1, tables = mapOf(BackupFormat.ENTRIES to listOf(
        listOf(BackupValue.Text("theme"), BackupValue.Text("string"), BackupValue.Text("DARK")))))

    private val header = BackupHeader(BackupFormat.VERSION, "0.1.0-test", 1_733_400_000_000)

    private fun file(vararg stores: Fake): ByteArray {
        val out = ArrayList<Byte>()
        LocalBackup(stores.toList()).export({ bytes -> bytes.forEach { out += it } }, header)
        return out.toByteArray()
    }

    private fun source(bytes: ByteArray): ByteSource {
        var position = 0
        return ByteSource { buffer, offset, length ->
            if (position == bytes.size) -1 else {
                val n = minOf(length, bytes.size - position, 7)
                bytes.copyInto(buffer, offset, position, position + n)
                position += n
                n
            }
        }
    }

    private fun empty() = listOf(Fake("doses", StoreKind.SQLITE, 2), Fake("appearance", StoreKind.PREFERENCES, 1))

    private fun inspect(bytes: ByteArray, participants: List<Fake> = empty()) = LocalBackup(participants).inspect(source(bytes))

    private fun invalid(bytes: ByteArray, participants: List<Fake> = empty()): String =
        assertIs<BackupInspection.Invalid>(inspect(bytes, participants)).code

    @Test fun roundTripKeepsEveryValueAndCountsRows() {
        val bytes = file(sqlite(), prefs())
        val text = bytes.decodeToString()
        assertTrue(text.startsWith("{\"format\":\"bolus-ai-next-local-backup\",\"formatVersion\":1,"))
        assertTrue(text.contains("\"createdAtUtc\":\"2024-12-05T12:00:00Z\""))
        val summary = assertIs<BackupInspection.Valid>(inspect(bytes)).summary
        assertEquals(listOf("doses" to 4L, "appearance" to 1L), summary.stores.map { it.id to it.rows })
        val targets = empty()
        val outcome = LocalBackup(targets).restore({ source(bytes) }) { }
        assertIs<RestoreOutcome.Restored>(outcome)
        assertEquals(2 to sqlite().tables, targets[0].staged)
        assertEquals(1 to prefs().tables, targets[1].staged)
    }

    @Test fun absentStoresAreNotWritten() {
        val summary = assertIs<BackupInspection.Valid>(inspect(file(Fake("doses", StoreKind.SQLITE, 2), prefs()))).summary
        assertEquals(listOf("appearance"), summary.stores.map { it.id })
    }

    @Test fun everyTruncationIsRefused() {
        val bytes = file(sqlite(), prefs())
        val end = bytes.decodeToString().trimEnd().encodeToByteArray().size
        for (length in 0 until end) {
            assertEquals(BackupCodes.TRUNCATED, invalid(bytes.copyOf(length)), "cut at $length")
        }
        assertIs<BackupInspection.Valid>(inspect(bytes.copyOf(end)))
    }

    @Test fun alteredContentFailsItsHash() {
        val text = file(sqlite(), prefs()).decodeToString()
        assertEquals(BackupCodes.HASH_MISMATCH, invalid(text.replace("DARK", "LITE").encodeToByteArray()))
        assertEquals(BackupCodes.HASH_MISMATCH, invalid(text.replace("[3,null]", "[3,7]").encodeToByteArray()))
        assertEquals(BackupCodes.COUNT_MISMATCH, invalid(text.replace("\"rowCount\":4", "\"rowCount\":5").encodeToByteArray()))
    }

    @Test fun whitespaceIsNotPartOfTheHash() {
        val text = file(sqlite(), prefs()).decodeToString()
        assertIs<BackupInspection.Valid>(inspect(text.replace(",\"tables\"", " ,\r\n \"tables\"").encodeToByteArray()))
    }

    @Test fun laterFormatOrSchemaIsRefused() {
        val text = file(sqlite(), prefs()).decodeToString()
        assertEquals(BackupCodes.FUTURE_FORMAT, invalid(text.replace("\"formatVersion\":1", "\"formatVersion\":2").encodeToByteArray()))
        val future = file(sqlite(version = 3))
        assertEquals(BackupCodes.FUTURE_SCHEMA, invalid(future))
        assertEquals(BackupCodes.UNKNOWN_STORE, invalid(file(sqlite(id = "stats"))))
    }

    @Test fun otherDocumentsAreRefused() {
        assertEquals(BackupCodes.NOT_A_BACKUP, invalid("{\"format\":\"something-else\"}".encodeToByteArray()))
        assertEquals(BackupCodes.MALFORMED, invalid("[]".encodeToByteArray()))
        assertEquals(BackupCodes.TRAILING_DATA, invalid(file(prefs()) + "{}".encodeToByteArray()))
        val text = file(prefs()).decodeToString()
        val duplicated = text.replace("\n],\"storeCount\":1", "," + text.substringAfter("\"stores\":[").substringBefore("\n],") + "\n],\"storeCount\":2")
        assertEquals(BackupCodes.DUPLICATE_STORE, invalid(duplicated.encodeToByteArray()))
    }

    @Test fun earlierSchemaIsStagedAtItsOwnVersion() {
        val bytes = file(sqlite().apply { storedVersion = 1 })
        val targets = empty()
        assertIs<RestoreOutcome.Restored>(LocalBackup(targets).restore({ source(bytes) }) { })
        assertEquals(1, targets[0].staged?.first)
    }

    @Test fun aPhoneWithDataIsRefusedBeforeAnythingIsBuilt() {
        val bytes = file(sqlite(), prefs())
        val targets = listOf(Fake("doses", StoreKind.SQLITE, 2), prefs())
        var committed = false
        val outcome = LocalBackup(targets).restore({ source(bytes) }) { committed = true }
        assertEquals(RestoreOutcome.Rejected(BackupCodes.NOT_EMPTY, listOf("appearance")), outcome)
        assertFalse(committed)
        assertEquals(null, targets[0].staged)
    }

    @Test fun aFailureHalfwayDiscardsEveryStageAndCommitsNothing() {
        val bytes = file(sqlite(), prefs())
        val targets = listOf(Fake("doses", StoreKind.SQLITE, 2), Fake("appearance", StoreKind.PREFERENCES, 1, failComplete = true))
        var committed = false
        val outcome = LocalBackup(targets).restore({ source(bytes) }) { committed = true }
        assertEquals(RestoreOutcome.Rejected(BackupCodes.STAGING_FAILED, listOf("appearance")), outcome)
        assertFalse(committed)
        assertEquals(listOf("doses"), targets[0].discarded)
        assertEquals(listOf("appearance"), targets[1].discarded)
    }

    @Test fun aFailedCommitIsReportedAndDiscarded() {
        val bytes = file(sqlite())
        val targets = empty()
        val outcome = LocalBackup(targets).restore({ source(bytes) }) { throw BackupRejected(BackupCodes.COMMIT_FAILED) }
        assertEquals(RestoreOutcome.Rejected(BackupCodes.COMMIT_FAILED, emptyList()), outcome)
        assertEquals(listOf("doses"), targets[0].discarded)
    }

    @Test fun aFileThatChangesBetweenBothReadingsIsRefused() {
        val first = file(sqlite())
        val second = file(sqlite().apply { tables = mapOf("t" to listOf(listOf(BackupValue.Integer(1), BackupValue.Text("x")))) })
        var reads = 0
        val outcome = LocalBackup(empty()).restore({ source(if (reads++ == 0) first else second) }) { }
        assertEquals(RestoreOutcome.Rejected(BackupCodes.CHANGED_DURING_RESTORE, emptyList()), outcome)
    }

    @Test fun invalidStructureIsRefusedOnWriteAndOnRead() {
        val bad = Fake("doses", StoreKind.SQLITE, 2, listOf(SqlObject("table", "t", "t", "DROP TABLE t")),
            mapOf("t" to listOf(listOf(BackupValue.Integer(1), BackupValue.Null))))
        val rejected = runCatching { file(bad) }.exceptionOrNull()
        assertIs<BackupRejected>(rejected)
        assertEquals(BackupCodes.EXPORT_UNSUPPORTED, rejected.code)
        val text = file(sqlite()).decodeToString().replace("CREATE TABLE t (a TEXT)", "ATTACH 'x' AS y")
        assertEquals(BackupCodes.INVALID_STRUCTURE, invalid(text.encodeToByteArray()))
    }
}
