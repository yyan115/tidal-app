package io.github.yyan115.opentune

import android.content.res.Resources
import android.graphics.Bitmap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A picture of the display. A test that judges the colours of the app takes [ofTheApp], because the
 * display also shows what lies over the app. A notice of Android that another app does not answer
 * dims the whole screen to 40 % of its brightness, and seven tests of one run then said that texts
 * of the app are hard to read.
 */
object DisplayPicture {
    /** The time in which a window that lies over the app may go by itself. */
    const val PATIENCE_MILLIS = 10_000L

    /** The time in which a screen that no longer changes gives two pictures that are the same. */
    private const val STILL_MILLIS = 2_000L

    /** The time that counts now. A test of a window that stays makes it short. */
    var patienceMillis = PATIENCE_MILLIS

    /** What stayed over the app at the last reading. It is not waited for again. */
    private var stayed = emptyList<ScreenWindow>()

    /**
     * The display while no window of the system or of another app lies over the app. A window that
     * does is given a short time to go. When it stays, the test ends with the name of the window
     * and of its owner, and no colour is judged. The bars of the system and the keyboard are no
     * such window, and neither is a toast, which [Readability] waits for.
     */
    fun ofTheApp(): Bitmap {
        val end = System.currentTimeMillis() + patienceMillis
        while (true) {
            var over = ScreenWindows.overTheApp()
            if (over.isEmpty()) {
                val picture = asItIs()
                // A window can come up while the picture is taken.
                over = ScreenWindows.overTheApp()
                if (over.isEmpty() && picture != null) {
                    stayed = emptyList()
                    return picture
                }
                picture?.recycle()
            }
            val late = System.currentTimeMillis() > end
            if (over.isNotEmpty() && (late || over == stayed)) {
                stayed = over
                throw OtherWindowOverTheApp(over)
            }
            if (late) throw AssertionError("Android gave no picture of the display")
            Thread.sleep(200)
        }
    }

    /**
     * The picture of the app once it no longer changes: two pictures in a row show the same, and
     * before each of them every window of the app has sent a new frame to the display, so neither
     * shows what was there before. Null when a window draws no frame or the screen does not come to
     * rest in time, so that the caller waits for it in another way. [second] takes the second
     * picture of each pair, which is the one that is returned.
     */
    fun still(compose: ComposeTestRule, second: () -> Bitmap? = ::ofTheApp): Bitmap? {
        if (!drawFrame(compose, STILL_MILLIS)) return null
        var last = asItIs() ?: return null
        val end = System.currentTimeMillis() + STILL_MILLIS
        while (System.currentTimeMillis() < end && drawFrame(compose, STILL_MILLIS)) {
            val next = second() ?: break
            val same = sameBelowTheStatusBar(last, next)
            last.recycle()
            if (same) return next
            last = next
        }
        last.recycle()
        return null
    }

    /**
     * Asks every window of the app for a new frame and waits until the display has each of them.
     * False when one of them draws none within [millis].
     */
    fun drawFrame(compose: ComposeTestRule, millis: Long): Boolean {
        val views = compose.onAllNodes(isRoot()).fetchSemanticsNodes()
            .map { (it.root as ViewRootForTest).view }
        val frames = CountDownLatch(views.size)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            views.forEach { view ->
                view.viewTreeObserver.registerFrameCommitCallback { frames.countDown() }
                view.invalidate()
            }
        }
        return frames.await(millis, TimeUnit.MILLISECONDS)
    }

    /** The clock of the status bar changes by itself, so the rows of the bar are left out. */
    fun sameBelowTheStatusBar(first: Bitmap, second: Bitmap): Boolean {
        if (first.width != second.width || first.height != second.height) return false
        val system = Resources.getSystem()
        val top = system.getDimensionPixelSize(
            system.getIdentifier("status_bar_height", "dimen", "android")
        )
        val one = IntArray(first.width)
        val other = IntArray(first.width)
        return (top until first.height).all { row ->
            first.getPixels(one, 0, first.width, 0, row, first.width, 1)
            second.getPixels(other, 0, second.width, 0, row, second.width, 1)
            one.contentEquals(other)
        }
    }

    /**
     * The display with everything that is on it, for a picture that a person looks at, or null when
     * Android gives none.
     */
    fun asItIs(): Bitmap? =
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
}

/** The end of a test that cannot see the app. It says nothing about the colours of the app. */
class OtherWindowOverTheApp(over: List<ScreenWindow>) :
    AssertionError(
        "The app cannot be seen, so none of its colours was read. Over it lies " +
            over.joinToString(" and ") { "the window \"${it.title}\" of ${it.owner}" }
    )
