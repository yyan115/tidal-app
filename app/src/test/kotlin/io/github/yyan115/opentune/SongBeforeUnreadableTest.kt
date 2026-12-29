package io.github.yyan115.opentune

import android.content.Context
import android.media.MediaCodec
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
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
 * A song that cannot be read behind a good one. The player leaves the song that sounds as soon as
 * it hears of an error, so it hears of this one when the good song has sounded. The songs have 16
 * bits, whose decoder is judged by its silence alone.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SongBeforeUnreadableTest {
    @get:Rule val codecs: ShadowMediaCodecConfig =
        ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule val folder = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var clock = PlayerClock()

    /** The output for 16-bit samples of the last player, and what that player heard of. */
    private var sink: RecordingSink? = null
    private var error: PlaybackException? = null
    private var errorAtMs = 0L

    @Before fun aPhoneThatDecodesAlac() = codecs.addCodec(
        CodecInfo(DECODER, "audio/alac"),
        false,
        CodecConfig(BUFFER, BUFFER) { block, answer -> answer.put(block) }
    )

    @After fun forgetTheOutput() = OutputPolicy.state.clear()

    /** A decoder that gives the samples of each block of a good song, and nothing of the other. */
    private fun decoder(configuration: MediaCodecAdapter.Configuration): MediaCodecAdapter {
        val real = DefaultMediaCodecAdapterFactory(context).forceDisableAsynchronous()
            .createAdapter(configuration)
        val inputs = mutableMapOf<Int, ByteBuffer>()
        val damaged = mutableSetOf<Long>()
        return Proxy.newProxyInstance(
            MediaCodecAdapter::class.java.classLoader,
            arrayOf(MediaCodecAdapter::class.java)
        ) { _, method, arguments ->
            if (method.name == "queueInputBuffer" && arguments[2] as Int > 0 &&
                inputs.getValue(arguments[0] as Int).get(MARK) != 0.toByte()
            ) {
                damaged += arguments[3] as Long
            }
            val result = try {
                method.invoke(real, *arguments.orEmpty())
            } catch (failure: InvocationTargetException) {
                throw failure.targetException
            }
            when (method.name) {
                "getInputBuffer" -> result.also { inputs[arguments[0] as Int] = it as ByteBuffer }

                "dequeueOutputBufferIndex" -> result.also {
                    val info = arguments[0] as MediaCodec.BufferInfo
                    if (it as Int >= 0 && info.size > 0) {
                        val size = if (info.presentationTimeUs in damaged) 0 else FRAMES * 4
                        info.set(0, size, info.presentationTimeUs, info.flags)
                    }
                }

                else -> result
            }
        } as MediaCodecAdapter
    }

    /** A song whose first [damaged] blocks cannot be read. */
    private fun song(blocks: Int, damaged: Int = 0, rate: Int = RATE): File {
        // Two samples of each frame, one for each channel.
        val sample = { index: Int -> if (index < damaged * FRAMES * 2) 1.0 / 3 else 0.0 }
        val (info, packets) = SongContainers.alac(16, rate, blocks * FRAMES, sample)
        val entry = Mp4Boxes.soundEntry("alac", 2, 16, rate, Mp4Boxes.full("alac", 0, info))
        return folder.newFile().also {
            it.writeBytes(SongContainers.mp4("M4A ", entry, rate, packets))
        }
    }

    /** A good song of another rate than the other songs, so that it has a decoder of its own. */
    private fun good() = song(SHORT, rate = GOOD_RATE)

    /** Plays the songs one after the other, with [around] around each output. */
    private fun play(vararg songs: File, around: (AudioSink) -> AudioSink = { it }): ExoPlayer {
        error = null
        clock = PlayerClock()
        val renderers = OpenTuneRenderers(
            context,
            { _, float, _ ->
                val output = RecordingSink("$float", clock.fake) { 0 }
                if (!float) sink = output
                SkipsEmpty(around(output))
            },
            adapters = { MediaCodecAdapter.Factory(::decoder) }
        )
        renderers.setMediaCodecSelector { type, secure, tunneling ->
            MediaCodecSelector.DEFAULT.getDecoderInfos(type, secure, tunneling)
                .filter { it.name == DECODER }
        }
        val player = buildOpenTunePlayer(context, renderers, clock.sources(context), clock.fake)
        val begin = clock.fake.elapsedRealtime()
        player.addListener(object : Player.Listener {
            override fun onPlayerError(failure: PlaybackException) {
                error = failure
                errorAtMs = clock.fake.elapsedRealtime() - begin
            }
        })
        clock.load(player, songs.first())
        player.addMediaItems(songs.drop(1).map { MediaItem.fromUri(Uri.fromFile(it)) })
        player.play()
        return player
    }

    /** The listener heard the whole good song, nothing else, and then of the other one. */
    private fun assertOnlyTheGoodSong(case: String) {
        assertTrue("$case: $error", error?.causes?.any { it is SilentDecoderException } == true)
        assertEquals(case, SHORT.toLong() * FRAMES * 4, sink!!.takenBytes)
    }

    // Fixes: End of a song cut off when the phone returns no sound for the next one
    // Fixes the kind (table): End of a song cut off when the phone returns no sound for the next one
    @Test fun theSongBeforeOneThatCannotBeReadSoundsToItsEnd() {
        for (length in listOf(SHORT, LONG)) {
            val player = play(good(), song(length, damaged = length))
            clock.pass(30_000)
            val firstMs = SHORT * FRAMES * 1_000L / GOOD_RATE
            assertOnlyTheGoodSong("$length blocks")
            assertTrue("$length: $errorAtMs ms of $firstMs", errorAtMs >= firstMs)
            player.release()
        }
    }

    /**
     * A long song is found to be silent before all of it is decoded. What its decoder returns from
     * then on waits as well, so no later part of the song sounds behind the good one.
     */
    @Test fun nothingSoundsAfterThePlaceWhereTheSongWasFoundSilent() {
        val player = play(good(), song(LONG, damaged = LONG - 2))
        clock.pass(30_000)
        assertOnlyTheGoodSong("Two good blocks at the end")
        player.release()
    }

    /**
     * The listener pauses in the last moments of the good song, and hears the rest of it after
     * Play, before the player moves on.
     */
    @Test fun aPauseInTheLastMomentsOfTheSongBeforeKeepsItsEnd() {
        val player = play(good(), song(SHORT, damaged = SHORT), around = ::DropsAtAPausedEnd)
        val end = SHORT * FRAMES * 1_000L / GOOD_RATE
        clock.until("the last moments") { player.currentPosition >= end - 200 }
        player.pause()
        clock.pass(5_000)
        assertNull("The player heard of the song while it was paused", error)
        assertEquals(0, player.currentMediaItemIndex)
        player.play()
        clock.pass(5_000)
        assertOnlyTheGoodSong("After the pause")
        player.release()
    }

    /** The outputs of the player library take an empty buffer and do nothing with it. */
    private class SkipsEmpty(sink: AudioSink) : ForwardingAudioSink(sink) {
        override fun handleBuffer(
            buffer: ByteBuffer,
            presentationTimeUs: Long,
            encodedAccessUnitCount: Int
        ) = !buffer.hasRemaining() ||
            super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
    }

    /**
     * An output of Android that is told of the end while it is paused drops what it has not
     * played.
     */
    private class DropsAtAPausedEnd(sink: AudioSink) : ForwardingAudioSink(sink) {
        private var paused = true
        private var dropped = false

        override fun play() {
            paused = false
            super.play()
        }

        override fun pause() {
            paused = true
            super.pause()
        }

        override fun playToEndOfStream() {
            dropped = dropped || paused
            super.playToEndOfStream()
        }

        override fun flush() {
            dropped = false
            super.flush()
        }

        override fun hasPendingData() = !dropped && super.hasPendingData()
    }

    private companion object {
        const val DECODER = "phone.alac"
        const val FRAMES = 4_096
        const val BUFFER = 100_000
        const val RATE = 8_000
        const val GOOD_RATE = 11_025
        const val MARK = 20
        const val SHORT = 3
        const val LONG = 24
    }
}
