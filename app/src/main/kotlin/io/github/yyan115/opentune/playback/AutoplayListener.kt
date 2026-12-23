package io.github.yyan115.opentune.playback

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.Autoplay
import io.github.yyan115.opentune.core.AutoplayRules
import io.github.yyan115.opentune.core.FreshSongs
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
 */
@UnstableApi
class AutoplayListener(
    private val app: OpenTuneApp,
    private val player: Player,
    private val scope: CoroutineScope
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
        if (playbackState == Player.STATE_ENDED) continueQueue()
    }

    /** Ends the search for music, because the account that it runs for is gone. */
    fun end() {
        running?.cancel()
    }

    private fun continueQueue() {
        val items = (0 until player.mediaItemCount).map(player::getMediaItemAt)
        // The id of an item is the id of its track. The last track that can be read is the one
        // that the music resembles.
        val last = items.asReversed().firstNotNullOfOrNull { it.readTrack(app.debugLog) } ?: return
        val queued = items.mapTo(HashSet()) { it.mediaId }
        running?.cancel()
        running = scope.launch {
            val similar = try {
                autoplay.after(last, queued)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                app.debugLog.fault(Fault.AUTOPLAY_FAILED, null, error)
                return@launch
            }
            // The listener can start another queue while TIDAL answers, which the music then must
            // not join.
            if (similar.isEmpty() || player.playbackState != Player.STATE_ENDED ||
                player.mediaItemCount != items.size
            ) {
                return@launch
            }
            val first = player.mediaItemCount
            player.addMediaItems(similar.map(app.sources::unresolved))
            player.seekTo(first, 0)
            player.play()
        }
    }
}
