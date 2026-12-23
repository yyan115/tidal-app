package io.github.yyan115.opentune

import android.content.Context
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.core.causes
import io.github.yyan115.opentune.playback.BitPerfectControl
import io.github.yyan115.opentune.playback.BitPerfectOutputProvider
import io.github.yyan115.opentune.playback.BitPerfectReducedException
import io.github.yyan115.opentune.playback.BitPerfectUnavailableException
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.playback.OpenTuneRenderers
import io.github.yyan115.opentune.playback.OpenedOutput
import io.github.yyan115.opentune.playback.OutputPolicyState
import io.github.yyan115.opentune.playback.OutputSink
import io.github.yyan115.opentune.playback.PlatformOutputs
import io.github.yyan115.opentune.playback.buildOpenTunePlayer
import java.io.File
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val RATE = 48_000
private const val STEREO = 12
private const val TRIES = 10

/**
 * The ways around a bit-perfect connection, tried with the player and the outputs that the service
 * builds. The USB DAC takes every rate and depth of the songs, and the phone offloads every
 * compressed song, so a stream that opens any other output than a bit-perfect one went around it.
 * Only the output of Android itself is a stand-in, which takes no audio.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class BitPerfectWaysAroundTest {
    @get:Rule val codecs: ShadowMediaCodecConfig =
        ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule val folder = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var setting = true

    /** What the player hands to the decision about its outputs, for every stream. */
    private val handed = mutableListOf<AudioOutputProvider.OutputConfig>()
    private val opened = mutableListOf<OpenedOutput>()
    private val stopped = mutableListOf<String>()

    private object Port : MixerPort {
        private val dac = Dac(3, "DAC")
        private var held: DacFormat? = null
        override fun connected() = listOf(dac)
        override fun playing() = dac
        override fun offered(dac: Dac) = listOf(44_100, RATE).flatMap { rate ->
            listOf(16, 24, 32).map { DacFormat(rate, it, STEREO) }
        }
        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            held = format
            return true
        }
        override fun preferred(dac: Dac) = held
        override fun clear(dac: Dac) {
            held = null
        }
    }

    private val output = Proxy.newProxyInstance(
        AudioOutput::class.java.classLoader,
        arrayOf(AudioOutput::class.java)
    ) { _, method, _ ->
        when (method.returnType) {
            java.lang.Boolean.TYPE -> false
            Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            PlaybackParameters::class.java -> PlaybackParameters.DEFAULT
            else -> null
        }
    } as AudioOutput

    private fun platform(context: Context) = object : ForwardingAudioOutputProvider(
        AudioTrackAudioOutputProvider.Builder(context).setAudioOffloadSupportProvider { _, _ ->
            AudioOffloadSupport.Builder().setIsFormatSupported(true).build()
        }.build()
    ) {
        // After a failure the player waits until Android has released its outputs. The outputs of
        // this test are none of Android, and those of earlier tests do not count.
        override fun hasPendingReleases() = false
        override fun getOutputConfig(format: AudioOutputProvider.FormatConfig) =
            super.getOutputConfig(format).also { handed += it }
        override fun getAudioOutput(config: AudioOutputProvider.OutputConfig) = output
    }

    private val outputs = PlatformOutputs(
        { BitPerfectControl(Port) { setting } },
        { opened += it },
        object : BitPerfectOutputProvider.Events {
            override fun bitPerfectUnavailable(dac: Dac, songBits: Int, sampleRate: Int) {
                stopped += "$songBits-bit $sampleRate"
            }
        },
        platform = ::platform
    )

    private fun sink(marked: Boolean = false) = OutputSink(
        outputs.build(context, true, false),
        outputs.build(context, false, false),
        OutputPolicyState().apply { if (marked) block("test") }
    )

    private fun AudioSink.stream(type: String, encoding: Int) = configure(
        AudioSink.AudioSinkConfig.Builder(
            Format.Builder().setSampleMimeType(type).setPcmEncoding(encoding)
                .setChannelCount(2).setSampleRate(RATE).build()
        ).build()
    )

    /** The outputs with an MP3 song that the phone is to decode. */
    private fun offloaded() = sink().apply {
        setOffloadMode(AudioSink.OFFLOAD_MODE_ENABLED_GAPLESS_NOT_REQUIRED)
        stream(MimeTypes.AUDIO_MPEG, Format.NO_VALUE)
    }

    /** The outputs with a song that the phone is to play in step with a video. */
    private fun tunneled() = sink().apply {
        // The library takes a tunneled stream only in an audio session that it was given.
        setAudioSessionId(1)
        enableTunnelingV21()
        stream(MimeTypes.AUDIO_RAW, C.ENCODING_PCM_16BIT)
    }

    /** A buffer that begins as a frame of MP3 does. */
    private fun buffer() = ByteBuffer.allocateDirect(4_096).put(0, 0xFF.toByte())
        .put(1, 0xFB.toByte()).put(2, 0x90.toByte())

    /**
     * Hands audio over until an output opened. The library tries an output that failed again for a
     * moment before it says so.
     */
    private fun AudioSink.start() = repeat(TRIES) {
        if (opened.isEmpty()) {
            handleBuffer(buffer(), 0, 1)
            SystemClock.sleep(100)
        }
    }

    /** Plays [song] with the player of the app until an output opened or the player stopped. */
    private fun <T> played(song: File, offload: Boolean = false, read: (ExoPlayer) -> T): T {
        val clock = PlayerClock()
        val renderers = OpenTuneRenderers(
            context,
            outputs::build,
            refuse = outputs::refusal,
            // The decoder answers in the call that asks for it, and not on a thread of its own.
            adapters = { DefaultMediaCodecAdapterFactory(it).forceDisableAsynchronous() }
        )
        val sources = clock.sources(context)
        val player = buildOpenTunePlayer(context, renderers, sources, clock.fake)
        try {
            if (offload) {
                val asked = AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED).build()
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setAudioOffloadPreferences(asked).build()
            }
            clock.load(player, song)
            player.play()
            clock.until("an output opens") { opened.isNotEmpty() || player.playerError != null }
            return read(player)
        } finally {
            player.release()
        }
    }

    private fun wav(bits: Int) = file(SongFiles.wav(bits, RATE, RATE / 2) { 0 })

    private fun floatWav(bits: Int) = file(SongFiles.floatWav(bits, RATE, RATE / 2) { 0.0 })

    private fun file(bytes: ByteArray) = folder.newFile().apply { writeBytes(bytes) }

    private val mp3 = File("src/androidTest/assets/table-mp3.mp3")

    @Test fun everyKindOfSamplesReachesTheDecisionInAFormThatAConnectionTakes() {
        for (format in SampleFormats.all()) {
            for (marked in listOf(false, true)) {
                handed.clear()
                opened.clear()
                sink(marked).run {
                    stream(MimeTypes.AUDIO_RAW, format.encoding)
                    start()
                }
                val config = handed.single()
                assertTrue(
                    "Samples of $format, marked $marked: opened $opened",
                    opened.single().bitPerfect != null && !config.isOffload && !config.isTunneling
                )
            }
        }
    }

    // Fixes the kind (table): 32-bit songs sent as 24-bit on Bit-perfect USB output
    @Test fun aFileOfEveryDepthOpensAnOutputThatHoldsIt() {
        for (bits in listOf(8, 16, 24, 32)) {
            opened.clear()
            played(wav(bits)) { assertNull("The player failed for $bits bits", it.playerError) }
            val formats = opened.map { it.bitPerfect?.bits ?: 0 }
            assertTrue("$bits bits opened $formats", formats.all { it >= bits })
        }
        opened.clear()
        played(mp3) { assertNull("The player failed for MP3", it.playerError) }
        assertTrue("MP3 opened $opened", opened.all { it.bitPerfect != null })
        assertEquals("Songs that were stopped", emptyList<String>(), stopped)
    }

    /** No connection takes floating point samples, and whole numbers do not hold them all. */
    @Test fun aFileOfFloatingPointSamplesDoesNotPlay() {
        for (bits in listOf(32, 64)) {
            val error = checkNotNull(played(floatWav(bits)) { it.playerError }) { "$bits bits" }
            val reason = error.causes.last()
            assertTrue("$bits bits ended with $error", reason is BitPerfectReducedException)
            assertEquals("$bits-bit 48 kHz", (reason as BitPerfectReducedException).label)
        }
        assertEquals("Outputs that opened", emptyList<OpenedOutput>(), opened)
    }

    // Fixes: 64-bit floating-point files played with 16 bits
    @Test fun aFileOfFloatingPointSamplesKeepsItsDepthWhileTheSettingIsOff() {
        setting = false
        for (bits in listOf(32, 64)) {
            opened.clear()
            played(floatWav(bits)) {
                assertNull("The player failed for $bits bits", it.playerError)
            }
            assertEquals(
                "The outputs of a file of $bits bits, each with its connection",
                listOf(C.ENCODING_PCM_FLOAT to null),
                opened.map { it.encoding to it.bitPerfect }.distinct()
            )
        }
    }

    @Test fun thePlayerAsksForNoOffloadAndNoTunneling() = played(mp3) { player ->
        assertEquals(
            AudioOffloadPreferences.DEFAULT,
            player.trackSelectionParameters.audioOffloadPreferences
        )
        assertFalse((player.trackSelector as DefaultTrackSelector).parameters.tunnelingEnabled)
    }

    // Fixes: Songs not sent through Bit-perfect USB output in rare cases
    @Test fun aPlayerThatIsToldToOffloadDecodesTheSongAndOpensABitPerfectOutput() {
        played(mp3, offload = true) { assertNull(it.playerError) }
        assertTrue("Offloaded: ${handed.map { it.isOffload }}", handed.none { it.isOffload })
        assertTrue("Opened $opened", opened.all { it.bitPerfect != null })
    }

    // Fixes: Songs not sent through Bit-perfect USB output in rare cases
    @Test fun anOffloadedAndATunneledSongAreStopped() {
        for (sink in listOf(offloaded(), tunneled())) {
            stopped.clear()
            val error = assertThrows(AudioSink.InitializationException::class.java) { sink.start() }
            assertTrue("Stopped for $error", error.cause?.cause is BitPerfectUnavailableException)
            assertEquals(listOf("16-bit $RATE"), stopped.distinct())
        }
        assertEquals("Outputs that opened", emptyList<OpenedOutput>(), opened)
        // The two streams are what they are called.
        assertEquals(listOf(true, false), handed.map { it.isOffload })
        assertEquals(listOf(false, true), handed.map { it.isTunneling })
    }

    /** Both ways are there on the phone of this test: they open while the setting is off. */
    @Test fun anOffloadedAndATunneledSongOpenAnOutputWhileTheSettingIsOff() {
        setting = false
        for (sink in listOf(offloaded(), tunneled())) {
            opened.clear()
            sink.start()
            assertNull("Opened without a connection", opened.single().bitPerfect)
        }
        assertEquals("Stopped", emptyList<String>(), stopped)
    }
}
