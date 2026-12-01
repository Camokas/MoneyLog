package dev.moneylog.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.moneylog.core.Calc
import dev.moneylog.core.Necessity
import dev.moneylog.core.tr
import kotlin.math.roundToInt

/**
 * Eleven cells, 0..10. Tap a cell or slide across them.
 * [onFinished] fires once when the finger lifts.
 */
@Composable
fun RatingBar(
    value: Int?,
    onChange: (Int) -> Unit,
    description: String,
    modifier: Modifier = Modifier,
    onFinished: (Int) -> Unit = {},
) {
    val c = Term.colors
    val haptic = rememberHaptic()
    val currentValue by rememberUpdatedState(value)
    val change by rememberUpdatedState(onChange)
    val finished by rememberUpdatedState(onFinished)
    val tick by rememberUpdatedState(haptic)
    val color = c.necessity(value)

    Row(
        modifier
            .fillMaxWidth()
            .height(46.dp)
            .testTag("rating:$description")
            .semantics {
                contentDescription = description
                stateDescription = value?.let { "$it / 10" } ?: tr("не задано", "not set")
                progressBarRangeInfo = ProgressBarRangeInfo((value ?: 0).toFloat(), 0f..10f, 9)
                setProgress { target ->
                    val v = target.roundToInt().coerceIn(0, 10)
                    change(v)
                    finished(v)
                    true
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val v = (offset.x / size.width * 11).toInt().coerceIn(0, 10)
                    tick()
                    change(v)
                    finished(v)
                }
            }
            .pointerInput(Unit) {
                var last = -1
                detectHorizontalDragGestures(
                    onDragStart = { last = -1 },
                    onDragEnd = { if (last >= 0) finished(last) },
                ) { pointer, _ ->
                    val v = (pointer.position.x / size.width * 11).toInt().coerceIn(0, 10)
                    if (v != last) {
                        last = v
                        if (v != currentValue) tick()
                        change(v)
                    }
                    pointer.consume()
                }
            },
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        for (i in 0..Necessity.MAX) {
            val selected = value == i
            val filled = value != null && i <= value
            Box(
                Modifier
                    .weight(1f)
                    .height(46.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(
                        when {
                            selected -> color
                            filled -> color.copy(alpha = 0.22f)
                            else -> c.raised
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                TText(
                    i.toString(),
                    color = when {
                        selected -> c.bg
                        filled -> color
                        else -> c.dim
                    },
                    size = 13.sp,
                    bold = selected,
                    align = TextAlign.Center,
                    maxLines = 1,
                )
            }
        }
    }
}

/** A switch drawn as a checkbox: [x] haptics */
@Composable
fun CheckLine(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null,
) {
    val c = Term.colors
    val haptic = rememberHaptic()
    Row(
        modifier
            .fillMaxWidth()
            .clip(PanelShape)
            .clickable(role = Role.Switch) {
                haptic()
                onChange(!checked)
            }
            .semantics { stateDescription = if (checked) tr("включено", "on") else tr("выключено", "off") }
            .padding(vertical = 10.dp),
    ) {
        TText(if (checked) "[x]" else "[ ]", color = if (checked) c.accent else c.faint, size = 14.sp, bold = true)
        Column(Modifier.padding(start = 10.dp)) {
            TText(label, size = 14.sp)
            if (hint != null) TText(hint, color = c.faint, size = 11.sp)
        }
    }
}

/** A framed text input with a "#" prompt, drawn without any platform widget style. */
@Composable
fun TermField(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "",
    singleLine: Boolean = true,
    maxLength: Int = 120,
    number: Boolean = false,
    prefix: String = "#",
    secret: Boolean = false,
    onDone: (() -> Unit)? = null,
    onFocus: (Boolean) -> Unit = {},
) {
    val c = Term.colors
    var focused by remember { mutableStateOf(false) }
    BasicTextField(
        value = value,
        onValueChange = { onChange(if (it.length > maxLength) it.take(maxLength) else it) },
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged {
                focused = it.isFocused
                onFocus(it.isFocused)
            },
        singleLine = singleLine,
        textStyle = monoStyle(c.text, 14.sp),
        cursorBrush = SolidColor(c.accent),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            capitalization = if (number || secret) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
            autoCorrectEnabled = !secret,
            keyboardType = when {
                secret -> KeyboardType.Password
                number -> KeyboardType.Decimal
                else -> KeyboardType.Text
            },
            imeAction = if (singleLine) ImeAction.Done else ImeAction.Default,
        ),
        keyboardActions = KeyboardActions(onDone = {
            onDone?.invoke()
            defaultKeyboardAction(ImeAction.Done)
        }),
        decorationBox = { inner ->
            Row(
                Modifier
                    .heightIn(min = 44.dp)
                    .background(c.raised, PanelShape)
                    .border(1.dp, if (focused) c.accent else c.border, PanelShape)
                    .padding(horizontal = 10.dp, vertical = 11.dp),
            ) {
                TText(prefix, color = if (focused) c.accent else c.faint, size = 14.sp)
                Box(Modifier.padding(start = 8.dp).weight(1f)) {
                    if (value.isEmpty()) TText(hint, color = c.faint, size = 14.sp, maxLines = 1)
                    inner()
                }
            }
        },
    )
}

private val KEYS = listOf("789÷", "456×", "123−", ",0<+")

/** The calculator keypad used for amounts. */
@Composable
fun Keypad(onKey: (Char) -> Unit, onClear: () -> Unit, modifier: Modifier = Modifier) {
    val c = Term.colors
    val haptic = rememberHaptic()
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        for (row in KEYS) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                for (key in row) {
                    val operator = Calc.isOperator(key)
                    val erase = key == '<'
                    Box(
                        Modifier
                            .weight(if (operator) 0.8f else 1f)
                            .height(46.dp)
                            .clip(PanelShape)
                            .background(if (operator || erase) c.panel else c.raised)
                            .border(1.dp, c.border, PanelShape)
                            .semantics { contentDescription = if (erase) tr("стереть", "erase") else key.toString() }
                            .testTag("key:$key")
                            .combinedClickable(
                                role = Role.Button,
                                onLongClick = if (erase) onClear else null,
                            ) {
                                haptic()
                                onKey(key)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        TText(
                            if (erase) "⌫" else key.toString(),
                            color = if (operator) c.accent else if (erase) c.warn else c.text,
                            size = 20.sp,
                            bold = !operator,
                        )
                    }
                }
            }
        }
    }
}

/** "<  title  >" switcher for periods and months. */
@Composable
fun Navigator(
    title: String,
    onPrevious: (() -> Unit)?,
    onNext: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onTitle: (() -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TermButton("<", { onPrevious?.invoke() }, Modifier.widthIn(min = 48.dp), enabled = onPrevious != null)
        Box(
            Modifier
                .weight(1f)
                .heightIn(min = 44.dp)
                .padding(horizontal = 6.dp)
                .clip(PanelShape)
                .then(if (onTitle != null) Modifier.clickable(onClick = onTitle) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            TText(title, bold = true, size = 14.sp, align = TextAlign.Center, maxLines = 2)
        }
        TermButton(">", { onNext?.invoke() }, Modifier.widthIn(min = 48.dp), enabled = onNext != null)
    }
}

/** A settings-like row: title, optional value, and an arrow. */
@Composable
fun MenuLine(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    value: String? = null,
    hint: String? = null,
    color: Color = Term.colors.text,
    mark: String = ">",
) {
    val c = Term.colors
    val haptic = rememberHaptic()
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .clip(PanelShape)
            .clickable(role = Role.Button) {
                haptic()
                onClick()
            }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            TText(title, color = color, size = 14.sp)
            if (hint != null) TText(hint, color = c.faint, size = 11.sp)
        }
        if (value != null) {
            TText(
                value,
                color = c.accent,
                size = 12.sp,
                modifier = Modifier.padding(start = 8.dp).widthIn(max = 150.dp),
                align = TextAlign.End,
                maxLines = 2,
            )
        }
        TText(mark, color = c.faint, size = 14.sp, modifier = Modifier.padding(start = 8.dp))
    }
}
