package org.bolusai.backup

/** Receives a backup file as it is read. Every callback may throw [BackupRejected] to stop the reading. */
interface BackupVisitor {
    fun header(header: BackupHeader) {}
    fun beginStore(id: String, kind: StoreKind, schemaVersion: Int, objects: List<SqlObject>) {}
    fun beginTable(name: String, columns: List<String>) {}
    fun row(values: List<BackupValue>) {}
    fun endTable() {}

    /** Called only after the row count and the content hash of the store were proven. */
    fun endStore(summary: StoreSummary) {}
}

/** Structural rules of a store section, applied identically when writing and when reading (ADR 0070). */
internal object StoreRules {
    private fun bad(store: String, detail: String): Nothing = throw BackupRejected(BackupCodes.INVALID_STRUCTURE, store, detail)

    fun store(id: String, kind: StoreKind, schemaVersion: Int, objects: List<SqlObject>) {
        if (!BackupFormat.ID.matches(id)) bad(id, "id")
        if (schemaVersion < 1) bad(id, "schema version")
        when (kind) {
            StoreKind.PREFERENCES -> if (objects.isNotEmpty()) bad(id, "objects")
            StoreKind.SQLITE -> {
                val names = HashSet<String>()
                for (o in objects) {
                    if (o.type !in BackupFormat.OBJECT_TYPES || !BackupFormat.IDENTIFIER.matches(o.name) ||
                        !BackupFormat.IDENTIFIER.matches(o.table) || BackupFormat.reserved(o.name) ||
                        BackupFormat.reserved(o.table) || !names.add(o.name.lowercase())) bad(id, "object ${o.name}")
                    if (o.type == "table" && o.table != o.name) bad(id, "table ${o.name}")
                    val prefixes = when (o.type) {
                        "table" -> listOf("CREATE TABLE ${o.name} ", "CREATE TABLE ${o.name}(")
                        "index" -> listOf("CREATE INDEX ${o.name} ", "CREATE UNIQUE INDEX ${o.name} ")
                        "trigger" -> listOf("CREATE TRIGGER ${o.name} ")
                        else -> listOf("CREATE VIEW ${o.name} ")
                    }
                    if (prefixes.none { o.sql.startsWith(it) }) bad(id, "sql ${o.name}")
                }
            }
        }
    }

    /** The tables of a SQLite store come in the order of its table objects; a preferences store has one table. */
    fun table(id: String, kind: StoreKind, objects: List<SqlObject>, index: Int, name: String, columns: List<String>) {
        when (kind) {
            StoreKind.PREFERENCES -> if (index != 0 || name != BackupFormat.ENTRIES || columns != BackupFormat.PREFERENCE_COLUMNS) {
                bad(id, "preferences table")
            }
            StoreKind.SQLITE -> {
                val tables = objects.filter { it.type == "table" }
                if (index >= tables.size || tables[index].name != name) bad(id, "table order $name")
                if (columns.firstOrNull() != BackupFormat.ROWID || columns.size < 2) bad(id, "rowid $name")
                val rest = columns.drop(1)
                if (rest.any { !BackupFormat.IDENTIFIER.matches(it) || it.equals(BackupFormat.ROWID, true) } ||
                    rest.map { it.lowercase() }.toSet().size != rest.size) bad(id, "columns $name")
            }
        }
    }

    fun tableCount(id: String, kind: StoreKind, objects: List<SqlObject>, count: Int) {
        val expected = if (kind == StoreKind.PREFERENCES) 1 else objects.count { it.type == "table" }
        if (count != expected) bad(id, "table count")
    }

    fun row(id: String, kind: StoreKind, columns: List<String>, values: List<BackupValue>) {
        if (values.size != columns.size) bad(id, "row width")
        when (kind) {
            StoreKind.SQLITE -> if (values[0] !is BackupValue.Integer) bad(id, "rowid value")
            StoreKind.PREFERENCES -> {
                val key = values[0] as? BackupValue.Text ?: bad(id, "preference key")
                if (key.value.isEmpty()) bad(id, "preference key")
                val type = (values[1] as? BackupValue.Text)?.value ?: bad(id, "preference type")
                val value = values[2]
                val fits = when (type) {
                    "string" -> value is BackupValue.Text
                    "boolean" -> value is BackupValue.Integer && (value.value == 0L || value.value == 1L)
                    "int" -> value is BackupValue.Integer && value.value in Int.MIN_VALUE..Int.MAX_VALUE
                    "long" -> value is BackupValue.Integer
                    "float" -> value is BackupValue.Real
                    else -> false
                }
                if (!fits) bad(id, "preference ${key.value}")
            }
        }
    }
}

/**
 * The hashed part of a store section. Writer and reader feed it the same calls, so the hash covers exactly the
 * canonical text of the identity, schema version, objects, tables and rows of the store ([out] sees that same text).
 */
internal class StoreDigest(private val out: (String) -> Unit) {
    private val sha = Sha256()
    private var tables = 0
    private var rowsInTable = 0
    var rows = 0L
        private set

    private fun emit(text: String) {
        sha.update(text)
        out(text)
    }

    fun begin(id: String, kind: StoreKind, schemaVersion: Int, objects: List<SqlObject>) = emit(
        "{\"id\":${Canonical.string(id)},\"kind\":${Canonical.string(kind.code)},\"schemaVersion\":$schemaVersion," +
            "\"objects\":[${objects.joinToString(",") { Canonical.obj(it) }}],\"tables\":[")

    fun table(name: String, columns: List<String>) {
        emit((if (tables++ > 0) "," else "") + "{\"name\":${Canonical.string(name)},\"columns\":${Canonical.strings(columns)},\"rows\":[")
        rowsInTable = 0
    }

    fun row(values: List<BackupValue>) {
        emit((if (rowsInTable++ > 0) "," else "") + values.joinToString(",", "[", "]") { Canonical.value(it) })
        rows++
    }

    fun endTable() = emit("]}")

    fun end(): String {
        emit("]")
        return sha.hex()
    }
}

/**
 * Writes a backup file as a stream (ADR 0070). The file is one JSON document: a header, one section per store with its
 * schema, its tables and its rows, its row count and its SHA-256, and the number of stores at the end. Rows go one per
 * line so the file stays readable; the whitespace is not hashed.
 */
class BackupWriter(private val sink: ByteSink, header: BackupHeader) {
    private var stores = 0
    private var digest: StoreDigest? = null
    private var store: Triple<String, StoreKind, List<SqlObject>>? = null
    private var columns: List<String>? = null
    private var tables = 0
    private var schemaVersion = 0
    private var finished = false

    private fun raw(text: String) = sink.write(text.encodeToByteArray())

    init {
        raw("{\"format\":${Canonical.string(BackupFormat.FORMAT)},\"formatVersion\":${header.formatVersion}," +
            "\"app\":${Canonical.string(header.appVersion)},\"createdAtEpochMs\":${header.createdAtEpochMs}," +
            "\"createdAtUtc\":${Canonical.string(BackupFormat.utc(header.createdAtEpochMs))},\"stores\":[")
    }

    fun beginStore(id: String, kind: StoreKind, schemaVersion: Int, objects: List<SqlObject>) {
        check(digest == null && !finished) { "backup_writer.state" }
        try {
            StoreRules.store(id, kind, schemaVersion, objects)
        } catch (e: BackupRejected) {
            throw BackupRejected(BackupCodes.EXPORT_UNSUPPORTED, id, e.message)
        }
        raw(if (stores > 0) ",\n" else "\n")
        digest = StoreDigest(::raw).also { it.begin(id, kind, schemaVersion, objects) }
        store = Triple(id, kind, objects)
        this.schemaVersion = schemaVersion
        tables = 0
    }

    fun beginTable(name: String, columns: List<String>) {
        val (id, kind, objects) = checkNotNull(store) { "backup_writer.state" }
        check(this.columns == null) { "backup_writer.state" }
        try {
            StoreRules.table(id, kind, objects, tables, name, columns)
        } catch (e: BackupRejected) {
            throw BackupRejected(BackupCodes.EXPORT_UNSUPPORTED, id, e.message)
        }
        checkNotNull(digest).table(name, columns)
        this.columns = columns
        tables++
    }

    fun row(values: List<BackupValue>) {
        val (id, kind, _) = checkNotNull(store) { "backup_writer.state" }
        val columns = checkNotNull(columns) { "backup_writer.state" }
        try {
            StoreRules.row(id, kind, columns, values)
        } catch (e: BackupRejected) {
            throw BackupRejected(BackupCodes.EXPORT_UNSUPPORTED, id, e.message)
        }
        raw("\n")
        checkNotNull(digest).row(values)
    }

    fun endTable() {
        checkNotNull(columns) { "backup_writer.state" }
        checkNotNull(digest).endTable()
        columns = null
    }

    fun endStore(): StoreSummary {
        val (id, kind, objects) = checkNotNull(store) { "backup_writer.state" }
        check(columns == null) { "backup_writer.state" }
        StoreRules.tableCount(id, kind, objects, tables)
        val d = checkNotNull(digest)
        val sha = d.end()
        raw(",\"rowCount\":${d.rows},\"sha256\":\"$sha\"}")
        digest = null
        store = null
        stores++
        return StoreSummary(id, kind, schemaVersion, d.rows, sha)
    }
    fun finish() {
        check(digest == null && !finished) { "backup_writer.state" }
        raw("\n],\"storeCount\":$stores}\n")
        finished = true
    }
}

/**
 * Reads and validates a whole backup file as a stream (ADR 0070): format and its version, the structure of every
 * store, its row count and its SHA-256, the store count and the end of the document. A file that ends early is
 * [BackupCodes.TRUNCATED]. Rows reach [BackupVisitor.row] as they are read, before the hash of their store is proven;
 * [BackupVisitor.endStore] comes only after it is.
 */
class BackupReader(source: ByteSource) {
    private val input = JsonInput(source)

    fun read(visitor: BackupVisitor): BackupSummary {
        input.expect('{')
        input.key("format")
        if (input.peek() != '"' || input.string() != BackupFormat.FORMAT) throw BackupRejected(BackupCodes.NOT_A_BACKUP)
        input.expect(',')
        input.key("formatVersion")
        val formatVersion = input.int()
        if (formatVersion > BackupFormat.VERSION) throw BackupRejected(BackupCodes.FUTURE_FORMAT, detail = "$formatVersion")
        if (formatVersion < 1) throw BackupRejected(BackupCodes.MALFORMED, detail = "format version")
        input.expect(',')
        input.key("app")
        val app = input.string()
        input.expect(',')
        input.key("createdAtEpochMs")
        val created = input.long()
        input.expect(',')
        input.key("createdAtUtc")
        if (input.string() != BackupFormat.utc(created)) throw BackupRejected(BackupCodes.MALFORMED, detail = "createdAtUtc")
        val header = BackupHeader(formatVersion, app, created)
        visitor.header(header)
        input.expect(',')
        input.key("stores")
        input.expect('[')
        val stores = ArrayList<StoreSummary>()
        if (!input.accept(']')) {
            do stores += store(visitor, stores) while (input.accept(','))
            input.expect(']')
        }
        input.expect(',')
        input.key("storeCount")
        if (input.long() != stores.size.toLong()) throw BackupRejected(BackupCodes.COUNT_MISMATCH, detail = "stores")
        input.expect('}')
        if (!input.atEnd()) throw BackupRejected(BackupCodes.TRAILING_DATA)
        return BackupSummary(header, stores)
    }

    private fun store(visitor: BackupVisitor, before: List<StoreSummary>): StoreSummary {
        input.expect('{')
        input.key("id")
        val id = input.string()
        if (before.any { it.id == id }) throw BackupRejected(BackupCodes.DUPLICATE_STORE, id)
        input.expect(',')
        input.key("kind")
        val kind = StoreKind.of(input.string()) ?: throw BackupRejected(BackupCodes.INVALID_STRUCTURE, id, "kind")
        input.expect(',')
        input.key("schemaVersion")
        val schemaVersion = input.int()
        input.expect(',')
        input.key("objects")
        input.expect('[')
        val objects = ArrayList<SqlObject>()
        if (!input.accept(']')) {
            do objects += sqlObject() while (input.accept(','))
            input.expect(']')
        }
        StoreRules.store(id, kind, schemaVersion, objects)
        visitor.beginStore(id, kind, schemaVersion, objects)
        val digest = StoreDigest {}
        digest.begin(id, kind, schemaVersion, objects)
        input.expect(',')
        input.key("tables")
        input.expect('[')
        var tables = 0
        if (!input.accept(']')) {
            do {
                table(id, kind, objects, tables, digest, visitor)
                tables++
            } while (input.accept(','))
            input.expect(']')
        }
        StoreRules.tableCount(id, kind, objects, tables)
        val sha = digest.end()
        input.expect(',')
        input.key("rowCount")
        val rowCount = input.long()
        input.expect(',')
        input.key("sha256")
        val stated = input.string()
        input.expect('}')
        if (rowCount != digest.rows) throw BackupRejected(BackupCodes.COUNT_MISMATCH, id)
        if (stated != sha) throw BackupRejected(BackupCodes.HASH_MISMATCH, id)
        return StoreSummary(id, kind, schemaVersion, rowCount, sha).also(visitor::endStore)
    }

    private fun sqlObject(): SqlObject {
        input.expect('{')
        input.key("type"); val type = input.string(); input.expect(',')
        input.key("name"); val name = input.string(); input.expect(',')
        input.key("table"); val table = input.string(); input.expect(',')
        input.key("sql"); val sql = input.string()
        input.expect('}')
        return SqlObject(type, name, table, sql)
    }

    private fun table(id: String, kind: StoreKind, objects: List<SqlObject>, index: Int, digest: StoreDigest,
                      visitor: BackupVisitor) {
        input.expect('{')
        input.key("name")
        val name = input.string()
        input.expect(',')
        input.key("columns")
        input.expect('[')
        val columns = ArrayList<String>()
        if (!input.accept(']')) {
            do columns += input.string() while (input.accept(','))
            input.expect(']')
        }
        StoreRules.table(id, kind, objects, index, name, columns)
        digest.table(name, columns)
        visitor.beginTable(name, columns)
        input.expect(',')
        input.key("rows")
        input.expect('[')
        val keys = HashSet<String>()
        if (!input.accept(']')) {
            do {
                input.expect('[')
                val values = ArrayList<BackupValue>(columns.size)
                if (!input.accept(']')) {
                    do values += input.value() while (input.accept(','))
                    input.expect(']')
                }
                StoreRules.row(id, kind, columns, values)
                if (kind == StoreKind.PREFERENCES && !keys.add((values[0] as BackupValue.Text).value)) {
                    throw BackupRejected(BackupCodes.INVALID_STRUCTURE, id, "duplicate preference")
                }
                digest.row(values)
                visitor.row(values)
            } while (input.accept(','))
            input.expect(']')
        }
        input.expect('}')
        digest.endTable()
        visitor.endTable()
    }
}
