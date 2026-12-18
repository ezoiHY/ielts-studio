package local.ieltsstudio.core.store

import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_TEXT
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL

class StoreException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** A statement and its positional parameters. Mirrors `SQLiteDB.Change`. */
data class Change(val sql: String, val values: List<Any?>)

/**
 * Minimal SQLite wrapper over an androidx.sqlite connection. Ported from SQLite.swift, so the
 * same SQL runs unchanged. Calls are serialised, like the Swift version's private queue.
 */
class SqlDb(private val connection: SQLiteConnection) : AutoCloseable {

    class Row(val values: Map<String, Any?>) {
        operator fun get(key: String): Any? = values[key]
        fun string(key: String): String? = values[key] as? String
        fun int(key: String): Int? = when (val v = values[key]) {
            is Long -> v.toInt()
            is Double -> v.toInt()
            is String -> v.toIntOrNull()
            else -> null
        }
        fun double(key: String): Double? = when (val v = values[key]) {
            is Double -> v
            is Long -> v.toDouble()
            else -> null
        }
    }

    private val lock = Any()

    init {
        execute("PRAGMA busy_timeout=5000")
    }

    private fun prepare(sql: String): SQLiteStatement = try {
        connection.prepare(sql)
    } catch (e: SQLiteException) {
        throw StoreException("SQL 准备失败：${e.message} — $sql", e)
    }

    private fun SQLiteStatement.bindAll(params: List<Any?>) {
        params.forEachIndexed { i, p ->
            val index = i + 1
            when (p) {
                null -> bindNull(index)
                is Int -> bindLong(index, p.toLong())
                is Long -> bindLong(index, p)
                is Double -> bindDouble(index, p)
                is Float -> bindDouble(index, p.toDouble())
                is Boolean -> bindLong(index, if (p) 1 else 0)
                is String -> bindText(index, p)
                is ByteArray -> bindBlob(index, p)
                else -> bindText(index, p.toString())
            }
        }
    }

    private fun run(sql: String, params: List<Any?>): Int {
        prepare(sql).use { stmt ->
            stmt.bindAll(params)
            try {
                while (stmt.step()) { /* drain rows, e.g. PRAGMA results */ }
            } catch (e: SQLiteException) {
                throw StoreException("SQL 执行失败：${e.message}", e)
            }
        }
        return prepare("SELECT changes()").use { if (it.step()) it.getLong(0).toInt() else 0 }
    }

    fun execute(sql: String, params: List<Any?> = emptyList()): Int = synchronized(lock) { run(sql, params) }

    fun executeScript(statements: List<String>) = synchronized(lock) {
        for (sql in statements) run(sql, emptyList())
    }

    /** Each statement must change one row. A failed version check rolls back the whole batch. */
    fun commitChanges(changes: List<Change>, conflict: String) = synchronized(lock) {
        connection.execSQL("BEGIN IMMEDIATE")
        try {
            for (change in changes) {
                if (run(change.sql, change.values) != 1) throw StoreException(conflict)
            }
            connection.execSQL("COMMIT")
        } catch (e: Exception) {
            runCatching { connection.execSQL("ROLLBACK") }
            throw e
        }
    }

    fun query(sql: String, params: List<Any?> = emptyList()): List<Row> = synchronized(lock) {
        prepare(sql).use { stmt ->
            stmt.bindAll(params)
            val names = (0 until stmt.getColumnCount()).map { stmt.getColumnName(it) }
            val rows = mutableListOf<Row>()
            try {
                while (stmt.step()) {
                    val values = HashMap<String, Any?>(names.size)
                    for (i in names.indices) {
                        values[names[i]] = when (stmt.getColumnType(i)) {
                            SQLITE_DATA_INTEGER -> stmt.getLong(i)
                            SQLITE_DATA_FLOAT -> stmt.getDouble(i)
                            SQLITE_DATA_TEXT -> stmt.getText(i)
                            SQLITE_DATA_BLOB -> stmt.getBlob(i)
                            else -> null
                        }
                    }
                    rows += Row(values)
                }
            } catch (e: SQLiteException) {
                throw StoreException("SQL 执行失败：${e.message}", e)
            }
            rows
        }
    }

    /** The first column of the first row, or null. */
    fun scalarLong(sql: String, params: List<Any?> = emptyList()): Long? =
        runCatching { query(sql, params).firstOrNull()?.values?.values?.firstOrNull() as? Long }.getOrNull()

    fun scalarInt(sql: String, params: List<Any?> = emptyList()): Int? = scalarLong(sql, params)?.toInt()

    override fun close() = synchronized(lock) { connection.close() }
}
