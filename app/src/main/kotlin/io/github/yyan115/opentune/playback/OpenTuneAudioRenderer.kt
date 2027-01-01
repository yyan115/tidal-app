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
import androidx.media3.exoplayer.Renderer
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
 * A decoder that returns nothing for a song, or for a long part of it from a place on, ends the
 * song with an error, see [SilentDecoder]. A decoder that was asked for float samples may have none
 * for the song, so the song is tried once with 16 bits before that. When it is heard then, the
 * phone plays with 16 bits until the app ends.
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

    /** The song that was heard with float samples last. The decoder has them for this one. */
    private var heardInFloat: Any? = null

    /** Where the stream of [decoding] begins in the time of the renderer. */
    private var decodingOffsetUs = 0L

    /** The second try that the player starts when it hears of [unreadable], if there is one. */
    private var nextTry: SecondTry? = null

    /** The song that is tried with 16 bits, because its float decoder returned nothing. */
    private var secondTry: SecondTry? = null

    /** The song for which the decoder in use was made without float samples, for a second try. */
    private var madeForSecondTry: Any? = null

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
        madeForSecondTry = secondTry?.song?.takeIf { it == reading?.periodUid }
        if (!(needed && policy().floatAllowed && madeForSecondTry == null)) {
            mediaFormat.removeKey(MediaFormat.KEY_PCM_ENCODING)
        }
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
        output.expectSecondTry(mediaFormat != null && madeForSecondTry != null)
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
        // A reset after the player worked on with the second try is a seek of the listener.
        secondTry?.let { if (it.underway) it.arrived = true }
        silence.started()
        unreadable = null
        super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame)
    }

    override fun onQueueInputBuffer(buffer: DecoderInputBuffer) {
        if (decoding != reading) silence.anotherSong()
        decoding = reading
        silence.movedAtMs = clock.elapsedRealtime()
        decodingOffsetUs = streamOffsetUs
        // A second try is judged from where the first one was, also when the recovery of the player
        // gave its decoder more of the song before that.
        val from = onTheWay(decoding)?.let { streamOffsetUs + it.judgeFromUs }
        silence.got(maxOf(buffer.timeUs, from ?: buffer.timeUs), clock.elapsedRealtime())
        super.onQueueInputBuffer(buffer)
    }

    // A decoder of a second try is for its song alone. The next one is asked for float samples.
    override fun canReuseCodec(
        codecInfo: MediaCodecInfo,
        oldFormat: Format,
        newFormat: Format,
        isAdaptiveFormatChange: Boolean
    ): DecoderReuseEvaluation {
        if (madeForSecondTry != null && madeForSecondTry != reading?.periodUid) {
            return DecoderReuseEvaluation(
                codecInfo.name,
                oldFormat,
                newFormat,
                DecoderReuseEvaluation.REUSE_RESULT_NO,
                DecoderReuseEvaluation.DISCARD_REASON_WORKAROUND
            )
        }
        return super.canReuseCodec(codecInfo, oldFormat, newFormat, isAdaptiveFormatChange)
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
        // A song that is silent for ten seconds is found by an answer for its later audio as well,
        // when all of it went to the decoder before the player asked for the first answer.
        if (codec != null && silence.isSilentUpTo(bufferPresentationTimeUs)) cannotRead()
        // The song after one that cannot be read waits until the player has heard of that.
        if (unreadable != null) return false
        val placeUs = bufferPresentationTimeUs - outputStreamOffsetUs
        val tried = secondTry?.takeIf { codec != null && it.song == decoding?.periodUid }
        var skipped = isDecodeOnlyBuffer
        // The recovery of the player can take it to another place of the song of a second try, of
        // which nothing before the place where it was to be heard is heard.
        if (tried != null && !tried.arrived) {
            skipped = placeUs < tried.playFromUs
            tried.arrived = !skipped && !isDecodeOnlyBuffer
        }
        // An empty block is no answer, and neither is one from before the place of the first try.
        if (buffer?.hasRemaining() == true &&
            (tried == null || tried.arrived || placeUs >= tried.judgeFromUs)
        ) {
            returned(placeUs, tried, bufferPresentationTimeUs)
        }
        val taken = super.processOutputBuffer(
            positionUs,
            elapsedRealtimeUs,
            codec,
            buffer,
            bufferIndex,
            bufferFlags,
            sampleCount,
            bufferPresentationTimeUs,
            skipped,
            isLastBuffer,
            format
        )
        silence.waits = !taken
        return taken
    }

    /** The second try of the song [id], until it is at its place or the listener seeks. */
    private fun onTheWay(id: MediaSource.MediaPeriodId?) =
        secondTry?.takeIf { !it.arrived && it.song == id?.periodUid }

    override fun renderToEndOfStream() {
        judge()
        if (unreadable == null) super.renderToEndOfStream()
    }

    // A song that cannot be read is not over before the player has heard of it.
    override fun isEnded() = unreadable == null && super.isEnded()

    private fun judge() {
        if (silence.isSilentAtTheEnd()) cannotRead()
    }

    /**
     * The decoder returned audio of the song [decoding], at [placeUs] in it and at [atUs] of the
     * renderer.
     */
    private fun returned(placeUs: Long, tried: SecondTry?, atUs: Long) {
        silence.movedAtMs = clock.elapsedRealtime()
        val first = silence.returned(atUs)
        if (requestedFloat) {
            if (first) heardInFloat = decoding?.periodUid
            return
        }
        // The song is heard with 16 bits where the decoder returned no float samples, so it has
        // none for such a song.
        if (tried == null || placeUs < tried.judgeFromUs) return
        // A decoder that missed the first block of the first try says nothing about float samples.
        if (silence.from - decodingOffsetUs > tried.judgeFromUs) return
        // The mark is made once, and the decoder serves the songs after this one then.
        if (!policy().floatAllowed) return
        madeForSecondTry = null
        val reason = SilentDecoderException("The decoder returned no float samples")
        policy().blockForThisRun(reason.message.orEmpty())
        onCodecError(reason)
    }

    /** The decoder returned nothing for its song. */
    private fun cannotRead() {
        if (unreadable != null) return
        val song = decoding?.periodUid
        // The message ends a second try.
        if (!requestedFloat && song == secondTry?.song) secondTry = null
        nextTry = if (requestedFloat && song != null && song != heardInFloat) {
            SecondTry(
                song,
                lastResetPositionUs - decodingOffsetUs,
                silence.from - decodingOffsetUs
            )
        } else {
            null
        }
        unreadable = ExoPlaybackException.createForRenderer(
            SilentDecoderException(),
            name,
            index,
            null,
            C.FORMAT_HANDLED,
            decoding,
            // The player starts a song again after an error that it can recover from.
            nextTry != null,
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
        if (error.mediaPeriodId == reading || positionUs < readingFromUs) {
            nextTry?.let {
                secondTry = it
                // The player would keep the decoder for float samples.
                if (codec != null) releaseCodec()
            }
            throw error
        }
        // The player is past the song, and would take the error for one of the song it is at.
        unreadable = null
    }

    /**
     * The player calls this again and again while it is ready, also when it has no audio to hand
     * over. The errors are the ones that the player library reports for a buffer.
     */
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        silence.newRound()
        secondTry?.underway = true
        super.render(positionUs, elapsedRealtimeUs)
        // The answers of this round are taken, so a silent decoder shows itself now.
        val nowMs = clock.elapsedRealtime()
        if (codec != null && (silence.isSilent(nowMs) || silence.hasStopped(nowMs))) cannotRead()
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

    /**
     * A [song] that is tried with 16 bits. It was to be heard from [playFromUs], and the float
     * decoder got its audio from [judgeFromUs], both as places in the song. The renderer gives
     * the song new times when the player recovers.
     */
    private class SecondTry(val song: Any, val playFromUs: Long, val judgeFromUs: Long) {
        /** Whether the player has worked on since the recovery. */
        var underway = false

        /** Whether the player is at the place of the song again, or the listener chose another. */
        var arrived = false
    }

    private companion object {
        const val SONGS_KEPT = 8
    }
}
