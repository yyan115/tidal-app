package io.github.yyan115.opentune.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.Autoplay
import io.github.yyan115.opentune.core.AutoplayRules
import io.github.yyan115.opentune.core.FreshSongs
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.data.DebugLog.Category
import io.github.yyan115.opentune.data.Fault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps the player going with music that resembles the last track when its queue ends. The player
 * does this itself, so it also happens when the playback started without a screen, such as from a
 * headset, a car or the widget. The rules are in [Autoplay].
 *
 * The music goes on only while the player wants to play. The sleep timer at the end of a song
 * pauses the player in the same moment in which its queue ends, and a pause can come while TIDAL is
 * asked.
 *
 * The player lets the phone sleep at the end of its queue. So [awake] is held while TIDAL is asked
 * for the music that follows.
 */
@UnstableApi
class AutoplayListener(
    private val app: OpenTuneApp,
    private val player: Player,
    private val scope: CoroutineScope,
    private val awake: AwakeLock
) : Player.Listener {
    // The app, its settings and its TIDAL client are read at each use, because a test replaces
    // them while the player lives.
    private val autoplay = Autoplay(
        rules = {
            val settings = app.settings.state.value
            AutoplayRules(
                settings.autoplay,
                app.tidal.signedIn,
                settings.offline,
                settings.allowAiContent
            )
        },
        similarTo = { app.tidal.trackRadio(it) },
        fresh = FreshSongs(
            { app.settings.state.value.avoidRepeatMinutes },
            { since -> withContext(Dispatchers.IO) { app.library.playedSince(since) } },
            { app.debugLog.add(Category.QUEUE, it) }
        )::of,
        log = { app.debugLog.add(Category.QUEUE, it) }
    )
    private var running: Job? = null

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_ENDED) continueQueue() else sleepAgain()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady) end()
    }

    /** Ends the search for the music that follows, so that its answer starts nothing. */
    fun end() {
        running?.cancel()
        awake.release()
    }

    /** Gives the lock back, or leaves the phone to the lock of the player when it plays on. */
    private fun sleepAgain() =
        if (player.playbackState == Player.STATE_BUFFERING) awake.handOver() else awake.release()

    private fun continueQueue() {
        if (!player.playWhenReady) return
        val items = (0 until player.mediaItemCount).map(player::getMediaItemAt)
        // The id of an item is the id of its track. The last track that can be read is the one
        // that the music resembles.
        val last = items.asReversed().firstNotNullOfOrNull { it.readTrack(app.debugLog) } ?: return
        val queued = items.mapTo(HashSet()) { it.mediaId }
        running?.cancel()
        awake.hold(TidalClient.CALL_TIMEOUT_MILLIS)
        val asking = scope.launch {
            val similar = try {
                autoplay.after(last, queued)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                app.debugLog.fault(Fault.AUTOPLAY_FAILED, null, error)
                return@launch
            }
            // The listener can pause or start another queue while TIDAL answers, which the music
            // then must not join. A song that they add to the queue meanwhile plays first.
            if (!player.playWhenReady || player.playbackState != Player.STATE_ENDED) return@launch
            val first = firstAdded(items) ?: return@launch
            val there = (0 until player.mediaItemCount).mapTo(HashSet()) {
                player.getMediaItemAt(it).mediaId
            }
            val more = similar.filterNot { it.id in there }
            if (first == player.mediaItemCount && more.isEmpty()) return@launch
            player.addMediaItems(more.map { app.sources.unresolved(it, similar = true) })
            player.seekTo(first, 0)
            player.play()
        }
        running = asking
        // A search that a later one has replaced can end after the later one has begun.
        asking.invokeOnCompletion { if (running === asking) sleepAgain() }
    }

    /**
     * The place of the first song that was added to the queue of [before], or the end of the queue
     * when none was. Null when the queue no longer holds the songs of [before] in their order.
     */
    private fun firstAdded(before: List<MediaItem>): Int? {
        var held = 0
        var added = player.mediaItemCount
        for (place in 0 until player.mediaItemCount) {
            if (held < before.size &&
                player.getMediaItemAt(place).mediaId == before[held].mediaId
            ) {
                held++
            } else {
                added = minOf(added, place)
            }
        }
        return added.takeIf { held == before.size }
    }
}
