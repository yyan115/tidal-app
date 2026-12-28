package io.github.yyan115.opentune

import android.app.Activity
import android.content.Intent
import android.content.res.Resources
import android.graphics.Bitmap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.isRoot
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
     * pictures in a row are the same, and they differ from the screen before. So it never shows the
     * theme before, a page that is not drawn yet or one that still moves. The picture belongs to
     * this function.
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
                drawFrame(compose)
                val picture = atRest(before, "The $page page in $theme")
                before.recycle()
                before = picture
                look(theme, picture)
            }
        }
        before.recycle()
    }

    /** Looks at the activity until [holds] or [BAR_MILLIS] are over, and says whether it held. */
    fun waitFor(scenario: ActivityScenario<Activity>, holds: (Activity) -> Boolean): Boolean {
        val end = System.currentTimeMillis() + BAR_MILLIS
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

    /** The three buttons need a bar of 48 dp. A smaller inset is no such bar. */
    fun hasBar(activity: Activity) =
        barHeight(activity) >= 40 * activity.resources.displayMetrics.density

    /** Waits until every window of the page has sent a new frame to the screen. */
    private fun drawFrame(compose: ComposeTestRule) {
        val views = compose.onAllNodes(isRoot()).fetchSemanticsNodes()
            .map { (it.root as ViewRootForTest).view }
        val frames = CountDownLatch(views.size)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            views.forEach { view ->
                view.viewTreeObserver.registerFrameCommitCallback { frames.countDown() }
                view.invalidate()
            }
        }
        check(frames.await(REST_MILLIS, TimeUnit.MILLISECONDS)) { "The page drew no frame" }
    }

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

    /** The picture of the app once the screen no longer changes and is not the one [before]. */
    private fun atRest(before: Bitmap, page: String): Bitmap {
        val end = System.currentTimeMillis() + REST_MILLIS
        var last = DisplayPicture.ofTheApp()
        while (true) {
            val next = DisplayPicture.ofTheApp()
            val still = sameBelowTheStatusBar(last, next)
            last.recycle()
            if (still && !sameBelowTheStatusBar(before, next)) return next
            if (System.currentTimeMillis() > end) {
                next.recycle()
                throw AssertionError(
                    if (still) {
                        "$page never showed, the screen is the one from before"
                    } else {
                        "$page does not come to rest"
                    }
                )
            }
            last = next
        }
    }

    /** The clock of the status bar changes by itself, so the rows of the bar are left out. */
    private fun sameBelowTheStatusBar(first: Bitmap, second: Bitmap): Boolean {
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
}
