package io.github.yyan115.opentune.playback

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

    /** Carries out [step] at once, or after the steps before it when they are not done yet. */
    fun now(step: () -> Unit) {
        if (last?.isActive == true) later { step() } else step()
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
