package dev.moneylog.ui.charts

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.moneylog.core.Dates
import dev.moneylog.core.Money
import dev.moneylog.ui.kit.TText
import dev.moneylog.ui.kit.Term
import dev.moneylog.ui.kit.monoStyle
import dev.moneylog.ui.kit.rememberGrow
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

class Segment(val value: Long, val color: Color)

/** A ring of coloured segments with free room in the middle. */
@Composable
fun Donut(
    segments: List<Segment>,
    modifier: Modifier = Modifier,
    thickness: Dp = 30.dp,
    key: Any? = segments.sumOf { it.value },
    content: @Composable BoxScope.() -> Unit = {},
) {
    val grow = rememberGrow(key)
    val empty = Term.colors.border
    val gapColor = Term.colors.bg
    Box(modifier.aspectRatio(1f), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val width = thickness.toPx()
            val inset = width / 2
            val arc = Size(size.width - width, size.height - width)
            val origin = Offset(inset, inset)
            val total = segments.sumOf { it.value }.toDouble()
            if (total <= 0) {
                drawArc(empty, 0f, 360f, false, origin, arc, style = Stroke(width))
                return@Canvas
            }
            var start = -90f
            for (s in segments) {
                val sweep = (s.value / total * 360 * grow).toFloat()
                drawArc(s.color, start, sweep, false, origin, arc, style = Stroke(width))
                // A hairline between neighbours, only where there is room for it.
                if (segments.size > 1 && sweep > 3f) drawArc(gapColor, start + sweep - 1f, 1f, false, origin, arc, style = Stroke(width))
                start += sweep
            }
        }
        content()
    }
}

/** A round number at or above [value] for the top of an axis. */
private fun niceCeiling(value: Long): Long {
    if (value <= 0) return 100
    val v = value.toDouble()
    val magnitude = 10.0.pow(floor(log10(v)))
    for (m in doubleArrayOf(1.0, 1.5, 2.0, 3.0, 4.0, 5.0, 6.0, 8.0, 10.0)) {
        if (m * magnitude >= v) return (m * magnitude).toLong()
    }
    return value
}

class BarGroup(
    val label: String,
    /** Parts stacked bottom-up in the first bar. */
    val stack: List<Segment>,
    /** An optional second bar next to it, e.g. income. */
    val side: Segment? = null,
)

/**
 * Vertical bars. Tapping or sliding selects a bar; [onSelect] reports it so the caller can show
 * its numbers.
 */
@Composable
fun BarChart(
    groups: List<BarGroup>,
    selected: Int?,
    onSelect: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 160.dp,
    description: String = "bars",
    /** Fixes the top of the axis, e.g. 10 for scores; null fits the data. */
    ceilingValue: Long? = null,
    formatTick: (Long) -> String = { Money.short(it) },
) {
    val c = Term.colors
    val measurer = rememberTextMeasurer()
    val grow = rememberGrow(groups.size to groups.sumOf { g -> g.stack.sumOf { it.value } })
    val peak = groups.maxOfOrNull { g -> max(g.stack.sumOf { it.value }, g.side?.value ?: 0) } ?: 0
    val top = ceilingValue ?: niceCeiling(peak)
    val latest by rememberUpdatedState(selected)
    val choose by rememberUpdatedState(onSelect)
    val labelStyle = remember(c) { monoStyle(c.faint, 9.sp) }
    val axis = 38.dp
    Canvas(
        modifier
            .fillMaxWidth()
            .height(height)
            .testTag(description)
            .semantics { contentDescription = description }
            .pointerInput(groups.size) {
                detectTapGestures { p ->
                    val left = axis.toPx()
                    if (groups.isEmpty() || p.x < left) return@detectTapGestures
                    val i = ((p.x - left) / (size.width - left) * groups.size).toInt().coerceIn(0, groups.size - 1)
                    choose(if (latest == i) null else i)
                }
            }
            .pointerInput(groups.size) {
                detectHorizontalDragGestures { change, _ ->
                    val left = axis.toPx()
                    if (groups.isNotEmpty()) {
                        choose(((change.position.x - left) / (size.width - left) * groups.size).toInt().coerceIn(0, groups.size - 1))
                    }
                    change.consume()
                }
            },
    ) {
        val left = axis.toPx()
        val bottom = size.height - 15.dp.toPx()
        val dash = PathEffect.dashPathEffect(floatArrayOf(4f, 6f))
        for (i in 0..2) {
            val y = bottom - (bottom - 6.dp.toPx()) * i / 2
            drawLine(c.border, Offset(left, y), Offset(size.width, y), 1.dp.toPx(), pathEffect = if (i == 0) null else dash)
            val text = measurer.measure(formatTick(top * i / 2), labelStyle)
            drawText(text, topLeft = Offset(left - text.size.width - 4.dp.toPx(), y - text.size.height / 2f))
        }
        if (groups.isEmpty()) return@Canvas
        val slot = (size.width - left) / groups.size
        val pair = groups.any { it.side != null }
        val gap = min(slot * 0.22f, 6.dp.toPx())
        val bar = if (pair) (slot - gap) / 2 else slot - gap
        val scale = (bottom - 6.dp.toPx()) / top
        var lastLabelEnd = 0f
        // Roughly every n-th label so they never run into each other.
        val every = max(1, ceil(34.dp.toPx() / slot).toInt())
        groups.forEachIndexed { i, g ->
            val x = left + slot * i + gap / 2
            val dimmed = selected != null && selected != i
            if (selected == i) {
                drawRect(c.raised, Offset(left + slot * i, 0f), Size(slot, bottom))
            }
            var y = bottom
            for (part in g.stack) {
                if (part.value <= 0) continue
                val h = max(1f, part.value * scale * grow)
                y -= h
                drawRect(part.color.copy(alpha = if (dimmed) 0.45f else 1f), Offset(x, y), Size(max(1f, bar - 0.5f), h))
            }
            g.side?.let {
                if (it.value > 0) {
                    val h = max(1f, it.value * scale * grow)
                    drawRect(
                        it.color.copy(alpha = if (dimmed) 0.45f else 1f),
                        Offset(x + bar, bottom - h), Size(max(1f, bar - 0.5f), h),
                    )
                }
            }
            if (i % every == 0 && g.label.isNotEmpty()) {
                val text = measurer.measure(g.label, labelStyle)
                val tx = (left + slot * i + slot / 2 - text.size.width / 2f).coerceIn(0f, size.width - text.size.width)
                if (tx >= lastLabelEnd) {
                    drawText(text, topLeft = Offset(tx, bottom + 2.dp.toPx()))
                    lastLabelEnd = tx + text.size.width + 3.dp.toPx()
                }
            }
        }
    }
}

class Line(
    val values: LongArray,
    val color: Color,
    val dashed: Boolean = false,
    val filled: Boolean = false,
)

/** Lines over the same horizontal positions; slide a finger to read a point. */
@Composable
fun LineChart(
    lines: List<Line>,
    length: Int,
    label: (Int) -> String,
    selected: Int?,
    onSelect: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 150.dp,
    description: String = "line",
    /** A horizontal goal line. */
    goal: Long? = null,
) {
    val c = Term.colors
    val measurer = rememberTextMeasurer()
    val grow = rememberGrow(length to lines.sumOf { l -> l.values.sum() })
    val choose by rememberUpdatedState(onSelect)
    val labelStyle = remember(c) { monoStyle(c.faint, 9.sp) }
    val axis = 38.dp
    val peak = max(lines.maxOfOrNull { l -> l.values.maxOrNull() ?: 0 } ?: 0, goal ?: 0)
    val low = min(0L, lines.minOfOrNull { l -> l.values.minOrNull() ?: 0 } ?: 0)
    val high = niceCeiling(max(peak, 1))
    val floorValue = if (low < 0) -niceCeiling(-low) else 0L
    Canvas(
        modifier
            .fillMaxWidth()
            .height(height)
            .testTag(description)
            .semantics { contentDescription = description }
            .pointerInput(length) {
                detectTapGestures { p ->
                    val left = axis.toPx()
                    if (length > 0 && p.x >= left) {
                        choose(((p.x - left) / (size.width - left) * (length - 1)).roundToInt().coerceIn(0, length - 1))
                    }
                }
            }
            .pointerInput(length) {
                detectHorizontalDragGestures { change, _ ->
                    val left = axis.toPx()
                    if (length > 0) {
                        choose(((change.position.x - left) / (size.width - left) * (length - 1)).roundToInt().coerceIn(0, length - 1))
                    }
                    change.consume()
                }
            },
    ) {
        val left = axis.toPx()
        val bottom = size.height - 15.dp.toPx()
        val top = 6.dp.toPx()
        val range = (high - floorValue).toFloat()
        fun y(v: Long) = bottom - (v - floorValue) / range * (bottom - top)
        fun x(i: Int) = if (length <= 1) left else left + (size.width - left - 1f) * i / (length - 1)
        val dash = PathEffect.dashPathEffect(floatArrayOf(4f, 6f))
        for (i in 0..2) {
            val v = floorValue + (high - floorValue) * i / 2
            val yy = y(v)
            drawLine(c.border, Offset(left, yy), Offset(size.width, yy), 1.dp.toPx(), pathEffect = if (i == 0) null else dash)
            val text = measurer.measure(Money.short(v), labelStyle)
            drawText(text, topLeft = Offset(left - text.size.width - 4.dp.toPx(), yy - text.size.height / 2f))
        }
        if (goal != null) {
            drawLine(c.err, Offset(left, y(goal)), Offset(size.width, y(goal)), 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f)))
        }
        for (line in lines) {
            val n = min(line.values.size, length)
            if (n == 0) continue
            val shown = max(1, (n * grow).roundToInt())
            // One point per pixel is all a screen can show.
            val step = max(1, shown / max(1, (size.width - left).toInt() / 2))
            val path = Path()
            path.moveTo(x(0), y(line.values[0]))
            var i = step
            while (i < shown) {
                path.lineTo(x(i), y(line.values[i]))
                i += step
            }
            path.lineTo(x(shown - 1), y(line.values[shown - 1]))
            if (line.filled) {
                val area = Path()
                area.addPath(path)
                area.lineTo(x(shown - 1), y(0))
                area.lineTo(x(0), y(0))
                area.close()
                drawPath(area, line.color.copy(alpha = 0.14f))
            }
            drawPath(
                path, line.color,
                style = Stroke(2.dp.toPx(), pathEffect = if (line.dashed) PathEffect.dashPathEffect(floatArrayOf(8f, 6f)) else null),
            )
            if (shown == 1) drawCircle(line.color, 2.5.dp.toPx(), Offset(x(0), y(line.values[0])))
        }
        if (selected != null && selected in 0 until length) {
            drawLine(c.dim, Offset(x(selected), top), Offset(x(selected), bottom), 1.dp.toPx())
            for (line in lines) {
                if (selected < line.values.size) {
                    drawCircle(line.color, 3.5.dp.toPx(), Offset(x(selected), y(line.values[selected])))
                }
            }
        }
        if (length > 0) {
            for ((i, anchor) in listOf(0 to 0f, length / 2 to 0.5f, length - 1 to 1f)) {
                val text = measurer.measure(label(i), labelStyle)
                val tx = (x(i) - text.size.width * anchor).coerceIn(left, size.width - text.size.width)
                drawText(text, topLeft = Offset(tx, bottom + 2.dp.toPx()))
                if (length < 3) break
            }
        }
    }
}

/** Weeks as columns, days as rows; darker cells cost more. */
@Composable
fun Heatmap(
    values: Map<LocalDate, Long>,
    from: LocalDate,
    to: LocalDate,
    selected: LocalDate?,
    onSelect: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
    firstDay: DayOfWeek = DayOfWeek.MONDAY,
) {
    val c = Term.colors
    val measurer = rememberTextMeasurer()
    val labelStyle = remember(c) { monoStyle(c.faint, 9.sp) }
    val start = from.minusDays(((from.dayOfWeek.value - firstDay.value + 7) % 7).toLong())
    val weeks = (java.time.temporal.ChronoUnit.DAYS.between(start, to).toInt() / 7 + 1).coerceIn(1, 54)
    // Four steps by rank, so one huge day does not wash out all the others.
    val steps = remember(values) {
        val sorted = values.values.filter { it > 0 }.sorted()
        if (sorted.isEmpty()) longArrayOf() else LongArray(3) { sorted[min(sorted.size - 1, sorted.size * (it + 1) / 4)] }
    }
    val choose by rememberUpdatedState(onSelect)
    val left = 22.dp
    val cell = 18.dp
    val columns = max(weeks, 16)
    Canvas(
        modifier
            .fillMaxWidth()
            .height(cell * 7 + 16.dp)
            .testTag("heatmap")
            .pointerInput(start, weeks) {
                detectTapGestures { p ->
                    val w = min((size.width - left.toPx()) / columns, cell.toPx())
                    val col = ((p.x - left.toPx()) / w).toInt()
                    val row = ((p.y - 14.dp.toPx()) / cell.toPx()).toInt()
                    if (col in 0 until weeks && row in 0..6) {
                        val d = start.plusDays(col * 7L + row)
                        if (d in from..to) choose(d)
                    }
                }
            },
    ) {
        val lx = left.toPx()
        val h = cell.toPx()
        val w = min((size.width - lx) / columns, h)
        val top = 14.dp.toPx()
        for (row in listOf(0, 2, 4, 6)) {
            val text = measurer.measure(Dates.weekday(firstDay.plus(row.toLong())), labelStyle)
            drawText(text, topLeft = Offset(0f, top + h * row + (h - text.size.height) / 2))
        }
        var labelEnd = 0f
        for (col in 0 until weeks) {
            val monday = start.plusDays(col * 7L)
            val month = monday.plusDays(6)
            if (month.dayOfMonth <= 7 || col == 0) {
                val text = measurer.measure(Dates.monthShort(month.monthValue), labelStyle)
                val x = lx + w * col
                if (x >= labelEnd && x + text.size.width <= size.width) {
                    drawText(text, topLeft = Offset(x, 0f))
                    labelEnd = x + text.size.width + 4.dp.toPx()
                }
            }
            for (row in 0..6) {
                val d = start.plusDays(col * 7L + row)
                if (d < from || d > to) continue
                val v = values[d] ?: 0
                val color = if (v <= 0 || steps.isEmpty()) {
                    c.raised
                } else {
                    val level = steps.count { v > it }
                    c.accent.copy(alpha = 0.28f + 0.24f * level)
                }
                val origin = Offset(lx + w * col + 1f, top + h * row + 1f)
                val s = Size(max(1f, w - 2f), h - 2f)
                drawRoundRect(color, origin, s, CornerRadius(2.dp.toPx()))
                if (d == selected) drawRoundRect(c.text, origin, s, CornerRadius(2.dp.toPx()), style = Stroke(1.5.dp.toPx()))
            }
        }
    }
}

/** A tiny trend line for list rows. */
@Composable
fun Sparkline(values: List<Long>, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(width = 64.dp, height = 22.dp)) {
        if (values.size < 2) return@Canvas
        val peak = max(1L, values.maxOf { abs(it) }).toFloat()
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = size.width * i / (values.size - 1)
            val y = size.height - 2f - (size.height - 4f) * (v / peak)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(1.5.dp.toPx()))
        drawCircle(color, 2.dp.toPx(), Offset(size.width - 1.dp.toPx(), size.height - 2f - (size.height - 4f) * (values.last() / peak)))
    }
}

/** "■ name  ■ name" under a chart. */
@Composable
fun Legend(entries: List<Pair<String, Color>>, modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        for ((name, color) in entries) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(8.dp)) { drawRect(color) }
                Spacer(Modifier.size(5.dp))
                TText(name, color = Term.colors.dim, size = 11.sp, modifier = Modifier.padding(vertical = 2.dp))
            }
        }
    }
}

/** Remembers a selection that resets whenever the data changes. */
@Composable
fun rememberSelection(key: Any?): Pair<Int?, (Int?) -> Unit> {
    var value by remember(key) { mutableIntStateOf(-1) }
    return value.takeIf { it >= 0 } to { v: Int? -> value = v ?: -1 }
}
