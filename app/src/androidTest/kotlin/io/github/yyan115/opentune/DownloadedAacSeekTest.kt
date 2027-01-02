package io.github.yyan115.opentune

import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A download of AAC of version 0.8.5 is the segments of its stream one after another, a fragmented
 * MP4 without an index. A tap on the seek bar of the player goes to the place of the finger in it.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadedAacSeekTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val held get() = checkNotNull(PlaybackService.openSession).player

    /** The number of times that the player was sent to another place. */
    private var moves = 0

    private val listener = object : Player.Listener {
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) moves++
        }
    }

    @After fun stopThePlayer() {
        compose.runOnIdle {
            PlaybackService.openSession?.player?.removeListener(listener)
            model.stopPlayback()
        }
    }

    /** The player playing a download of AAC, which was made as version 0.8.5 made it. */
    private fun playTheDownload() {
        val file = File(app.filesDir, "downloaded-aac.m4a")
        checkNotNull(javaClass.classLoader?.getResourceAsStream("seek/aac-lc.m4a")).use { from ->
            file.outputStream().use { from.copyTo(it) }
        }
        val song = Track(
            "2300050",
            "Downloaded Song",
            "Download Artist",
            localUri = Uri.fromFile(file).toString(),
            durationMs = 9_000
        )
        app.library.save(song)
        compose.awaitThePlayer(model)
        compose.runOnIdle {
            model.settings {
                it.copy(theme = "dark", welcomeDone = true, offline = true, visualizer = false)
            }
            model.play(listOf(song))
        }
        compose.waitUntil(20_000) { model.state.value.playback.playing }
        compose.runOnIdle { held.addListener(listener) }
    }

    /**
     * Where the player is, and what to say of it, once a move has reached it. A move that the
     * player does not take leaves it where it was, and the test says where that is.
     */
    private fun placeAfter(move: () -> Unit): Pair<Long, String> {
        val before = moves
        move()
        val reached = runCatching {
            compose.waitUntilWhileThePhoneRuns(5_000) {
                compose.runOnIdle { moves > before && held.playbackState == Player.STATE_READY }
            }
        }.isSuccess
        val (place, length) = compose.runOnIdle { held.currentPosition to held.duration }
        val move = if (reached) "a move" else "no move"
        return place to "The song is at $place of $length ms after $move"
    }

    // Fixes: Seek bar without effect in songs downloaded in AAC
    @Test fun aTapOnTheSeekBarGoesThereInADownloadOfAac() {
        playTheDownload()
        compose.runOnIdle { model.togglePlay() }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("mini-player").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("mini-player").performClick()
        // The bar merges what it holds into one node, so its line is found in the tree as it is.
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("seek-track", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        val (place, said) = placeAfter {
            compose.onNodeWithTag("seek-track", useUnmergedTree = true).performTouchInput {
                click(Offset(width * 0.7f, centerY))
            }
        }
        assertTrue(said, place in 5_800..6_800)
    }
}
