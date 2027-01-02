package io.github.yyan115.opentune.playback

import android.os.Bundle
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.SavedQueue
import io.github.yyan115.opentune.data.Fault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Brings back the queue of the last session into an empty player, so that playback that starts
 * without a screen has it: a press of Play reaches it through [SessionPlayer], also the one of
 * Bluetooth, a car or the resume control of Android, and the screen asks when the app starts.
 * [SavedQueue] reads the queue that the service wrote.
 *
 * The queue is read beside the main thread. Until it is there, everyone who asks for it waits for
 * the same return, and an empty player is not a player without a queue.
 */
@UnstableApi
class QueueResumption(
    private val app: OpenTuneApp,
    private val player: Player,
    private val scope: CoroutineScope,
    private val shuffled: ShuffledQueue? = null
) {
    private val files = SavedQueueFiles(app)

    /** The return of the saved queue that is under way. */
    private var returning: Deferred<Boolean>? = null

    private class Saved(val queue: SavedQueue.Restored, val items: List<MediaItem>)

    /**
     * Answers [MediaSession.Callback.onPlaybackResumption]: the one item that plays when Android
     * only asks what it will be, and nothing when Android asks to play it. Media3 then presses
     * play, and [SessionPlayer.play] brings the queue back for that press, where a pause that comes
     * meanwhile counts.
     */
    fun resume(forPlayback: Boolean): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        if (forPlayback) {
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET)
            )
        }
        val answer = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        scope.launch {
            val saved = read()
            if (saved == null) {
                answer.setException(NoSuchElementException("no saved queue"))
                return@launch
            }
            val last = withItsCover(saved.items[saved.queue.index])
            answer.set(
                MediaSession.MediaItemsWithStartPosition(listOf(last), 0, saved.queue.positionMs)
            )
        }.invokeOnCompletion { cause -> cause?.let(answer::setException) }
        return answer
    }

    /**
     * [item] with the picture of its cover. Android reads no address there that only the app or its
     * network can open.
     */
    private suspend fun withItsCover(item: MediaItem): MediaItem {
        val address = item.mediaMetadata.artworkUri?.toString() ?: return item
        val picture = withContext(Dispatchers.IO) { app.widgetPicture(address) } ?: return item
        val shown = item.mediaMetadata.buildUpon()
            .setArtworkData(picture, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        return item.buildUpon().setMediaMetadata(shown.build()).build()
    }

    /**
     * Puts the saved queue into a player that holds none, without playing. The answer says in
     * [PlaybackCommands.RESULT_RESTORED] whether the queue came back.
     */
    fun restoreIfEmpty(): ListenableFuture<SessionResult> {
        val answer = SettableFuture.create<SessionResult>()
        val handler = Handler(player.applicationLooper)
        scope.launch {
            val restored = restore()
            // The session has posted the news of the queue by now, and the answer goes behind it,
            // so that the one who asked has the queue when the answer arrives.
            handler.post { answer.set(restored(restored)) }
        }.invokeOnCompletion { cause -> cause?.let(answer::setException) }
        return answer
    }

    /**
     * Does what [restoreIfEmpty] does, and answers whether the queue came back. Who gives up
     * waiting, as a pause does, leaves the return to the others.
     */
    suspend fun restore(): Boolean {
        val underWay = returning?.takeIf { it.isActive }
        return (underWay ?: scope.async { bringBack() }.also { returning = it }).await()
    }

    private suspend fun bringBack(): Boolean {
        val saved = (if (player.mediaItemCount > 0) null else read()) ?: return false
        // A car or a request by voice can give the player a list while the saved queue is read.
        // Shuffle and repeat of the last session count for that list.
        if (player.mediaItemCount > 0) {
            if (saved.queue.shuffle) player.shuffleModeEnabled = true
            if (saved.queue.repeat != Player.REPEAT_MODE_OFF) player.repeatMode = saved.queue.repeat
            return false
        }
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
