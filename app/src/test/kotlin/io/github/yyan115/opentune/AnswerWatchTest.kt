package io.github.yyan115.opentune

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The watch tells an app that answers from one that does not. */
class AnswerWatchTest {
    private val main = Executors.newSingleThreadExecutor()
    private val watch = AnswerWatch(main::execute, ticks = 4, tickMs = 50)

    @After fun end() {
        main.shutdownNow()
    }

    @Test fun anAnswerInTimeIsGiven() {
        assertEquals("Home", watch.ask { "Home" }?.getOrThrow())
    }

    @Test fun aQuestionThatFailsGivesItsFailure() {
        val answer = watch.ask<String> { error("The page cannot be read") }
        assertEquals("The page cannot be read", answer?.exceptionOrNull()?.message)
    }

    @Test fun aMainThreadThatIsHeldGivesNoAnswerAndAnswersLater() {
        val held = CountDownLatch(1)
        main.execute { held.await() }
        assertNull(watch.ask { "Home" })
        held.countDown()
        assertEquals("Home", watch.ask { "Home" }?.getOrThrow())
    }

    @Test fun theSlowestAnswerIsKept() {
        val _ = watch.ask { "Home" }
        val _ = watch.ask { Thread.sleep(120) }
        val slowest = watch.slowestMs
        assertTrue("The slowest answer took $slowest ms", slowest in 50L..150L)
        val _ = watch.ask { "Home" }
        assertEquals(slowest, watch.slowestMs)
        assertEquals(200L, watch.limitMs)
    }

    @Test fun theLimitIsTheOneOfAndroidForAnAppOutsideATest() {
        assertEquals(5_000L, AnswerWatch(main::execute).limitMs)
    }
}
