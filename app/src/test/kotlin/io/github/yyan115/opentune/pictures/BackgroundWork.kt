package io.github.yyan115.opentune.pictures

import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The work that the app gives to its background threads, Dispatchers.IO and Dispatchers.Default,
 * held back while a picture is drawn. A screen that reads something in the background is drawn
 * before or after the end of that read, by chance: one screen came out differently in one of
 * twenty drawings, and others in none of four hundred, although they had the same fault. Held
 * back, the read never ends before the picture. The picture that [change] draws after it shows
 * every time whether the screen depends on it.
 *
 * [idle] runs what waits on the main thread and brings the screen to rest. A call fails when not
 * every thread comes within [limitSeconds], and then the threads that came go on.
 */
internal class BackgroundWork(
    private val idle: () -> Unit,
    var limitSeconds: Long = LIMIT_SECONDS
) {
    private val scope = CoroutineScope(SupervisorJob())
    private var gate = CountDownLatch(0)

    /** Lets the work that has started end, and holds back all that comes after it. */
    fun hold() {
        gate.countDown()
        val next = CountDownLatch(1)
        gate = next
        takeEveryThread { next.await() }
    }

    /** Lets the work that was held back end, and what it starts in turn. */
    fun finish() {
        gate.countDown()
        repeat(STEPS) {
            takeEveryThread { }
            idle()
        }
    }

    /**
     * Lets the work end and draws the screen again. Says what is wrong when it does not look like
     * [picture] any more, and keeps the second picture beside the first one. Null when both are
     * the same.
     */
    @OptIn(ExperimentalRoborazziApi::class)
    fun change(picture: File): String? {
        finish()
        val after = File(picture.path.removeSuffix(".png") + "--after-background-work.png")
        captureScreenRoboImage(after)
        if (after.readBytes().contentEquals(picture.readBytes())) {
            after.delete()
            return null
        }
        return "the picture is another one after the work in the background has ended, so it is " +
            "not the same in every run. Show the part that draws, with the data given to it"
    }

    /**
     * Runs [then] on all threads of both dispatchers at the same time. A thread is free only when
     * the work before it has ended, so all work that was given to them before has ended by then.
     */
    private fun takeEveryThread(then: () -> Unit) {
        val processors = Runtime.getRuntime().availableProcessors()
        val threads = mapOf<CoroutineDispatcher, Int>(
            Dispatchers.IO to maxOf(IO_THREADS, processors),
            Dispatchers.Default to maxOf(2, processors)
        )
        val taken = CountDownLatch(threads.values.sum())
        try {
            for ((dispatcher, count) in threads) {
                repeat(count) {
                    scope.launch(dispatcher) {
                        taken.countDown()
                        taken.await()
                        then()
                    }
                }
            }
            check(taken.await(limitSeconds, TimeUnit.SECONDS)) {
                "Work of the app in the background did not end in $limitSeconds seconds"
            }
        } finally {
            // Threads that wait for one that does not come would wait for ever, and every later
            // test of the process would fail at its start, because they count as work of the app.
            while (taken.count > 0) taken.countDown()
        }
    }

    private companion object {
        /** The number of threads of Dispatchers.IO on a machine with fewer processors. */
        const val IO_THREADS = 64

        /** A read can start another one, such as the read of a page after that of its cache. */
        const val STEPS = 4
        const val LIMIT_SECONDS = 60L
    }
}
