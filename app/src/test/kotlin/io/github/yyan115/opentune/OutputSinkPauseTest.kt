package io.github.yyan115.opentune

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import io.github.yyan115.opentune.playback.OutputPolicyState
import io.github.yyan115.opentune.playback.OutputSink
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * An output of the player library keeps what it was last told, to play or to pause, also after it
 * is flushed, and it starts to sound when audio reaches it while it was told to play. The player
 * tells only [OutputSink], which holds two such outputs. So the output that a stream uses must have
 * been told what the player said, and the other one must have been told to pause. Checked with
 * outputs that keep what they were told as the real one does.
 */
@UnstableApi
class OutputSinkPauseTest {
    /** Play, pause and reset change what the output was told. A flush does not. */
    private class Output(val name: String, private val configured: (Output) -> Unit) :
        InvocationHandler {
        var toldToPlay = false
        var pending = false

        /** The buffers that arrived while the output was told to play: audio that sounds. */
        var sounded = 0

        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            when (method.name) {
                "play" -> toldToPlay = true

                "pause", "reset" -> toldToPlay = false

                "configure" -> configured(this)

                "hasPendingData" -> return pending

                "handleBuffer" -> {
                    val buffer = args!![0] as ByteBuffer
                    buffer.position(buffer.limit())
                    if (toldToPlay) sounded++
                    return true
                }
            }
            return when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Float.TYPE -> 0f
                else -> null
            }
        }
    }

    private class Fixture {
        private var lastConfigured: Output? = null
        val float = Output("float") { lastConfigured = it }
        val integer = Output("integer") { lastConfigured = it }
        val sink = OutputSink(proxy(float), proxy(integer), OutputPolicyState())

        /** What the player said last. */
        var toldToPlay = false
        private var highResolution = false
        private var buffers = 0

        /** The output of the stream: the one that was configured last, the integer one at first. */
        val inUse get() = lastConfigured ?: integer

        private fun proxy(output: Output) = Proxy.newProxyInstance(
            AudioSink::class.java.classLoader,
            arrayOf(AudioSink::class.java),
            output
        ) as AudioSink

        fun play() {
            toldToPlay = true
            sink.play()
        }

        fun pause() {
            toldToPlay = false
            sink.pause()
        }

        fun reset() {
            toldToPlay = false
            sink.reset()
        }

        /** The next song: of 24 bits, decoded to float samples, or of 16 bits. */
        fun stream(highResolution: Boolean) {
            this.highResolution = highResolution
            val encoding = if (highResolution) C.ENCODING_PCM_FLOAT else C.ENCODING_PCM_16BIT
            val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(encoding).setChannelCount(2).setSampleRate(RATE).build()
            sink.expectFloat(highResolution)
            sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
        }

        /** One buffer of the song, with float samples of -0.5 to 0.5 for a song of 24 bits. */
        fun push() {
            val bytes = FRAMES * if (highResolution) 8 else 4
            val data = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN)
            if (highResolution) {
                for (i in 0 until bytes / 4) {
                    data.putFloat(
                        (((i * 31 + buffers) % 200) - 100) / 200f
                    )
                }
                data.rewind()
            }
            sink.handleBuffer(data, buffers * FRAMES * 1_000_000L / RATE, 1)
            buffers++
        }

        fun check(steps: List<String>) {
            for (output in listOf(float, integer)) {
                assertEquals(
                    "After ${steps.joinToString()}: the ${output.name} output was told to play",
                    toldToPlay && output === inUse,
                    output.toldToPlay
                )
            }
        }
    }

    // The listener plays a song of 16 bits, then one of 24 bits, pauses, and goes to a song of 16
    // bits. The output of that song was told to play when the first song played.
    // Fixes: Sound playing while paused after a change between 16-bit and 24-bit songs
    @Test fun aSongOfTheOtherDepthStaysSilentWhileThePlayerIsPaused() {
        val f = Fixture()
        f.play()
        f.stream(highResolution = false)
        f.push()
        f.stream(highResolution = true)
        repeat(3) { f.push() }
        f.pause()
        val soundedBefore = f.integer.sounded
        f.sink.flush()
        f.stream(highResolution = false)
        f.push()
        assertFalse(
            "The 16-bit output was left told to play, so the song sounds while the player is paused",
            f.integer.toldToPlay
        )
        assertEquals("No audio sounded after the pause", soundedBefore, f.integer.sounded)
        assertFalse(f.float.toldToPlay)
    }

    // Songs of both depths, play, pause, seeks, buffers, an output that still plays the song before
    // and resets, in 300 orders: after every step the output in use was told what the player said,
    // and the other one was told to pause.
    // Fixes: Sound playing while paused after a change between 16-bit and 24-bit songs
    // Fixes the kind (generated): Sound playing while paused after a change between 16-bit and 24-bit songs
    @Test fun onlyTheOutputInUseIsEverToldToPlay() {
        repeat(300) { round ->
            val random = Random(round.toLong())
            val f = Fixture()
            val steps = mutableListOf<String>()
            var streamNeeded = true
            repeat(60) {
                when (random.nextInt(10)) {
                    0 -> steps += "play".also { f.play() }

                    1 -> steps += "pause".also { f.pause() }

                    2 -> steps += "seek".also { f.sink.flush() }

                    3 ->
                        steps +=
                            "16-bit song".also { f.stream(false) }.also { streamNeeded = false }

                    4 ->
                        steps +=
                            "24-bit song".also { f.stream(true) }.also { streamNeeded = false }

                    5 -> steps += "reset".also { f.reset() }.also { streamNeeded = true }

                    6 -> {
                        val output = if (random.nextBoolean()) f.float else f.integer
                        output.pending = !output.pending
                        steps +=
                            "${output.name} output ${if (output.pending) "plays on" else "is empty"}"
                    }

                    else -> if (!streamNeeded) steps += "buffer".also { f.push() }
                }
                f.check(steps)
            }
        }
    }

    private companion object {
        const val RATE = 96_000
        const val FRAMES = 4_096
    }
}
