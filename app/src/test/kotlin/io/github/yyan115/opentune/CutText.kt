package io.github.yyan115.opentune

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult

/** The layouts of the text of [node], as the screen drew it. */
fun layoutsOf(node: SemanticsNode): List<TextLayoutResult> {
    val layouts = mutableListOf<TextLayoutResult>()
    val _ = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
    return layouts
}

/** How the text of [layout] is cut, or null when it shows in full. */
fun howCut(layout: TextLayoutResult): String? {
    val text = layout.layoutInput.text.text
    val lines = 0 until layout.lineCount
    return when {
        lines.any(layout::isLineEllipsized) -> "ends in dots"

        layout.getLineEnd(layout.lineCount - 1) < text.trimEnd().length -> "loses its end"

        lines.any { line ->
            val end = layout.getLineEnd(line)
            end in 1 until text.length && text[end - 1].isLetterOrDigit() &&
                text[end].isLetterOrDigit()
        } -> "broken inside a word"

        lines.any { layout.getLineRight(it) - layout.getLineLeft(it) > layout.size.width + 1 } ->
            "wider than its box"

        layout.getLineBottom(layout.lineCount - 1) > layout.size.height + 1 ->
            "higher than its box"

        else -> null
    }
}
