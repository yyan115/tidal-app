package io.github.yyan115.opentune

import android.content.res.Resources
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.pow

/**
 * Finds text that is hard to read, whatever the reason: a colour that does not follow the theme, a
 * text outside of a surface, or a text that is hidden behind something. It looks at the picture of
 * the screen, not at the code, so it also finds what nobody thought of. The colour of the
 * background of a text is the colour that most of its pixels have, and the colour of the text is
 * the pixel that differs most.
 */
object Readability {
    private fun luminance(color: Int): Double {
        fun channel(value: Int): Double {
            val c = value / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(
            (color shr 16) and 0xFF
        ) + 0.7152 * channel((color shr 8) and 0xFF) + 0.0722 * channel(color and 0xFF)
    }

    fun contrast(first: Int, second: Int): Double {
        val a = luminance(first)
        val b = luminance(second)
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }

    /**
     * A list that scrolls to an item places the items on its way outside its own area. They are not
     * on the screen, whatever their position says.
     */
    internal fun insideItsParents(node: androidx.compose.ui.semantics.SemanticsNode): Boolean {
        val centre = node.boundsInRoot.center
        return generateSequence(node.parent) { it.parent }.all { parent ->
            parent.boundsInRoot.isEmpty || parent.boundsInRoot.contains(centre)
        }
    }

    /**
     * A control that is switched off is drawn dimmed on purpose, and accessibility rules leave it
     * out.
     */
    internal fun isDisabled(node: androidx.compose.ui.semantics.SemanticsNode): Boolean =
        generateSequence(node) {
            it.parent
        }.any { it.config.contains(SemanticsProperties.Disabled) }

    internal fun hasDialog(node: androidx.compose.ui.semantics.SemanticsNode): Boolean =
        node.config.contains(SemanticsProperties.IsDialog) || node.children.any(::hasDialog)

    internal fun texts(
        node: androidx.compose.ui.semantics.SemanticsNode
    ): List<androidx.compose.ui.semantics.SemanticsNode> =
        (if (node.config.contains(SemanticsProperties.Text)) listOf(node) else emptyList()) +
            node.children.flatMap(::texts)

    /**
     * The texts on the screen whose colour has less contrast than [minimum] with the colour behind
     * them. It looks at a picture of the whole screen, so a dialog or a sheet, which is a window of
     * its own, is looked at in the same way as the rest. A text is found by its place on the
     * screen. [keep] names a file for the first picture, and [keepProblems] one for the last
     * picture that was found to have a problem. When the picture shows one colour from edge to
     * edge, the list begins with what [BlankPicture] says about the screen. When a window of the
     * system or of another app lies over the app and stays, the test ends with its name, see
     * [DisplayPicture].
     */
    fun problems(
        compose: ComposeTestRule,
        minimum: Double = 2.5,
        keep: String? = null,
        keepProblems: String? = null
    ): List<String> {
        // The picture and the tree of the screen are read one after the other, so a text that moves
        // in between would be judged by the wrong pixels. Only what is wrong at the same place in
        // two readings counts. A frame of an emulator can come out wrong, so what counts is what is
        // wrong at the same place in three readings.
        var found = problemsOnce(compose, minimum, keep)
        // A message of Android or of another app, a toast, can lie over the screen for some seconds
        // and hides the text under it. It is no part of the app.
        var toast = false
        repeat(2) {
            if (found.isEmpty()) return found
            toast = toast || toastShows()
            Thread.sleep(400)
            found = stillHardToRead(found, problemsOnce(compose, minimum, null, keepProblems))
        }
        if (found.isEmpty()) return found
        if (!(toast || toastShows())) return BlankPicture.explained(found, blank)
        // What is wrong then has to be wrong once no message is on the screen.
        val end = System.currentTimeMillis() + 15_000
        while (toastShows() && System.currentTimeMillis() < end) Thread.sleep(200)
        // Android takes a toast off its list of windows a moment before the toast leaves the
        // screen. What is wrong with the app itself stays wrong, so it is in every one of these
        // readings, and a toast that is on its way out is not.
        repeat(5) {
            found = stillHardToRead(found, problemsOnce(compose, minimum, null, keepProblems))
            if (found.isEmpty()) return found
            Thread.sleep(500)
        }
        return BlankPicture.explained(found, blank)
    }

    /** The colour of the last picture when it was one colour from edge to edge, or null. */
    private var blank: Int? = null

    /** Whether a toast of any app is on the screen. */
    internal fun toastShows(): Boolean =
        BottomStrip.shell("dumpsys window windows").lineSequence().any {
            "Window #" in
                it && "Toast" in it
        }

    private fun problemsOnce(
        compose: ComposeTestRule,
        minimum: Double,
        keep: String?,
        keepProblems: String? = null
    ): List<String> {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.waitForIdle(300, 5_000)
        val bitmap = DisplayPicture.ofTheApp()
        blank = BlankPicture.colourOf(bitmap)
        fun save(name: String) {
            val output = InstrumentationRegistry.getArguments()
                .getString("additionalTestOutputDir")
            val directory = (
                output?.let { java.io.File(it) }
                    ?: instrumentation.targetContext.getExternalFilesDir("readability")!!
                ).apply { mkdirs() }
            java.io.File(directory, "$name.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        if (keep != null) save(keep)
        val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true)
        val nodes = roots.fetchSemanticsNodes().map { it }
        val navigationBar = SystemBars.bottom(compose)
        // A window that is created later lies above the earlier ones. A dialog that fills the
        // screen hides what is under it, so only it and the windows above it are looked at.
        val top = nodes.indexOfLast { root ->
            hasDialog(root) && root.size.width >= bitmap.width * 0.95f &&
                root.size.height >= bitmap.height * 0.95f
        }.coerceAtLeast(0)
        // A picture of the screen is several megabytes, and a long run of tests would fill the
        // memory of the test process if they stayed.
        return try {
            (top until nodes.size).flatMap { index ->
                texts(roots[index].fetchSemanticsNode()).mapNotNull { node ->
                    problemOf(node, bitmap, minimum, navigationBar = navigationBar)
                }
            }
                .also { if (it.isNotEmpty() && keepProblems != null) save(keepProblems) }
        } finally {
            bitmap.recycle()
        }
    }

    internal fun problemOf(
        node: androidx.compose.ui.semantics.SemanticsNode,
        bitmap: android.graphics.Bitmap,
        minimum: Double,
        origin: Offset = node.positionOnScreen,
        statusBar: Int = statusBarHeight,
        navigationBar: Int = 0
    ): String? {
        // A list keeps items that it measured for a scroll but did not place, and they are not on
        // the screen.
        if (!node.layoutInfo.isPlaced || node.config.contains(
                SemanticsProperties.HideFromAccessibility
            ) || isDisabled(node) || !insideItsParents(node)
        ) {
            return null
        }
        val (foreground, background) =
            coloursOf(node, bitmap, origin, statusBar, navigationBar) ?: return null
        val ratio = contrast(foreground, background)
        val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString {
            it.text
        }.orEmpty()
        // The text is an argument and no part of the format, because a text with a percent sign,
        // such as "64%", would be read as a format.
        return if (ratio < minimum && text.isNotBlank()) {
            "\"%s\" has contrast %.1f (text #%06X on #%06X) at %s %s shown %s"
                .format(
                    text.take(40),
                    ratio,
                    foreground and 0xFFFFFF,
                    background and 0xFFFFFF,
                    node.positionOnScreen,
                    node.size,
                    node.boundsInRoot
                )
        } else {
            null
        }
    }

    /**
     * The colour of the text of the node that [matcher] finds, as it is on the screen, and the
     * colour behind it.
     */
    fun coloursOfText(
        compose: ComposeTestRule,
        matcher: androidx.compose.ui.test.SemanticsMatcher
    ): Pair<Int, Int> {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.waitForIdle(300, 5_000)
        val bitmap = DisplayPicture.ofTheApp()
        try {
            return coloursOf(
                compose.onNode(matcher, useUnmergedTree = true).fetchSemanticsNode(),
                bitmap
            )
                ?: error("The text is not on the screen")
        } finally {
            bitmap.recycle()
        }
    }

    /** How far two colours are from each other, as the largest difference in one channel. */
    fun distance(first: Int, second: Int): Int = maxOf(
        kotlin.math.abs(((first shr 16) and 0xFF) - ((second shr 16) and 0xFF)),
        kotlin.math.abs(((first shr 8) and 0xFF) - ((second shr 8) and 0xFF)),
        kotlin.math.abs((first and 0xFF) - (second and 0xFF))
    )

    /**
     * The colour of the text and the colour behind it, or null when too little of the text is on
     * the screen to look at.
     */
    private fun coloursOf(
        node: androidx.compose.ui.semantics.SemanticsNode,
        bitmap: android.graphics.Bitmap,
        origin: Offset = node.positionOnScreen,
        statusBar: Int = statusBarHeight,
        navigationBar: Int = 0
    ): Pair<Int, Int>? {
        // The bounds in the window are cut to what shows. A text that something covers or that a
        // list cuts off has no picture to look at.
        val shown = node.boundsInRoot
        if (shown.width < node.size.width * 0.9f || shown.height < node.size.height * 0.9f) {
            return null
        }
        val bounds = androidx.compose.ui.geometry.Rect(
            origin.x,
            origin.y,
            origin.x + node.size.width,
            origin.y + node.size.height
        )
        return coloursIn(bitmap, bounds, statusBar, navigationBar)
    }

    /**
     * The status bar belongs to the system and is drawn over the app. Its icons, which are white in
     * a dark theme, are no part of a text under it. The rows of the matrix start at the top of the
     * screen, so a text there reaches under the bar, and only what lies below it is looked at. The
     * bar at the bottom, such as the three buttons of the navigation, is the same: it is drawn over
     * the app, in a colour of its own.
     */
    private val statusBarHeight get() = Resources.getSystem().getDimensionPixelSize(
        Resources.getSystem().getIdentifier("status_bar_height", "dimen", "android")
    )

    /**
     * The colour of the text and the colour behind it inside [bounds] of the picture, below the
     * first [statusBar] pixel rows and above the last [navigationBar] pixel rows, or null when too
     * little of the text is on the screen to look at. The colour of the text is the colour that is
     * farthest from the background.
     */
    internal fun coloursIn(
        bitmap: android.graphics.Bitmap,
        bounds: androidx.compose.ui.geometry.Rect,
        statusBar: Int,
        navigationBar: Int = 0
    ): Pair<Int, Int>? {
        // A text that a list has composed ahead, outside the screen, or that the screen cuts off,
        // has no picture to look at.
        val visibleWidth = minOf(bounds.right, bitmap.width.toFloat()) - maxOf(bounds.left, 0f)
        val visibleHeight = minOf(bounds.bottom, bitmap.height.toFloat()) - maxOf(bounds.top, 0f)
        if (visibleWidth < bounds.width * 0.9f || visibleHeight < bounds.height * 0.9f) return null
        val lastRow = (bitmap.height - navigationBar).toFloat()
        if (minOf(bounds.bottom, lastRow) - maxOf(bounds.top, statusBar.toFloat()) <
            bounds.height * 0.5f
        ) {
            return null
        }
        val left = bounds.left.toInt().coerceIn(0, bitmap.width - 1)
        val top = maxOf(bounds.top.toInt(), statusBar).coerceIn(0, bitmap.height - 1)
        val right = bounds.right.toInt().coerceIn(left + 1, bitmap.width)
        val bottom = minOf(bounds.bottom, lastRow).toInt().coerceIn(top + 1, bitmap.height)
        if (right - left < 4 || bottom - top < 4) return null
        val width = right - left
        val height = bottom - top
        val pixels = IntArray(width * height).also {
            bitmap.getPixels(it, 0, width, left, top, width, height)
        }
        val counts = HashMap<Int, Int>()
        pixels.forEach { counts.merge(it and 0xF0F0F0, 1, Int::plus) }
        val dominant = counts.maxByOrNull { entry -> entry.value }!!.key
        val background = pixels.first { (it and 0xF0F0F0) == dominant }
        val foreground =
            pixels.maxByOrNull { kotlin.math.abs(luminance(it) - luminance(background)) }
                ?: background
        // A bar of the system cut the box, and what is left of it shows one colour: the letters lie
        // in the part under the bar, so the text cannot be judged here.
        val cut = statusBar > bounds.top || lastRow < bounds.bottom
        if (cut && distance(foreground, background) < 4) return null
        return foreground to background
    }
}

/**
 * The findings of the reading [again] whose text was hard to read at the same place in the reading
 * before it. The colours are left out of the comparison, because they change while Android ends the
 * dimming under a window that has just gone. A text that is hard to read in every reading would
 * otherwise be passed over.
 */
internal fun stillHardToRead(before: List<String>, again: List<String>): List<String> {
    val places = before.map { it.replace(coloursOfAFinding, "") }.toSet()
    return again.filter { it.replace(coloursOfAFinding, "") in places }
}

private val coloursOfAFinding = Regex(""" has contrast \S+ \(text #\w+ on #\w+\)""")
