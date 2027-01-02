package io.github.yyan115.opentune

import io.github.yyan115.opentune.pictures.BackgroundWork
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.launch
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hold of the background threads of the app, which the picture tests and their own use. */
class BackgroundWorkTest {
    // One test that could not take every thread once left the ones that it had taken waiting, and
    // every later test of its process failed.
    @Test fun theThreadsGoOnWhenOneOfThemDoesNotComeInTime() {
        val background = BackgroundWork(idle = {}, limitSeconds = 1)
        val started = CountDownLatch(1)
        val busy = CountDownLatch(1)
        // A work of the app that takes a thread for longer than the wait, as a slow read does.
        val _ = CoroutineScope(Dispatchers.IO).launch {
            started.countDown()
            busy.await()
        }
        try {
            assertTrue("The work begins", started.await(30, TimeUnit.SECONDS))
            assertThrows(IllegalStateException::class.java) { background.hold() }
            val _ = runCatching { background.finish() }
            // Every other thread is free again while that work still runs.
            for (dispatcher in listOf(Dispatchers.Default, Dispatchers.IO)) {
                val ran = CountDownLatch(1)
                dispatcher.asExecutor().execute(ran::countDown)
                assertTrue("A thread of $dispatcher is free", ran.await(30, TimeUnit.SECONDS))
            }
        } finally {
            busy.countDown()
        }
        assertTrue("The threads come to rest", AppThreads.awaitFree(30_000))
    }
}
