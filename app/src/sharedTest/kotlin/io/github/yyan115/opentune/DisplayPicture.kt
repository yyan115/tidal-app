package io.github.yyan115.opentune

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry

/**
 * A picture of the display. A test that judges the colours of the app takes [ofTheApp], because the
 * display also shows what lies over the app. A notice of Android that another app does not answer
 * dims the whole screen to 40 % of its brightness, and seven tests of one run then said that texts
 * of the app are hard to read.
 */
object DisplayPicture {
    /** The time in which a window that lies over the app may go by itself. */
    const val PATIENCE_MILLIS = 10_000L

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
