package io.github.yyan115.opentune.playback

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The player as the session gives it to everything that controls it: a headset, a car, the widget,
 * a watch, the media controls of Android and the screen of the app. One press of play is enough,
 * also when no screen is open and Android has just started the process for the press.
 *
 * A player without a queue brings the saved one back with [restoreQueue]. Media3 does so for the
 * play request of a controller, but not for the button of play and pause of a headset, which it
 * hands to the player as it is.
 *
 * [beforePlaying] moves the service to the foreground before the player is told to play. Android
 * 15 and later give the audio focus only to an app that shows a screen or runs in the foreground,
 * and Android 17 plays no sound of any other app. The player asks for the focus as soon as it is
 * told to play. Media3 moves the service to the foreground after that, when its notification is
 * ready, and the player had been refused the focus and had paused by then.
 *
 * [nothingToPlay] is called for a press that finds no queue in the player and none saved, and for
 * one that a pause took back before the queue was read.
 *
 * [stopped] is called after a stop. A player that waits for its next try after a failure is idle
 * already, so it reports no change then.
 *
 * [shuffleModeSet] is called when the call that switched shuffle has returned, and with it the
 * calls of the listeners of the player, see [ShuffledQueue.finishSwitch].
 *
 * [queueSet] is called with the songs of each new queue, see [ShuffledQueue.queueSet].
 */
@UnstableApi
class SessionPlayer(
    player: Player,
    private val scope: CoroutineScope,
    private val restoreQueue: suspend () -> Unit,
    private val beforePlaying: (MediaItem) -> Unit,
    private val nothingToPlay: () -> Unit,
    private val stopped: () -> Unit,
    private val shuffleModeSet: () -> Unit = {},
    private val queueSet: (List<MediaItem>) -> Unit = {}
) : ForwardingPlayer(player) {
    private var restoring: Job? = null

    override fun play() {
        if (mediaItemCount > 0) {
            startPlaying()
            return
        }
        // A second press while the queue is read asks for the same thing.
        if (restoring?.isActive == true) return
        restoring = scope.launch {
            restoreQueue()
            if (mediaItemCount == 0) {
                nothingToPlay()
                return@launch
            }
            if (playbackState == Player.STATE_IDLE) prepare()
            startPlaying()
        }
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) = when {
        !playWhenReady -> pause()
        mediaItemCount > 0 -> startPlaying()
        else -> super.setPlayWhenReady(true)
    }

    /**
     * Called before Media3 reads the button of play and pause, as the widget and the player
     * notification of older versions of Android send it. Media3 takes the button for a pause while
     * the player wants to play. A player that reached the end of its queue, stopped after a
     * failure or was emptied still wants to, and nothing is heard then. So the wish is taken back,
     * and the press plays.
     *
     * The widget starts the service with the promise that it moves to the foreground. A press that
     * pauses keeps the promise as well.
     */
    fun beforePlayPauseButton() {
        if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
            super.pause()
        } else if (playWhenReady) {
            currentMediaItem?.let(beforePlaying)
        }
    }

    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
        super.setShuffleModeEnabled(shuffleModeEnabled)
        shuffleModeSet()
    }

    override fun setMediaItem(mediaItem: MediaItem) {
        super.setMediaItem(mediaItem)
        queueSet(listOf(mediaItem))
    }

    override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) {
        super.setMediaItem(mediaItem, startPositionMs)
        queueSet(listOf(mediaItem))
    }

    override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) {
        super.setMediaItem(mediaItem, resetPosition)
        queueSet(listOf(mediaItem))
    }

    override fun setMediaItems(mediaItems: List<MediaItem>) {
        super.setMediaItems(mediaItems)
        queueSet(mediaItems)
    }

    override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) {
        super.setMediaItems(mediaItems, resetPosition)
        queueSet(mediaItems)
    }

    override fun setMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long
    ) {
        super.setMediaItems(mediaItems, startIndex, startPositionMs)
        queueSet(mediaItems)
    }

    /** A press of pause while the queue is read counts, and the queue then does not play. */
    override fun pause() {
        stopRestoring()
        super.pause()
    }

    override fun stop() {
        stopRestoring()
        super.stop()
        stopped()
    }

    private fun stopRestoring() {
        if (restoring?.isActive != true) return
        restoring?.cancel()
        nothingToPlay()
    }

    private fun startPlaying() {
        // A player that is not prepared asks for no focus, and it tells Media3 of no change that
        // would take the service out of the foreground again.
        if (playbackState != Player.STATE_IDLE) currentMediaItem?.let(beforePlaying)
        super.play()
    }
}
