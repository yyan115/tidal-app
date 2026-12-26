package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.util.ReleasableExecutor
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Loads the songs of a player on the thread of the player, in the call that asks for them. On a
 * thread of its own, a load ends at a time that depends on the machine, and what the player does
 * next depends on that time. While [held] is set, the loads wait for [runNext], so that a test
 * decides when a song arrives.
 */
@UnstableApi
class PlayerLoads : ReleasableExecutor {
    private val tasks = ConcurrentLinkedQueue<Runnable>()

    @Volatile var held = false

    /** The real time that a load takes, in ms. Nothing that a run shows may depend on it. */
    @Volatile var slowMs = 0L

    /** The loads that wait. */
    val waiting: Int get() = tasks.size

    override fun execute(command: Runnable) {
        if (held) tasks += command else load(command)
    }

    /** Runs the load that waits the longest. The caller is the thread of the player. */
    fun runNext() {
        tasks.poll()?.let(::load)
    }

    private fun load(command: Runnable) {
        if (slowMs > 0) Thread.sleep(slowMs)
        command.run()
    }

    override fun release() {}
}
