package io.github.yyan115.opentune

import android.content.Context
import android.os.PowerManager
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.VideoState
import io.github.yyan115.opentune.ui.VideoStateKey
import io.github.yyan115.opentune.ui.VideoViewModel
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A music video in the app while the phone goes on around it. The video is a file with sound alone,
 * from a server on the device.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class VideoOnAPhoneTest {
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

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private fun sound(seconds: Int) = SongFiles.wav(16, 8_000, 8_000 * seconds) { it % 1_000 }

    private val video = Release("55", "A video", "Artist", type = ReleaseType.VIDEO)

    /** Opens a video of [seconds] seconds. */
    private fun open(seconds: Int) = compose.runOnIdle {
        tidal.video = server.serve(sound(seconds))
        model.settings { it.copy(offline = false, welcomeDone = true, setupPending = false) }
        model.open(video)
    }

    @After fun close() {
        compose.runOnIdle { model.closeVideo() }
        // The screen lets go of the player here, on the main thread. What is left when the rule
        // ends runs on the thread of the test, which the player refuses.
        compose.waitForIdle()
    }

    // While the screen is built again there is no root, and no state.
    private fun state(): VideoState? = compose.onAllNodes(hasTestTag("video-player"))
        .fetchSemanticsNodes(atLeastOneRootRequired = false).singleOrNull()
        ?.config?.get(VideoStateKey)

    private fun keepsTheScreenOn(): Boolean {
        fun asks(view: View): Boolean = view.keepScreenOn ||
            (view is ViewGroup && (0 until view.childCount).any { asks(view.getChildAt(it)) })
        return compose.runOnIdle { asks(compose.activity.window.decorView) }
    }

    private fun plays() = state()?.playing == true

    private fun press(name: Int) {
        compose.onNodeWithContentDescription(compose.activity.getString(name)).performClick()
    }

    /** Where the player of the open video stands. */
    private fun place(): Long = compose.runOnUiThread {
        val videos = ViewModelProvider(compose.activity)[VideoViewModel::class.java]
        videos.open(video, offline = false).player.currentPosition
    }

    /** Changes dark mode as the phone does at sunset, and waits for the new screen. */
    private fun change(darkMode: Boolean) {
        val before = compose.activity
        display.night(darkMode)
        compose.waitUntil(20_000) { compose.activity !== before && state() != null }
    }

    // Fixes: Play button of a music video doing nothing after the video failed
    // Fixes: Play button of a music video doing nothing after its end
    @Test fun aVideoThatFailedPlaysAfterPlayAndStartsAgainAfterItsEnd() {
        tidal.refuse = "videos/55" to 503
        open(seconds = 4)
        // Home can show the same reason below the video.
        val reason = hasText(compose.activity.getString(R.string.error_http_server)) and
            hasAnyAncestor(hasTestTag("video-player"))
        fun failed() = compose.onAllNodes(reason, useUnmergedTree = true).fetchSemanticsNodes()
            .isNotEmpty()
        compose.waitUntil(40_000) { failed() }
        tidal.refuse = null
        // The player asks for the file again when the video starts again.
        tidal.video = server.serve(sound(seconds = 4))
        press(R.string.video_play)
        compose.waitUntil(20_000) { plays() }
        assertEquals("The reason is gone", false, failed())
        compose.waitUntil(20_000) { !plays() && (state()?.position ?: 0) > 3_000 }
        val again = compose.activity.getString(R.string.video_play)
        if (compose.onAllNodes(hasContentDescription(again)).fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithTag("video-player").performClick()
        }
        // Where the video stands at each start is kept as it happens, so a late look finds it.
        val starts = CopyOnWriteArrayList<Long>()
        compose.runOnUiThread {
            val videos = ViewModelProvider(compose.activity)[VideoViewModel::class.java]
            val player = videos.open(video, offline = false).player
            player.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) starts += player.currentPosition
                }
            })
        }
        press(R.string.video_play)
        compose.waitUntil(20_000) { starts.isNotEmpty() }
        assertTrue("The video started again at ${starts.first()} ms", starts.first() < 3_000)
    }

    // Fixes: Music video starting over after a change to dark mode or of the text size
    @Test fun aVideoKeepsItsPlaceAndItsPauseWhenThePhoneChangesToDarkMode() {
        display.night(false)
        open(seconds = 60)
        compose.waitUntil(20_000) { (state()?.position ?: 0) > 3_000 }
        change(darkMode = true)
        compose.waitUntil(10_000) { plays() }
        val place = checkNotNull(state()).position
        assertTrue("It goes on at $place", place >= 3_000)
        press(R.string.video_pause)
        compose.waitUntil(10_000) { !plays() }
        // The page reads the place twice a second, so what it shows right after the pause is old.
        compose.waitUntil(20_000) { state()?.position == place() }
        val paused = place()
        change(darkMode = false)
        compose.waitForIdle()
        assertEquals("A paused video plays", false, plays())
        assertEquals("The place of the paused video", paused, place())
        compose.waitUntil(20_000) { state()?.position == paused }
        val asked = tidal.log.count { "videos/55/playbackinfopostpaywall" in it }
        assertEquals("Requests for the address", 1, asked)
    }

    /** Android 17 can stop the app for a moment on this way. */
    @Test fun aVideoPlaysOnInTheSmallWindow() {
        val activity = compose.activity
        open(seconds = 60)
        compose.waitUntil(20_000) { plays() }
        val _ = ScreenOverride.shell("input keyevent KEYCODE_HOME")
        val end = System.currentTimeMillis() + 20_000
        fun small() = activity.isInPictureInPictureMode &&
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        while (!small()) {
            check(System.currentTimeMillis() < end) {
                "The small window: ${activity.lifecycle.currentState}"
            }
            Thread.sleep(50)
        }
        val _ = QuietScreen.settle(1_000, 20_000)
        val place = place()
        // The video has a time of its own to go on, whatever the way to the small window took.
        val goesOn = System.currentTimeMillis() + 20_000
        while (place() < place + 1_000) {
            check(System.currentTimeMillis() < goesOn) { "The video stands still at ${place()}" }
            Thread.sleep(50)
        }
    }

    // Fixes: Screen turning off in the middle of a music video
    @Test fun aVideoPlaysOnPastTheTimeAfterWhichTheScreenTurnsOff() {
        val power = compose.activity.getSystemService(Context.POWER_SERVICE) as PowerManager
        open(seconds = 60)
        compose.waitUntil(20_000) { plays() }
        // The time counts from the last touch, so without the video the screen can go off at once.
        display.turnsOffAfter(milliseconds = 10_000)
        val end = checkNotNull(state()).position + 14_000
        compose.waitUntil(40_000) {
            !power.isInteractive || (state()?.position ?: 0) > end
        }
        assertTrue("The screen is on", power.isInteractive)
        assertTrue("The video plays", plays())
        assertEquals("While it plays", true, keepsTheScreenOn())
        compose.runOnIdle { model.closeVideo() }
        compose.waitForIdle()
        assertEquals("After it was closed", false, keepsTheScreenOn())
    }
}
