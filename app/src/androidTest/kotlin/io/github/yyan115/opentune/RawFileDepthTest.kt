package io.github.yyan115.opentune

import android.content.ComponentName
import android.net.Uri
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackPath
import io.github.yyan115.opentune.playback.PlaybackService
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The audio details of a song show the depth of its file and what the output makes of it. A WAV
 * file needs no decoder, so the player does not ask for its depth where it asks for the depth of
 * every other file, and the depth of the song before it stayed in place.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class RawFileDepthTest {
    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val app get() = context.applicationContext as OpenTuneApp
    private var player: MediaController? = null

    private class Kind(val asset: String, val bits: Int)

    @After fun disconnect() {
        player?.let {
            instrumentation.runOnMainSync {
                // The next test finds repeat as this one found it.
                it.repeatMode = Player.REPEAT_MODE_OFF
                it.stop()
                it.clearMediaItems()
                it.release()
            }
        }
    }

    private fun await(what: String, met: () -> Boolean) {
        val end = System.currentTimeMillis() + 25_000
        while (true) {
            var now = false
            instrumentation.runOnMainSync { now = met() }
            if (now) return
            assertTrue("No sign of $what after 25 s", System.currentTimeMillis() < end)
            Thread.sleep(100)
        }
    }

    // Fixes: Audio details showing reduced for a 16-bit WAV file after a 24-bit song
    @Test fun aFileThatNeedsNoDecoderShowsItsOwnDepthWhateverPlayedBefore() {
        // A 16-bit WAV file after a 24-bit FLAC file, and a 24-bit WAV file after a 16-bit FLAC
        // file. Only the files that a decoder reads are known to the decoder.
        val kinds = listOf(
            Kind("table-flac24.flac", 24),
            Kind("table-wav16.wav", 16),
            Kind("music-clip.flac", 16),
            Kind("table-wav24.wav", 24),
            Kind("table-wav16.wav", 16)
        )
        val songs = kinds.mapIndexed { index, kind ->
            val file = File(app.filesDir, "depth-$index-${kind.asset}")
            instrumentation.context.assets.open(kind.asset).use { input ->
                file.outputStream().use(input::copyTo)
            }
            Track(
                "local:depth-$index",
                kind.asset,
                "Depth test",
                localUri = Uri.fromFile(file).toString(),
                durationMs = 1_500
            ).also(app.library::save)
        }
        val controller = MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, PlaybackService::class.java))
        ).buildAsync().get(20, TimeUnit.SECONDS)
        player = controller
        val shown = mutableListOf<Int?>()
        // Android 15 lets an app start to play only while its screen is open. The short songs
        // repeat until the test has read their details.
        ActivityScenario.launch(MainActivity::class.java).use {
            instrumentation.runOnMainSync {
                controller.repeatMode = Player.REPEAT_MODE_ONE
                controller.setMediaItems(songs.map(app.sources::unresolved))
                controller.prepare()
                controller.play()
            }
            for ((index, kind) in kinds.withIndex()) {
                if (index > 0) instrumentation.runOnMainSync { controller.seekToNextMediaItem() }
                await("song $index to play") {
                    controller.currentMediaItemIndex == index && controller.isPlaying &&
                        controller.currentPosition > 300
                }
                // The details are written when the output takes the stream, a moment after the
                // song starts.
                val end = System.currentTimeMillis() + 3_000
                while (PlaybackPath.state.value?.sourceBits != kind.bits &&
                    System.currentTimeMillis() < end
                ) {
                    Thread.sleep(100)
                }
                shown += PlaybackPath.state.value?.sourceBits
            }
        }
        assertEquals(
            "The depths that the audio details show, song by song",
            kinds.map { it.bits },
            shown
        )
    }
}
