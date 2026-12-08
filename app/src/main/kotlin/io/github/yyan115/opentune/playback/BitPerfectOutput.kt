package io.github.yyan115.opentune.playback

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.core.PcmConversion
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Opens the outputs of the player. A bit-perfect connection takes only whole numbers in a format that the device offers, while the player hands
 * over float samples for a 24-bit song. So when [control] gets a format of the device, the output is opened in that format and every sample is
 * written into it exactly. Without one, the output is opened as the player asks for it.
 */
@UnstableApi
class BitPerfectOutputProvider(
    provider: AudioOutputProvider,
    private val control: () -> BitPerfectControl?,
    private val opened: (outputEncoding: Int, sampleRate: Int, bitPerfect: DacFormat?) -> Unit,
) : ForwardingAudioOutputProvider(provider) {

    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        val songBits = when (config.encoding) { C.ENCODING_PCM_FLOAT -> 24; C.ENCODING_PCM_16BIT -> 16; else -> 0 }
        val dac = if (songBits > 0 && !config.isOffload && !config.isTunneling) control()?.prepare(config.sampleRate, config.channelMask, songBits) else null
        val target = dac?.let { encodingOf(it.bits) }
        if (dac == null || target == null) return super.getAudioOutput(config).also { opened(config.encoding, config.sampleRate, null) }
        if (target == config.encoding) return super.getAudioOutput(config).also { opened(config.encoding, config.sampleRate, dac) }
        val channels = Integer.bitCount(config.channelMask)
        val frames = config.bufferSize / (channels * bytesOf(config.encoding))
        val wanted = config.buildUpon().setEncoding(target).setBufferSize(frames * channels * bytesOf(target)).build()
        val output = try { super.getAudioOutput(wanted) } catch (_: AudioOutputProvider.InitializationException) {
            // The device named the format and refused it. The song plays the usual way.
            control()?.release()
            return super.getAudioOutput(config).also { opened(config.encoding, config.sampleRate, null) }
        }
        opened(target, config.sampleRate, dac)
        return ConvertingOutput(output, config.encoding, target, channels)
    }

    private fun encodingOf(bits: Int): Int? = when (bits) { 16 -> C.ENCODING_PCM_16BIT; 24 -> C.ENCODING_PCM_24BIT; 32 -> C.ENCODING_PCM_32BIT; else -> null }

    companion object {
        fun bytesOf(encoding: Int) = when (encoding) { C.ENCODING_PCM_16BIT -> 2; C.ENCODING_PCM_24BIT -> 3; else -> 4 }
    }
}

/**
 * An output that takes float or 16-bit samples and writes them to [output] as the wider whole numbers of [to]. The caller counts in its own
 * samples, so a buffer is advanced by the frames of it that the device took.
 */
@UnstableApi
class ConvertingOutput(private val output: AudioOutput, private val from: Int, private val to: Int, private val channels: Int) : ForwardingAudioOutput(output) {
    private var staged: ByteBuffer = ByteBuffer.allocateDirect(0)
    /** The frames of [staged] that the caller was already told about. */
    private var reported = 0
    private val sourceFrame = channels * BitPerfectOutputProvider.bytesOf(from)
    private val targetFrame = channels * BitPerfectOutputProvider.bytesOf(to)

    override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
        if (!staged.hasRemaining()) stage(buffer)
        if (staged.hasRemaining()) {
            super.write(staged, encodedAccessUnitCount, presentationTimeUs)
            val taken = staged.position() / targetFrame
            buffer.position(buffer.position() + (taken - reported) * sourceFrame)
            reported = taken
        }
        return !staged.hasRemaining() && !buffer.hasRemaining()
    }

    private fun stage(buffer: ByteBuffer) {
        val frames = buffer.remaining() / sourceFrame
        val size = frames * targetFrame
        if (staged.capacity() < size) staged = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
        staged.clear()
        val source = buffer.duplicate().order(buffer.order())
        val bits = if (to == C.ENCODING_PCM_24BIT) 24 else 32
        if (from == C.ENCODING_PCM_FLOAT) PcmConversion.floatToInteger(source, staged, frames * channels, bits)
        else PcmConversion.shortToInteger(source, staged, frames * channels, bits)
        staged.flip()
        reported = 0
    }

    override fun flush() { empty(); super.flush() }
    override fun stop() { empty(); super.stop() }

    private fun empty() { staged.limit(0); reported = 0 }
}
