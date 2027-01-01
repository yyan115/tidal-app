package io.github.yyan115.opentune.playback

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import io.github.yyan115.opentune.core.RetryBackoff
import io.github.yyan115.opentune.core.SongTries
import io.github.yyan115.opentune.data.ServerWaits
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
 * A player that stopped on an error holds no audio focus and hears nothing of other apps. A song
 * that waits for its server stays paused when another app plays media, which [othersPlay] says,
 * so that no later try and no network that returns takes the sound from it.
 *
 * A player that stopped on an error lets the phone sleep. So [lock] is held from the failure until
 * the next try has begun, and only while a try is planned for a player that wants to play. A
 * connection that comes and goes starts the tries again each time. After [AWAKE_LIMIT_MS] without a
 * sound the tries go on, and the phone may sleep between them.
 *
 * The object is used on the main thread. [log] takes the lines of the debug log. [videoPlays] says
 * whether a music video plays now, and [onDevice] whether the audio of a song is on the device.
 * [othersPlay] says whether another app, or a video of this one, plays media now.
 * [asked] knows when a server can be asked again. [now] is a clock that goes on while the phone
 * sleeps, [wait] lets time pass while it is awake, and [random] gives each wait its random part.
 * Tests replace all three.
 */
@UnstableApi
class PlaybackRecovery(
    private val player: Player,
    private val scope: CoroutineScope,
    lock: AwakeLock,
    private val log: (String) -> Unit,
    private val videoPlays: () -> Boolean,
    private val onDevice: (MediaItem) -> Boolean,
    private val asked: ServerWaits,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val wait: suspend (ms: Long) -> Unit = { delay(it) },
    random: Random = Random.Default,
    private val othersPlay: () -> Boolean = { false },
    private val othersSpeak: () -> Boolean = { false }
) : AnalyticsListener {
    private val awake = LimitedLock(lock, AWAKE_LIMIT_MS, now)
    private val backoff = RetryBackoff(random = random)
    private val tries = SongTries()
    private var retry: Job? = null

    /** When the try of [retry] begins, by [now]. */
    private var due = 0L

    /** The listener stopped the player, and nothing was loaded since. */
    private var silent = false
    private var skipped = 0

    /**
     * Whether the song that stopped last is tried again because the phone failed. A song that
     * waits for its server is not, as the screen tells the listener of that wait.
     */
    var triesSongAgain = false
        private set

    private fun kindOf(error: PlaybackException) =
        PlaybackFailures.kind(error, player.currentMediaItem?.let(onDevice) == true)

    /** Goes on after [error]. [decided] hears first whether the same song plays again. */
    fun failed(error: PlaybackException, decided: (again: Boolean) -> Unit) {
        // A try that still waits was planned for an earlier failure.
        retry?.cancel()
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
        triesSongAgain = again != null
        decided(kind == PlaybackFailures.Kind.PASSING || again != null)
        when {
            kind == PlaybackFailures.Kind.PASSING ->
                scheduleRetry(backoff.next(asked.left(error)))

            again == null -> skip()

            again == 0L -> playAgain()

            else -> scheduleRetry(again)
        }
    }

    /**
     * The connection is back, so a song that waits for it plays at once. One that the listener
     * stopped stays silent. A server that asked for a wait is as busy as before, so the song plays
     * when that wait is over.
     */
    fun connected() {
        val error = player.playerError ?: return
        if (silent || kindOf(error) != PlaybackFailures.Kind.PASSING) return
        giveWayToOthers()
        if (othersSpeak()) {
            retry?.cancel()
            backoff.reset()
            return scheduleRetry(0)
        }
        if (asked.left(error) != null) {
            if (retry?.isActive == true) return
            backoff.reset()
            return scheduleRetry(backoff.next(asked.left(error)))
        }
        Log.i("OpenTune", "Network is back, preparing the player again")
        log("network back: retrying song")
        backoff.reset()
        tryNow()
    }

    /**
     * The listener stopped the player, so the song that waits for its next try stays silent until
     * the player loads a song again. The player keeps its error after a stop and its wish to play
     * as well, which the pause takes back. An output that is opened again would start the song.
     */
    fun stopped() {
        silent = true
        retry?.cancel()
        player.pause()
    }

    /** Another app, or a video, began or ended to play media. */
    fun otherSoundChanged() = giveWayToOthers()

    /**
     * Takes back the wish to play when another app plays while the song waits for its server. A
     * failure of the phone is tried again within seconds, which is not waiting for a server.
     */
    private fun giveWayToOthers() {
        val error = player.playerError ?: return
        if (!player.playWhenReady || kindOf(error) != PlaybackFailures.Kind.PASSING) return
        if (!othersPlay()) return
        log("another app plays: paused")
        player.pause()
    }

    /** The service ends, and nothing plays after it. */
    fun end() {
        retry?.cancel()
        awake.release()
    }

    private fun tryNow() {
        giveWay()
        begin()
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
        awake.renew()
        tries.reset()
    }

    override fun onMediaItemTransition(
        eventTime: AnalyticsListener.EventTime,
        mediaItem: MediaItem?,
        reason: Int
    ) {
        backoff.reset()
        tries.reset()
        when {
            // The queue was emptied, so there is nothing left to try.
            mediaItem == null -> retry?.cancel()

            // The listener went to another song of a player that stopped on an error and still
            // wants to play. It does not wait for the try of the song before, and there may be none
            // left.
            player.playerError != null && player.playWhenReady &&
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> tryNow()
        }
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        if (state != Player.STATE_IDLE) silent = false
        if (state == Player.STATE_READY) {
            retry?.cancel()
            backoff.reset()
        }
        stayAwake()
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
        awake.renew()
    }

    // The listener asked to play, so a failure after this starts with the shortest wait.
    override fun onPlayWhenReadyChanged(
        eventTime: AnalyticsListener.EventTime,
        playWhenReady: Boolean,
        reason: Int
    ) {
        if (playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
            backoff.reset()
            awake.renew()
        }
        stayAwake()
    }

    /** Whether a try is planned, and the player still wants to play. */
    private fun waits() =
        retry?.isActive == true && player.playerError != null && player.playWhenReady

    /**
     * Holds the lock while a try is planned and gives it back otherwise. It is called at every
     * change that can plan a try or end the need for one.
     */
    private fun stayAwake() = when {
        waits() -> awake.hold(due - now() + SPARE_MS)
        player.playWhenReady && player.playbackState == Player.STATE_BUFFERING -> awake.handOver()
        else -> awake.release()
    }

    /** Tells the player to load the song. The phone stays awake until the player sees to it. */
    private fun begin() {
        if (player.playWhenReady) awake.hold(AwakeLock.HANDOVER_MS)
        player.prepare()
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
        begin()
    }

    private fun playAgain() {
        retries++
        begin()
    }

    /**
     * Waits until [due]. The time of [wait] stands still while the phone sleeps, so it is asked for
     * short parts. A phone that slept in spite of the lock then goes on in the first part after it
     * wakes, and not after the rest of the whole wait. A video that starts meanwhile takes the
     * sound.
     */
    private suspend fun waitUntilDue() {
        while (now() < due) {
            wait(minOf(STEP_MS, due - now()))
            if (waits()) giveWay()
        }
    }

    /** A short prompt of another app ends before the song that waits is tried again. */
    private suspend fun letOthersFinish() {
        val end = now() + OtherSounds.SHORT_SPEECH_MS
        while (now() < end && player.playerError != null && player.playWhenReady && othersSpeak()) {
            due = now() + STEP_MS
            stayAwake()
            wait(STEP_MS)
        }
    }

    /**
     * Prepares the player again after [ms], or stops trying when it is null. The waits start again
     * when playback resumes, the track changes, the connection returns or the listener presses
     * play.
     */
    private fun scheduleRetry(ms: Long?) {
        if (ms == null) {
            Log.i("OpenTune", "Retry stopped: every try is used")
            log("retries used up")
            return
        }
        log("retry in ${ms / 1000} s")
        due = now() + ms
        val planned = scope.launch {
            waitUntilDue()
            letOthersFinish()
            giveWayToOthers()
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
        retry = planned
        planned.invokeOnCompletion { stayAwake() }
        stayAwake()
    }

    companion object {
        const val MAX_SKIPPED = 5

        /** How long the phone is kept awake at the most before a song sounds. */
        const val AWAKE_LIMIT_MS = 600_000L

        /**
         * How much longer than its wait the lock can be held. The main thread can be busy when the
         * wait is over.
         */
        private const val SPARE_MS = 10_000L

        /** The longest part of a wait, and so the time that a phone needs after its sleep. */
        private const val STEP_MS = 250L

        /** How often a player was prepared again after a failure, for tests and reports. */
        @Volatile var retries = 0
            private set
    }
}
