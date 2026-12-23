package io.github.yyan115.opentune.playback

import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import io.github.yyan115.opentune.core.RetryBackoff
import io.github.yyan115.opentune.core.SongTries
import io.github.yyan115.opentune.data.serverWait
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * How playback goes on after an error stopped the player. [PlaybackFailures] says what the error
 * tells about the song.
 *
 * - A failure that passes by, such as a lost connection: the song plays again after a wait, and
 *   each failure in a row waits longer (see [RetryBackoff]). A server that is busy can name the
 *   wait itself.
 * - A failure of the phone: the song plays again from where it was, at once and then after a short
 *   wait (see [SongTries]). Android runs its decoders and its sound output in services of their
 *   own and starts a service again that has ended, and it takes the decoder of a paused app away
 *   when another app needs one. The song that starts in that moment fails, and nothing is wrong
 *   with it.
 * - A failure of the song, such as a file that is gone or that holds nothing that can be played:
 *   the song is skipped at once, so that the queue goes on with the next one. A song that the phone
 *   cannot play at any try is skipped as well.
 *
 * After [MAX_SKIPPED] songs in a row the player stops, so that a queue in which nothing plays, for
 * example after the account signed out, does not run through.
 *
 * The object is used on the main thread. [log] takes the lines of the debug log. [videoPlays] says
 * whether a music video plays now, and [onDevice] whether the audio of a song is on the device.
 * [wait] lets time pass, and [random] gives each wait its random part, which tests replace.
 */
@UnstableApi
class PlaybackRecovery(
    private val player: Player,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit,
    private val videoPlays: () -> Boolean,
    private val onDevice: (MediaItem) -> Boolean,
    private val wait: suspend (ms: Long) -> Unit = { delay(it) },
    random: Random = Random.Default
) : AnalyticsListener {
    private val backoff = RetryBackoff(random = random)
    private val tries = SongTries()
    private var retry: Job? = null
    private var skipped = 0

    private fun kindOf(error: PlaybackException) =
        PlaybackFailures.kind(error, player.currentMediaItem?.let(onDevice) == true)

    /** Goes on after [error]. [decided] hears first whether the same song plays again. */
    fun failed(error: PlaybackException, decided: (again: Boolean) -> Unit) {
        val kind = kindOf(error)
        val again = if (kind == PlaybackFailures.Kind.PASSING) {
            null
        } else {
            tries.next(
                player.currentMediaItem?.mediaId.orEmpty(),
                player.currentPosition,
                kind.tries
            )
        }
        decided(kind == PlaybackFailures.Kind.PASSING || again != null)
        when {
            kind == PlaybackFailures.Kind.PASSING ->
                scheduleRetry(backoff.next(serverWait(error)))

            again == null -> skip()

            again == 0L -> playAgain()

            else -> scheduleRetry(again)
        }
    }

    /**
     * The connection is back, so a song that waits for it plays at once. A server that asked for a
     * wait is as busy as before.
     */
    fun connected() {
        val error = player.playerError ?: return
        if (kindOf(error) != PlaybackFailures.Kind.PASSING) return
        if (serverWait(error) != null) return
        Log.i("OpenTune", "Network is back, preparing the player again")
        log("network back: retrying song")
        backoff.reset()
        giveWay()
        player.prepare()
    }

    /**
     * A player that stopped on an error holds no audio focus, so a video that starts then does not
     * pause it. Another try would take the sound and the USB DAC from the video.
     */
    private fun giveWay() {
        if (videoPlays()) player.pause()
    }

    /**
     * The listener chose what plays. The count of the songs that failed in a row starts again, so
     * that the new queue skips a song that cannot play, as any queue does.
     */
    fun chosen() {
        skipped = 0
        tries.reset()
    }

    override fun onMediaItemTransition(
        eventTime: AnalyticsListener.EventTime,
        mediaItem: MediaItem?,
        reason: Int
    ) {
        backoff.reset()
        tries.reset()
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        if (state != Player.STATE_READY) return
        retry?.cancel()
        backoff.reset()
    }

    /**
     * The output plays the song. The player says that it is ready before that, while the output
     * still checks the first samples of a song of 24 bits, and the output can fail to open after
     * it.
     */
    override fun onAudioPositionAdvancing(
        eventTime: AnalyticsListener.EventTime,
        playoutStartSystemTimeMs: Long
    ) {
        skipped = 0
    }

    // The listener asked to play, so a failure after this starts with the shortest wait.
    override fun onPlayWhenReadyChanged(
        eventTime: AnalyticsListener.EventTime,
        playWhenReady: Boolean,
        reason: Int
    ) {
        if (playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
            backoff.reset()
        }
    }

    private fun skip() {
        if (!player.hasNextMediaItem() || skipped >= MAX_SKIPPED) {
            log(
                if (skipped >= MAX_SKIPPED) {
                    "playback stopped: $skipped songs in a row failed"
                } else {
                    "playback stopped: no next song"
                }
            )
            return
        }
        skipped++
        log("skipping to next song: $skipped skipped in a row")
        Log.i("OpenTune", "Skipping a track that cannot play ($skipped in a row)")
        player.seekToNextMediaItem()
        player.prepare()
    }

    private fun playAgain() {
        retries++
        player.prepare()
    }

    /**
     * Prepares the player again after [ms], or stops trying when it is null. The waits start again
     * when playback resumes, the track changes, the connection returns or the listener presses
     * play.
     */
    private fun scheduleRetry(ms: Long?) {
        retry?.cancel()
        if (ms == null) {
            Log.i("OpenTune", "Retry stopped: every try is used")
            log("retries used up")
            return
        }
        log("retry in ${ms / 1000} s")
        retry = scope.launch {
            wait(ms)
            giveWay()
            if (player.playerError == null || !player.playWhenReady) {
                Log.i(
                    "OpenTune",
                    "Retry stopped: error=${player.playerError != null} " +
                        "playWhenReady=${player.playWhenReady}"
                )
                log(
                    "retry dropped: " +
                        if (player.playerError == null) "song playing again" else "paused"
                )
                return@launch
            }
            Log.i("OpenTune", "Retrying playback after ${ms / 1000} s")
            playAgain()
        }
    }

    companion object {
        const val MAX_SKIPPED = 5

        /** How often a player was prepared again after a failure, for tests and reports. */
        @Volatile var retries = 0
            private set
    }
}
