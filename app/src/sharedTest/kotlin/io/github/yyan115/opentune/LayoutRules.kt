package io.github.yyan115.opentune

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize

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

    /**
     * A text or a control with what the rules ask of it. Every one is held against every other one,
     * and Compose works out the bounds of a node anew for each question, through all its parents.
     */
    private class Seen(val node: SemanticsNode, val words: String) {
        val bounds = node.boundsInRoot
        val area = bounds.width * bounds.height
        val isTag = node.config.getOrNull(SemanticsProperties.TestTag) in tags
    }

    private val tags = setOf("ai-tag", "explicit-tag")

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
    private fun covered(a: Seen, b: Seen): Float = when {
        a.isTag -> lines(b.node).sumOf { overlap(a.bounds, it).toDouble() }.toFloat()
        b.isTag -> lines(a.node).sumOf { overlap(b.bounds, it).toDouble() }.toFloat()
        else -> overlap(a.bounds, b.bounds)
    }

    private fun lines(node: SemanticsNode): List<Rect> {
        val results = ArrayList<TextLayoutResult>()
        val _ = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        val layout = results.firstOrNull() ?: return listOf(node.boundsInRoot)
        // A text that may be as wide as it likes is read in a layout of two billion pixels. At its
        // right end the places are rounded to hundreds of pixels, so the box of the node counts.
        val right = layout.layoutInput.style.textAlign == TextAlign.Right
        if (right && !layout.layoutInput.constraints.hasBoundedWidth) {
            return listOf(node.boundsInRoot)
        }
        // The ends of a line are those of its first and its last character, as the left edge of an
        // indented line is not that of its words.
        // A layout that is read this way is as wide as the text was allowed to be, and its node can
        // be narrower. Lines at the right are then as far from the drawn ones as the two differ.
        val back = if (right) {
            (layout.multiParagraph.width - layout.size.width).coerceAtLeast(0f)
        } else {
            0f
        }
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
            ).translate(node.positionInRoot).translate(-back, 0f)
        }
    }

    /**
     * The roots of every window in the tree that keeps each node by itself. A read waits until the
     * screen is at rest, which takes a frame on a phone, so a test reads the tree once and hands
     * it to every rule that looks at it.
     */
    fun tree(compose: ComposeTestRule): List<SemanticsNode> =
        compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes()

    /**
     * What is wrong on the screen now: overlapping texts, texts cut by the edge of the screen,
     * controls on top of each other, controls with no name and the findings of the accessibility
     * checks. [screen] names the screen that is shown, which decides the known findings.
     */
    fun problems(
        compose: ComposeTestRule,
        screen: String? = null,
        unmerged: List<SemanticsNode> = tree(compose)
    ): List<String> {
        val found = mutableListOf<String>()
        // A screen that is shown in a box smaller than the window is judged by its box, and a sheet
        // or a pop-up by its own window.
        val box = unmerged.firstNotNullOfOrNull(::matrixScreen)?.boundsInRoot
        for ((rootIndex, root) in unmerged.withIndex()) {
            val all = Readability.texts(root)
            val texts = all.filter {
                placed(it) && !Readability.isDisabled(it) && textOf(it).isNotBlank()
            }.map { Seen(it, textOf(it)) }
            for (i in texts.indices) {
                for (j in i + 1 until texts.size) {
                    val a = texts[i]
                    val b = texts[j]
                    val smaller = minOf(a.area, b.area)
                    if (smaller > 0f && covered(a, b) > 0.25f * smaller) {
                        found += "overlap: \"${a.words.take(30)}\" and \"${b.words.take(30)}\""
                    }
                }
            }
            val screen = if (rootIndex == 0 && box != null) box else root.boundsInRoot
            // A text that is cut by the edge of the screen has its centre inside or outside of it,
            // so only whether it touches the screen counts.
            for (text in all.filter {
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
        // description of what is in it. It is read from the same windows without another wait.
        val merged = compose.runOnUiThread {
            unmerged.map { checkNotNull(it.root).semanticsOwner.rootSemanticsNode }
        }
        for ((index, root) in merged.withIndex()) {
            found += cut(root, if (index == 0 && box != null) box else root.boundsInRoot)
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
            // The handle of a sheet is made by the library, which puts its description and the
            // action that closes the sheet on the same place.
            val own = controls.map { Seen(it, describe(it)) }
                .filter { it.words !in libraryControls }
            // Two controls that lie on each other are hard to hit, and the finger cannot tell which
            // one it chose.
            for (i in own.indices) {
                for (j in i + 1 until own.size) {
                    val a = own[i]
                    val b = own[j]
                    val smaller = minOf(a.area, b.area)
                    if (smaller > 0f && overlap(a.bounds, b.bounds) > 0.5f * smaller &&
                        !isInside(a.node, b.node) && !isInside(b.node, a.node)
                    ) {
                        found += "controls on top of each other: \"${a.words.take(25)}\" and " +
                            "\"${b.words.take(25)}\""
                    }
                }
            }
        }
        found += AccessibilityChecks.problems(compose, screen)
        return found.distinct()
    }

    /**
     * The controls of the window [root] that an edge of the [screen] cuts and that nothing can
     * bring up. A list or a page that scrolls shows such a control whole after a scroll. A screen
     * that is lower than a button needs, as a phone on its side is, shows this first. The way down
     * from the window says what scrolls, because the parent of a node of this tree can be one that
     * lies above the list.
     */
    private fun cut(root: SemanticsNode, screen: Rect): List<String> {
        val found = mutableListOf<String>()
        fun walk(node: SemanticsNode, down: Boolean, across: Boolean) {
            if (node.config.contains(SemanticsActions.OnClick) && node.layoutInfo.isPlaced &&
                !node.config.contains(SemanticsProperties.HideFromAccessibility)
            ) {
                // The whole place of the control, and not the part of it that a list shows.
                val place = Rect(node.positionInRoot, node.size.toSize())
                val below = place.top < screen.top - 1f || place.bottom > screen.bottom + 1f
                val beside = place.left < screen.left - 1f || place.right > screen.right + 1f
                // A page that is too low gives its last controls no room at all.
                val gone = place.isEmpty && !down && !across
                if (gone || (below && !down) || (beside && !across)) {
                    val name = describe(node).take(30)
                    found += "cut by the edge and nothing scrolls: \"$name\" at $place on a " +
                        "screen $screen"
                }
            }
            val scrollsDown = node.config.contains(SemanticsProperties.VerticalScrollAxisRange)
            val scrollsAcross = node.config.contains(SemanticsProperties.HorizontalScrollAxisRange)
            node.children.forEach { walk(it, down || scrollsDown, across || scrollsAcross) }
        }
        walk(root, down = false, across = false)
        return found
    }

    /** The first node under [node] that is the box in which the matrix shows its screen. */
    private fun matrixScreen(node: SemanticsNode): SemanticsNode? =
        if (node.config.getOrNull(SemanticsProperties.TestTag) == "matrix-screen") {
            node
        } else {
            node.children.firstNotNullOfOrNull(::matrixScreen)
        }

    private fun isInside(node: SemanticsNode, other: SemanticsNode) =
        generateSequence(node.parent) { it.parent }.any { it.id == other.id }

    private val libraryControls = setOf("Drag handle", "Close sheet")

    /** The size of a touch target that Android asks for, in dp. */
    private const val MINIMUM_TOUCH_DP = 48

    private fun describe(node: SemanticsNode): String = node.config.getOrNull(
        SemanticsProperties.ContentDescription
    )?.joinToString().orEmpty().ifBlank { textOf(node) }
}
