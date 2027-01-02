package io.github.yyan115.opentune

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.preview.ThemePreviewActivity
import io.github.yyan115.opentune.ui.appThemes
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A page of the preview in one theme after the other. The activity starts with the first theme and
 * is created again for each of the others, with a new window, a new model and nothing that the one
 * before it kept. So every theme is judged on a page that opens in it, and no end and start of an
 * activity lies between two themes.
 */
@UnstableApi
internal object PreviewThemes {
    /** The time in which a page has drawn and the screen has come to rest. */
    private const val REST_MILLIS = 15_000L

    /** The time in which the bar of the buttons shows, and night or day reaches the page. */
    private const val BAR_MILLIS = 5_000L

    /**
     * Shows [page] in every theme and hands [look] the picture of the screen at rest. [ready] waits
     * for what else the picture must show, and it runs on each new activity before the picture is
     * taken. The picture is taken only once every window of the page has drawn a frame, two
     * pictures in a row are the same, they differ from the screen before, and they show what the
     * window of the page holds, except for the player. So the picture never shows the theme before,
     * a page that is not drawn yet or one that still moves, and never the home screen or the
     * picture that Android shows while the page starts. The picture belongs to this function.
     */
    fun forEach(
        compose: ComposeTestRule,
        page: String,
        lyrics: Boolean = false,
        ready: (ActivityScenario<Activity>) -> Unit = {},
        look: (theme: String, picture: Bitmap) -> Unit
    ) {
        var before = screen()
        val intent = Intent(
            InstrumentationRegistry.getInstrumentation().targetContext,
            ThemePreviewActivity::class.java
        ).putExtra("page", page).putExtra("theme", appThemes.first().id).putExtra("lyrics", lyrics)
            .putExtra(ThemePreviewActivity.AS_NEW, true)
        ActivityScenario.launch<Activity>(intent).use { scenario ->
            appThemes.map { it.id }.forEachIndexed { index, theme ->
                if (index > 0) {
                    scenario.onActivity { it.intent.putExtra("theme", theme) }
                    val _ = scenario.recreate()
                }
                compose.waitForIdle()
                ready(scenario)
                check(DisplayPicture.drawFrame(compose, REST_MILLIS)) { "The page drew no frame" }
                val picture = atRest(before, scenario, "The $page page in $theme", page == "player")
                before.recycle()
                before = picture
                look(theme, picture)
            }
        }
        before.recycle()
    }

    /** Looks at the activity until [holds] or [limit] are over, and says whether it held. */
    fun waitFor(
        scenario: ActivityScenario<Activity>,
        limit: Long = BAR_MILLIS,
        holds: (Activity) -> Boolean
    ): Boolean {
        val end = System.currentTimeMillis() + limit
        while (true) {
            var held = false
            scenario.onActivity { held = holds(it) }
            if (held || System.currentTimeMillis() > end) return held
            Thread.sleep(20)
        }
    }

    /** The height in pixels of the bar at the bottom, as the window of [activity] has it. */
    fun barHeight(activity: Activity): Int =
        ViewCompat.getRootWindowInsets(activity.window.decorView)
            ?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0

    /**
     * Whether the three buttons are at the bottom. Their bar takes touches, which the strip for the
     * gestures does not, and on a large phone with Android 12 it is only 36 dp high.
     */
    fun hasBar(activity: Activity) = (
        ViewCompat.getRootWindowInsets(activity.window.decorView)
            ?.getInsets(WindowInsetsCompat.Type.tappableElement())?.bottom ?: 0
        ) > 0

    /** The screen as it is, which the activity is about to cover. */
    private fun screen(): Bitmap {
        val end = System.currentTimeMillis() + REST_MILLIS
        var picture = DisplayPicture.asItIs()
        while (picture == null &&
            System.currentTimeMillis() < end
        ) {
            picture = DisplayPicture.asItIs()
        }
        return checkNotNull(picture) { "Android gave no picture of the display" }
    }

    /**
     * Whether the display shows the window of the page. The frames of a page are ready before the
     * display shows them, and the picture of the start can still be there when no list names it.
     * Some rows between the bars are compared. The player lies in a window of its own, whose copy
     * is not the same as the picture, so it is judged without this. So is every page on Android 10,
     * which takes the picture of a large screen from the smaller display of the emulator.
     */
    private fun shows(scenario: ActivityScenario<Activity>, picture: Bitmap): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return true
        lateinit var window: Window
        scenario.onActivity { window = it.window }
        val page = Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888)
        val copied = CountDownLatch(1)
        var result = PixelCopy.ERROR_UNKNOWN
        val done = PixelCopy.OnPixelCopyFinishedListener {
            result = it
            copied.countDown()
        }
        PixelCopy.request(window, page, done, Handler(Looper.getMainLooper()))
        if (!copied.await(REST_MILLIS, TimeUnit.MILLISECONDS) || result != PixelCopy.SUCCESS) {
            return false
        }
        val drawn = IntArray(page.width)
        val shown = IntArray(page.width)
        val same = (page.height / 5 until page.height * 4 / 5 step 40).all { row ->
            page.getPixels(drawn, 0, page.width, 0, row, page.width, 1)
            picture.getPixels(shown, 0, page.width, 0, row, page.width, 1)
            drawn.contentEquals(shown)
        }
        page.recycle()
        return same
    }

    /** The picture of the page once the screen no longer changes and is not the one [before]. */
    private fun atRest(
        before: Bitmap,
        scenario: ActivityScenario<Activity>,
        page: String,
        inItsOwnWindow: Boolean
    ): Bitmap {
        val end = System.currentTimeMillis() + REST_MILLIS
        var last = DisplayPicture.ofTheApp()
        while (true) {
            val next = DisplayPicture.ofTheApp()
            val still = DisplayPicture.sameBelowTheStatusBar(last, next)
            last.recycle()
            val changed = still && !DisplayPicture.sameBelowTheStatusBar(before, next)
            if (changed && (inItsOwnWindow || shows(scenario, next))) return next
            if (System.currentTimeMillis() > end) {
                next.recycle()
                throw AssertionError(
                    when {
                        changed -> "$page never showed, the display has another picture"
                        still -> "$page never showed, the screen is the one from before"
                        else -> "$page does not come to rest"
                    }
                )
            }
            last = next
        }
    }
}
