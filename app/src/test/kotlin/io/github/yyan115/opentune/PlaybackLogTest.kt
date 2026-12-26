package io.github.yyan115.opentune

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.playback.BitPerfectOutputProvider
import io.github.yyan115.opentune.playback.OpenTuneRenderers
import io.github.yyan115.opentune.playback.PlatformOutputs
import io.github.yyan115.opentune.playback.PlaybackLog
import io.github.yyan115.opentune.playback.buildOpenTunePlayer
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val RATE = 8_000
private const val FRAME = 4

/**
 * What the debug log says about the sound of a song. The player counts as playing as soon as a song
 * is loaded, also while the library tries an output again that Android refused, so the log follows
 * the output. The outputs of the test play on the clock of the player, which the test moves.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PlaybackLogTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val testClock = PlayerClock()

    /** What Android does with the output of a song. */
    private enum class Answer { PLAYS, REFUSES_TWICE, REFUSES, OPENS_AND_REFUSES_THE_AUDIO }

    private class Output(private val clock: Clock, private val answer: Answer) : InvocationHandler {
        private var listener: AudioOutput.Listener? = null
        private var writtenUs = 0L
        private var playedUs = 0L
        private var since: Long? = null
        private var told = false

        private fun positionUs(): Long {
            val now = since?.let { (clock.elapsedRealtime() - it) * 1_000 } ?: 0
            return minOf(playedUs + now, writtenUs)
        }

        private fun position(): Long = positionUs().also {
            if (since != null && it > playedUs && !told) {
                told = true
                listener?.onPositionAdvancing(clock.currentTimeMillis())
            }
        }

        private fun take(buffer: ByteBuffer): Boolean {
            if (answer == Answer.OPENS_AND_REFUSES_THE_AUDIO) {
                throw AudioOutput.WriteException(-32, false)
            }
            if (writtenUs - positionUs() > 500_000) return false
            writtenUs += buffer.remaining() * 1_000_000L / (RATE * FRAME)
            buffer.position(buffer.limit())
            return true
        }

        override fun invoke(proxy: Any, method: Method, arguments: Array<out Any?>?): Any? {
            when (method.name) {
                "addListener" -> listener = arguments!![0] as AudioOutput.Listener

                "play" -> since = since ?: clock.elapsedRealtime()

                "pause" -> {
                    playedUs = positionUs()
                    since = null
                    told = false
                }

                "write" -> return take(arguments!![0] as ByteBuffer)

                "getPositionUs" -> return position()

                "getSampleRate" -> return RATE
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

    private fun platform(clock: Clock, answer: Answer): AudioOutputProvider {
        var asked = 0
        val android = AudioTrackAudioOutputProvider.Builder(context).build()
        return object : ForwardingAudioOutputProvider(android) {
            // After a failure the player waits until Android has released its outputs. The outputs
            // of this test are none of Android, and those of earlier tests do not count.
            override fun hasPendingReleases() = false

            override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
                asked++
                if (answer == Answer.REFUSES || (answer == Answer.REFUSES_TWICE && asked <= 2)) {
                    throw AudioOutputProvider.InitializationException()
                }
                return Proxy.newProxyInstance(
                    AudioOutput::class.java.classLoader,
                    arrayOf(AudioOutput::class.java),
                    Output(clock, answer)
                ) as AudioOutput
            }
        }
    }

    /** What the log says about sound while a player with the outputs of [answer] does [steps]. */
    private fun said(answer: Answer, steps: ExoPlayer.() -> Unit) =
        lines(answer, steps).map { it.text }

    private fun lines(answer: Answer, steps: ExoPlayer.() -> Unit): List<DebugLog.Entry> {
        val log = DebugLog(folder.newFile())
        val outputs = PlatformOutputs(
            { null },
            {},
            object : BitPerfectOutputProvider.Events {},
            platform = { platform(testClock.fake, answer) }
        )
        val player = buildOpenTunePlayer(
            context,
            OpenTuneRenderers(context, outputs::build),
            testClock.sources(context),
            testClock.fake
        )
        try {
            player.addAnalyticsListener(PlaybackLog(log) { DebugLog.Song(it.mediaId, "") })
            val song = folder.newFile()
            song.writeBytes(SongFiles.wav(16, RATE, RATE * 9) { 1 })
            testClock.load(player, song)
            player.steps()
        } finally {
            player.release()
        }
        return log.entries().filter { it.text.startsWith("sound ") }
    }

    /** Plays until [ms] more of the song were heard or the player stopped with an error. */
    private fun ExoPlayer.playFor(ms: Long) {
        play()
        val end = currentPosition + ms
        testClock.until("the song is at $end ms") { playerError != null || currentPosition >= end }
    }

    private fun ExoPlayer.pauseAll() {
        pause()
        testClock.handled()
    }

    // Fixes: Debug log saying that sound starts while the output is refused
    // Fixes the kind (table): Debug log saying that sound starts while the output is refused
    @Test fun soundStartsInTheLogOnlyWhenAnOutputPlays() {
        val said = Answer.entries.associateWith { answer ->
            said(answer) {
                playFor(2_000)
                pauseAll()
            }.map { line -> line.substringBefore(" at ") }
        }
        val played = listOf("sound starts", "sound stops")
        assertEquals(
            mapOf(
                Answer.PLAYS to played,
                Answer.REFUSES_TWICE to played,
                Answer.REFUSES to emptyList(),
                Answer.OPENS_AND_REFUSES_THE_AUDIO to emptyList()
            ),
            said
        )
    }

    @Test fun eachStartHasItsStopAndTheLinesNameThePlaceInTheSong() {
        val said = said(Answer.PLAYS) {
            playFor(1_000)
            pauseAll()
            seekTo(4_000)
            playFor(1_000)
            // A seek while the song plays opens another output.
            seekTo(7_000)
            playFor(1_000)
            pauseAll()
        }
        assertEquals(
            "The lines take turns: $said",
            List(6) { if (it % 2 == 0) "sound starts" else "sound stops" },
            said.map { it.substringBefore(" at ") }
        )
        assertEquals(
            "The places at which sound starts: $said",
            listOf("0:00.0", "0:04.0", "0:07.0"),
            said.filter { "starts" in it }.map { it.substringAfter(" at ") }
        )
    }

    /** At the end of a song the player already reads the next one. */
    @Test fun theLinesNameTheSongThatPlaysWhileTheNextOneIsRead() {
        val lines = lines(Answer.PLAYS) {
            val next = folder.newFile()
            next.writeBytes(SongFiles.wav(16, RATE, RATE * 9) { 1 })
            addMediaItem(MediaItem.Builder().setMediaId("next").setUri(next.toURI().path).build())
            playFor(8_800)
            pauseAll()
            playFor(100)
            pauseAll()
        }
        assertEquals(
            "$lines",
            listOf("0:00.0", "0:08.8", "0:08.8", "0:08.9"),
            lines.map {
                it.text.substringAfter(" at ")
            }
        )
        assertEquals("The song of each line", List(4) { "" }, lines.map { it.song?.id })
    }
}
