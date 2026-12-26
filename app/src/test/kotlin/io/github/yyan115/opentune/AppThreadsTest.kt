package io.github.yyan115.opentune

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The wait for the background work of the app that every test ends with. */
@RunWith(AndroidJUnit4::class)
class AppThreadsTest {
    /** Work on [dispatcher] that goes on after it was cancelled, until [end] lets it go. */
    private fun cancelledWork(dispatcher: CoroutineDispatcher, end: CountDownLatch) {
        val scope = CoroutineScope(dispatcher)
        val begun = CountDownLatch(1)
        val _ = scope.launch {
            begun.countDown()
            end.await()
        }
        begun.await()
        scope.cancel()
    }

    @Test fun workThatWasCancelledCountsUntilItsThreadIsFree() {
        for (dispatcher in listOf(Dispatchers.IO, Dispatchers.Default)) {
            val end = CountDownLatch(1)
            cancelledWork(dispatcher, end)
            assertFalse("Work goes on, on $dispatcher", AppThreads.awaitFree(limitMs = 100))
            end.countDown()
            assertTrue("The work has ended, on $dispatcher", AppThreads.awaitFree())
        }
    }

    /**
     * A wait that took every thread of the pool at once made it lose the next task now and then,
     * and a run of the device tests stood still.
     */
    @Test fun theWaitTakesNoThreadOfThePool() {
        fun threads() = Thread.getAllStackTraces().keys.count {
            it.name.startsWith("DefaultDispatcher-worker")
        }
        val before = threads()
        repeat(20) { assertTrue(AppThreads.awaitFree()) }
        val more = threads() - before
        assertTrue("$more threads were started by the wait", more <= 2)
    }
}
