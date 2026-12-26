package io.github.yyan115.opentune

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CodecInfo
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.causes
import io.github.yyan115.opentune.playback.OpenTuneRenderers
import io.github.yyan115.opentune.playback.OutputPolicy
import io.github.yyan115.opentune.playback.SilentDecoderException
import io.github.yyan115.opentune.playback.buildOpenTunePlayer
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowMediaCodec.CodecConfig

/**
 * Songs of 24 bits on a phone whose decoder returns empty blocks. A phone that has no float samples
 * for a song plays it with 16 bits, and a phone that has them never does. The player is the one of
 * the app, on a clock that the test moves, and the decoder of the test says which blocks it knows.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SilentFloatSamplesTest {
    @get:Rule val codecs: ShadowMediaCodecConfig =
        ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule val folder = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val clock = PlayerClock()

    /** What a decoder is started for, in the order of the starts. */
    private data class Start(val number: Int, val rate: Int, val float: Boolean) {
        override fun toString() = "$rate ${if (float) "float" else "16-bit"}"
    }

    private val starts = mutableListOf<Start>()
    private val outputs = mutableMapOf<Boolean, RecordingSink>()
    private val errors = mutableListOf<PlaybackException>()

    /** Whether the decoder of this start knows the block at this time of the song, in ms. */
    private var knows: (start: Start, ms: Long) -> Boolean = { _, _ -> true }

    @Before fun aPhoneThatDecodesAlac() = codecs.addCodec(
        CodecInfo(DECODER, "audio/alac"),
        false,
        CodecConfig(BUFFER, BUFFER) { block, answer -> answer.put(block) }
    )

    @After fun forgetTheOutput() = OutputPolicy.state.clear()

    /** A decoder that gives the samples of a block in the size that it was asked for, or none. */
    private fun decoder(configuration: MediaCodecAdapter.Configuration): MediaCodecAdapter {
        val asked = configuration.mediaFormat
        val rate = asked.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val float = asked.containsKey(MediaFormat.KEY_PCM_ENCODING)
        val start = Start(starts.size, rate, float).also(starts::add)
        val real = DefaultMediaCodecAdapterFactory(context).forceDisableAsynchronous()
            .createAdapter(configuration)
        // Every song counts from a time of its own.
        var first = C.TIME_UNSET
        return Proxy.newProxyInstance(
            MediaCodecAdapter::class.java.classLoader,
            arrayOf(MediaCodecAdapter::class.java)
        ) { _, method, arguments ->
            val answer = try {
                method.invoke(real, *arguments.orEmpty())
            } catch (failure: InvocationTargetException) {
                throw failure.targetException
            }
            when (method.name) {
                "dequeueOutputBufferIndex" -> answer.also {
                    val info = arguments[0] as MediaCodec.BufferInfo
                    if (it as Int >= 0 && info.size > 0) {
                        if (first == C.TIME_UNSET) first = info.presentationTimeUs
                        val known = knows(start, (info.presentationTimeUs - first) / 1_000)
                        val size = if (known) FRAMES * 2 * (if (float) 4 else 2) else 0
                        info.set(0, size, info.presentationTimeUs, info.flags)
                    }
                }

                "getOutputBuffer" -> ByteBuffer.allocateDirect(BUFFER)

                "getOutputFormat" -> MediaFormat.createAudioFormat("audio/raw", rate, 2).apply {
                    if (float) setInteger(MediaFormat.KEY_PCM_ENCODING, C.ENCODING_PCM_FLOAT)
                }

                else -> answer
            }
        } as MediaCodecAdapter
    }

    /** A song of 24 bits with a number of blocks, each of which has [FRAMES] samples. */
    private fun song(rate: Int, blocks: Int): File {
        val (info, packets) = SongContainers.alac(24, rate, blocks * FRAMES) { 0.0 }
        val entry = Mp4Boxes.soundEntry("alac", 2, 24, rate, Mp4Boxes.full("alac", 0, info))
        return folder.newFile().also {
            it.writeBytes(SongContainers.mp4("M4A ", entry, rate, packets))
        }
    }

    /** Plays the songs one after the other to the end, or until the player stops. */
    private fun play(vararg songs: File) {
        starts.clear()
        errors.clear()
        val renderers = OpenTuneRenderers(
            context,
            { _, float, _ ->
                RecordingSink("$float", clock.fake) { 0 }.also { outputs[float] = it }
            },
            adapters = { MediaCodecAdapter.Factory(::decoder) }
        )
        renderers.setMediaCodecSelector { type, secure, tunneling ->
            MediaCodecSelector.DEFAULT.getDecoderInfos(type, secure, tunneling)
                .filter { it.name == DECODER }
        }
        val player = buildOpenTunePlayer(context, renderers, clock.sources(context), clock.fake)
        try {
            player.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    errors += error
                }
            })
            clock.load(player, songs.first())
            player.addMediaItems(songs.drop(1).map { MediaItem.fromUri(Uri.fromFile(it)) })
            player.play()
            clock.pass(60_000)
            val end = if (errors.isEmpty()) Player.STATE_ENDED else Player.STATE_IDLE
            assertEquals("The player at the end, after $starts", end, player.playbackState)
        } finally {
            player.release()
        }
        assertNull("A song marked the phone", OutputPolicy.state.blockedReason)
    }

    private fun started() = starts.joinToString()

    /** The blocks that reached the output for float samples, and the one for 16 bits. */
    private fun blocks() = blocks(true, 8) to blocks(false, 4)

    private fun blocks(float: Boolean, frameSize: Int) =
        (outputs.getValue(float).takenBytes / frameSize / FRAMES).toInt()

    // Fixes the kind (table): 24-bit output switched off by a FLAC file that the phone cannot read
    @Test fun aSongPlaysInTheBestFormThatThePhoneReturns() {
        for (length in listOf(LONG, SHORT)) {
            val song = song(LOW, length)
            knows = { _, _ -> true }
            play(song)
            assertEquals("Float samples", "8000 float", started())
            assertEquals("Float samples", length to 0, blocks())

            knows = { start, _ -> !start.float }
            play(song)
            assertEquals("16 bits alone", "8000 float, 8000 16-bit", started())
            // The player counts a short song as playing while the first decoder is judged.
            val (float, integer) = blocks()
            assertTrue("$integer of $length blocks", float == 0 && integer in length - 1..length)
            assertEquals("Errors that the listener sees", emptyList<Any>(), errors)

            knows = { _, _ -> false }
            play(song)
            assertEquals("Neither", "8000 float, 8000 16-bit", started())
            assertEquals("Neither", 0 to 0, blocks())
            assertTrue("$errors", errors.single().causes.any { it is SilentDecoderException })
        }
    }

    @Test fun theNextSongOfTheKindBeginsWith16BitsAndOneOfAnotherKindKeepsItsDepth() {
        knows = { start, _ -> !(start.float && start.rate == LOW) }
        play(song(LOW, LONG), song(LOW, SHORT), song(OTHER, SHORT))
        assertEquals("8000 float, 8000 16-bit, 11025 float", started())
        assertEquals("The blocks of each form", SHORT to LONG + SHORT, blocks())
        assertEquals("Errors that the listener sees", emptyList<Any>(), errors)
    }

    /**
     * The player reads the third song before the second one ends, and the second one has no end of
     * its own to be judged at then.
     */
    @Test fun aShortSongBetweenOthersIsHeardAndTheOneBeforeItSoundsToItsEnd() {
        knows = { start, _ -> !(start.float && start.rate == LOW) }
        play(song(OTHER, SHORT), song(LOW, SHORT), song(OTHER, SHORT))
        assertTrue("$starts", "8000 16-bit" in started())
        assertEquals("The blocks of each form", 2 * SHORT to SHORT, blocks())
        assertEquals("Errors that the listener sees", emptyList<Any>(), errors)
    }

    @Test fun aSongBeforeOneThatCannotBeReadSoundsToItsEnd() {
        knows = { start, _ -> start.number == 0 }
        play(song(OTHER, SHORT), song(LOW, SHORT))
        assertEquals("11025 float, 8000 float, 8000 16-bit", started())
        assertEquals("The blocks of each form", SHORT to 0, blocks())
        assertTrue("$errors", errors.single().causes.any { it is SilentDecoderException })
    }

    /**
     * Both forms begin to sound behind the damage. The decoder of the damaged song has 16 bits, and
     * the next song, which it could decode as well, gets one with float samples.
     */
    @Test fun aFileThatIsDamagedAtItsStartTakesTheDepthFromNoOtherSong() {
        knows = { start, ms -> start.number > 1 || (!start.float && ms > 9_000) }
        play(song(LOW, LONG), song(LOW, SHORT))
        assertEquals("8000 float, 8000 16-bit, 8000 float", started())
    }

    private companion object {
        const val DECODER = "phone.alac"
        const val FRAMES = 4_096
        const val BUFFER = 100_000
        const val LOW = 8_000
        const val OTHER = 11_025

        /** The blocks of a song of 12 seconds, and of one that ends in the second second. */
        const val LONG = 24
        const val SHORT = 3
    }
}
