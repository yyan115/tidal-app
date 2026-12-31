package io.github.yyan115.opentune.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.SavedQueue
import io.github.yyan115.opentune.data.Fault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Brings back the queue of the last session into an empty player, so that playback that starts
 * without a screen has it: Bluetooth, a car and the resume control of Android ask through Media3,
 * the button of a headset and the widget through [SessionPlayer], and the screen asks when the app
 * starts. [SavedQueue] reads the queue that the service wrote.
 */
@UnstableApi
class QueueResumption(
    private val app: OpenTuneApp,
    private val player: Player,
    private val scope: CoroutineScope,
    private val shuffled: ShuffledQueue? = null
) {
    private val files = SavedQueueFiles(app)

    private class Saved(val queue: SavedQueue.Restored, val items: List<MediaItem>)

    /**
     * Answers [MediaSession.Callback.onPlaybackResumption]: the whole queue with the modes set to
     * play it, or the one item that plays when Android only asks what it will be.
     */
    fun resume(forPlayback: Boolean): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val answer = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        scope.launch {
            val saved = read()
            if (saved == null) {
                answer.setException(NoSuchElementException("no saved queue"))
                return@launch
            }
            if (!forPlayback) {
                answer.set(
                    MediaSession.MediaItemsWithStartPosition(
                        listOf(saved.items[saved.queue.index]),
                        0,
                        saved.queue.positionMs
                    )
                )
                return@launch
            }
            // The saved queue is in the order it was shuffled to, so shuffle is set before the
            // tracks and does not shuffle them again.
            player.shuffleModeEnabled = saved.queue.shuffle
            player.repeatMode = saved.queue.repeat
            // Media3 gives the songs to the player through the session, which hands the order on.
            shuffled?.comes(saved.items.first(), beforeShuffle(saved.queue, saved.items))
            answer.set(
                MediaSession.MediaItemsWithStartPosition(
                    saved.items,
                    saved.queue.index,
                    saved.queue.positionMs
                )
            )
        }.invokeOnCompletion { cause -> cause?.let(answer::setException) }
        return answer
    }

    /**
     * Puts the saved queue into a player that holds none, without playing. The answer says in
     * [PlaybackCommands.RESULT_RESTORED] whether the queue came back.
     */
    fun restoreIfEmpty(): ListenableFuture<SessionResult> {
        val answer = SettableFuture.create<SessionResult>()
        scope.launch {
            answer.set(restored(restore()))
        }.invokeOnCompletion { cause -> cause?.let(answer::setException) }
        return answer
    }

    /** Does what [restoreIfEmpty] does, and answers whether the queue came back. */
    suspend fun restore(): Boolean {
        val saved = if (player.mediaItemCount > 0) null else read()
        // The player can be given a queue while the saved one is read.
        if (saved == null || player.mediaItemCount > 0) return false
        player.restore(saved.queue, saved.items)
        shuffled?.comes(saved.items.first(), beforeShuffle(saved.queue, saved.items))
        shuffled?.queueSet(saved.items)
        return true
    }

    private fun restored(restored: Boolean) = SessionResult(
        SessionResult.RESULT_SUCCESS,
        Bundle().apply { putBoolean(PlaybackCommands.RESULT_RESTORED, restored) }
    )

    /**
     * The saved queue, or null when there is none. A sign-out changes it, so one that runs comes to
     * its end first, and a queue that was read when an account went is read again.
     */
    private suspend fun read(): Saved? {
        app.account.settled()
        val gone = app.account.gone
        val saved = stored()
        return if (gone == app.account.gone) saved else read()
    }

    /** The saved queue with an item for each track, built off the main thread. */
    private suspend fun stored(): Saved? = withContext(Dispatchers.Default) {
        val read = SavedQueue.read(files.values()) { text ->
            app.debugLog.readOrNull(Fault.QUEUE_UNREADABLE, "saved queue") {
                JsonCodec.decodeTracks(text)
            }
        } ?: return@withContext null
        // Version 0.8.5 saved a queue that had played to its end at the end of its last song,
        // where the first press of play makes no sound. This version saves the start of it.
        val queue =
            if (files.fromAnEarlierVersion && read.atItsEnd) read.copy(positionMs = 0) else read
        Saved(
            queue,
            queue.tracks.mapIndexed { place, track ->
                app.sources.unresolved(track, queue.manual[place], queue.similar[place])
            }
        )
    }
}
