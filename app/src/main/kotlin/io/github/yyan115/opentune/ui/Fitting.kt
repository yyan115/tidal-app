package io.github.yyan115.opentune.ui

import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Buttons that share a row in equal parts. When the name of one of them would be cut, as on a
 * narrow phone or with large text, they stand below each other, each as wide as the row.
 */
@Composable
internal fun SharedRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { buttons, constraints ->
        val gap = 10.dp.roundToPx()
        if (buttons.isEmpty()) return@Layout layout(constraints.minWidth, 0) {}
        val part = (constraints.maxWidth - gap * (buttons.size - 1)) / buttons.size
        val beside = buttons.all { it.maxIntrinsicWidth(constraints.maxHeight) <= part }
        val width = if (beside) part else constraints.maxWidth
        val placed = buttons.map { it.measure(Constraints.fixedWidth(width)) }
        val height = if (beside) {
            placed.maxOfOrNull { it.height } ?: 0
        } else {
            placed.sumOf { it.height } + gap * (placed.size - 1)
        }
        layout(constraints.maxWidth, height) {
            var x = 0
            var y = 0
            placed.forEach {
                it.placeRelative(x, y)
                if (beside) x += width + gap else y += it.height + gap
            }
        }
    }
}

/**
 * [title] with [action] beside it, or below it at the end of the line when the longest word of the
 * title does not fit beside it.
 */
@Composable
internal fun TitleRow(
    longestWord: Int,
    modifier: Modifier,
    title: @Composable () -> Unit,
    action: @Composable () -> Unit
) {
    Layout(listOf(title, action), modifier) { (titles, actions), constraints ->
        val button = actions.firstOrNull()?.measure(constraints.copy(minWidth = 0, minHeight = 0))
        val width = constraints.maxWidth
        val rest = width - (button?.width ?: 0)
        val beside = button == null || longestWord <= rest
        val text = titles.single().measure(Constraints.fixedWidth(if (beside) rest else width))
        val below = if (beside) 0 else text.height
        val height = when {
            button == null -> text.height
            beside -> maxOf(text.height, button.height)
            else -> below + button.height
        }
        fun centred(part: Int) = Alignment.CenterVertically.align(part, height)
        layout(width, height) {
            text.placeRelative(0, if (beside) centred(text.height) else 0)
            button?.placeRelative(
                width - button.width,
                if (beside) centred(button.height) else below
            )
        }
    }
}

/**
 * For a word of the app in a place of one line: where it is too wide at [size], it gets smaller,
 * and never smaller than [floor] is with text of the usual size.
 */
@Composable
internal fun downToFit(size: TextUnit, floor: TextUnit = size): TextAutoSize {
    val smallest = floor / maxOf(LocalDensity.current.fontScale, 1f)
    return TextAutoSize.StepBased(smallest, size, 0.25.sp)
}
