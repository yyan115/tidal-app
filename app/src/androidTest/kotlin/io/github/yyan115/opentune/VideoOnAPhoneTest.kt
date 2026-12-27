package io.github.yyan115.opentune

import android.content.Context
import android.os.PowerManager
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.VideoState
import io.github.yyan115.opentune.ui.VideoStateKey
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

    /** Opens a video of [seconds] seconds. */
    private fun open(seconds: Int) = compose.runOnIdle {
        tidal.video = server.serve(SongFiles.wav(16, 8_000, 8_000 * seconds) { it % 1_000 })
        model.settings { it.copy(offline = false, welcomeDone = true, setupPending = false) }
        model.open(Release("55", "A video", "Artist", type = ReleaseType.VIDEO))
    }

    @After fun close() {
        compose.runOnIdle { model.closeVideo() }
        // The screen lets go of the player here, on the main thread. What is left when the rule
        // ends runs on the thread of the test, which the player refuses.
        compose.waitForIdle()
    }

    private fun state(): VideoState? = compose.onAllNodes(hasTestTag("video-player"))
        .fetchSemanticsNodes().singleOrNull()?.config?.get(VideoStateKey)

    private fun keepsTheScreenOn(): Boolean {
        fun asks(view: View): Boolean = view.keepScreenOn ||
            (view is ViewGroup && (0 until view.childCount).any { asks(view.getChildAt(it)) })
        return compose.runOnIdle { asks(compose.activity.window.decorView) }
    }

    private fun plays() = state()?.playing == true

    private fun press(name: Int) {
        compose.onNodeWithContentDescription(compose.activity.getString(name)).performClick()
    }

    /** Changes dark mode as the phone does at sunset, and waits for the new screen. */
    private fun change(darkMode: Boolean) {
        val before = compose.activity
        display.night(darkMode)
        compose.waitUntil(20_000) { compose.activity !== before && state() != null }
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
        val paused = checkNotNull(state()).position
        change(darkMode = false)
        compose.waitForIdle()
        assertEquals("A paused video plays", false, plays())
        // The page reads the place twice a second, so the last reading can be a little old.
        val moved = checkNotNull(state()).position - paused
        assertTrue("It moved by $moved ms", moved in 0..1_000)
        val asked = tidal.log.count { "videos/55/playbackinfopostpaywall" in it }
        assertEquals("Requests for the address", 1, asked)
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
