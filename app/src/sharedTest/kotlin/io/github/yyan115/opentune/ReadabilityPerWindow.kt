package io.github.yyan115.opentune

import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule

/**
 * The same as [Readability.problems] for the picture tests of the build machine, which have no
 * screen to take a picture of and no bar of the system. Each window is drawn into a picture of its
 * own, and a text is found by its place in its window, because Robolectric gives a dialog the
 * corner of the screen as its place. A window that has texts and one colour shows nothing, and no
 * text on it could be judged.
 */
fun Readability.problemsPerWindow(compose: ComposeTestRule, minimum: Double = 2.5): List<String> {
    compose.waitForIdle()
    return compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes()
        .filter { it.size.width > 0 && it.size.height > 0 }
        .flatMap { root ->
            val view = root.root as android.view.View
            val bitmap = android.graphics.Bitmap.createBitmap(
                view.width,
                view.height,
                android.graphics.Bitmap.Config.ARGB_8888
            )
            view.draw(android.graphics.Canvas(bitmap))
            try {
                val texts = texts(root)
                texts.mapNotNull { problemOf(it, bitmap, minimum, it.positionInRoot, 0) } +
                    listOfNotNull(
                        "the window of ${texts.size} texts is drawn in one colour"
                            .takeIf { texts.isNotEmpty() && isOneColour(bitmap) }
                    )
            } finally {
                bitmap.recycle()
            }
        }
}

private fun isOneColour(bitmap: android.graphics.Bitmap): Boolean {
    val first = bitmap.getPixel(0, 0)
    return (0 until bitmap.height step SAMPLE_STEP).all { y ->
        (0 until bitmap.width step SAMPLE_STEP).all { x -> bitmap.getPixel(x, y) == first }
    }
}

private const val SAMPLE_STEP = 7
