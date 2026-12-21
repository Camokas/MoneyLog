package dev.moneylog.data

import android.database.sqlite.SQLiteDatabase

/**
 * The ledger tables are those of "Budget: expense tracker" (user_version 32), so its backups
 * are read without any conversion. Everything MoneyLog adds lives in separate `ml_` tables.
 */
object Schema {
    const val VERSION = 32

    private val TABLES = listOf(
        """CREATE TABLE IF NOT EXISTS `account` (
  `uid`             TEXT PRIMARY KEY,
  `created`         TEXT,
  `modified`        TEXT,
  `title`           TEXT,
  `icon`            TEXT,
  `color`           INTEGER,
  `currencyCode`    TEXT,
  `ignoreInBalance` INTEGER,
  `isActive`        INTEGER,
  `isRemoved`       INTEGER,
  `position`        INTEGER
, comment TEXT)""",
        """CREATE TABLE IF NOT EXISTS `account_balance` (
  `uid`   TEXT PRIMARY KEY,
  `value` INTEGER
)""",
        """CREATE TABLE IF NOT EXISTS category (
  uid            TEXT PRIMARY KEY,
  created        TEXT,
  modified       TEXT,
  title          TEXT,
  type           TEXT,
  icon           TEXT,
  color          INTEGER,
  useCount       INTEGER,
  lastUse        TEXT,
  isRemoved      INTEGER,
  limitAmount    INTEGER,
  position       INTEGER
)""",
        """CREATE TABLE IF NOT EXISTS rates (
  fromCurrencyCode      TEXT,
  toCurrencyCode        TEXT,
  modified              TEXT,
  value                 NUMERIC,
  PRIMARY KEY (fromCurrencyCode, toCurrencyCode)
)""",
        """CREATE TABLE IF NOT EXISTS regular_payment_period (
  uid                      TEXT PRIMARY KEY,
  created                  TEXT,
  modified                 TEXT,
  isRemoved                INTEGER,
  startDate                TEXT,
  endDate                  TEXT,
  lastTransactionDate      TEXT
)""",
        """CREATE TABLE IF NOT EXISTS reminding (
  uid                      TEXT PRIMARY KEY,
  created                  TEXT,
  modified                 TEXT,
  title                    TEXT,
  text                     TEXT,
  period                   TEXT,
  transactionType          TEXT,
  startDate                TEXT,
  standardUid              TEXT,
  enabled                  INTEGER,
  isRemoved                INTEGER,
  amount                   INTEGER,
  remindingType            TEXT,
  endDate                  TEXT,
  addAutomatically         INTEGER
, 'time' TEXT, customPeriodData TEXT)""",
        """CREATE TABLE IF NOT EXISTS `sync_file` (
  `uid` TEXT PRIMARY KEY,
  `fileType` TEXT,
  `remotePath` TEXT,
  `localPath` TEXT,
  `created` TEXT,
  `modified` TEXT,
  `exist` INTEGER,
  `isRemoved` INTEGER
)""",
        """CREATE TABLE IF NOT EXISTS `sync_link` (
  `entityType`  TEXT,
  `entityUid`   TEXT,
  `otherType`   TEXT,
  `otherUid`    TEXT,
  `modified`    TEXT,
  `isRemoved`   INTEGER,
  PRIMARY KEY (`entityType`, `entityUid`, `otherType`, `otherUid`)
)""",
        """CREATE TABLE IF NOT EXISTS syncable_settings (
      uid       TEXT PRIMARY KEY,
      created   TEXT,
      modified  TEXT,
      value     TEXT,
      type      TEXT,
      isRemoved INTEGER
    )""",
        """CREATE TABLE IF NOT EXISTS tag (
  uid                      TEXT PRIMARY KEY,
  created                  TEXT,
  modified                 TEXT,
  isRemoved                INTEGER,
  name                     TEXT,
  useCount                 INTEGER,
  lastUse                  TEXT
)""",
        """CREATE TABLE IF NOT EXISTS `transaction` (
  `uid`                      TEXT PRIMARY KEY,
  `created`                  TEXT,
  `modified`                 TEXT,
  `type`                     TEXT,
  `amountInDefaultCurrency`  INTEGER,
  `amountInRealCurrency`     INTEGER,
  `realCurrencyCode`         TEXT,
  `amountInAccountCurrency`  INTEGER,
  `accountCurrencyCode`      TEXT,
  `date`                     TEXT,
  `comment`                  TEXT,
  `v`                        INTEGER,
  `isRemoved`                INTEGER
)""",
        """CREATE TABLE IF NOT EXISTS `transfer` (
  `uid`              TEXT PRIMARY KEY,
  `created`          TEXT,
  `modified`         TEXT,
  `fromAmount`       INTEGER,
  `fromCurrencyCode` TEXT,
  `toAmount`         INTEGER,
  `toCurrencyCode`   TEXT,
  `date`             TEXT,
  `comment`          TEXT,
  `isRemoved`        INTEGER
)""",
        """CREATE TABLE IF NOT EXISTS user (
  key   TEXT  PRIMARY KEY,
  value TEXT,
  type  TEXT
)""",
    )

    /** MoneyLog's own data, keyed by the same uids, so it survives importing an old file again. */
    private val OWN_TABLES = listOf(
        "CREATE TABLE IF NOT EXISTS ml_meta (key TEXT PRIMARY KEY, value TEXT, modified TEXT)",
        "CREATE TABLE IF NOT EXISTS ml_necessity (uid TEXT PRIMARY KEY, score INTEGER, modified TEXT)",
        "CREATE TABLE IF NOT EXISTS ml_category (uid TEXT PRIMARY KEY, necessity INTEGER, excluded INTEGER, modified TEXT)",
        "CREATE TABLE IF NOT EXISTS ml_plan (uid TEXT PRIMARY KEY, accountUid TEXT, categoryUid TEXT, handled TEXT, modified TEXT)",
        "CREATE TABLE IF NOT EXISTS ml_payment (uid TEXT PRIMARY KEY, title TEXT, period TEXT, transactionType TEXT, " +
            "startDate TEXT, endDate TEXT, amount INTEGER, addAutomatically INTEGER, enabled INTEGER, " +
            "isRemoved INTEGER, modified TEXT)",
    )

    val OWN_NAMES = listOf("ml_meta", "ml_necessity", "ml_category", "ml_plan", "ml_payment")

    /** Tables without which a file is not a ledger at all. */
    val REQUIRED = listOf("account", "category", "transaction", "transfer", "sync_link")

    /** Creates whatever is missing; never changes existing tables. */
    fun createMissing(db: SQLiteDatabase) {
        TABLES.forEach { db.execSQL(it) }
        createOwn(db)
    }

    fun createOwn(db: SQLiteDatabase) {
        OWN_TABLES.forEach { db.execSQL(it) }
    }

    /**
     * Tables of imported files that nothing here reads: the sync change log (most of such a
     * file), the online profile with its e-mail and tokens, advertising and notification state.
     */
    private val UNUSED = listOf(
        "sync_action", "sync_data", "user_profile", "in_remote_settings",
        "app_notifications_data", "app_notifications_settings", "colors",
    )

    /** Removes them. Returns whether there was anything to remove. */
    fun dropUnused(db: SQLiteDatabase): Boolean {
        val present = db.tableNames().filter { it in UNUSED }
        present.forEach { db.execSQL("DROP TABLE $it") }
        return present.isNotEmpty()
    }
}
