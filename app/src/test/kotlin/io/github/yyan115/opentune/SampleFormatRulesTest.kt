package io.github.yyan115.opentune

import android.content.Context
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.media3.exoplayer.audio.PcmAudioUtil
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.core.Spectrum
import io.github.yyan115.opentune.playback.AudioSpectrum
import io.github.yyan115.opentune.playback.BitPerfectControl
import io.github.yyan115.opentune.playback.BitPerfectOutputProvider
import io.github.yyan115.opentune.playback.BitPerfectReducedException
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.playback.OpenedOutput
import io.github.yyan115.opentune.playback.OutputPolicyState
import io.github.yyan115.opentune.playback.OutputSink
import io.github.yyan115.opentune.playback.PlatformOutputs
import io.github.yyan115.opentune.playback.SourceDepth
import io.github.yyan115.opentune.playback.SpectrumTap
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val RATE = 48_000
private const val STEREO = 12

/** The frames of the first 20 ms of an output, which the library fades in. */
private const val FADE = RATE / 50

/**
 * The app knows every PCM format of the player library. A list of formats that leaves one out sends
 * its songs to the output of 16 bits, reads their samples at the wrong size or shows nothing in the
 * visualizer, and no error says so. So each test here goes through every format that the class of
 * the library has. A format of a later version fails them until the app was checked with it. Only
 * the output of Android itself is a stand-in, which writes down the bytes that it gets.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SampleFormatRulesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var setting = false
    private val opened = mutableListOf<OpenedOutput>()
    private val written = ByteArrayOutputStream()

    /** A USB DAC that takes every depth of a song. */
    private object Usb : MixerPort {
        private val dac = Dac(3, "DAC")
        private var held: DacFormat? = null
        override fun connected() = listOf(dac)
        override fun playing() = dac
        override fun offered(dac: Dac) = listOf(16, 24, 32).map { DacFormat(RATE, it, STEREO) }
        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            held = format
            return true
        }
        override fun preferred(dac: Dac) = held
        override fun clear(dac: Dac) {
            held = null
        }
    }

    private fun take(buffer: ByteBuffer): Boolean {
        written.write(ByteArray(buffer.remaining()).also { buffer.get(it) })
        return true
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
        { BitPerfectControl(Usb) { setting } },
        { opened += it },
        object : BitPerfectOutputProvider.Events {},
        platform = {
            val android = AudioTrackAudioOutputProvider.Builder(it).build()
            object : ForwardingAudioOutputProvider(android) {
                override fun getAudioOutput(config: AudioOutputProvider.OutputConfig) = output
            }
        }
    )

    /** A fifth of a second with samples of every size, which use all the bits of a format. */
    private val song = List(RATE / 5) { (it * 7_919L % 20_011) / 20_011.0 * 1.8 - 0.9 }

    @After fun quiet() {
        AudioSpectrum.enabled = false
        AudioSpectrum.clear()
    }

    private fun sink(policy: OutputPolicyState = OutputPolicyState()) = OutputSink(
        outputs.build(context, true, false),
        outputs.build(context, false, false),
        policy,
        refuse = outputs::refusal
    )

    private fun configured(sink: AudioSink, format: SampleFormat) =
        sink.configure(AudioSink.AudioSinkConfig.Builder(format.stream(RATE)).build())

    /** Plays the song in [format] and gives the left channel of what the output got. */
    private fun played(format: SampleFormat): List<Double> {
        opened.clear()
        written.reset()
        val sink = sink()
        sink.expectSourceBits(SourceDepth.bits(format.stream(RATE)))
        configured(sink, format)
        sink.handleBuffer(format.audio(song), 0, 1)
        // The library tries an output that failed again for a moment before it says so.
        var tries = 0
        while (opened.isEmpty()) {
            check(++tries < 100) { "No output opened for $format" }
            SystemClock.sleep(50)
            sink.playToEndOfStream()
        }
        repeat(10) { sink.playToEndOfStream() }
        val data = ByteBuffer.wrap(written.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
        val encoding = opened.single().encoding
        val samples = generateSequence {
            if (data.hasRemaining()) PcmAudioUtil.readAs32BitIntPcm(data, encoding) else null
        }.map { it / 2_147_483_648.0 }.toList()
        return samples.filterIndexed { index, _ -> index % 2 == 0 }
    }

    private fun assertSong(format: SampleFormat, heard: List<Double>, from: Int, step: Double) {
        for (index in from until song.size) {
            assertEquals("$format, frame $index", format.stored(song[index]), heard[index], step)
        }
    }

    // Fixes the kind (rule): 64-bit floating-point files played with 16 bits
    @Test fun everyFormatOfMoreThan16BitsReachesTheOutputForMore() {
        val formats = SampleFormats.all()
        assertTrue("Only ${formats.size} formats found", formats.size >= 11)
        assertEquals(
            "The encoding of the output for each format",
            formats.associate {
                "$it" to if (it.bits > 16) C.ENCODING_PCM_FLOAT else C.ENCODING_PCM_16BIT
            },
            formats.associate {
                val _ = played(it)
                "$it" to opened.single().encoding
            }
        )
    }

    @Test fun everyFormatKeepsTheBitsThatTheMixerTakes() {
        for (format in SampleFormats.all()) {
            val heard = played(format)
            assertNull("$format opened no connection", opened.single().bitPerfect)
            assertEquals("$format: frames", song.size, heard.size)
            // A float sample holds 24 bits, and every whole number up to that size.
            val whole = format.bits <= 24
            assertSong(format, heard, from = FADE, step = if (whole) 0.0 else 2.0.pow(-24))
        }
    }

    @Test fun everyFormatReachesAUsbDacWholeOrStops() {
        setting = true
        for (format in SampleFormats.all()) {
            if (format.floating) {
                val error = assertThrows("$format", AudioSink.ConfigurationException::class.java) {
                    val _ = played(format)
                }
                val reason = error.cause as BitPerfectReducedException
                assertEquals("$format", "${format.bits}-bit 48 kHz", reason.label)
                assertEquals("$format: the bits that would arrive", 24, reason.bits)
                assertTrue("$format opened $opened", opened.isEmpty())
            } else {
                val heard = played(format)
                val bits = opened.single().bitPerfect?.bits
                assertEquals("$format: the connection", maxOf(format.bits, 16), bits)
                assertTrue("$format begins with silence", heard.take(FADE).all { it == 0.0 })
                assertEquals("$format: frames", song.size, heard.size - FADE)
                assertSong(format, heard.drop(FADE), from = 0, step = 0.0)
            }
        }
    }

    @Test fun everyFormatNamesItsBitsAndNoOtherEncodingDoes() {
        val formats = SampleFormats.all().associateBy { it.encoding }
        for ((name, encoding) in SampleFormats.encodings()) {
            val format = formats[encoding]
            assertEquals("$name holds samples", format != null, Util.isEncodingLinearPcm(encoding))
            val source = SourceDepth.bits(MimeTypes.AUDIO_RAW, encoding, emptyList())
            assertEquals("$name: the bits of a song", format?.bits, source)
            // Floating point samples of both sizes go out as float samples.
            val carried = format?.let { if (it.floating) 24 else it.bits }
            val sent = BitPerfectOutputProvider.bitsOf(encoding)
            assertEquals("$name: the bits that go out", carried, sent)
        }
    }

    /** The check compares the size of the buffers with the time that they cover. */
    @Test fun everyFormatOfADecoderPassesTheCheckOfItsBuffers() {
        for (format in SampleFormats.all()) {
            val policy = OutputPolicyState()
            val sink = sink(policy)
            sink.expectFloat(true)
            configured(sink, format)
            song.chunked(FADE).forEachIndexed { index, part ->
                sink.handleBuffer(format.audio(part), index * 20_000L, 1)
            }
            assertTrue("$format: ${policy.blockedReason}", policy.floatAllowed)
        }
    }

    // Fixes: Visualizer standing still for 8-bit and 64-bit files
    // Fixes the kind (rule): Visualizer standing still for 8-bit and 64-bit files
    @Test fun everyFormatMovesTheVisualizer() {
        AudioSpectrum.enabled = true
        val latest = FloatArray(Spectrum.SIZE)
        val still = SampleFormats.all().filterNot { format ->
            AudioSpectrum.clear()
            val tap = SpectrumTap()
            tap.configure(format.stream(RATE))
            tap.accept(format.audio(song))
            AudioSpectrum.latest(latest).also { moves ->
                val end = song.takeLast(Spectrum.SIZE)
                if (moves) {
                    for ((index, value) in end.withIndex()) {
                        val seen = latest[index].toDouble()
                        assertEquals("$format, $index", format.stored(value), seen, 1e-6)
                    }
                }
            }
        }
        assertEquals("Formats that the visualizer does not read", emptyList<SampleFormat>(), still)
    }

    /**
     * The tests above run the lists of formats in these files. The player library answers most
     * questions about a format in its class Util, and an answer from there needs no list.
     */
    @Test fun aListOfFormatsStandsOnlyWhereTheTestsAboveRunIt() {
        val sources = listOf("src/main/kotlin", "../core/src/main/kotlin").flatMap { folder ->
            File(folder).walkTopDown().filter { it.extension == "kt" }
        }
        assertTrue("Found ${sources.size} files", sources.size > 80)
        assertEquals(
            "Files with a list of formats",
            listOf("BitPerfectOutput.kt", "LeadInSink.kt", "OutputSink.kt", "WholeNumberSink.kt"),
            sources.filter { "C.ENCODING_PCM_" in it.readText() }.map { it.name }.sorted()
        )
    }
}
