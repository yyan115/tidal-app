package io.github.yyan115.opentune.playback

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Marks the format of a stream that a [WholeNumberSink] hands over under another name. */
internal object WholeNumbers

/**
 * Keeps every bit of a song of 32-bit whole numbers on its way to the output.
 *
 * The output of the player library turns whole numbers of more than 16 bits into float samples,
 * which hold 24 bits, and has no setting for another way
 * (https://github.com/androidx/media/issues/1931). It passes float samples on as they are, and a
 * sample has four bytes in both forms. So this sink hands the whole numbers over under the name of
 * float samples and marks their format with [WholeNumbers]. [BitPerfectOutputProvider] sees the
 * mark when the library asks for the settings of the output, and gives the samples their own name
 * back. The library fades, counts and writes them under that name.
 *
 * [kept] is asked about each such stream. When it says no, the library turns the samples into float
 * samples. Every other stream passes through unchanged.
 */
@UnstableApi
class WholeNumberSink(sink: AudioSink, private val kept: () -> Boolean) :
    ForwardingAudioSink(sink) {
    private var bigEndian = false

    // The copy in the byte order of the output. The library accepts only this copy until it is
    // through.
    private var turned: ByteBuffer? = null

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        val format = audioSinkConfig.format
        val whole = format.sampleMimeType == MimeTypes.AUDIO_RAW &&
            (
                format.pcmEncoding == C.ENCODING_PCM_32BIT ||
                    format.pcmEncoding == C.ENCODING_PCM_32BIT_BIG_ENDIAN
                ) && kept()
        bigEndian = whole && format.pcmEncoding == C.ENCODING_PCM_32BIT_BIG_ENDIAN
        super.configure(if (whole) renamed(audioSinkConfig) else audioSinkConfig)
    }

    private fun renamed(config: AudioSink.AudioSinkConfig): AudioSink.AudioSinkConfig {
        val format = config.format.buildUpon().setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .setCustomData(WholeNumbers).build()
        return AudioSink.AudioSinkConfig.Builder(format)
            .setOutputChannelMapping(config.outputChannelMapping)
            .setTimeline(config.timeline)
            .setMediaPeriodId(config.mediaPeriodId)
            .build()
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int
    ): Boolean {
        if (!bigEndian) {
            return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
        val copy = turned ?: littleEndian(buffer).also { turned = it }
        if (!super.handleBuffer(copy, presentationTimeUs, encodedAccessUnitCount)) return false
        turned = null
        buffer.position(buffer.limit())
        return true
    }

    private fun littleEndian(buffer: ByteBuffer): ByteBuffer {
        val source = buffer.duplicate().order(ByteOrder.BIG_ENDIAN)
        val copy = ByteBuffer.allocateDirect(source.remaining()).order(ByteOrder.LITTLE_ENDIAN)
        copy.asIntBuffer().put(source.asIntBuffer())
        return copy
    }

    override fun flush() {
        turned = null
        super.flush()
    }

    override fun reset() {
        turned = null
        super.reset()
    }
}
