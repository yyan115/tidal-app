package io.github.yyan115.opentune.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * What the listener does with the player, carried out in the order of doing it. A new queue of
 * thousands of songs is built off the main thread, and a step after it, such as a song that is
 * added to it, waits until the player has the queue. Without such a wait a step is carried out in
 * the call that asks for it. The functions are called on the main thread, which [scope] runs on.
 */
class PlayerSteps(private val scope: CoroutineScope) {
    private var last: Job? = null

    /** Completes when the player has answered the last switch of shuffle. */
    private var switching: CompletableDeferred<Unit>? = null

    /** The new lists that were asked for and that the player does not have yet. */
    private var coming = 0

    /** Switches shuffle of [player] in its turn, as the button of the screen does. */
    @UnstableApi
    fun switchShuffle(player: MediaController) {
        val answered = CompletableDeferred<Unit>()
        switching = answered
        now { player.switchShuffle { val _ = answered.complete(Unit) } }
    }

    /**
     * Carries out a [step] that counts places in the queue of [player]. After a switch of shuffle
     * it waits until the player has answered, because the screen counts from the old order until
     * then.
     */
    @UnstableApi
    fun onQueue(player: MediaController, step: (MediaController) -> Unit) {
        val switched = switching?.takeUnless { it.isCompleted }
        if (switched == null) {
            now { step(player) }
            return
        }
        later {
            switched.awaitSwitch()
            step(player)
        }
    }

    /**
     * [onQueue] for a step on the song at [index]. After a switch of shuffle, the step is taken on
     * the song that the listener saw there, and not on the one that has its place by then. While a
     * new list is on its way, the step counts in that list, and not in the queue of the player,
     * which is the one before it.
     */
    @UnstableApi
    fun onSong(player: MediaController, index: Int, step: MediaController.(at: Int) -> Unit) {
        val seen = switching?.isCompleted == false && coming == 0
        if (!seen || index !in 0 until player.mediaItemCount) {
            onQueue(player) { it.step(index) }
            return
        }
        val song = player.getMediaItemAt(index)
        val playing = index == player.currentMediaItemIndex
        onQueue(player) { now -> now.placeOf(song, index, playing)?.let { now.step(it) } }
    }

    /** Carries out [step] at once, or after the steps before it when they are not done yet. */
    fun now(step: () -> Unit) {
        if (last?.isActive == true) later { step() } else step()
    }

    /** Carries out [step], which gives the player a new list, after the steps before it. */
    fun newList(step: suspend () -> Unit) {
        coming++
        later {
            try {
                step()
            } finally {
                coming--
            }
        }
    }

    /** Carries out [step], which may wait for work on another thread, after the steps before it. */
    fun later(step: suspend () -> Unit) {
        val before = last
        last = scope.launch {
            before?.join()
            step()
        }
    }
}
