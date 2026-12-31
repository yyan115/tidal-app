package io.github.yyan115.opentune

import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import java.nio.ByteBuffer

/**
 * An output that plays as fast as the clock of the test goes, and takes half a second of sound
 * ahead. The output of a computer without a sound device plays everything at once. The songs of the
 * tests have 8,000 frames of 16 bits in two channels in a second.
 */
@UnstableApi
open class TimedOutput(output: AudioOutput) : ForwardingAudioOutput(output) {
    private var writtenUs = 0L
    private var playedUs = 0L
    private var since: Long? = null

    @Volatile var open = true
        private set

    override fun release() {
        super.release()
        open = false
    }

    // A phone that sleeps plays nothing, so the sound stands still through a simulated sleep, which
    // the clock of the time since the start counts.
    private fun now() = SystemClock.uptimeMillis()

    @Synchronized override fun getPositionUs(): Long {
        val running = since?.let { (now() - it) * 1_000 } ?: 0
        return minOf(playedUs + running, writtenUs)
    }

    @Synchronized override fun play() {
        since = since ?: now()
    }

    @Synchronized override fun pause() {
        playedUs = positionUs
        since = null
    }

    @Synchronized override fun flush() {
        writtenUs = 0
        playedUs = 0
        since = since?.let { now() }
    }

    @Synchronized override fun write(
        buffer: ByteBuffer,
        encodedAccessUnitCount: Int,
        presentationTimeUs: Long
    ): Boolean {
        if (writtenUs - positionUs > 500_000) return false
        writtenUs += buffer.remaining() * 1_000_000L / (RATE * BYTES_OF_A_FRAME)
        buffer.position(buffer.limit())
        return true
    }

    override fun stop() = Unit

    private companion object {
        const val RATE = 8_000
        const val BYTES_OF_A_FRAME = 4
    }
}
