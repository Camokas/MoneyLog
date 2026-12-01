package dev.moneylog.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.moneylog.core.Account
import dev.moneylog.core.Category
import dev.moneylog.core.Dates
import dev.moneylog.core.Ledger
import dev.moneylog.core.Money
import dev.moneylog.core.Op
import dev.moneylog.core.Transfer
import dev.moneylog.core.Tx
import dev.moneylog.core.TxType
import dev.moneylog.core.accountName
import dev.moneylog.core.categoryName
import dev.moneylog.core.name
import dev.moneylog.core.tr
import dev.moneylog.ui.kit.CheckLine
import dev.moneylog.ui.kit.IconTile
import dev.moneylog.ui.kit.PanelShape
import dev.moneylog.ui.kit.Prompt
import dev.moneylog.ui.kit.TText
import dev.moneylog.ui.kit.Term
import dev.moneylog.ui.kit.TermButton
import dev.moneylog.ui.kit.TermDialog
import dev.moneylog.ui.kit.TermField
import dev.moneylog.ui.kit.ButtonKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** Heavier statistics are worked out off the main thread; null until the first result. */
@Composable
fun <T> computed(vararg keys: Any?, block: () -> T): State<T?> =
    produceState<T?>(initialValue = null, *keys) { value = withContext(Dispatchers.Default) { block() } }

val SIDE = 16.dp

/** The common frame: a shell prompt, a scrolling list and an optional fixed bottom area. */
@Composable
fun ScreenList(
    command: String,
    modifier: Modifier = Modifier,
    trailing: String? = null,
    onBack: (() -> Unit)? = null,
    state: LazyListState = rememberLazyListState(),
    bottom: (@Composable () -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    Column(modifier.fillMaxSize()) {
        Header(command, trailing, onBack)
        LazyColumn(
            state = state,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("list:$command"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = SIDE, end = SIDE, top = 4.dp, bottom = 20.dp),
            content = content,
        )
        if (bottom != null) Box(Modifier.padding(start = SIDE, end = SIDE, top = 8.dp, bottom = 10.dp)) { bottom() }
    }
}

@Composable
fun Header(command: String, trailing: String? = null, onBack: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = SIDE, end = SIDE, top = 8.dp, bottom = 4.dp).heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Prompt(command, Modifier.weight(1f), trailing)
        if (onBack != null) TermButton("x", onBack, Modifier.padding(start = 8.dp).testTag("close"))
    }
}

@Composable
fun Empty(text: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        TText("[ ∅ ]", color = Term.colors.faint, size = 22.sp)
        Spacer(Modifier.height(8.dp))
        TText(text, color = Term.colors.faint, size = 12.sp, align = TextAlign.Center)
    }
}

// ---- operations --------------------------------------------------------------------------

sealed interface ListRow {
    class Day(val date: LocalDate, val net: Long, val hasMoney: Boolean) : ListRow
    class Item(val op: Op) : ListRow
}

/** Newest first, with a header and the day's balance above each day. */
fun groupByDay(ops: List<Op>): List<ListRow> {
    val sorted = ops.sortedWith(compareByDescending<Op> { it.date }.thenByDescending { it.created })
    val out = ArrayList<ListRow>(sorted.size + sorted.size / 3)
    var i = 0
    while (i < sorted.size) {
        val date = sorted[i].date
        var end = i
        var net = 0L
        var money = false
        while (end < sorted.size && sorted[end].date == date) {
            val op = sorted[end]
            if (op is Tx && !op.isAdjustment) {
                net += if (op.type == TxType.INCOME) op.amountMain else -op.amountMain
                money = true
            }
            end++
        }
        out.add(ListRow.Day(date, net, money))
        for (k in i until end) out.add(ListRow.Item(sorted[k]))
        i = end
    }
    return out
}

fun LazyListScope.operationRows(
    rows: List<ListRow>,
    ledger: Ledger,
    today: LocalDate,
    compact: Boolean,
    onClick: (Op) -> Unit,
) {
    items(
        count = rows.size,
        key = { i ->
            when (val r = rows[i]) {
                is ListRow.Day -> "day:${r.date}"
                is ListRow.Item -> r.op.uid
            }
        },
        contentType = { i -> if (rows[i] is ListRow.Day) 0 else 1 },
    ) { i ->
        when (val r = rows[i]) {
            is ListRow.Day -> DayHeader(r, ledger, today)
            is ListRow.Item -> OperationRow(r.op, ledger, compact) { onClick(r.op) }
        }
    }
}

@Composable
fun DayHeader(day: ListRow.Day, ledger: Ledger, today: LocalDate) {
    val c = Term.colors
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        TText(Dates.short(day.date, today), bold = true, size = 14.sp)
        TText(
            "  " + (Dates.relative(day.date, today) ?: Dates.weekday(day.date.dayOfWeek)),
            color = c.faint, size = 12.sp, modifier = Modifier.weight(1f),
        )
        if (day.hasMoney) {
            TText(
                Money.signed(day.net, ledger.mainCurrency),
                color = if (day.net < 0) c.expense else c.income, bold = true, size = 13.sp,
            )
        }
    }
}

/** What one operation changes, as text with its colour. */
@Composable
fun amountOf(op: Op, ledger: Ledger): Pair<String, Color> {
    val c = Term.colors
    return when (op) {
        is Tx -> {
            val currency = op.realCurrency ?: op.accountCurrency ?: ledger.accountById[op.accountId]?.currency ?: ledger.mainCurrency
            val value = op.realAmount ?: op.amountOnAccount
            val text = Money.format(value, currency)
            when {
                op.isAdjustment -> (if (op.type == TxType.INCOME) "+$text" else "−$text") to c.dim
                op.type == TxType.INCOME -> "+$text" to c.income
                else -> text to c.expense
            }
        }
        is Transfer -> Money.format(op.fromAmount, op.fromCurrency) to c.info
    }
}

@Composable
fun OperationRow(op: Op, ledger: Ledger, compact: Boolean, onClick: () -> Unit) {
    val c = Term.colors
    val (amount, color) = amountOf(op, ledger)
    val tile = if (compact) 28.dp else 38.dp
    Row(
        Modifier
            .fillMaxWidth()
            .clip(PanelShape)
            .clickable(onClick = onClick)
            .testTag("op")
            .padding(vertical = if (compact) 3.dp else 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val title: String
        val detail = op.comment.replace('\n', ' ')
        when (op) {
            is Tx -> {
                val account = ledger.accountById[op.accountId]
                val category = ledger.categoryById[op.categoryId]
                AccountTile(account, tile - 8.dp)
                TText("›", color = c.faint, modifier = Modifier.padding(horizontal = 4.dp))
                if (op.isAdjustment) {
                    IconTile("percent", 0xFF4A5A50.toInt(), size = tile)
                } else {
                    CategoryTile(category, tile)
                }
                title = ledger.categoryName(op.categoryId)
            }
            is Transfer -> {
                AccountTile(ledger.accountById[op.fromId], tile - 8.dp)
                TText("›", color = c.faint, modifier = Modifier.padding(horizontal = 4.dp))
                Box(Modifier.size(tile), contentAlignment = Alignment.Center) {
                    AccountTile(ledger.accountById[op.toId], tile - 4.dp)
                }
                title = tr("Перевод: ", "Transfer: ") + ledger.accountName(op.toId)
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            if (compact) {
                TText(if (detail.isEmpty()) title else "$title · $detail", size = 13.sp, maxLines = 1)
            } else {
                TText(title, size = 14.sp, maxLines = 1)
                val extra = if (op is Tx && op.photoIds.isNotEmpty()) tr("[фото] ", "[photo] ") else ""
                val tags = (op as? Tx)?.tagIds?.mapNotNull { ledger.tagById[it]?.name }.orEmpty()
                    .joinToString(" ") { "#$it" }
                val line = listOf(extra + detail, tags).filter { it.isNotBlank() }.joinToString(" ")
                if (line.isNotEmpty()) TText(line, color = c.dim, size = 11.sp, maxLines = 1)
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            TText(amount, color = color, size = 13.sp, bold = true, maxLines = 1)
            if (!compact && op is Tx && op.type == TxType.EXPENSE && op.necessity != null) {
                TText("н:${op.necessity}".let { if (dev.moneylog.core.Lang.current == dev.moneylog.core.Language.EN) "n:${op.necessity}" else it },
                    color = c.necessity(op.necessity), size = 10.sp)
            }
        }
    }
}

@Composable
fun AccountTile(account: Account?, size: androidx.compose.ui.unit.Dp) {
    IconTile(
        account?.icon.orEmpty(), account?.color ?: 0xFF4A5A50.toInt(), size = size, round = true,
        title = account?.name.orEmpty(),
    )
}

@Composable
fun CategoryTile(category: Category?, size: androidx.compose.ui.unit.Dp) {
    IconTile(category?.icon.orEmpty(), category?.color ?: 0xFF4A5A50.toInt(), size = size, title = category?.name.orEmpty())
}

/** Several items of a list can be ticked. */
@Composable
fun <T> MultiChoiceDialog(
    title: String,
    options: List<T>,
    selected: Set<String>,
    id: (T) -> String,
    label: (T) -> String,
    onApply: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var chosen by remember { mutableStateOf(selected) }
    var search by remember { mutableStateOf("") }
    TermDialog(title, onDismiss) {
        if (options.size > 8) {
            TermField(search, { search = it }, hint = tr("поиск", "search"))
            Spacer(Modifier.height(8.dp))
        }
        options.filter { search.isBlank() || label(it).contains(search.trim(), ignoreCase = true) }.forEach { option ->
            val key = id(option)
            CheckLine(label(option), key in chosen, { on -> chosen = if (on) chosen + key else chosen - key })
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TermButton(tr("сброс", "clear"), { onApply(emptySet()); onDismiss() }, Modifier.weight(1f))
            TermButton("ok", { onApply(chosen); onDismiss() }, Modifier.weight(1f), kind = ButtonKind.PRIMARY)
        }
    }
}

/** A key figure with a caption underneath. */
@Composable
fun Figure(value: String, caption: String, modifier: Modifier = Modifier, color: Color = Term.colors.text) {
    Column(modifier.widthIn(min = 60.dp)) {
        TText(value, color = color, size = 16.sp, bold = true, maxLines = 1)
        TText(caption, color = Term.colors.faint, size = 10.sp, maxLines = 2)
    }
}
