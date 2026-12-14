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
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.data.DebugLog.Category.AUDIO
import io.github.yyan115.opentune.data.DebugLog.Category.PLAYER
import io.github.yyan115.opentune.data.DebugLog.Category.QUEUE
import java.io.IOException
import java.util.Locale

/** Writes what the player does into the debug log, with the reason where the player gives one. */
@UnstableApi
class PlaybackLog(private val log: DebugLog, private val songOf: (MediaItem) -> DebugLog.Song) : AnalyticsListener {
    private var queued = 0

    private fun song(eventTime: AnalyticsListener.EventTime): DebugLog.Song? {
        val timeline = eventTime.timeline
        if (timeline.isEmpty || eventTime.windowIndex >= timeline.windowCount) return null
        return songOf(timeline.getWindow(eventTime.windowIndex, Timeline.Window()).mediaItem)
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        log.add(PLAYER, when (state) {
            Player.STATE_BUFFERING -> "buffering, ${seconds(eventTime.totalBufferedDurationMs)} loaded"
            Player.STATE_READY -> "ready, ${seconds(eventTime.totalBufferedDurationMs)} loaded"
            Player.STATE_ENDED -> "the queue ended"
            else -> "idle"
        })
    }

    override fun onPlayWhenReadyChanged(eventTime: AnalyticsListener.EventTime, playWhenReady: Boolean, reason: Int) {
        val why = when (reason) {
            Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "asked by a button"
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "another app took the sound"
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "headphones were disconnected"
            Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "asked by a remote device"
            Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "the song ended and the timer stops here"
            Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG -> "held for too long"
            else -> "reason $reason"
        }
        log.add(PLAYER, "${if (playWhenReady) "play" else "pause"}: $why")
    }

    override fun onPlaybackSuppressionReasonChanged(eventTime: AnalyticsListener.EventTime, playbackSuppressionReason: Int) {
        log.add(PLAYER, when (playbackSuppressionReason) {
            Player.PLAYBACK_SUPPRESSION_REASON_NONE -> "no longer held"
            Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS -> "held: another app plays a short sound"
            Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT -> "held: no output that may play"
            else -> "held: reason $playbackSuppressionReason"
        })
    }

    override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) {
        log.add(PLAYER, "${if (isPlaying) "sound starts" else "sound stops"} at ${time(eventTime.currentPlaybackPositionMs)} of ${DebugLog.SONG}", song(eventTime))
    }

    override fun onMediaItemTransition(eventTime: AnalyticsListener.EventTime, mediaItem: MediaItem?, reason: Int) {
        if (mediaItem == null) return
        val why = when (reason) {
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> "the one before ended"
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> "chosen or skipped to"
            Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> "repeated"
            else -> "the queue changed"
        }
        log.add(PLAYER, "now ${DebugLog.SONG}: $why", songOf(mediaItem))
    }

    override fun onPositionDiscontinuity(eventTime: AnalyticsListener.EventTime, oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK && oldPosition.mediaItemIndex == newPosition.mediaItemIndex)
            log.add(PLAYER, "seek from ${time(oldPosition.positionMs)} to ${time(newPosition.positionMs)}")
    }

    override fun onRepeatModeChanged(eventTime: AnalyticsListener.EventTime, repeatMode: Int) {
        log.add(QUEUE, "repeat ${when (repeatMode) { Player.REPEAT_MODE_ONE -> "one song"; Player.REPEAT_MODE_ALL -> "the queue"; else -> "off" }}")
    }

    override fun onShuffleModeChanged(eventTime: AnalyticsListener.EventTime, shuffleModeEnabled: Boolean) {
        log.add(QUEUE, "shuffle ${if (shuffleModeEnabled) "on" else "off"}")
    }

    override fun onTimelineChanged(eventTime: AnalyticsListener.EventTime, reason: Int) {
        val count = eventTime.timeline.windowCount
        if (reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED || count == queued) return
        queued = count
        log.add(QUEUE, "the queue holds $count ${if (count == 1) "song" else "songs"}")
    }

    override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
        log.add(AUDIO, "decoder $decoderName")
    }

    override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
        log.add(AUDIO, listOfNotNull("format ${format.sampleMimeType}", format.sampleRate.takeIf { it != Format.NO_VALUE }?.let { "$it Hz" },
            format.channelCount.takeIf { it != Format.NO_VALUE }?.let { "$it channels" }, format.bitrate.takeIf { it != Format.NO_VALUE }?.let { "${it / 1000} kbps" }).joinToString(", "))
    }

    override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
        log.add(AUDIO, "the output ran dry: buffer $bufferSizeMs ms, last filled $elapsedSinceLastFeedMs ms before")
    }

    override fun onAudioSinkError(eventTime: AnalyticsListener.EventTime, audioSinkError: Exception) = log.fault(Fault.OUTPUT_ERROR, null, audioSinkError, song(eventTime))

    override fun onAudioCodecError(eventTime: AnalyticsListener.EventTime, audioCodecError: Exception) = log.fault(Fault.DECODER_ERROR, null, audioCodecError, song(eventTime))

    override fun onLoadError(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData, error: IOException, wasCanceled: Boolean) {
        if (!wasCanceled) log.add(PLAYER, "loading from ${loadEventInfo.uri.host ?: "the device"} failed: ${error.javaClass.simpleName}")
    }

    private fun seconds(ms: Long) = String.format(Locale.ROOT, "%.1f s", ms / 1000.0)

    companion object {
        /** A position in a song as the log writes it, such as 1:28.4. */
        fun time(ms: Long) = if (ms == C.TIME_UNSET) "?" else String.format(Locale.ROOT, "%d:%04.1f", ms / 60_000, ms % 60_000 / 1000.0)

        /** The words for a command of a controller, or null for one that only reads. */
        fun command(command: Int): String? = when (command) {
            Player.COMMAND_PLAY_PAUSE -> "play or pause"
            Player.COMMAND_PREPARE -> "prepare"
            Player.COMMAND_STOP -> "stop"
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> "next"
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> "previous"
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM -> "seek"
            Player.COMMAND_SEEK_BACK -> "back a step"
            Player.COMMAND_SEEK_FORWARD -> "forward a step"
            Player.COMMAND_SEEK_TO_MEDIA_ITEM -> "go to a song"
            Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS -> "change the queue"
            Player.COMMAND_SET_SHUFFLE_MODE -> "shuffle"
            Player.COMMAND_SET_REPEAT_MODE -> "repeat"
            Player.COMMAND_SET_SPEED_AND_PITCH -> "speed"
            Player.COMMAND_SET_VOLUME -> "volume"
            else -> null
        }
    }
}
