package io.github.yyan115.opentune

import android.content.Context
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.playback.BitPerfectControl
import io.github.yyan115.opentune.playback.BitPerfectOutputProvider
import io.github.yyan115.opentune.playback.BitPerfectUnavailableException
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.playback.OpenedOutput
import io.github.yyan115.opentune.playback.OutputPolicyState
import io.github.yyan115.opentune.playback.OutputSink
import io.github.yyan115.opentune.playback.PlatformOutputs
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val RATE = 48_000
private const val STEREO = 12
private const val STEP_US = 10_000L

/** The samples of the silence that comes before the first audio of a bit-perfect output. */
private const val LEAD = RATE / 50 * 2

/**
 * A song of 32-bit whole numbers reaches the USB DAC sample for sample, or it does not play. The
 * song goes through the outputs that the service builds. Only the output of Android itself is a
 * stand-in, which writes down the bytes that it gets.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class WholeNumberSongTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var setting = true
    private val opened = mutableListOf<OpenedOutput>()
    private val stopped = mutableListOf<String>()
    private val written = ByteArrayOutputStream()

    /** How many bytes the output takes at a time. */
    private var takes = Int.MAX_VALUE

    private class Usb(private vararg val depths: Int, private val plays: Boolean = true) :
        MixerPort {
        private val dac = Dac(3, "DAC")
        private var held: DacFormat? = null
        override fun connected() = listOf(dac)
        override fun playing() = dac.takeIf { plays }
        override fun offered(dac: Dac) = depths.map { DacFormat(RATE, it, STEREO) }
        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            held = format
            return true
        }
        override fun preferred(dac: Dac) = held
        override fun clear(dac: Dac) {
            held = null
        }
    }

    private var usb = Usb(16, 24, 32)

    private fun take(buffer: ByteBuffer): Boolean {
        val bytes = ByteArray(minOf(takes, buffer.remaining()))
        buffer.get(bytes)
        written.write(bytes)
        return !buffer.hasRemaining()
    }

    private val output = Proxy.newProxyInstance(
        AudioOutput::class.java.classLoader,
        arrayOf(AudioOutput::class.java)
    ) { _, method, arguments ->
        if (method.name == "write") {
            take(arguments[0] as ByteBuffer)
        } else {
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                PlaybackParameters::class.java -> PlaybackParameters.DEFAULT
                else -> null
            }
        }
    } as AudioOutput

    private val outputs = PlatformOutputs(
        { BitPerfectControl(usb) { setting } },
        { opened += it },
        object : BitPerfectOutputProvider.Events {
            override fun bitPerfectUnavailable(dac: Dac, songBits: Int, sampleRate: Int) {
                stopped += "$songBits-bit $sampleRate"
            }
        },
        platform = {
            val android = AudioTrackAudioOutputProvider.Builder(it).build()
            object : ForwardingAudioOutputProvider(android) {
                override fun getAudioOutput(config: AudioOutputProvider.OutputConfig) = output
            }
        }
    )
    private val sink = OutputSink(
        outputs.build(context, true, false),
        outputs.build(context, false, false),
        OutputPolicyState()
    )

    /** Samples that use all 32 bits, with the ends of the range and the smallest steps. */
    private val song = IntArray(RATE / 5) { it * 1_640_531_527 + 7 }.also {
        val edges = listOf(Int.MIN_VALUE, Int.MAX_VALUE, 1, -1, 0, 255, -256, Int.MIN_VALUE + 1)
        edges.forEachIndexed { index, value -> it[index] = value }
    }

    private fun configure(encoding: Int = C.ENCODING_PCM_32BIT) {
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(encoding).setChannelCount(2).setSampleRate(RATE).build()
        sink.expectSourceBits(32)
        sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
    }

    /** Hands [samples] over in buffers of 10 ms, as a file reader does. */
    private fun hand(samples: IntArray, order: ByteOrder = ByteOrder.LITTLE_ENDIAN) {
        samples.toList().chunked(RATE / 50).forEachIndexed { index, part ->
            val buffer = ByteBuffer.allocateDirect(part.size * 4).order(order)
            part.forEach(buffer::putInt)
            buffer.flip()
            buffer.order(ByteOrder.LITTLE_ENDIAN)
            // The library tries an output that failed again for a moment before it says so.
            var tries = 0
            while (!sink.handleBuffer(buffer, index * STEP_US, 1)) {
                check(++tries < 1_000) { "The output takes nothing of buffer $index" }
                SystemClock.sleep(if (opened.isEmpty()) 50 else 0)
            }
        }
        // The last buffer goes out in parts as well.
        repeat(10) { sink.playToEndOfStream() }
    }

    private fun samples(): IntArray {
        val data = ByteBuffer.wrap(written.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
        return IntArray(written.size() / 4) { data.getInt() }
    }

    /** The output got silence as long as the fade of the library, and then the song. */
    private fun assertWhole(samples: IntArray) {
        val all = samples()
        assertTrue("The output begins with silence", all.take(LEAD).all { it == 0 })
        assertArrayEquals(samples, all.drop(LEAD).toIntArray())
    }

    // Fixes: 32-bit songs sent as 24-bit on Bit-perfect USB output
    @Test fun aDacOf32BitsGetsEverySampleOfTheSong() {
        configure()
        hand(song)
        assertEquals(DacFormat(RATE, 32, STEREO), opened.single().bitPerfect)
        assertWhole(song)
    }

    // Fixes: 32-bit songs sent as 24-bit on Bit-perfect USB output
    @Test fun aDacWithout32BitsGetsNothingAndTheSongStops() {
        usb = Usb(16, 24)
        configure()
        val error = assertThrows(AudioSink.InitializationException::class.java) { hand(song) }
        assertTrue("Stopped for $error", error.cause?.cause is BitPerfectUnavailableException)
        assertEquals(listOf("32-bit $RATE"), stopped.distinct())
        assertEquals("Outputs that opened", emptyList<OpenedOutput>(), opened)
    }

    @Test fun aSongInTheOtherByteOrderArrivesInTheOrderOfTheDevice() {
        configure(C.ENCODING_PCM_32BIT_BIG_ENDIAN)
        hand(song, ByteOrder.BIG_ENDIAN)
        assertWhole(song)
    }

    @Test fun anOutputThatTakesAPartOfEachBufferGetsEverySampleOnce() {
        takes = 1_000
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            written.reset()
            sink.reset()
            val little = order == ByteOrder.LITTLE_ENDIAN
            configure(if (little) C.ENCODING_PCM_32BIT else C.ENCODING_PCM_32BIT_BIG_ENDIAN)
            hand(song, order)
            assertWhole(song)
        }
    }

    @Test fun aSeekLeavesNothingOfTheBufferBeforeIt() {
        takes = 1_000
        configure(C.ENCODING_PCM_32BIT_BIG_ENDIAN)
        val before = ByteBuffer.allocateDirect(8_000).order(ByteOrder.LITTLE_ENDIAN)
        repeat(LEAD * 4 / takes + 2) { sink.handleBuffer(before, 0, 1) }
        assertTrue("A part of the buffer was written", written.size() > LEAD * 4)
        sink.flush()
        written.reset()
        hand(song, ByteOrder.BIG_ENDIAN)
        assertWhole(song)
    }

    /** Nothing changes for a listener who does not use the setting. */
    @Test fun theMixerGetsFloatSamplesWhileTheSettingIsOff() {
        setting = false
        configure()
        hand(song)
        assertNull(opened.single().bitPerfect)
        assertEquals(C.ENCODING_PCM_FLOAT, opened.single().encoding)
        val data = ByteBuffer.wrap(written.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
        // The library fades in the first 20 ms of an output through the mixer.
        data.position(LEAD * 4)
        for (index in LEAD until song.size) {
            assertEquals("Sample $index", song[index] / 2_147_483_648f, data.getFloat(), 1e-6f)
        }
    }

    /** The song keeps its samples, so that a USB device that is plugged in later gets them. */
    @Test fun theMixerGetsWholeNumbersWhileTheSettingIsOnAndNoUsbDevicePlays() {
        usb = Usb(16, 24, 32, plays = false)
        configure()
        hand(song)
        assertNull(opened.single().bitPerfect)
        assertEquals(C.ENCODING_PCM_32BIT, opened.single().encoding)
        assertArrayEquals(song.drop(LEAD).toIntArray(), samples().drop(LEAD).toIntArray())
    }
}
