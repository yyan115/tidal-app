package io.github.yyan115.opentune

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.playback.BitPerfectControl
import io.github.yyan115.opentune.playback.BitPerfectOutputProvider
import io.github.yyan115.opentune.playback.BitPerfectUnavailableException
import io.github.yyan115.opentune.playback.ConvertingOutput
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.playback.OpenedOutput
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The order in which an output on a bit-perfect connection opens: Android reopens the connection to
 * a DAC when the app asks for a format while one of its outputs still plays there, and an output
 * that opens during that reopen can stand still. So the outputs of earlier songs are released
 * first, then the format is asked for and read back, then the output opens. A refusal never turns
 * into playback through the mixer of Android.
 */
@UnstableApi
class BitPerfectOutputProviderTest {
    private val stereo = 12
    private val dac = Dac(3, "DAC")
    private val events = mutableListOf<String>()

    /** For so many questions an output of an earlier song is still being released. */
    private var releasingFor = 0
    private fun releasing() = releasingFor > 0
    private var opens = 0
    private var refuseToOpen = false

    private inner class Port(
        private val formats: List<DacFormat>,
        private val refuses: Boolean = false,
        private val plays: Boolean = true
    ) : MixerPort {
        var held: DacFormat? = null
        override fun connected() = listOf(dac)
        override fun playing() = dac.takeIf { plays }
        override fun offered(dac: Dac) = formats
        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            events += if (releasing()) "asked while an earlier output was releasing" else "asked"
            if (!refuses) held = format
            return !refuses
        }
        override fun preferred(dac: Dac) = held
        override fun clear(dac: Dac) {
            held = null
        }
    }

    private val output: AudioOutput = Proxy.newProxyInstance(
        AudioOutput::class.java.classLoader,
        arrayOf(AudioOutput::class.java)
    ) { _, method, _ ->
        when (method.returnType) {
            java.lang.Boolean.TYPE -> false
            Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            java.lang.Float.TYPE -> 0f
            else -> null
        }
    } as AudioOutput

    private val base: AudioOutputProvider = Proxy.newProxyInstance(
        AudioOutputProvider::class.java.classLoader,
        arrayOf(AudioOutputProvider::class.java)
    ) { _, method, _ ->
        when (method.name) {
            "hasPendingReleases" -> releasing().also { releasingFor-- }

            "getAudioOutput" -> {
                opens++
                events +=
                    if (releasing()) "opened while an earlier output was releasing" else "opened"
                if (refuseToOpen) throw AudioOutputProvider.InitializationException()
                output
            }

            else -> null
        }
    } as AudioOutputProvider

    private val failures = mutableListOf<String>()
    private val waits = mutableListOf<Pair<Long, Boolean>>()
    private val opened = mutableListOf<OpenedOutput>()

    private fun provider(port: Port, limitMs: Long = 1_000) = BitPerfectOutputProvider(
        base,
        { BitPerfectControl(port) { true } },
        { opened += it },
        object : BitPerfectOutputProvider.Events {
            override fun releasesAwaited(ms: Long, released: Boolean) {
                waits += ms to released
            }
            override fun bitPerfectFailed(
                dac: Dac,
                format: DacFormat,
                reason: String,
                cause: Throwable?
            ) {
                failures += "${format.bits}-bit ${format.sampleRate}: $reason"
            }
            override fun bitPerfectUnavailable(dac: Dac, songBits: Int, sampleRate: Int) {
                failures += "$songBits-bit $sampleRate: no format"
            }
        },
        limitMs
    )

    private fun config(encoding: Int = C.ENCODING_PCM_16BIT, rate: Int = 48_000) =
        AudioOutputProvider.OutputConfig.Builder().setEncoding(
            encoding
        ).setSampleRate(rate).setChannelMask(stereo).setBufferSize(19_200).build()

    @Test fun theFormatIsAskedForOnlyAfterTheOutputOfTheEarlierSongIsReleased() {
        // The provider asks again every five milliseconds.
        releasingFor = 21
        provider(Port(listOf(DacFormat(48_000, 16, stereo))), limitMs = 60_000)
            .getAudioOutput(config())
        assertEquals(listOf("asked", "opened"), events)
        assertEquals(1, waits.size)
        assertTrue(
            "The wait is written down with its length: $waits",
            waits.single().second && waits.single().first >= 100
        )
        assertEquals(DacFormat(48_000, 16, stereo), opened.single().bitPerfect)
    }

    @Test fun aReleaseThatNeverEndsHoldsTheOutputOnlyUpToTheLimitAndIsWrittenDown() {
        releasingFor = Int.MAX_VALUE
        provider(Port(listOf(DacFormat(48_000, 16, stereo))), limitMs = 60).getAudioOutput(config())
        assertEquals(false, waits.single().second)
        assertEquals(1, opens)
    }

    @Test fun nothingWaitsWhenNoEarlierOutputIsReleased() {
        provider(Port(listOf(DacFormat(48_000, 16, stereo)))).getAudioOutput(config())
        assertTrue(waits.isEmpty())
        assertEquals(listOf("asked", "opened"), events)
    }

    @Test fun aRefusedFormatOpensNoOutputAtAllAndIsReported() {
        try {
            provider(
                Port(listOf(DacFormat(48_000, 16, stereo)), refuses = true)
            ).getAudioOutput(config())
            fail("A refused format opened an output")
        } catch (expected: AudioOutputProvider.InitializationException) {
            assertTrue(expected.cause?.message.orEmpty().contains("refused"))
        }
        assertEquals(
            "No output opens through the mixer in place of the refused connection",
            0,
            opens
        )
        assertEquals(listOf("16-bit 48000: Android refused the format"), failures)
    }

    @Test fun anOutputThatDoesNotOpenInTheFormatIsReportedAndNeverReopenedThroughTheMixer() {
        refuseToOpen = true
        try {
            provider(
                Port(listOf(DacFormat(96_000, 24, stereo)))
            ).getAudioOutput(config(C.ENCODING_PCM_FLOAT, 96_000))
            fail("The output opened")
        } catch (expected: AudioOutputProvider.InitializationException) { }
        assertEquals(1, opens)
        assertEquals(listOf("24-bit 96000: the output did not open"), failures)
    }

    @Test fun aFloatSongOnA24BitConnectionIsWrittenAsWholeNumbers() {
        val opened = provider(
            Port(listOf(DacFormat(96_000, 24, stereo)))
        ).getAudioOutput(config(C.ENCODING_PCM_FLOAT, 96_000))
        assertTrue(opened is ConvertingOutput)
        assertEquals(C.ENCODING_PCM_24BIT, this.opened.single().encoding)
    }

    @Test fun aSongOf32BitWholeNumbersNeedsAConnectionOf32Bits() {
        val formats = listOf(16, 24, 32).map { DacFormat(48_000, it, stereo) }
        val whole = config(C.ENCODING_PCM_32BIT)
        val output = provider(Port(formats)).getAudioOutput(whole)
        assertEquals(DacFormat(48_000, 32, stereo), opened.single().bitPerfect)
        assertSame("The samples go out as they come", this.output, output)
        assertThrows(AudioOutputProvider.InitializationException::class.java) {
            provider(Port(formats.dropLast(1))).getAudioOutput(whole)
        }
        assertEquals(listOf("32-bit 48000: no format"), failures)
        assertEquals("One output opened", 1, opens)
    }

    @Test fun aSongThatAndroidOffersNoFormatForOpensNoOutputAndIsReported() {
        try {
            provider(
                Port(listOf(DacFormat(96_000, 24, stereo)))
            ).getAudioOutput(config(C.ENCODING_PCM_16BIT, 44_100))
            fail("The song opened an output through the mixer")
        } catch (expected: AudioOutputProvider.InitializationException) {
            assertTrue(expected.cause is BitPerfectUnavailableException)
        }
        assertEquals(0, opens)
        assertTrue("Nothing was asked of Android: $events", events.isEmpty())
        assertEquals(listOf("16-bit 44100: no format"), failures)
    }

    @Test fun anOutputThatATestPutsInPlaceGetsTheSamplesAfterTheConversion() {
        val inPlace = object : ForwardingAudioOutput(output) {}
        val provider = BitPerfectOutputProvider(
            base,
            { BitPerfectControl(Port(listOf(DacFormat(48_000, 24, stereo)))) { true } },
            { opened += it },
            made = { inPlace }
        )
        val converting = provider.getAudioOutput(config(C.ENCODING_PCM_FLOAT)) as ConvertingOutput
        assertSame("The conversion writes to it", inPlace, converting.device)
        assertSame("The app hears of the output of Android", output, opened.single().output)
    }

    // Fixes: Songs not sent through Bit-perfect USB output in rare cases
    // Fixes the kind (table): Songs not sent through Bit-perfect USB output in rare cases
    @Test fun aStreamThatNoConnectionTakesOpensNoOutputAndIsReported() {
        // What a connection takes, with the bits of the song, and what it does not: whole numbers
        // of another size and compressed songs. The device offers every depth, so only the kind of
        // the stream decides.
        val taken = mapOf(
            C.ENCODING_PCM_16BIT to 16,
            C.ENCODING_PCM_FLOAT to 24,
            C.ENCODING_PCM_32BIT to 32
        )
        val samples = SampleFormats.all().associate {
            it.encoding to if (it.floating) 24 else it.bits
        }
        val others = samples - taken.keys + mapOf(
            C.ENCODING_MP3 to 16,
            C.ENCODING_AAC_LC to 16,
            C.ENCODING_AC3 to 16
        )
        val port = Port(listOf(16, 24, 32).map { DacFormat(48_000, it, stereo) })
        val streams = (taken + others).keys.flatMap { encoding ->
            listOf(false, true).flatMap { offload ->
                listOf(false, true).map { tunneling ->
                    config(encoding).buildUpon().setIsOffload(offload).setIsTunneling(tunneling)
                        .build()
                }
            }
        }.filter { it.encoding !in taken || it.isOffload || it.isTunneling }
        assertEquals(53, streams.size)
        for (stream in streams) {
            val name = "encoding ${stream.encoding}, offload ${stream.isOffload}, " +
                "tunneling ${stream.isTunneling}"
            failures.clear()
            val error =
                assertThrows(name, AudioOutputProvider.InitializationException::class.java) {
                    provider(port).getAudioOutput(stream)
                }
            assertTrue(name, error.cause is BitPerfectUnavailableException)
            val bits = (taken + others)[stream.encoding]
            assertEquals(name, listOf("$bits-bit 48000: no format"), failures)
        }
        assertTrue("Nothing opened and nothing was asked: $events", events.isEmpty())
    }

    @Test fun suchAStreamOpensAsThePlayerAsksWhileNoUsbDevicePlays() {
        // The device is connected and keeps a format of an earlier song, and the speaker plays.
        val port = Port(listOf(DacFormat(48_000, 16, stereo)), plays = false)
        port.held = DacFormat(48_000, 16, stereo)
        provider(port).getAudioOutput(config(C.ENCODING_MP3).buildUpon().setIsOffload(true).build())
        assertEquals(C.ENCODING_MP3, opened.single().encoding)
        assertEquals("It opened on no connection", null, opened.single().bitPerfect)
        assertEquals("Android keeps the format of the earlier song", null, port.held)
        assertTrue("Reported: $failures", failures.isEmpty())
    }
}
