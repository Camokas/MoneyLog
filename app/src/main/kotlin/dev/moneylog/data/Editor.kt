package dev.moneylog.data

import android.database.sqlite.SQLiteDatabase
import dev.moneylog.core.Money
import dev.moneylog.core.Necessity
import dev.moneylog.core.PlanKind
import dev.moneylog.core.Repeat
import dev.moneylog.core.TxType
import dev.moneylog.core.tr
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class TxInput(
    /** null creates a new operation. */
    val uid: String? = null,
    val type: TxType,
    val accountId: String,
    /** null marks a balance adjustment. */
    val categoryId: String?,
    /** The amount as typed, in [currency]. */
    val amount: Long,
    val currency: String,
    /** The same money in the account's currency. */
    val amountOnAccount: Long,
    /** The same money in the main currency. */
    val amountMain: Long,
    val date: LocalDate,
    val comment: String = "",
    val tagIds: List<String> = emptyList(),
    /** Already attached photos that stay. */
    val photoIds: List<String> = emptyList(),
    /** Files saved to the photo folder that are not attached yet. */
    val newPhotos: List<String> = emptyList(),
    val necessity: Int? = null,
)

data class TransferInput(
    val uid: String? = null,
    val fromId: String,
    val toId: String,
    val fromAmount: Long,
    /** Only for accounts in different currencies. */
    val toAmount: Long?,
    val date: LocalDate,
    val comment: String = "",
)

data class AccountInput(
    val uid: String? = null,
    val title: String,
    val icon: String,
    val color: Int,
    val currency: String,
    val ignoreInBalance: Boolean,
    val comment: String,
    /** A new balance, recorded as an adjustment; null keeps it. */
    val balance: Long? = null,
)

data class CategoryInput(
    val uid: String? = null,
    val title: String,
    val type: TxType,
    val icon: String,
    val color: Int,
    val limit: Long,
    val necessity: Int?,
    val excluded: Boolean,
)

data class PlanInput(
    val uid: String? = null,
    val kind: PlanKind,
    val title: String,
    val text: String,
    val repeat: Repeat,
    val type: TxType?,
    val start: LocalDate,
    val end: LocalDate?,
    val amount: Long,
    val automatic: Boolean,
    val enabled: Boolean,
    val accountId: String?,
    val categoryId: String?,
)

class DataError(message: String) : Exception(message)

/**
 * Every change to the database. One instance lives for one transaction: it keeps balances
 * and links consistent.
 */
class Editor(private val db: SQLiteDatabase, now: Instant) {
    private val stamp = Stamp.millis(now)
    private val micros = Stamp.micros(now)

    private fun newUid() = UUID.randomUUID().toString()

    private fun exists(table: String, uid: String) =
        db.count("SELECT count(*) FROM `$table` WHERE uid = ?", uid) > 0

    private fun checkAmount(amount: Long) {
        if (amount < 0 || amount > Money.MAX) throw DataError("amount out of range: $amount")
    }

    private fun accountCurrency(uid: String): String =
        db.single("SELECT currencyCode FROM account WHERE uid = ?", uid) ?: throw DataError("unknown account $uid")

    private fun mainCurrency(): String =
        db.single("SELECT value FROM syncable_settings WHERE uid = 'defaultCurrencyCode'") ?: "USD"

    private fun changeBalance(accountId: String?, delta: Long) {
        if (accountId == null || delta == 0L) return
        db.execSQL("INSERT OR IGNORE INTO account_balance (uid, value) VALUES (?, 0)", arrayOf(accountId))
        db.execSQL("UPDATE account_balance SET value = value + ? WHERE uid = ?", arrayOf<Any>(delta, accountId))
    }

    // ---- links -------------------------------------------------------------------------

    private fun activeLinks(entity: String, uid: String, other: String): List<String> {
        val out = ArrayList<String>()
        db.each(
            "SELECT otherUid FROM sync_link WHERE entityType = ? AND entityUid = ? AND otherType = ? AND isRemoved = 0",
            entity, uid, other,
        ) { out.add(it.text(0)) }
        return out
    }

    /** Makes the links of one kind equal to [targets]. Returns the targets that were added. */
    private fun setLinks(entity: String, uid: String, other: String, targets: List<String>): List<String> {
        val now = activeLinks(entity, uid, other)
        for (old in now) {
            if (old in targets) continue
            db.execSQL(
                "UPDATE sync_link SET isRemoved = 1, modified = ? " +
                    "WHERE entityType = ? AND entityUid = ? AND otherType = ? AND otherUid = ?",
                arrayOf(stamp, entity, uid, other, old),
            )
        }
        val added = targets.distinct().filter { it !in now }
        for (target in added) {
            db.insertWithOnConflict(
                "sync_link",
                null,
                values(
                    "entityType" to entity, "entityUid" to uid, "otherType" to other, "otherUid" to target,
                    "modified" to stamp, "isRemoved" to false,
                ),
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
        return added
    }

    private fun setLink(entity: String, uid: String, other: String, target: String?) =
        setLinks(entity, uid, other, listOfNotNull(target))

    /**
     * Usage figures are statistics, not an edit: they leave "modified" alone, so that merely
     * using a category on one device never overrides renaming it on another.
     */
    private fun markUsed(table: String, uid: String) {
        db.execSQL(
            "UPDATE `$table` SET useCount = coalesce(useCount, 0) + 1, lastUse = ? WHERE uid = ?",
            arrayOf(micros, uid),
        )
    }

    // ---- transactions ------------------------------------------------------------------

    /** How an operation currently affects its account: (account, signed amount). */
    private fun effect(uid: String): Pair<String?, Long> {
        var result: Pair<String?, Long> = null to 0L
        db.each(
            "SELECT type, coalesce(amountInAccountCurrency, amountInRealCurrency, amountInDefaultCurrency), isRemoved " +
                "FROM `transaction` WHERE uid = ?",
            uid,
        ) { c ->
            if (!c.flag(2)) {
                val sign = if (c.text(0) == TxType.INCOME.db) 1 else -1
                result = activeLinks(Entity.TRANSACTION, uid, "Account").firstOrNull() to sign * c.getLong(1)
            }
        }
        return result
    }

    /** Whether an operation with this id exists, deleted ones included. */
    fun hasTx(uid: String): Boolean = exists("transaction", uid)

    fun saveTx(input: TxInput): String {
        checkAmount(input.amount)
        checkAmount(input.amountOnAccount)
        checkAmount(input.amountMain)
        val uid = input.uid ?: newUid()
        val isNew = !exists("transaction", uid)
        val accountCurrency = accountCurrency(input.accountId)
        val main = mainCurrency()

        val before = if (isNew) null to 0L else effect(uid)

        // Either the "account" or the "real" amount is filled, depending on the currencies.
        val realAmount: Long?
        val realCurrency: String?
        val accountAmount: Long?
        val accountCode: String?
        when {
            input.currency == accountCurrency && accountCurrency == main -> {
                realAmount = null; realCurrency = null
                accountAmount = input.amount; accountCode = accountCurrency
            }
            input.currency == accountCurrency -> {
                realAmount = input.amount; realCurrency = input.currency
                accountAmount = null; accountCode = null
            }
            else -> {
                realAmount = input.amount; realCurrency = input.currency
                accountAmount = input.amountOnAccount; accountCode = accountCurrency
            }
        }

        val fields = values(
            "uid" to uid,
            "modified" to stamp,
            "type" to input.type.db,
            "amountInDefaultCurrency" to input.amountMain,
            "amountInRealCurrency" to realAmount,
            "realCurrencyCode" to realCurrency,
            "amountInAccountCurrency" to accountAmount,
            "accountCurrencyCode" to accountCode,
            "date" to input.date.toString(),
            "comment" to input.comment,
            "v" to 2,
            "isRemoved" to false,
        )
        if (isNew) {
            fields.put("created", stamp)
            db.insertOrThrow("`transaction`", null, fields)
        } else {
            db.update("`transaction`", fields, "uid = ?", arrayOf(uid))
        }

        setLink(Entity.TRANSACTION, uid, "Account", input.accountId)
        val newCategory = setLink(Entity.TRANSACTION, uid, "Category", input.categoryId)
        newCategory.forEach { markUsed("category", it) }
        val newTags = setLinks(Entity.TRANSACTION, uid, "Tag", input.tagIds)
        newTags.forEach { markUsed("tag", it) }
        val attached = activeLinks(Entity.TRANSACTION, uid, "Photo")
        val created = input.newPhotos.map { addFile(it) }
        val photos = input.photoIds + created
        setLinks(Entity.TRANSACTION, uid, "Photo", photos)
        attached.filter { it !in photos }.forEach { removeFileIfUnused(it) }

        changeBalance(before.first, -before.second)
        val sign = if (input.type == TxType.INCOME) 1 else -1
        changeBalance(input.accountId, sign * input.amountOnAccount)

        setNecessity(uid, if (input.type == TxType.EXPENSE) input.necessity else null)
        if (isNew && input.categoryId != null) userSetting("lastUsedTransactionDate", input.date.toString(), "string")
        return uid
    }

    fun setTxRemoved(uid: String, removed: Boolean) {
        if (!exists("transaction", uid)) return
        val before = effect(uid)
        db.update("`transaction`", values("isRemoved" to removed, "modified" to stamp), "uid = ?", arrayOf(uid))
        val after = effect(uid)
        changeBalance(before.first, -before.second)
        changeBalance(after.first, after.second)
    }

    private fun addFile(name: String): String {
        val uid = newUid()
        db.insertOrThrow(
            "sync_file",
            null,
            values(
                "uid" to uid, "fileType" to "photo", "localPath" to name, "created" to stamp, "modified" to stamp,
                "exist" to true, "isRemoved" to false,
            ),
        )
        return uid
    }

    /**
     * Marks a photo that was just detached as removed. Photos this edit did not touch are left
     * alone, and the file itself stays on disk for snapshots.
     */
    private fun removeFileIfUnused(uid: String) {
        val used = db.count("SELECT count(*) FROM sync_link WHERE otherType = 'Photo' AND otherUid = ? AND isRemoved = 0", uid)
        if (used > 0) return
        db.update("sync_file", values("isRemoved" to true, "modified" to stamp), "uid = ?", arrayOf(uid))
    }

    private val NO_CATEGORY = "NOT EXISTS (SELECT 1 FROM sync_link l WHERE l.entityType = 'Transaction' " +
        "AND l.entityUid = t.uid AND l.otherType = 'Category' AND l.isRemoved = 0)"

    /**
     * The base currency can be chosen while nothing but balance adjustments has been recorded:
     * their main-currency amounts are worked out again. Other amounts were fixed in the old one.
     */
    fun setMainCurrency(code: String) {
        val real = db.count("SELECT count(*) FROM `transaction` t WHERE NOT ($NO_CATEGORY)") + db.count("SELECT count(*) FROM transfer")
        if (real > 0) {
            throw DataError(tr("основная валюта не меняется: есть операции", "the main currency is fixed once there are operations"))
        }
        val old = mainCurrency()
        if (old == code) return
        db.update("syncable_settings", values("value" to code, "modified" to stamp), "uid = ?", arrayOf("defaultCurrencyCode"))
        val accounts = ArrayList<String>()
        db.each("SELECT uid FROM account WHERE currencyCode = ?", old) { accounts.add(it.text(0)) }
        for (uid in accounts) {
            db.update("account", values("currencyCode" to code, "modified" to stamp), "uid = ?", arrayOf(uid))
        }
        val adjustments = ArrayList<String>()
        db.each("SELECT t.uid FROM `transaction` t WHERE $NO_CATEGORY") { adjustments.add(it.text(0)) }
        for (uid in adjustments) {
            db.execSQL("UPDATE `transaction` SET amountInDefaultCurrency = 0, modified = ? WHERE uid = ?", arrayOf(stamp, uid))
        }
        repairAdjustments()
    }

    /**
     * Balance adjustments made in a currency that had no rate carry 0 in the main one. Once the
     * rate is known they get their amount.
     */
    private fun repairAdjustments() {
        val main = mainCurrency()
        class Broken(val uid: String, val currency: String, val size: Long)
        val broken = ArrayList<Broken>()
        db.each(
            "SELECT t.uid, t.accountCurrencyCode, t.amountInAccountCurrency FROM `transaction` t " +
                "WHERE t.amountInDefaultCurrency = 0 AND t.amountInAccountCurrency > 0 AND $NO_CATEGORY",
        ) { c -> broken.add(Broken(c.text(0), c.text(1), c.getLong(2))) }
        for (b in broken) {
            val inMain = if (b.currency == main) b.size else rate(b.currency, main)?.let { Math.round(b.size * it) } ?: continue
            db.execSQL(
                "UPDATE `transaction` SET amountInDefaultCurrency = ?, modified = ? WHERE uid = ?",
                arrayOf<Any>(inMain, stamp, b.uid),
            )
        }
    }

    fun setNecessity(txUid: String, score: Int?) {
        val old = db.single("SELECT score FROM ml_necessity WHERE uid = ?", txUid)?.toIntOrNull()
        if (old == score) return
        db.insertWithOnConflict(
            "ml_necessity",
            null,
            values("uid" to txUid, "score" to score?.coerceIn(0, Necessity.MAX), "modified" to stamp),
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    // ---- transfers ---------------------------------------------------------------------

    private class Movement(val from: String?, val fromAmount: Long, val to: String?, val received: Long)

    private fun movement(uid: String): Movement? {
        var out: Movement? = null
        db.each("SELECT fromAmount, coalesce(toAmount, fromAmount), isRemoved FROM transfer WHERE uid = ?", uid) { c ->
            if (!c.flag(2)) {
                out = Movement(
                    activeLinks(Entity.TRANSFER, uid, "FromAccount").firstOrNull(), c.getLong(0),
                    activeLinks(Entity.TRANSFER, uid, "ToAccount").firstOrNull(), c.getLong(1),
                )
            }
        }
        return out
    }

    private fun apply(m: Movement?, direction: Int) {
        if (m == null) return
        changeBalance(m.from, -direction * m.fromAmount)
        changeBalance(m.to, direction * m.received)
    }

    fun saveTransfer(input: TransferInput): String {
        checkAmount(input.fromAmount)
        input.toAmount?.let { checkAmount(it) }
        if (input.fromId == input.toId) throw DataError("transfer to the same account")
        val uid = input.uid ?: newUid()
        val isNew = !exists("transfer", uid)
        val fromCurrency = accountCurrency(input.fromId)
        val toCurrency = accountCurrency(input.toId)
        val cross = fromCurrency != toCurrency
        val toAmount = if (cross) input.toAmount ?: throw DataError("second amount missing") else null
        val toCode = if (cross) toCurrency else null

        val before = if (isNew) null else movement(uid)
        val fields = values(
            "uid" to uid, "modified" to stamp, "fromAmount" to input.fromAmount, "fromCurrencyCode" to fromCurrency,
            "toAmount" to toAmount, "toCurrencyCode" to toCode, "date" to input.date.toString(),
            "comment" to input.comment, "isRemoved" to false,
        )
        if (isNew) {
            fields.put("created", stamp)
            db.insertOrThrow("transfer", null, fields)
        } else {
            db.update("transfer", fields, "uid = ?", arrayOf(uid))
        }
        setLink(Entity.TRANSFER, uid, "FromAccount", input.fromId)
        setLink(Entity.TRANSFER, uid, "ToAccount", input.toId)
        apply(before, -1)
        apply(movement(uid), 1)
        return uid
    }

    fun setTransferRemoved(uid: String, removed: Boolean) {
        if (!exists("transfer", uid)) return
        val before = movement(uid)
        db.update("transfer", values("isRemoved" to removed, "modified" to stamp), "uid = ?", arrayOf(uid))
        apply(before, -1)
        apply(movement(uid), 1)
    }

    // ---- accounts ----------------------------------------------------------------------

    fun saveAccount(input: AccountInput, today: LocalDate): String {
        val uid = input.uid ?: newUid()
        val isNew = !exists("account", uid)
        val fields = values(
            "uid" to uid, "modified" to stamp, "title" to input.title.trim(), "icon" to input.icon,
            "color" to (input.color.toLong() and 0xffffffffL), "ignoreInBalance" to input.ignoreInBalance,
            "comment" to input.comment.ifBlank { null },
        )
        if (isNew) {
            val position = db.count("SELECT coalesce(max(position), -1) + 1 FROM account WHERE isRemoved = 0")
            fields.put("created", stamp)
            fields.put("currencyCode", input.currency)
            fields.put("isActive", 1)
            fields.put("isRemoved", 0)
            fields.put("position", position)
            db.insertOrThrow("account", null, fields)
            db.execSQL("INSERT OR REPLACE INTO account_balance (uid, value) VALUES (?, 0)", arrayOf(uid))
        } else {
            // A currency cannot change once operations use it: their amounts would be wrong.
            val used = db.count(
                "SELECT count(*) FROM sync_link WHERE otherUid = ? AND isRemoved = 0 " +
                    "AND otherType IN ('Account', 'FromAccount', 'ToAccount')",
                uid,
            ) > 0
            if (!used && input.currency != accountCurrency(uid)) fields.put("currencyCode", input.currency)
            db.update("account", fields, "uid = ?", arrayOf(uid))
        }
        input.balance?.let { adjustBalance(uid, it, today) }
        return uid
    }

    /** Records the difference as an operation without a category. */
    private fun adjustBalance(accountId: String, target: Long, today: LocalDate) {
        val current = db.count("SELECT value FROM account_balance WHERE uid = ?", accountId)
        val difference = target - current
        if (difference == 0L) return
        val currency = accountCurrency(accountId)
        val main = mainCurrency()
        val size = Math.abs(difference)
        val inMain = if (currency == main) {
            size
        } else {
            Math.round(size * (rate(currency, main) ?: throw DataError(tr("нет курса $currency → $main: задайте его", "no rate $currency → $main: set it first"))))
        }
        val uid = newUid()
        val type = if (difference > 0) TxType.INCOME else TxType.EXPENSE
        db.insertOrThrow(
            "`transaction`",
            null,
            values(
                "uid" to uid, "created" to stamp, "modified" to stamp, "type" to type.db,
                "amountInDefaultCurrency" to inMain, "amountInAccountCurrency" to size,
                "accountCurrencyCode" to currency, "date" to today.toString(), "comment" to "", "v" to 2,
                "isRemoved" to false,
            ),
        )
        setLink(Entity.TRANSACTION, uid, "Account", accountId)
        changeBalance(accountId, difference)
    }

    fun removeAccount(uid: String, removed: Boolean = true) {
        db.update("account", values("isRemoved" to removed, "modified" to stamp), "uid = ?", arrayOf(uid))
    }

    fun order(table: String, uids: List<String>) {
        uids.forEachIndexed { index, uid ->
            if (db.count("SELECT position FROM `$table` WHERE uid = ?", uid) != index.toLong()) {
                db.update(table, values("position" to index, "modified" to stamp), "uid = ?", arrayOf(uid))
            }
        }
    }

    // ---- categories and tags -----------------------------------------------------------

    fun saveCategory(input: CategoryInput): String {
        checkAmount(input.limit)
        val uid = input.uid ?: newUid()
        val isNew = !exists("category", uid)
        val color = input.color.toLong() and 0xffffffffL
        val fields = values(
            "uid" to uid, "modified" to stamp, "title" to input.title.trim(), "icon" to input.icon,
            "color" to color, "limitAmount" to input.limit,
        )
        if (isNew) {
            val position = db.count("SELECT coalesce(max(position), -1) + 1 FROM category")
            fields.put("created", stamp)
            fields.put("type", input.type.db)
            fields.put("useCount", 0)
            fields.put("lastUse", micros)
            fields.put("isRemoved", 0)
            fields.put("position", position)
            db.insertOrThrow("category", null, fields)
        } else {
            db.update("category", fields, "uid = ?", arrayOf(uid))
        }
        setCategoryExtra(uid, input.necessity, input.excluded)
        return uid
    }

    fun setCategoryExtra(uid: String, necessity: Int?, excluded: Boolean) {
        db.insertWithOnConflict(
            "ml_category",
            null,
            values(
                "uid" to uid, "necessity" to necessity?.coerceIn(0, Necessity.MAX), "excluded" to excluded,
                "modified" to stamp,
            ),
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun setLimit(uid: String, limit: Long) {
        checkAmount(limit)
        db.update("category", values("limitAmount" to limit, "modified" to stamp), "uid = ?", arrayOf(uid))
    }

    /** Removes a category; with [moveTo] its operations are re-linked first. */
    fun removeCategory(uid: String, moveTo: String? = null) {
        if (moveTo != null && moveTo != uid) {
            val operations = ArrayList<String>()
            db.each(
                "SELECT entityUid FROM sync_link WHERE entityType = 'Transaction' AND otherType = 'Category' " +
                    "AND otherUid = ? AND isRemoved = 0",
                uid,
            ) { operations.add(it.text(0)) }
            operations.forEach { setLink(Entity.TRANSACTION, it, "Category", moveTo) }
        }
        db.update("category", values("isRemoved" to true, "modified" to stamp), "uid = ?", arrayOf(uid))
    }

    fun saveTag(uid: String?, name: String): String {
        val clean = name.trim().removePrefix("#").trim()
        if (clean.isEmpty()) throw DataError("empty tag")
        val id = uid ?: db.single(
            "SELECT uid FROM tag WHERE name = ? ORDER BY isRemoved LIMIT 1", clean,
        ) ?: newUid()
        val isNew = !exists("tag", id)
        if (isNew) {
            db.insertOrThrow(
                "tag", null,
                values(
                    "uid" to id, "created" to stamp, "modified" to stamp, "isRemoved" to false, "name" to clean,
                    "useCount" to 0, "lastUse" to micros,
                ),
            )
        } else {
            db.update("tag", values("name" to clean, "isRemoved" to false, "modified" to stamp), "uid = ?", arrayOf(id))
        }
        return id
    }

    fun removeTag(uid: String) {
        db.update("tag", values("isRemoved" to true, "modified" to stamp), "uid = ?", arrayOf(uid))
    }

    // ---- reminders and regular payments ------------------------------------------------

    fun savePlan(input: PlanInput): String {
        checkAmount(input.amount)
        val uid = input.uid ?: newUid()
        if (input.kind == PlanKind.PAYMENT) savePayment(uid, input) else saveReminder(uid, input)
        ownPlan(uid, input.accountId, input.categoryId, null)
        return uid
    }

    private fun savePayment(uid: String, input: PlanInput) {
        db.insertWithOnConflict(
            "ml_payment",
            null,
            values(
                "uid" to uid, "title" to input.title.trim(), "period" to input.repeat.db,
                "transactionType" to input.type?.db, "startDate" to input.start.toString(),
                "endDate" to input.end?.toString(), "amount" to input.amount,
                "addAutomatically" to input.automatic, "enabled" to input.enabled, "isRemoved" to false,
                "modified" to stamp,
            ),
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun saveReminder(uid: String, input: PlanInput) {
        val isNew = !exists("reminding", uid)
        val fields = values(
            "uid" to uid, "modified" to stamp, "title" to input.title.trim(), "text" to input.text,
            "period" to input.repeat.db, "transactionType" to input.type?.db, "startDate" to input.start.toString(),
            "enabled" to input.enabled, "isRemoved" to false, "amount" to input.amount,
            "remindingType" to "reminding", "endDate" to input.end?.toString(),
            "addAutomatically" to input.automatic,
        )
        if (isNew) {
            fields.put("created", stamp)
            fields.put("time", "0:0")
            db.insertOrThrow("reminding", null, fields)
        } else {
            db.update("reminding", fields, "uid = ?", arrayOf(uid))
        }
    }

    private fun ownPlan(uid: String, accountId: String?, categoryId: String?, handled: LocalDate?) {
        val old = db.single("SELECT handled FROM ml_plan WHERE uid = ?", uid)
        db.insertWithOnConflict(
            "ml_plan",
            null,
            values(
                "uid" to uid, "accountUid" to accountId, "categoryUid" to categoryId,
                "handled" to (handled?.toString() ?: old), "modified" to stamp,
            ),
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    /** Remembers that everything up to [date] has been dealt with. */
    fun markPlanHandled(uid: String, date: LocalDate) {
        val account = db.single("SELECT accountUid FROM ml_plan WHERE uid = ?", uid)
        val category = db.single("SELECT categoryUid FROM ml_plan WHERE uid = ?", uid)
        val old = LedgerReader.date(db.single("SELECT handled FROM ml_plan WHERE uid = ?", uid))
        ownPlan(uid, account, category, if (old == null || date > old) date else old)
    }

    fun removePlan(uid: String) {
        if (db.count("SELECT count(*) FROM ml_payment WHERE uid = ?", uid) > 0) {
            db.update("ml_payment", values("isRemoved" to true, "modified" to stamp), "uid = ?", arrayOf(uid))
        } else {
            db.update("reminding", values("isRemoved" to true, "modified" to stamp), "uid = ?", arrayOf(uid))
        }
    }

    /** Which account the home screen opens on; "" means all of them. */
    fun setHomeAccount(uid: String) {
        meta("homeAccount", uid)
        if (uid.isNotEmpty()) userSetting("defaultAccountDisplayUid", uid, "string")
    }

    // ---- settings, rates, maintenance --------------------------------------------------

    fun userSetting(key: String, value: String, type: String) {
        db.insertWithOnConflict(
            "user", null, values("key" to key, "value" to value, "type" to type), SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun meta(key: String, value: String) {
        db.insertWithOnConflict(
            "ml_meta", null, values("key" to key, "value" to value, "modified" to stamp),
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun rate(from: String, to: String): Double? {
        db.single("SELECT value FROM rates WHERE fromCurrencyCode = ? AND toCurrencyCode = ?", from, to)
            ?.toDoubleOrNull()?.takeIf { it > 0 }?.let { return it }
        return db.single("SELECT value FROM rates WHERE fromCurrencyCode = ? AND toCurrencyCode = ?", to, from)
            ?.toDoubleOrNull()?.takeIf { it > 0 }?.let { 1.0 / it }
    }

    /** Stores a rate and its inverse. */
    fun setRate(from: String, to: String, value: Double) {
        if (from == to || value <= 0 || !value.isFinite()) return
        for ((a, b, v) in listOf(Triple(from, to, value), Triple(to, from, 1.0 / value))) {
            db.insertWithOnConflict(
                "rates", null,
                values("fromCurrencyCode" to a, "toCurrencyCode" to b, "modified" to micros, "value" to v),
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
        repairAdjustments()
    }

    /** Rebuilds every balance from the operations. Returns how many accounts were off. */
    fun recalculateBalances(): Int {
        val accounts = ArrayList<String>()
        db.each("SELECT uid FROM account WHERE isRemoved = 0") { accounts.add(it.text(0)) }
        var fixed = 0
        for (uid in accounts) {
            val value = db.count(
                """SELECT
                    coalesce((SELECT sum(CASE t.type WHEN 'Income' THEN 1 ELSE -1 END *
                        coalesce(t.amountInAccountCurrency, t.amountInRealCurrency, t.amountInDefaultCurrency))
                      FROM `transaction` t JOIN sync_link l ON l.entityType = 'Transaction' AND l.entityUid = t.uid
                        AND l.otherType = 'Account' AND l.isRemoved = 0
                      WHERE t.isRemoved = 0 AND l.otherUid = ?1), 0)
                  - coalesce((SELECT sum(t.fromAmount) FROM transfer t JOIN sync_link l ON l.entityType = 'Transfer'
                        AND l.entityUid = t.uid AND l.otherType = 'FromAccount' AND l.isRemoved = 0
                      WHERE t.isRemoved = 0 AND l.otherUid = ?1), 0)
                  + coalesce((SELECT sum(coalesce(t.toAmount, t.fromAmount)) FROM transfer t
                      JOIN sync_link l ON l.entityType = 'Transfer' AND l.entityUid = t.uid
                        AND l.otherType = 'ToAccount' AND l.isRemoved = 0
                      WHERE t.isRemoved = 0 AND l.otherUid = ?1), 0)""",
                uid,
            )
            if (value != db.count("SELECT value FROM account_balance WHERE uid = ?", uid)) fixed++
            db.execSQL(
                "INSERT OR REPLACE INTO account_balance (uid, value) VALUES (?, ?)",
                arrayOf<Any>(uid, value),
            )
        }
        return fixed
    }
}
