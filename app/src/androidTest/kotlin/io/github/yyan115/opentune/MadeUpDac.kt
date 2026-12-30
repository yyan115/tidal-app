package io.github.yyan115.opentune

import android.media.AudioFormat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.playback.OutputReads
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.rules.ExternalResource

/**
 * A USB DAC of a test that takes [formats], each a sample rate and a number of bits, in stereo.
 * Android holds whatever format the app asks for, and the audio goes to the output of this phone.
 *
 * As a rule of the test, the DAC is connected while the test runs. The service reads what Android
 * offers when it starts, so the rule has to run before the screen connects to the service.
 */
@UnstableApi
class MadeUpDac(private vararg val formats: Pair<Int, Int>) :
    ExternalResource(),
    MixerPort {
    private val dac = Dac(98, "Made up DAC")
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp

    /** Android refuses every format, as it does for a DAC that no longer answers. */
    @Volatile var refuses = false

    /** Android names another device as the one that media plays on. */
    @Volatile var elsewhere = false

    /** The format that Android holds now. */
    @Volatile var held: DacFormat? = null
        private set

    override fun before() {
        app.mixerPort = this
    }
    override fun after() {
        app.mixerPort = null
    }

    override fun connected() = listOf(dac)
    override fun playing() = dac.takeUnless { elsewhere }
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

/**
 * Writes down every byte that Android takes from the app, and the volumes of the output. Nothing in
 * the app changes a sample after this place.
 */
@UnstableApi
class RecordedOutput(output: AudioOutput) : ForwardingAudioOutput(output) {
    private val taken = ByteArrayOutputStream()

    /** The encoding of the samples and their rate, as the track of Android names them. */
    val encoding: Int
    val rate: Int
    private val track = (output as AudioTrackAudioOutput).audioTrack

    init {
        encoding = track.audioFormat
        rate = track.sampleRate
    }

    /** How many milliseconds of this output Android has played, by its own count. */
    fun playedMs(): Long = (OutputReads.playedFrames(track) ?: 0) * 1_000 / rate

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
