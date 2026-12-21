package dev.moneylog.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.moneylog.core.Calc
import dev.moneylog.core.DueItem
import dev.moneylog.core.Ledger
import dev.moneylog.core.PeriodKind
import dev.moneylog.core.PlanKind
import dev.moneylog.core.Span
import dev.moneylog.core.Transfer
import dev.moneylog.core.Tx
import dev.moneylog.core.TxType
import dev.moneylog.core.tr
import java.time.LocalDate

enum class Tab(val mark: String, val label: String) {
    HOME("~", "home"),
    LOG("≡", "log"),
    PLOT("▟", "plot"),
    STAT("%", "stat"),
    CONFIG("#", "cfg"),
}

enum class SettingsPage { APPEARANCE, PERSONAL, ADVANCED, SECURITY, DATA, SYNC, RATES, UPDATES, ABOUT }

/** A screen shown above the tabs. */
sealed interface Screen {
    /** The operation editor; its content lives in [EditorDraft]. */
    data object Editor : Screen
    data object Accounts : Screen
    data class AccountEdit(val uid: String?) : Screen
    data class AccountView(val uid: String) : Screen
    data object Categories : Screen
    data class CategoryEdit(val uid: String?, val type: TxType) : Screen
    data class CategoryView(val uid: String) : Screen
    data object Tags : Screen
    data class Plans(val kind: PlanKind) : Screen
    data class PlanEdit(val uid: String?, val kind: PlanKind) : Screen
    data object Rate : Screen
    data class Settings(val page: SettingsPage) : Screen
    data class Photo(val name: String) : Screen

    val key: String get() = toString()
}

enum class DraftKind { EXPENSE, INCOME, TRANSFER }

/** Which number the keypad is typing into. */
enum class AmountField { AMOUNT, ON_ACCOUNT, IN_MAIN, RECEIVED }

/** The operation being entered or edited. */
class EditorDraft(
    kind: DraftKind,
    val uid: String? = null,
    date: LocalDate,
) {
    var kind by mutableStateOf(kind)
    var accountId by mutableStateOf<String?>(null)
    var toId by mutableStateOf<String?>(null)
    var categoryId by mutableStateOf<String?>(null)
    var amount by mutableStateOf("")
    /** null = the account's currency. */
    var currency by mutableStateOf<String?>(null)
    var onAccount by mutableStateOf("")
    var inMain by mutableStateOf("")
    var received by mutableStateOf("")
    var date by mutableStateOf(date)
    var comment by mutableStateOf("")
    var tagIds by mutableStateOf<List<String>>(emptyList())
    var photoIds by mutableStateOf<List<String>>(emptyList())
    var newPhotos by mutableStateOf<List<String>>(emptyList())
    var necessity by mutableStateOf<Int?>(null)
    var field by mutableStateOf(AmountField.AMOUNT)
    var keypad by mutableStateOf(uid == null)
    /** The due payment this entry settles. */
    var planUid: String? = null
    var planDate: LocalDate? = null

    /** A balance correction keeps having no category. */
    var adjustment: Boolean = false

    var original: String = ""

    val isNew: Boolean get() = uid == null

    fun fingerprint(): String =
        listOf(kind, accountId, toId, categoryId, amount, currency, onAccount, inMain, received, date, comment, tagIds, photoIds, newPhotos, necessity)
            .joinToString("|")

    val changed: Boolean get() = fingerprint() != original

    /** Plain strings, so the draft survives the system closing the app while the camera is open. */
    fun save(): HashMap<String, String> = hashMapOf(
        "kind" to kind.name, "uid" to uid.orEmpty(), "date" to date.toString(), "account" to accountId.orEmpty(),
        "to" to toId.orEmpty(), "category" to categoryId.orEmpty(), "amount" to amount, "currency" to currency.orEmpty(),
        "onAccount" to onAccount, "inMain" to inMain, "received" to received, "comment" to comment,
        "tags" to tagIds.joinToString(","), "photos" to photoIds.joinToString(","),
        "newPhotos" to newPhotos.joinToString(","), "necessity" to necessity?.toString().orEmpty(),
        "plan" to planUid.orEmpty(), "planDate" to planDate?.toString().orEmpty(), "adjustment" to adjustment.toString(),
    )

    companion object {
        fun load(map: Map<String, String>): EditorDraft? {
            fun text(key: String) = map[key].orEmpty().ifEmpty { null }
            val kind = DraftKind.entries.firstOrNull { it.name == map["kind"] } ?: return null
            val date = text("date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
            return EditorDraft(kind, text("uid"), date).apply {
                accountId = text("account")
                toId = text("to")
                categoryId = text("category")
                amount = map["amount"].orEmpty()
                currency = text("currency")
                onAccount = map["onAccount"].orEmpty()
                inMain = map["inMain"].orEmpty()
                received = map["received"].orEmpty()
                comment = map["comment"].orEmpty()
                tagIds = text("tags")?.split(",") ?: emptyList()
                photoIds = text("photos")?.split(",") ?: emptyList()
                newPhotos = text("newPhotos")?.split(",") ?: emptyList()
                necessity = text("necessity")?.toIntOrNull()
                planUid = text("plan")
                planDate = text("planDate")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                adjustment = map["adjustment"] == "true"
            }
        }

        fun of(tx: Tx, ledger: Ledger): EditorDraft =
            EditorDraft(if (tx.type == TxType.INCOME) DraftKind.INCOME else DraftKind.EXPENSE, tx.uid, tx.date).apply {
                accountId = tx.accountId
                categoryId = tx.categoryId
                adjustment = tx.isAdjustment
                val accountCurrency = ledger.accountById[tx.accountId]?.currency ?: ledger.mainCurrency
                val typed = tx.realAmount ?: tx.amountOnAccount
                val typedCurrency = tx.realCurrency ?: accountCurrency
                amount = Calc.textOf(typed)
                currency = typedCurrency.takeIf { it != accountCurrency }
                if (typedCurrency != accountCurrency) onAccount = Calc.textOf(tx.amountOnAccount)
                if (typedCurrency != ledger.mainCurrency && accountCurrency != ledger.mainCurrency) {
                    inMain = Calc.textOf(tx.amountMain)
                }
                comment = tx.comment
                tagIds = tx.tagIds
                photoIds = tx.photoIds
                necessity = tx.necessity
            }

        fun of(transfer: Transfer): EditorDraft =
            EditorDraft(DraftKind.TRANSFER, transfer.uid, transfer.date).apply {
                accountId = transfer.fromId
                toId = transfer.toId
                amount = Calc.textOf(transfer.fromAmount)
                received = transfer.toAmount?.let { Calc.textOf(it) }.orEmpty()
                comment = transfer.comment
            }

        fun due(item: DueItem, today: LocalDate): EditorDraft {
            val plan = item.plan
            return EditorDraft(if (plan.type == TxType.INCOME) DraftKind.INCOME else DraftKind.EXPENSE, null, minOf(item.date, today)).apply {
                accountId = plan.accountId
                categoryId = plan.categoryId
                amount = Calc.textOf(plan.amount)
                comment = if (plan.kind == PlanKind.PAYMENT) plan.title else ""
                planUid = plan.uid
                planDate = item.date
            }
        }
    }
}

enum class LogKind { ALL, EXPENSE, INCOME, TRANSFER, ADJUSTMENT;
    val label: String
        get() = when (this) {
            ALL -> tr("все", "all")
            EXPENSE -> tr("расход", "expense")
            INCOME -> tr("доход", "income")
            TRANSFER -> tr("перевод", "transfer")
            ADJUSTMENT -> tr("коррекции", "fixes")
        }
}

enum class LogSort { DATE, AMOUNT }

data class LogFilter(
    val text: String = "",
    val kind: LogKind = LogKind.ALL,
    val accounts: Set<String> = emptySet(),
    val categories: Set<String> = emptySet(),
    val tags: Set<String> = emptySet(),
    val periodKind: PeriodKind = PeriodKind.ALL,
    val anchor: LocalDate? = null,
    val custom: Span? = null,
    val minAmount: String = "",
    val maxAmount: String = "",
    /** Necessity range; null = any, -1..-1 = only unrated. */
    val necessity: IntRange? = null,
    val onlyWithPhoto: Boolean = false,
    val sort: LogSort = LogSort.DATE,
) {
    /** How many filters beyond the visible ones are on. */
    val extra: Int
        get() = listOf(
            accounts.isNotEmpty(), categories.isNotEmpty(), tags.isNotEmpty(), periodKind != PeriodKind.ALL,
            minAmount.isNotBlank() || maxAmount.isNotBlank(), necessity != null, onlyWithPhoto, sort != LogSort.DATE,
        ).count { it }
}
