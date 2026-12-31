package io.github.yyan115.opentune.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.data.libraryGuard
import io.github.yyan115.opentune.data.logFault
import io.github.yyan115.opentune.playback.VideoPlayback
import io.github.yyan115.opentune.playback.pausesAtThePress
import io.github.yyan115.opentune.problemText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

/**
 * A music video that is open, from the request for its address to its end. The screen that shows it
 * says with [shown] and [hidden] whether it is visible, because a video never makes a sound without
 * its picture. It is used on the main thread and needs [release].
 */
@UnstableApi
class OpenVideo(
    private val app: OpenTuneApp,
    val video: Release,
    private val offline: Boolean,
    private val scope: CoroutineScope
) {
    private val playback =
        VideoPlayback(app, DebugLog.Song(video.id, "\"${video.title}\" by ${video.artist}")) {
            error = { it.getString(R.string.video_error_play) }
            loading = false
        }
    val player: Player get() = playback.player

    /** Why the video does not play, in the language of the screen, or null while nothing failed. */
    var error by mutableStateOf<((Context) -> String)?>(null)
        private set

    /** Whether the video is on its way, from the request for its address until it can play. */
    var loading by mutableStateOf(!offline)
        private set

    private var visible = false

    /**
     * Whether the video goes on once the screen is visible. A video that was just opened is meant
     * to play, also one whose address arrives before its screen says that it is visible.
     */
    private var goesOn = true

    private var work = scope.launch {
        if (offline) {
            error = { it.getString(R.string.video_error_offline) }
        } else {
            load()
        }
    }

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState in setOf(Player.STATE_READY, Player.STATE_ENDED)) loading = false
            }
        })
    }

    /** What the button in the middle does: it pauses a video that plays and starts any other. */
    fun playOrPause() {
        when {
            error != null -> retry()

            // The video plays by itself as soon as its address is here.
            work.isActive -> Unit

            player.pausesAtThePress -> player.pause()

            else -> {
                if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
                player.play()
            }
        }
    }

    /** Asks for the video again after a failure. It goes on at the place where it stopped. */
    private fun retry() {
        if (offline) return
        error = null
        loading = true
        work = scope.launch { load() }
    }

    private suspend fun load() {
        try {
            val address = app.tidal.videoUrl(video.id)
            player.setMediaItem(MediaItem.fromUri(address), player.currentPosition)
            player.prepare()
            player.playWhenReady = visible
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            app.logFault(Fault.LOAD_FAILED, "music video", failure)
            error = {
                if (failure is ServiceException) {
                    it.problemText(failure)
                } else {
                    it.getString(R.string.video_error_load)
                }
            }
            loading = false
        }
    }

    /** The screen is visible, also as a small window. */
    fun shown() {
        visible = true
        if (goesOn) player.play()
        goesOn = false
    }

    /**
     * The screen is not visible any more: the listener turned it off, left the app or closed the
     * small window. The video pauses and waits for the listener. When Android only takes the screen
     * away [forAMoment], to build it again or to make the small window of it, a video that played
     * goes on as soon as the screen is back.
     */
    fun hidden(forAMoment: Boolean) {
        if (!visible) return
        visible = false
        goesOn = forAMoment && (work.isActive || player.playWhenReady)
        player.pause()
    }

    fun release() {
        work.cancel()
        playback.release()
    }
}

/**
 * Keeps the open video while Android builds the screen again, as after a change to dark mode, of
 * the text size or of the language. So the video stays at its place, and a paused one stays paused.
 */
@UnstableApi
class VideoViewModel(private val app: OpenTuneApp) : ViewModel() {
    private var open: OpenVideo? = null

    /** The player of [video], which is the one from before when the screen was built again. */
    fun open(video: Release, offline: Boolean): OpenVideo {
        open?.takeIf { it.video.id == video.id }?.let { return it }
        // The screen lets go of the video before this one first.
        open?.let { before -> Handler(Looper.getMainLooper()).post(before::release) }
        return OpenVideo(app, video, offline, viewModelScope + libraryGuard({ app.debugLog }))
            .also { open = it }
    }

    /** Ends the video that is open. */
    fun close() {
        open?.release()
        open = null
    }

    override fun onCleared() = close()
}
