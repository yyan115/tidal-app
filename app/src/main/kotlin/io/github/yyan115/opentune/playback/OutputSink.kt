package io.github.yyan115.opentune.playback

import android.media.AudioDeviceInfo
import androidx.annotation.RequiresApi
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The audio output of the player. It holds two outputs and uses one of them for each stream.
 *
 * [integer] sends 16-bit samples, which every phone takes and which is all that a song of 16 bits
 * or less needs. It is the output of 0.7.0. [float] sends floating point samples, which keep the
 * full depth of 24-bit audio. Only a song of more than 16 bits uses it, and only on a phone that
 * passed the check below. On a bit-perfect connection the output below it writes the samples as
 * whole numbers of the device, and a song of 32-bit whole numbers keeps its own samples (see
 * [WholeNumberSink]). The output is chosen when a stream is configured, so a change applies from
 * the next stream.
 *
 * A decoder that is asked for float samples may return them without saying so, and the player then
 * reads every sample as two. The first buffers of such a stream are therefore held back and checked
 * by a [StreamGuard] before anything reaches the speaker. When they do not fit, nothing is played,
 * the phone is marked in [policy], and the player starts the song again without asking for float
 * samples.
 *
 * A song can reach the device with fewer bits than it holds. A song of more than 16 bits does so on
 * a phone that is marked, and on one whose decoder returns 16. A song of more than 24 bits does so
 * when it comes as float samples, from a decoder or from its file. [refuse] is asked about such a
 * stream before it starts, with the bits of the song and the format that would reach the device. A
 * stream that it turns down does not play: a bit-perfect connection would carry the reduced song.
 *
 * Every buffer is copied before the output below gets it. The memory of a buffer belongs to the
 * decoder, which takes it back when it is flushed, as after a damaged frame. An output that still
 * held the rest of such a buffer read memory that was gone, and the app crashed.
 *
 * The output also lets the visualizer see the audio that arrives.
 */
@UnstableApi
class OutputSink(
    private val float: AudioSink,
    private val integer: AudioSink,
    private val policy: OutputPolicyState = OutputPolicy.state,
    private val configured: (sourceBits: Int?, decoderEncoding: Int) -> Unit = { _, _ -> },
    private val refuse: (sourceBits: Int, format: Format) -> Exception? = { _, _ -> null }
) : AudioSink {
    private val tap = SpectrumTap()
    private var current: AudioSink = integer
    private var playing = false

    // The renderer says before it configures a stream whether it asked the decoder for float
    // samples.
    @Volatile private var floatExpected = false
    private var guard: StreamGuard? = null

    // Whether the next stream is the second try of a song, which may return nothing at all.
    @Volatile private var secondTry = false

    // Copies of buffers that wait for the verdict of the guard, or for the output to take them. The
    // time jumps before a buffer with [jump].
    private class Held(
        val data: ByteBuffer,
        val presentationUs: Long,
        val accessUnits: Int,
        val jump: Boolean
    ) {
        var seen = false
    }
    private val held = ArrayDeque<Held>()
    private var jump = false

    // The next stream, while the output still has to take or to play the one before it.
    private class Waiting(
        val config: AudioSink.AudioSinkConfig,
        val floatExpected: Boolean,
        val sourceBits: Int?,
        val secondTry: Boolean
    )
    private var waiting: Waiting? = null

    // The stream that the output below is configured with.
    private var started: Waiting? = null

    // The stream to ask about once more, because it goes on in an output that opens anew.
    private var reopening: Waiting? = null
    private var verdict: StreamGuard.Verdict = StreamGuard.Verdict.Ok
    private var dropping = false
    private val outputs = listOf(float, integer)

    @Volatile private var sourceBits: Int? = null

    fun expectFloat(value: Boolean) {
        floatExpected = value
    }

    /** The depth of the file or stream that the renderer reads next, when its format says it. */
    fun expectSourceBits(bits: Int?) {
        sourceBits = bits
    }

    /** Whether the stream that the renderer configures next is the second try of a song. */
    fun expectSecondTry(value: Boolean) {
        secondTry = value
    }

    private fun outputFor(stream: Waiting) = if (policy.floatAllowed &&
        (
            stream.floatExpected ||
                Util.isEncodingHighResolutionPcm(stream.config.format.pcmEncoding)
            )
    ) {
        float
    } else {
        integer
    }

    /**
     * Why a stream does not play, or null. Only a stream that reaches the device with fewer bits
     * than its song holds is one that [refuse] is asked about.
     */
    private fun refusal(stream: Waiting): Exception? {
        val bits = stream.sourceBits ?: return null
        val format = stream.config.format
        val sent = if (outputFor(stream) === integer) {
            format.buildUpon().setPcmEncoding(C.ENCODING_PCM_16BIT).build()
        } else {
            format
        }
        val carried = BitPerfectOutputProvider.bitsOf(sent.pcmEncoding) ?: 0
        return if (bits > carried) refuse(bits, sent) else null
    }

    /**
     * The player configures the next stream once it handed over the last buffer of the one before.
     * A part of that buffer can still be held here, and the other output can still play. The next
     * stream then waits for both, so that no song loses its end.
     */
    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        val stream = Waiting(audioSinkConfig, floatExpected, sourceBits, secondTry)
        waiting = stream
        // A second try starts with its first audio. Its stream is not asked about before that, so
        // that a song that stays silent gets the message for that and no other one.
        if (!stream.secondTry && held.isEmpty() &&
            (outputFor(stream) === current || !current.hasPendingData())
        ) {
            val _ = startWaiting()
        }
    }

    /**
     * Starts the stream that waits. False while the output has to take or to play what came before
     * it.
     */
    private fun startWaiting(): Boolean {
        val stream = waiting ?: return askAgain()
        if (verdict == StreamGuard.Verdict.Pending) decide(guard?.end() ?: StreamGuard.Verdict.Ok)
        if (!deliverHeld()) return false
        refusal(stream)?.let { reason ->
            // The stream before it plays to its end, and then the player hears of the refusal.
            if (current.hasPendingData()) {
                current.playToEndOfStream()
                if (current.hasPendingData()) return false
            }
            throw AudioSink.ConfigurationException(reason, stream.config.format)
        }
        val next = outputFor(stream)
        if (next !== current) {
            if (current.hasPendingData()) {
                current.playToEndOfStream()
                if (current.hasPendingData()) return false
            }
            // The output that is left keeps what it was told. It would start to sound by itself
            // when a later stream comes back to it, so it is told to pause.
            current.pause()
            current.flush()
            current = next
            if (playing) current.play()
        }
        waiting = null
        val format = stream.config.format
        dropping = false
        guard = if (stream.floatExpected && current === float) {
            StreamGuard(
                Util.getPcmFrameSize(format.pcmEncoding, format.channelCount.coerceAtLeast(1)),
                format.sampleRate,
                format.pcmEncoding == C.ENCODING_PCM_FLOAT
            )
        } else {
            null
        }
        verdict = if (guard == null) StreamGuard.Verdict.Ok else StreamGuard.Verdict.Pending
        tap.configure(format)
        configured(stream.sourceBits, format.pcmEncoding)
        current.configure(stream.config)
        started = stream
        reopening = null
        return true
    }

    /**
     * After a move of the position the stream goes on in an output that opens anew, and another
     * device can play by now. So a reduced song is asked about again, and it does not go on.
     */
    private fun askAgain(): Boolean {
        val stream = reopening ?: return true
        refusal(stream)?.let { throw AudioSink.ConfigurationException(it, stream.config.format) }
        reopening = null
        return true
    }

    /**
     * [startWaiting] where the player expects no error of a configuration, but one of an output
     * that does not open.
     */
    private fun startWaitingWithData(): Boolean = try {
        startWaiting()
    } catch (error: AudioSink.ConfigurationException) {
        throw AudioSink.InitializationException(
            error.message ?: "The output does not take the format.",
            0,
            error.format,
            false,
            error
        )
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int
    ): Boolean {
        if (!buffer.hasRemaining() && waiting?.secondTry == true) return true
        if (!startWaitingWithData()) return false
        if (dropping) {
            buffer.position(buffer.limit())
            return true
        }
        val checking = guard
        if (checking != null && verdict == StreamGuard.Verdict.Pending) {
            // An empty buffer is never held. The output would count as one with audio that waits,
            // and the clock of the player would wait for a song that brings nothing else.
            val next = if (buffer.hasRemaining()) {
                val copy = hold(buffer, presentationTimeUs, encodedAccessUnitCount)
                checking.add(copy.remaining(), presentationTimeUs, floatSamples(copy))
            } else {
                checking.add(0, presentationTimeUs)
            }
            decide(next)
            return true
        }
        // One buffer waits at most. The decoder keeps the next one until the output took it.
        if (!deliverHeld()) return false
        val _ = hold(buffer, presentationTimeUs, encodedAccessUnitCount)
        val _ = deliverHeld()
        return true
    }

    /**
     * Gives the output the buffer that waits for it. The player hands over the next buffer only
     * when it has one. After the last buffer of a song that is the first one of the next song,
     * which can be late or never come, and the end of the song would wait here for it.
     */
    fun deliverWaiting() {
        if (waiting == null && verdict != StreamGuard.Verdict.Pending) {
            val _ = deliverHeld()
        }
    }

    /**
     * Takes the whole buffer over as a copy, in the little-endian order that the output accepts.
     */
    private fun hold(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int
    ): ByteBuffer {
        val size = buffer.remaining()
        val copy = (
            spare?.takeIf { it.capacity() >= size } ?: ByteBuffer.allocateDirect(size)
            ).also { spare = null }
        copy.clear()
        copy.order(ByteOrder.LITTLE_ENDIAN)
        copy.put(buffer.duplicate())
        copy.flip()
        buffer.position(buffer.limit())
        held += Held(copy, presentationTimeUs, encodedAccessUnitCount, jump)
        jump = false
        return copy
    }

    // The memory of the copy that was played last, for the next one.
    private var spare: ByteBuffer? = null

    private fun decide(next: StreamGuard.Verdict) {
        verdict = next
        when (next) {
            is StreamGuard.Verdict.Mismatch -> {
                held.clear()
                dropping = true
                policy.block(next.reason)
            }

            StreamGuard.Verdict.Ok -> {
                val _ = deliverHeld()
            }

            StreamGuard.Verdict.Pending -> {}
        }
    }

    /**
     * Gives the held buffers to the output in order. False when the output cannot take one of them
     * yet.
     */
    private fun deliverHeld(): Boolean {
        while (held.isNotEmpty()) {
            val next = held.first()
            if (!next.seen) {
                if (next.jump) current.handleDiscontinuity()
                tap.accept(next.data)
                next.seen = true
            }
            if (!current.handleBuffer(next.data, next.presentationUs, next.accessUnits)) {
                return false
            }
            held.removeFirst()
            spare = next.data
        }
        return true
    }

    private fun floatSamples(buffer: ByteBuffer): FloatArray? {
        if (!floatExpected) return null
        val view = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(minOf(view.remaining(), SAMPLES_TO_CHECK)).also { view.get(it) }
    }

    override fun play() {
        playing = true
        current.play()
    }

    // An output keeps what it was last told, to play or to pause, also after a flush, and it starts
    // to sound when audio reaches it while it was told to play. So both outputs are told to pause,
    // also the one that no stream uses now.
    override fun pause() {
        playing = false
        outputs.forEach { it.pause() }
    }
    override fun flush() {
        held.clear()
        jump = false
        // Nothing is left of the stream before the one that waits, so its guard has nothing to
        // decide.
        if (waiting != null) {
            guard = null
            verdict = StreamGuard.Verdict.Ok
        }
        // A stream whose check failed stays dropped after a seek. Its decoder is the same, and what
        // it returns next would reach the output loud, distorted and fast. The stream that follows
        // it starts with a check of its own.
        dropping = verdict is StreamGuard.Verdict.Mismatch
        // A seek moves the time of the buffers. What the guard saw before it cannot be compared
        // with what comes after.
        guard?.discontinuity()
        reopening = started.takeIf { waiting == null }
        outputs.forEach { it.flush() }
    }
    override fun reset() {
        held.clear()
        dropping = false
        jump = false
        waiting = null
        started = null
        reopening = null
        guard = null
        verdict = StreamGuard.Verdict.Ok
        // An output that is reset was told to pause, and the player says so again before it plays.
        playing = false
        outputs.forEach { it.reset() }
    }
    override fun release() {
        outputs.forEach { it.release() }
    }

    // What the renderer asks before it configures a stream is answered by the output that the
    // stream will use. A phone that failed the check says that it takes no float samples, so that
    // the decoder is not asked for them.
    override fun supportsFormat(format: Format) = answerFor(format).supportsFormat(format)
    override fun getFormatSupport(format: Format) = answerFor(format).getFormatSupport(format)

    // No song is offloaded. The phone would decode it, and its samples would pass neither the check
    // of the decoder nor the visualizer, and no bit-perfect connection takes such a stream.
    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        AudioOffloadSupport.DEFAULT_UNSUPPORTED
    private fun answerFor(format: Format) = if (policy.floatAllowed) float else integer

    override fun getCurrentPositionUs(sourceEnded: Boolean) =
        current.getCurrentPositionUs(sourceEnded)
    override fun handleDiscontinuity() {
        guard?.discontinuity()
        // The jump is before the next buffer. What is held comes before it.
        if (held.isEmpty() && waiting == null) current.handleDiscontinuity() else jump = true
    }
    override fun playToEndOfStream() {
        // A short stream ends before the guard decided. Without proof of a fault it plays.
        try {
            if (!startWaitingWithData()) return
            if (verdict == StreamGuard.Verdict.Pending) {
                decide(guard?.end() ?: StreamGuard.Verdict.Ok)
            }
            val _ = deliverHeld()
        } catch (error: AudioSink.InitializationException) {
            // The player expects only a failed write at the end of a stream, and an output can open
            // this late for a short one.
            throw AudioSink.WriteException(
                error.audioTrackState,
                error.format,
                error.isRecoverable
            ).apply { initCause(error) }
        }
        if (held.isEmpty()) current.playToEndOfStream()
    }
    override fun isEnded() = waiting == null && held.isEmpty() && current.isEnded
    override fun hasPendingData() = held.isNotEmpty() || current.hasPendingData()
    override fun getPlaybackParameters(): PlaybackParameters = current.playbackParameters
    override fun getSkipSilenceEnabled() = current.skipSilenceEnabled
    override fun getAudioAttributes(): AudioAttributes? = current.audioAttributes
    override fun getAudioCapabilities(): AudioCapabilities? = current.audioCapabilities
    override fun getAudioTrackBufferSizeUs() = current.audioTrackBufferSizeUs

    // Every setting goes to both outputs, so that either one is ready when a stream uses it.
    override fun setListener(listener: AudioSink.Listener) {
        val reporting = OutputReport(listener)
        outputs.forEach { it.setListener(reporting) }
    }
    override fun setPlayerId(playerId: PlayerId?) = outputs.forEach { it.setPlayerId(playerId) }
    override fun setClock(clock: Clock) = outputs.forEach { it.setClock(clock) }
    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) =
        outputs.forEach { it.setPlaybackParameters(playbackParameters) }
    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) =
        outputs.forEach { it.setSkipSilenceEnabled(skipSilenceEnabled) }
    override fun setAudioAttributes(audioAttributes: AudioAttributes) =
        outputs.forEach { it.setAudioAttributes(audioAttributes) }
    override fun setAudioSessionId(audioSessionId: Int) =
        outputs.forEach { it.setAudioSessionId(audioSessionId) }
    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) =
        outputs.forEach { it.setAuxEffectInfo(auxEffectInfo) }
    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) =
        outputs.forEach { it.setPreferredDevice(audioDeviceInfo) }
    override fun setVirtualDeviceId(virtualDeviceId: Int) =
        outputs.forEach { it.setVirtualDeviceId(virtualDeviceId) }
    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) =
        outputs.forEach { it.setOutputStreamOffsetUs(outputStreamOffsetUs) }
    override fun enableTunnelingV21() = outputs.forEach { it.enableTunnelingV21() }
    override fun disableTunneling() = outputs.forEach { it.disableTunneling() }

    @RequiresApi(29)
    override fun setOffloadMode(offloadMode: Int) =
        outputs.forEach { it.setOffloadMode(offloadMode) }

    @RequiresApi(29)
    override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) =
        outputs.forEach { it.setOffloadDelayPadding(delayInFrames, paddingInFrames) }
    override fun setAudioOutputProvider(audioOutputProvider: AudioOutputProvider) =
        outputs.forEach { it.setAudioOutputProvider(audioOutputProvider) }
    override fun setVolume(volume: Float) = outputs.forEach { it.setVolume(volume) }

    private companion object {
        const val SAMPLES_TO_CHECK = 512
    }
}

/**
 * Passes every event of the output on to [next] and records the format of each output that opens.
 */
@UnstableApi
private class OutputReport(private val next: AudioSink.Listener) : AudioSink.Listener {
    override fun onPositionDiscontinuity() = next.onPositionDiscontinuity()
    override fun onPositionAdvancing(playoutStartSystemTimeMs: Long) =
        next.onPositionAdvancing(playoutStartSystemTimeMs)
    override fun onUnderrun(bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) =
        next.onUnderrun(bufferSize, bufferSizeMs, elapsedSinceLastFeedMs)
    override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) =
        next.onSkipSilenceEnabledChanged(skipSilenceEnabled)
    override fun onOffloadBufferEmptying() = next.onOffloadBufferEmptying()
    override fun onOffloadBufferFull() = next.onOffloadBufferFull()
    override fun onAudioSinkError(audioSinkError: Exception) = next.onAudioSinkError(audioSinkError)
    override fun onAudioCapabilitiesChanged() = next.onAudioCapabilitiesChanged()
    override fun onAudioTrackInitialized(audioTrackConfig: AudioSink.AudioTrackConfig) {
        OutputFormat.record(audioTrackConfig.encoding, audioTrackConfig.sampleRate)
        next.onAudioTrackInitialized(audioTrackConfig)
    }
    override fun onAudioTrackReleased(audioTrackConfig: AudioSink.AudioTrackConfig) =
        next.onAudioTrackReleased(audioTrackConfig)
    override fun onSilenceSkipped() = next.onSilenceSkipped()
    override fun onAudioSessionIdChanged(audioSessionId: Int) =
        next.onAudioSessionIdChanged(audioSessionId)
}
