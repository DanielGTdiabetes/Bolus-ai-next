package org.bolusai.backup

/**
 * The SQLite connection the platform lends to the backup: Android's `SQLiteDatabase`, an iOS SQLite binding, JDBC in
 * the JVM tests. Values come back typed as SQLite stores them.
 */
interface SqlConnection {
    fun userVersion(): Int
    fun setUserVersion(version: Int)
    fun execute(sql: String)
    fun query(sql: String, row: (List<BackupValue>) -> Unit)
    fun insert(sql: String, values: List<BackupValue>)
    fun begin()
    fun commit()
    fun rollback()
    fun close()
}

/**
 * Store-independent copy of a SQLite file (ADR 0070): every object with its exact SQL text and every row of every table
 * with its rowid, so identifiers, order, links and the stored text of every calculation are kept as they are.
 */
object SqlStores {
    private fun quote(identifier: String): String {
        require(BackupFormat.IDENTIFIER.matches(identifier)) { "identifier" }
        return "\"$identifier\""
    }

    /** The objects of the file in creation order, without SQLite's and Android's own. */
    fun objects(c: SqlConnection): List<SqlObject> {
        val out = ArrayList<SqlObject>()
        c.query("SELECT type, name, tbl_name, sql FROM sqlite_master ORDER BY rowid") { r ->
            val name = (r[1] as BackupValue.Text).value
            val sql = (r[3] as? BackupValue.Text)?.value
            when {
                name == "android_metadata" -> Unit
                // Automatic indexes have no SQL and are rebuilt with their table.
                sql == null && name.lowercase().startsWith("sqlite_autoindex_") -> Unit
                // sqlite_sequence, sqlite_stat1… would carry state the copy does not reproduce: refuse, never drop.
                sql == null || BackupFormat.reserved(name) -> throw BackupRejected(BackupCodes.EXPORT_UNSUPPORTED, detail = name)
                else -> out += SqlObject((r[0] as BackupValue.Text).value, name, (r[2] as BackupValue.Text).value, sql)
            }
        }
        return out
    }

    fun columns(c: SqlConnection, table: String): List<String> {
        val names = ArrayList<String>()
        c.query("PRAGMA table_info(${quote(table)})") { names += (it[1] as BackupValue.Text).value }
        return names
    }

    /**
     * Writes the whole store inside one read transaction, so the section is one consistent state of the file. A file
     * SQLite left without any object or version (never initialised by its store) holds nothing: returns null.
     */
    fun export(c: SqlConnection, id: String, maxSchemaVersion: Int, writer: BackupWriter): StoreSummary? {
        c.begin()
        try {
            val version = c.userVersion()
            val objects = objects(c)
            if (version == 0 && objects.isEmpty()) return null
            if (version < 1 || version > maxSchemaVersion) throw BackupRejected(BackupCodes.EXPORT_UNSUPPORTED, id, "user_version $version")
            writer.beginStore(id, StoreKind.SQLITE, version, objects)
            for (table in objects.filter { it.type == "table" }) {
                val columns = columns(c, table.name)
                writer.beginTable(table.name, listOf(BackupFormat.ROWID) + columns)
                c.query("SELECT rowid, ${columns.joinToString(", ") { quote(it) }} FROM ${quote(table.name)} ORDER BY rowid") {
                    writer.row(it)
                }
                writer.endTable()
            }
            return writer.endStore()
        } finally {
            c.rollback()
        }
    }

    /**
     * The shape of the schema to compare a restored file with a file the store itself created: columns of every table
     * (`ALTER TABLE` rewrites the stored text, so the text of a table is not compared) and the exact SQL of every
     * index, trigger and view. A file whose shape differs is never put in place.
     */
    fun shape(c: SqlConnection): Map<String, String> = objects(c).associate { o ->
        "${o.type}:${o.name}" to if (o.type == "table") {
            val info = ArrayList<String>()
            c.query("PRAGMA table_info(${quote(o.name)})") { r -> info += r.drop(1).joinToString("|") { Canonical.value(it) } }
            info.joinToString(";")
        } else o.sql
    }

    private fun count(c: SqlConnection, table: String): Long {
        var n = 0L
        c.query("SELECT COUNT(*) FROM ${quote(table)}") { n = (it[0] as BackupValue.Integer).value }
        return n
    }

    private fun rows(c: SqlConnection, table: String): List<List<BackupValue>> {
        val out = ArrayList<List<BackupValue>>()
        c.query("SELECT * FROM ${quote(table)} ORDER BY rowid") { out += it }
        return out
    }

    /**
     * True when [real] holds nothing but what the store writes when it creates its file ([baseline], for example the
     * initial retention mark of the profile): that is an empty store. Tables the baseline lacks must be empty.
     */
    fun holdsOnlyBaseline(real: SqlConnection, baseline: SqlConnection): Boolean {
        val baselineTables = objects(baseline).filter { it.type == "table" }.map { it.name }.toSet()
        for (table in objects(real).filter { it.type == "table" }.map { it.name }) {
            val expected = if (table in baselineTables) count(baseline, table) else 0L
            if (count(real, table) != expected) return false
            if (expected > 0 && rows(real, table) != rows(baseline, table)) return false
        }
        return true
    }
}

/**
 * Builds a store into an empty file from a backup section: tables first, then every row with its rowid, then the
 * foreign keys are checked and only then the indexes, triggers and views are created, so append-only and ordering
 * triggers never judge rows that were already accepted once. Everything runs in one transaction.
 */
class SqlLoader(private val c: SqlConnection, private val id: String, private val schemaVersion: Int,
                private val objects: List<SqlObject>) {
    private var insert: String? = null
    private var open = true

    init {
        c.begin()
        try {
            objects.filter { it.type == "table" }.forEach { c.execute(it.sql) }
        } catch (e: RuntimeException) {
            abort()
            throw e
        }
    }

    fun beginTable(name: String, columns: List<String>) {
        insert = "INSERT INTO \"$name\" (${columns.joinToString(", ") { "\"$it\"" }}) " +
            "VALUES (${columns.joinToString(", ") { "?" }})"
    }

    fun row(values: List<BackupValue>) = c.insert(checkNotNull(insert), values)

    fun endTable() { insert = null }

    fun finish() {
        var violations = 0
        c.query("PRAGMA foreign_key_check") { violations++ }
        if (violations > 0) throw BackupRejected(BackupCodes.STAGING_FAILED, id, "foreign keys")
        objects.filter { it.type != "table" }.forEach { c.execute(it.sql) }
        c.setUserVersion(schemaVersion)
        c.commit()
        open = false
    }

    fun abort() {
        if (open) {
            open = false
            try { c.rollback() } catch (_: RuntimeException) { }
        }
    }
}
