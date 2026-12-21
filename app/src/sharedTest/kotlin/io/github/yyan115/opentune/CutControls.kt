package io.github.yyan115.opentune

import android.graphics.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The controls that an edge shows only in part: the edge of a list that scrolls, of the box that
 * a screen is shown in, or of the screen. The text of such a control can lie in the part that is
 * not shown, and a check that reads what is shown finds no label for it. A control is judged where
 * it is whole, as the touch area rule of [LayoutRules] does.
 */
internal object CutControls {
    /** How far two rectangles may differ in pixels and still be the same control. */
    private const val SLACK = 2

    /**
     * Where each control that an edge cuts is shown on the screen. Android reports the control by
     * the part that is shown, and a control is matched by that part.
     */
    fun shown(compose: ComposeTestRule): List<Rect> =
        compose.onAllNodes(isRoot()).fetchSemanticsNodes().flatMap { root ->
            val controls = mutableListOf<SemanticsNode>()
            collect(root, controls)
            controls.filter(::isCut).flatMap(::rectangles)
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

    /** Whether [finding] names a control of [cut]. */
    fun names(finding: AccessibilityChecks.Finding, cut: List<Rect>) = cut.any {
        abs(it.left - finding.screenBounds.left) <= SLACK &&
            abs(it.top - finding.screenBounds.top) <= SLACK &&
            abs(it.right - finding.screenBounds.right) <= SLACK &&
            abs(it.bottom - finding.screenBounds.bottom) <= SLACK
    }
}
