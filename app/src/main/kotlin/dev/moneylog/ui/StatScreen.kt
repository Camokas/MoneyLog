package dev.moneylog.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.moneylog.MainViewModel
import dev.moneylog.core.Advice
import dev.moneylog.core.Dates
import dev.moneylog.core.Due
import dev.moneylog.core.Forecast
import dev.moneylog.core.Insights
import dev.moneylog.core.Ledger
import dev.moneylog.core.Level
import dev.moneylog.core.Money
import dev.moneylog.core.PlanKind
import dev.moneylog.core.Span
import dev.moneylog.core.Stats
import dev.moneylog.core.Tip
import dev.moneylog.core.TipAction
import dev.moneylog.core.TxType
import dev.moneylog.core.categoryName
import dev.moneylog.core.daysCount
import dev.moneylog.core.plural
import dev.moneylog.core.tr
import dev.moneylog.ui.charts.Sparkline
import dev.moneylog.ui.kit.BigText
import dev.moneylog.ui.kit.BlockBar
import dev.moneylog.ui.kit.ButtonKind
import dev.moneylog.ui.kit.ChipRow
import dev.moneylog.ui.kit.Panel
import dev.moneylog.ui.kit.PanelShape
import dev.moneylog.ui.kit.StatLine
import dev.moneylog.ui.kit.TText
import dev.moneylog.ui.kit.Term
import dev.moneylog.ui.kit.TermButton
import dev.moneylog.ui.kit.TextDialog
import java.time.LocalDate
import java.time.YearMonth

@Composable
fun StatScreen(vm: MainViewModel, ledger: Ledger, today: LocalDate) {
    val settings by vm.prefs.settings.collectAsStateWithLifecycle()
    val page = vm.statPage
    var budgetDialog by rememberSaveable { mutableStateOf(false) }

    ScreenList(command = "moneylog analyze") {
        item(key = "pages") {
            ChipRow(
                listOf(0, 1, 2, 3, 4), page,
                {
                    when (it) {
                        0 -> tr("советы", "advice")
                        1 -> tr("прогноз", "forecast")
                        2 -> tr("тренды", "trends")
                        3 -> tr("привычки", "habits")
                        else -> tr("здоровье", "health")
                    }
                },
                { vm.statPage = it },
                fill = false,
            )
        }
        if (ledger.txs.isEmpty()) {
            item(key = "empty") { Empty(tr("пока нечего анализировать —\nдобавьте операции или загрузите бэкап", "nothing to analyze yet —\nadd entries or import a backup")) }
            return@ScreenList
        }
        when (page) {
            0 -> item(key = "advice") { AdvicePage(vm, ledger, today, settings.hiddenTips) }
            1 -> {
                item(key = "forecast") { ForecastPanel(ledger, today) { budgetDialog = true } }
                item(key = "upcoming") { UpcomingPanel(vm, ledger, today) }
                item(key = "simulator") { SimulatorPanel(ledger, today) }
            }
            2 -> item(key = "trends") { TrendsPage(vm, ledger, today) }
            3 -> item(key = "habits") { HabitsPage(vm, ledger, today) }
            else -> item(key = "health") { HealthPage(vm, ledger, today) }
        }
    }

    if (budgetDialog) {
        TextDialog(
            tr("бюджет на месяц", "monthly budget"),
            if (ledger.monthBudget > 0) (ledger.monthBudget / 100).toString() else "",
            { text ->
                budgetDialog = false
                val value = if (text.isBlank()) 0L else Money.parse(text)
                if (value != null && value >= 0) vm.change { meta("monthBudget", value.toString()) }
            },
            { budgetDialog = false },
            number = true,
            hint = "0",
            message = tr(
                "Сколько вы хотите тратить в месяц всего, в ${ledger.mainCurrency}. Пусто или 0 — без бюджета.",
                "How much you want to spend a month in total, in ${ledger.mainCurrency}. Empty or 0 = none.",
            ),
        )
    }
}

@Composable
private fun Loading() {
    TText(tr("считаю…", "computing…"), color = Term.colors.faint, modifier = Modifier.padding(vertical = 24.dp))
}

@Composable
private fun AdvicePage(vm: MainViewModel, ledger: Ledger, today: LocalDate, hidden: Set<String>) {
    val c = Term.colors
    val data by computed(ledger, today) {
        Advice.tips(ledger, today) to Stats.necessity(ledger, Span(today.minusDays(29), today))
    }
    var showHidden by rememberSaveable { mutableStateOf(false) }
    val value = data ?: return Loading()
    val (tips, report) = value
    val visible = tips.filter { it.id !in hidden }
    val concealed = tips.filter { it.id in hidden }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (report.total > 0 && report.index != null) {
            Panel(tr("за 30 дней", "last 30 days"), borderColor = c.accent.copy(alpha = 0.5f)) {
                StatLine(tr("потрачено", "spent"), Money.format(report.total, ledger.mainCurrency, cents = false))
                StatLine(tr("из них необязательное (0–4)", "optional part (0–4)"), Money.format(report.optional, ledger.mainCurrency, cents = false), valueColor = c.err)
                StatLine(tr("можно было не тратить", "avoidable"), Money.format(report.avoidable, ledger.mainCurrency, cents = false), valueColor = c.warn)
                TermButton(tr("разметить траты", "rate spending"), { vm.open(Screen.Rate) }, Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
        if (visible.isEmpty()) Empty(tr("замечаний нет", "nothing to point out"))
        visible.forEach { tip -> TipCard(vm, ledger, tip) }
        if (concealed.isNotEmpty()) {
            TermButton(
                if (showHidden) tr("убрать скрытые из списка", "hide dismissed") else tr("скрытые советы: ${concealed.size}", "dismissed: ${concealed.size}"),
                { showHidden = !showHidden }, Modifier.fillMaxWidth(),
            )
            if (showHidden) {
                concealed.forEach { tip ->
                    Panel(levelTag(tip.level), borderColor = c.border) {
                        TText(tip.title, color = c.dim, size = 13.sp)
                        TermButton(tr("вернуть", "restore"), {
                            vm.prefs.update { it.copy(hiddenTips = it.hiddenTips - tip.id) }
                        }, Modifier.padding(top = 8.dp))
                    }
                }
            }
        }
        TText(
            tr(
                "Советы считаются на телефоне по вашей истории. Это не финансовая консультация.",
                "Advice is computed on the phone from your history. It is not financial advice.",
            ),
            color = c.faint, size = 10.sp,
        )
    }
}

@Composable
private fun TipCard(vm: MainViewModel, ledger: Ledger, tip: Tip) {
    val c = Term.colors
    val color = c.level(tip.level)
    Panel(levelTag(tip.level), trailing = if (tip.saving > 0) "≈ " + Money.short(tip.saving) + tr("/мес", "/mo") else null, borderColor = color.copy(alpha = 0.5f)) {
        Column(Modifier.testTag("tip")) {
            TText(tip.title, color = color, bold = true, size = 14.sp)
            Spacer(Modifier.height(4.dp))
            TText(tip.body, size = 12.sp)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TermButton(tr("скрыть", "dismiss"), {
                    vm.prefs.update { it.copy(hiddenTips = it.hiddenTips + tip.id) }
                }, size = 12.sp)
                val action = tip.action
                if (action != null) {
                    val label = when (action) {
                        is TipAction.SetLimit -> tr("лимит ", "limit ") + Money.short(action.limit)
                        is TipAction.OpenCategory -> tr("категория", "category")
                        is TipAction.Search -> tr("показать траты", "show entries")
                        TipAction.RateOperations -> tr("разметить", "rate")
                        TipAction.Planned -> tr("платежи", "payments")
                    }
                    TermButton(
                        label,
                        {
                            when (action) {
                                is TipAction.SetLimit -> vm.change(after = {
                                    vm.toast.value = dev.moneylog.Toast(
                                        tr("[ok] лимит установлен", "[ok] limit set"),
                                        undoLabel = tr("отменить", "undo"),
                                        undo = { vm.change { setLimit(action.categoryId, 0) } },
                                    )
                                }) { setLimit(action.categoryId, action.limit) }
                                is TipAction.OpenCategory -> vm.open(Screen.CategoryView(action.categoryId))
                                is TipAction.Search -> vm.showLog(LogFilter(text = action.text, categories = setOfNotNull(action.categoryId)))
                                TipAction.RateOperations -> vm.open(Screen.Rate)
                                TipAction.Planned -> vm.statPage = 3
                            }
                        },
                        size = 12.sp, kind = ButtonKind.PRIMARY,
                    )
                }
            }
        }
    }
}

@Composable
private fun ForecastPanel(ledger: Ledger, today: LocalDate, onBudget: () -> Unit) {
    val c = Term.colors
    val cur = ledger.mainCurrency
    val data by computed(ledger, today) {
        Triple(Insights.forecast(ledger, today), Insights.dailyBurn(ledger, today), Insights.runwayDays(ledger, today))
    }
    val value = data ?: return Loading()
    val (f: Forecast, burn, runway) = value
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel(tr("к концу месяца", "by month end"), trailing = Dates.month(f.month)) {
            TText(tr("ожидаемые расходы", "expected spending"), color = c.dim, size = 12.sp)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                BigText(Money.number(f.expected, cents = false).replace(',', ' '), Modifier.weight(1f, fill = false), pixel = 7.dp, color = c.accent)
                TText(" " + Money.symbol(cur), color = c.accent, size = 18.sp, bold = true)
            }
            Spacer(Modifier.height(8.dp))
            TText(
                tr("вероятный разброс ", "likely range ") + Money.short(f.low) + " – " + Money.short(f.high),
                color = c.faint, size = 11.sp,
            )
            Spacer(Modifier.height(10.dp))
            val reference = maxOf(f.expected, f.previousTotal, ledger.monthBudget, 1)
            Bar(tr("уже потрачено", "spent so far"), f.spent, reference, cur, c.expense)
            Bar(tr("прогноз", "forecast"), f.expected, reference, cur, c.accent)
            Bar(tr("прошлый месяц", "last month"), f.previousTotal, reference, cur, c.dim)
            if (ledger.monthBudget > 0) Bar(tr("бюджет", "budget"), ledger.monthBudget, reference, cur, c.info)
            Spacer(Modifier.height(6.dp))
            StatLine(tr("дней осталось", "days left"), "${f.daysLeft}")
            if (ledger.monthBudget > 0) {
                val left = ledger.monthBudget - f.spent
                StatLine(
                    if (left >= 0) tr("можно тратить в день", "can spend a day") else tr("перерасход бюджета", "over budget by"),
                    Money.format(if (left >= 0) left / (f.daysLeft + 1) else -left, cur, cents = false),
                    valueColor = if (left >= 0) c.ok else c.err,
                )
            }
            TermButton(
                if (ledger.monthBudget > 0) tr("изменить бюджет", "change budget") else tr("задать бюджет на месяц", "set a monthly budget"),
                onBudget, Modifier.fillMaxWidth().padding(top = 8.dp).testTag("budget"),
            )
        }
        Panel(tr("запас прочности", "runway")) {
            StatLine(tr("в среднем в день (90 дней)", "per day (90 days)"), Money.format(burn, cur, cents = false))
            StatLine(
                tr("денег на счетах хватит на", "accounts last for"),
                runway?.let { daysCount(it) } ?: "—",
                valueColor = if (runway == null || runway >= 60) c.ok else if (runway >= 21) c.warn else c.err,
            )
            if (runway != null && runway < 3650) {
                StatLine(tr("примерно до", "until about"), Dates.full(today.plusDays(runway.toLong())))
            }
            val all = ledger.activeAccounts.sumOf { ledger.convert(it.balance, it.currency, cur) ?: 0 }
            if (burn > 0 && all > ledger.totalBalance()) {
                StatLine(tr("вместе с резервными счетами", "including reserve accounts"), daysCount((all / burn).coerceAtMost(36_500).toInt()), valueColor = c.info)
            }
            TText(
                tr("если не будет новых доходов и траты останутся прежними", "assuming no new income and the same spending"),
                color = c.faint, size = 10.sp,
            )
        }
    }
}

@Composable
private fun Bar(label: String, value: Long, max: Long, currency: String, color: androidx.compose.ui.graphics.Color) {
    Column(Modifier.padding(vertical = 3.dp)) {
        StatLine(label, Money.format(value, currency, cents = false))
        BlockBar(value.toFloat() / max, Modifier.fillMaxWidth(), color = color, height = 8.dp, cell = 6.dp)
    }
}

@Composable
private fun UpcomingPanel(vm: MainViewModel, ledger: Ledger, today: LocalDate) {
    val c = Term.colors
    val horizon = today.plusDays(30)
    val planned = remember(ledger, today) {
        ledger.plans.filter { it.kind == PlanKind.PAYMENT }
            .mapNotNull { plan -> Due.upcoming(plan, today)?.takeIf { it <= horizon }?.let { Triple(plan.title, it, plan) } }
            .sortedBy { it.second }
    }
    val found by computed(ledger, today) {
        Insights.recurring(ledger, today).filter { it.next >= today.minusDays(7) && it.next <= horizon }.sortedBy { it.next }
    }
    Panel(tr("ближайшие 30 дней", "next 30 days")) {
        if (planned.isEmpty() && found.orEmpty().isEmpty()) {
            TText(tr("регулярных платежей не видно", "no regular payments in sight"), color = c.faint, size = 12.sp)
        }
        planned.forEach { (title, date, plan) ->
            val currency = ledger.accountById[plan.accountId]?.currency ?: ledger.mainCurrency
            StatLine(title, Money.format(plan.amount, currency, cents = false), hint = Dates.short(date, today))
        }
        found.orEmpty().forEach { r ->
            StatLine("~ ${r.label}", Money.format(r.amount, ledger.mainCurrency, cents = false), hint = Dates.short(maxOf(r.next, today), today))
        }
        if (found.orEmpty().isNotEmpty()) {
            TText(tr("~ найдено по истории, не запланировано", "~ spotted in history, not planned"), color = c.faint, size = 10.sp)
        }
        TermButton(
            tr("регулярные платежи", "regular payments"),
            { vm.open(Screen.Plans(PlanKind.PAYMENT)) }, Modifier.fillMaxWidth().padding(top = 8.dp),
        )
    }
}

private val CUTS = listOf(0, 10, 25, 50, 100)

/** "What if I spent less here?" */
@Composable
private fun SimulatorPanel(ledger: Ledger, today: LocalDate) {
    val c = Term.colors
    val cur = ledger.mainCurrency
    val data by computed(ledger, today) {
        val from = maxOf(Stats.dataSpan(ledger, today).from, today.minusDays(89))
        val days = Span(from, today).days.coerceAtLeast(30)
        Stats.byCategory(ledger, Span(from, today), TxType.EXPENSE).take(6).map { it.categoryId to it.amount * 30 / days }
    }
    var cuts by rememberSaveable { mutableStateOf(listOf(0, 0, 0, 0, 0, 0)) }
    val list = data ?: return Loading()
    if (list.isEmpty()) return
    val monthly = list.mapIndexed { i, (_, amount) -> amount * cuts[i] / 100 }.sum()
    Panel(tr("а что, если сократить?", "what if you cut back?")) {
        list.forEachIndexed { i, (id, amount) ->
            Column(Modifier.padding(vertical = 4.dp)) {
                StatLine(ledger.categoryName(id), Money.format(amount, cur, cents = false) + tr("/мес", "/mo"))
                ChipRow(CUTS, cuts[i], { if (it == 0) "0" else "−$it%" }, { value ->
                    cuts = cuts.toMutableList().also { it[i] = value }
                })
            }
        }
        Spacer(Modifier.height(8.dp))
        StatLine(tr("экономия в месяц", "saved a month"), Money.format(monthly, cur, cents = false), valueColor = c.ok)
        StatLine(tr("экономия за год", "saved a year"), Money.format(monthly * 12, cur, cents = false), valueColor = c.ok)
    }
}

@Composable
private fun TrendsPage(vm: MainViewModel, ledger: Ledger, today: LocalDate) {
    val c = Term.colors
    val cur = ledger.mainCurrency
    val data by computed(ledger, today) {
        Insights.trends(ledger, today) to Stats.monthly(ledger, YearMonth.from(today), 12)
    }
    val value = data ?: return Loading()
    val (trends, months) = value
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val full = months.dropLast(1).filter { it.second > 0 }
        if (full.size >= 2) {
            val recent = full.takeLast(3).map { it.second }.average().toLong()
            val earlier = full.dropLast(3).takeLast(6).map { it.second }
            Panel(tr("общая тенденция", "overall")) {
                StatLine(tr("в месяц, последние ${minOf(3, full.size)}", "a month, last ${minOf(3, full.size)}"), Money.format(recent, cur, cents = false))
                if (earlier.isNotEmpty()) {
                    val before = earlier.average().toLong()
                    val change = Stats.change(recent, before) ?: 0
                    StatLine(tr("раньше", "before that"), Money.format(before, cur, cents = false))
                    TText(
                        when {
                            change > 10 -> tr("▲ траты растут: +$change%", "▲ spending is rising: +$change%")
                            change < -10 -> tr("▼ траты снижаются: $change%", "▼ spending is falling: $change%")
                            else -> tr("≈ траты держатся ровно", "≈ spending is steady")
                        },
                        color = when {
                            change > 10 -> c.warn
                            change < -10 -> c.ok
                            else -> c.info
                        },
                        bold = true, modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
        if (trends.isEmpty()) {
            Empty(tr("для тенденций нужно хотя бы\nдва месяца истории", "trends need at least\ntwo months of history"))
            return@Column
        }
        listOf(true, false).forEach { up ->
            val list = trends.filter { if (up) it.delta > 0 else it.delta < 0 }.take(8)
            if (list.isEmpty()) return@forEach
            Panel(if (up) tr("▲ растут", "▲ rising") else tr("▼ снижаются", "▼ falling"), trailing = tr("30 дней / обычно", "30 days / usual")) {
                list.forEach { t ->
                    Row(
                        Modifier.fillMaxWidth().clip(PanelShape).clickable { vm.open(Screen.CategoryView(t.categoryId)) }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CategoryTile(ledger.categoryById[t.categoryId], 32.dp)
                        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                            TText(ledger.categoryName(t.categoryId), size = 13.sp, maxLines = 1)
                            TText("${Money.short(t.now)} / ${Money.short(t.usual)}", color = c.faint, size = 11.sp)
                        }
                        Sparkline(t.months, if (up) c.warn else c.ok)
                        Column(Modifier.width(66.dp), horizontalAlignment = Alignment.End) {
                            TText((if (up) "+" else "−") + Money.short(Math.abs(t.delta)), color = if (up) c.warn else c.ok, bold = true, size = 13.sp)
                            Stats.change(t.now, t.usual)?.let { TText("${if (it > 0) "+" else ""}$it%", color = c.faint, size = 10.sp) }
                        }
                    }
                }
            }
        }
        TText(tr("графики — 6 полных месяцев", "lines show 6 full months"), color = c.faint, size = 10.sp)
    }
}

@Composable
private fun HabitsPage(vm: MainViewModel, ledger: Ledger, today: LocalDate) {
    val c = Term.colors
    val cur = ledger.mainCurrency
    val data by computed(ledger, today) {
        Triple(Insights.recurring(ledger, today), Insights.habits(ledger, today), Insights.anomalies(ledger, today))
    }
    val value = data ?: return Loading()
    val (recurring, habits, anomalies) = value
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel(
            tr("повторяющиеся платежи", "recurring"),
            trailing = if (recurring.isNotEmpty()) "≈ " + Money.short(recurring.sumOf { it.perMonth }) + tr("/мес", "/mo") else null,
        ) {
            if (recurring.isEmpty()) TText(tr("не найдены", "none found"), color = c.faint, size = 12.sp)
            recurring.take(12).forEach { r ->
                Column(
                    Modifier.fillMaxWidth().clip(PanelShape)
                        .clickable { vm.showLog(LogFilter(categories = setOf(r.categoryId), text = if (r.label == ledger.categoryName(r.categoryId)) "" else r.label)) }
                        .padding(vertical = 4.dp),
                ) {
                    StatLine(r.label, Money.format(r.amount, cur, cents = false))
                    TText(
                        (if (r.everyDays == 7) tr("раз в неделю", "weekly") else tr("раз в месяц", "monthly")) +
                            " · ×${r.times} · " + tr("в последний раз ", "last ") + Dates.short(r.last, today),
                        color = c.faint, size = 11.sp,
                    )
                }
            }
        }
        Panel(tr("частые траты за 90 дней", "frequent, 90 days")) {
            if (habits.isEmpty()) TText(tr("нет описаний, повторившихся 6+ раз", "nothing repeated 6+ times"), color = c.faint, size = 12.sp)
            habits.take(12).forEach { h ->
                Column(
                    Modifier.fillMaxWidth().clip(PanelShape)
                        .clickable { vm.showLog(LogFilter(text = h.label.lowercase(), categories = setOf(h.categoryId))) }
                        .padding(vertical = 4.dp),
                ) {
                    StatLine(h.label, Money.format(h.total, cur, cents = false))
                    Row {
                        TText(
                            "${plural(h.times, "раз", "раза", "раз", "time")} · ≈ ${Money.short(h.perMonth)}" + tr("/мес", "/mo") + " · " + ledger.categoryName(h.categoryId),
                            color = c.faint, size = 11.sp, modifier = Modifier.weight(1f), maxLines = 1,
                        )
                        h.necessity?.let { TText(tr("н ", "n ") + oneDecimal(it), color = c.necessity(Math.round(it).toInt()), size = 11.sp) }
                    }
                }
            }
        }
        Panel(tr("необычно крупные, 45 дней", "unusually large, 45 days")) {
            if (anomalies.isEmpty()) TText(tr("таких нет", "none"), color = c.faint, size = 12.sp)
            anomalies.take(8).forEach { a ->
                OperationRow(a.tx, ledger, compact = false) { vm.edit(a.tx) }
                TText(
                    tr("обычно здесь около ", "usually about ") + Money.format(a.typical, cur, cents = false),
                    color = c.faint, size = 10.sp,
                )
            }
        }
    }
}

@Composable
private fun HealthPage(vm: MainViewModel, ledger: Ledger, today: LocalDate) {
    val c = Term.colors
    val cur = ledger.mainCurrency
    val data by computed(ledger, today) {
        Insights.health(ledger, today) to listOf(30, 90, 365).map { days ->
            val span = Span(today.minusDays(days - 1L), today)
            Triple(days, Stats.totals(ledger, span), Stats.necessity(ledger, span))
        }
    }
    val value = data ?: return Loading()
    val (health, windows) = value
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel(tr("финансовое здоровье", "financial health"), trailing = tr("90 дней", "90 days")) {
            if (health == null) {
                TText(tr("нужно хотя бы 10 расходов за 90 дней", "needs at least 10 expenses in 90 days"), color = c.faint, size = 12.sp)
            } else {
                Row(verticalAlignment = Alignment.Bottom) {
                    BigText("${health.score}", color = c.score(health.score))
                    TText(" / 100", color = c.dim, size = 16.sp)
                }
                Spacer(Modifier.height(10.dp))
                BlockBar(health.score / 100f, Modifier.fillMaxWidth(), color = c.score(health.score))
                Spacer(Modifier.height(10.dp))
                health.parts.forEach { part ->
                    Column(Modifier.padding(vertical = 4.dp)) {
                        StatLine(part.name, "${part.score}", valueColor = c.score(part.score))
                        BlockBar(part.score / 100f, Modifier.fillMaxWidth(), color = c.score(part.score), height = 6.dp, cell = 5.dp)
                        TText(part.detail, color = c.faint, size = 11.sp)
                    }
                }
                TText(tr("среднее из показателей, для которых есть данные", "the average of the parts that have data"), color = c.faint, size = 10.sp)
            }
        }
        windows.forEach { (days, t, n) ->
            Panel(tr("за ${daysCount(days)}", "last $days days")) {
                StatLine(tr("доходы", "income"), Money.format(t.income, cur, cents = false), valueColor = c.income)
                StatLine(tr("расходы", "expense"), Money.format(t.expense, cur, cents = false), valueColor = c.expense)
                StatLine(tr("остаток", "net"), Money.signed(t.net, cur, cents = false), valueColor = if (t.net >= 0) c.ok else c.err)
                t.savingsRate?.let { StatLine(tr("отложено из дохода", "income kept"), "$it%") }
                StatLine(tr("индекс необходимости", "necessity index"), n.index?.let { oneDecimal(it) + " / 10" } ?: "—")
                StatLine(tr("можно было не тратить", "avoidable"), Money.format(n.avoidable, cur, cents = false), valueColor = c.warn)
            }
        }
    }
}
