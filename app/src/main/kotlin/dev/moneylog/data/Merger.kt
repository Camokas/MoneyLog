package dev.moneylog.data

import android.database.sqlite.SQLiteDatabase
import dev.moneylog.core.tr
import java.time.Instant

/**
 * Adds the records of another ledger to this one. For a record both have, the one changed
 * later wins. Nothing is deleted unless the newer side marked it removed.
 */
object Merger {
    private class Table(val name: String, val keys: List<String> = listOf("uid"))

    private val TABLES = listOf(
        Table("account"),
        Table("category"),
        Table("tag"),
        Table("transaction"),
        Table("transfer"),
        Table("reminding"),
        Table("syncable_settings"),
        Table("sync_file"),
        Table("regular_payment_period"),
        Table("sync_link", listOf("entityType", "entityUid", "otherType", "otherUid")),
        Table("rates", listOf("fromCurrencyCode", "toCurrencyCode")),
        Table("ml_meta", listOf("key")),
        Table("ml_necessity"),
        Table("ml_category"),
        Table("ml_plan"),
        Table("ml_payment"),
    )

    private fun where(keys: List<String>, a: String, b: String) =
        keys.joinToString(" AND ") { "$a.`$it` = $b.`$it`" }

    /** [source] is attached as "src". Returns the number of records taken over. */
    fun merge(db: SQLiteDatabase, source: String, now: Instant): Int =
        attached(db, source) { db.transaction { copy(db, now) } }

    private fun <T> attached(db: SQLiteDatabase, source: String, block: () -> T): T {
        db.execSQL("ATTACH DATABASE ? AS src", arrayOf(source))
        try {
            return block()
        } finally {
            db.execSQL("DETACH DATABASE src")
        }
    }

    /** How many records each side has that are missing or older on the other one. */
    class Differences(val incoming: Long, val outgoing: Long)

    fun differences(db: SQLiteDatabase, source: String): Differences = attached(db, source) {
        val theirs = db.tableNames("src")
        var incoming = 0L
        var outgoing = 0L
        for (table in TABLES) {
            if (table.name !in theirs) continue
            fun newer(from: String, than: String) = db.count(
                "SELECT count(*) FROM $from.`${table.name}` s WHERE NOT EXISTS (SELECT 1 FROM $than.`${table.name}` m " +
                    "WHERE ${where(table.keys, "m", "s")} AND coalesce(m.modified, '') >= coalesce(s.modified, ''))",
            )
            incoming += newer("src", "main")
            outgoing += newer("main", "src")
        }
        if ("ml_plan" in theirs) {
            fun further(from: String, than: String) = db.count(
                "SELECT count(*) FROM $from.ml_plan s JOIN $than.ml_plan m ON m.uid = s.uid " +
                    "WHERE coalesce(s.handled, '') > coalesce(m.handled, '')",
            )
            incoming += further("src", "main")
            outgoing += further("main", "src")
        }
        Differences(incoming, outgoing)
    }

    private fun copy(db: SQLiteDatabase, now: Instant): Int {
        var taken = 0
        val theirs = db.tableNames("src")
        // The base currency of the current ledger stays: amounts were computed with it.
        val main = db.single("SELECT value FROM syncable_settings WHERE uid = 'defaultCurrencyCode'")
        val otherMain = db.single("SELECT value FROM src.syncable_settings WHERE uid = 'defaultCurrencyCode'")
        if (main != null && otherMain != null && main != otherMain) {
            throw DataError(tr("разные основные валюты: $main и $otherMain", "different main currencies: $main and $otherMain"))
        }

        db.execSQL("CREATE TEMP TABLE handled_before AS SELECT uid, handled FROM main.ml_plan")
        for (table in TABLES) {
            if (table.name !in theirs) continue
            val columns = db.columns(table.name).filter { it in db.columns(table.name, "src") }
            if (!columns.containsAll(table.keys)) continue
            val list = columns.joinToString { "`$it`" }
            val selected = columns.joinToString { "s.`$it`" }
            val newer = "NOT EXISTS (SELECT 1 FROM main.`${table.name}` m WHERE ${where(table.keys, "m", "s")} " +
                "AND coalesce(m.modified, '') >= coalesce(s.modified, ''))"
            db.execSQL("CREATE TEMP TABLE take AS SELECT $selected FROM src.`${table.name}` s WHERE $newer")
            try {
                val n = db.count("SELECT count(*) FROM temp.take").toInt()
                if (n == 0) continue
                if (table.name != "syncable_settings") taken += n
                db.execSQL("INSERT OR REPLACE INTO main.`${table.name}` ($list) SELECT $list FROM temp.take")
            } finally {
                db.execSQL("DROP TABLE temp.take")
            }
        }
        // What was paid stays paid, whichever side changed the plan last.
        val other = if ("ml_plan" in theirs) {
            "coalesce((SELECT handled FROM src.ml_plan s WHERE s.uid = ml_plan.uid), '')"
        } else {
            "''"
        }
        db.execSQL(
            "UPDATE main.ml_plan SET handled = nullif(max(coalesce(handled, ''), " +
                "coalesce((SELECT handled FROM temp.handled_before b WHERE b.uid = ml_plan.uid), ''), $other), '')",
        )
        db.execSQL("DROP TABLE temp.handled_before")
        keepOneLink(db, now)
        Editor(db, now).recalculateBalances()
        return taken
    }

    /** An operation has one account and one category; a second active link would count it twice. */
    private fun keepOneLink(db: SQLiteDatabase, now: Instant) {
        val extra = ArrayList<List<String>>()
        db.each(
            "SELECT l.entityType, l.entityUid, l.otherType, l.otherUid FROM sync_link l WHERE l.isRemoved = 0 " +
                "AND l.otherType IN ('Account', 'Category', 'FromAccount', 'ToAccount') AND EXISTS (" +
                "SELECT 1 FROM sync_link n WHERE n.entityType = l.entityType AND n.entityUid = l.entityUid " +
                "AND n.otherType = l.otherType AND n.isRemoved = 0 AND (n.modified > l.modified " +
                "OR (n.modified = l.modified AND n.otherUid > l.otherUid)))",
        ) { c -> extra.add(List(4) { c.text(it) }) }
        for ((entity, uid, other, otherUid) in extra.map { Link(it[0], it[1], it[2], it[3]) }) {
            db.execSQL(
                "UPDATE sync_link SET isRemoved = 1, modified = ? " +
                    "WHERE entityType = ? AND entityUid = ? AND otherType = ? AND otherUid = ?",
                arrayOf(Stamp.millis(now), entity, uid, other, otherUid),
            )
        }
    }

    private data class Link(val entity: String, val uid: String, val other: String, val otherUid: String)
}
