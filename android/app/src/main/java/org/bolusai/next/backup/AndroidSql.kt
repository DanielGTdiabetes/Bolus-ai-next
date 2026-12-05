package org.bolusai.next.backup

import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.os.Build
import androidx.core.content.edit
import org.bolusai.backup.BackupValue
import org.bolusai.backup.SqlConnection
import java.io.File

/**
 * Android's SQLite for the backup (ADR 0070). A file is never repaired or deleted on corruption: the error stops the
 * export or the restore with its cause, unlike Android's default handler, which would delete the file.
 */
internal object AndroidSqlDriver : SqlDriver {
    private val refuseCorruption = DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("backup.corrupt_file") }

    override fun open(file: File, mode: OpenMode): SqlConnection {
        val flags = when (mode) {
            // Read-write without creating it: SQLite needs write access for the WAL files of a store in WAL mode.
            OpenMode.READ -> SQLiteDatabase.OPEN_READWRITE
            OpenMode.CREATE -> SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY
        }
        return AndroidSqlConnection(SQLiteDatabase.openDatabase(file.path, null, flags, refuseCorruption), mode)
    }
}

private class AndroidSqlConnection(private val db: SQLiteDatabase, private val mode: OpenMode) : SqlConnection {
    override fun userVersion(): Int = db.version

    override fun setUserVersion(version: Int) {
        db.execSQL("PRAGMA user_version = $version")
    }

    override fun execute(sql: String) = db.execSQL(sql)

    override fun query(sql: String, row: (List<BackupValue>) -> Unit) {
        db.rawQuery(sql, null).use { cursor ->
            while (cursor.moveToNext()) row(List(cursor.columnCount) { value(cursor, it) })
        }
    }

    private fun value(cursor: Cursor, index: Int): BackupValue = when (cursor.getType(index)) {
        Cursor.FIELD_TYPE_NULL -> BackupValue.Null
        Cursor.FIELD_TYPE_INTEGER -> BackupValue.Integer(cursor.getLong(index))
        Cursor.FIELD_TYPE_FLOAT -> BackupValue.Real.of(cursor.getDouble(index))
        Cursor.FIELD_TYPE_STRING -> BackupValue.Text(cursor.getString(index))
        else -> BackupValue.Blob(cursor.getBlob(index))
    }

    override fun insert(sql: String, values: List<BackupValue>) {
        db.compileStatement(sql).use { statement ->
            values.forEachIndexed { i, value ->
                val at = i + 1
                when (value) {
                    BackupValue.Null -> statement.bindNull(at)
                    is BackupValue.Integer -> statement.bindLong(at, value.value)
                    is BackupValue.Real -> statement.bindDouble(at, value.literal.toDouble())
                    is BackupValue.Text -> statement.bindString(at, value.value)
                    is BackupValue.Blob -> statement.bindBlob(at, value.bytes)
                }
            }
            statement.executeInsert()
        }
    }

    override fun begin() {
        when {
            mode == OpenMode.CREATE -> db.beginTransaction()
            // A read transaction: the stores keep writing while the copy is made, and the copy sees one state.
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM -> db.beginTransactionReadOnly()
            else -> db.beginTransactionNonExclusive()
        }
    }

    override fun commit() {
        db.setTransactionSuccessful()
        db.endTransaction()
    }

    override fun rollback() {
        if (db.inTransaction()) db.endTransaction()
    }

    override fun close() = db.close()
}

/** The app's private preferences file [name]. */
internal class SharedPreferencesFile(context: Context, name: String) : PreferenceFile {
    private val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun read(): Map<String, Any?> = preferences.all.toMap()

    /** Written with commit; true only when the file then holds exactly [values]. */
    override fun write(values: Map<String, Any>): Boolean {
        require(values.values.all { it is String || it is Boolean || it is Int || it is Long || it is Float }) {
            "backup.preference_type"
        }
        preferences.edit(commit = true) {
            clear()
            values.forEach { (key, value) ->
                when (value) {
                    is String -> putString(key, value)
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                    is Long -> putLong(key, value)
                    is Float -> putFloat(key, value)
                }
            }
        }
        return preferences.all == values
    }

    override fun clear(): Boolean {
        preferences.edit(commit = true) { clear() }
        return preferences.all.isEmpty()
    }
}