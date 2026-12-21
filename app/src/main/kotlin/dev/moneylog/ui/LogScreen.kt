package dev.moneylog.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.moneylog.MainViewModel
import dev.moneylog.core.Dates
import dev.moneylog.core.Ledger
import dev.moneylog.core.Money
import dev.moneylog.core.Op
import dev.moneylog.core.Period
import dev.moneylog.core.PeriodKind
import dev.moneylog.core.Span
import dev.moneylog.core.Transfer
import dev.moneylog.core.Tx
import dev.moneylog.core.TxType
import dev.moneylog.core.accountName
import dev.moneylog.core.categoryName
import dev.moneylog.core.name
import dev.moneylog.core.opsCount
import dev.moneylog.core.tr
import dev.moneylog.ui.kit.ButtonKind
import dev.moneylog.ui.kit.CalendarDialog
import dev.moneylog.ui.kit.CheckLine
import dev.moneylog.ui.kit.ChipRow
import dev.moneylog.ui.kit.MenuLine
import dev.moneylog.ui.kit.Navigator
import dev.moneylog.ui.kit.TText
import dev.moneylog.ui.kit.Term
import dev.moneylog.ui.kit.TermButton
import dev.moneylog.ui.kit.TermDialog
import dev.moneylog.ui.kit.TermField
import java.time.LocalDate

object LogSearch {
    fun span(filter: LogFilter, today: LocalDate, firstDay: java.time.DayOfWeek): Span =
        Period(filter.periodKind, filter.anchor ?: today, filter.custom).span(firstDay)

    /** All operations that pass the filter, newest (or largest) first. */
    fun run(ledger: Ledger, filter: LogFilter, span: Span): List<Op> {
        val words = filter.text.trim().lowercase().split(' ').filter { it.isNotEmpty() }
        val min = Money.parse(filter.minAmount)
        val max = Money.parse(filter.maxAmount)

        fun amountOk(amount: Long) = (min == null || amount >= min) && (max == null || amount <= max)

        fun textOk(parts: () -> String): Boolean {
            if (words.isEmpty()) return true
            val all = parts().lowercase()
            return words.all { it in all }
        }

        fun digits(amount: Long) = "${amount / 100}" + if (amount % 100 != 0L) ".${amount % 100}" else ""

        val out = ArrayList<Op>()
        if (filter.kind != LogKind.TRANSFER) {
            for (t in ledger.txs) {
                if (t.date !in span) continue
                val kindOk = when (filter.kind) {
                    LogKind.ALL -> true
                    LogKind.EXPENSE -> t.type == TxType.EXPENSE && !t.isAdjustment
                    LogKind.INCOME -> t.type == TxType.INCOME && !t.isAdjustment
                    LogKind.ADJUSTMENT -> t.isAdjustment
                    LogKind.TRANSFER -> false
                }
                if (!kindOk) continue
                if (filter.accounts.isNotEmpty() && t.accountId !in filter.accounts) continue
                if (filter.categories.isNotEmpty() && t.categoryId !in filter.categories) continue
                if (filter.tags.isNotEmpty() && t.tagIds.none { it in filter.tags }) continue
                if (!amountOk(t.amountMain)) continue
                if (filter.onlyWithPhoto && t.photoIds.isEmpty()) continue
                filter.necessity?.let { range ->
                    if (t.type != TxType.EXPENSE || t.isAdjustment) return@let null
                    val score = ledger.effectiveNecessity(t) ?: -1
                    if (score in range) null else false
                }?.let { continue }
                if (filter.necessity != null && (t.type != TxType.EXPENSE || t.isAdjustment)) continue
                if (!textOk {
                        t.comment + " " + ledger.categoryName(t.categoryId) + " " + ledger.accountName(t.accountId) + " " +
                            t.tagIds.joinToString(" ") { "#" + (ledger.tagById[it]?.name ?: "") } + " " +
                            digits(t.realAmount ?: t.amountOnAccount)
                    }
                ) {
                    continue
                }
                out.add(t)
            }
        }
        val transfersWanted = filter.kind == LogKind.TRANSFER || filter.kind == LogKind.ALL
        if (transfersWanted && filter.categories.isEmpty() && filter.tags.isEmpty() && filter.necessity == null && !filter.onlyWithPhoto) {
            for (t in ledger.transfers) {
                if (t.date !in span) continue
                if (filter.accounts.isNotEmpty() && t.fromId !in filter.accounts && t.toId !in filter.accounts) continue
                val main = ledger.convert(t.fromAmount, t.fromCurrency, ledger.mainCurrency) ?: t.fromAmount
                if (!amountOk(main)) continue
                if (!textOk {
                        t.comment + " " + ledger.accountName(t.fromId) + " " + ledger.accountName(t.toId) + " " +
                            tr("перевод", "transfer") + " " + digits(t.fromAmount)
                    }
                ) {
                    continue
                }
                out.add(t)
            }
        }
        if (filter.sort == LogSort.AMOUNT) {
            out.sortByDescending { if (it is Tx) it.amountMain else (it as Transfer).fromAmount }
        } else {
            out.sortWith(compareByDescending<Op> { it.date }.thenByDescending { it.created })
        }
        return out
    }
}

@Composable
fun LogScreen(vm: MainViewModel, ledger: Ledger, today: LocalDate) {
    val settings by vm.prefs.settings.collectAsStateWithLifecycle()
    val c = Term.colors
    val filter = vm.logFilter
    val firstDay = vm.firstDay
    val span = LogSearch.span(filter, today, firstDay)
    val found = remember(ledger, filter, span) { LogSearch.run(ledger, filter, span) }
    val rows = remember(found, filter.sort) {
        if (filter.sort == LogSort.DATE) groupByDay(found) else found.map { ListRow.Item(it) }
    }
    var dialog by rememberSaveable { mutableStateOf(false) }

    ScreenList(command = "moneylog log", trailing = "${ledger.txs.size + ledger.transfers.size}") {
        item(key = "search") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TermField(
                    filter.text,
                    { vm.logFilter = filter.copy(text = it) },
                    hint = tr("поиск: комментарий, сумма, тег…", "search: comment, amount, tag…"),
                    prefix = "grep",
                    modifier = Modifier.testTag("query"),
                )
                ChipRow(LogKind.entries, filter.kind, { it.label }, { vm.logFilter = filter.copy(kind = it) }, fill = false)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TermButton(
                        tr("фильтры", "filters") + if (filter.extra > 0) " (${filter.extra})" else "",
                        { dialog = true },
                        Modifier.weight(1f).testTag("filters"),
                    )
                    if (filter != LogFilter()) {
                        TermButton(tr("сбросить", "reset"), { vm.logFilter = LogFilter() })
                    }
                }
            }
        }
        item(key = "summary") {
            var income = 0L
            var expense = 0L
            for (op in found) {
                if (op is Tx && !op.isAdjustment) {
                    if (op.type == TxType.INCOME) income += op.amountMain else expense += op.amountMain
                }
            }
            Column {
                TText(
                    "> " + opsCount(found.size) +
                        if (filter.periodKind != PeriodKind.ALL) " · " + Period(filter.periodKind, filter.anchor ?: today, filter.custom).title(today, firstDay) else "",
                    color = c.dim, size = 12.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (expense > 0) TText("− " + Money.format(expense, ledger.mainCurrency), color = c.expense, size = 13.sp, bold = true)
                    if (income > 0) TText("+ " + Money.format(income, ledger.mainCurrency), color = c.income, size = 13.sp, bold = true)
                }
            }
        }
        if (rows.isEmpty()) {
            item(key = "empty") { Empty(tr("ничего не найдено", "nothing found")) }
        } else if (filter.sort == LogSort.DATE) {
            operationRows(rows, ledger, today, settings.compactList) { vm.edit(it) }
        } else {
            items(found.size, key = { found[it].uid }, contentType = { 1 }) { i ->
                val op = found[i]
                Column {
                    TText(Dates.short(op.date, today), color = c.faint, size = 10.sp)
                    OperationRow(op, ledger, settings.compactList) { vm.edit(op) }
                }
            }
        }
    }

    if (dialog) FilterDialog(vm, ledger, today) { dialog = false }
}

@Composable
private fun FilterDialog(vm: MainViewModel, ledger: Ledger, today: LocalDate, onClose: () -> Unit) {
    val c = Term.colors
    val filter = vm.logFilter
    val firstDay = vm.firstDay
    var choose by rememberSaveable { mutableStateOf(0) }

    fun summary(set: Set<String>, label: (String) -> String?): String = when {
        set.isEmpty() -> tr("все", "all")
        set.size <= 2 -> set.mapNotNull(label).joinToString()
        else -> tr("выбрано ${set.size}", "${set.size} chosen")
    }

    TermDialog(tr("фильтры", "filters"), onClose) {
        MenuLine(tr("счета", "accounts"), { choose = 1 }, value = summary(filter.accounts) { ledger.accountById[it]?.name })
        MenuLine(tr("категории", "categories"), { choose = 2 }, value = summary(filter.categories) { ledger.categoryById[it]?.name })
        MenuLine(tr("теги", "tags"), { choose = 3 }, value = summary(filter.tags) { ledger.tagById[it]?.name })

        TText(tr("период", "period"), color = c.dim, size = 12.sp, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
        ChipRow(
            listOf(PeriodKind.ALL, PeriodKind.DAY, PeriodKind.WEEK, PeriodKind.MONTH, PeriodKind.YEAR, PeriodKind.CUSTOM),
            filter.periodKind,
            { it.label },
            { kind ->
                vm.logFilter = filter.copy(periodKind = kind, anchor = today, custom = null)
                if (kind == PeriodKind.CUSTOM) choose = 4
            },
            fill = false,
        )
        if (filter.periodKind != PeriodKind.ALL) {
            val period = Period(filter.periodKind, filter.anchor ?: today, filter.custom)
            Spacer(Modifier.height(6.dp))
            Navigator(
                period.title(today, firstDay),
                onPrevious = { period.shift(-1, firstDay).let { vm.logFilter = filter.copy(anchor = it.anchor, custom = it.custom) } },
                onNext = { period.shift(1, firstDay).let { vm.logFilter = filter.copy(anchor = it.anchor, custom = it.custom) } },
                onTitle = if (filter.periodKind == PeriodKind.CUSTOM) ({ choose = 4 }) else null,
            )
        }

        TText(
            tr("сумма в ${ledger.mainCurrency}", "amount in ${ledger.mainCurrency}"),
            color = c.dim, size = 12.sp, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TermField(filter.minAmount, { vm.logFilter = filter.copy(minAmount = it) }, Modifier.weight(1f), hint = tr("от", "from"), number = true, prefix = "≥")
            TermField(filter.maxAmount, { vm.logFilter = filter.copy(maxAmount = it) }, Modifier.weight(1f), hint = tr("до", "to"), number = true, prefix = "≤")
        }

        TText(tr("необходимость", "necessity"), color = c.dim, size = 12.sp, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
        val ranges: List<IntRange?> = listOf(null, 0..4, 5..7, 8..10, -1..-1)
        ChipRow(
            ranges,
            filter.necessity,
            {
                when (it) {
                    null -> tr("любая", "any")
                    -1..-1 -> tr("без оценки", "unrated")
                    else -> "${it.first}–${it.last}"
                }
            },
            { vm.logFilter = filter.copy(necessity = it) },
            fill = false,
        )
        CheckLine(tr("только с фото", "with photo only"), filter.onlyWithPhoto, { vm.logFilter = filter.copy(onlyWithPhoto = it) })

        TText(tr("порядок", "order"), color = c.dim, size = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
        ChipRow(
            LogSort.entries,
            filter.sort,
            { if (it == LogSort.DATE) tr("по дате", "by date") else tr("по сумме", "by amount") },
            { vm.logFilter = filter.copy(sort = it) },
        )
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TermButton(tr("сбросить", "reset"), { vm.logFilter = LogFilter(text = filter.text) }, Modifier.weight(1f))
            TermButton(tr("показать", "show"), onClose, Modifier.weight(1f).testTag("apply"), kind = ButtonKind.PRIMARY)
        }
    }

    when (choose) {
        1 -> MultiChoiceDialog(
            tr("счета", "accounts"), ledger.activeAccounts, filter.accounts, { it.uid }, { it.name },
            { vm.logFilter = vm.logFilter.copy(accounts = it) }, { choose = 0 },
        )
        2 -> MultiChoiceDialog(
            tr("категории", "categories"),
            ledger.categories.filter { !it.removed }, filter.categories, { it.uid },
            { (if (it.type == TxType.INCOME) "+ " else "− ") + it.name },
            { vm.logFilter = vm.logFilter.copy(categories = it) }, { choose = 0 },
        )
        3 -> MultiChoiceDialog(
            tr("теги", "tags"), ledger.tags.sortedByDescending { it.useCount }, filter.tags, { it.uid }, { "#" + it.name },
            { vm.logFilter = vm.logFilter.copy(tags = it) }, { choose = 0 },
        )
        4, 5 -> {
            var from by rememberSaveable { mutableStateOf(today.toEpochDay()) }
            CalendarDialog(
                selected = if (choose == 4) filter.custom?.from ?: today else today,
                today = today,
                marked = { false },
                title = if (choose == 4) tr("начало периода", "from") else tr("конец периода", "to"),
                firstDay = firstDay,
                onPick = { picked ->
                    if (choose == 4) {
                        from = picked.toEpochDay()
                        choose = 5
                    } else {
                        val start = LocalDate.ofEpochDay(from)
                        val span = Span(minOf(start, picked), maxOf(start, picked))
                        vm.logFilter = vm.logFilter.copy(periodKind = PeriodKind.CUSTOM, custom = span, anchor = span.to)
                        choose = 0
                    }
                },
                onDismiss = { choose = 0 },
            )
        }
    }
}
