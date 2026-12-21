package dev.moneylog.ui.kit

import androidx.compose.ui.platform.testTag
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.moneylog.core.Dates
import dev.moneylog.core.tr
import java.time.DayOfWeek
import java.time.YearMonth
import java.time.LocalDate

@Composable
fun TermDialog(
    title: String,
    onDismiss: () -> Unit,
    borderColor: Color = Term.colors.accent.copy(alpha = 0.6f),
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val animate = Term.prefs.animations
        val appear = remember { Animatable(if (animate) 0f else 1f) }
        LaunchedEffect(Unit) { appear.animateTo(1f, tween(180, easing = FastOutSlowInEasing)) }
        Box(
            Modifier
                .padding(20.dp)
                .widthIn(max = 420.dp)
                .graphicsLayer {
                    alpha = appear.value
                    val s = 0.94f + 0.06f * appear.value
                    scaleX = s
                    scaleY = s
                }
                .background(Term.colors.bg, PanelShape),
        ) {
            Panel(title, borderColor = borderColor) {
                Column(Modifier.verticalScroll(rememberScrollState()), content = content)
            }
        }
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    danger: Boolean = false,
    cancel: String = tr("отмена", "cancel"),
) {
    TermDialog(title, onDismiss) {
        TText(message, size = 14.sp)
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TermButton(cancel, onDismiss, Modifier.weight(1f))
            TermButton(
                confirm,
                onConfirm,
                Modifier.weight(1f).testTag("confirm"),
                kind = if (danger) ButtonKind.DANGER else ButtonKind.PRIMARY,
            )
        }
    }
}

/** A titled list of choices; picking one closes the dialog. */
@Composable
fun <T> ChoiceDialog(
    title: String,
    options: List<T>,
    selected: T?,
    label: (T) -> String,
    onPick: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Term.colors
    TermDialog(title, onDismiss) {
        options.forEach { option ->
            val chosen = option == selected
            MenuLine(
                title = label(option),
                onClick = {
                    onPick(option)
                    onDismiss()
                },
                modifier = Modifier.testTag("option:$option"),
                color = if (chosen) c.accent else c.text,
                mark = if (chosen) "[x]" else "[ ]",
            )
        }
        Spacer(Modifier.height(10.dp))
        TermButton(tr("отмена", "cancel"), onDismiss, Modifier.fillMaxWidth())
    }
}

/** One text value with save and cancel. */
@Composable
fun TextDialog(
    title: String,
    initial: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
    hint: String = "",
    number: Boolean = false,
    message: String? = null,
) {
    var value by rememberSaveable { mutableStateOf(initial) }
    TermDialog(title, onDismiss) {
        if (message != null) {
            TText(message, color = Term.colors.dim, size = 12.sp)
            Spacer(Modifier.height(10.dp))
        }
        TermField(value, { value = it }, hint = hint, number = number, onDone = { onSave(value) })
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TermButton(tr("отмена", "cancel"), onDismiss, Modifier.weight(1f))
            TermButton("ok", { onSave(value) }, Modifier.weight(1f), kind = ButtonKind.PRIMARY)
        }
    }
}

/** Month calendar. Days that already have operations carry a dot. */
@Composable
fun CalendarDialog(
    selected: LocalDate,
    today: LocalDate,
    marked: (LocalDate) -> Boolean,
    onPick: (LocalDate) -> Unit,
    onDismiss: () -> Unit,
    title: String = "cal",
    firstDay: DayOfWeek = DayOfWeek.MONDAY,
) {
    val c = Term.colors
    var monthDay by rememberSaveable { mutableStateOf(selected.withDayOfMonth(1).toEpochDay()) }
    val month = LocalDate.ofEpochDay(monthDay)
    TermDialog(title, onDismiss) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TermButton("<<", { monthDay = month.minusYears(1).toEpochDay() }, size = 12.sp)
            Spacer(Modifier.size(4.dp))
            TermButton("<", { monthDay = month.minusMonths(1).toEpochDay() })
            TText(
                Dates.month(YearMonth.from(month)),
                modifier = Modifier.weight(1f),
                align = TextAlign.Center,
                bold = true,
                size = 13.sp,
            )
            TermButton(">", { monthDay = month.plusMonths(1).toEpochDay() })
            Spacer(Modifier.size(4.dp))
            TermButton(">>", { monthDay = month.plusYears(1).toEpochDay() }, size = 12.sp)
        }
        Spacer(Modifier.height(8.dp))
        Row {
            for (i in 0..6) {
                val day = firstDay.plus(i.toLong())
                TText(
                    Dates.weekday(day),
                    modifier = Modifier.weight(1f),
                    color = if (day.value >= 6) c.second else c.faint,
                    size = 11.sp,
                    align = TextAlign.Center,
                )
            }
        }
        val lead = (month.dayOfWeek.value - firstDay.value + 7) % 7
        val length = month.lengthOfMonth()
        // Always six rows so the dialog does not jump between months.
        for (week in 0 until 6) {
            Row {
                for (weekday in 0 until 7) {
                    val number = week * 7 + weekday - lead + 1
                    if (number < 1 || number > length) {
                        Spacer(Modifier.weight(1f).aspectRatio(1f))
                    } else {
                        val date = month.withDayOfMonth(number)
                        val isSelected = date == selected
                        val dot = marked(date)
                        Box(
                            Modifier
                                .weight(1f)
                                .aspectRatio(1f)
                                .padding(1.dp)
                                .clip(PanelShape)
                                .background(if (isSelected) c.accent else Color.Transparent)
                                .then(if (date == today) Modifier.border(1.dp, c.accent, PanelShape) else Modifier)
                                .clickable { onPick(date) }
                                .semantics { contentDescription = Dates.long(date) },
                            contentAlignment = Alignment.Center,
                        ) {
                            TText(
                                number.toString(),
                                color = when {
                                    isSelected -> c.bg
                                    date > today -> c.faint
                                    dot -> c.text
                                    else -> c.dim
                                },
                                size = 13.sp,
                                bold = isSelected || dot,
                            )
                            if (dot) {
                                Box(
                                    Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(bottom = 4.dp)
                                        .size(4.dp)
                                        .background(if (isSelected) c.bg else c.accent, CircleShape),
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TermButton(tr("отмена", "cancel"), onDismiss, Modifier.weight(1f))
            TermButton(tr("сегодня", "today"), { onPick(today) }, Modifier.weight(1f), kind = ButtonKind.PRIMARY)
        }
    }
}
