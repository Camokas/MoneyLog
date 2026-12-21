package dev.moneylog.ui.kit

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A progress bar drawn as a row of terminal cells: ████████░░░░
 * Drawn instead of typed so it lines up identically on every screen.
 */
@Composable
fun BlockBar(
    fraction: Float,
    modifier: Modifier = Modifier,
    color: Color = Term.colors.accent,
    height: Dp = 12.dp,
    cell: Dp = 7.dp,
    animate: Boolean = true,
    /** A thin tick, e.g. where today is within a month. */
    mark: Float? = null,
) {
    val target = fraction.coerceIn(0f, 1f)
    // Saveable: scrolling a bar out of view and back must not replay its animation.
    var shown by rememberSaveable { mutableStateOf(if (animate) 0f else target) }
    LaunchedEffect(target) { shown = target }
    val value by animateFloatAsState(
        targetValue = if (animate && Term.prefs.animations) shown else target,
        animationSpec = if (animate && Term.prefs.animations) tween(600) else snap(),
        label = "bar",
    )
    val empty = Term.colors.border
    val tick = Term.colors.text
    Canvas(modifier.height(height)) {
        val gap = 2.dp.toPx()
        val count = max(1, ((size.width + gap) / (cell.toPx() + gap)).toInt())
        val width = (size.width - gap * (count - 1)) / count
        var filled = (value * count).roundToInt()
        // Something small is still something: never draw it as nothing.
        if (filled == 0 && value > 0f) filled = 1
        for (i in 0 until count) {
            drawRect(
                color = if (i < filled) color else empty,
                topLeft = Offset(i * (width + gap), 0f),
                size = Size(width, size.height),
            )
        }
        if (mark != null) {
            val x = (size.width * mark.coerceIn(0f, 1f)).coerceAtMost(size.width - 2.dp.toPx())
            drawRect(tick, Offset(x, -2.dp.toPx()), Size(2.dp.toPx(), size.height + 4.dp.toPx()))
        }
    }
}

// 3×5 pixel font.
private val GLYPHS: Map<Char, Array<String>> = mapOf(
    '0' to arrayOf("###", "#.#", "#.#", "#.#", "###"),
    '1' to arrayOf(".#.", "##.", ".#.", ".#.", "###"),
    '2' to arrayOf("###", "..#", "###", "#..", "###"),
    '3' to arrayOf("###", "..#", "###", "..#", "###"),
    '4' to arrayOf("#.#", "#.#", "###", "..#", "..#"),
    '5' to arrayOf("###", "#..", "###", "..#", "###"),
    '6' to arrayOf("###", "#..", "###", "#.#", "###"),
    '7' to arrayOf("###", "..#", "..#", ".#.", ".#."),
    '8' to arrayOf("###", "#.#", "###", "#.#", "###"),
    '9' to arrayOf("###", "#.#", "###", "..#", "###"),
    ' ' to arrayOf(".", ".", ".", ".", "."),
    ',' to arrayOf(".", ".", ".", "#", "#"),
    '.' to arrayOf(".", ".", ".", ".", "#"),
    '−' to arrayOf("...", "...", "###", "...", "..."),
    '-' to arrayOf("...", "...", "###", "...", "..."),
    '/' to arrayOf("..#", "..#", ".#.", "#..", "#.."),
)

private fun glyphColumns(text: String): Int =
    text.sumOf { (GLYPHS[it]?.get(0)?.length ?: 1) + 1 } - 1

/** Huge block digits. The pixel shrinks when the number would not fit the width. */
@Composable
fun BigText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Term.colors.accent,
    pixel: Dp = 9.dp,
) {
    val columns = max(1, glyphColumns(text))
    BoxWithConstraints(modifier.semantics { contentDescription = text }) {
        val fit = if (constraints.hasBoundedWidth) minOf(pixel, maxWidth / columns) else pixel
        Canvas(Modifier.size(width = fit * columns, height = fit * 5)) {
            val p = fit.toPx()
            val gap = p * 0.14f
            var x = 0
            for (ch in text) {
                val glyph = GLYPHS[ch] ?: continue
                for (row in 0 until 5) {
                    for (col in glyph[row].indices) {
                        if (glyph[row][col] == '#') {
                            drawRect(color, Offset((x + col) * p, row * p), Size(p - gap, p - gap))
                        }
                    }
                }
                x += glyph[0].length + 1
            }
        }
    }
}
