package io.github.yyan115.opentune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The watch tells an app that answers from one that does not. The test decides after how many
 * waits the main thread runs its tasks, because a busy machine can hold a real thread for longer
 * than the limit.
 */
class AnswerWatchTest {
    private val tasks = ArrayDeque<Runnable>()
    private var heldFor = 0
    private var waits = 0

    private val watch = AnswerWatch(tasks::addLast, ticks = 4, tickMs = 50, await = { answer, _ ->
        if (waits++ >= heldFor) runTasks()
        answer.count == 0L
    })

    private fun runTasks() {
        while (tasks.isNotEmpty()) tasks.removeFirst().run()
    }

    /** The answer of a main thread that is held for [ticks] waits. */
    private fun <T : Any> askHeld(ticks: Int, question: () -> T): Result<T>? {
        heldFor = ticks
        waits = 0
        return watch.ask(question)
    }

    @Test fun anAnswerInTimeIsGiven() {
        assertEquals("Home", askHeld(0) { "Home" }?.getOrThrow())
        assertEquals("Home", askHeld(3) { "Home" }?.getOrThrow())
    }

    @Test fun aQuestionThatFailsGivesItsFailure() {
        val answer = askHeld<String>(0) { error("The page cannot be read") }
        assertEquals("The page cannot be read", answer?.exceptionOrNull()?.message)
    }

    @Test fun aMainThreadThatIsHeldGivesNoAnswerAndAnswersLater() {
        assertNull(askHeld(4) { "Home" })
        assertEquals("Home", askHeld(0) { "Home" }?.getOrThrow())
    }

    @Test fun theSlowestAnswerIsKept() {
        val _ = askHeld(0) { "Home" }
        assertEquals(0L, watch.slowestMs)
        val _ = askHeld(2) { "Home" }
        assertEquals(100L, watch.slowestMs)
        val _ = askHeld(0) { "Home" }
        assertEquals(100L, watch.slowestMs)
        assertEquals(200L, watch.limitMs)
    }

    @Test fun theLimitIsTheOneOfAndroidForAnAppOutsideATest() {
        assertEquals(5_000L, AnswerWatch({ it.run() }).limitMs)
    }

    /** The wait that the watch has without a test, on a main thread that answers at once. */
    @Test fun theOwnWaitSeesTheAnswer() {
        assertEquals("Home", AnswerWatch({ it.run() }).ask { "Home" }?.getOrThrow())
    }
}
