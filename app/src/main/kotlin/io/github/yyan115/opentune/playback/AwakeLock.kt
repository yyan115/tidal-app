package io.github.yyan115.opentune.playback

import android.content.Context
import android.os.PowerManager

/**
 * Keeps the processor of the phone running while a song is about to play and the player does
 * nothing yet.
 *
 * The player library holds a lock of its own while it loads or plays, and gives it back when it
 * stops on an error and at the end of its queue. A phone with its screen off sleeps a few seconds
 * later. The time of a wait then stands still, and the next song starts only when something else
 * wakes the phone.
 *
 * Every hold has a time limit, so a lock that is never given back ends by itself.
 */
interface AwakeLock {
    val held: Boolean

    /** Holds the lock for [ms] from now at the most, also when it is held already. */
    fun hold(ms: Long)

    /** Gives the lock back at once. Nothing happens when it is not held. */
    fun release()

    /**
     * Leaves the phone to the lock of the player, which was just told to play. The player takes its
     * lock on a thread of its own, a moment after it says that it loads, and a phone without any
     * lock can sleep in that moment.
     */
    fun handOver() {
        if (held) hold(HANDOVER_MS)
    }

    companion object {
        const val HANDOVER_MS = 1_000L
    }
}

/**
 * Holds [lock] for [limitMs] in all at the most, by the clock [now], until [renew] begins the count
 * again. A hold that would go on for longer ends at the limit, and later ones do nothing.
 */
class LimitedLock(
    private val lock: AwakeLock,
    private val limitMs: Long,
    private val now: () -> Long
) : AwakeLock {
    private var spent = 0L

    // The hold that is counted next, which can be over already.
    private var from = 0L
    private var until = 0L

    override val held get() = lock.held

    override fun hold(ms: Long) {
        count()
        val most = minOf(ms, limitMs - spent)
        if (most <= 0) return release()
        until = from + most
        lock.hold(most)
    }

    override fun release() {
        count()
        until = from
        lock.release()
    }

    fun renew() {
        count()
        spent = 0
    }

    private fun count() {
        val time = now()
        spent += (minOf(time, until) - from).coerceAtLeast(0)
        from = time
    }
}

/** The lock of Android. Its reports about the battery show it under [name]. */
class ProcessorLock(context: Context, name: String) : AwakeLock {
    private val lock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenTune:$name")
        .apply { setReferenceCounted(false) }

    override val held get() = lock.isHeld

    override fun hold(ms: Long) = lock.acquire(ms)

    override fun release() = lock.release()
}
