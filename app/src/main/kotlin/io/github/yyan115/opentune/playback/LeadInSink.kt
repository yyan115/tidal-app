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
 * A song whose format tells the library to cut samples from its start, as some lossy songs do, is
 * set up without that cut for the silence, which the library would cut in place of those samples.
 * The stream is set up again with its cut before its first audio. The library keeps the output for
 * that and cuts the start of the audio that follows.
 */
@UnstableApi
class LeadInSink(
    sink: AudioSink,
    private val opened: OpenedOutputs,
    private val bitPerfectPossible: () -> Boolean = { true }
) : ForwardingAudioSink(sink) {
    private var stream: AudioSink.AudioSinkConfig? = null

    // Whether no audio of the stream was handed over since it was configured.
    private var fresh = false

    // Whether the library has the stream without the cut of its start now.
    private var uncut = false
    private var silence: ByteBuffer? = null
    private var silenceTimeUs = 0L

    // The library holds a buffer that it did not take whole, and accepts only that buffer until it
    // is through.
    private var unfinished = false

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        stream = audioSinkConfig
        fresh = true
        uncut = false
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
        fresh = fresh && !taken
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
            if (fresh && !uncut && bitPerfectPossible()) stream?.let(::setUpWithoutCut)
            if (!super.handleBuffer(EMPTY, timeUs, 0)) return false
            silence = stream?.format?.takeIf { opened.takeBitPerfect() }?.let(::silenceOf)
            if (silence == null) {
                setUpAsItIs()
                return true
            }
            silenceTimeUs = timeUs - LEAD_US
            // The time of the output began at the song. It begins at the silence now.
            super.handleDiscontinuity()
        }
        if (!super.handleBuffer(checkNotNull(silence), silenceTimeUs, 1)) return false
        silence = null
        setUpAsItIs()
        return true
    }

    private fun setUpWithoutCut(cut: AudioSink.AudioSinkConfig) {
        // The library cuts nothing from the start of a song without this count. Its cut of the end
        // goes as well, which would hold back the last of the silence.
        if (cut.format.encoderDelay <= 0) return
        val format = cut.format.buildUpon().setEncoderDelay(0).setEncoderPadding(0).build()
        super.configure(
            AudioSink.AudioSinkConfig.Builder(format)
                .setOutputChannelMapping(cut.outputChannelMapping)
                .setTimeline(cut.timeline)
                .setMediaPeriodId(cut.mediaPeriodId)
                .build()
        )
        uncut = true
    }

    private fun setUpAsItIs() {
        if (!uncut) return
        uncut = false
        super.configure(checkNotNull(stream))
    }

    private fun silenceOf(format: Format): ByteBuffer? {
        if (format.sampleMimeType != MimeTypes.AUDIO_RAW || format.sampleRate <= 0) return null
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
        setUpAsItIs()
        super.flush()
    }

    override fun reset() {
        silence = null
        unfinished = false
        stream = null
        uncut = false
        super.reset()
    }

    private companion object {
        /** The length of the fade of the library. */
        const val LEAD_US = 20_000L
        val EMPTY: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN)
    }
}
