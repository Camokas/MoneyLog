package dev.moneylog.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.moneylog.core.Reason
import dev.moneylog.core.Suggest
import dev.moneylog.core.Suggestion
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.moneylog.MainViewModel
import dev.moneylog.Toast
import dev.moneylog.core.Calc
import dev.moneylog.core.Category
import dev.moneylog.core.Dates
import dev.moneylog.core.Insights
import dev.moneylog.core.Ledger
import dev.moneylog.core.Money
import dev.moneylog.core.Necessity
import dev.moneylog.core.Op
import dev.moneylog.core.Stats
import dev.moneylog.core.Tx
import dev.moneylog.core.TxType
import dev.moneylog.core.name
import dev.moneylog.core.tr
import dev.moneylog.data.CategoryOrder
import dev.moneylog.data.Photos
import dev.moneylog.ui.kit.ButtonKind
import dev.moneylog.ui.kit.CalendarDialog
import dev.moneylog.ui.kit.Chip
import dev.moneylog.ui.kit.ChipRow
import dev.moneylog.ui.kit.ChoiceDialog
import dev.moneylog.ui.kit.ConfirmDialog
import dev.moneylog.ui.kit.Keypad
import dev.moneylog.ui.kit.Panel
import dev.moneylog.ui.kit.PanelShape
import dev.moneylog.ui.kit.RatingBar
import dev.moneylog.ui.kit.TText
import dev.moneylog.ui.kit.Term
import dev.moneylog.ui.kit.TermButton
import dev.moneylog.ui.kit.TermField
import dev.moneylog.ui.kit.TextDialog
import java.io.File
import java.time.LocalDate

private const val COLUMNS = 5
private const val FOLDED_ROWS = 3

@Composable
fun EditorScreen(vm: MainViewModel, ledger: Ledger, today: LocalDate) {
    val d = vm.draft ?: return
    val settings by vm.prefs.settings.collectAsStateWithLifecycle()
    val c = Term.colors
    val focus = LocalFocusManager.current
    val keyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var leaving by rememberSaveable { mutableStateOf(false) }
    val existing: Op? = d.uid?.let { ledger.txById[it] ?: ledger.transferById[it] }

    /** Using anything below the amount hides the keypad. */
    fun elsewhere() {
        d.keypad = false
        focus.clearFocus()
    }

    Column(Modifier.fillMaxSize()) {
        Header(
            "moneylog " + if (d.isNew) "add" else "edit",
            onBack = { if (d.changed) leaving = true else vm.back() },
        )
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .testTag("editor")
                .padding(horizontal = SIDE, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (d.adjustment) {
                TText(tr("# корректировка баланса", "# balance adjustment"), color = c.dim)
            } else {
                ChipRow(
                    if (ledger.activeAccounts.size > 1 || d.kind == DraftKind.TRANSFER) {
                        DraftKind.entries
                    } else {
                        listOf(DraftKind.EXPENSE, DraftKind.INCOME)
                    }.filter { d.isNew || (it == DraftKind.TRANSFER) == (d.kind == DraftKind.TRANSFER) },
                    d.kind,
                    {
                        when (it) {
                            DraftKind.EXPENSE -> tr("расход", "expense")
                            DraftKind.INCOME -> tr("доход", "income")
                            DraftKind.TRANSFER -> tr("перевод", "transfer")
                        }
                    },
                    { kind ->
                        if (kind != d.kind) {
                            d.kind = kind
                            d.categoryId = null
                            d.necessity = null
                            d.field = AmountField.AMOUNT
                            if (kind == DraftKind.TRANSFER && (d.toId == null || d.toId == d.accountId)) {
                                d.toId = ledger.activeAccounts.firstOrNull { it.uid != d.accountId }?.uid
                            }
                        }
                    },
                )
            }

            AmountPanel(vm, d, ledger)

            if (d.kind == DraftKind.TRANSFER) {
                AccountPicker(tr("откуда", "from"), ledger, d.accountId) {
                    if (d.toId == it) d.toId = d.accountId
                    d.accountId = it
                    d.currency = null
                    d.received = ""
                }
                AccountPicker(tr("куда", "to"), ledger, d.toId) {
                    if (d.accountId == it) d.accountId = d.toId
                    d.toId = it
                    d.received = ""
                }
            } else {
                if (!d.adjustment) CategoryPicker(vm, d, ledger, settings.categoryOrder)
                AccountPicker(
                    if (d.kind == DraftKind.INCOME) tr("на счёт", "to account") else tr("со счёта", "from account"),
                    ledger, d.accountId,
                ) {
                    if (d.accountId != it) {
                        d.accountId = it
                        d.currency = null
                        d.onAccount = ""
                        d.inMain = ""
                        d.field = AmountField.AMOUNT
                    }
                }
            }

            if (d.kind == DraftKind.EXPENSE && !d.adjustment && settings.askNecessity) {
                NecessityPanel(d, ledger, today, ::elsewhere)
            }

            DatePanel(d, ledger, today, vm, ::elsewhere)

            CommentPanel(d, ledger, today, keyboardOpen, ::elsewhere)

            if (d.kind != DraftKind.TRANSFER && !d.adjustment) {
                TagsPanel(vm, d, ledger, ::elsewhere)
                PhotoPanel(vm, d, ledger, ::elsewhere)
            }

            if (existing != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TermButton(tr("удалить", "delete"), { confirmDelete = true }, Modifier.weight(1f).testTag("delete"), kind = ButtonKind.DANGER)
                    TermButton(tr("повторить сегодня", "repeat today"), { vm.duplicate(existing) }, Modifier.weight(1f))
                }
            }
            Spacer(Modifier.height(4.dp))
        }

        // Bottom: keypad (while typing the amount) and the actions.
        Column(Modifier.padding(start = SIDE, end = SIDE, top = 6.dp, bottom = 10.dp)) {
            AnimatedVisibility(
                visible = d.keypad && !keyboardOpen,
                enter = if (Term.prefs.animations) expandVertically() else EnterTransition.None,
                exit = if (Term.prefs.animations) shrinkVertically() else ExitTransition.None,
            ) {
                Keypad(
                    onKey = { key -> type(d) { Calc.press(it, key) } },
                    onClear = { type(d) { "" } },
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (d.isNew && d.planUid == null) {
                    TermButton(tr("+ ещё", "+ more"), { vm.saveDraft(another = true) }, Modifier.testTag("save-more"))
                } else {
                    TermButton(tr("отмена", "cancel"), { if (d.changed) leaving = true else vm.back() })
                }
                TermButton(
                    tr("сохранить ✓", "save ✓"),
                    {
                        focus.clearFocus()
                        vm.saveDraft()
                    },
                    Modifier.weight(1f).testTag("save"),
                    kind = ButtonKind.PRIMARY,
                    size = 15.sp,
                )
            }
        }
    }

    if (confirmDelete && existing != null) {
        ConfirmDialog(
            title = "rm",
            message = tr("Удалить операцию? Баланс счёта пересчитается.", "Delete this operation? The balance will update."),
            confirm = tr("удалить", "delete"),
            onConfirm = {
                confirmDelete = false
                vm.delete(existing)
            },
            onDismiss = { confirmDelete = false },
            danger = true,
        )
    }
    if (leaving) {
        ConfirmDialog(
            title = tr("выйти", "leave"),
            message = tr("Введённое не сохранено. Закрыть без сохранения?", "Nothing is saved yet. Close anyway?"),
            confirm = tr("закрыть", "close"),
            onConfirm = {
                leaving = false
                vm.back()
            },
            onDismiss = { leaving = false },
            danger = true,
        )
    }
}

/** Changes the number the keypad is attached to. */
private fun type(d: EditorDraft, change: (String) -> String) {
    when (d.field) {
        AmountField.AMOUNT -> {
            d.amount = change(d.amount)
            // Converted amounts follow the new sum again.
            d.onAccount = ""
            d.inMain = ""
            d.received = ""
        }
        AmountField.ON_ACCOUNT -> d.onAccount = change(d.onAccount)
        AmountField.IN_MAIN -> d.inMain = change(d.inMain)
        AmountField.RECEIVED -> d.received = change(d.received)
    }
}

@Composable
private fun AmountPanel(vm: MainViewModel, d: EditorDraft, ledger: Ledger) {
    val c = Term.colors
    val account = ledger.accountById[d.accountId]
    val currency = d.currency ?: account?.currency ?: ledger.mainCurrency
    val color = when (d.kind) {
        DraftKind.EXPENSE -> c.expense
        DraftKind.INCOME -> c.income
        DraftKind.TRANSFER -> c.info
    }
    var pickCurrency by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current

    fun attach(field: AmountField) {
        focus.clearFocus()
        if (d.field == field) {
            d.keypad = !d.keypad
        } else {
            d.field = field
            d.keypad = true
        }
    }

    Panel(tr("сумма", "amount"), borderColor = if (d.keypad && d.field == AmountField.AMOUNT) color else c.border) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier
                    .weight(1f)
                    .clip(PanelShape)
                    .clickable { attach(AmountField.AMOUNT) }
                    .testTag("amount")
                    .padding(vertical = 4.dp),
            ) {
                val expression = d.amount
                TText(
                    expression.ifEmpty { "0" },
                    color = if (expression.isEmpty()) c.faint else color,
                    size = if (expression.length > 14) 22.sp else 32.sp,
                    bold = true,
                    maxLines = 2,
                )
                if (Calc.hasOperator(expression)) {
                    val result = Calc.evaluate(expression)
                    TText("= " + (result?.let { Money.number(it) } ?: "?"), color = c.dim, size = 14.sp)
                }
            }
            TermButton(
                currency,
                { if (d.kind != DraftKind.TRANSFER && !d.adjustment) pickCurrency = true },
                Modifier.padding(start = 8.dp).testTag("currency"),
                enabled = d.kind != DraftKind.TRANSFER && !d.adjustment,
            )
        }
        if (d.kind != DraftKind.TRANSFER && account != null) {
            if (currency != account.currency) {
                val auto = Calc.evaluate(d.amount)?.let { ledger.convert(it, currency, account.currency) }
                Converted(
                    tr("спишется со счёта", "on the account"), account.currency, d.onAccount, auto,
                    d.keypad && d.field == AmountField.ON_ACCOUNT,
                ) { attach(AmountField.ON_ACCOUNT) }
            }
            if (currency != ledger.mainCurrency && account.currency != ledger.mainCurrency) {
                val auto = Calc.evaluate(d.amount)?.let { ledger.convert(it, currency, ledger.mainCurrency) }
                Converted(
                    tr("в основной валюте", "in main currency"), ledger.mainCurrency, d.inMain, auto,
                    d.keypad && d.field == AmountField.IN_MAIN,
                ) { attach(AmountField.IN_MAIN) }
            }
        }
        if (d.kind == DraftKind.TRANSFER) {
            val to = ledger.accountById[d.toId]
            if (account != null && to != null && account.currency != to.currency) {
                val auto = Calc.evaluate(d.amount)?.let { ledger.convert(it, account.currency, to.currency) }
                Converted(
                    tr("зачислится", "received"), to.currency, d.received, auto,
                    d.keypad && d.field == AmountField.RECEIVED,
                ) { attach(AmountField.RECEIVED) }
            }
        }
    }
    if (pickCurrency) {
        val used = (ledger.activeAccounts.map { it.currency } + ledger.mainCurrency).distinct()
        ChoiceDialog(
            tr("валюта операции", "currency"),
            (used + Money.CODES).distinct(),
            currency,
            { "$it  ${Money.symbol(it).takeIf { s -> s != it }.orEmpty()}" },
            {
                d.currency = it.takeIf { code -> code != account?.currency }
                d.onAccount = ""
                d.inMain = ""
                d.field = AmountField.AMOUNT
            },
            { pickCurrency = false },
        )
    }
}

@Composable
private fun Converted(label: String, currency: String, typed: String, auto: Long?, active: Boolean, onClick: () -> Unit) {
    val c = Term.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(PanelShape)
            .background(c.raised)
            .border(1.dp, if (active) c.accent else c.border, PanelShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TText(label, color = c.dim, size = 12.sp, modifier = Modifier.weight(1f))
        val text = when {
            typed.isNotEmpty() -> typed
            auto != null -> "≈ " + Money.number(auto)
            else -> tr("введите", "enter")
        }
        TText("$text ${Money.symbol(currency)}", color = if (typed.isEmpty() && auto == null) c.warn else c.text, size = 14.sp, bold = true)
    }
}

@Composable
private fun AccountPicker(title: String, ledger: Ledger, selected: String?, onPick: (String) -> Unit) {
    val c = Term.colors
    // A removed account stays visible while an old operation still points at it.
    val accounts = ledger.activeAccounts + listOfNotNull(ledger.accountById[selected]?.takeIf { it.removed })
    Panel(title) {
        // Opens with the chosen account in view.
        val state = rememberLazyListState(accounts.indexOfFirst { it.uid == selected }.coerceAtLeast(0))
        LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(accounts, key = { it.uid }) { account ->
                val chosen = account.uid == selected
                Row(
                    Modifier
                        .clip(PanelShape)
                        .background(if (chosen) c.accent.copy(alpha = 0.14f) else c.raised)
                        .border(1.dp, if (chosen) c.accent else c.border, PanelShape)
                        .semantics { this.selected = chosen }
                        .clickable { onPick(account.uid) }
                        .testTag("account:${account.uid}")
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AccountTile(account, 28.dp)
                    Column(Modifier.padding(start = 8.dp)) {
                        TText(account.name, color = if (chosen) c.accent else c.text, size = 12.sp, bold = chosen, maxLines = 1)
                        TText(Money.format(account.balance, account.currency), color = c.faint, size = 10.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryPicker(vm: MainViewModel, d: EditorDraft, ledger: Ledger, order: CategoryOrder) {
    val c = Term.colors
    val type = if (d.kind == DraftKind.INCOME) TxType.INCOME else TxType.EXPENSE
    var expanded by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    val all = remember(ledger, type, order) {
        val list = ledger.categoriesOf(type)
        if (order == CategoryOrder.FREQUENT) list.sortedByDescending { it.useCount } else list
    }
    val selected = ledger.categoryById[d.categoryId]
    val filtered = if (search.isBlank()) all else all.filter { it.name.contains(search.trim(), ignoreCase = true) }
    val capacity = COLUMNS * FOLDED_ROWS - 1
    var shown = if (expanded || search.isNotBlank()) filtered else filtered.take(capacity)
    // The chosen one must stay visible when the grid is folded.
    if (selected != null && selected !in shown && search.isBlank()) shown = listOf(selected) + shown.take(capacity - 1)

    Panel(tr("категория", "category"), trailing = selected?.name) {
        if (expanded && all.size > capacity) {
            TermField(search, { search = it }, hint = tr("поиск категории", "find a category"))
            Spacer(Modifier.height(8.dp))
        }
        val cells: List<Category?> = shown + listOf<Category?>(null)
        cells.chunked(COLUMNS).forEach { row ->
            Row {
                row.forEach { category ->
                    Box(Modifier.weight(1f)) {
                        if (category == null) {
                            Cell(tr("создать", "create"), false, { vm.open(Screen.CategoryEdit(null, type)) }) {
                                Box(Modifier.size(40.dp).border(1.dp, c.faint, PanelShape), contentAlignment = Alignment.Center) {
                                    TText("+", color = c.accent, size = 20.sp)
                                }
                            }
                        } else {
                            Cell(
                                category.name,
                                category.uid == d.categoryId,
                                {
                                    d.categoryId = category.uid
                                    search = ""
                                },
                                Modifier.testTag("category:${category.uid}"),
                            ) { CategoryTile(category, 40.dp) }
                        }
                    }
                }
                repeat(COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (all.size > capacity) {
            TText(
                if (expanded) tr("▲ свернуть", "▲ fold") else tr("▼ все категории (${all.size})", "▼ all categories (${all.size})"),
                color = c.accent, size = 12.sp, align = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().clip(PanelShape).clickable {
                    expanded = !expanded
                    search = ""
                }.testTag("more-categories").padding(vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun Cell(label: String, chosen: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, icon: @Composable () -> Unit) {
    val c = Term.colors
    Column(
        modifier
            .fillMaxWidth()
            .padding(1.dp)
            .clip(PanelShape)
            .background(if (chosen) c.accent.copy(alpha = 0.16f) else Color.Transparent)
            .border(1.dp, if (chosen) c.accent else Color.Transparent, PanelShape)
            .semantics { selected = chosen }
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        icon()
        TText(label, color = if (chosen) c.accent else c.dim, size = 9.5.sp, maxLines = 1, align = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun NecessityPanel(d: EditorDraft, ledger: Ledger, today: LocalDate, elsewhere: () -> Unit) {
    val c = Term.colors
    // What is usual here: the category's own setting, else how it was rated before.
    val usual = remember(ledger, d.categoryId) {
        val id = d.categoryId ?: return@remember null
        ledger.categoryById[id]?.necessity ?: ledger.txs.asSequence()
            .filter { it.categoryId == id && it.necessity != null }
            .take(20).map { it.necessity!!.toLong() }.toList()
            .takeIf { it.isNotEmpty() }?.let { Stats.median(it).toInt() }
    }
    val value = d.necessity
    Panel(tr("необходимость", "necessity"), trailing = value?.let { "$it/10" }) {
        TText(
            tr("Насколько нельзя было не потратить?", "How hard would it be not to spend this?"),
            color = c.dim, size = 12.sp,
        )
        Spacer(Modifier.height(8.dp))
        RatingBar(value, {
            elsewhere()
            d.necessity = it
        }, "necessity")
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TText(
                if (value != null) {
                    "> " + Necessity.word(value)
                } else {
                    tr("0 — прихоть · 10 — не избежать", "0 — whim · 10 — unavoidable")
                },
                color = if (value != null) c.necessity(value) else c.faint,
                size = 12.sp, modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            )
            if (value != null) {
                TermButton(tr("сброс", "clear"), { d.necessity = null }, size = 12.sp)
            } else if (usual != null) {
                TermButton(tr("обычно: $usual", "usual: $usual"), { elsewhere(); d.necessity = usual }, Modifier.testTag("usual"), size = 12.sp)
            }
        }
        if (value == null && ledger.categoryById[d.categoryId]?.necessity != null) {
            TText(
                tr("без оценки учтётся обычная для категории", "unrated counts as the category's usual"),
                color = c.faint, size = 10.sp,
            )
        }
    }
}

@Composable
private fun DatePanel(d: EditorDraft, ledger: Ledger, today: LocalDate, vm: MainViewModel, elsewhere: () -> Unit) {
    var calendar by rememberSaveable { mutableStateOf(false) }
    val quick = listOf(today, today.minusDays(1), today.minusDays(2))
    Panel(tr("дата", "date"), trailing = Dates.long(d.date)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            quick.forEach { date ->
                Chip(
                    if (date == today.minusDays(2)) Dates.short(date, today) else Dates.relative(date, today).orEmpty(),
                    d.date == date,
                    { elsewhere(); d.date = date },
                    Modifier.weight(1f),
                )
            }
            Chip(
                if (d.date in quick) tr("другая", "other") else Dates.short(d.date, today),
                d.date !in quick,
                { elsewhere(); calendar = true },
                Modifier.weight(1f).testTag("date-other"),
            )
        }
    }
    if (calendar) {
        val used = remember(ledger) { ledger.txs.mapTo(HashSet()) { it.date } }
        CalendarDialog(
            selected = d.date,
            today = today,
            marked = { it in used },
            firstDay = vm.firstDay,
            onPick = {
                d.date = it
                calendar = false
            },
            onDismiss = { calendar = false },
        )
    }
}

private fun reasonText(reason: Reason) = when (reason) {
    Reason.SIMILAR -> tr("похоже", "similar")
    Reason.CATEGORY -> tr("в этой категории", "in this category")
    Reason.FREQUENT -> tr("часто", "often")
    Reason.RECENT -> tr("недавно", "lately")
}

/**
 * The comment field. While it has the focus, a window under it offers comments written before:
 * the ones most like what is typed, otherwise those of the chosen category, used often or lately.
 */
@Composable
private fun CommentPanel(d: EditorDraft, ledger: Ledger, today: LocalDate, keyboardOpen: Boolean, elsewhere: () -> Unit) {
    val c = Term.colors
    var focused by remember { mutableStateOf(false) }
    val type = if (d.kind == DraftKind.INCOME) TxType.INCOME else TxType.EXPENSE
    val phrases = remember(ledger, type) { Suggest.index(ledger, type) }
    val suggestions = remember(focused, phrases, d.comment, d.categoryId, d.accountId, d.kind, today) {
        if (!focused || d.kind == DraftKind.TRANSFER) emptyList() else Suggest.rank(phrases, d.comment, d.categoryId, d.accountId, today)
    }
    val visible = suggestions.isNotEmpty()
    val requester = remember { BringIntoViewRequester() }
    // The window must not end up behind the keyboard.
    LaunchedEffect(visible, keyboardOpen) { if (visible) requester.bringIntoView() }

    Panel(tr("комментарий", "comment")) {
        Column(Modifier.bringIntoViewRequester(requester)) {
            TermField(
                d.comment,
                { d.comment = it },
                hint = tr("что и где", "what and where"),
                singleLine = false,
                maxLength = 500,
                onFocus = {
                    focused = it
                    if (it) d.keypad = false
                },
                modifier = Modifier.testTag("comment"),
            )
            AnimatedVisibility(
                visible = visible,
                enter = if (Term.prefs.animations) expandVertically() + fadeIn() else EnterTransition.None,
                exit = if (Term.prefs.animations) shrinkVertically() + fadeOut() else ExitTransition.None,
            ) {
                Column(
                    Modifier
                        .padding(top = 6.dp)
                        .fillMaxWidth()
                        .background(c.raised, PanelShape)
                        .border(1.dp, c.accent.copy(alpha = 0.5f), PanelShape)
                        .testTag("suggestions")
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    suggestions.forEach { s -> SuggestionRow(d, ledger, s, elsewhere) }
                }
            }
        }
    }
}

@Composable
private fun SuggestionRow(d: EditorDraft, ledger: Ledger, s: Suggestion, elsewhere: () -> Unit) {
    val c = Term.colors
    val last = s.phrase.last
    val currency = last.realCurrency ?: ledger.accountById[last.accountId]?.currency ?: ledger.mainCurrency
    val amount = last.realAmount ?: last.amountOnAccount
    val category = s.categoryId?.takeIf { it != d.categoryId }?.let { ledger.categoryById[it]?.takeIf { c -> !c.removed } }
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(PanelShape)
            .clickable {
                elsewhere()
                d.comment = last.comment
                val own = d.currency ?: ledger.accountById[d.accountId]?.currency ?: ledger.mainCurrency
                // A repeated purchase usually costs the same as last time, in the same money.
                if (d.amount.isEmpty() && own == currency) d.amount = Calc.textOf(amount)
                if (d.tagIds.isEmpty()) d.tagIds = last.tagIds
                if (d.categoryId == null && category != null) d.categoryId = category.uid
                if (d.kind == DraftKind.EXPENSE && d.necessity == null) d.necessity = last.necessity
            }
            .testTag("suggestion")
            .padding(vertical = 5.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TText("› ", color = c.accent, size = 13.sp)
            TText(s.phrase.text.replace('\n', ' '), size = 13.sp, maxLines = 1, modifier = Modifier.weight(1f))
            TText("  ${Money.format(amount, currency)}", color = c.dim, size = 12.sp, maxLines = 1)
        }
        val details = buildList {
            add(reasonText(s.reason))
            add("×${s.phrase.count}")
            category?.let { add(it.name) }
        }
        TText(details.joinToString(" · "), color = c.faint, size = 10.sp, maxLines = 1, modifier = Modifier.padding(start = 16.dp))
    }
}

@Composable
private fun TagsPanel(vm: MainViewModel, d: EditorDraft, ledger: Ledger, elsewhere: () -> Unit) {
    var adding by rememberSaveable { mutableStateOf(false) }
    var all by rememberSaveable { mutableStateOf(false) }
    val tags = ledger.tags.filter { !it.removed || it.uid in d.tagIds }
        .sortedWith(compareByDescending<dev.moneylog.core.Tag> { it.uid in d.tagIds }.thenByDescending { it.lastUse })
    Panel(tr("теги", "tags")) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val shown = if (all) tags else tags.take(maxOf(8, d.tagIds.size))
            shown.forEach { tag ->
                Chip("#${tag.name}", tag.uid in d.tagIds, {
                    elsewhere()
                    d.tagIds = if (tag.uid in d.tagIds) d.tagIds - tag.uid else d.tagIds + tag.uid
                })
            }
            if (!all && tags.size > shown.size) Chip(tr("ещё ${tags.size - shown.size}", "${tags.size - shown.size} more"), false, { all = true })
            Chip(tr("+ тег", "+ tag"), false, { elsewhere(); adding = true }, Modifier.testTag("add-tag"))
        }
    }
    if (adding) {
        TextDialog(
            tr("новый тег", "new tag"),
            "",
            { name ->
                adding = false
                if (name.isNotBlank()) {
                    vm.change(after = { uid -> vm.draft?.let { if (uid !in it.tagIds) it.tagIds = it.tagIds + uid } }) { saveTag(null, name) }
                }
            },
            { adding = false },
        )
    }
}

@Composable
private fun PhotoPanel(vm: MainViewModel, d: EditorDraft, ledger: Ledger, elsewhere: () -> Unit) {
    val context = LocalContext.current
    var camera by rememberSaveable { mutableStateOf<String?>(null) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) vm.addPhoto(uri)
    }
    val shoot = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val path = camera
        camera = null
        if (path != null) {
            val file = File(path)
            if (taken && file.length() > 0) vm.addPhoto(Uri.fromFile(file), temporary = file) else file.delete()
        }
    }
    Panel(tr("фото чека", "photo")) {
        val existing = d.photoIds.mapNotNull { id -> ledger.photos[id]?.let { id to it } }
        if (existing.isNotEmpty() || d.newPhotos.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                existing.forEach { (id, name) ->
                    Thumbnail(vm, name, { vm.open(Screen.Photo(name)) }) { d.photoIds = d.photoIds - id }
                }
                d.newPhotos.forEach { name ->
                    Thumbnail(vm, name, { vm.open(Screen.Photo(name)) }) { vm.removeNewPhoto(name) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TermButton(tr("из галереи", "gallery"), {
                elsewhere()
                vm.expectResult()
                runCatching { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                    .onFailure { vm.toast.value = Toast(tr("[err] галерея недоступна", "[err] no gallery"), error = true) }
            }, Modifier.weight(1f))
            TermButton(tr("камера", "camera"), {
                elsewhere()
                runCatching {
                    val dir = File(context.cacheDir, "camera").apply { mkdirs() }
                    val file = File(dir, "shot-${System.currentTimeMillis()}.jpg")
                    camera = file.path
                    vm.expectResult()
                    shoot.launch(FileProvider.getUriForFile(context, context.packageName + ".files", file))
                }.onFailure { vm.toast.value = Toast(tr("[err] камера недоступна", "[err] no camera"), error = true) }
            }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun Thumbnail(vm: MainViewModel, name: String, onOpen: () -> Unit, onRemove: () -> Unit) {
    val c = Term.colors
    val bitmap by computed(name) { Photos.load(vm.repo.photoFile(name), 240)?.asImageBitmap() }
    Box(Modifier.size(84.dp)) {
        Box(
            Modifier.fillMaxSize().clip(PanelShape).background(c.raised).border(1.dp, c.border, PanelShape).clickable(onClick = onOpen),
            contentAlignment = Alignment.Center,
        ) {
            val image = bitmap
            if (image != null) {
                Image(image, tr("фото", "photo"), Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                TText("img", color = c.faint, size = 11.sp)
            }
        }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .size(28.dp)
                .background(c.bg.copy(alpha = 0.85f), PanelShape)
                .clickable(onClick = onRemove)
                .semantics { contentDescription = tr("убрать фото", "remove photo") },
            contentAlignment = Alignment.Center,
        ) { TText("x", color = c.err, size = 13.sp, bold = true) }
    }
}
