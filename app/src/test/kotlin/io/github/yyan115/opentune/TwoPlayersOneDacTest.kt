package io.github.yyan115.opentune

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.media3.exoplayer.source.MediaSource
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.core.label
import io.github.yyan115.opentune.playback.BitPerfectControl
import io.github.yyan115.opentune.playback.BitPerfectOutputProvider
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.playback.OpenTuneRenderers
import io.github.yyan115.opentune.playback.PlatformOutputs
import io.github.yyan115.opentune.playback.buildOpenTunePlayer
import io.github.yyan115.opentune.playback.buildVideoPlayer
import io.github.yyan115.opentune.playback.reopenOutput
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val STEREO = 12

/** Longer than the second after which an output asks again which device Android plays it on. */
private const val SETTLE_MS = 2_000L

/**
 * The player of the songs and the one of a music video on one USB DAC. Android keeps one format of
 * the DAC for the whole app and sends every other sound of the app through its mixer. Each output
 * of the test writes down whether Android holds its format while it plays, and no sound of either
 * player may go through the mixer, whichever of them took the DAC last.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class TwoPlayersOneDacTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** The clock of both players. */
    private val testClock = PlayerClock()

    private class Usb : MixerPort {
        private val dac = Dac(3, "DAC")

        @Volatile var plugged = true

        @Volatile var held: DacFormat? = null

        /** Android keeps the format for the app that asked for it last, and does not name it. */
        @Volatile var ofAnotherApp = false
        override fun connected() = if (plugged) listOf(dac) else emptyList()
        override fun playing() = dac.takeIf { plugged }
        override fun offered(dac: Dac) =
            listOf(DacFormat(48_000, 16, STEREO), DacFormat(96_000, 24, STEREO))
        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            held = format
            ofAnotherApp = false
            return true
        }
        override fun preferred(dac: Dac) = held
        override fun clear(dac: Dac) {
            held = null
        }
    }

    private val usb = Usb()

    @Volatile private var videoPlays = false

    /** What sounded: the player, and the format that it reached the DAC in or "mixer". */
    private val heard = ConcurrentHashMap.newKeySet<String>()

    /** The formats of the outputs that opened, with their player. */
    private val opened = CopyOnWriteArrayList<String>()
    private val players = mutableListOf<ExoPlayer>()

    /**
     * An output of [player] that plays on the clock of its player. It takes half a second of audio
     * ahead, and it sounds while it is told to play.
     */
    private inner class Sound(
        private val player: String,
        private val config: AudioOutputProvider.OutputConfig
    ) : InvocationHandler {
        private val bits = if (config.encoding == C.ENCODING_PCM_16BIT) 16 else 24
        private var writtenUs = 0L
        private var playedUs = 0L
        private var since: Long? = null

        private fun positionUs(): Long {
            val now = since?.let { (testClock.fake.elapsedRealtime() - it) * 1_000 } ?: 0
            return minOf(playedUs + now, writtenUs)
        }

        private fun sound() {
            if (since == null) return
            val own = usb.held?.takeIf {
                it.sampleRate == config.sampleRate && it.bits == bits && !usb.ofAnotherApp
            }
            heard += "$player: ${if (usb.plugged) own?.label() ?: "mixer" else "speaker"}"
        }

        private fun take(buffer: ByteBuffer): Boolean {
            if (writtenUs - positionUs() > 500_000) return false
            writtenUs += buffer.remaining() * 1_000_000L / (config.sampleRate * bits / 4)
            buffer.position(buffer.limit())
            return true
        }

        override fun invoke(proxy: Any, method: Method, arguments: Array<out Any?>?): Any? {
            when (method.name) {
                "play" -> since = since ?: testClock.fake.elapsedRealtime()

                "pause" -> {
                    playedUs = positionUs()
                    since = null
                }

                "write" -> {
                    sound()
                    return take(arguments!![0] as ByteBuffer)
                }

                "getPositionUs" -> return positionUs()

                // The song that follows in the same format goes on in the same output.
                "canReuseAudioOutput" -> return arguments!![0] == arguments[2]

                "getSampleRate" -> return config.sampleRate
            }
            return when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                PlaybackParameters::class.java -> PlaybackParameters.DEFAULT
                else -> null
            }
        }
    }

    private fun renderers(player: String, waits: () -> Boolean): RenderersFactory {
        val outputs = PlatformOutputs(
            { BitPerfectControl(usb) { true } },
            { opened += "$player: ${it.bitPerfect?.label() ?: "mixer"}" },
            object : BitPerfectOutputProvider.Events {},
            waits = waits,
            platform = {
                val android = AudioTrackAudioOutputProvider.Builder(it).build()
                object : ForwardingAudioOutputProvider(android) {
                    // After a failure the player waits until Android has released its outputs. The
                    // outputs of this test are none of Android, and those of earlier tests do not
                    // count.
                    override fun hasPendingReleases() = false

                    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig) =
                        Proxy.newProxyInstance(
                            AudioOutput::class.java.classLoader,
                            arrayOf(AudioOutput::class.java),
                            Sound(player, config)
                        ) as AudioOutput
                }
            }
        )
        return OpenTuneRenderers(
            context,
            outputs::build,
            refuse = outputs::refusal,
            stands = outputs::stands
        )
    }

    /** Plays a file of [seconds] over and over. */
    private fun ExoPlayer.load(
        bits: Int,
        rate: Int,
        own: MediaSource.Factory? = null,
        seconds: Int = 1
    ) = apply {
        players += this
        repeatMode = Player.REPEAT_MODE_ONE
        val audio = SongFiles.wav(bits, rate, rate * seconds) { it }
        testClock.load(this, folder.newFile().apply { writeBytes(audio) }, own)
    }

    private fun song(bits: Int = 24, rate: Int = 96_000, seconds: Int = 1): ExoPlayer {
        val sources = testClock.sources(context)
        val renderers = renderers("song") { videoPlays }
        return buildOpenTunePlayer(context, renderers, sources, testClock.fake)
            .load(bits, rate, seconds = seconds)
    }

    private fun video(): ExoPlayer =
        buildVideoPlayer(context, renderers("video") { false }, testClock.fake)
            .load(16, 48_000, testClock.sources(context))

    @After fun release() = players.forEach { it.release() }

    private fun ExoPlayer.playUntilHeard() {
        heard.clear()
        play()
        testClock.until("a player is heard") { heard.isNotEmpty() || playerError != null }
        settle()
        assertNull(playerError)
    }

    private fun ExoPlayer.pauseAll() {
        pause()
        testClock.handled()
    }

    /** Lets both players do what they still have to do. */
    private fun settle() = testClock.pass(SETTLE_MS)

    @Test fun eachPlayerGetsItsConnectionBackAfterTheOtherOnePlayed() {
        val song = song()
        song.playUntilHeard()
        assertEquals(setOf("song: 24-bit 96 kHz"), heard)
        song.pauseAll()
        val video = video()
        video.playUntilHeard()
        assertEquals(setOf("video: 16-bit 48 kHz"), heard)
        repeat(2) {
            video.pauseAll()
            song.playUntilHeard()
            assertEquals(setOf("song: 24-bit 96 kHz"), heard)
            song.pauseAll()
            video.playUntilHeard()
            assertEquals(setOf("video: 16-bit 48 kHz"), heard)
        }
    }

    @Test fun aPlayerThatGoesOnWithItsOwnConnectionOpensNoOtherOutput() {
        // The song is longer than the test plays it, because the player can open an output for a
        // second round that is not loaded in time. The clock of the test loads a megabyte in one
        // piece, which is five seconds of 16 bits.
        val song = song(16, 48_000, seconds = 5)
        song.playUntilHeard()
        song.pauseAll()
        settle()
        song.playUntilHeard()
        assertEquals(setOf("song: 16-bit 48 kHz"), heard)
        assertEquals("Outputs that opened", listOf("song: 16-bit 48 kHz"), opened)
    }

    @Test fun aPausedSongThatIsPreparedAgainLeavesTheConnectionToTheVideo() {
        val song = song()
        song.playUntilHeard()
        song.pauseAll()
        videoPlays = true
        val video = video()
        video.playUntilHeard()
        opened.clear()
        heard.clear()
        song.reopenOutput()
        settle()
        val beside = opened.filterNot { it.startsWith("video") }
        assertEquals("Outputs that opened beside the video", emptyList<String>(), beside)
        assertEquals(DacFormat(48_000, 16, STEREO), usb.held)
        // The video ends, and the song has its connection when it goes on.
        video.release()
        videoPlays = false
        song.playUntilHeard()
        assertEquals(setOf("song: 24-bit 96 kHz"), heard)
    }

    // Fixes: Bit-perfect USB output skipped after another app used the DAC
    // Fixes the kind (table): Bit-perfect USB output skipped after another app used the DAC
    @Test fun aPlayerTakesItsConnectionBackFromAnotherAppWhateverThatOneAskedFor() {
        val song = song()
        song.playUntilHeard()
        val asked = listOf(DacFormat(96_000, 24, STEREO), DacFormat(48_000, 16, STEREO), null)
        for (format in asked) {
            song.pauseAll()
            usb.held = format
            usb.ofAnotherApp = true
            song.playUntilHeard()
            assertEquals("Another app asked for $format", setOf("song: 24-bit 96 kHz"), heard)
        }
    }

    @Test fun aUsbDeviceThatComesDuringAPauseGetsABitPerfectOutput() {
        usb.plugged = false
        val video = video()
        video.playUntilHeard()
        assertEquals(setOf("video: speaker"), heard)
        video.pauseAll()
        usb.plugged = true
        video.playUntilHeard()
        assertEquals(setOf("video: 16-bit 48 kHz"), heard)
    }
}
