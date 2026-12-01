package dev.moneylog.data

import android.database.sqlite.SQLiteDatabase
import dev.moneylog.core.TxType
import java.time.Instant

/**
 * The starting content of an empty ledger. The built-in ids are those of imported files, so a
 * merge never doubles a category.
 */
object Seed {
    private class Builtin(val uid: String, val type: TxType, val icon: String, val color: Long, val necessity: Int?)

    private val CATEGORIES = listOf(
        Builtin("DefaultProducts", TxType.EXPENSE, "local_grocery_store", 0xFF72C96E, 8),
        Builtin("DefaultTransport", TxType.EXPENSE, "transport", 0xFF6E5A78, 8),
        Builtin("DefaultCafe", TxType.EXPENSE, "restaurant", 0xFFA583D6, 3),
        Builtin("DefaultHome", TxType.EXPENSE, "home", 0xFF3D8C97, 9),
        Builtin("DefaultHealth", TxType.EXPENSE, "health", 0xFFEC7365, 9),
        Builtin("DefaultLeisure", TxType.EXPENSE, "purse", 0xFF72B2E1, 3),
        Builtin("DefaultEducation", TxType.EXPENSE, "school", 0xFFBADD5C, 7),
        Builtin("DefaultFamily", TxType.EXPENSE, "family", 0xFFEDC946, 7),
        Builtin("DefaultPresents", TxType.EXPENSE, "gift", 0xFFD774A1, 5),
        Builtin("DefaultSport", TxType.EXPENSE, "sport", 0xFF72C96E, 6),
        Builtin("other_expense", TxType.EXPENSE, "other", 0xFFA8A8BF, null),
        Builtin("DefaultSalary", TxType.INCOME, "purse", 0xFFFB7A63, null),
        Builtin("DefaultPercents", TxType.INCOME, "account_balance", 0xFF72C96E, null),
        Builtin("DefaultPresent", TxType.INCOME, "gift", 0xFFFCA250, null),
        Builtin("other_income", TxType.INCOME, "other", 0xFF73A5CF, null),
    )

    /** Typical necessity of the built-in expense categories, offered but never applied silently. */
    val SUGGESTED: Map<String, Int> = CATEGORIES.mapNotNull { c -> c.necessity?.let { c.uid to it } }.toMap()

    /** The "last changed" time of built-in records: older than any change a person made. */
    private const val UNTOUCHED = "1970-01-01T00:00:00.000Z"

    fun fill(db: SQLiteDatabase, now: Instant, currency: String) {
        val editor = Editor(db, now)
        val stamp = Stamp.millis(now)
        db.execSQL(
            "INSERT OR IGNORE INTO syncable_settings (uid, created, modified, value, type, isRemoved) " +
                "VALUES ('defaultCurrencyCode', ?, ?, ?, 'string', 0)",
            arrayOf(stamp, UNTOUCHED, currency),
        )
        db.execSQL(
            "INSERT OR IGNORE INTO syncable_settings (uid, created, modified, value, type, isRemoved) " +
                "VALUES ('v', ?, ?, '2', 'int', 0)",
            arrayOf(stamp, UNTOUCHED),
        )
        db.insert(
            "account", null,
            values(
                "uid" to "main", "created" to stamp, "modified" to UNTOUCHED, "title" to "", "icon" to "money_bag",
                "color" to 0xFFB0404AL, "currencyCode" to currency, "ignoreInBalance" to false, "isActive" to true,
                "isRemoved" to false, "position" to 0,
            ),
        )
        db.execSQL("INSERT OR IGNORE INTO account_balance (uid, value) VALUES ('main', 0)")
        CATEGORIES.forEachIndexed { index, c ->
            db.insert(
                "category", null,
                values(
                    "uid" to c.uid, "created" to stamp, "modified" to UNTOUCHED, "title" to "", "type" to c.type.db,
                    "icon" to c.icon, "color" to c.color, "useCount" to 0, "lastUse" to Stamp.micros(now),
                    "isRemoved" to false, "limitAmount" to 0L, "position" to index,
                ),
            )
        }
        editor.userSetting("isInitialized", "1", "bool")
        editor.userSetting("defaultPeriod", "month", "string")
        editor.userSetting("defaultAccountUid", "main", "string")
        editor.userSetting("defaultAccountDisplayUid", "main", "string")
        editor.userSetting("firstWeekday", "monday", "string")
        editor.userSetting("selectedThemeMode", "dark", "string")
        db.version = Schema.VERSION
    }
}
