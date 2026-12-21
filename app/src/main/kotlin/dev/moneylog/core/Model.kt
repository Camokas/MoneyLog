package dev.moneylog.core

import java.time.LocalDate

enum class TxType(val db: String) {
    EXPENSE("Expense"),
    INCOME("Income");

    companion object {
        fun of(db: String?): TxType = if (db == INCOME.db) INCOME else EXPENSE
    }
}

/** All money is kept in minor units (1/100), exactly like the original database. */
typealias Minor = Long

data class Account(
    val uid: String,
    val title: String,
    val icon: String,
    val color: Int,
    val currency: String,
    val ignoreInBalance: Boolean,
    val isActive: Boolean,
    val removed: Boolean,
    val position: Int,
    val comment: String,
    val balance: Minor,
)

data class Category(
    val uid: String,
    val title: String,
    val type: TxType,
    val icon: String,
    val color: Int,
    val useCount: Int,
    val lastUse: String,
    val removed: Boolean,
    /** Monthly limit in the main currency, 0 = none. */
    val limit: Minor,
    val position: Int,
    /** Usual necessity of spending here; used for operations that were not rated. */
    val necessity: Int? = null,
    /** Left out of analytics (for example money that only passes through). */
    val excluded: Boolean = false,
)

data class Tag(
    val uid: String,
    val name: String,
    val useCount: Int,
    val lastUse: String,
    val removed: Boolean,
)

sealed interface Op {
    val uid: String
    val date: LocalDate
    /** ISO instant; orders operations of one day. */
    val created: String
    val comment: String
}

data class Tx(
    override val uid: String,
    val type: TxType,
    /** Amount in the main currency at the moment of the operation. */
    val amountMain: Minor,
    val realAmount: Minor?,
    val realCurrency: String?,
    val accountAmount: Minor?,
    val accountCurrency: String?,
    override val date: LocalDate,
    override val comment: String,
    override val created: String,
    val accountId: String?,
    val categoryId: String?,
    val tagIds: List<String> = emptyList(),
    val photoIds: List<String> = emptyList(),
    /** 0..10: how hard it would have been to avoid this expense. null = not rated. */
    val necessity: Int? = null,
) : Op {
    /** A manual correction of an account balance: it has no category. */
    val isAdjustment: Boolean get() = categoryId == null

    /** What changed on the account, in the account's currency. */
    val amountOnAccount: Minor get() = accountAmount ?: realAmount ?: amountMain
}

data class Transfer(
    override val uid: String,
    val fromAmount: Minor,
    val fromCurrency: String,
    /** Only set when the receiving account uses another currency. */
    val toAmount: Minor?,
    val toCurrency: String?,
    override val date: LocalDate,
    override val comment: String,
    override val created: String,
    val fromId: String?,
    val toId: String?,
) : Op {
    val received: Minor get() = toAmount ?: fromAmount
}

/**
 * Reminders live in the table imported files use for them. Regular payments are MoneyLog's own:
 * the layout such files use for them is not known, so nothing is guessed from it.
 */
enum class PlanKind { REMINDER, PAYMENT }

/** The period names as imported files store them. */
enum class Repeat(val db: String) {
    ONCE("Once"),
    DAY("Day"),
    WEEK("Week"),
    WEEK2("Week2"),
    WEEK4("Week4"),
    MONTH("Month"),
    MONTH2("Month2"),
    QUARTER("Quarter"),
    HALF_YEAR("HalfYear"),
    YEAR("Year"),
    /** An imported custom schedule. It is kept, but its dates are not worked out here. */
    CUSTOM("Custom");

    companion object {
        fun of(db: String?): Repeat = entries.firstOrNull { it.db.equals(db, ignoreCase = true) } ?: CUSTOM
    }
}

/** A reminder or a regular payment. The app never wakes up for these: they are shown when it is opened. */
data class Plan(
    val uid: String,
    val kind: PlanKind,
    val title: String,
    val text: String,
    val repeat: Repeat,
    val type: TxType?,
    val start: LocalDate,
    val end: LocalDate?,
    val amount: Minor,
    val automatic: Boolean,
    val enabled: Boolean,
    val removed: Boolean,
    val accountId: String? = null,
    val categoryId: String? = null,
    /** The last due date that has already been handled. */
    val handled: LocalDate? = null,
)

data class Rate(val from: String, val to: String, val value: Double)

/** Everything the user has, loaded in one piece. */
data class Ledger(
    val mainCurrency: String = "USD",
    val accounts: List<Account> = emptyList(),
    val categories: List<Category> = emptyList(),
    val tags: List<Tag> = emptyList(),
    /** Newest first. */
    val txs: List<Tx> = emptyList(),
    /** Newest first. */
    val transfers: List<Transfer> = emptyList(),
    val plans: List<Plan> = emptyList(),
    val rates: List<Rate> = emptyList(),
    /** Photo uid → file name. */
    val photos: Map<String, String> = emptyMap(),
    /** Settings kept with the data (`user` table). */
    val userSettings: Map<String, String> = emptyMap(),
    /** Overall monthly spending goal in the main currency, 0 = none. */
    val monthBudget: Minor = 0,
    /** The account shown on the home screen: "" = all, null = not chosen in MoneyLog. */
    val homeAccountChoice: String? = null,
    /** Regular payments of an imported file in a layout that is not understood. */
    val foreignPlans: Int = 0,
) {
    val accountById: Map<String, Account> = accounts.associateBy { it.uid }
    val categoryById: Map<String, Category> = categories.associateBy { it.uid }
    val tagById: Map<String, Tag> = tags.associateBy { it.uid }
    val txById: Map<String, Tx> by lazy { txs.associateBy { it.uid } }
    val transferById: Map<String, Transfer> by lazy { transfers.associateBy { it.uid } }

    val activeAccounts: List<Account> get() = accounts.filter { !it.removed }.sortedBy { it.position }

    fun categoriesOf(type: TxType): List<Category> =
        categories.filter { it.type == type && !it.removed }.sortedBy { it.position }

    /** How many units of [to] one unit of [from] is worth, or null when unknown. */
    fun rate(from: String, to: String): Double? {
        if (from == to) return 1.0
        rates.firstOrNull { it.from == from && it.to == to && it.value > 0 }?.let { return it.value }
        rates.firstOrNull { it.from == to && it.to == from && it.value > 0 }?.let { return 1.0 / it.value }
        if (from != mainCurrency && to != mainCurrency) {
            val a = rate(from, mainCurrency) ?: return null
            val b = rate(mainCurrency, to) ?: return null
            return a * b
        }
        return null
    }

    fun convert(amount: Minor, from: String, to: String): Minor? =
        rate(from, to)?.let { Math.round(amount * it) }

    /** Balance of all accounts that count, in the main currency. */
    fun totalBalance(): Minor = accounts
        .filter { !it.removed && !it.ignoreInBalance }
        .sumOf { convert(it.balance, it.currency, mainCurrency) ?: 0L }

    /** Currencies that have no exchange rate to the main one, so totals leave them out. */
    fun currenciesWithoutRate(): List<String> =
        activeAccounts.map { it.currency }.distinct().filter { rate(it, mainCurrency) == null }

    fun effectiveNecessity(tx: Tx): Int? =
        tx.necessity ?: tx.categoryId?.let { categoryById[it]?.necessity }

    val isEmpty: Boolean get() = txs.isEmpty() && transfers.isEmpty()

    /** Amounts are fixed in the main currency once anything but balance adjustments exists. */
    val mainCurrencyLocked: Boolean get() = txs.any { !it.isAdjustment } || transfers.isNotEmpty()
}
