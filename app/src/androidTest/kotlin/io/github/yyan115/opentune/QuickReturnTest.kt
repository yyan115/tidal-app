package io.github.yyan115.opentune

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.VideoViewModel
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A listener who opens the app again while a video goes into the small window. The test drives the
 * app without the rule of Compose, whose clock runs what a screen leaves behind on the thread of
 * the test.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class QuickReturnTest {
    @get:Rule(order = -6)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -5)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -4)
    val tidal = FakeTidal()

    @get:Rule(order = -3)
    val server = VideoServer()

    @get:Rule(order = -2)
    val display = DisplaySettings()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp

    private fun <T : Any> onMain(read: () -> T): T {
        val value = AtomicReference<T>()
        instrumentation.runOnMainSync { value.set(read()) }
        return value.get()
    }

    private fun until(wanted: String, done: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 20_000
        while (!done()) {
            check(SystemClock.uptimeMillis() < end) { "Not in time: $wanted" }
            Thread.sleep(50)
        }
    }

    /** Whether the display shows the button in the middle of the video. */
    private fun theButtonShows(): Boolean {
        val picture = checkNotNull(DisplayPicture.asItIs())
        val reach = picture.width / 10
        val shows = (-reach..reach).any { down ->
            (-reach..reach).any { across ->
                val x = picture.width / 2 + across
                Color.red(picture.getPixel(x, picture.height / 2 + down)) > 200
            }
        }
        picture.recycle()
        return shows
    }

    private fun tapTheMiddle() {
        val picture = checkNotNull(DisplayPicture.asItIs())
        val _ = ScreenOverride.shell("input tap " + picture.width / 2 + " " + picture.height / 2)
        picture.recycle()
    }

    // Fixes: Black screen on Android 14 and 15 after reopening the app while a video moves into the small window
    @Test fun theVideoShowsWhenTheAppIsOpenedAgainWhileItGoesSmall() {
        assumeTrue(
            "Android 14 and 15 draw the app in its place from its own task",
            Build.VERSION.SDK_INT in 34..35
        )
        // Without the repair most of these returns leave the screen black. Android is on the way
        // into the small window once it has paused the app.
        returnsShowTheVideo(8) { screen ->
            until("the app is left") { !onMain { screen.isResumed() } }
        }
    }

    // Fixes: Black screen on Android 16 after reopening the app while a video moves into the small window
    @Test fun theVideoShowsOnAndroid16WhenTheAppIsOpenedAgainWhileItGoesSmall() {
        assumeTrue(
            "Android 16 draws the app in its place from another task",
            Build.VERSION.SDK_INT == 36
        )
        // Without the repair about one return in eight leaves the screen black, when the tap comes
        // a tenth of a second after Android has paused the app.
        returnsShowTheVideo(16) { screen ->
            until("the app is left") { !onMain { screen.isResumed() } }
            val left = SystemClock.uptimeMillis()
            until("the moment of the tap") {
                SystemClock.uptimeMillis() >= left + ON_THE_WAY_MILLIS
            }
        }
    }

    private fun MainActivity.isResumed() = lifecycle.currentState == Lifecycle.State.RESUMED

    /**
     * Leaves a video with the home button, waits until [left] and opens the app again, [returns]
     * times.
     */
    private fun returnsShowTheVideo(returns: Int, left: (MainActivity) -> Unit) {
        val video = Release("55", "A video", "Artist", type = ReleaseType.VIDEO)
        tidal.video = server.serve(SongFiles.wav(16, 8_000, 8_000 * 60) { it % 1_000 })
        instrumentation.runOnMainSync {
            app.settings.update {
                it.copy(offline = false, welcomeDone = true, setupPending = false)
            }
        }
        val launch = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val screen = instrumentation.startActivitySync(launch) as MainActivity
        val tap = "am start -n " + app.packageName + "/" + MainActivity::class.java.name +
            " -a android.intent.action.MAIN -c android.intent.category.LAUNCHER"
        fun resumed() = onMain { screen.isResumed() }
        try {
            instrumentation.runOnMainSync {
                ViewModelProvider(screen)[MainViewModel::class.java].open(video)
            }
            // The button, or the sign of the loading in its place.
            until("the video") { theButtonShows() }
            // A video that loads starts once its address is here, also after a pause, so the
            // pause waits until it has loaded.
            val open = onMain {
                ViewModelProvider(screen)[VideoViewModel::class.java].open(video, offline = false)
            }
            until("the loaded video") { onMain { !open.loading } }
            instrumentation.runOnMainSync { open.player.pause() }
            // A video that is paused keeps its buttons, which the display then has to show. A
            // phone that stood still hid them before the pause, and a tap shows them again.
            val drawn = SystemClock.uptimeMillis() + 5_000
            while (!theButtonShows() && SystemClock.uptimeMillis() < drawn) Thread.sleep(50)
            if (!theButtonShows()) tapTheMiddle()
            until("the buttons of the paused video") { theButtonShows() }
            repeat(returns) { run ->
                val _ = ScreenOverride.shell("input keyevent KEYCODE_HOME")
                left(screen)
                // A tap while the app is on its way into the small window can be lost, and a
                // listener taps again.
                var taps = 0
                while (!resumed()) {
                    check(taps++ < 5) { "The app does not come back after five taps" }
                    val _ = ScreenOverride.shell(tap)
                    val end = SystemClock.uptimeMillis() + 3_000
                    while (!resumed() && SystemClock.uptimeMillis() < end) {
                        Thread.sleep(50)
                    }
                }
                instrumentation.uiAutomation.waitForIdle(1_000, 20_000)
                until("the video after return " + run) { theButtonShows() }
            }
        } finally {
            instrumentation.runOnMainSync { screen.finish() }
        }
    }

    private companion object {
        const val ON_THE_WAY_MILLIS = 100L
    }
}
