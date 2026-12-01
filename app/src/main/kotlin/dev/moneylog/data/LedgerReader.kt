package dev.moneylog.data

import android.database.sqlite.SQLiteDatabase
import dev.moneylog.core.Account
import dev.moneylog.core.Category
import dev.moneylog.core.Ledger
import dev.moneylog.core.Necessity
import dev.moneylog.core.Plan
import dev.moneylog.core.PlanKind
import dev.moneylog.core.Rate
import dev.moneylog.core.Repeat
import dev.moneylog.core.Tag
import dev.moneylog.core.Transfer
import dev.moneylog.core.Tx
import dev.moneylog.core.TxType
import java.time.LocalDate

object LedgerReader {
    fun date(text: String?): LocalDate? {
        if (text == null || text.length < 10) return null
        return try {
            LocalDate.parse(text.substring(0, 10))
        } catch (e: java.time.format.DateTimeParseException) {
            null
        }
    }

    private class Links {
        val account = HashMap<String, String>()
        val category = HashMap<String, String>()
        val tags = HashMap<String, MutableList<String>>()
        val photos = HashMap<String, MutableList<String>>()
        val from = HashMap<String, String>()
        val to = HashMap<String, String>()
    }

    private fun links(db: SQLiteDatabase): Links {
        val out = Links()
        // Oldest first, so the newest link wins if a file ever holds two.
        db.each(
            "SELECT entityType, entityUid, otherType, otherUid FROM sync_link " +
                "WHERE isRemoved = 0 ORDER BY modified",
        ) { c ->
            val entity = c.text(0)
            val uid = c.text(1)
            val kind = c.text(2)
            val other = c.text(3)
            when (entity) {
                Entity.TRANSACTION -> when (kind) {
                    "Account" -> out.account[uid] = other
                    "Category" -> out.category[uid] = other
                    "Tag" -> out.tags.getOrPut(uid) { ArrayList(2) }.add(other)
                    "Photo" -> out.photos.getOrPut(uid) { ArrayList(1) }.add(other)
                }
                Entity.TRANSFER -> when (kind) {
                    "FromAccount" -> out.from[uid] = other
                    "ToAccount" -> out.to[uid] = other
                }
            }
        }
        return out
    }

    fun read(db: SQLiteDatabase): Ledger {
        val links = links(db)

        val necessity = HashMap<String, Int>()
        db.each("SELECT uid, score FROM ml_necessity WHERE score IS NOT NULL") {
            necessity[it.text(0)] = it.getInt(1).coerceIn(0, Necessity.MAX)
        }
        val categoryExtra = HashMap<String, Pair<Int?, Boolean>>()
        db.each("SELECT uid, necessity, excluded FROM ml_category") {
            categoryExtra[it.text(0)] = it.longOrNull(1)?.toInt()?.coerceIn(0, Necessity.MAX) to it.flag(2)
        }

        val balances = HashMap<String, Long>()
        db.each("SELECT uid, value FROM account_balance") { balances[it.text(0)] = it.getLong(1) }

        val settings = HashMap<String, String>()
        db.each("SELECT `key`, value FROM user") { c -> c.textOrNull(1)?.let { settings[c.text(0)] = it } }

        val main = db.single("SELECT value FROM syncable_settings WHERE uid = 'defaultCurrencyCode' AND isRemoved = 0")
            ?.takeIf { it.isNotBlank() } ?: "KZT"

        val accounts = ArrayList<Account>()
        db.each(
            "SELECT uid, title, icon, color, currencyCode, ignoreInBalance, isActive, isRemoved, position, comment " +
                "FROM account ORDER BY position, created",
        ) { c ->
            val uid = c.text(0)
            accounts.add(
                Account(
                    uid = uid,
                    title = c.text(1),
                    icon = c.text(2),
                    color = c.getLong(3).toInt(),
                    currency = c.text(4).ifBlank { main },
                    ignoreInBalance = c.flag(5),
                    isActive = c.isNull(6) || c.getInt(6) != 0,
                    removed = c.flag(7),
                    position = c.getInt(8),
                    comment = c.text(9),
                    balance = balances[uid] ?: 0,
                ),
            )
        }

        val categories = ArrayList<Category>()
        db.each(
            "SELECT uid, title, type, icon, color, useCount, lastUse, isRemoved, limitAmount, position " +
                "FROM category ORDER BY position, created",
        ) { c ->
            val uid = c.text(0)
            val extra = categoryExtra[uid]
            categories.add(
                Category(
                    uid = uid,
                    title = c.text(1),
                    type = TxType.of(c.textOrNull(2)),
                    icon = c.text(3),
                    color = c.getLong(4).toInt(),
                    useCount = c.getInt(5),
                    lastUse = c.text(6),
                    removed = c.flag(7),
                    limit = c.getLong(8),
                    position = c.getInt(9),
                    necessity = extra?.first,
                    excluded = extra?.second ?: false,
                ),
            )
        }

        val tags = ArrayList<Tag>()
        db.each("SELECT uid, name, useCount, lastUse, isRemoved FROM tag") { c ->
            tags.add(Tag(c.text(0), c.text(1), c.getInt(2), c.text(3), c.flag(4)))
        }

        val photos = HashMap<String, String>()
        db.each("SELECT uid, localPath FROM sync_file WHERE isRemoved = 0") { c ->
            c.textOrNull(1)?.let { photos[c.text(0)] = it }
        }

        val txs = ArrayList<Tx>()
        db.each(
            "SELECT uid, type, amountInDefaultCurrency, amountInRealCurrency, realCurrencyCode, " +
                "amountInAccountCurrency, accountCurrencyCode, date, comment, created " +
                "FROM `transaction` WHERE isRemoved = 0",
        ) { c ->
            val uid = c.text(0)
            val date = date(c.textOrNull(7)) ?: return@each
            txs.add(
                Tx(
                    uid = uid,
                    type = TxType.of(c.textOrNull(1)),
                    amountMain = c.getLong(2),
                    realAmount = c.longOrNull(3),
                    realCurrency = c.textOrNull(4),
                    accountAmount = c.longOrNull(5),
                    accountCurrency = c.textOrNull(6),
                    date = date,
                    comment = c.text(8),
                    created = c.text(9),
                    accountId = links.account[uid],
                    categoryId = links.category[uid],
                    tagIds = links.tags[uid] ?: emptyList(),
                    photoIds = links.photos[uid] ?: emptyList(),
                    necessity = necessity[uid],
                ),
            )
        }
        txs.sortWith(compareByDescending<Tx> { it.date }.thenByDescending { it.created })

        val transfers = ArrayList<Transfer>()
        db.each(
            "SELECT uid, fromAmount, fromCurrencyCode, toAmount, toCurrencyCode, date, comment, created " +
                "FROM transfer WHERE isRemoved = 0",
        ) { c ->
            val uid = c.text(0)
            val date = date(c.textOrNull(5)) ?: return@each
            transfers.add(
                Transfer(
                    uid = uid,
                    fromAmount = c.getLong(1),
                    fromCurrency = c.text(2).ifBlank { main },
                    toAmount = c.longOrNull(3),
                    toCurrency = c.textOrNull(4),
                    date = date,
                    comment = c.text(6),
                    created = c.text(7),
                    fromId = links.from[uid],
                    toId = links.to[uid],
                ),
            )
        }
        transfers.sortWith(compareByDescending<Transfer> { it.date }.thenByDescending { it.created })

        class PlanExtra(val account: String?, val category: String?, val handled: LocalDate?)

        val planExtra = HashMap<String, PlanExtra>()
        db.each("SELECT uid, accountUid, categoryUid, handled FROM ml_plan") { c ->
            planExtra[c.text(0)] = PlanExtra(c.textOrNull(1), c.textOrNull(2), date(c.textOrNull(3)))
        }
        val paidUntil = HashMap<String, LocalDate>()
        db.each("SELECT uid, lastTransactionDate FROM regular_payment_period WHERE isRemoved = 0") { c ->
            date(c.textOrNull(1))?.let { paidUntil[c.text(0)] = it }
        }

        val plans = ArrayList<Plan>()
        fun addPlan(c: android.database.Cursor, kind: PlanKind) {
            val uid = c.text(0)
            val start = date(c.textOrNull(5)) ?: return
            val extra = planExtra[uid]
            plans.add(
                Plan(
                    uid = uid,
                    kind = kind,
                    title = c.text(1),
                    text = c.text(2),
                    repeat = Repeat.of(c.textOrNull(3)),
                    type = c.textOrNull(4)?.let { TxType.of(it) },
                    start = start,
                    end = date(c.textOrNull(10)),
                    amount = c.getLong(8),
                    automatic = c.flag(11),
                    enabled = c.flag(6),
                    removed = c.flag(7),
                    accountId = extra?.account,
                    categoryId = extra?.category,
                    handled = listOfNotNull(extra?.handled, paidUntil[uid]).maxOrNull(),
                ),
            )
        }
        db.each(
            "SELECT uid, title, text, period, transactionType, startDate, enabled, isRemoved, amount, " +
                "remindingType, endDate, addAutomatically FROM reminding " +
                "WHERE isRemoved = 0 AND coalesce(remindingType, 'reminding') = 'reminding'",
        ) { addPlan(it, PlanKind.REMINDER) }
        db.each(
            "SELECT uid, title, '', period, transactionType, startDate, enabled, isRemoved, amount, " +
                "'', endDate, addAutomatically FROM ml_payment WHERE isRemoved = 0",
        ) { addPlan(it, PlanKind.PAYMENT) }
        val foreign = db.count(
            "SELECT count(*) FROM reminding WHERE isRemoved = 0 AND coalesce(remindingType, 'reminding') <> 'reminding'",
        ).toInt()
        plans.sortBy { it.title.lowercase() }

        val rates = ArrayList<Rate>()
        db.each("SELECT fromCurrencyCode, toCurrencyCode, value FROM rates") { c ->
            rates.add(Rate(c.text(0), c.text(1), c.getDouble(2)))
        }

        val budget = db.single("SELECT value FROM ml_meta WHERE `key` = 'monthBudget'")?.toLongOrNull() ?: 0

        return Ledger(
            mainCurrency = main,
            accounts = accounts,
            categories = categories,
            tags = tags,
            txs = txs,
            transfers = transfers,
            plans = plans,
            rates = rates,
            photos = photos,
            userSettings = settings,
            monthBudget = budget,
            homeAccountChoice = db.single("SELECT value FROM ml_meta WHERE `key` = 'homeAccount'"),
            foreignPlans = foreign,
        )
    }
}
