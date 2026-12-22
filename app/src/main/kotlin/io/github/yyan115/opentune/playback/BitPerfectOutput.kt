package io.github.yyan115.opentune.playback

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.core.PcmConversion
import io.github.yyan115.opentune.core.formatLabel
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * An output that opened: its encoding and sample rate, the bit-perfect format it carries or null,
 * and how long Android took to open it.
 */
@UnstableApi
data class OpenedOutput(
    val encoding: Int,
    val sampleRate: Int,
    val bitPerfect: DacFormat?,
    val output: AudioOutput,
    val tookMs: Long
)

/** Android refused a bit-perfect format or did not keep it, so no output was opened. */
class BitPerfectRefusedException(message: String) : Exception(message)

/** Android offers no bit-perfect format for the song, so no output was opened. */
class BitPerfectUnavailableException(message: String) : Exception(message)

/** Another player of the app took the connection while this one was paused. */
class BitPerfectLostException : Exception("The bit-perfect connection was taken during a pause")

/**
 * The phone returns a song with only [bits], so a bit-perfect connection to [dac] would carry the
 * reduced song, and the song does not play. [label] is the format of the song, such as
 * "24-bit 96 kHz".
 */
class BitPerfectReducedException(val dac: Dac, val label: String, val bits: Int) :
    Exception("This phone returns $label with $bits bits")

/**
 * Opens the outputs of the player. A bit-perfect connection takes only whole numbers in a format
 * that the device offers, while the player hands over float samples for a 24-bit song. So when
 * [control] gets a format of the device, the output is opened in that format and every sample is
 * written into it exactly. A song of 32-bit whole numbers comes as it is (see [WholeNumberSink]).
 * While the setting is off or no USB device plays, the output is opened as the player asks for it.
 *
 * Android reopens the connection to the device when a bit-perfect format is asked for while an
 * output of the app still plays on it. So the outputs of earlier songs are released first, then the
 * format is asked for and read back, and only then the output opens. When Android offers no format
 * for the song, refuses the format, or the output does not open in it, nothing plays: the song
 * never goes through the mixer of Android in place of a bit-perfect connection. A stream that no
 * bit-perfect connection takes does not play either (see [carriedBits]). [events] hears of it, and
 * the player reports the failure.
 */
@UnstableApi
class BitPerfectOutputProvider(
    provider: AudioOutputProvider,
    private val control: () -> BitPerfectControl?,
    private val opened: (OpenedOutput) -> Unit,
    private val events: Events = object : Events {},
    private val releaseLimitMs: Long = 1_000
) : ForwardingAudioOutputProvider(provider) {

    /** What the provider reports beside the outputs that it opens. */
    interface Events {
        /**
         * The outputs of earlier songs were released [ms] after the wait began, or were still being
         * released when it ended.
         */
        fun releasesAwaited(ms: Long, released: Boolean) {}

        /** A bit-perfect connection to [dac] in [format] failed for [reason]. Nothing plays. */
        fun bitPerfectFailed(dac: Dac, format: DacFormat, reason: String, cause: Throwable?) {}

        /**
         * Android offers no bit-perfect format of [dac] for a song of [songBits] at [sampleRate].
         * Nothing plays.
         */
        fun bitPerfectUnavailable(dac: Dac, songBits: Int, sampleRate: Int) {}
    }

    /** Gives the samples that a [WholeNumberSink] renamed their own name back. */
    override fun getOutputConfig(
        formatConfig: AudioOutputProvider.FormatConfig
    ): AudioOutputProvider.OutputConfig {
        val config = super.getOutputConfig(formatConfig)
        if (formatConfig.format.customData != WholeNumbers) return config
        return config.buildUpon().setEncoding(C.ENCODING_PCM_32BIT).build()
    }

    /**
     * The bits of a song that a bit-perfect connection carries in the samples of [config], or null
     * for a stream that it does not take. The player hands over whole numbers of 32 bits for a song
     * that holds them, float samples for every other song of more than 16 bits, and samples of 16
     * bits for the rest. An offloaded stream is decoded by the phone, a tunneled one is played by
     * the phone in step with a video, and a compressed one holds no samples, so none of them
     * reaches the device as the samples of the song.
     */
    private fun carriedBits(config: AudioOutputProvider.OutputConfig): Int? = when {
        config.isOffload || config.isTunneling -> null
        config.encoding == C.ENCODING_PCM_32BIT -> 32
        config.encoding == C.ENCODING_PCM_FLOAT -> 24
        config.encoding == C.ENCODING_PCM_16BIT -> 16
        else -> null
    }

    private fun requestFor(config: AudioOutputProvider.OutputConfig): BitPerfectRequest {
        val control = control() ?: return BitPerfectRequest.Off
        val songBits = carriedBits(config)
            // A compressed song names no bits. A decoder returns it with 16.
            ?: return control.refuse(config.sampleRate, bitsOf(config.encoding) ?: 16)
        if (control.wanted()) awaitReleases()
        return control.request(config.sampleRate, config.channelMask, songBits)
    }

    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput =
        when (val request = requestFor(config)) {
            BitPerfectRequest.Off -> open(config, config.encoding, null)

            is BitPerfectRequest.Unavailable -> {
                events.bitPerfectUnavailable(request.dac, request.songBits, request.sampleRate)
                throw AudioOutputProvider.InitializationException(
                    BitPerfectUnavailableException(
                        "No bit-perfect format for ${formatLabel(
                            request.songBits,
                            request.sampleRate
                        )}"
                    )
                )
            }

            is BitPerfectRequest.Refused -> {
                events.bitPerfectFailed(request.dac, request.format, request.reason, null)
                throw AudioOutputProvider.InitializationException(
                    BitPerfectRefusedException(request.reason)
                )
            }

            is BitPerfectRequest.Granted -> {
                val target = encodingOf(request.format.bits) ?: C.ENCODING_PCM_16BIT
                val channels = Integer.bitCount(config.channelMask)
                val wanted = if (target == config.encoding) {
                    config
                } else {
                    val frames = config.bufferSize / (channels * bytesOf(config.encoding))
                    config.buildUpon().setEncoding(
                        target
                    ).setBufferSize(frames * channels * bytesOf(target)).build()
                }
                val output = try {
                    open(wanted, target, request.format)
                } catch (error: AudioOutputProvider.InitializationException) {
                    events.bitPerfectFailed(
                        request.dac,
                        request.format,
                        "the output did not open",
                        error
                    )
                    throw error
                }
                if (target == config.encoding) {
                    output
                } else {
                    ConvertingOutput(output, config.encoding, target, channels)
                }
            }
        }

    private fun open(
        config: AudioOutputProvider.OutputConfig,
        encoding: Int,
        bitPerfect: DacFormat?
    ): AudioOutput {
        val started = System.nanoTime()
        val output = super.getAudioOutput(config)
        opened(
            OpenedOutput(
                encoding,
                config.sampleRate,
                bitPerfect,
                output,
                (System.nanoTime() - started) / 1_000_000
            )
        )
        return output
    }

    /**
     * Waits until the outputs of earlier songs are released, so that none of them plays while
     * Android sets up the connection.
     */
    private fun awaitReleases() {
        if (!hasPendingReleases()) return
        val started = System.nanoTime()
        fun waited() = (System.nanoTime() - started) / 1_000_000
        while (hasPendingReleases() && waited() < releaseLimitMs) Thread.sleep(RELEASE_POLL_MS)
        events.releasesAwaited(waited(), !hasPendingReleases())
    }

    private fun encodingOf(bits: Int): Int? = when (bits) {
        16 -> C.ENCODING_PCM_16BIT
        24 -> C.ENCODING_PCM_24BIT
        32 -> C.ENCODING_PCM_32BIT
        else -> null
    }

    companion object {
        private const val RELEASE_POLL_MS = 5L
        fun bytesOf(encoding: Int) = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            else -> 4
        }

        /** The bits of a sample in [encoding], or null for one that holds no samples. */
        fun bitsOf(encoding: Int): Int? = when (encoding) {
            C.ENCODING_PCM_8BIT -> 8
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
            C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 24
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 32
            else -> null
        }
    }
}

/**
 * An output that takes float or 16-bit samples and writes them to [output] as the wider whole
 * numbers of [to]. The caller counts in its own samples, so a buffer is advanced by the frames of
 * it that the device took.
 */
@UnstableApi
class ConvertingOutput(
    val device: AudioOutput,
    private val from: Int,
    private val to: Int,
    private val channels: Int
) : ForwardingAudioOutput(device) {
    private var staged: ByteBuffer = ByteBuffer.allocateDirect(0)

    /** The frames of [staged] that the caller was already told about. */
    private var reported = 0
    private val sourceFrame = channels * BitPerfectOutputProvider.bytesOf(from)
    private val targetFrame = channels * BitPerfectOutputProvider.bytesOf(to)

    override fun write(
        buffer: ByteBuffer,
        encodedAccessUnitCount: Int,
        presentationTimeUs: Long
    ): Boolean {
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
        if (staged.capacity() < size) {
            staged = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
        }
        staged.clear()
        val source = buffer.duplicate().order(buffer.order())
        val bits = if (to == C.ENCODING_PCM_24BIT) 24 else 32
        if (from == C.ENCODING_PCM_FLOAT) {
            PcmConversion.floatToInteger(source, staged, frames * channels, bits)
        } else {
            PcmConversion.shortToInteger(source, staged, frames * channels, bits)
        }
        staged.flip()
        reported = 0
    }

    override fun flush() {
        empty()
        super.flush()
    }
    override fun stop() {
        empty()
        super.stop()
    }

    private fun empty() {
        staged.limit(0)
        reported = 0
    }
}
