package io.github.yyan115.opentune

import android.media.AudioFormat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A USB DAC of a test that takes [formats], each a sample rate and a number of bits, in stereo.
 * Android holds whatever format the app asks for, and the audio goes to the output of this phone.
 */
class MadeUpDac(private vararg val formats: Pair<Int, Int>) : MixerPort {
    private val dac = Dac(98, "Made up DAC")

    /** Android refuses every format, as it does for a DAC that no longer answers. */
    @Volatile var refuses = false

    /** The format that Android holds now. */
    @Volatile var held: DacFormat? = null
        private set

    override fun connected() = listOf(dac)
    override fun playing() = dac
    override fun offered(dac: Dac) = formats.map { (rate, bits) ->
        DacFormat(rate, bits, AudioFormat.CHANNEL_OUT_STEREO)
    }
    override fun prefer(dac: Dac, format: DacFormat): Boolean {
        if (!refuses) held = format
        return !refuses
    }
    override fun preferred(dac: Dac) = held
    override fun clear(dac: Dac) {
        held = null
    }
}

/** Writes down every byte that the output takes from the player library, and its volumes. */
@UnstableApi
class RecordedOutput(output: AudioOutput) : ForwardingAudioOutput(output) {
    private val taken = ByteArrayOutputStream()

    /** Every volume that the output was told. 1 leaves the samples as they are. */
    val volumes = CopyOnWriteArrayList<Float>()

    override fun setVolume(volume: Float) {
        volumes += volume
        super.setVolume(volume)
    }

    override fun write(
        buffer: ByteBuffer,
        encodedAccessUnitCount: Int,
        presentationTimeUs: Long
    ): Boolean {
        val offered = buffer.duplicate()
        val done = super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
        val bytes = ByteArray(buffer.position() - offered.position())
        offered.get(bytes)
        synchronized(taken) { taken.write(bytes) }
        return done
    }

    fun bytes(): ByteArray = synchronized(taken) { taken.toByteArray() }
}
