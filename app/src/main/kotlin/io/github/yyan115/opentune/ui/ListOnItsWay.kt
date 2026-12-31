package io.github.yyan115.opentune.ui

import io.github.yyan115.opentune.core.Track
import kotlinx.coroutines.Job

/**
 * What was chosen for the player and is still on its way, such as a radio or the rest of a long
 * list. A newer choice of what to play, or a stop, takes its place, and its late answer then plays
 * nothing. It is used on the main thread.
 */
internal class ListOnItsWay(private val work: AccountWork) {
    private var loading: Job? = null
    private var choices = 0

    /** Forgets what is on its way, because the listener has chosen something else since. */
    fun forget() {
        choices++
        loading?.cancel()
        loading = null
    }

    /**
     * Notes a choice whose music needs an answer first. The result says, once the answer is there,
     * whether it is still the newest choice.
     */
    fun chosen(): () -> Boolean {
        forget()
        val mine = choices
        return { mine == choices }
    }

    /** Gives [play] the list that [load] gives, once it is there. */
    fun whenLoaded(load: suspend () -> List<Track>, play: (List<Track>) -> Unit) {
        forget()
        loading = work.launch {
            val songs = load()
            // The play below is this choice, and not a newer one that would end it.
            loading = null
            play(songs)
        }
    }
}
