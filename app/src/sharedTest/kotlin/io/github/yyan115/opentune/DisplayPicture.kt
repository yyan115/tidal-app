package io.github.yyan115.opentune

import android.content.res.Resources
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.Window
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.AssumptionViolatedException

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

    /** The distance of the pixels that are looked at, in both directions. */
    private const val SAMPLE = 6

    /** The bits of a pixel that hold its colour, without its opacity. */
    private const val RGB = 0xFFFFFF

    /** The time that counts now. A test of a window that stays makes it short. */
    var patienceMillis = PATIENCE_MILLIS

    /** What stayed over the app at the last reading. It is not waited for again. */
    private var stayed = emptyList<ScreenWindow>()

    /** The name of the running test, which the runner of the device tests sets. */
    var test = "an earlier test"

    /** The test that found the display black where the app is, while it stays so. */
    private var blackSince: String? = null

    /** Takes the picture of the display. A test of a display that shows nothing takes its own. */
    var camera: () -> Bitmap? = ::asItIs

    /** What the frame that Android holds of a window shows. */
    enum class Frame {
        /** Something other than black. */
        PICTURE,

        /** Black, such as a page of the app that is black. */
        BLACK,

        /** The window has drawn nothing yet, or Android gave no copy of its frame. */
        NOTHING_YET
    }

    /** Reads the frame of a window. A test of a window that draws late takes its own. */
    var frameOf: (Window) -> Frame = ::copyOfTheFrame

    /**
     * The display while no window of the system or of another app lies over the app. A window that
     * does is given a short time to go. When it stays, the test ends with the name of the window
     * and of its owner, and no colour is judged. The bars of the system and the keyboard are no
     * such window, and neither is a toast, which [Readability] waits for.
     *
     * A display can also show black in the place of the app while no window lies over it, and the
     * window of the app holds its picture. An emulator of Android 15 did this for twenty minutes
     * after a screen had ended in the middle of a change to day, and 33 tests said that texts
     * cannot be read. The
     * first test that meets it fails with this reason. While it lasts, a later test that needs a
     * picture is left out with the name of the first.
     */
    fun ofTheApp(): Bitmap {
        val end = System.currentTimeMillis() + patienceMillis
        while (true) {
            var over = ScreenWindows.overTheApp()
            var seen = Seen.THE_APP
            if (over.isEmpty()) {
                val picture = camera()
                // A window can come up while the picture is taken.
                over = ScreenWindows.overTheApp()
                if (over.isEmpty() && picture != null) {
                    seen = seenIn(picture)
                    if (seen == Seen.THE_APP) {
                        stayed = emptyList()
                        blackSince = null
                        return picture
                    }
                }
                picture?.recycle()
            }
            val late = System.currentTimeMillis() > end
            if (seen == Seen.HIDDEN) stopForTheHiddenApp(late)
            if (over.isNotEmpty() && (late || over == stayed)) {
                stayed = over
                throw OtherWindowOverTheApp(over)
            }
            if (late) {
                val why = if (seen == Seen.NOTHING_YET) {
                    "The window of the app has drawn nothing in $patienceMillis ms"
                } else {
                    "Android gave no picture of the display"
                }
                throw AssertionError(why)
            }
            Thread.sleep(200)
        }
    }

    /** What a picture of the display stands for. */
    private enum class Seen { THE_APP, HIDDEN, NOTHING_YET }

    /**
     * Ends the test while the display hides the app. The first test fails once [late] says that
     * the display had its time. A later one is left out at once.
     */
    private fun stopForTheHiddenApp(late: Boolean) {
        blackSince?.takeIf { it != test }?.let { first ->
            throw AssumptionViolatedException(
                "The display has shown black in the place of the app since $first, which failed " +
                    "for it"
            )
        }
        if (!late) return
        blackSince = test
        // The cause is not known. The layers of the display say which one hides the app.
        BottomStrip.shell("dumpsys SurfaceFlinger").lineSequence()
            .forEach { Log.w("DisplayPicture", it) }
        throw DisplayHidesTheApp()
    }

    /**
     * What the picture of the display shows. It is black between the bars of the system while it
     * hides the app, whose window then holds something else, and while a window of the app has
     * drawn nothing yet. A black page of the app is black in its window too.
     */
    private fun seenIn(picture: Bitmap): Seen {
        if (!blackBetweenTheBars(picture)) return Seen.THE_APP
        val frames = windowsInFront().map(frameOf)
        return when {
            Frame.PICTURE in frames -> Seen.HIDDEN
            Frame.NOTHING_YET in frames -> Seen.NOTHING_YET
            else -> Seen.THE_APP
        }
    }

    private fun barHeight(name: String): Int {
        val system = Resources.getSystem()
        val id = system.getIdentifier(name, "dimen", "android")
        return if (id == 0) 0 else system.getDimensionPixelSize(id)
    }

    private fun blackBetweenTheBars(picture: Bitmap): Boolean {
        val rows = barHeight("status_bar_height") until
            picture.height - barHeight("navigation_bar_height")
        return !rows.isEmpty() && rows.step(SAMPLE).all { y ->
            // The frame of a window is empty where a video lies behind it.
            (0 until picture.width step SAMPLE).all { x -> picture.getPixel(x, y) and RGB == 0 }
        }
    }

    private fun windowsInFront(): List<Window> {
        var windows = emptyList<Window>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            windows = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED).map { it.window }
        }
        return windows
    }

    /** The frame of [window] that Android holds. */
    fun copyOfTheFrame(window: Window): Frame {
        val view = window.peekDecorView() ?: return Frame.NOTHING_YET
        if (view.width == 0 || view.height == 0) return Frame.NOTHING_YET
        val frame = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val copied = CountDownLatch(1)
        var result = PixelCopy.ERROR_UNKNOWN
        // A window without a surface has no frame, and the request refuses it.
        val asked = runCatching {
            PixelCopy.request(window, frame, {
                result = it
                copied.countDown()
            }, Handler(Looper.getMainLooper()))
        }.isSuccess
        val answered = asked && copied.await(STILL_MILLIS, TimeUnit.MILLISECONDS) &&
            result == PixelCopy.SUCCESS
        val held = when {
            // A window that has drawn nothing gives no data, and a busy phone can be slower than
            // the wait, so the display is looked at again.
            !answered -> Frame.NOTHING_YET

            blackBetweenTheBars(frame) -> Frame.BLACK

            else -> Frame.PICTURE
        }
        frame.recycle()
        return held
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
open class TheAppCannotBeSeen(why: String) :
    AssertionError("The app cannot be seen, so none of its colours was read. $why")

class OtherWindowOverTheApp(over: List<ScreenWindow>) :
    TheAppCannotBeSeen(
        "Over it lies " +
            over.joinToString(" and ") { "the window \"${it.title}\" of ${it.owner}" }
    )

/** The display shows black in the place of the app, and no window lies over it. */
class DisplayHidesTheApp :
    TheAppCannotBeSeen(
        "The display shows black where the app is, while the window of the app holds a picture " +
            "and no other window lies over it. Android does not show the app."
    )
