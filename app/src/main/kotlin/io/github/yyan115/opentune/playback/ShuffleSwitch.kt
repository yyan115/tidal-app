package io.github.yyan115.opentune.playback

import android.os.Bundle
import android.os.Handler
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import com.google.common.util.concurrent.MoreExecutors
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** The longest that a step of the screen waits for the answer to a switch of shuffle. */
const val SWITCH_WAIT_MS = 2_000L

/**
 * Waits for the answer to a switch of shuffle. A car that switches back before the question
 * arrives can leave it without an answer, and the step then goes ahead, as do the ones after it.
 */
suspend fun CompletableDeferred<Unit>.awaitSwitch() {
    if (withTimeoutOrNull(SWITCH_WAIT_MS) { await() } == null) {
        val _ = complete(Unit)
    }
}

/**
 * Switches shuffle as the button does, and calls [answered] when the queue of the controller has
 * the new order.
 */
@UnstableApi
fun MediaController.switchShuffle(answered: () -> Unit) {
    val on = !shuffleModeEnabled
    val handler = Handler(applicationLooper)
    shuffleModeEnabled = on
    // A controller hands a command of the player over in a message of its thread, and a command
    // of the app would overtake it. So this one is sent from a later message.
    val _ = handler.post {
        sendCustomCommand(
            PlaybackCommands.ShuffleSwitched,
            Bundle().apply { putBoolean(PlaybackCommands.ARG_SHUFFLE, on) }
        ).addListener(answered, MoreExecutors.directExecutor())
    }
}

/**
 * Where the [song] that stood at [index] stands now. A switch of shuffle leaves the song that plays
 * where it plays, so that one is found there when [playing] says that it was the one. Of two copies
 * of a song it is the nearest one that does not play. Null when the song has left the queue.
 */
@UnstableApi
fun Player.placeOf(song: MediaItem, index: Int, playing: Boolean): Int? {
    fun isIt(place: Int) = getMediaItemAt(place).let {
        it.mediaId == song.mediaId && it.isManual() == song.isManual()
    }
    val current = currentMediaItemIndex
    if (playing && current < mediaItemCount && isIt(current)) return current
    return (0 until mediaItemCount).filter { it != current && isIt(it) }
        .minByOrNull { abs(it - index) }
        ?: current.takeIf { it < mediaItemCount && isIt(it) }
}
