package io.github.yyan115.opentune

import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.playback.OutputPolicy
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 24-bit FLAC songs on the decoder of the phone: the output of each good one keeps its depth, also
 * behind a file that cannot be read, which the decoders of Android answer with empty buffers or
 * with none.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DamagedFlacTest {
    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val files = mutableListOf<File>()
    private var began = 0L
    private val outputs = CopyOnWriteArrayList<RecordedOutput>()

    @Before fun prepare() {
        app.audioOutputs = { output -> RecordedOutput(output).also { outputs += it } }
        compose.runOnIdle {
            model.clearQueue()
            model.settings {
                it.copy(
                    offline = false,
                    welcomeDone = true,
                    visualizer = false,
                    bitPerfect = false,
                    normalization = "off",
                    equalizer = false
                )
            }
        }
        OutputPolicy.state.clear()
        began = System.currentTimeMillis()
        compose.awaitThePlayer(model)
    }

    @After fun clean() {
        compose.runOnIdle { model.stopPlayback() }
        app.audioOutputs = { it }
        OutputPolicy.state.clear()
        files.forEach { it.delete() }
    }

    /**
     * A song of which no decoder can read the blocks in [damaged]. A good song is read a second
     * after its start and needs no more than two seconds behind that. A damaged one is as long as
     * the case needs it.
     */
    private fun song(
        bits: Int,
        rate: Int = 48_000,
        seconds: Int = 3,
        damaged: IntRange = IntRange.EMPTY
    ): Track {
        val bytes = SongFiles.flac(bits, rate, rate * seconds) { index ->
            ((index % 200) - 100) shl (bits - 12)
        }
        // The header of the second channel says that it is none. The decoder gives the block up.
        FlacStream(bytes).frames.filterIndexed { block, _ -> block in damaged }.forEach {
            val second = (if (it.samples == BLOCK) 6 else 8) + 1 + it.samples * bits / 8
            bytes[it.offset + second] = 0x80.toByte()
        }
        val file = File(app.filesDir, "damaged-${files.size}.flac").also { files += it }
        file.writeBytes(bytes)
        return Track(
            "local:damaged-${files.size}",
            "Song ${files.size}",
            "Damaged",
            "Local audio checks",
            durationMs = seconds * 1_000L,
            localUri = Uri.fromFile(file).toString(),
            quality = "test"
        ).also(app.library::save)
    }

    private val playback get() = model.state.value.playback

    private fun logged(text: String) =
        app.debugLog.entries().any { it.at >= began && it.text.startsWith(text) }

    private fun logged(song: Track, text: String) = app.debugLog.entries()
        .any { it.at >= began && it.song?.id == song.id && it.text.startsWith(text) }

    /** The player came to [song] and wrote no fault for it. */
    private fun assertPlayed(song: Track) {
        assertTrue("${song.title} was never the song", logged(song, "now playing"))
        assertTrue("${song.title} failed", !logged(song, Fault.PLAYBACK_ERROR.text))
    }

    /**
     * Plays the queue, or one song to its message. Gives the encoding and the rate of each output
     * that opened for it, which stay to be read after the songs, however late the test looks.
     */
    private fun play(vararg songs: Track, onTheWay: () -> Unit = {}): List<Pair<Int, Int>> {
        began = System.currentTimeMillis()
        val before = outputs.size
        compose.runOnIdle { model.play(songs.toList(), 0, "", shuffle = false) }
        onTheWay()
        compose.waitUntil(60_000) {
            logged("queue ended") || (songs.size == 1 && logged(Fault.PLAYBACK_ERROR.text))
        }
        assertTrue("${OutputPolicy.state.blockedReason}", OutputPolicy.state.floatAllowed)
        return outputs.drop(before).map { it.encoding to it.rate }
    }

    @Test fun goodSongsFollowEachOtherWithTheirDepth() {
        val songs = arrayOf(song(24, 96_000), song(24, 96_000), song(16, 44_100), song(24))
        val opened = play(*songs)
        // Songs of one format share an output.
        val float = C.ENCODING_PCM_FLOAT
        assertEquals(
            listOf(float to 96_000, C.ENCODING_PCM_16BIT to 44_100, float to 48_000),
            opened
        )
        songs.forEach(::assertPlayed)
        assertNull(playback.error)
    }

    @Test fun aSeekIntoTheLastSecondOfASongSaysNothing() {
        // Before the song is heard, and once it is.
        for (heard in listOf(false, true)) {
            val before = outputs.size
            val next = song(24)
            val opened = play(song(24, seconds = 4), next) {
                if (heard) {
                    compose.waitUntil(20_000) { outputs.drop(before).any { it.playedMs() > 500 } }
                }
                compose.seekFromElsewhere(model, 3_500)
            }
            assertEquals("Heard $heard", C.ENCODING_PCM_FLOAT, opened.last().first)
            assertPlayed(next)
            assertNull("Heard $heard", playback.error)
            assertTrue("Heard $heard", !logged(Fault.PLAYBACK_ERROR.text))
            compose.runOnIdle { model.stopPlayback() }
        }
    }

    // Fixes: 24-bit output switched off by a damaged or unreadable FLAC file
    @Test fun aDamagedFileBetweenGoodOnesLeavesTheNextOneIts24Bits() {
        // Damaged from the start, where the app says so, and from the middle, where it stops short.
        for (from in listOf(0, 12)) {
            val damaged = song(24, seconds = 4, damaged = from..Int.MAX_VALUE)
            val next = song(24)
            val opened = play(song(24), damaged, next)
            assertEquals("From $from", C.ENCODING_PCM_FLOAT, opened.last().first)
            assertPlayed(next)
            assertEquals("From $from", from == 0, logged(Fault.PLAYBACK_ERROR.text))
            compose.runOnIdle { model.stopPlayback() }
        }
    }

    // The player reads the next song once less than ten seconds of this one are left, so it stood
    // at the damaged part of a longer song until the app paused it.
    // Fixes: Silence and a pause at a song file that is damaged after its start
    @Test fun aLongFileThatIsDamagedAfterItsStartHasItsMessage() {
        for (bits in listOf(16, 24)) {
            val damaged = song(bits, 44_100, 11, damaged = 1..Int.MAX_VALUE)
            val next = song(24)
            val opened = play(song(24), damaged, next)
            assertEquals("$bits bits", C.ENCODING_PCM_FLOAT, opened.last().first)
            assertPlayed(next)
            assertTrue("$bits bits", logged(Fault.PLAYBACK_ERROR.text))
            assertTrue("$bits bits", !logged(Fault.OUTPUT_STALLED.text))
            compose.runOnIdle { model.stopPlayback() }
        }
    }

    // The decoder returns nothing from a damaged block on until it is flushed, and the second try
    // can start behind that block. What it returns there says nothing about float samples.
    // Fixes: 24-bit output switched off by a damaged or unreadable FLAC file
    @Test fun aShortFileWithADamagedFirstBlockLeavesThePhoneIts24Bits() {
        for (rate in listOf(48_000, 96_000)) {
            val _ = play(song(24, rate, seconds = 4, damaged = 0..0))
            compose.runOnIdle { model.stopPlayback() }
            val next = song(24, rate)
            val opened = play(next)
            assertEquals("$rate Hz", C.ENCODING_PCM_FLOAT, opened.last().first)
            assertPlayed(next)
            compose.runOnIdle { model.stopPlayback() }
        }
    }

    private companion object {
        /** The samples of a full block of [SongFiles.flac]. */
        const val BLOCK = 4_096
    }
}
