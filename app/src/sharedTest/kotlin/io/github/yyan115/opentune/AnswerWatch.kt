package io.github.yyan115.opentune

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Asks the main thread of an app a question and waits for the answer for a limited time. An app
 * whose main thread gives no answer for five seconds takes no touch for that time, and Android
 * calls it an app that does not respond.
 *
 * Android has another limit for an app under test. It waits 60 seconds for the answer to a touch
 * there, ends the test and tells nobody else, so the Monkey never hears of it
 * (ActivityManagerService.inputDispatchingTimedOut). The test that holds the app for the Monkey
 * keeps the limit of an app outside a test with this class.
 *
 * [post] runs a task on the main thread. The wait is counted in [ticks] short waits of [tickMs], so
 * that a time in which the whole phone stood still counts as one of them and not as a wait for the
 * app. [await] waits that long for the answer and says whether it came.
 */
class AnswerWatch(
    private val post: (Runnable) -> Unit,
    private val ticks: Int = 20,
    private val tickMs: Long = 250,
    private val await: (CountDownLatch, Long) -> Boolean = { answer, ms ->
        answer.await(ms, TimeUnit.MILLISECONDS)
    }
) {
    val limitMs get() = ticks * tickMs

    /** The longest time in milliseconds that an answer took, in whole ticks. */
    var slowestMs = 0L
        private set

    /** The answer of [question], or null when it did not come in time. */
    fun <T : Any> ask(question: () -> T): Result<T>? {
        var answer: Result<T>? = null
        val answered = CountDownLatch(1)
        post(
            Runnable {
                answer = runCatching(question)
                answered.countDown()
            }
        )
        repeat(ticks) { waited ->
            if (await(answered, tickMs)) {
                slowestMs = maxOf(slowestMs, waited * tickMs)
                return answer
            }
        }
        return null
    }
}
