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
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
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
 * A decoder that returns nothing for a song ends the song with an error, see [SilentDecoder]. When
 * it was asked for float samples, the song goes on with 16 bits instead, see [SongsWithoutFloat].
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
    private val withoutFloat = SongsWithoutFloat()

    /** The song that the renderer reads. */
    private var reading: MediaItem? = null
    private var readingId: MediaSource.MediaPeriodId? = null

    /** The song that the decoder was started for. */
    private var decoding: SongsWithoutFloat.Song? = null
    private var decodingId: MediaSource.MediaPeriodId? = null

    /**
     * Why the player cannot go on with the song that is decoded. It hears of that when the song
     * before has sounded to its end, because it goes to the song of the error at once.
     */
    private var failure: ExoPlaybackException? = null

    /** The decoder is to be replaced, because it returns no float samples. */
    private var replaced = false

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
        reading = songOf(mediaPeriodId)
        readingId = mediaPeriodId
        songsByOffset[offsetUs] = reading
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

    /** The song that is read now, whose audio has the [format]. */
    private fun songOf(format: Format) = SongsWithoutFloat.Song(
        reading,
        SongsWithoutFloat.Kind(
            format.sampleMimeType,
            format.sampleRate,
            format.channelCount,
            SourceDepth.bits(format)
        )
    )

    private fun wantsFloat(song: SongsWithoutFloat.Song) =
        (song.kind.bits ?: 0) > 16 && policy().floatAllowed && withoutFloat.allows(song)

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
        // The decoder of the song before has given all that it had, and this one starts anew.
        if (silence.isSilentAtTheEnd()) fail()
        silence.started()
        replaced = false
        val song = songOf(format)
        decoding = song
        decodingId = readingId
        if (!wantsFloat(song)) mediaFormat.removeKey(MediaFormat.KEY_PCM_ENCODING)
        requestedFloat = mediaFormat.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
            mediaFormat.getInteger(MediaFormat.KEY_PCM_ENCODING) ==
            android.media.AudioFormat.ENCODING_PCM_FLOAT
        return mediaFormat
    }

    /**
     * The library gives the next song to the same decoder when both have one description, as the
     * ALAC songs of an album do. A decoder that has not answered yet gets no other song, so that
     * its silence is known for the one that it has. Neither does one that returns another kind of
     * samples than the next song needs.
     */
    override fun canReuseCodec(
        codecInfo: MediaCodecInfo,
        oldFormat: Format,
        newFormat: Format,
        isRendererReadingAhead: Boolean
    ): DecoderReuseEvaluation {
        if (silence.answered && requestedFloat == wantsFloat(songOf(newFormat))) {
            return super.canReuseCodec(codecInfo, oldFormat, newFormat, isRendererReadingAhead)
        }
        return DecoderReuseEvaluation(
            codecInfo.name,
            oldFormat,
            newFormat,
            DecoderReuseEvaluation.REUSE_RESULT_NO,
            DecoderReuseEvaluation.DISCARD_REASON_APP_OVERRIDE
        )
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
        failure = null
        super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame)
    }

    // The library keeps a decoder after an error that it can recover from, and only empties it.
    override fun shouldReleaseCodecInsteadOfFlushing() =
        replaced || super.shouldReleaseCodecInsteadOfFlushing()

    override fun onQueueInputBuffer(buffer: DecoderInputBuffer) {
        if (silence.isSilentAfter(buffer.timeUs)) fail()
        super.onQueueInputBuffer(buffer)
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
        // What follows a song that failed waits until the player has heard of it.
        if (failure != null) return false
        // An empty block is no answer.
        if (buffer?.hasRemaining() == true) {
            silence.returned(bufferPresentationTimeUs)?.let { afterUs ->
                decoding?.let { withoutFloat.answered(it, afterUs) }
            }
        }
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
        if (silence.isSilentAtTheEnd()) fail() else super.renderToEndOfStream()
    }

    /**
     * The decoder returned nothing for its song. The player goes to the next song, or it starts
     * this one again when it gets another try. The listener sees nothing of that, so the debug log
     * gets it here.
     */
    private fun fail() {
        val song = decoding
        if (failure != null || song == null) return
        val again = withoutFloat.silent(song, requestedFloat, silence.takenUs)
        val reason = if (again) {
            SilentDecoderException("The decoder returned no float samples")
        } else {
            SilentDecoderException()
        }
        if (again) {
            replaced = true
            onCodecError(reason)
        }
        failure = ExoPlaybackException.createForRenderer(
            reason,
            name,
            index,
            null,
            C.FORMAT_HANDLED,
            decodingId,
            again,
            PlaybackException.ERROR_CODE_DECODING_FAILED
        )
    }

    /**
     * The player calls this again and again while it is ready, also when it has no audio to hand
     * over. The errors are the ones that the player library reports for a buffer.
     */
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        super.render(positionUs, elapsedRealtimeUs)
        try {
            failure?.let { if (output.playOut()) throw it }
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
