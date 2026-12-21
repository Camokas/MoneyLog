package dev.moneylog.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.moneylog.MainViewModel
import dev.moneylog.core.Bucket
import dev.moneylog.core.Dates
import dev.moneylog.core.Ledger
import dev.moneylog.core.Money
import dev.moneylog.core.Necessity
import dev.moneylog.core.Period
import dev.moneylog.core.PeriodKind
import dev.moneylog.core.Scope
import dev.moneylog.core.Slot
import dev.moneylog.core.Span
import dev.moneylog.core.Stats
import dev.moneylog.core.TxType
import dev.moneylog.core.categoryName
import dev.moneylog.core.daysCount
import dev.moneylog.core.name
import dev.moneylog.core.opsCount
import dev.moneylog.core.tr
import dev.moneylog.ui.charts.BarChart
import dev.moneylog.ui.charts.BarGroup
import dev.moneylog.ui.charts.Donut
import dev.moneylog.ui.charts.Heatmap
import dev.moneylog.ui.charts.Legend
import dev.moneylog.ui.charts.Line
import dev.moneylog.ui.charts.LineChart
import dev.moneylog.ui.charts.Segment
import dev.moneylog.ui.charts.rememberSelection
import dev.moneylog.ui.kit.BlockBar
import dev.moneylog.ui.kit.CalendarDialog
import dev.moneylog.ui.kit.ChipRow
import dev.moneylog.ui.kit.ChoiceDialog
import dev.moneylog.ui.kit.MenuLine
import dev.moneylog.ui.kit.Navigator
import dev.moneylog.ui.kit.Panel
import dev.moneylog.ui.kit.StatLine
import dev.moneylog.ui.kit.TText
import dev.moneylog.ui.kit.Term
import dev.moneylog.ui.kit.TermButton
import java.time.LocalDate
import java.time.YearMonth

private val PLOT_PERIODS = listOf(
    PeriodKind.WEEK, PeriodKind.MONTH, PeriodKind.QUARTER, PeriodKind.YEAR, PeriodKind.ALL, PeriodKind.CUSTOM,
)

private fun slotLabel(slot: Slot, bucket: Bucket, many: Boolean): String = when (bucket) {
    Bucket.DAY -> if (many) "${slot.start.dayOfMonth}" else Dates.weekday(slot.start.dayOfWeek)
    Bucket.WEEK -> "%02d.%02d".format(slot.start.dayOfMonth, slot.start.monthValue)
    Bucket.MONTH -> Dates.monthShort(slot.start.monthValue) + if (slot.start.monthValue == 1) " ${slot.start.year % 100}" else ""
}

private fun slotTitle(slot: Slot, bucket: Bucket, today: LocalDate): String = when (bucket) {
    Bucket.DAY -> Dates.long(slot.start)
    Bucket.WEEK -> "${Dates.short(slot.start, today)} – ${Dates.short(slot.end, today)}"
    Bucket.MONTH -> Dates.month(YearMonth.from(slot.start))
}

@Composable
fun PlotScreen(vm: MainViewModel, ledger: Ledger, today: LocalDate) {
    val firstDay = vm.firstDay
    val period = vm.plotPeriod
    val accountId = vm.plotAccount?.takeIf { ledger.accountById[it] != null }
    val scope = Scope(accountId)
    // "All time" and custom ranges are cut to what actually has data.
    val span = remember(ledger, period, today) {
        val s = period.span(firstDay)
        if (period.kind == PeriodKind.ALL) Stats.dataSpan(ledger, today) else s
    }
    var pickAccount by rememberSaveable { mutableStateOf(false) }
    var pickDay by rememberSaveable { mutableStateOf(0) }
    val page = vm.plotPage

    ScreenList(command = "moneylog plot") {
        item(key = "controls") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChipRow(
                    PLOT_PERIODS, period.kind, { it.label },
                    { kind ->
                        if (kind == PeriodKind.CUSTOM) pickDay = 1 else vm.plotPeriod = Period(kind, today)
                    },
                    fill = false,
                )
                if (period.canShift) {
                    Navigator(
                        period.title(today, firstDay),
                        onPrevious = { vm.plotPeriod = period.shift(-1, firstDay) },
                        onNext = { vm.plotPeriod = period.shift(1, firstDay) },
                        onTitle = { if (period.kind == PeriodKind.CUSTOM) pickDay = 1 else vm.plotPeriod = Period(period.kind, today) },
                    )
                }
                MenuLine(
                    tr("счёт", "account"),
                    { pickAccount = true },
                    value = accountId?.let { ledger.accountById[it]?.name } ?: tr("все счета", "all accounts"),
                )
                ChipRow(
                    listOf(0, 1, 2, 3), page,
                    {
                        when (it) {
                            0 -> tr("поток", "flow")
                            1 -> tr("категории", "categories")
                            2 -> tr("необходимость", "necessity")
                            else -> tr("баланс", "balance")
                        }
                    },
                    { vm.plotPage = it },
                    fill = false,
                )
            }
        }
        when (page) {
            0 -> {
                item(key = "totals") { TotalsPanel(ledger, span, period, scope, today, firstDay) }
                item(key = "flow") { FlowPanel(ledger, span, scope, today, firstDay) }
                if (period.kind != PeriodKind.ALL) {
                    item(key = "pace") { PacePanel(ledger, span, period, scope, today, firstDay) }
                }
                item(key = "calendar") { CalendarPanel(vm, ledger, span, scope, today) }
                item(key = "weekdays") { WeekdayPanel(ledger, span, scope, today) }
            }
            1 -> {
                item(key = "categories") { CategoryPanel(vm, ledger, span, period, scope, today, firstDay) }
                item(key = "category-trend") { CategoryTrendPanel(ledger, span, scope, today) }
                item(key = "tags") { TagPanel(vm, ledger, span, scope) }
            }
            2 -> {
                item(key = "necessity") { NecessitySummary(vm, ledger, span, scope) }
                item(key = "necessity-flow") { NecessityFlow(ledger, span, scope, today, firstDay) }
                item(key = "necessity-categories") { AvoidablePanel(vm, ledger, span, scope) }
                item(key = "necessity-ops") { AvoidableOps(vm, ledger, span, scope) }
            }
            else -> {
                item(key = "balance") { BalancePanel(ledger, span, accountId, today) }
                item(key = "months") { MonthTable(ledger, scope, today) }
            }
        }
    }

    if (pickAccount) {
        ChoiceDialog(
            tr("счёт", "account"),
            listOf("") + ledger.activeAccounts.map { it.uid },
            accountId ?: "",
            { if (it.isEmpty()) tr("все счета", "all accounts") else ledger.accountById[it]?.name.orEmpty() },
            { vm.plotAccount = it.ifEmpty { null } },
            { pickAccount = false },
        )
    }
    if (pickDay != 0) {
        var from by rememberSaveable { mutableStateOf(today.minusMonths(1).toEpochDay()) }
        CalendarDialog(
            selected = if (pickDay == 1) LocalDate.ofEpochDay(from) else today,
            today = today,
            marked = { false },
            title = if (pickDay == 1) tr("начало периода", "from") else tr("конец периода", "to"),
            firstDay = firstDay,
            onPick = { picked ->
                if (pickDay == 1) {
                    from = picked.toEpochDay()
                    pickDay = 2
                } else {
                    val start = LocalDate.ofEpochDay(from)
                    var custom = Span(minOf(start, picked), maxOf(start, picked))
                    // Charts stay readable and fast within ten years.
                    if (custom.days > 3650) custom = Span(custom.to.minusDays(3649), custom.to)
                    vm.plotPeriod = Period(PeriodKind.CUSTOM, custom.to, custom)
                    pickDay = 0
                }
            },
            onDismiss = { pickDay = 0 },
        )
    }
}

@Composable
private fun TotalsPanel(
    ledger: Ledger,
    span: Span,
    period: Period,
    scope: Scope,
    today: LocalDate,
    firstDay: java.time.DayOfWeek,
) {
    val c = Term.colors
    val cur = ledger.mainCurrency
    val totals = remember(ledger, span, scope) { Stats.totals(ledger, span, scope) }
    val previous = remember(ledger, period, scope, today) { period.comparable(today, firstDay)?.let { Stats.totals(ledger, it, scope) } }
    val operations = remember(ledger, span, scope) { Stats.txs(ledger, span, scope, TxType.EXPENSE) }
    val days = span.elapsed(today).coerceAtLeast(1)
    Panel(tr("итоги", "summary"), trailing = daysCount(days)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Figure(Money.format(totals.income, cur, cents = false), tr("доходы", "income"), Modifier.weight(1f), c.income)
            Figure(Money.format(totals.expense, cur, cents = false), tr("расходы", "expense"), Modifier.weight(1f), c.expense)
            Figure(Money.signed(totals.net, cur, cents = false), tr("остаток", "net"), Modifier.weight(1f), if (totals.net >= 0) c.ok else c.err)
        }
        Spacer(Modifier.height(10.dp))
        if (previous != null) {
            val change = Stats.change(totals.expense, previous.expense)
            StatLine(
                if (span.elapsed(today) in 1 until span.days) {
                    tr("к тем же дням ранее", "vs the same days before")
                } else {
                    tr("расходы к прошлому периоду", "expense vs previous")
                },
                change?.let { "${if (it > 0) "+" else ""}$it%" } ?: "—",
                valueColor = if ((change ?: 0) > 0) c.warn else c.ok,
                hint = Money.short(previous.expense),
            )
        }
        StatLine(tr("в среднем в день", "per day"), Money.format(totals.expense / days, cur, cents = false))
        StatLine(tr("обычная трата (медиана)", "typical (median)"), Money.format(Stats.median(operations.map { it.amountMain }), cur, cents = false))
        StatLine(tr("операций расхода", "expense entries"), "${totals.expenseCount}")
        totals.savingsRate?.let {
            StatLine(tr("отложено из дохода", "income kept"), "$it%", valueColor = if (it >= 10) c.ok else if (it >= 0) c.warn else c.err)
        }
        operations.maxByOrNull { it.amountMain }?.let {
            StatLine(
                tr("крупнейшая", "largest"),
                Money.format(it.amountMain, cur, cents = false),
                hint = ledger.categoryName(it.categoryId).take(14),
            )
        }
    }
}

@Composable
private fun FlowPanel(ledger: Ledger, span: Span, scope: Scope, today: LocalDate, firstDay: java.time.DayOfWeek) {
    val c = Term.colors
    val cur = ledger.mainCurrency
    val bucket = Stats.bucketFor(span)
    val slots = remember(ledger, span, scope) { Stats.series(ledger, span, bucket, scope, firstDay) }
    val (selected, select) = rememberSelection(slots)
    val title = when (bucket) {
        Bucket.DAY -> tr("по дням", "by day")
        Bucket.WEEK -> tr("по неделям", "by week")
        Bucket.MONTH -> tr("по месяцам", "by month")
    }
    Panel(tr("расходы и доходы ", "cash flow ") + title) {
        BarChart(
            slots.map { BarGroup(slotLabel(it, bucket, slots.size > 7), listOf(Segment(it.expense, c.expense)), Segment(it.income, c.income)) },
            selected, select, description = "flow",
        )
        val slot = selected?.let { slots.getOrNull(it) }
        if (slot != null) {
            TText(slotTitle(slot, bucket, today), size = 12.sp, bold = true, modifier = Modifier.padding(top = 6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TText("− " + Money.format(slot.expense, cur), color = c.expense, size = 12.sp)
                TText("+ " + Money.format(slot.income, cur), color = c.income, size = 12.sp)
            }
        } else {
            TText(tr("коснитесь столбца", "tap a bar"), color = c.faint, size = 11.sp, modifier = Modifier.padding(top = 4.dp))
        }
        Legend(listOf(tr("расход", "expense") to c.expense, tr("доход", "income") to c.income), Modifier.padding(top = 4.dp))
    }
}

/** Running total against the previous period: am I ahead or behind? */
@Composable
private fun PacePanel(
    ledger: Ledger,
    span: Span,
    period: Period,
    scope: Scope,
    today: LocalDate,
    firstDay: java.time.DayOfWeek,
) {
    val c = Term.colors
    val cur = ledger.mainCurrency
    val previous = period.previous(firstDay) ?: return
    val now = remember(ledger, span, scope, today) {
        val full = Stats.cumulative(ledger, span, scope)
        full.copyOf(span.elapsed(today).coerceIn(0, full.size))
    }
    val before = remember(ledger, previous, scope) { Stats.cumulative(ledger, previous, scope) }
    val length = maxOf(span.days.coerceAtMost(3700), before.size)
    val (selected, select) = rememberSelection(span)
    val budget = if (period.kind == PeriodKind.MONTH && scope.accountId == null && ledger.monthBudget > 0) ledger.monthBudget else null
    Panel(tr("накоплено за период", "running total")) {
        LineChart(
            listOf(Line(before, c.faint, dashed = true), Line(now, c.expense, filled = true)),
            length,
            { "${it + 1}" },
            selected, select, goal = budget, description = "pace",
        )
        val i = selected ?: (now.size - 1)
        if (i >= 0) {
            val a = now.getOrNull(i)
            val b = before.getOrNull(minOf(i, before.size - 1))
            val head = tr("день ", "day ") + (i + 1)
            TText(
                "$head: " + (a?.let { Money.format(it, cur, cents = false) } ?: "—") +
                    tr(" · тогда ", " · then ") + (b?.let { Money.format(it, cur, cents = false) } ?: "—"),
                size = 12.sp, modifier = Modifier.padding(top = 6.dp),
            )
        }
        Legend(
            listOfNotNull(
                tr("этот период", "this") to c.expense,
                tr("прошлый", "previous") to c.faint,
                budget?.let { tr("бюджет", "budget") to c.err },
            ),
        )
    }
}

@Composable
private fun CalendarPanel(vm: MainViewModel, ledger: Ledger, span: Span, scope: Scope, today: LocalDate) {
    val c = Term.colors
    // At least a few weeks of context, at most the year that fits on the screen.
    val to = minOf(span.to, today)
    val from = maxOf(minOf(span.from, to.minusWeeks(15)), to.minusWeeks(52))
    val values = remember(ledger, from, to, scope) { Stats.dailyExpense(ledger, Span(from, to), scope) }
    var selected by remember(span) { mutableStateOf<LocalDate?>(null) }
    Panel(tr("календарь трат", "spending calendar")) {
        Heatmap(values, from, to, selected, { selected = it }, firstDay = vm.firstDay)
        val day = selected
        if (day != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TText(
                    Dates.long(day) + ": " + Money.format(values[day] ?: 0, ledger.mainCurrency),
                    size = 12.sp, modifier = Modifier.weight(1f),
                )
                TermButton(tr("открыть", "open"), {
                    vm.showLog(LogFilter(periodKind = PeriodKind.DAY, anchor = day, accounts = setOfNotNull(scope.accountId)))
                }, size = 12.sp)
            }
        } else {
            val quiet = generateSequence(from) { if (it < to) it.plusDays(1) else null }.count { (values[it] ?: 0) == 0L }
            TText(tr("дней без трат: $quiet · ярче — дороже", "days without spending: $quiet · brighter = more"), color = c.faint, size = 11.sp)
        }
    }
}

@Composable
private fun WeekdayPanel(ledger: Ledger, span: Span, scope: Scope, today: LocalDate) {
    val c = Term.colors
    // A period of a few days says nothing about weekdays: look back 90 days instead.
    val short = span.elapsed(today) < 28
    val window = if (short) minOf(span.to, today).let { Span(it.minusDays(89), it) } else span
    val averages = remember(ledger, window, scope) { Stats.weekdayAverages(ledger, window, today, scope) }
    val peak = averages.maxOrNull() ?: 0
    Panel(tr("в среднем по дням недели", "average by weekday"), trailing = if (short) tr("за 90 дней", "90 days") else null) {
        for (i in 0..6) {
            val day = java.time.DayOfWeek.of(i + 1)
            Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                TText(Dates.weekday(day), color = if (i >= 5) c.second else c.dim, size = 12.sp, modifier = Modifier.width(34.dp))
                BlockBar(
                    if (peak > 0) averages[i].toFloat() / peak else 0f,
                    Modifier.weight(1f),
                    color = if (averages[i] == peak && peak > 0) c.warn else c.accent,
                    height = 10.dp,
                )
                TText(
                    Money.short(averages[i]), size = 12.sp, modifier = Modifier.width(48.dp),
                    align = androidx.compose.ui.text.style.TextAlign.End,
                )
            }
        }
    }
}

@Composable
private fun CategoryPanel(
    vm: MainViewModel,
    ledger: Ledger,
    span: Span,
    period: Period,
    scope: Scope,
    today: LocalDate,
    firstDay: java.time.DayOfWeek,
) {
    val c = Term.colors
    var income by rememberSaveable { mutableStateOf(false) }
    val type = if (income) TxType.INCOME else TxType.EXPENSE
    val shares = remember(ledger, span, scope, type, today) { Stats.byCategory(ledger, span, type, scope, period.comparable(today, firstDay)) }
    Panel(tr("по категориям", "by category")) {
        ChipRow(listOf(false, true), income, { if (it) tr("доходы", "income") else tr("расходы", "expense") }, { income = it })
        Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
            Donut(
                shares.map { Segment(it.amount, categoryColor(ledger, it.categoryId)) },
                Modifier.width(180.dp),
                thickness = 24.dp,
                key = Triple(span, type, scope),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    TText(Money.short(shares.sumOf { it.amount }), size = 20.sp, bold = true)
                    TText(ledger.mainCurrency, color = c.faint, size = 11.sp)
                }
            }
        }
        if (shares.isEmpty()) Empty(tr("за этот период операций нет", "no operations in this period"))
        shares.forEach { share ->
            CategoryShareRow(ledger, share, percent = false, showChange = period.kind != PeriodKind.ALL) {
                vm.open(Screen.CategoryView(share.categoryId))
            }
        }
    }
}

@Composable
private fun CategoryTrendPanel(ledger: Ledger, span: Span, scope: Scope, today: LocalDate) {
    val c = Term.colors
    val shares = remember(ledger, span, scope) { Stats.byCategory(ledger, span, TxType.EXPENSE, scope) }
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val id = chosen ?: shares.firstOrNull()?.categoryId ?: return
    var pick by rememberSaveable { mutableStateOf(false) }
    val months = remember(ledger, id, scope, today) { Stats.monthly(ledger, YearMonth.from(today), 12, id, scope = scope) }
    val (selected, select) = rememberSelection(id)
    val limit = ledger.categoryById[id]?.limit ?: 0
    Panel(tr("категория за 12 месяцев", "category, 12 months")) {
        MenuLine(ledger.categoryName(id), { pick = true }, value = tr("сменить", "change"))
        BarChart(
            months.map { (m, v) -> BarGroup(Dates.monthShort(m.monthValue), listOf(Segment(v, if (limit in 1 until v) c.err else c.accent))) },
            selected, select, description = "category-months", height = 130.dp,
        )
        val i = selected ?: months.lastIndex
        val (m, v) = months[i]
        val spent = months.dropLast(1).map { it.second }.filter { it > 0 }
        TText(Dates.month(m) + ": " + Money.format(v, ledger.mainCurrency), size = 12.sp, modifier = Modifier.padding(top = 6.dp))
        if (spent.isNotEmpty()) {
            TText(
                tr("в среднем в месяц с тратами: ", "average month with spending: ") +
                    Money.format(spent.sum() / spent.size, ledger.mainCurrency, cents = false),
                color = c.faint, size = 11.sp,
            )
        }
    }
    if (pick) {
        val options = ledger.categories.filter { it.type == TxType.EXPENSE && !it.removed }.sortedByDescending { it.useCount }.map { it.uid }
        ChoiceDialog(tr("категория", "category"), options, id, { ledger.categoryName(it) }, { chosen = it }, { pick = false })
    }
}

@Composable
private fun TagPanel(vm: MainViewModel, ledger: Ledger, span: Span, scope: Scope) {
    val tags = remember(ledger, span, scope) { Stats.byTag(ledger, span, TxType.EXPENSE, scope) }
    if (tags.isEmpty()) return
    val peak = tags.first().second
    Panel(tr("по тегам", "by tag")) {
        tags.take(12).forEach { (id, amount) ->
            val name = ledger.tagById[id]?.name ?: return@forEach
            Column(Modifier.padding(vertical = 2.dp)) {
                StatLine("#$name", Money.format(amount, ledger.mainCurrency, cents = false))
                BlockBar(if (peak > 0) amount.toFloat() / peak else 0f, Modifier.fillMaxWidth(), height = 6.dp, cell = 5.dp)
            }
        }
    }
}

@Composable
private fun NecessitySummary(vm: MainViewModel, ledger: Ledger, span: Span, scope: Scope) {
    val c = Term.colors
    val cur = ledger.mainCurrency
    val report = remember(ledger, span, scope) { Stats.necessity(ledger, span, scope) }
    Panel(tr("насколько траты были нужны", "how necessary it was")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(130.dp)) {
                Donut(
                    listOf(
                        Segment(report.necessary, c.tier(Necessity.Tier.NECESSARY)),
                        Segment(report.useful, c.tier(Necessity.Tier.USEFUL)),
                        Segment(report.optional, c.tier(Necessity.Tier.OPTIONAL)),
                        Segment(report.unrated, c.tier(Necessity.Tier.UNRATED)),
                    ),
                    Modifier.fillMaxWidth(),
                    thickness = 18.dp,
                    key = span to scope,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        TText(report.index?.let { oneDecimal(it) } ?: "—", size = 22.sp, bold = true, color = c.necessity(report.index?.let { Math.round(it).toInt() }))
                        TText(tr("из 10", "of 10"), color = c.faint, size = 10.sp)
                    }
                }
            }
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                TierLine(Necessity.Tier.NECESSARY, "8–10", report.necessary, report.total, cur)
                TierLine(Necessity.Tier.USEFUL, "5–7", report.useful, report.total, cur)
                TierLine(Necessity.Tier.OPTIONAL, "0–4", report.optional, report.total, cur)
                if (report.unrated > 0) TierLine(Necessity.Tier.UNRATED, "?", report.unrated, report.total, cur)
            }
        }
        Spacer(Modifier.height(10.dp))
        StatLine(tr("можно было не тратить", "could have been avoided"), Money.format(report.avoidable, cur, cents = false), valueColor = c.warn)
        TText(
            tr("каждая трата учтена долей (10 − оценка) / 10", "each expense counts by (10 − score) / 10"),
            color = c.faint, size = 10.sp,
        )
        Spacer(Modifier.height(6.dp))
        TText(
            tr(
                "оценено ${formatPercent(report.coverage)} суммы, из них лично — ${formatPercent(report.explicit)}; остальное по обычной оценке категории",
                "${formatPercent(report.coverage)} of money rated, ${formatPercent(report.explicit)} one by one; the rest by category default",
            ),
            color = c.faint, size = 11.sp,
        )
        if (report.coverage < 0.95) {
            Spacer(Modifier.height(8.dp))
            TermButton(tr("доразметить траты", "rate more"), { vm.open(Screen.Rate) }, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun TierLine(tier: Necessity.Tier, range: String, amount: Long, total: Long, currency: String) {
    val c = Term.colors
    Column(Modifier.padding(vertical = 2.dp)) {
        TText("■ ${tier.label} $range", color = c.tier(tier), size = 11.sp, maxLines = 1)
        TText(
            Money.format(amount, currency, cents = false) + if (total > 0) " · ${formatPercent(amount.toDouble() / total)}" else "",
            size = 12.sp, bold = true,
        )
    }
}

@Composable
private fun NecessityFlow(ledger: Ledger, span: Span, scope: Scope, today: LocalDate, firstDay: java.time.DayOfWeek) {
    val c = Term.colors
    val bucket = Stats.bucketFor(span)
    val slots = remember(ledger, span, scope) { Stats.series(ledger, span, bucket, scope, firstDay) }
    val (selected, select) = rememberSelection(slots)
    Panel(tr("состав трат во времени", "make-up over time")) {
        BarChart(
            slots.map {
                BarGroup(
                    slotLabel(it, bucket, slots.size > 7),
                    listOf(
                        Segment(it.necessary, c.tier(Necessity.Tier.NECESSARY)),
                        Segment(it.useful, c.tier(Necessity.Tier.USEFUL)),
                        Segment(it.optional, c.tier(Necessity.Tier.OPTIONAL)),
                        Segment(it.unrated, c.tier(Necessity.Tier.UNRATED)),
                    ),
                )
            },
            selected, select, description = "necessity-flow",
        )
        val slot = selected?.let { slots.getOrNull(it) }
        if (slot != null) {
            TText(slotTitle(slot, bucket, today), size = 12.sp, bold = true, modifier = Modifier.padding(top = 6.dp))
            TText(
                tr("индекс ", "index ") + (slot.index?.let { oneDecimal(it) } ?: "—") + " · " +
                    tr("необязательное ", "optional ") + Money.format(slot.optional, ledger.mainCurrency, cents = false),
                size = 12.sp,
            )
        }
    }
    // The index by month tells whether the habits are getting better.
    val months = remember(ledger, scope, today) {
        Stats.series(
            ledger,
            Span(YearMonth.from(today).minusMonths(11).atDay(1), YearMonth.from(today).atEndOfMonth()),
            Bucket.MONTH, scope,
        )
    }
    if (months.count { it.index != null } >= 2) {
        Spacer(Modifier.height(12.dp))
        val (point, choose) = rememberSelection(months)
        Panel(tr("индекс необходимости, год", "necessity index, a year")) {
            BarChart(
                months.map {
                    val v = ((it.index ?: 0.0) * 10).toLong()
                    BarGroup(Dates.monthShort(it.start.monthValue), listOf(Segment(v, c.necessity(it.index?.let { x -> Math.round(x).toInt() }))))
                },
                point, choose, height = 120.dp, ceilingValue = 100, formatTick = { "${it / 10}" }, description = "necessity-index",
            )
            val m = months[point ?: months.lastIndex]
            TText(
                Dates.month(YearMonth.from(m.start)) + ": " + (m.index?.let { oneDecimal(it) + " / 10" } ?: tr("нет оценок", "no scores")),
                size = 12.sp, modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
private fun AvoidablePanel(vm: MainViewModel, ledger: Ledger, span: Span, scope: Scope) {
    val c = Term.colors
    val list = remember(ledger, span, scope) {
        val map = HashMap<String, Long>()
        for (t in Stats.txs(ledger, span, scope, TxType.EXPENSE)) {
            val score = ledger.effectiveNecessity(t) ?: continue
            map.merge(t.categoryId!!, Necessity.avoidable(t.amountMain, score), Long::plus)
        }
        map.entries.filter { it.value > 0 }.sortedByDescending { it.value }.take(8).map { it.key to it.value }
    }
    if (list.isEmpty()) return
    val peak = list.first().second
    Panel(tr("где можно было сэкономить", "where it could be saved")) {
        list.forEach { (id, amount) ->
            Column(Modifier.padding(vertical = 3.dp)) {
                StatLine(ledger.categoryName(id), Money.format(amount, ledger.mainCurrency, cents = false), valueColor = c.warn)
                BlockBar(amount.toFloat() / peak, Modifier.fillMaxWidth(), color = c.warn, height = 6.dp, cell = 5.dp)
            }
        }
    }
}

@Composable
private fun AvoidableOps(vm: MainViewModel, ledger: Ledger, span: Span, scope: Scope) {
    val list = remember(ledger, span, scope) {
        Stats.txs(ledger, span, scope, TxType.EXPENSE)
            .filter { (ledger.effectiveNecessity(it) ?: 10) < Necessity.USEFUL_FROM }
            .sortedByDescending { Necessity.avoidable(it.amountMain, ledger.effectiveNecessity(it)!!) }
            .take(7)
    }
    if (list.isEmpty()) return
    Panel(tr("крупнейшие необязательные", "biggest optional"), trailing = opsCount(list.size)) {
        list.forEach { op -> OperationRow(op, ledger, compact = false) { vm.edit(op) } }
    }
}

@Composable
private fun BalancePanel(ledger: Ledger, span: Span, accountId: String?, today: LocalDate) {
    val c = Term.colors
    val end = minOf(span.to, today)
    val range = remember(span, end) { Span(maxOf(span.from, end.minusDays(3649)), end) }
    if (range.to < range.from) {
        Panel(tr("баланс", "balance")) { Empty(tr("период ещё не наступил", "the period has not started")) }
        return
    }
    val currency = accountId?.let { ledger.accountById[it]?.currency } ?: ledger.mainCurrency
    val values = remember(ledger, range, accountId) { Stats.balanceHistory(ledger, range, today, accountId) }
    val (selected, select) = rememberSelection(range to accountId)
    Panel(tr("баланс по дням", "balance by day")) {
        LineChart(
            listOf(Line(values, c.accent, filled = true)),
            values.size,
            { Dates.short(range.from.plusDays(it.toLong()), today) },
            selected, select, height = 180.dp, description = "balance",
        )
        val i = selected ?: values.lastIndex
        TText(
            Dates.long(range.from.plusDays(i.toLong())) + ": " + Money.format(values[i], currency),
            size = 12.sp, modifier = Modifier.padding(top = 6.dp),
        )
        Spacer(Modifier.height(6.dp))
        StatLine(tr("изменение за период", "change over the period"), Money.signed(values.last() - values.first(), currency, cents = false), valueColor = if (values.last() >= values.first()) c.ok else c.err)
        StatLine(tr("минимум", "lowest"), Money.format(values.min(), currency, cents = false))
        StatLine(tr("максимум", "highest"), Money.format(values.max(), currency, cents = false))
        if (accountId == null) {
            TText(
                tr("без счетов «вне общего»; валюты по текущему курсу", "excluded accounts left out; today's rates"),
                color = c.faint, size = 10.sp, modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun MonthTable(ledger: Ledger, scope: Scope, today: LocalDate) {
    val c = Term.colors
    val months = remember(ledger, scope, today) {
        val first = YearMonth.from(Stats.dataSpan(ledger, today).from)
        generateSequence(YearMonth.from(today)) { if (it > first) it.minusMonths(1) else null }
            .take(24)
            .map { it to Stats.totals(ledger, Span(it.atDay(1), it.atEndOfMonth()), scope) }
            .toList()
    }
    Panel(tr("помесячно", "month by month")) {
        Row {
            TText(tr("месяц", "month"), color = c.faint, size = 11.sp, modifier = Modifier.weight(1.2f))
            for (title in listOf(tr("доход", "in"), tr("расход", "out"), tr("остаток", "net"))) {
                TText(title, color = c.faint, size = 11.sp, modifier = Modifier.weight(1f), align = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
        months.forEach { (m, t) ->
            Row(Modifier.padding(vertical = 3.dp)) {
                TText("${Dates.monthShort(m.monthValue)} ${m.year % 100}", color = c.dim, size = 12.sp, modifier = Modifier.weight(1.2f))
                TText(Money.short(t.income), color = c.income, size = 12.sp, modifier = Modifier.weight(1f), align = androidx.compose.ui.text.style.TextAlign.End)
                TText(Money.short(t.expense), color = c.expense, size = 12.sp, modifier = Modifier.weight(1f), align = androidx.compose.ui.text.style.TextAlign.End)
                TText(Money.short(t.net), color = if (t.net >= 0) c.text else c.warn, bold = true, size = 12.sp, modifier = Modifier.weight(1f), align = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
    }
}
