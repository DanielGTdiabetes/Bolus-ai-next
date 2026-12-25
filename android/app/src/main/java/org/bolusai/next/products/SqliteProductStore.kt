package org.bolusai.next.products

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import org.bolusai.products.CodeRead
import org.bolusai.products.Nutrient
import org.bolusai.products.ProductBasis
import org.bolusai.products.ProductChecks
import org.bolusai.products.ProductCode
import org.bolusai.products.ProductCodes
import org.bolusai.products.ProductValues
import java.io.Closeable

enum class ProductSource(val code: String) { OPEN_FOOD_FACTS("open_food_facts"), LABEL("label") }

/** A product as it was last used, with what the person corrected. */
internal data class SavedProduct(val code: ProductCode, val atEpochMs: Long, val name: String, val basis: ProductBasis,
    val values: ProductValues, val source: ProductSource)

internal sealed interface SavedProductRead {
    data class Available(val product: SavedProduct?) : SavedProductRead
    data class Failed(val code: String) : SavedProductRead
}

internal interface ProductStore : Closeable {
    /** The last values used with [code], or none. */
    fun find(code: ProductCode): SavedProductRead

    /** Null when it was stored, or why not. */
    fun save(product: SavedProduct): String?

    /** Every row can be read; for the restore of a backup. */
    fun check(): String?
}

internal object ProductStoreCodes {
    const val STATUS = "label_values_not_clinical"
    const val UNSUPPORTED_SCHEMA = "product.storage.unsupported_schema"
    const val CORRUPT_ROW = "product.storage.corrupt_row"
    const val READ_FAILED = "product.storage.read_failed"
    const val WRITE_FAILED = "product.storage.write_failed"
}

/** Schema of `saved-products.db` v1 (ADR 0117): one row for every use; the last one of a code is the one offered. */
internal object ProductSchema {
    const val VERSION = 1

    val V1: List<String> = listOf(
        """
        CREATE TABLE product_uses (
            seq INTEGER PRIMARY KEY,
            at_ms INTEGER NOT NULL,
            code TEXT NOT NULL CHECK (length(code) IN (8, 13)),
            name TEXT NOT NULL CHECK (length(name) > 0),
            basis TEXT NOT NULL CHECK (basis IN ('100g', '100ml')),
            carbs TEXT NOT NULL,
            fiber TEXT,
            fat TEXT,
            protein TEXT,
            source TEXT NOT NULL CHECK (source IN ('open_food_facts', 'label')),
            status TEXT NOT NULL CHECK (status = 'label_values_not_clinical')
        )
        """.trimIndent(),
        "CREATE INDEX product_uses_code ON product_uses (code, seq)",
        "CREATE TRIGGER product_uses_immutable_update BEFORE UPDATE ON product_uses " +
            "BEGIN SELECT RAISE(ABORT, 'product.append_only'); END",
        "CREATE TRIGGER product_uses_immutable_delete BEFORE DELETE ON product_uses " +
            "BEGIN SELECT RAISE(ABORT, 'product.append_only'); END",
    )

    private val expected: Map<String, String?> by lazy {
        val db = SQLiteDatabase.create(null)
        try {
            V1.forEach(db::execSQL)
            objects(db)
        } finally {
            db.close()
        }
    }

    private fun objects(db: SQLiteDatabase): Map<String, String?> {
        val actual = HashMap<String, String?>()
        db.rawQuery("SELECT name, sql FROM sqlite_master", null).use {
            while (it.moveToNext()) actual[it.getString(0)] = if (it.isNull(1)) null else it.getString(1)
        }
        return actual.filterKeys { it != "android_metadata" && !it.startsWith("sqlite_autoindex_") }
    }

    fun matches(db: SQLiteDatabase): Boolean = objects(db) == expected
}

/** Append-only by triggers. A file that is not exactly v1, or a row that cannot be true, is reported and left untouched. */
internal class SqliteProductStore(context: Context, name: String? = DATABASE_NAME) : ProductStore {
    private class UnsupportedSchema : RuntimeException()

    init {
        check(!ProductGuard.active || name == null ||
            context.getDatabasePath(name).canonicalFile != context.getDatabasePath(DATABASE_NAME).canonicalFile) {
            ProductGuard.REAL_DATABASE_DENIED
        }
    }

    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, ProductSchema.VERSION,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("product.corrupt") }) {
        override fun onConfigure(db: SQLiteDatabase) { db.execSQL("PRAGMA synchronous=FULL") }

        override fun onCreate(db: SQLiteDatabase) {
            db.rawQuery("SELECT name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null).use { if (it.moveToFirst()) throw UnsupportedSchema() }
            ProductSchema.V1.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { throw UnsupportedSchema() }
        override fun onOpen(db: SQLiteDatabase) { if (!ProductSchema.matches(db)) throw UnsupportedSchema() }
    }

    override fun find(code: ProductCode): SavedProductRead = try {
        rows("WHERE code = ? ORDER BY seq DESC LIMIT 1", arrayOf(code.text))
            ?.let { SavedProductRead.Available(it.firstOrNull()) } ?: SavedProductRead.Failed(ProductStoreCodes.CORRUPT_ROW)
    } catch (_: UnsupportedSchema) {
        SavedProductRead.Failed(ProductStoreCodes.UNSUPPORTED_SCHEMA)
    } catch (_: RuntimeException) {
        SavedProductRead.Failed(ProductStoreCodes.READ_FAILED)
    }

    override fun check(): String? = try {
        if (rows("ORDER BY seq", null) == null) ProductStoreCodes.CORRUPT_ROW else null
    } catch (_: UnsupportedSchema) {
        ProductStoreCodes.UNSUPPORTED_SCHEMA
    } catch (_: RuntimeException) {
        ProductStoreCodes.READ_FAILED
    }

    private fun rows(where: String, arguments: Array<String>?): List<SavedProduct>? {
        val products = mutableListOf<SavedProduct>()
        helper.readableDatabase.rawQuery("SELECT code, at_ms, name, basis, carbs, fiber, fat, protein, source FROM product_uses $where",
            arguments).use {
            while (it.moveToNext()) {
                fun text(index: Int) = if (it.isNull(index)) null else it.getString(index)
                val code = (ProductCodes.typed(it.getString(0)) as? CodeRead.Valid)?.code?.takeIf { read -> read.text == it.getString(0) }
                val values = ProductChecks.together(ProductValues(ProductChecks.typed(text(4)), ProductChecks.typed(text(5)),
                    ProductChecks.typed(text(6)), ProductChecks.typed(text(7))))
                val basis = ProductBasis.of(it.getString(3))
                val source = ProductSource.entries.firstOrNull { source -> source.code == it.getString(8) }
                if (code == null || basis == null || source == null || values.carbs !is Nutrient.Known ||
                    listOf(values.fiber, values.fat, values.protein).any { value -> value is Nutrient.Rejected }) return null
                products += SavedProduct(code, it.getLong(1), it.getString(2), basis, values, source)
            }
        }
        return products
    }

    override fun save(product: SavedProduct): String? = try {
        helper.writableDatabase.insertOrThrow("product_uses", null, ContentValues().apply {
            put("at_ms", product.atEpochMs)
            put("code", product.code.text)
            put("name", product.name)
            put("basis", product.basis.code)
            fun value(column: String, value: Nutrient) { (value as? Nutrient.Known)?.let { put(column, it.text) } }
            value("carbs", product.values.carbs)
            value("fiber", product.values.fiber)
            value("fat", product.values.fat)
            value("protein", product.values.protein)
            put("source", product.source.code)
            put("status", ProductStoreCodes.STATUS)
        })
        null
    } catch (_: UnsupportedSchema) {
        ProductStoreCodes.UNSUPPORTED_SCHEMA
    } catch (_: RuntimeException) {
        ProductStoreCodes.WRITE_FAILED
    }

    override fun close() = helper.close()

    companion object {
        const val DATABASE_NAME = "saved-products.db"
    }
}
