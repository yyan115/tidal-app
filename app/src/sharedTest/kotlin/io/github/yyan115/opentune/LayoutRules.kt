package io.github.yyan115.opentune

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp

/**
 * Rules that every screen keeps in every state and on every phone setting. They read what is on the
 * screen and know nothing of which screen it is, so a screen that is added later is held to them as
 * well.
 */
object LayoutRules {
    private fun placed(node: SemanticsNode) = node.layoutInfo.isPlaced &&
        !node.config.contains(SemanticsProperties.HideFromAccessibility) &&
        !node.boundsInRoot.isEmpty && Readability.insideItsParents(node)

    private fun textOf(node: SemanticsNode) =
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }.orEmpty()

    private fun scrollsSideways(node: SemanticsNode) = generateSequence(node.parent) {
        it.parent
    }.any { it.config.contains(SemanticsProperties.HorizontalScrollAxisRange) }

    private fun overlap(a: Rect, b: Rect): Float {
        val i = a.intersect(b)
        return if (i.isEmpty) {
            0f
        } else {
            i.width * i.height
        }
    }

    /**
     * How much two texts cover each other. A tag stands before the first word of a title, so it
     * lies within the box of the title, in the indent of its first line. It is held against the
     * words of the other text instead of against its box.
     */
    private fun covered(a: SemanticsNode, b: SemanticsNode): Float {
        val tag = listOf(a, b).firstOrNull {
            it.config.getOrNull(SemanticsProperties.TestTag) in
                setOf("ai-tag", "explicit-tag")
        }
            ?: return overlap(a.boundsInRoot, b.boundsInRoot)
        return lines(
            if (tag === a) {
                b
            } else {
                a
            }
        ).sumOf { overlap(tag.boundsInRoot, it).toDouble() }.toFloat()
    }

    private fun lines(node: SemanticsNode): List<Rect> {
        val results = ArrayList<TextLayoutResult>()
        val _ = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        val layout = results.firstOrNull() ?: return listOf(node.boundsInRoot)
        // The ends of a line are those of its first and its last character, as the left edge of an
        // indented line is not that of its words.
        return (0 until layout.lineCount).map { line ->
            val start = layout.getLineStart(line)
            val end = (layout.getLineEnd(line, visibleEnd = true) - 1).coerceAtLeast(start)
            val first = layout.getBoundingBox(start)
            val last = layout.getBoundingBox(end)
            Rect(
                minOf(first.left, last.left),
                layout.getLineTop(line),
                maxOf(first.right, last.right),
                layout.getLineBottom(line)
            ).translate(node.positionInRoot)
        }
    }

    /**
     * What is wrong on the screen now: overlapping texts, texts cut by the edge of the screen,
     * controls on top of each other, controls with no name and the findings of the accessibility
     * checks. [screen] names the screen that is shown, which decides the known findings.
     */
    fun problems(compose: ComposeTestRule, screen: String? = null): List<String> {
        compose.waitForIdle()
        val found = mutableListOf<String>()
        val unmerged = compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes()
        // A screen that is shown in a box smaller than the window is judged by its box, and a sheet
        // or a pop-up by its own window.
        val box = compose.onAllNodes(
            androidx.compose.ui.test.hasTestTag("matrix-screen"),
            useUnmergedTree = true
        ).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
        for ((rootIndex, root) in unmerged.withIndex()) {
            val texts = Readability.texts(root).filter {
                placed(it) && !Readability.isDisabled(it) && textOf(it).isNotBlank()
            }
            for (i in texts.indices) {
                for (j in i + 1 until texts.size) {
                    val a = texts[i]
                    val b = texts[j]
                    val shared = covered(a, b)
                    val smaller = minOf(
                        a.boundsInRoot.width * a.boundsInRoot.height,
                        b.boundsInRoot.width * b.boundsInRoot.height
                    )
                    if (smaller > 0f && shared > 0.25f * smaller) {
                        found += "overlap: \"${textOf(a).take(30)}\" and \"${textOf(b).take(30)}\""
                    }
                }
            }
            val screen = if (rootIndex == 0 && box != null) box else root.boundsInRoot
            // A text that is cut by the edge of the screen has its centre inside or outside of it,
            // so only whether it touches the screen counts.
            for (text in Readability.texts(root).filter {
                it.layoutInfo.isPlaced && !it.boundsInRoot.isEmpty && textOf(it).isNotBlank() &&
                    !scrollsSideways(it)
            }) {
                val b = text.boundsInRoot
                if (overlap(b, screen) > 0f &&
                    (b.left < screen.left - 1f || b.right > screen.right + 1f)
                ) {
                    found +=
                        "outside the screen: \"${textOf(text).take(30)}\" at $b on a screen $screen"
                }
            }
        }
        // The controls are read in the merged tree, where a button holds the text and the
        // description of what is in it.
        for (root in compose.onAllNodes(isRoot()).fetchSemanticsNodes()) {
            val controls = mutableListOf<SemanticsNode>()
            fun walk(node: SemanticsNode) {
                if (node.config.contains(SemanticsActions.OnClick) && placed(node) &&
                    !Readability.isDisabled(node)
                ) {
                    controls += node
                }
                node.children.forEach(::walk)
            }
            walk(root)
            // The area that reacts to a touch is at least 48 dp wide and 48 dp high, the size that
            // Android asks for. It is the area that Android reports for the control, which is
            // larger than the control where Compose widens a small one, so the size of the control
            // is not the rule.
            val minimum = with(compose.density) { MINIMUM_TOUCH_DP.dp.toPx() }
            for (control in controls) {
                if (describe(control).isBlank() &&
                    !control.config.contains(SemanticsActions.SetText)
                ) {
                    found += "a control with no name at ${control.boundsInRoot}"
                }
                val touch = control.touchBoundsInRoot
                // A row or a list that scrolls cuts the control at its edge. Such a control is
                // whole after a scroll, and it is judged in the pictures that show it whole.
                val whole = control.size.width <= control.boundsInRoot.width + 1f &&
                    control.size.height <= control.boundsInRoot.height + 1f
                if (whole && describe(control) !in libraryControls &&
                    (touch.width < minimum - 1f || touch.height < minimum - 1f)
                ) {
                    found += "touch area under 48 dp: \"${describe(control).take(25)}\" is " +
                        "${touch.width / compose.density.density} by " +
                        "${touch.height / compose.density.density} dp"
                }
            }
            // Two controls that lie on each other are hard to hit, and the finger cannot tell which
            // one it chose.
            for (i in controls.indices) {
                for (j in i + 1 until controls.size) {
                    val a = controls[i]
                    val b = controls[j]
                    // The handle of a sheet is made by the library, which puts its description and
                    // the action that closes the sheet on the same place.
                    if (describe(a) in libraryControls || describe(b) in libraryControls) continue
                    val ancestor = generateSequence(a.parent) { it.parent }.any { it.id == b.id } ||
                        generateSequence(b.parent) { it.parent }.any { it.id == a.id }
                    val shared = overlap(a.boundsInRoot, b.boundsInRoot)
                    val smaller = minOf(
                        a.boundsInRoot.width * a.boundsInRoot.height,
                        b.boundsInRoot.width * b.boundsInRoot.height
                    )
                    if (!ancestor && smaller > 0f && shared > 0.5f * smaller) {
                        found +=
                            "controls on top of each other: \"${describe(
                                a
                            ).take(25)}\" and \"${describe(b).take(25)}\""
                    }
                }
            }
        }
        found += AccessibilityChecks.problems(compose, screen)
        return found.distinct()
    }

    private val libraryControls = setOf("Drag handle", "Close sheet")

    /** The size of a touch target that Android asks for, in dp. */
    private const val MINIMUM_TOUCH_DP = 48

    private fun describe(node: SemanticsNode): String = node.config.getOrNull(
        SemanticsProperties.ContentDescription
    )?.joinToString().orEmpty().ifBlank { textOf(node) }
}
