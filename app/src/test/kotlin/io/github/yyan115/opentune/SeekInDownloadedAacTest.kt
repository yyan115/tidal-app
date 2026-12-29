package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.test.utils.FakeRenderer
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.OpenTuneSourceFactory
import io.github.yyan115.opentune.playback.buildOpenTunePlayer
import io.github.yyan115.opentune.playback.unresolvedItem
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A download of AAC as version 0.8.5 wrote it, played by the sources of the app: the player knows
 * its length and goes to the place that it is sent to.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SeekInDownloadedAacTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val clock = PlayerClock()

    /** The work of the player is done, on the clock of the test, until it is ready. */
    private fun untilReady(player: ExoPlayer, what: String) {
        val end = System.nanoTime() + 30_000_000_000L
        TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(player)
        while (player.playbackState != Player.STATE_READY) {
            check(System.nanoTime() < end) { "$what: ${player.playerError?.cause}" }
            clock.fake.advanceTime(10)
            TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(player)
            Thread.sleep(1)
        }
    }

    // Fixes: Seek bar without effect in songs downloaded in AAC
    // Fixes the kind (table): Seek bar without effect in songs downloaded in AAC
    @Test fun aSeekInADownloadOfAacGoesToItsPlace() {
        for (name in listOf("aac-he.m4a", "aac-lc.m4a")) {
            val file = File(app.filesDir, name)
            checkNotNull(javaClass.classLoader?.getResourceAsStream("seek/$name")).use { from ->
                file.outputStream().use { from.copyTo(it) }
            }
            val song = Track(name, name, "Artist", localUri = Uri.fromFile(file).toString())
            val renderers = RenderersFactory { _, _, _, _, _ ->
                arrayOf(FakeRenderer(C.TRACK_TYPE_AUDIO))
            }
            val player =
                buildOpenTunePlayer(app, renderers, OpenTuneSourceFactory(app), clock.fake)
            try {
                player.setMediaItem(unresolvedItem(song))
                player.prepare()
                untilReady(player, name)
                player.seekTo(6_000)
                untilReady(player, name)
                val state = "$name: at ${player.currentPosition} of ${player.duration}"
                assertTrue(state, player.currentPosition in 5_900..6_100)
                assertTrue(state, player.isCurrentMediaItemSeekable)
                assertTrue(state, player.duration in 9_000..9_200)
            } finally {
                player.release()
            }
        }
    }
}
