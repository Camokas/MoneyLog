package dev.moneylog.ui

import androidx.compose.ui.semantics.Role
import dev.moneylog.core.daysCount
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.moneylog.MainViewModel
import dev.moneylog.core.Account
import dev.moneylog.core.Advice
import dev.moneylog.core.Dates
import dev.moneylog.core.Due
import dev.moneylog.core.DueItem
import dev.moneylog.core.Insights
import dev.moneylog.core.Ledger
import dev.moneylog.core.Money
import dev.moneylog.core.Op
import dev.moneylog.core.Period
import dev.moneylog.core.PeriodKind
import dev.moneylog.core.PlanKind
import dev.moneylog.core.Span
import dev.moneylog.core.Stats
import dev.moneylog.core.TxType
import dev.moneylog.core.categoryName
import dev.moneylog.core.name
import dev.moneylog.core.tr
import dev.moneylog.data.HomeMode
import dev.moneylog.ui.charts.Donut
import dev.moneylog.ui.charts.Segment
import dev.moneylog.ui.kit.BigText
import dev.moneylog.ui.kit.BlockBar
import dev.moneylog.ui.kit.ButtonKind
import dev.moneylog.ui.kit.CalendarDialog
import dev.moneylog.ui.kit.ChoiceDialog
import dev.moneylog.ui.kit.ChipRow
import dev.moneylog.ui.kit.Navigator
import dev.moneylog.ui.kit.Panel
import dev.moneylog.ui.kit.PanelShape
import dev.moneylog.ui.kit.TText
import dev.moneylog.ui.kit.Term
import dev.moneylog.ui.kit.TermButton
import kotlinx.coroutines.flow.drop
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Days after which the home screen asks for a new backup. */
private const val BACKUP_EVERY = 14

private val HOME_PERIODS = listOf(
    PeriodKind.ALL, PeriodKind.DAY, PeriodKind.WEEK, PeriodKind.MONTH, PeriodKind.YEAR, PeriodKind.CUSTOM,
)

@Composable
fun HomeScreen(vm: MainViewModel, ledger: Ledger, today: LocalDate) {
    val settings by vm.prefs.settings.collectAsStateWithLifecycle()
    val sync by vm.online.sync.status.collectAsStateWithLifecycle()
    val update by vm.online.update.collectAsStateWithLifecycle()
    val skipped by vm.online.skipped.collectAsStateWithLifecycle()
    val chart = settings.homeMode == HomeMode.CHART
    val firstDay = vm.firstDay
    val accountId = vm.homeAccount?.takeIf { id -> ledger.accountById[id]?.removed == false }
    // "All time" makes a poor pie: the chart falls back to the chosen default period.
    val period = if (chart && vm.homePeriod.kind == PeriodKind.ALL) {
        vm.homePeriod.copy(kind = vm.defaultPeriodKind())
    } else {
        vm.homePeriod
    }
    val span = period.span(firstDay)

    val ops = remember(ledger, accountId, span, settings.showAdjustments) {
        val txs: List<Op> = ledger.txs.filter {
            it.date in span && (accountId == null || it.accountId == accountId) &&
                (settings.showAdjustments || !it.isAdjustment)
        }
        val transfers: List<Op> = ledger.transfers.filter {
            it.date in span && (accountId == null || it.fromId == accountId || it.toId == accountId)
        }
        txs + transfers
    }
    val rows = remember(ops) { groupByDay(ops) }
    val due = remember(ledger, today) { Due.waiting(ledger, today) }
    var pickDay by rememberSaveable { mutableStateOf(0) }

    ScreenList(
        command = "moneylog status",
        trailing = Dates.short(today, today),
        bottom = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TermButton(
                    tr("+ новая операция", "+ new entry"),
                    { vm.newOperation() },
                    Modifier.weight(1f).testTag("new"),
                    kind = ButtonKind.PRIMARY,
                    size = 15.sp,
                )
                TermButton(
                    tr("поиск", "find"),
                    { vm.showLog(LogFilter(accounts = setOfNotNull(accountId))) },
                    Modifier.testTag("search"),
                )
            }
        },
    ) {
        item(key = "accounts", contentType = "accounts") { AccountCards(vm, ledger, accountId) }
        item(key = "actions", contentType = "actions") {
            val c = Term.colors
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TermButton(tr("+ доход", "+ income"), { vm.newOperation(DraftKind.INCOME, accountId) }, Modifier.weight(1f).testTag("income"), color = c.income)
                TermButton(tr("− расход", "− expense"), { vm.newOperation(DraftKind.EXPENSE, accountId) }, Modifier.weight(1f).testTag("expense"), color = c.expense)
                if (ledger.activeAccounts.size > 1) {
                    TermButton("⇄", { vm.newOperation(DraftKind.TRANSFER, accountId) }, Modifier.widthIn(min = 56.dp).testTag("transfer"), color = c.info)
                }
            }
        }
        if (due.isNotEmpty()) {
            item(key = "due", contentType = "due") { DuePanel(vm, ledger, due, today) }
        }
        if (sync.connected && sync.blocked) {
            item(key = "sync-choice") {
                Notice(
                    if (sync.passwordNeeded) {
                        tr("[warn] для синхронизации нужен пароль →", "[warn] the sync needs a password →")
                    } else {
                        tr("[warn] синхронизация ждёт вашего решения →", "[warn] the sync waits for your decision →")
                    },
                    Term.colors.warn, "sync-choice",
                ) { vm.open(Screen.Settings(SettingsPage.SYNC)) }
            }
        }
        val offered = releaseOf(update)?.takeIf { it.version != skipped }
        if (offered != null) {
            item(key = "update") {
                Notice(
                    tr("[new] доступна версия ${offered.version} →", "[new] version ${offered.version} is available →"),
                    Term.colors.accent, "update-notice",
                ) { vm.open(Screen.Settings(SettingsPage.UPDATES)) }
            }
        }
        // A synced ledger is a copy off the phone, just like a saved file.
        val copied = maxOf(
            settings.lastBackup,
            if (sync.lastSync == 0L) 0L else Instant.ofEpochMilli(sync.lastSync).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay(),
        )
        val age = if (copied == 0L) null else today.toEpochDay() - copied
        if (!ledger.isEmpty && (age == null || age >= BACKUP_EVERY)) {
            item(key = "backup", contentType = "backup") { BackupReminder(vm, age?.toInt()) }
        }
        if (ledger.isEmpty) {
            item(key = "start") { StartPanel(vm, ledger.mainCurrency) }
        } else if (settings.homeTips) {
            item(key = "month", contentType = "month") { MonthPanel(vm, ledger, today) }
        }
        item(key = "period", contentType = "period") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChipRow(
                        listOf(HomeMode.LIST, HomeMode.CHART),
                        settings.homeMode,
                        { if (it == HomeMode.LIST) tr("список операций", "list") else tr("круг по категориям", "chart") },
                        { mode -> vm.prefs.update { it.copy(homeMode = mode) } },
                        Modifier.weight(1f),
                    )
                }
                ChipRow(
                    if (chart) HOME_PERIODS - PeriodKind.ALL else HOME_PERIODS,
                    period.kind,
                    { it.label },
                    { kind ->
                        vm.homePeriod = if (kind == PeriodKind.CUSTOM) {
                            pickDay = 1
                            period
                        } else {
                            Period(kind, today)
                        }
                    },
                    fill = false,
                )
                if (period.kind != PeriodKind.ALL) {
                    Navigator(
                        period.title(today, firstDay),
                        onPrevious = { vm.homePeriod = period.shift(-1, firstDay) },
                        onNext = { vm.homePeriod = period.shift(1, firstDay) },
                        onTitle = if (period.kind == PeriodKind.CUSTOM) {
                            { pickDay = 1 }
                        } else {
                            { vm.homePeriod = Period(period.kind, today) }
                        },
                    )
                }
            }
        }
        if (chart) {
            item(key = "donut", contentType = "donut") { HomeDonut(vm, ledger, span, accountId, settings.chartPercent) }
        } else if (rows.isEmpty()) {
            item(key = "empty") {
                Empty(tr("за этот период операций нет", "no operations in this period"))
            }
        } else {
            operationRows(rows, ledger, today, settings.compactList) { vm.edit(it) }
        }
    }

    if (ledger.isEmpty && !ledger.mainCurrencyLocked && !settings.currencyAsked) {
        val done = { vm.prefs.update { it.copy(currencyAsked = true) } }
        ChoiceDialog(
            tr("основная валюта", "main currency"), Money.CODES, ledger.mainCurrency,
            { "$it  ${Money.symbol(it).takeIf { s -> s != it }.orEmpty()}" },
            { code ->
                done()
                vm.change { setMainCurrency(code) }
            },
            done,
        )
    }
    if (pickDay != 0) {
        var from by rememberSaveable { mutableStateOf(span.from.coerceAtLeast(today.minusYears(20)).toEpochDay()) }
        val first = pickDay == 1
        CalendarDialog(
            selected = if (first) LocalDate.ofEpochDay(from).coerceAtMost(today) else today,
            today = today,
            marked = { false },
            title = if (first) tr("начало периода", "from") else tr("конец периода", "to"),
            firstDay = firstDay,
            onPick = { picked ->
                if (first) {
                    from = picked.toEpochDay()
                    pickDay = 2
                } else {
                    val start = LocalDate.ofEpochDay(from)
                    val custom = Span(minOf(start, picked), maxOf(start, picked))
                    vm.homePeriod = Period(PeriodKind.CUSTOM, custom.to, custom)
                    pickDay = 0
                }
            },
            onDismiss = { pickDay = 0 },
        )
    }
}

/** Swipeable cards: all accounts together, then each account. */
@Composable
private fun AccountCards(vm: MainViewModel, ledger: Ledger, selected: String?) {
    val accounts = ledger.activeAccounts
    val ids: List<String?> = listOf<String?>(null) + accounts.map { it.uid }
    val pages = ids.size + 1 // the last one adds an account
    val start = ids.indexOf(selected).coerceAtLeast(0)
    val pager = rememberPagerState(initialPage = start) { pages }
    LaunchedEffect(pager, ids) {
        // The first value is the page the cards started on, not a choice; scrolling to the
        // account that is already selected changes nothing either.
        snapshotFlow { pager.settledPage }.drop(1).collect { page ->
            if (page < ids.size && vm.homeAccount != ids[page]) vm.chooseHomeAccount(ids[page])
        }
    }
    // The choice may come from elsewhere, e.g. after start-up.
    LaunchedEffect(selected, ids) {
        val index = ids.indexOf(selected)
        if (index >= 0 && pager.settledPage != index && !pager.isScrollInProgress && pager.currentPage < ids.size) {
            pager.scrollToPage(index)
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalPager(
            state = pager,
            contentPadding = PaddingValues(horizontal = if (pages > 1) 14.dp else 0.dp),
            pageSpacing = 8.dp,
            modifier = Modifier.testTag("accounts"),
        ) { page ->
            when {
                page == 0 -> TotalCard(vm, ledger)
                page < ids.size -> AccountCard(vm, ledger, accounts[page - 1])
                else -> AddCard(vm)
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            repeat(pages) { i ->
                Box(
                    Modifier
                        .size(width = if (i == pager.currentPage) 14.dp else 6.dp, height = 6.dp)
                        .background(if (i == pager.currentPage) Term.colors.accent else Term.colors.border),
                )
            }
        }
    }
}

private val CARD_HEIGHT = 150.dp

@Composable
private fun BalanceDigits(amount: Long, currency: String, color: Color) {
    val c = Term.colors
    val whole = Money.number(amount - amount % 100).replace(',', ' ')
    Row(verticalAlignment = Alignment.Bottom) {
        BigText(whole, Modifier.weight(1f, fill = false), color = color, pixel = 8.dp)
        Column(Modifier.padding(start = 8.dp)) {
            TText(Money.symbol(currency), color = color, size = 20.sp, bold = true)
            val cents = Math.abs(amount % 100)
            if (cents != 0L) TText(",${cents.toString().padStart(2, '0')}", color = c.dim, size = 12.sp)
        }
    }
}

@Composable
private fun TotalCard(vm: MainViewModel, ledger: Ledger) {
    val c = Term.colors
    val total = ledger.totalBalance()
    val reserve = ledger.activeAccounts.filter { it.ignoreInBalance }
        .sumOf { ledger.convert(it.balance, it.currency, ledger.mainCurrency) ?: 0 }
    Panel(
        tr("все счета", "all accounts"),
        trailing = tr("счета →", "accounts →"),
        onClick = { vm.open(Screen.Accounts) },
    ) {
        Column(Modifier.height(CARD_HEIGHT - 40.dp), verticalArrangement = Arrangement.SpaceBetween) {
            BalanceDigits(total, ledger.mainCurrency, if (total < 0) c.expense else c.accent)
            Column {
                TText(
                    if (reserve != 0L) {
                        tr("ещё на резервных счетах: ", "set aside elsewhere: ") + Money.format(reserve, ledger.mainCurrency, cents = false)
                    } else {
                        tr("сумма по всем счетам", "sum of all accounts")
                    },
                    color = c.dim, size = 12.sp, maxLines = 1,
                )
                val missing = ledger.currenciesWithoutRate()
                if (missing.isNotEmpty()) {
                    TText(tr("[warn] нет курса: ", "[warn] no rate: ") + missing.joinToString(), color = c.warn, size = 11.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun AccountCard(vm: MainViewModel, ledger: Ledger, account: Account) {
    val c = Term.colors
    Panel(
        account.name,
        trailing = if (account.ignoreInBalance) tr("вне общего", "not in total") else account.currency,
        borderColor = Color(account.color or 0xFF000000.toInt()),
        onClick = { vm.open(Screen.AccountView(account.uid)) },
    ) {
        Column(Modifier.height(CARD_HEIGHT - 40.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AccountTile(account, 30.dp)
                Spacer(Modifier.width(10.dp))
                BalanceDigits(account.balance, account.currency, if (account.balance < 0) c.expense else c.text)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val converted = if (account.currency != ledger.mainCurrency) {
                    ledger.convert(account.balance, account.currency, ledger.mainCurrency)
                } else {
                    null
                }
                TText(
                    converted?.let { "≈ " + Money.format(it, ledger.mainCurrency, cents = false) }.orEmpty(),
                    color = c.dim, size = 12.sp, modifier = Modifier.weight(1f), maxLines = 1,
                )
                TermButton(tr("график", "stats"), { vm.open(Screen.AccountView(account.uid)) }, size = 12.sp)
                TermButton(tr("изменить", "edit"), { vm.open(Screen.AccountEdit(account.uid)) }, size = 12.sp)
            }
        }
    }
}

@Composable
private fun AddCard(vm: MainViewModel) {
    Panel(tr("новый счёт", "new account"), onClick = { vm.open(Screen.AccountEdit(null)) }) {
        Box(Modifier.fillMaxWidth().height(CARD_HEIGHT - 40.dp), contentAlignment = Alignment.Center) {
            TText(tr("+ добавить счёт", "+ add account"), color = Term.colors.accent, size = 16.sp, bold = true)
        }
    }
}

/** Nothing runs in the background, so reminders wait on this screen. */
@Composable
private fun BackupReminder(vm: MainViewModel, daysAgo: Int?) {
    Notice(
        "[warn] " + if (daysAgo == null) {
            tr("копии вне приложения ещё нет →", "no copy outside the app yet →")
        } else {
            tr("последней копии уже ${daysCount(daysAgo)} →", "the last copy is ${daysCount(daysAgo)} old →")
        },
        Term.colors.warn, "backup-reminder",
    ) { vm.open(Screen.Settings(SettingsPage.DATA)) }
}

/** One tappable line on the home screen. */
@Composable
private fun Notice(text: String, color: Color, tag: String, onClick: () -> Unit) {
    TText(
        text,
        color = color, size = 12.sp,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, color.copy(alpha = 0.5f), PanelShape)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(tag)
            .padding(horizontal = 12.dp, vertical = 14.dp),
    )
}

@Composable
private fun StartPanel(vm: MainViewModel, currency: String) {
    val c = Term.colors
    Panel(tr("с чего начать", "getting started"), borderColor = c.accent.copy(alpha = 0.5f)) {
        TText(
            tr(
                "Загрузите бэкап — из «Budget: expense tracker» (.mybkp) или MoneyLog (.mlog) — либо начните с чистого листа кнопкой «новая операция».",
                "Import a backup — from “Budget: expense tracker” (.mybkp) or MoneyLog (.mlog) — or start fresh with “new entry”.",
            ),
            size = 13.sp,
        )
        Spacer(Modifier.height(12.dp))
        TermButton(
            tr("загрузить бэкап", "import a backup"),
            { vm.open(Screen.Settings(SettingsPage.DATA)) },
            Modifier.fillMaxWidth().testTag("start-import"),
            kind = ButtonKind.PRIMARY,
        )
        TermButton(
            tr("основная валюта: $currency", "main currency: $currency"),
            { vm.open(Screen.Settings(SettingsPage.RATES)) },
            Modifier.fillMaxWidth().padding(top = 8.dp),
        )
    }
}

@Composable
private fun MonthPanel(vm: MainViewModel, ledger: Ledger, today: LocalDate) {
    val c = Term.colors
    val data by computed(ledger, today) {
        val forecast = Insights.forecast(ledger, today)
        val income = Stats.totals(ledger, Span(today.withDayOfMonth(1), today)).income
        Triple(forecast, income, Advice.tips(ledger, today))
    }
    val hidden by vm.prefs.settings.collectAsStateWithLifecycle()
    Panel(
        tr("этот месяц", "this month"),
        trailing = tr("анализ →", "analysis →"),
        onClick = { vm.select(Tab.STAT) },
    ) {
        val value = data
        if (value == null) {
            TText("…", color = c.faint)
            Spacer(Modifier.height(36.dp))
            return@Panel
        }
        val (f, income, tips) = value
        val cur = ledger.mainCurrency
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Figure(Money.format(f.spent, cur, cents = false), tr("потрачено", "spent"), Modifier.weight(1f), c.expense)
            Figure(Money.format(income, cur, cents = false), tr("получено", "received"), Modifier.weight(1f), c.income)
            Figure(Money.format(f.expected, cur, cents = false), tr("прогноз трат", "forecast"), Modifier.weight(1f))
        }
        val budget = ledger.monthBudget
        val reference = if (budget > 0) budget else f.previousTotal
        if (reference > 0) {
            Spacer(Modifier.height(10.dp))
            val share = f.spent.toFloat() / reference
            BlockBar(
                share,
                Modifier.fillMaxWidth(),
                color = if (budget > 0 && f.spent > budget) c.err else if (f.expected > reference) c.warn else c.accent,
                mark = today.dayOfMonth.toFloat() / f.month.lengthOfMonth(),
            )
            TText(
                if (budget > 0) {
                    tr("бюджет ", "budget ") + Money.format(budget, cur, cents = false) + " · ${(share * 100).toInt()}%"
                } else {
                    val change = Stats.change(f.spent, f.previousSameDay)
                    if (change == null || today.dayOfMonth < 7) {
                        tr("прошлый месяц целиком: ", "last month in full: ") + Money.format(f.previousTotal, cur, cents = false)
                    } else {
                        val sign = if (change > 0) "+" else ""
                        "$sign$change% " + tr("к прошлому месяцу на этот день", "vs last month by this day")
                    }
                },
                color = c.faint, size = 11.sp, modifier = Modifier.padding(top = 4.dp),
            )
        }
        val top = tips.filter { it.id !in hidden.hiddenTips }.take(2)
        if (top.isNotEmpty()) Spacer(Modifier.height(8.dp))
        top.forEach { tip -> TipLine(tip.level, tip.title) }
    }
}

@Composable
private fun DuePanel(vm: MainViewModel, ledger: Ledger, due: List<DueItem>, today: LocalDate) {
    val c = Term.colors
    var all by rememberSaveable { mutableStateOf(false) }
    Panel(tr("ждут внимания", "waiting"), trailing = "${due.size}", borderColor = c.warn) {
        val shown = if (all) due else due.take(3)
        shown.forEach { item ->
            val plan = item.plan
            Column(Modifier.padding(vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        TText(plan.title.ifBlank { ledger.categoryName(plan.categoryId) }, size = 14.sp, maxLines = 1)
                        val detail = buildString {
                            append(Dates.relative(item.date, today) ?: Dates.short(item.date, today))
                            if (plan.kind == PlanKind.PAYMENT && plan.amount > 0) {
                                val currency = ledger.accountById[plan.accountId]?.currency ?: ledger.mainCurrency
                                append(" · ").append(Money.format(plan.amount, currency))
                            } else if (plan.text.isNotBlank()) {
                                append(" · ").append(plan.text)
                            }
                        }
                        TText(detail, color = c.dim, size = 11.sp, maxLines = 2)
                    }
                    Spacer(Modifier.width(8.dp))
                    TermButton("×", { vm.skip(item) }, Modifier.semantics { contentDescription = tr("пропустить", "skip") }, size = 16.sp)
                    Spacer(Modifier.width(6.dp))
                    TermButton(
                        if (plan.kind == PlanKind.PAYMENT) tr("внести", "add") else "ok",
                        {
                            if (plan.kind == PlanKind.PAYMENT || plan.type != null) vm.settle(item) else vm.skip(item)
                        },
                        size = 12.sp, kind = ButtonKind.PRIMARY,
                    )
                }
            }
        }
        if (due.size > 3) {
            TText(
                if (all) tr("свернуть", "show less") else tr("ещё ${due.size - 3} →", "${due.size - 3} more →"),
                color = c.accent, size = 12.sp,
                modifier = Modifier.fillMaxWidth().clip(PanelShape).clickable { all = !all }.padding(vertical = 8.dp),
                align = TextAlign.Center,
            )
        }
    }
}

/** The ring of categories with the expense / income switch in the middle. */
@Composable
private fun HomeDonut(vm: MainViewModel, ledger: Ledger, span: Span, accountId: String?, percent: Boolean) {
    val c = Term.colors
    val scope = dev.moneylog.core.Scope(accountId, includeExcluded = true)
    val type = if (vm.homeIncome) TxType.INCOME else TxType.EXPENSE
    val shares = remember(ledger, span, accountId, type) { Stats.byCategory(ledger, span, type, scope) }
    val totals = remember(ledger, span, accountId) { Stats.totals(ledger, span, scope) }
    Column {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Donut(
                shares.map { Segment(it.amount, categoryColor(ledger, it.categoryId)) },
                Modifier.width(230.dp),
                thickness = 28.dp,
                key = Triple(span, type, accountId),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    DonutSide(tr("расходы", "expense"), totals.expense, ledger.mainCurrency, !vm.homeIncome, c.expense) { vm.homeIncome = false }
                    Box(Modifier.padding(vertical = 4.dp).width(80.dp).height(1.dp).background(c.border))
                    DonutSide(tr("доходы", "income"), totals.income, ledger.mainCurrency, vm.homeIncome, c.income) { vm.homeIncome = true }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            TText(
                tr("итого ", "net ") + Money.signed(totals.net, ledger.mainCurrency),
                color = c.dim, size = 12.sp, modifier = Modifier.weight(1f),
            )
            TermButton(if (percent) "%" else Money.symbol(ledger.mainCurrency), { vm.prefs.update { it.copy(chartPercent = !it.chartPercent) } }, size = 13.sp)
        }
        if (shares.isEmpty()) Empty(tr("за этот период операций нет", "no operations in this period"))
        shares.forEach { share ->
            CategoryShareRow(ledger, share, percent) {
                vm.showLog(
                    LogFilter(
                        categories = setOf(share.categoryId),
                        accounts = setOfNotNull(accountId),
                        periodKind = PeriodKind.CUSTOM,
                        custom = span,
                    ),
                )
            }
        }
    }
}

@Composable
private fun DonutSide(label: String, amount: Long, currency: String, selected: Boolean, color: Color, onClick: () -> Unit) {
    val c = Term.colors
    Column(
        Modifier
            .width(130.dp)
            .clip(PanelShape)
            .border(1.dp, if (selected) color.copy(alpha = 0.6f) else Color.Transparent, PanelShape)
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TText(label, color = if (selected) color else c.faint, size = 12.sp)
        TText(Money.format(amount, currency, cents = false), color = if (selected) c.text else c.faint, size = if (selected) 18.sp else 13.sp, bold = selected, maxLines = 1)
    }
}
