package io.github.yyan115.opentune.ui

import io.github.yyan115.opentune.core.Track
import kotlinx.coroutines.Job

/**
 * A list that was chosen for the player and whose songs are still on their way. It is asked for as
 * work of the account, so it goes on when the listener leaves its page. It is used on the main
 * thread.
 */
internal class ListOnItsWay(private val work: AccountWork) {
    private var loading: Job? = null

    /** Forgets the list, because a newer choice of what to play, or a stop, takes its place. */
    fun forget() {
        loading?.cancel()
        loading = null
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
