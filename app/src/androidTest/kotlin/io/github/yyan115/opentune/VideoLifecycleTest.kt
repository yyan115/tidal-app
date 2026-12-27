package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.MusicVideo
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A video pauses when its activity stops being visible, which is how a closed picture-in-picture
 * window arrives, and it starts only while its activity is visible.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class VideoLifecycleTest {
    @get:Rule(order = -5)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -4)
    val tidal = FakeTidal()

    @get:Rule(order = -3)
    val server = VideoServer()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val open = mutableStateOf(true)

    /** Shows the page of a video of one minute. The app says whether it plays or loads to play. */
    private fun show() {
        tidal.video = server.serve(SongFiles.wav(16, 8_000, 8_000 * 60) { it % 1_000 })
        val video = Release("55", "A video", "Artist", type = ReleaseType.VIDEO)
        compose.setContent {
            OpenTuneTheme("dark") { MusicVideo(video.takeIf { open.value }, false) {} }
        }
    }

    @After fun close() {
        // The screen lets go of the player here, on the main thread.
        compose.runOnIdle { open.value = false }
        compose.waitForIdle()
    }

    private fun move(state: Lifecycle.State) {
        val _ = compose.activityRule.scenario.moveToState(state)
    }

    private fun assertPlays(plays: Boolean) = compose.runOnUiThread {
        if (plays) assertTrue(app.videoPlays) else assertFalse(app.videoPlays)
    }

    @Test fun thePlayerPausesWhenTheActivityStopsAndPlaysOnWhileItIsOnlyPaused() {
        show()
        compose.waitUntil(20_000) { app.videoPlays }
        // An activity in picture-in-picture is paused and still visible, so the video plays on.
        move(Lifecycle.State.STARTED)
        assertPlays(true)
        move(Lifecycle.State.CREATED)
        assertPlays(false)
        move(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        assertPlays(false)
    }

    // Fixes: Music video starting to play with the screen off
    @Test fun aVideoWhoseAddressComesWhileNobodySeesItWaitsForTheListener() {
        tidal.hold = "playbackinfopostpaywall"
        show()
        compose.waitUntil(20_000) { tidal.waiting.get() == 1 }
        move(Lifecycle.State.CREATED)
        val before = server.requests
        tidal.hold = null
        val end = System.currentTimeMillis() + 20_000
        while (server.requests == before && System.currentTimeMillis() < end) {
            // The work of the page runs on the clock of the test, which nothing else moves here.
            compose.mainClock.advanceTimeByFrame()
            Thread.sleep(20)
        }
        assertTrue("The player asked for the video", server.requests > before)
        assertPlays(false)
        move(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        assertPlays(false)
        // The button comes when the video can play. Until then the page shows that it loads.
        val play = hasContentDescription(app.getString(R.string.video_play))
        compose.waitUntil(20_000) { compose.onAllNodes(play).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(play).performClick()
        compose.waitUntil(20_000) { app.videoPlays }
    }
}
