package dev.moneylog.data

import android.content.ContentValues
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Never lets Android delete a damaged database: the repository moves it aside instead. */
private val KEEP_DAMAGED = DatabaseErrorHandler { }

fun openDatabase(file: File, readOnly: Boolean = false): SQLiteDatabase {
    val flags = SQLiteDatabase.NO_LOCALIZED_COLLATORS or
        if (readOnly) SQLiteDatabase.OPEN_READONLY else SQLiteDatabase.CREATE_IF_NECESSARY
    val db = SQLiteDatabase.openDatabase(file.path, null, flags, KEEP_DAMAGED)
    if (!readOnly) {
        // One self-contained file that survives power loss.
        db.disableWriteAheadLogging()
        db.rawQuery("PRAGMA synchronous = FULL", null).use { it.moveToFirst() }
    }
    return db
}

inline fun <T> SQLiteDatabase.transaction(block: () -> T): T {
    beginTransaction()
    try {
        val result = block()
        setTransactionSuccessful()
        return result
    } finally {
        endTransaction()
    }
}

inline fun SQLiteDatabase.each(sql: String, vararg args: String, block: (Cursor) -> Unit) {
    rawQuery(sql, args).use { c ->
        while (c.moveToNext()) block(c)
    }
}

fun SQLiteDatabase.single(sql: String, vararg args: String): String? =
    rawQuery(sql, args).use { if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null }

fun SQLiteDatabase.count(sql: String, vararg args: String): Long = single(sql, *args)?.toLongOrNull() ?: 0

fun SQLiteDatabase.tableNames(schema: String = "main"): Set<String> {
    val out = HashSet<String>()
    each("SELECT name FROM $schema.sqlite_master WHERE type = 'table'") { out.add(it.getString(0)) }
    return out
}

fun SQLiteDatabase.columns(table: String, schema: String = "main"): List<String> {
    val out = ArrayList<String>()
    each("PRAGMA $schema.table_info(`$table`)") { out.add(it.getString(1)) }
    return out
}

fun Cursor.text(column: Int): String = if (isNull(column)) "" else getString(column)
fun Cursor.textOrNull(column: Int): String? = if (isNull(column)) null else getString(column)
fun Cursor.longOrNull(column: Int): Long? = if (isNull(column)) null else getLong(column)
fun Cursor.flag(column: Int): Boolean = !isNull(column) && getInt(column) != 0

fun values(vararg pairs: Pair<String, Any?>): ContentValues {
    val out = ContentValues(pairs.size)
    for ((key, value) in pairs) {
        when (value) {
            null -> out.putNull(key)
            is String -> out.put(key, value)
            is Long -> out.put(key, value)
            is Int -> out.put(key, value)
            is Double -> out.put(key, value)
            is Boolean -> out.put(key, if (value) 1 else 0)
            else -> error("unsupported value for $key")
        }
    }
    return out
}

/** Timestamps in the two shapes the original files use. */
object Stamp {
    private val MILLIS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
    private val MICROS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC)

    fun millis(instant: Instant): String = MILLIS.format(instant)
    fun micros(instant: Instant): String = MICROS.format(instant)
}
