package io.github.yyan115.opentune

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import io.github.yyan115.opentune.playback.OutputPolicyState
import io.github.yyan115.opentune.playback.OutputSink
import java.io.ByteArrayOutputStream
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Songs that follow each other without a pause reach the output whole and in order, whatever their kind. The outputs here are as strict as the real one:
 * they take a buffer in parts, accept no other buffer before they have all of it, and lose what they have not played when they are flushed.
 */
@UnstableApi
class OutputSinkStreamsTest {
    /** What both outputs received, stream by stream. */
    private class Received {
        val streams = mutableListOf<ByteArrayOutputStream>()
        val jumps = mutableListOf<Int>()
        var lost = 0
        fun total() = streams.sumOf { it.size() }
    }

    private class StrictOutput(private val random: Random, private val received: Received) :
        InvocationHandler {
        private var input: ByteBuffer? = null
        private var unplayed = 0
        private var open = true
        fun play() {
            unplayed -= minOf(unplayed, random.nextInt(6_000))
        }
        fun shut(value: Boolean) {
            open = !value
        }
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? =
            when (method.name) {
                "configure" -> {
                    check(input == null) {
                        "A stream starts while the output still has a part of a buffer to take"
                    }
                    received.streams +=
                        ByteArrayOutputStream()
                    null
                }

                "handleBuffer" -> {
                    val buffer = args!![0] as ByteBuffer
                    require(input == null || input === buffer) {
                        "Another buffer arrives before the output has all of the one before"
                    }
                    val part = ByteArray(
                        if (open) minOf(buffer.remaining(), random.nextInt(9_000)) else 0
                    ).also {
                        buffer.get(it)
                    }
                    received.streams.last().write(part)
                    unplayed += part.size
                    input = buffer.takeIf { it.hasRemaining() }
                    input == null
                }

                "handleDiscontinuity" -> {
                    received.jumps += received.total()
                    null
                }

                "flush", "reset" -> {
                    received.lost += unplayed + (input?.remaining() ?: 0)
                    unplayed =
                        0
                    input = null
                    null
                }

                "hasPendingData" -> unplayed > 0

                "isEnded" -> unplayed == 0 && input == null

                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    else -> null
                }
            }
    }

    private class Fixture(val random: Random) {
        val received = Received()
        private val handlers =
            listOf(StrictOutput(random, received), StrictOutput(random, received))
        private val outputs = handlers.map {
            Proxy.newProxyInstance(
                AudioSink::class.java.classLoader,
                arrayOf(AudioSink::class.java),
                it
            ) as AudioSink
        }
        val sink = OutputSink(outputs[0], outputs[1], OutputPolicyState())
        fun play() = handlers.forEach { it.play() }
        fun shut(value: Boolean) = handlers.forEach { it.shut(value) }
    }

    private enum class Kind(val encoding: Int, val frameBytes: Int, val expectFloat: Boolean) {
        SIXTEEN(C.ENCODING_PCM_16BIT, 4, false),
        WAV24(C.ENCODING_PCM_24BIT, 6, false),
        FLOAT(C.ENCODING_PCM_FLOAT, 8, true)
    }
    private class Song(val kind: Kind, val buffers: List<ByteArray>) {
        val bytes get() = buffers.fold(ByteArray(0)) { all, next ->
            all +
                next
        }
    }

    private fun song(random: Random, kind: Kind, count: Int) = Song(
        kind,
        List(count) {
            ByteBuffer.allocate(
                (512 + random.nextInt(1_500)) * kind.frameBytes
            ).order(ByteOrder.LITTLE_ENDIAN).apply {
                while (remaining() >= 4) putFloat((random.nextInt(200) - 100) / 200f)
                while (hasRemaining()) put(random.nextInt().toByte())
            }.array()
        }
    )

    private fun start(f: Fixture, kind: Kind) {
        f.sink.expectFloat(kind.expectFloat)
        f.sink.configure(
            AudioSink.AudioSinkConfig.Builder(
                Format.Builder().setSampleMimeType(
                    MimeTypes.AUDIO_RAW
                ).setPcmEncoding(kind.encoding)
                    .setChannelCount(2).setSampleRate(RATE).build()
            ).build()
        )
    }

    private var timeUs = 0L

    /** Hands over a buffer as the player does: again and again until the output took it, while both outputs play. */
    private fun feed(f: Fixture, kind: Kind, data: ByteArray) {
        val buffer = ByteBuffer.wrap(data.copyOf()).order(ByteOrder.LITTLE_ENDIAN)
        var tries = 0
        while (!f.sink.handleBuffer(buffer, timeUs, 1)) {
            f.play()
            check(++tries < 1_000) { "The output never takes the buffer" }
        }
        timeUs += data.size / kind.frameBytes * 1_000_000L / RATE
    }

    private fun finish(f: Fixture) {
        var tries = 0
        while (true) {
            f.sink.playToEndOfStream()
            if (f.sink.isEnded) return
            f.play()
            check(++tries < 1_000) { "The output never ends" }
        }
    }

    private fun play(seed: Long, songs: (Random) -> List<Song>) {
        val random = Random(seed)
        val f = Fixture(random)
        timeUs = 0
        val queue = songs(random)
        val name = "seed $seed, " + queue.joinToString { "${it.kind} x${it.buffers.size}" }
        f.sink.play()
        try {
            queue.forEachIndexed { index, song ->
                if (index > 0) f.sink.handleDiscontinuity()
                start(f, song.kind)
                song.buffers.forEach { feed(f, song.kind, it) }
            }
            finish(f)
        } catch (error: RuntimeException) {
            throw AssertionError("$name: ${error.message}", error)
        }
        assertEquals("$name: bytes that were never played", 0, f.received.lost)
        assertEquals(name, queue.size, f.received.streams.size)
        queue.forEachIndexed { index, song ->
            assertArrayEquals(
                "$name: song $index",
                song.bytes,
                f.received.streams[index].toByteArray()
            )
        }
        assertEquals(
            "$name: the time jumps between the songs",
            queue.dropLast(1).runningFold(0) {
                    sum,
                    song
                ->
                sum +
                    song.bytes.size
            }.drop(1),
            f.received.jumps
        )
    }

    @Test fun everyQueueOfSongsIsPlayedWholeAndInOrder() {
        for (seed in 1L..600L) {
            play(seed) { random ->
                List(2 + random.nextInt(5)) {
                    song(
                        random,
                        Kind.entries[random.nextInt(Kind.entries.size)],
                        1 + random.nextInt(8)
                    )
                }
            }
        }
    }

    // Fixes: End of a song cut off when the next one has a different bit depth
    @Test fun aSongKeepsItsEndWhenTheNextOneUsesTheOtherOutput() {
        for (seed in 1L..50L) {
            play(seed) { random ->
                listOf(
                    song(random, Kind.SIXTEEN, 6),
                    song(random, Kind.FLOAT, 6),
                    song(random, Kind.SIXTEEN, 6)
                )
            }
            play(seed) { random ->
                listOf(song(random, Kind.WAV24, 6), song(random, Kind.SIXTEEN, 6))
            }
        }
    }

    @Test fun aSongTooShortForTheCheckOfItsSamplesIsPlayedBeforeTheNextOne() {
        for (seed in 1L..50L) {
            play(seed) { random ->
                listOf(
                    song(random, Kind.FLOAT, 1),
                    song(random, Kind.FLOAT, 5),
                    song(random, Kind.FLOAT, 2),
                    song(random, Kind.SIXTEEN, 3)
                )
            }
        }
    }

    @Test fun aSeekWhileTheNextSongWaitsDropsTheOldOneAndPlaysTheNext() {
        val random = Random(7)
        val f = Fixture(random)
        timeUs = 0
        val old = song(random, Kind.SIXTEEN, 3)
        val next = song(random, Kind.FLOAT, 5)
        f.sink.play()
        start(f, old.kind)
        old.buffers.dropLast(1).forEach { feed(f, old.kind, it) }
        // The output is full, so the last buffer waits, and the next song waits for it.
        while (f.sink.hasPendingData()) f.play()
        f.shut(true)
        assertTrue(
            f.sink.handleBuffer(
                ByteBuffer.wrap(old.buffers.last()).order(ByteOrder.LITTLE_ENDIAN),
                timeUs,
                1
            )
        )
        start(f, next.kind)
        assertEquals("The next song has not started", 1, f.received.streams.size)
        f.sink.flush()
        f.shut(false)
        next.buffers.forEach { feed(f, next.kind, it) }
        finish(f)
        assertEquals(2, f.received.streams.size)
        assertArrayEquals(next.bytes, f.received.streams.last().toByteArray())
    }

    private companion object {
        const val RATE = 96_000
    }
}
