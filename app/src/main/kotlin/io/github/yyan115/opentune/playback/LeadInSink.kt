package io.github.yyan115.opentune.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Whether the output that the player library opened last is a bit-perfect one that still waits for
 * its silence.
 */
class OpenedOutputs {
    private var waiting = false

    /** Called for every output that opens. */
    fun opened(bitPerfect: Boolean) {
        waiting = bitPerfect
    }

    /** True once for a bit-perfect output. */
    fun takeBitPerfect(): Boolean = waiting.also { waiting = false }
}

/**
 * Keeps the first samples of a song unchanged on a bit-perfect connection.
 *
 * The output of the player library fades in the first 20 ms that it writes to every new output,
 * which is after every start, every seek and every change of format, and it has no setting for
 * that. A bit-perfect connection must carry the samples of the song as they are. Silence stays
 * silence when it is faded, so this sink hands over 20 ms of silence before the first audio of a
 * new bit-perfect output, and the song begins after the fade. The silence has the time of the 20 ms
 * before the song, so the position of the player stays right.
 *
 * The library opens its output inside handleBuffer, when the first audio arrives, and only then is
 * it known whether the connection is bit-perfect. So an empty buffer goes first: the library sets
 * up its output for it and takes no audio. [opened] then tells what was opened.
 *
 * A song whose format tells the library to cut samples from its start or its end, as some lossy
 * songs do, gets no silence, because the library would cut the silence in place of those samples.
 */
@UnstableApi
class LeadInSink(sink: AudioSink, private val opened: OpenedOutputs) : ForwardingAudioSink(sink) {
    private var format: Format? = null
    private var silence: ByteBuffer? = null
    private var silenceTimeUs = 0L

    // The library holds a buffer that it did not take whole, and accepts only that buffer until it
    // is through.
    private var unfinished = false

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        format = audioSinkConfig.format
        super.configure(audioSinkConfig)
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int
    ): Boolean {
        if (!unfinished && !led(presentationTimeUs)) return false
        val taken = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        unfinished = !taken
        return taken
    }

    /**
     * True when the output is set up for audio of [timeUs], and has taken the silence before it
     * when it needs one.
     */
    private fun led(timeUs: Long): Boolean {
        if (silence == null) {
            // An output that opened earlier has its audio already.
            val _ = opened.takeBitPerfect()
            if (!super.handleBuffer(EMPTY, timeUs, 0)) return false
            if (!opened.takeBitPerfect()) return true
            silence = format?.let(::silenceOf) ?: return true
            silenceTimeUs = timeUs - LEAD_US
            // The time of the output began at the song. It begins at the silence now.
            super.handleDiscontinuity()
        }
        if (!super.handleBuffer(checkNotNull(silence), silenceTimeUs, 1)) return false
        silence = null
        return true
    }

    private fun silenceOf(format: Format): ByteBuffer? {
        if (format.sampleMimeType != MimeTypes.AUDIO_RAW || format.sampleRate <= 0) return null
        if (format.encoderDelay > 0 || format.encoderPadding > 0) return null
        val frames = Util.durationUsToSampleCount(LEAD_US, format.sampleRate).toInt()
        val size = frames * Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
        val buffer = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN)
        // Samples of 8 bits have no sign, and their silence is the middle value.
        if (format.pcmEncoding == C.ENCODING_PCM_8BIT) {
            while (buffer.hasRemaining()) buffer.put(0x80.toByte())
            buffer.flip()
        }
        return buffer
    }

    override fun flush() {
        silence = null
        unfinished = false
        super.flush()
    }

    override fun reset() {
        silence = null
        unfinished = false
        format = null
        super.reset()
    }

    private companion object {
        /** The length of the fade of the library. */
        const val LEAD_US = 20_000L
        val EMPTY: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN)
    }
}
