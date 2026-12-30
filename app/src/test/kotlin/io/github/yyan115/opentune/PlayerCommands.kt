package io.github.yyan115.opentune

import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.ThreadTestUtil
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper

/**
 * Runs the main thread until the player has handled every command that it was given before. It
 * sends the messages that the run helper of Media3 sends, through the clock of the player, and it
 * waits in another way. Media3 asks for the time of the next task without a pause, and on Android
 * 36 each question takes the whole queue of the main thread over. That was the larger part of the
 * processor time of the tests of the player. Here the thread only looks whether a task is due, and
 * it asks for the time of a later one after a moment without one.
 */
@UnstableApi
internal fun ExoPlayer.handleCommands() {
    val done = AtomicBoolean()
    val playback = clock.createHandler(playbackLooper, null)
    val main = clock.createHandler(Looper.getMainLooper(), null)
    val _ = playback.post {
        val _ = playback.post { val _ = main.post { done.set(true) } }
    }
    ThreadTestUtil.unblockThreadsWaitingForProgressOnCurrentLooper()
    val looper = shadowOf(Looper.getMainLooper())
    val end = System.nanoTime() + LIMIT_NS
    var idleSince = 0L
    while (!done.get()) {
        val now = System.nanoTime()
        if (now >= end) throw TimeoutException("The player left commands unhandled")
        if (!looper.isIdle) {
            looper.runOneTask()
            idleSince = 0L
        } else if (idleSince == 0L || now - idleSince < EAGER_NS) {
            // The thread of the player answers its commands within this time.
            if (idleSince == 0L) idleSince = now
        } else if (looper.hasTaskWithin(AHEAD_MS)) {
            looper.runOneTask()
            idleSince = 0L
        } else {
            LockSupport.parkNanos(REST_NS)
        }
    }
}

/** Whether a task of a later time is near enough to run now. On Android 36 this look is dear. */
private fun ShadowLooper.hasTaskWithin(ms: Long): Boolean {
    val next = nextScheduledTaskTime
    return !next.isZero && next.toMillis() <= SystemClock.elapsedRealtime() + ms
}

/** The times of Media3: a task that far ahead runs, and the wait ends after that long. */
private const val AHEAD_MS = 1_000L
private const val LIMIT_NS = 10_000_000_000L
private const val EAGER_NS = 2_000_000L
private const val REST_NS = 20_000L
