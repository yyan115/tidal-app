package io.github.yyan115.opentune

import android.graphics.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The controls whose text an edge hides: the edge of a list that scrolls, of the box that a screen
 * is shown in, or of the screen. Android reports only the texts that are shown, so a check that
 * reads them finds no label for a card of which only the cover is shown, and it takes the title of
 * a card without its artist for the whole text. Such a control is judged where its texts are shown.
 * A control that an edge cuts without hiding a text is judged as every other one.
 */
internal object CutControls {
    /** How far two rectangles may differ in pixels and still be the same control. */
    private const val SLACK = 2

    /**
     * Where each control with a text that an edge hides is shown on the screen. Android reports the
     * control by the part that is shown, and a control is matched by that part.
     */
    fun shown(compose: ComposeTestRule): List<Rect> =
        compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().flatMap { root ->
            val controls = mutableListOf<SemanticsNode>()
            collect(root, controls)
            controls.filter { isCut(it) && hidesAText(it) }.flatMap(::rectangles)
        }

    private fun collect(node: SemanticsNode, into: MutableList<SemanticsNode>) {
        if (node.config.contains(SemanticsActions.OnClick) && node.layoutInfo.isPlaced) {
            into += node
        }
        node.children.forEach { collect(it, into) }
    }

    /** Whether less of the control is shown than it measures. */
    private fun isCut(node: SemanticsNode) = node.size.width > node.boundsInRoot.width + 1f ||
        node.size.height > node.boundsInRoot.height + 1f

    /**
     * Whether a text or a description that a screen reader says for the control is in the part that
     * is not shown. A control inside the control is spoken on its own.
     */
    private fun hidesAText(node: SemanticsNode): Boolean = node.children.any { child ->
        val spoken = child.config.contains(SemanticsProperties.Text) ||
            child.config.contains(SemanticsProperties.ContentDescription)
        val hidden = child.boundsInRoot.width < 1f || child.boundsInRoot.height < 1f
        !child.config.contains(SemanticsActions.OnClick) &&
            ((spoken && hidden) || hidesAText(child))
    }

    /**
     * The shown part of the control on the screen, as the control itself and as its area for a
     * touch, which Android may report instead.
     */
    private fun rectangles(node: SemanticsNode): List<Rect> {
        val toScreen: Offset = node.positionOnScreen - node.positionInRoot
        return listOf(node.boundsInRoot, node.touchBoundsInRoot).map {
            val moved = it.translate(toScreen)
            Rect(
                moved.left.roundToInt(),
                moved.top.roundToInt(),
                moved.right.roundToInt(),
                moved.bottom.roundToInt()
            )
        }
    }

    /** Whether the control at [bounds] is one of [cut]. */
    fun holds(cut: List<Rect>, bounds: Rect) = cut.any {
        abs(it.left - bounds.left) <= SLACK && abs(it.top - bounds.top) <= SLACK &&
            abs(it.right - bounds.right) <= SLACK && abs(it.bottom - bounds.bottom) <= SLACK
    }
}
