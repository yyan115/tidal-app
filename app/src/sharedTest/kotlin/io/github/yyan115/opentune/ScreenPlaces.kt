package io.github.yyan115.opentune

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import java.util.Locale

/**
 * Where every element of a screen is and how large it is, in dp, in lines that a phone and the
 * build machine write in the same way. The pictures of the build machine only tell the truth when
 * both agree, and scripts/compare_screens.py says where they do not.
 *
 * A line names the window, the way to the element from the top of its window by the numbers of the
 * children, and what the element says, so the same element has the same line on both sides apart
 * from its numbers. An element that is cut by the edge of a list counts with its whole size.
 */
object ScreenPlaces {
    /** The name of the screen that [case] shows on [row], which stands above its lines. */
    fun title(case: ScreenCase, row: ScreenMatrix.Row) = listOf(
        "#",
        case.screen,
        case.state,
        row.theme,
        row.scale,
        row.size.name,
        row.direction
    ).joinToString("\t")

    /** The lines of the windows [roots], on a screen with this [density]. */
    fun of(roots: List<SemanticsNode>, density: Float): List<String> = buildList {
        roots.forEachIndexed { window, root ->
            // The page is measured from the corner of its frame, and a sheet from its own window.
            val top = frame(root) ?: root
            walk(top, "$window", top.positionInRoot, density)
        }
    }

    private fun MutableList<String>.walk(
        node: SemanticsNode,
        way: String,
        corner: Offset,
        density: Float
    ) {
        if (!node.layoutInfo.isPlaced) return
        val place = node.positionInRoot - corner
        val numbers =
            listOf(place.x, place.y, node.size.width.toFloat(), node.size.height.toFloat())
        add(
            (listOf(way, name(node)) + numbers.map { "%.2f".format(Locale.ROOT, it / density) })
                .joinToString("\t")
        )
        node.children.forEachIndexed { index, child -> walk(child, "$way.$index", corner, density) }
    }

    /** The mark of the element, or what it says, on one line. */
    private fun name(node: SemanticsNode): String {
        val config = node.config
        val said = config.getOrNull(SemanticsProperties.TestTag)
            ?: config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
            ?: config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
            ?: config.getOrNull(SemanticsProperties.Role)?.toString()
        return said.orEmpty().replace(Regex("\\s+"), " ").take(60)
    }

    /** The box in which the matrix shows its screen. */
    private fun frame(node: SemanticsNode): SemanticsNode? =
        if (node.config.getOrNull(SemanticsProperties.TestTag) == "matrix-screen") {
            node
        } else {
            node.children.firstNotNullOfOrNull(::frame)
        }
}
