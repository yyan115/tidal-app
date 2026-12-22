package io.github.yyan115.opentune.playback

import android.content.Context
import android.os.Handler
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ShuffleOrder
import io.github.yyan115.opentune.core.formatLabel
import java.nio.ByteBuffer

/**
 * The renderers of the player. The output keeps the depth of 24-bit audio and lets the visualizer
 * see the audio. The audio itself does not change.
 *
 * [output] makes one output of the platform: [floatSamples] says whether it sends floating point
 * samples. [configured] hears of every stream that the output configures, and [rendererBuilt] gets
 * the audio renderer that the player uses. [refuse] is asked about a stream that reaches the device
 * with fewer bits than its song holds, and a stream that it turns down does not play. [stands] is
 * asked when the player starts again, and the player opens a new output when it says no. [adapters]
 * makes the factory of the decoders of the phone.
 */
@UnstableApi
class OpenTuneRenderers(
    context: Context,
    private val output: (
        context: Context,
        floatSamples: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ) -> AudioSink,
    private val configured: (sourceBits: Int?, decoderEncoding: Int) -> Unit = { _, _ -> },
    private val refuse: (sourceBits: Int, format: Format) -> Exception? = { _, _ -> null },
    private val rendererBuilt: (OpenTuneAudioRenderer) -> Unit = {},
    private val stands: () -> Boolean = { true },
    private val adapters: (Context) -> MediaCodecAdapter.Factory = {
        DefaultMediaCodecAdapterFactory(it)
    }
) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink {
        AudioSpectrum.sinks++
        return OutputSink(
            output(context, true, enableAudioTrackPlaybackParams),
            output(context, false, enableAudioTrackPlaybackParams),
            configured = configured,
            refuse = refuse
        )
    }

    // The renderer of the phone's decoder asks for float samples for every song. Ours asks
    // only for the songs that need them.
    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: java.util.ArrayList<Renderer>
    ) {
        super.buildAudioRenderers(
            context,
            extensionRendererMode,
            mediaCodecSelector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out
        )
        val index = out.indexOfFirst { it.javaClass == MediaCodecAudioRenderer::class.java }
        if (index >= 0 && audioSink is OutputSink) {
            out[index] = OpenTuneAudioRenderer(
                context,
                adapters(context),
                mediaCodecSelector,
                enableDecoderFallback,
                eventHandler,
                eventListener,
                audioSink,
                stands = stands
            ).also(rendererBuilt)
        }
    }
}

/**
 * Makes the outputs of the platform for [OpenTuneRenderers]. Every output that the player opens
 * comes from a [BitPerfectOutputProvider], so that none opens without its decision. The playback
 * service and the tests of the outputs build them here, so that both run the same outputs.
 *
 * [refusal] decides about a song that would arrive with fewer bits than it holds, and [stands]
 * about an output that lost its connection during a pause, so the player of these outputs asks
 * both.
 *
 * The app has a player for the songs and one for a music video. Android keeps one format of a USB
 * DAC for the whole app, so the two take the connection from each other. A player opens its output
 * also while it is paused. So a paused player opens none while [waits] says that the other one
 * plays, and the connection of the other one stays.
 *
 * [control], [opened] and [events] go to the [BitPerfectOutputProvider]. [made] gets every output
 * that opened and returns the one that the player uses, which tests replace. [platform] opens the
 * outputs of Android.
 */
@UnstableApi
class PlatformOutputs(
    private val control: () -> BitPerfectControl?,
    private val opened: (OpenedOutput) -> Unit,
    private val events: BitPerfectOutputProvider.Events,
    private val made: (AudioOutput) -> AudioOutput = { it },
    private val waits: () -> Boolean = { false },
    private val platform: (Context) -> AudioOutputProvider = {
        AudioTrackAudioOutputProvider.Builder(it).build()
    }
) {
    /** The output that the player writes to, or null while none is open. */
    @Volatile private var open: OpenedOutput? = null

    fun build(
        context: Context,
        floatSamples: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink {
        val waiting = OpenedOutputs()
        val decided = BitPerfectOutputProvider(
            platform(context),
            control,
            {
                waiting.opened(it.bitPerfect != null)
                open = it
                opened(it)
            },
            events
        )
        val sink = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(floatSamples)
            .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
            .setAudioOutputProvider(object : ForwardingAudioOutputProvider(decided) {
                override fun getAudioOutput(config: AudioOutputProvider.OutputConfig) =
                    made(super.getAudioOutput(config))
            })
            .build()
        // Only the output for float samples passes the renamed samples of a song of 32 bits on. The
        // setting decides, and not the device, so that a device that is plugged in later gets the
        // whole song as well.
        val whole = if (floatSamples) {
            WholeNumberSink(sink) { control()?.on() == true }
        } else {
            sink
        }
        return TurnSink(LeadInSink(whole, waiting))
    }

    /** Knows when an output closes, and opens none for a paused player that has to wait. */
    private inner class TurnSink(sink: AudioSink) : ForwardingAudioSink(sink) {
        private var playing = false

        override fun play() {
            playing = true
            super.play()
        }

        override fun pause() {
            playing = false
            super.pause()
        }

        override fun handleBuffer(
            buffer: ByteBuffer,
            presentationTimeUs: Long,
            encodedAccessUnitCount: Int
        ): Boolean = (open != null || playing || !waits()) &&
            super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)

        override fun flush() {
            open = null
            super.flush()
        }

        override fun reset() {
            open = null
            playing = false
            super.reset()
        }
    }

    /**
     * Whether the output of the player still has the connection that it opened with. Another player
     * can have taken it, and a USB device can have come, while this one was paused. When it has
     * not, the player opens a new output, which asks for the connection again.
     */
    fun stands(): Boolean {
        val output = open ?: return true
        if (control()?.stands(output.bitPerfect) != false) return true
        open = null
        return false
    }

    /**
     * Why a song of [sourceBits] does not play that would reach the device in [format], which holds
     * fewer bits, or null when it plays. A bit-perfect connection would carry the reduced song, so
     * the song is turned down while an output that opens now asks a USB DAC for such a connection.
     * Otherwise it plays through the mixer of Android, and the audio details say that it is
     * reduced.
     */
    fun refusal(sourceBits: Int, format: Format): Exception? {
        val dac = control()?.playing() ?: return null
        return BitPerfectReducedException(
            dac,
            formatLabel(sourceBits, format.sampleRate),
            BitPerfectOutputProvider.bitsOf(format.pcmEncoding) ?: 0
        )
    }
}

/**
 * The player of the songs. The playback service and the tests of the player build it here, so that
 * both run the same player. [clock] is the clock of the player, which tests replace.
 */
@UnstableApi
fun buildOpenTunePlayer(
    context: Context,
    renderers: RenderersFactory,
    sources: MediaSource.Factory,
    clock: Clock = Clock.DEFAULT
): ExoPlayer = ExoPlayer.Builder(context, renderers)
    .setClock(clock)
    .setLoadControl(streamingLoadControl())
    .setMediaSourceFactory(sources)
    .setAudioAttributes(
        AudioAttributes.Builder().setUsage(
            C.USAGE_MEDIA
        ).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
        true
    )
    .setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_NETWORK).build().also {
        // Shuffle reorders the queue itself (see [ShuffledQueue]). The player's own shuffle order
        // stays the natural order.
        it.setShuffleOrder(ShuffleOrder.UnshuffledShuffleOrder(0))
    }

/** The player of a music video. Its sound goes through [renderers], as the sound of a song does. */
@UnstableApi
fun buildVideoPlayer(
    context: Context,
    renderers: RenderersFactory,
    clock: Clock = Clock.DEFAULT
): ExoPlayer = ExoPlayer.Builder(context, renderers)
    .setClock(clock)
    .setAudioAttributes(
        AudioAttributes.Builder().setUsage(
            C.USAGE_MEDIA
        ).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
        true
    )
    .setHandleAudioBecomingNoisy(true).build()

/**
 * Closes the audio output of the player and opens a new one, and playback goes on where it was. A
 * player that stopped on an error starts again as well.
 */
fun ExoPlayer.reopenOutput() {
    if (playbackState == Player.STATE_IDLE && playerError == null) return
    val index = currentMediaItemIndex
    if (index == C.INDEX_UNSET) return
    val position = currentPosition
    val plays = playWhenReady
    stop()
    seekTo(index, position)
    prepare()
    playWhenReady = plays
}

/**
 * Lossless tracks run at several megabits per second, and the default limit of 12.5 MB holds
 * only 11 to 20 seconds of them. The player keeps up to 90 seconds or 64 MB ahead and starts a
 * track after one second of audio.
 */
@UnstableApi
private fun streamingLoadControl() = DefaultLoadControl.Builder()
    .setBufferDurationsMs(40_000, 90_000, 1_000, 3_000)
    .setTargetBufferBytes(64 * 1024 * 1024)
    .setPrioritizeTimeOverSizeThresholds(true)
    .build()
