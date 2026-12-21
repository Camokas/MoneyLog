package dev.moneylog.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.moneylog.MainViewModel
import dev.moneylog.core.Calc
import dev.moneylog.core.Category
import dev.moneylog.core.Dates
import dev.moneylog.core.Due
import dev.moneylog.core.Ledger
import dev.moneylog.core.Money
import dev.moneylog.core.Necessity
import dev.moneylog.core.Op
import dev.moneylog.core.PlanKind
import dev.moneylog.core.Repeat
import dev.moneylog.core.Scope
import dev.moneylog.core.Span
import dev.moneylog.core.Stats
import dev.moneylog.core.Tx
import dev.moneylog.core.TxType
import dev.moneylog.core.categoryName
import dev.moneylog.core.name
import dev.moneylog.core.opsCount
import dev.moneylog.core.tr
import dev.moneylog.data.AccountInput
import dev.moneylog.data.CategoryInput
import dev.moneylog.data.PlanInput
import dev.moneylog.ui.charts.BarChart
import dev.moneylog.ui.charts.BarGroup
import dev.moneylog.ui.charts.Line
import dev.moneylog.ui.charts.LineChart
import dev.moneylog.ui.charts.Segment
import dev.moneylog.ui.charts.rememberSelection
import dev.moneylog.ui.kit.BlockBar
import dev.moneylog.ui.kit.ButtonKind
import dev.moneylog.ui.kit.CalendarDialog
import dev.moneylog.ui.kit.CheckLine
import dev.moneylog.ui.kit.ChipRow
import dev.moneylog.ui.kit.ChoiceDialog
import dev.moneylog.ui.kit.TextDialog
import dev.moneylog.ui.kit.ConfirmDialog
import dev.moneylog.ui.kit.IconTile
import dev.moneylog.ui.kit.MenuLine
import dev.moneylog.ui.kit.Panel
import dev.moneylog.ui.kit.PanelShape
import dev.moneylog.ui.kit.PixelIcon
import dev.moneylog.ui.kit.PixelIcons
import dev.moneylog.ui.kit.RatingBar
import dev.moneylog.ui.kit.StatLine
import dev.moneylog.ui.kit.TText
import dev.moneylog.ui.kit.Term
import dev.moneylog.ui.kit.TermButton
import dev.moneylog.ui.kit.TermField
import java.time.LocalDate
import java.time.YearMonth

/** The colours offered for tiles; imported ledgers may carry others. */
private val PALETTE = listOf(
    0xFFB0404A, 0xFFEC6A5A, 0xFFD0362C, 0xFFE6457A, 0xFFD774A1, 0xFFAA52D8, 0xFF8E3DB8, 0xFFA583D6,
    0xFF8089F5, 0xFF3B74F5, 0xFF6C9BF8, 0xFF72B2E1, 0xFF6595B8, 0xFF3D8C97, 0xFF245A58, 0xFF4F8B8C,
    0xFF72C96E, 0xFF9BC93E, 0xFFBADD5C, 0xFFEDC946, 0xFFEAB540, 0xFFEF9F38, 0xFFFB7A63, 0xFF8A6A50,
    0xFF55455C, 0xFF616161, 0xFF8D8D8D, 0xFFA8A8BF, 0xFF242424,
).map { it.toInt() }

private fun inputColor(color: Int) = color or 0xFF000000.toInt()

@Composable
private fun Appearance(
    icon: String,
    color: Int,
    round: Boolean,
    title: String,
    onIcon: (String) -> Unit,
    onColor: (Int) -> Unit,
) {
    val c = Term.colors
    var allIcons by rememberSaveable { mutableStateOf(false) }
    Panel(tr("значок и цвет", "icon and colour")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(icon, color, size = 52.dp, round = round, title = title)
            TermButton(
                if (allIcons) tr("▲ значки", "▲ icons") else tr("▼ все значки", "▼ all icons"),
                { allIcons = !allIcons }, Modifier.padding(start = 12.dp).weight(1f).testTag("icons"),
            )
        }
        val shown = if (allIcons) PixelIcons.names else (listOf(icon).filter { PixelIcons.has(it) } + PixelIcons.names).distinct().take(12)
        FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            shown.forEach { name ->
                val chosen = name == icon
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(PanelShape)
                        .background(if (chosen) c.accent.copy(alpha = 0.18f) else c.raised)
                        .border(1.dp, if (chosen) c.accent else c.border, PanelShape)
                        .semantics {
                            contentDescription = name
                            selected = chosen
                        }
                        .clickable { onIcon(name) },
                    contentAlignment = Alignment.Center,
                ) { PixelIcon(name, if (chosen) c.accent else c.text) }
            }
        }
        FlowRow(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            (PALETTE + listOf(inputColor(color))).distinct().forEach { option ->
                val chosen = option == inputColor(color)
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color(option))
                        .border(if (chosen) 3.dp else 1.dp, if (chosen) c.text else c.border, CircleShape)
                        .semantics {
                            contentDescription = tr("цвет", "colour")
                            selected = chosen
                        }
                        .clickable { onColor(option) },
                )
            }
        }
    }
}

/** Up and down buttons: reliable reordering without dragging. */
@Composable
private fun Arrows(index: Int, size: Int, onMove: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TermButton("↑", { onMove(-1) }, enabled = index > 0)
        TermButton("↓", { onMove(1) }, enabled = index < size - 1)
    }
}

private fun <T> List<T>.moved(index: Int, step: Int): List<T> {
    val target = (index + step).coerceIn(0, size - 1)
    return toMutableList().also {
        val item = it.removeAt(index)
        it.add(target, item)
    }
}

// ---- accounts ----------------------------------------------------------------------------

@Composable
fun AccountsScreen(vm: MainViewModel, ledger: Ledger) {
    val c = Term.colors
    val accounts = ledger.activeAccounts
    var ordering by rememberSaveable { mutableStateOf(false) }
    ScreenList(
        "moneylog accounts", onBack = vm::back,
        bottom = {
            TermButton(tr("+ новый счёт", "+ new account"), { vm.open(Screen.AccountEdit(null)) }, Modifier.fillMaxWidth().testTag("new-account"), kind = ButtonKind.PRIMARY)
        },
    ) {
        item {
            Panel(tr("всего", "total")) {
                StatLine(tr("в общем балансе", "in total balance"), Money.format(ledger.totalBalance(), ledger.mainCurrency), valueColor = c.accent)
                val all = accounts.sumOf { ledger.convert(it.balance, it.currency, ledger.mainCurrency) ?: 0 }
                StatLine(tr("вообще всех денег", "all money"), Money.format(all, ledger.mainCurrency))
            }
        }
        item {
            Panel(tr("счета", "accounts"), trailing = "${accounts.size}") {
                accounts.forEachIndexed { i, account ->
                    Row(
                        Modifier.fillMaxWidth().clip(PanelShape)
                            .clickable { vm.open(Screen.AccountView(account.uid)) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AccountTile(account, 38.dp)
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            TText(account.name, size = 14.sp, maxLines = 1)
                            TText(
                                Money.format(account.balance, account.currency) + if (account.ignoreInBalance) tr(" · вне общего", " · excluded") else "",
                                color = c.dim, size = 12.sp, maxLines = 1,
                            )
                        }
                        if (ordering) {
                            Arrows(i, accounts.size) { step ->
                                val order = accounts.moved(i, step).map { it.uid }
                                vm.change { order("account", order) }
                            }
                        } else {
                            TText(">", color = c.faint)
                        }
                    }
                }
                if (accounts.size > 1) {
                    TermButton(if (ordering) tr("готово", "done") else tr("изменить порядок", "reorder"), { ordering = !ordering }, Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            }
        }
    }
}

@Composable
fun AccountEditScreen(vm: MainViewModel, ledger: Ledger, uid: String?) {
    val c = Term.colors
    val account = uid?.let { ledger.accountById[it] }
    var title by rememberSaveable { mutableStateOf(account?.name ?: "") }
    var icon by rememberSaveable { mutableStateOf(account?.icon ?: "wallet") }
    var color by rememberSaveable { mutableStateOf(account?.color ?: PALETTE[9]) }
    var currency by rememberSaveable { mutableStateOf(account?.currency ?: ledger.mainCurrency) }
    var excluded by rememberSaveable { mutableStateOf(account?.ignoreInBalance ?: false) }
    var comment by rememberSaveable { mutableStateOf(account?.comment ?: "") }
    val start = account?.let { Money.number(it.balance).replace(" ", "").replace(" ", "").replace('−', '-') }
        ?.let { if (dev.moneylog.core.Lang.current == dev.moneylog.core.Language.EN) it.replace(",", "") else it } ?: ""
    var balance by rememberSaveable { mutableStateOf(start) }
    var pickCurrency by rememberSaveable { mutableStateOf(false) }
    var remove by rememberSaveable { mutableStateOf(false) }
    val used = remember(ledger, uid) {
        uid != null && (ledger.txs.any { it.accountId == uid } || ledger.transfers.any { it.fromId == uid || it.toId == uid })
    }

    var askRate by rememberSaveable { mutableStateOf(false) }

    fun store(rate: Double?) {
        val value = if (balance.isBlank()) null else Money.parse(balance)
        // A built-in account keeps its empty title, so its name follows the language.
        val stored = if (account != null && account.title.isEmpty() && title == account.name) "" else title.trim()
        val changed = value?.takeIf { account == null || balance != start }
        val today = vm.today.value
        val main = ledger.mainCurrency
        vm.change(after = { vm.back() }) {
            if (rate != null) setRate(currency, main, rate)
            saveAccount(AccountInput(uid, stored, icon, color, currency, excluded, comment.trim(), changed), today)
        }
    }

    fun save() {
        val value = if (balance.isBlank()) null else Money.parse(balance)
        // A built-in account keeps its empty title, so its name follows the language.
        val stored = if (account != null && account.title.isEmpty() && title == account.name) "" else title.trim()
        when {
            stored.isEmpty() && account?.title != "" -> vm.toast.value = dev.moneylog.Toast(tr("введите название", "enter a name"), error = true)
            balance.isNotBlank() && value == null -> vm.toast.value = dev.moneylog.Toast(tr("баланс не число", "balance is not a number"), error = true)
            // Without a rate to the main currency the account would not count anywhere.
            (account == null || (balance != start && value != null)) && currency != ledger.mainCurrency &&
                ledger.rate(currency, ledger.mainCurrency) == null -> askRate = true
            else -> store(null)
        }
    }

    ScreenList(
        "moneylog account " + if (uid == null) "add" else "edit", onBack = vm::back,
        bottom = { TermButton(tr("сохранить ✓", "save ✓"), ::save, Modifier.fillMaxWidth().testTag("save"), kind = ButtonKind.PRIMARY) },
    ) {
        item {
            Panel(tr("название", "name")) {
                TermField(title, { title = it }, hint = tr("например, карта", "e.g. card"), modifier = Modifier.testTag("name"), maxLength = 40)
            }
        }
        item {
            Panel(tr("баланс", "balance")) {
                TermField(balance, { balance = it }, hint = "0", number = true, prefix = Money.symbol(currency), modifier = Modifier.testTag("balance"))
                TText(
                    tr("изменение баланса записывается как корректировка", "a change is recorded as an adjustment"),
                    color = c.faint, size = 11.sp, modifier = Modifier.padding(top = 4.dp),
                )
                MenuLine(
                    tr("валюта", "currency"),
                    { if (!used) pickCurrency = true },
                    value = currency,
                    hint = if (used) tr("не меняется: есть операции", "fixed: has operations") else null,
                )
                CheckLine(tr("не учитывать в общем балансе", "leave out of the total"), excluded, { excluded = it }, hint = tr("для депозитов и накоплений", "for deposits and savings"))
            }
        }
        item { Appearance(icon, color, true, title, { icon = it }, { color = it }) }
        item { Panel(tr("заметка", "note")) { TermField(comment, { comment = it }, singleLine = false, maxLength = 200) } }
        if (account != null && ledger.activeAccounts.size > 1) {
            item { TermButton(tr("удалить счёт", "delete account"), { remove = true }, Modifier.fillMaxWidth(), kind = ButtonKind.DANGER) }
        }
    }
    if (askRate) {
        TextDialog(
            "1 $currency = ? ${ledger.mainCurrency}", "",
            { text ->
                val rate = text.replace(',', '.').replace(" ", "").toDoubleOrNull()
                if (rate != null && rate > 0 && rate.isFinite()) {
                    askRate = false
                    store(rate)
                } else {
                    vm.toast.value = dev.moneylog.Toast(tr("[err] нужен курс больше нуля", "[err] the rate must be positive"), error = true)
                }
            },
            { askRate = false },
            number = true,
            message = tr(
                "Основная валюта — ${ledger.mainCurrency}, а у счёта ${currency}. Укажите курс: по нему считаются общий баланс и итоги. Его можно изменить в «курсах валют».",
                "The main currency is ${ledger.mainCurrency}, the account's is ${currency}. Enter the rate: totals use it. You can change it under exchange rates.",
            ),
        )
    }
    if (pickCurrency) {
        ChoiceDialog(tr("валюта", "currency"), (listOf(ledger.mainCurrency) + Money.CODES).distinct(), currency, { it }, { currency = it }, { pickCurrency = false })
    }
    if (remove && account != null) {
        ConfirmDialog(
            "rm", tr(
                "Удалить счёт «${account.name}»? Его операции останутся в истории и статистике.",
                "Delete “${account.name}”? Its operations stay in history and statistics.",
            ),
            tr("удалить", "delete"),
            {
                remove = false
                vm.change(after = {
                    if (vm.homeAccount == account.uid) vm.homeAccount = null
                    if (vm.plotAccount == account.uid) vm.plotAccount = null
                    vm.stack.removeAll { it is Screen.AccountView || it is Screen.AccountEdit }
                    vm.toast.value = dev.moneylog.Toast(
                        tr("[ok] счёт удалён", "[ok] account deleted"),
                        undo = { vm.change { removeAccount(account.uid, false) } },
                    )
                }) { removeAccount(account.uid) }
            },
            { remove = false }, danger = true,
        )
    }
}

@Composable
fun AccountViewScreen(vm: MainViewModel, ledger: Ledger, today: LocalDate, uid: String) {
    val c = Term.colors
    val account = ledger.accountById[uid] ?: return
    val span = remember(today) { Span(today.minusDays(89), today) }
    val values = remember(ledger, uid, today) { Stats.balanceHistory(ledger, span, today, uid) }
    val (selected, select) = rememberSelection(uid)
    val month = remember(ledger, uid, today) { Stats.totals(ledger, Span(today.withDayOfMonth(1), today), Scope(uid, true)) }
    val shares = remember(ledger, uid, today) { Stats.byCategory(ledger, span, TxType.EXPENSE, Scope(uid, true)) }
    val recent = remember(ledger, uid) {
        val ops: List<Op> = ledger.txs.filter { it.accountId == uid }.take(10) +
            ledger.transfers.filter { it.fromId == uid || it.toId == uid }.take(10)
        ops.sortedWith(compareByDescending<Op> { it.date }.thenByDescending { it.created }).take(10)
    }
    ScreenList(
        "moneylog account", onBack = vm::back,
        bottom = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TermButton(tr("изменить", "edit"), { vm.open(Screen.AccountEdit(uid)) }, Modifier.weight(1f))
                TermButton(tr("все операции", "all entries"), { vm.showLog(LogFilter(accounts = setOf(uid))) }, Modifier.weight(1f))
            }
        },
    ) {
        item {
            Panel(account.name, trailing = account.currency) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AccountTile(account, 40.dp)
                    TText(Money.format(account.balance, account.currency), size = 22.sp, bold = true, modifier = Modifier.padding(start = 12.dp))
                }
                if (account.comment.isNotBlank()) TText(account.comment, color = c.dim, size = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(8.dp))
                StatLine(tr("в этом месяце пришло", "in this month"), Money.format(month.income, ledger.mainCurrency, cents = false), valueColor = c.income)
                StatLine(tr("в этом месяце потрачено", "spent this month"), Money.format(month.expense, ledger.mainCurrency, cents = false), valueColor = c.expense)
            }
        }
        item {
            Panel(tr("баланс за 90 дней", "balance, 90 days")) {
                LineChart(
                    listOf(Line(values, c.accent, filled = true)), values.size,
                    { Dates.short(span.from.plusDays(it.toLong()), today) }, selected, select, description = "account-balance",
                )
                val i = selected ?: values.lastIndex
                TText(Dates.long(span.from.plusDays(i.toLong())) + ": " + Money.format(values[i], account.currency), size = 12.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
        if (shares.isNotEmpty()) {
            item {
                Panel(tr("на что уходит, 90 дней", "where it goes, 90 days")) {
                    shares.take(6).forEach { share ->
                        CategoryShareRow(ledger, share, percent = false) {
                            vm.showLog(LogFilter(accounts = setOf(uid), categories = setOf(share.categoryId)))
                        }
                    }
                }
            }
        }
        item {
            Panel(tr("последние операции", "latest")) {
                if (recent.isEmpty()) TText(tr("пока нет", "none yet"), color = c.faint, size = 12.sp)
                recent.forEach { op ->
                    TText(Dates.short(op.date, today), color = c.faint, size = 10.sp)
                    OperationRow(op, ledger, compact = true) { vm.edit(op) }
                }
            }
        }
    }
}

// ---- categories --------------------------------------------------------------------------

@Composable
fun CategoriesScreen(vm: MainViewModel, ledger: Ledger, today: LocalDate) {
    val c = Term.colors
    var income by rememberSaveable { mutableStateOf(false) }
    var ordering by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    val type = if (income) TxType.INCOME else TxType.EXPENSE
    val all = ledger.categoriesOf(type)
    val shown = if (search.isBlank() || ordering) all else all.filter { it.name.contains(search.trim(), true) }
    val month = remember(ledger, today, type) {
        Stats.byCategory(ledger, Span(today.withDayOfMonth(1), today), type, Scope(includeExcluded = true)).associate { it.categoryId to it.amount }
    }
    ScreenList(
        "moneylog categories", onBack = vm::back,
        bottom = {
            TermButton(tr("+ новая категория", "+ new category"), { vm.open(Screen.CategoryEdit(null, type)) }, Modifier.fillMaxWidth().testTag("new-category"), kind = ButtonKind.PRIMARY)
        },
    ) {
        item(key = "controls") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChipRow(listOf(false, true), income, { if (it) tr("доходы", "income") else tr("расходы", "expense") }, { income = it })
                if (!ordering) TermField(search, { search = it }, hint = tr("поиск", "search"))
                TermButton(if (ordering) tr("готово", "done") else tr("изменить порядок", "reorder"), {
                    ordering = !ordering
                    search = ""
                }, Modifier.fillMaxWidth())
            }
        }
        items(shown.size, key = { shown[it].uid }) { i ->
            val category = shown[i]
            val spent = month[category.uid] ?: 0
            Row(
                Modifier.fillMaxWidth().clip(PanelShape)
                    .clickable { vm.open(Screen.CategoryView(category.uid)) }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CategoryTile(category, 40.dp)
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    TText(category.name, size = 14.sp, maxLines = 1)
                    val info = buildList {
                        add(tr("за месяц ", "month ") + Money.format(spent, ledger.mainCurrency, cents = false))
                        category.necessity?.let { add(tr("нужность ", "need ") + it) }
                        if (category.excluded) add(tr("не считается", "ignored"))
                    }.joinToString(" · ")
                    TText(info, color = c.faint, size = 11.sp, maxLines = 1)
                    if (category.limit > 0 && !income) {
                        BlockBar(
                            spent.toFloat() / category.limit, Modifier.fillMaxWidth().padding(top = 3.dp),
                            color = if (spent > category.limit) c.err else if (spent > category.limit * 8 / 10) c.warn else c.ok,
                            height = 6.dp, cell = 5.dp,
                        )
                        TText("${Money.short(spent)} / ${Money.short(category.limit)}", color = c.faint, size = 10.sp)
                    }
                }
                if (ordering) {
                    Arrows(i, shown.size) { step ->
                        // Both kinds share one position sequence, across the whole list.
                        val moved = all.moved(i, step)
                        val other = ledger.categoriesOf(if (income) TxType.EXPENSE else TxType.INCOME)
                        val order = (if (income) other + moved else moved + other).map { it.uid }
                        vm.change { order("category", order) }
                    }
                } else {
                    TText(">", color = c.faint)
                }
            }
        }
    }
}

@Composable
fun CategoryViewScreen(vm: MainViewModel, ledger: Ledger, today: LocalDate, uid: String) {
    val c = Term.colors
    val category = ledger.categoryById[uid] ?: return
    val income = category.type == TxType.INCOME
    val months = remember(ledger, uid, today) { Stats.monthly(ledger, YearMonth.from(today), 12, uid, category.type, Scope(includeExcluded = true)) }
    val (selected, select) = rememberSelection(uid)
    val ops = remember(ledger, uid) { ledger.txs.filter { it.categoryId == uid } }
    val year = remember(ops, today) { ops.filter { it.date > today.minusDays(365) } }
    ScreenList(
        "moneylog category", onBack = vm::back,
        bottom = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TermButton(tr("изменить", "edit"), { vm.open(Screen.CategoryEdit(uid, category.type)) }, Modifier.weight(1f).testTag("edit-category"))
                TermButton(
                    tr("+ операция", "+ entry"),
                    { vm.newOperation(if (income) DraftKind.INCOME else DraftKind.EXPENSE, categoryId = uid) },
                    Modifier.weight(1f), kind = ButtonKind.PRIMARY,
                )
            }
        },
    ) {
        item {
            Panel(category.name, trailing = if (income) tr("доход", "income") else tr("расход", "expense")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CategoryTile(category, 44.dp)
                    Column(Modifier.padding(start = 12.dp)) {
                        TText(Money.format(months.last().second, ledger.mainCurrency), size = 20.sp, bold = true)
                        TText(tr("в этом месяце", "this month"), color = c.faint, size = 11.sp)
                    }
                }
                if (category.limit > 0) {
                    val spent = months.last().second
                    Spacer(Modifier.height(8.dp))
                    BlockBar(
                        spent.toFloat() / category.limit, Modifier.fillMaxWidth(),
                        color = if (spent > category.limit) c.err else c.ok,
                        mark = today.dayOfMonth.toFloat() / today.lengthOfMonth(),
                    )
                    TText(
                        tr("лимит ", "limit ") + Money.format(category.limit, ledger.mainCurrency, cents = false) + " · " +
                            if (spent > category.limit) tr("превышен на ", "over by ") + Money.short(spent - category.limit)
                            else tr("осталось ", "left ") + Money.short(category.limit - spent),
                        color = c.dim, size = 11.sp, modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                StatLine(tr("за 12 месяцев", "12 months"), Money.format(year.sumOf { it.amountMain }, ledger.mainCurrency, cents = false), hint = "×${year.size}")
                if (year.isNotEmpty()) StatLine(tr("обычная сумма", "typical amount"), Money.format(Stats.median(year.map { it.amountMain }), ledger.mainCurrency, cents = false))
                if (!income) StatLine(tr("обычная необходимость", "usual necessity"), category.necessity?.let { "$it/10" } ?: tr("не задана", "not set"))
            }
        }
        item {
            Panel(tr("по месяцам", "by month")) {
                BarChart(
                    months.map { (m, v) -> BarGroup(Dates.monthShort(m.monthValue), listOf(Segment(v, if (category.limit in 1 until v) c.err else c.accent))) },
                    selected, select, description = "category-view", height = 130.dp,
                )
                val (m, v) = months[selected ?: months.lastIndex]
                TText(Dates.month(m) + ": " + Money.format(v, ledger.mainCurrency), size = 12.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
        item {
            Panel(tr("последние операции", "latest"), trailing = opsCount(ops.size)) {
                if (ops.isEmpty()) TText(tr("пока нет", "none yet"), color = c.faint, size = 12.sp)
                ops.take(15).forEach { op ->
                    TText(Dates.short(op.date, today), color = c.faint, size = 10.sp)
                    OperationRow(op, ledger, compact = true) { vm.edit(op) }
                }
                if (ops.size > 15) TermButton(tr("показать все", "show all"), { vm.showLog(LogFilter(categories = setOf(uid))) }, Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
    }
}

@Composable
fun CategoryEditScreen(vm: MainViewModel, ledger: Ledger, uid: String?, type: TxType) {
    val c = Term.colors
    val category = uid?.let { ledger.categoryById[it] }
    val kind = category?.type ?: type
    var title by rememberSaveable { mutableStateOf(category?.name ?: "") }
    var icon by rememberSaveable { mutableStateOf(category?.icon ?: "other") }
    var color by rememberSaveable { mutableStateOf(category?.color ?: PALETTE[16]) }
    var limit by rememberSaveable { mutableStateOf(category?.limit?.takeIf { it > 0 }?.let { Calc.textOf(it) } ?: "") }
    var necessity by rememberSaveable { mutableStateOf(category?.necessity) }
    var excluded by rememberSaveable { mutableStateOf(category?.excluded ?: false) }
    var removing by rememberSaveable { mutableStateOf(false) }
    var moving by rememberSaveable { mutableStateOf(false) }
    val count = remember(ledger, uid) { ledger.txs.count { it.categoryId == uid && uid != null } }

    fun save() {
        val stored = if (category != null && category.title.isEmpty() && title == category.name) "" else title.trim()
        val value = if (limit.isBlank()) 0L else Money.parse(limit)
        when {
            stored.isEmpty() && category?.title != "" -> vm.toast.value = dev.moneylog.Toast(tr("введите название", "enter a name"), error = true)
            value == null || value < 0 -> vm.toast.value = dev.moneylog.Toast(tr("лимит не число", "limit is not a number"), error = true)
            else -> vm.change(after = { newUid ->
                vm.back()
                // Created from the entry screen: choose it there right away.
                val draft = vm.draft
                if (uid == null && draft != null && (draft.kind == DraftKind.INCOME) == (kind == TxType.INCOME)) draft.categoryId = newUid
            }) { saveCategory(CategoryInput(uid, stored, kind, icon, color, value, necessity, excluded)) }
        }
    }

    ScreenList(
        "moneylog category " + if (uid == null) "add" else "edit", onBack = vm::back,
        bottom = { TermButton(tr("сохранить ✓", "save ✓"), ::save, Modifier.fillMaxWidth().testTag("save"), kind = ButtonKind.PRIMARY) },
    ) {
        item {
            Panel(tr("название", "name"), trailing = if (kind == TxType.INCOME) tr("доход", "income") else tr("расход", "expense")) {
                TermField(title, { title = it }, hint = tr("например, кофе", "e.g. coffee"), modifier = Modifier.testTag("name"), maxLength = 40)
            }
        }
        if (kind == TxType.EXPENSE) {
            item {
                Panel(tr("лимит на месяц", "monthly limit")) {
                    TermField(limit, { limit = it }, hint = tr("без лимита", "no limit"), number = true, prefix = Money.symbol(ledger.mainCurrency), modifier = Modifier.testTag("limit"))
                }
            }
            item {
                Panel(tr("обычная необходимость", "usual necessity"), trailing = necessity?.let { "$it/10" }) {
                    TText(tr("Применяется к тратам без своей оценки.", "Used for entries without their own score."), color = c.dim, size = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    RatingBar(necessity, { necessity = it }, "category-necessity")
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                        TText(necessity?.let { "> " + Necessity.word(it) } ?: tr("не задана", "not set"), color = c.faint, size = 12.sp, modifier = Modifier.weight(1f))
                        if (necessity != null) TermButton(tr("сброс", "clear"), { necessity = null }, size = 12.sp)
                    }
                }
            }
        }
        item {
            CheckLine(
                tr("не учитывать в аналитике", "leave out of analytics"), excluded, { excluded = it },
                hint = tr("возвраты, транзитные деньги и т. п.", "refunds, pass-through money etc."),
            )
        }
        item { Appearance(icon, color, false, title, { icon = it }, { color = it }) }
        if (category != null) {
            item { TermButton(tr("удалить категорию", "delete category"), { removing = true }, Modifier.fillMaxWidth(), kind = ButtonKind.DANGER) }
        }
    }

    fun finishRemoval(target: String?) {
        vm.change(after = {
            vm.stack.removeAll { it is Screen.CategoryView || it is Screen.CategoryEdit }
        }) { removeCategory(uid!!, target) }
    }
    if (removing && category != null) {
        ChoiceDialog(
            tr("удалить «${category.name}»", "delete “${category.name}”"),
            if (count > 0) listOf(0, 1) else listOf(0),
            null,
            {
                if (it == 0) {
                    if (count > 0) tr("удалить, операции оставить как есть", "delete, keep entries as they are") else tr("да, удалить", "yes, delete")
                } else {
                    tr("перенести ${opsCount(count)} в другую и удалить", "move ${opsCount(count)} elsewhere, then delete")
                }
            },
            { if (it == 0) finishRemoval(null) else moving = true },
            { removing = false },
        )
    }
    if (moving && category != null) {
        ChoiceDialog(
            tr("куда перенести", "move to"),
            ledger.categoriesOf(kind).filter { it.uid != uid }.map { it.uid },
            null, { ledger.categoryName(it) }, { finishRemoval(it) }, { moving = false },
        )
    }
}

// ---- tags --------------------------------------------------------------------------------

@Composable
fun TagsScreen(vm: MainViewModel, ledger: Ledger) {
    val c = Term.colors
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    val tags = ledger.tags.filter { !it.removed }.sortedByDescending { it.useCount }
    val sums = remember(ledger) {
        Stats.byTag(ledger, Span.EVERYTHING, TxType.EXPENSE, Scope(includeExcluded = true)).toMap()
    }
    ScreenList(
        "moneylog tags", onBack = vm::back,
        bottom = { TermButton(tr("+ новый тег", "+ new tag"), { editing = "" }, Modifier.fillMaxWidth().testTag("new-tag"), kind = ButtonKind.PRIMARY) },
    ) {
        if (tags.isEmpty()) item { Empty(tr("тегов нет", "no tags")) }
        items(tags.size, key = { tags[it].uid }) { i ->
            val tag = tags[i]
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    Modifier.weight(1f).clip(PanelShape).clickable { vm.showLog(LogFilter(tags = setOf(tag.uid))) }.padding(vertical = 6.dp),
                ) {
                    TText("#${tag.name}", size = 14.sp, maxLines = 1)
                    TText(tr("расходы: ", "spent: ") + Money.format(sums[tag.uid] ?: 0, ledger.mainCurrency, cents = false), color = c.faint, size = 11.sp)
                }
                TermButton(tr("имя", "rename"), { editing = tag.uid }, size = 12.sp)
                Spacer(Modifier.width(6.dp))
                TermButton("x", { removing = tag.uid }, kind = ButtonKind.DANGER, size = 12.sp)
            }
        }
    }
    editing?.let { id ->
        dev.moneylog.ui.kit.TextDialog(
            if (id.isEmpty()) tr("новый тег", "new tag") else tr("переименовать", "rename"),
            ledger.tagById[id]?.name.orEmpty(),
            { name ->
                editing = null
                if (name.isNotBlank()) vm.change { saveTag(id.ifEmpty { null }, name) }
            },
            { editing = null },
        )
    }
    removing?.let { id ->
        ConfirmDialog(
            "rm", tr("Удалить тег «${ledger.tagById[id]?.name}»? Операции останутся.", "Delete tag “${ledger.tagById[id]?.name}”? Entries stay."),
            tr("удалить", "delete"),
            {
                removing = null
                vm.change { removeTag(id) }
            },
            { removing = null }, danger = true,
        )
    }
}

// ---- reminders and regular payments -------------------------------------------------------

private fun repeatName(r: Repeat) = when (r) {
    Repeat.ONCE -> tr("один раз", "once")
    Repeat.DAY -> tr("каждый день", "daily")
    Repeat.WEEK -> tr("каждую неделю", "weekly")
    Repeat.WEEK2 -> tr("раз в 2 недели", "every 2 weeks")
    Repeat.WEEK4 -> tr("раз в 4 недели", "every 4 weeks")
    Repeat.MONTH -> tr("каждый месяц", "monthly")
    Repeat.MONTH2 -> tr("раз в 2 месяца", "every 2 months")
    Repeat.QUARTER -> tr("раз в квартал", "quarterly")
    Repeat.HALF_YEAR -> tr("раз в полгода", "half-yearly")
    Repeat.YEAR -> tr("каждый год", "yearly")
    Repeat.CUSTOM -> tr("своё расписание", "custom")
}

@Composable
fun PlansScreen(vm: MainViewModel, ledger: Ledger, today: LocalDate, kind: PlanKind) {
    val c = Term.colors
    val payment = kind == PlanKind.PAYMENT
    val plans = ledger.plans.filter { it.kind == kind }
    ScreenList(
        if (payment) "moneylog regular" else "moneylog reminders", onBack = vm::back,
        bottom = {
            TermButton(
                if (payment) tr("+ регулярный платёж", "+ regular payment") else tr("+ напоминание", "+ reminder"),
                { vm.open(Screen.PlanEdit(null, kind)) }, Modifier.fillMaxWidth().testTag("new-plan"), kind = ButtonKind.PRIMARY,
            )
        },
    ) {
        item {
            TText(
                tr(
                    "[info] Приложение не работает в фоне и не шлёт уведомлений: всё, что наступило, появится на главном экране при открытии.",
                    "[info] The app never runs in the background and sends no notifications: whatever is due shows on the home screen when you open it.",
                ),
                color = c.dim, size = 11.sp,
            )
        }
        if (payment) {
            if (ledger.foreignPlans > 0) {
                item {
                    TText(
                        tr(
                            "[warn] Регулярные платежи из старого приложения (${ledger.foreignPlans}) не перенесены: создайте их здесь заново.",
                            "[warn] ${ledger.foreignPlans} regular payment(s) of the old app were not carried over: create them here.",
                        ),
                        color = c.warn, size = 11.sp,
                    )
                }
            }
        }
        if (plans.isEmpty()) item { Empty(tr("пока пусто", "nothing yet")) }
        items(plans.size, key = { plans[it].uid }) { i ->
            val plan = plans[i]
            Panel(
                repeatName(plan.repeat),
                trailing = if (!plan.enabled) tr("выкл", "off") else null,
                onClick = { vm.open(Screen.PlanEdit(plan.uid, kind)) },
            ) {
                TText(plan.title.ifBlank { ledger.categoryName(plan.categoryId) }, size = 14.sp, bold = true)
                if (payment) {
                    val currency = ledger.accountById[plan.accountId]?.currency ?: ledger.mainCurrency
                    TText(
                        Money.format(plan.amount, currency) + " · " + ledger.categoryName(plan.categoryId) +
                            if (plan.automatic) tr(" · сам", " · auto") else "",
                        color = c.dim, size = 12.sp,
                    )
                } else if (plan.text.isNotBlank()) {
                    TText(plan.text, color = c.dim, size = 12.sp)
                }
                val next = Due.upcoming(plan, today)
                if (next != null) TText(tr("следующий раз: ", "next: ") + Dates.long(next), color = c.faint, size = 11.sp)
            }
        }
    }
}

@Composable
fun PlanEditScreen(vm: MainViewModel, ledger: Ledger, today: LocalDate, uid: String?, kind: PlanKind) {
    val c = Term.colors
    val plan = uid?.let { id -> ledger.plans.firstOrNull { it.uid == id } }
    val payment = kind == PlanKind.PAYMENT
    var title by rememberSaveable { mutableStateOf(plan?.title ?: "") }
    var text by rememberSaveable { mutableStateOf(plan?.text ?: "") }
    var repeat by rememberSaveable { mutableStateOf(plan?.repeat ?: if (payment) Repeat.MONTH else Repeat.DAY) }
    var income by rememberSaveable { mutableStateOf(plan?.type == TxType.INCOME) }
    var start by rememberSaveable { mutableStateOf((plan?.start ?: today).toEpochDay()) }
    var end by rememberSaveable { mutableStateOf(plan?.end?.toEpochDay()) }
    var amount by rememberSaveable { mutableStateOf(plan?.amount?.takeIf { it > 0 }?.let { Calc.textOf(it) } ?: "") }
    var automatic by rememberSaveable { mutableStateOf(plan?.automatic ?: false) }
    var enabled by rememberSaveable { mutableStateOf(plan?.enabled ?: true) }
    var accountId by rememberSaveable {
        val usual = ledger.userSettings["defaultAccountUid"]?.takeIf { id -> ledger.activeAccounts.any { it.uid == id } }
        mutableStateOf(plan?.accountId ?: usual ?: ledger.activeAccounts.firstOrNull()?.uid)
    }
    var categoryId by rememberSaveable { mutableStateOf(plan?.categoryId) }
    var pick by rememberSaveable { mutableStateOf(0) }
    var removing by rememberSaveable { mutableStateOf(false) }
    val type = if (income) TxType.INCOME else TxType.EXPENSE

    fun save() {
        val value = if (amount.isBlank()) 0L else Money.parse(amount)
        val error = when {
            !payment && title.isBlank() -> tr("введите название", "enter a name")
            value == null || value < 0 -> tr("сумма не число", "amount is not a number")
            payment && value == 0L -> tr("введите сумму", "enter an amount")
            payment && accountId == null -> tr("выберите счёт", "choose an account")
            payment && categoryId == null -> tr("выберите категорию", "choose a category")
            end != null && end!! < start -> tr("конец раньше начала", "ends before it starts")
            else -> null
        }
        if (error != null) {
            vm.toast.value = dev.moneylog.Toast(error, error = true)
            return
        }
        val input = PlanInput(
            uid, kind, title.trim().ifBlank { ledger.categoryName(categoryId) }, text.trim(), repeat,
            if (payment) type else null, LocalDate.ofEpochDay(start), end?.let { LocalDate.ofEpochDay(it) },
            value!!, payment && automatic, enabled,
            if (payment) accountId else null, if (payment) categoryId else null,
        )
        val now = vm.today.value
        val isNew = uid == null
        vm.change(after = {
            vm.back()
        }) {
            val id = savePlan(input)
            // A new plan that began in the past starts asking from today, not from long ago.
            if (isNew && input.start < now) markPlanHandled(id, now.minusDays(1))
        }
    }

    ScreenList(
        "moneylog " + (if (payment) "regular " else "reminder ") + if (uid == null) "add" else "edit", onBack = vm::back,
        bottom = { TermButton(tr("сохранить ✓", "save ✓"), ::save, Modifier.fillMaxWidth().testTag("save"), kind = ButtonKind.PRIMARY) },
    ) {
        item {
            Panel(tr("название", "name")) {
                TermField(title, { title = it }, hint = if (payment) tr("например, интернет", "e.g. internet") else tr("о чём напомнить", "what about"), maxLength = 60, modifier = Modifier.testTag("name"))
                if (!payment) {
                    Spacer(Modifier.height(8.dp))
                    TermField(text, { text = it }, hint = tr("текст", "details"), singleLine = false, maxLength = 200)
                }
            }
        }
        if (payment) {
            item {
                Panel(tr("платёж", "payment")) {
                    ChipRow(listOf(false, true), income, { if (it) tr("доход", "income") else tr("расход", "expense") }, {
                        income = it
                        categoryId = null
                    })
                    Spacer(Modifier.height(8.dp))
                    TermField(
                        amount, { amount = it }, hint = "0", number = true, modifier = Modifier.testTag("amount"),
                        prefix = Money.symbol(ledger.accountById[accountId]?.currency ?: ledger.mainCurrency),
                    )
                    MenuLine(tr("счёт", "account"), { pick = 1 }, value = accountId?.let { ledger.accountById[it]?.name } ?: "—")
                    MenuLine(tr("категория", "category"), { pick = 2 }, value = categoryId?.let { ledger.categoryById[it]?.name } ?: "—")
                    CheckLine(
                        tr("вносить самому", "enter automatically"), automatic, { automatic = it },
                        hint = tr("в наступившие даты — при открытии приложения", "for due dates, when the app is opened"),
                    )
                }
            }
        }
        item {
            Panel(tr("расписание", "schedule")) {
                // An imported custom schedule can be kept, but not created here.
                ChipRow(
                    Repeat.entries.filter { it != Repeat.CUSTOM || plan?.repeat == Repeat.CUSTOM },
                    repeat, ::repeatName, { repeat = it }, fill = false,
                )
                MenuLine(tr("начало", "start"), { pick = 3 }, value = Dates.full(LocalDate.ofEpochDay(start)))
                if (repeat != Repeat.ONCE) {
                    MenuLine(tr("конец", "end"), { pick = 4 }, value = end?.let { Dates.full(LocalDate.ofEpochDay(it)) } ?: tr("без конца", "never"))
                    if (end != null) TermButton(tr("убрать конец", "clear end"), { end = null }, size = 12.sp)
                }
                CheckLine(tr("включено", "enabled"), enabled, { enabled = it })
            }
        }
        if (plan != null) {
            item { TermButton(tr("удалить", "delete"), { removing = true }, Modifier.fillMaxWidth(), kind = ButtonKind.DANGER) }
        }
    }
    when (pick) {
        1 -> ChoiceDialog(tr("счёт", "account"), ledger.activeAccounts.map { it.uid }, accountId, { ledger.accountById[it]?.name.orEmpty() }, { accountId = it }, { pick = 0 })
        2 -> ChoiceDialog(tr("категория", "category"), ledger.categoriesOf(type).map { it.uid }, categoryId, { ledger.categoryName(it) }, { categoryId = it }, { pick = 0 })
        3, 4 -> {
            val which = pick
            CalendarDialog(
                selected = LocalDate.ofEpochDay(if (which == 3) start else end ?: start), today = today, marked = { false },
                firstDay = vm.firstDay,
                onPick = {
                    if (which == 3) start = it.toEpochDay() else end = it.toEpochDay()
                    pick = 0
                },
                onDismiss = { pick = 0 },
            )
        }
    }
    if (removing && plan != null) {
        ConfirmDialog(
            "rm", tr("Удалить «${plan.title}»?", "Delete “${plan.title}”?"), tr("удалить", "delete"),
            {
                removing = false
                vm.change(after = { vm.back() }) { removePlan(plan.uid) }
            },
            { removing = false }, danger = true,
        )
    }
}

// ---- rating past spending ------------------------------------------------------------------

@Composable
fun RateScreen(vm: MainViewModel, ledger: Ledger, today: LocalDate) {
    val c = Term.colors
    var page by rememberSaveable { mutableStateOf(0) }
    var skipped by rememberSaveable { mutableStateOf(listOf<String>()) }
    val unrated = remember(ledger) {
        ledger.txs.filter { it.type == TxType.EXPENSE && !it.isAdjustment && it.necessity == null }
    }
    val categories = remember(ledger) {
        val sums = HashMap<String, Pair<Int, Long>>()
        for (t in unrated) {
            val (n, s) = sums[t.categoryId] ?: (0 to 0L)
            sums[t.categoryId!!] = (n + 1) to (s + t.amountMain)
        }
        ledger.categoriesOf(TxType.EXPENSE).sortedByDescending { sums[it.uid]?.second ?: 0 }
            .map { it to (sums[it.uid] ?: (0 to 0L)) }
    }
    val report = remember(ledger) { Stats.necessity(ledger, Span.EVERYTHING) }
    ScreenList("moneylog rate", onBack = vm::back) {
        item(key = "head") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TText(tr("оценено ${formatPercent(report.coverage)} всех расходов", "${formatPercent(report.coverage)} of all spending is rated"), size = 12.sp)
                BlockBar(report.coverage.toFloat(), Modifier.fillMaxWidth())
                ChipRow(listOf(0, 1), page, { if (it == 0) tr("по категориям", "by category") else tr("по одной", "one by one") }, { page = it })
            }
        }
        if (page == 0) {
            val suggestions = categories.map { it.first }.filter { it.necessity == null && it.uid in dev.moneylog.data.Seed.SUGGESTED }
            if (suggestions.isNotEmpty()) {
                item(key = "suggest") {
                    TermButton(
                        tr("подставить типовые (${suggestions.size})", "apply typical ones (${suggestions.size})"),
                        {
                            vm.change {
                                suggestions.forEach { setCategoryExtra(it.uid, dev.moneylog.data.Seed.SUGGESTED[it.uid], it.excluded) }
                            }
                        },
                        Modifier.fillMaxWidth().testTag("suggest"),
                    )
                    TText(
                        tr("для стандартных категорий; потом можно изменить", "for built-in categories; change them any time"),
                        color = c.faint, size = 11.sp,
                    )
                }
            }
            item(key = "hint") {
                TText(
                    tr(
                        "Задайте, насколько обычно нужны траты категории (0 — прихоть, 10 — не избежать). Это сразу учтётся для всех трат без своей оценки.",
                        "Set how necessary a category usually is (0 — whim, 10 — unavoidable). It applies at once to entries without their own score.",
                    ),
                    color = c.dim, size = 12.sp,
                )
            }
            items(categories.size, key = { categories[it].first.uid }) { i ->
                val (category, stats) = categories[i]
                Panel(category.name, trailing = category.necessity?.let { "$it/10" }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CategoryTile(category, 32.dp)
                        TText(
                            "${opsCount(stats.first)} · ${Money.format(stats.second, ledger.mainCurrency, cents = false)}",
                            color = c.faint, size = 11.sp, modifier = Modifier.weight(1f).padding(start = 8.dp),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    // Saved when the finger lifts, so sliding does not write on every step.
                    var shown by remember(category.uid, category.necessity) { mutableStateOf(category.necessity) }
                    RatingBar(
                        shown, { shown = it }, "rate:${category.uid}",
                        onFinished = { value -> vm.change { setCategoryExtra(category.uid, value, category.excluded) } },
                    )
                }
            }
        } else {
            val queue = unrated.filter { it.uid !in skipped }
            val current = queue.firstOrNull()
            item(key = "one") {
                if (current == null) {
                    Empty(tr("все траты оценены", "everything is rated"))
                } else {
                    OneByOne(vm, ledger, today, current, queue.size, onSkip = { skipped = skipped + current.uid })
                }
            }
        }
    }
}

@Composable
private fun OneByOne(vm: MainViewModel, ledger: Ledger, today: LocalDate, tx: Tx, left: Int, onSkip: () -> Unit) {
    val c = Term.colors
    val category: Category? = ledger.categoryById[tx.categoryId]
    Panel(Dates.long(tx.date), trailing = tr("осталось $left", "$left left")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CategoryTile(category, 44.dp)
            Column(Modifier.padding(start = 12.dp)) {
                TText(ledger.categoryName(tx.categoryId), size = 14.sp)
                val (amount, color) = amountOf(tx, ledger)
                TText(amount, color = color, size = 20.sp, bold = true)
            }
        }
        if (tx.comment.isNotBlank()) TText(tx.comment, color = c.dim, modifier = Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(12.dp))
        var value by remember(tx.uid) { mutableStateOf<Int?>(null) }
        RatingBar(value, { value = it }, "rate-one", onFinished = { v -> vm.change { setNecessity(tx.uid, v) } })
        TText(
            value?.let { "> " + Necessity.word(it) } ?: category?.necessity?.let { tr("сейчас по категории: $it", "category default: $it") }
                ?: tr("0 — прихоть · 10 — не избежать", "0 — whim · 10 — unavoidable"),
            color = c.faint, size = 12.sp, modifier = Modifier.padding(top = 4.dp),
        )
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TermButton(tr("пропустить", "skip"), onSkip, Modifier.weight(1f))
            val similar = Insights_label(tx.comment)
            if (similar.isNotEmpty()) {
                val same = remember(ledger, tx.uid) {
                    ledger.txs.filter { it.type == TxType.EXPENSE && it.necessity == null && it.categoryId == tx.categoryId && Insights_label(it.comment) == similar }
                }
                if (same.size > 1 && category?.necessity != null) {
                    TermButton(
                        tr("все такие (${same.size}) = ${category.necessity}", "all alike (${same.size}) = ${category.necessity}"),
                        { vm.change { same.forEach { setNecessity(it.uid, category.necessity) } } },
                        Modifier.weight(1.4f), size = 12.sp,
                    )
                }
            }
        }
    }
}

private fun Insights_label(comment: String) = dev.moneylog.core.Insights.label(comment)
