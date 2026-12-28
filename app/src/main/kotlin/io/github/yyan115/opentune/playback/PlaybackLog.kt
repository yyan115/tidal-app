package io.github.yyan115.opentune.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DebugLog.Category.AUDIO
import io.github.yyan115.opentune.data.DebugLog.Category.PLAYER
import io.github.yyan115.opentune.data.DebugLog.Category.QUEUE
import io.github.yyan115.opentune.data.Fault
import java.io.IOException
import java.util.Locale

/** Writes what the player does into the debug log, with the reason where the player gives one. */
@UnstableApi
class PlaybackLog(private val log: DebugLog, private val songOf: (MediaItem) -> DebugLog.Song) :
    AnalyticsListener {
    private var queued = 0
    private var queueChanged = false
    private var playing = false

    /** Whether the log says that sound starts, and not yet that it stops. */
    private var sounds = false

    /** The song of [eventTime]. The player reads ahead, so it can be the one after what plays. */
    private fun song(eventTime: AnalyticsListener.EventTime) =
        song(eventTime.timeline, eventTime.windowIndex)

    private fun song(timeline: Timeline, index: Int): DebugLog.Song? {
        if (timeline.isEmpty || index >= timeline.windowCount) return null
        return songOf(timeline.getWindow(index, Timeline.Window()).mediaItem)
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        log.add(
            PLAYER,
            when (state) {
                Player.STATE_BUFFERING -> "buffering: ${seconds(
                    eventTime.totalBufferedDurationMs
                )} buffered"

                Player.STATE_READY -> "ready: ${seconds(
                    eventTime.totalBufferedDurationMs
                )} buffered"

                Player.STATE_ENDED -> "queue ended"

                else -> "idle"
            }
        )
    }

    override fun onPlayWhenReadyChanged(
        eventTime: AnalyticsListener.EventTime,
        playWhenReady: Boolean,
        reason: Int
    ) {
        val why = when (reason) {
            Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "user request"

            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS ->
                "audio focus lost to another app"

            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "headphones disconnected"

            Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "remote request"

            Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "end of song, sleep timer"

            Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG -> "suppressed too long"

            else -> "reason $reason"
        }
        log.add(PLAYER, "${if (playWhenReady) "play" else "pause"}: $why")
    }

    override fun onPlaybackSuppressionReasonChanged(
        eventTime: AnalyticsListener.EventTime,
        playbackSuppressionReason: Int
    ) {
        log.add(
            PLAYER,
            when (playbackSuppressionReason) {
                Player.PLAYBACK_SUPPRESSION_REASON_NONE -> "suppression ended"

                Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS ->
                    "suppressed: short sound of another app"

                Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT ->
                    "suppressed: unsuitable output"

                else -> "suppressed: reason $playbackSuppressionReason"
            }
        )
    }

    /**
     * The player counts as playing before an output plays, also while the library tries an output
     * again that was refused. So this says when sound stops, and the output says when it starts.
     */
    override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) {
        playing = isPlaying
        if (!isPlaying && sounds) sound(eventTime, starts = false)
    }

    /** The output plays. The library says so again after each seek. */
    override fun onAudioPositionAdvancing(
        eventTime: AnalyticsListener.EventTime,
        playoutStartSystemTimeMs: Long
    ) {
        if (playing && !sounds) sound(eventTime, starts = true)
    }

    private fun sound(eventTime: AnalyticsListener.EventTime, starts: Boolean) {
        sounds = starts
        log.add(
            PLAYER,
            "sound ${if (starts) "starts" else "stops"} at ${time(
                eventTime.currentPlaybackPositionMs
            )}",
            song(eventTime.currentTimeline, eventTime.currentWindowIndex)
        )
    }

    override fun onMediaItemTransition(
        eventTime: AnalyticsListener.EventTime,
        mediaItem: MediaItem?,
        reason: Int
    ) {
        if (mediaItem == null) return
        val why = when (reason) {
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> "previous song ended"
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> "selected or skipped to"
            Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> "repeat"
            else -> "queue changed"
        }
        log.add(PLAYER, "now playing: $why", songOf(mediaItem))
    }

    override fun onPositionDiscontinuity(
        eventTime: AnalyticsListener.EventTime,
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int
    ) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK &&
            oldPosition.mediaItemIndex == newPosition.mediaItemIndex
        ) {
            log.add(
                PLAYER,
                "seek from ${time(oldPosition.positionMs)} to ${time(newPosition.positionMs)}"
            )
        }
    }

    override fun onRepeatModeChanged(eventTime: AnalyticsListener.EventTime, repeatMode: Int) {
        log.add(
            QUEUE,
            "repeat ${when (repeatMode) {
                Player.REPEAT_MODE_ONE -> "one"
                Player.REPEAT_MODE_ALL -> "all"
                else -> "off"
            }}"
        )
    }

    override fun onShuffleModeChanged(
        eventTime: AnalyticsListener.EventTime,
        shuffleModeEnabled: Boolean
    ) {
        log.add(QUEUE, "shuffle ${if (shuffleModeEnabled) "on" else "off"}")
    }

    override fun onTimelineChanged(eventTime: AnalyticsListener.EventTime, reason: Int) {
        if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) queueChanged = true
    }

    // A long queue is changed in steps. The number is written when all of them are made.
    override fun onEvents(player: Player, events: AnalyticsListener.Events) {
        if (!queueChanged) return
        queueChanged = false
        val count = player.mediaItemCount
        if (count == queued) return
        queued = count
        log.add(QUEUE, "queue: $count ${if (count == 1) "song" else "songs"}")
    }

    override fun onAudioDecoderInitialized(
        eventTime: AnalyticsListener.EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long
    ) {
        log.add(AUDIO, "decoder: $decoderName", song(eventTime))
    }

    override fun onAudioInputFormatChanged(
        eventTime: AnalyticsListener.EventTime,
        format: Format,
        decoderReuseEvaluation: DecoderReuseEvaluation?
    ) {
        val rate = SourceDepth.sampleRate(
            format.sampleMimeType,
            format.sampleRate,
            format.initializationData
        )
        val bits = SourceDepth.bits(
            format.sampleMimeType,
            format.pcmEncoding,
            format.initializationData
        )
        log.add(
            AUDIO,
            "input format: " + listOfNotNull(
                format.sampleMimeType,
                bits?.let { "$it-bit" },
                rate?.let { "$it Hz" },
                format.channelCount.takeIf { it != Format.NO_VALUE }?.let { "$it channels" },
                format.bitrate.takeIf { it != Format.NO_VALUE }?.let { "${it / 1000} kbps" },
                format.containerMimeType?.let { "in $it" }
            ).joinToString(", "),
            song(eventTime)
        )
    }

    override fun onAudioUnderrun(
        eventTime: AnalyticsListener.EventTime,
        bufferSize: Int,
        bufferSizeMs: Long,
        elapsedSinceLastFeedMs: Long
    ) {
        log.add(
            AUDIO,
            "underrun: buffer $bufferSizeMs ms, last write $elapsedSinceLastFeedMs ms before",
            song(eventTime)
        )
    }

    override fun onAudioSinkError(
        eventTime: AnalyticsListener.EventTime,
        audioSinkError: Exception
    ) = log.fault(Fault.OUTPUT_ERROR, null, audioSinkError, song(eventTime))

    override fun onAudioCodecError(
        eventTime: AnalyticsListener.EventTime,
        audioCodecError: Exception
    ) = log.fault(Fault.DECODER_ERROR, null, audioCodecError, song(eventTime))

    override fun onLoadError(
        eventTime: AnalyticsListener.EventTime,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData,
        error: IOException,
        wasCanceled: Boolean
    ) {
        if (!wasCanceled) {
            log.fault(
                Fault.LOAD_FAILED,
                "from ${loadEventInfo.uri.host ?: "the device"}: " +
                    "${error.javaClass.simpleName}${error.message?.let { " ($it)" }.orEmpty()}",
                song = song(eventTime)
            )
        }
    }

    private fun seconds(ms: Long) = String.format(Locale.ROOT, "%.1f s", ms / 1000.0)

    companion object {
        /** A position in a song as the log writes it, such as 1:28.4. */
        fun time(ms: Long) = if (ms == C.TIME_UNSET) {
            "?"
        } else {
            String.format(Locale.ROOT, "%d:%04.1f", ms / 60_000, ms % 60_000 / 1000.0)
        }

        /** The words for a command of a controller, or null for one that only reads. */
        fun command(command: Int): String? = when (command) {
            Player.COMMAND_PLAY_PAUSE -> "play or pause"

            Player.COMMAND_PREPARE -> "prepare"

            Player.COMMAND_STOP -> "stop"

            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> "next"

            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM ->
                "previous"

            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM -> "seek"

            Player.COMMAND_SEEK_BACK -> "back a step"

            Player.COMMAND_SEEK_FORWARD -> "forward a step"

            Player.COMMAND_SEEK_TO_MEDIA_ITEM -> "go to a song"

            Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS -> "change the queue"

            Player.COMMAND_SET_SHUFFLE_MODE -> "shuffle"

            Player.COMMAND_SET_REPEAT_MODE -> "repeat"

            else -> null
        }

        /**
         * Whether a command of a controller chooses what plays: play, a new queue, a song of the
         * queue, the next or the previous song.
         */
        fun choosesWhatPlays(command: Int): Boolean = command in setOf(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE,
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_MEDIA_ITEM, Player.COMMAND_SET_MEDIA_ITEM,
            Player.COMMAND_CHANGE_MEDIA_ITEMS
        )
    }
}
