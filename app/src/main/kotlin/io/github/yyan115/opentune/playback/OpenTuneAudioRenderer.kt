package io.github.yyan115.opentune.playback

import android.content.Context
import android.media.MediaFormat
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import java.nio.ByteBuffer

/**
 * The audio renderer of the player. Media3 asks the decoder of the phone for float samples whenever
 * the output takes them, for every song, so a 16-bit song and a lossy song are decoded to float as
 * well. Only a song of more than 16 bits has any use for float samples, and a decoder of some
 * phones returns them without saying so. This renderer asks for float samples only for such a song,
 * and only on a phone that has not failed the check of the output. Every other song is decoded the
 * way that 0.7.0 decoded it.
 *
 * The renderer also knows which song its output plays: the player hands over the next song before
 * the current one ends, so the song that is current in the queue is not always the one whose audio
 * reaches the output. The debug log names the song of an output by [song].
 *
 * [stands] says whether the output still has the bit-perfect connection that it opened with. It is
 * asked each time that the player starts.
 *
 * A decoder that returns nothing for a song ends the song with an error, see [SilentDecoder].
 */
@UnstableApi
class OpenTuneAudioRenderer(
    context: Context,
    codecAdapterFactory: MediaCodecAdapter.Factory,
    mediaCodecSelector: MediaCodecSelector,
    enableDecoderFallback: Boolean,
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    private val output: OutputSink,
    private val policy: () -> OutputPolicyState = { OutputPolicy.state },
    private val stands: () -> Boolean = { true }
) : MediaCodecAudioRenderer(
    context,
    codecAdapterFactory,
    mediaCodecSelector,
    enableDecoderFallback,
    eventHandler,
    eventListener,
    output
) {
    private var requestedFloat = false
    private val songsByOffset = LinkedHashMap<Long, MediaItem?>()
    private val silence = SilentDecoder()

    /** The song that the renderer reads, and the place at which it begins to play. */
    private var reading: MediaSource.MediaPeriodId? = null
    private var readingFromUs = 0L

    /** The song whose audio the decoder got last. */
    private var decoding: MediaSource.MediaPeriodId? = null

    /** How often the player has called [render]. */
    private var round = 0L

    /** Whether the next flush is the one for a block that was too large for the decoder. */
    private var tooLarge = false

    /**
     * Why the player cannot go on with the song [decoding]. The player leaves the song that sounds
     * as soon as it hears of an error, so it hears of this one after the end of that song.
     */
    private var unreadable: ExoPlaybackException? = null

    /**
     * The song whose audio the renderer hands to the output now. Written on the thread of the
     * player.
     */
    @Volatile var song: MediaItem? = null
        private set

    /**
     * The player library answers an error that it can recover from with a new output, and playback
     * goes on where it was. The new output asks for the connection again. Nothing of the output
     * that lost its connection is heard.
     */
    override fun onStarted() {
        if (!stands()) {
            throw createRendererException(
                BitPerfectLostException(),
                null,
                true,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
            )
        }
        super.onStarted()
    }

    override fun onStreamChanged(
        formats: Array<out Format>,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId
    ) {
        reading = mediaPeriodId
        readingFromUs = startPositionUs
        songsByOffset[offsetUs] = songOf(mediaPeriodId)
        while (songsByOffset.size > SONGS_KEPT) songsByOffset.remove(songsByOffset.keys.first())
        super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId)
    }

    override fun onOutputStreamOffsetUsChanged(outputStreamOffsetUs: Long) {
        super.onOutputStreamOffsetUsChanged(outputStreamOffsetUs)
        if (outputStreamOffsetUs in songsByOffset) song = songsByOffset[outputStreamOffsetUs]
    }

    private fun songOf(id: MediaSource.MediaPeriodId): MediaItem? {
        val timeline = timeline
        val index = timeline.getIndexOfPeriod(id.periodUid)
        if (index == C.INDEX_UNSET) return null
        return timeline.getWindow(
            timeline.getPeriod(index, Timeline.Period()).windowIndex,
            Timeline.Window()
        ).mediaItem
    }

    override fun getMediaFormat(
        format: Format,
        codecMimeType: String,
        codecMaxInputSize: Int,
        codecOperatingRate: Float
    ): MediaFormat {
        val mediaFormat = super.getMediaFormat(
            format,
            codecMimeType,
            codecMaxInputSize,
            codecOperatingRate
        )
        val needed = (SourceDepth.bits(format) ?: 0) > 16
        if (!(needed && policy().floatAllowed)) mediaFormat.removeKey(MediaFormat.KEY_PCM_ENCODING)
        requestedFloat = mediaFormat.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
            mediaFormat.getInteger(MediaFormat.KEY_PCM_ENCODING) ==
            android.media.AudioFormat.ENCODING_PCM_FLOAT
        return mediaFormat
    }

    /**
     * [format] is the format of the stream whose audio reaches the output, as its file gives it,
     * and [mediaFormat] is the format of the decoder, which is null for a stream that needs no
     * decoder, such as a WAV file. The player asks a decoder for its format only when it uses one,
     * so the depth of the source is read here, where every stream passes.
     */
    override fun onOutputFormatChanged(format: Format, mediaFormat: MediaFormat?) {
        if (mediaFormat == null) requestedFloat = false
        output.expectFloat(requestedFloat)
        output.expectSourceBits(SourceDepth.bits(format))
        super.onOutputFormatChanged(format, mediaFormat)
    }

    override fun onCodecInitialized(
        name: String,
        configuration: MediaCodecAdapter.Configuration,
        initializedTimestampMs: Long,
        initializationDurationMs: Long
    ) {
        silence.started()
        super.onCodecInitialized(
            name,
            configuration,
            initializedTimestampMs,
            initializationDurationMs
        )
    }

    override fun onPositionReset(
        positionUs: Long,
        joining: Boolean,
        sampleStreamIsResetToKeyFrame: Boolean
    ) {
        silence.started()
        unreadable = null
        super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame)
    }

    override fun onQueueInputBuffer(buffer: DecoderInputBuffer) {
        decoding = reading
        if (silence.isSilentAfter(buffer.timeUs, round)) cannotRead()
        super.onQueueInputBuffer(buffer)
    }

    // A block too large for an input of the decoder is left out, and the decoder is flushed.
    override fun onCodecError(codecError: Exception) {
        if (codecError is DecoderInputBuffer.InsufficientCapacityException) tooLarge = true
        super.onCodecError(codecError)
    }

    // A decoder is flushed or let go, which is where it is done with a song that others follow. The
    // flush for a large block comes in the middle of a song, before the decoder may have answered.
    override fun resetCodecStateForFlush() {
        if (!tooLarge) {
            judge()
            silence.started()
        }
        tooLarge = false
        super.resetCodecStateForFlush()
    }

    override fun processOutputBuffer(
        positionUs: Long,
        elapsedRealtimeUs: Long,
        codec: MediaCodecAdapter?,
        buffer: ByteBuffer?,
        bufferIndex: Int,
        bufferFlags: Int,
        sampleCount: Int,
        bufferPresentationTimeUs: Long,
        isDecodeOnlyBuffer: Boolean,
        isLastBuffer: Boolean,
        format: Format
    ): Boolean {
        // The song after one that cannot be read waits until the player has heard of that.
        if (unreadable != null) return false
        // An empty block is no answer.
        if (buffer?.hasRemaining() == true) silence.returned()
        return super.processOutputBuffer(
            positionUs,
            elapsedRealtimeUs,
            codec,
            buffer,
            bufferIndex,
            bufferFlags,
            sampleCount,
            bufferPresentationTimeUs,
            isDecodeOnlyBuffer,
            isLastBuffer,
            format
        )
    }

    override fun renderToEndOfStream() {
        judge()
        if (unreadable == null) super.renderToEndOfStream()
    }

    // A song that cannot be read is not over before the player has heard of it.
    override fun isEnded() = unreadable == null && super.isEnded()

    private fun judge() {
        if (silence.isSilentAtTheEnd()) cannotRead()
    }

    /** The decoder returned nothing for its song. */
    private fun cannotRead() {
        if (unreadable != null) return
        unreadable = ExoPlaybackException.createForRenderer(
            SilentDecoderException(),
            name,
            index,
            null,
            C.FORMAT_HANDLED,
            decoding,
            false,
            PlaybackException.ERROR_CODE_DECODING_FAILED
        )
    }

    /** Tells the player of a song that [cannotRead], once the one before it has sounded. */
    private fun reportUnreadable(positionUs: Long) {
        val error = unreadable ?: return
        // A paused output is not told of the end. An output of Android drops what it has not
        // played then, and the end of the song before would not sound after it goes on.
        if (output.hasPendingData() && state == Renderer.STATE_STARTED) output.playToEndOfStream()
        if (output.hasPendingData()) return
        if (error.mediaPeriodId == reading || positionUs < readingFromUs) throw error
        // The player is past the song, and would take the error for one of the song it is at.
        unreadable = null
    }

    /**
     * The player calls this again and again while it is ready, also when it has no audio to hand
     * over. The errors are the ones that the player library reports for a buffer.
     */
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        round++
        super.render(positionUs, elapsedRealtimeUs)
        try {
            reportUnreadable(positionUs)
            output.deliverWaiting()
        } catch (error: AudioSink.InitializationException) {
            throw createRendererException(
                error,
                error.format,
                error.isRecoverable,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED
            )
        } catch (error: AudioSink.WriteException) {
            throw createRendererException(
                error,
                error.format,
                error.isRecoverable,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
            )
        }
    }

    private companion object {
        const val SONGS_KEPT = 8
    }
}
