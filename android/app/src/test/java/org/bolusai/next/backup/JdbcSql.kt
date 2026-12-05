package org.bolusai.next.backup

import org.bolusai.backup.BackupValue
import org.bolusai.backup.SqlConnection
import java.io.File
import java.io.FileNotFoundException
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

/** JDBC throws checked exceptions; Android's SQLite throws runtime ones, which is what the backup code handles. */
internal inline fun <T> jdbc(block: () -> T): T = try {
    block()
} catch (e: SQLException) {
    throw IllegalStateException(e.message, e)
}

/** Real SQLite files in the JVM tests through sqlite-jdbc: the same SQL the app runs with Android's SQLite. */
internal object JdbcDriver : SqlDriver {
    override fun open(file: File, mode: OpenMode): SqlConnection {
        if (mode == OpenMode.READ && !file.exists()) throw FileNotFoundException(file.path)
        return JdbcConnection(jdbc { DriverManager.getConnection("jdbc:sqlite:${file.path}") })
    }
}

internal class JdbcConnection(private val c: Connection) : SqlConnection {
    override fun userVersion(): Int {
        var version = 0
        query("PRAGMA user_version") { version = (it[0] as BackupValue.Integer).value.toInt() }
        return version
    }

    override fun setUserVersion(version: Int) = execute("PRAGMA user_version = $version")

    override fun execute(sql: String) = jdbc {
        c.createStatement().use { it.execute(sql) }
        Unit
    }

    override fun query(sql: String, row: (List<BackupValue>) -> Unit) = jdbc {
        c.createStatement().use { statement ->
            statement.executeQuery(sql).use { rs ->
                val n = rs.metaData.columnCount
                while (rs.next()) {
                    row(List(n) { i ->
                        when (val v = rs.getObject(i + 1)) {
                            null -> BackupValue.Null
                            is Int -> BackupValue.Integer(v.toLong())
                            is Long -> BackupValue.Integer(v)
                            is Double -> BackupValue.Real.of(v)
                            is Float -> BackupValue.Real.of(v.toDouble())
                            is String -> BackupValue.Text(v)
                            is ByteArray -> BackupValue.Blob(v)
                            else -> error("unexpected ${v::class}")
                        }
                    })
                }
            }
        }
    }

    override fun insert(sql: String, values: List<BackupValue>) = jdbc {
        c.prepareStatement(sql).use { statement ->
            values.forEachIndexed { i, value ->
                when (value) {
                    BackupValue.Null -> statement.setNull(i + 1, java.sql.Types.NULL)
                    is BackupValue.Integer -> statement.setLong(i + 1, value.value)
                    is BackupValue.Real -> statement.setDouble(i + 1, value.literal.toDouble())
                    is BackupValue.Text -> statement.setString(i + 1, value.value)
                    is BackupValue.Blob -> statement.setBytes(i + 1, value.bytes)
                }
            }
            statement.executeUpdate()
        }
        Unit
    }

    override fun begin() = jdbc { c.autoCommit = false }

    override fun commit() = jdbc {
        c.commit()
        c.autoCommit = true
    }

    override fun rollback() = jdbc {
        if (!c.autoCommit) {
            c.rollback()
            c.autoCommit = true
        }
    }

    override fun close() = jdbc { c.close() }
}

/**
 * A store as the JVM tests see it: [versions] are the statements each schema version adds, [baseline] the rows the
 * store writes on creating its file. Opening a file creates it, migrates an earlier version step by step, refuses a
 * later one and reads every table, like the stores' own code does on the phone.
 */
internal class JvmStore(val versions: Map<Int, List<String>>, val baseline: List<String> = emptyList()) {
    val current: Int = versions.keys.max()

    fun open(dir: File, name: String) {
        JdbcDriver.open(File(dir, name), OpenMode.CREATE).use { c ->
            val version = c.userVersion()
            check(version <= current) { "store.future_version" }
            c.begin()
            try {
                if (version == 0) {
                    (1..current).forEach { v -> versions.getValue(v).forEach(c::execute) }
                    baseline.forEach(c::execute)
                } else {
                    (version + 1..current).forEach { v -> versions.getValue(v).forEach(c::execute) }
                }
                c.setUserVersion(current)
                c.commit()
            } catch (e: RuntimeException) {
                c.rollback()
                throw e
            }
            org.bolusai.backup.SqlStores.objects(c).filter { it.type == "table" }.forEach { t ->
                c.query("SELECT * FROM \"${t.name}\"") { }
            }
        }
    }
}
