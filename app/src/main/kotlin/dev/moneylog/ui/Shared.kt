package dev.moneylog.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.moneylog.core.CategoryShare
import dev.moneylog.core.Ledger
import dev.moneylog.core.Level
import dev.moneylog.core.Money
import dev.moneylog.core.Stats
import dev.moneylog.core.categoryName
import dev.moneylog.core.tr
import dev.moneylog.ui.kit.BlockBar
import dev.moneylog.ui.kit.PanelShape
import dev.moneylog.ui.kit.TText
import dev.moneylog.ui.kit.Term

fun categoryColor(ledger: Ledger, uid: String): Color =
    Color((ledger.categoryById[uid]?.color ?: 0xFF5A6B60.toInt()) or 0xFF000000.toInt())

fun levelTag(level: Level): String = when (level) {
    Level.OK -> "[ok]"
    Level.INFO -> "[info]"
    Level.WARN -> "[warn]"
    Level.ERR -> "[err!]"
}

/** "[warn] text" diagnostic line. */
@Composable
fun TipLine(level: Level, text: String) {
    Row(Modifier.padding(vertical = 2.dp)) {
        TText(levelTag(level), color = Term.colors.level(level), bold = true, size = 12.sp, modifier = Modifier.width(56.dp))
        TText(text, size = 12.sp, modifier = Modifier.weight(1f))
    }
}

/** A category with its amount, share bar, change and usual necessity. */
@Composable
fun CategoryShareRow(
    ledger: Ledger,
    share: CategoryShare,
    percent: Boolean,
    showChange: Boolean = false,
    onClick: () -> Unit,
) {
    val c = Term.colors
    val category = ledger.categoryById[share.categoryId]
    Row(
        Modifier
            .fillMaxWidth()
            .clip(PanelShape)
            .clickable(onClick = onClick)
            .testTag("category-share")
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CategoryTile(category, 36.dp)
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TText(ledger.categoryName(share.categoryId), modifier = Modifier.weight(1f), size = 13.sp, maxLines = 1)
                TText(
                    if (percent) formatPercent(share.share) else Money.format(share.amount, ledger.mainCurrency, cents = false),
                    bold = true, size = 13.sp,
                )
            }
            val limit = category?.limit ?: 0
            BlockBar(
                share.share.toFloat(),
                Modifier.fillMaxWidth().padding(vertical = 3.dp),
                color = categoryColor(ledger, share.categoryId).let { if (c.dark) brighten(it) else it },
                height = 6.dp,
                cell = 5.dp,
            )
            Row {
                val details = buildList {
                    add(if (percent) Money.format(share.amount, ledger.mainCurrency, cents = false) else formatPercent(share.share))
                    add("×${share.count}")
                    share.necessity?.let { add(tr("н ", "n ") + oneDecimal(it)) }
                    if (limit > 0) add(tr("лимит ", "limit ") + Money.short(limit))
                }
                TText(details.joinToString(" · "), color = c.faint, size = 11.sp, modifier = Modifier.weight(1f), maxLines = 1)
                if (showChange) {
                    val change = Stats.change(share.amount, share.previous)
                    if (change != null) {
                        TText("${if (change > 0) "+" else ""}$change%", color = if (change > 0) c.warn else c.ok, size = 11.sp)
                    } else if (share.previous == 0L) {
                        TText(tr("новое", "new"), color = c.faint, size = 11.sp)
                    }
                }
            }
        }
    }
}

/** Dark category colours would vanish against the dark background. */
fun brighten(color: Color): Color {
    val light = 0.299f * color.red + 0.587f * color.green + 0.114f * color.blue
    if (light >= 0.3f) return color
    val mix = (0.3f - light) / (1f - light)
    return Color(
        color.red + (1 - color.red) * mix,
        color.green + (1 - color.green) * mix,
        color.blue + (1 - color.blue) * mix,
    )
}

fun formatPercent(share: Double): String {
    val p = share * 100
    return when {
        p in 0.001..0.95 -> "<1%"
        else -> "${Math.round(p)}%"
    }
}

fun oneDecimal(value: Double): String {
    val s = "%.1f".format(java.util.Locale.US, value)
    return if (dev.moneylog.core.Lang.current == dev.moneylog.core.Language.RU) s.replace('.', ',') else s
}
