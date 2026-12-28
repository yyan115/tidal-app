package io.github.yyan115.opentune

import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.playback.SessionRequests
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A controller such as the app of a car asks the player to play a song or to show a list. Media3
 * expects a failed future for a request that failed, and it answers the controller with an error.
 * An exception that leaves the callback or the coroutine of a request ends the app, and the
 * controller waits for an answer that never comes.
 */
class SessionRequestsTest {
    @get:Rule val folder = TemporaryFolder()
    private val log by lazy { DebugLog(folder.root.resolve("events.log")) }

    // What the scope of the service does with an exception that nobody caught: the app ends.
    private val uncaught = mutableListOf<Throwable>()
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, error ->
            uncaught += error
        }
    )
    private val requests by lazy { SessionRequests(log, scope) }

    @After fun end() {
        scope.cancel()
    }

    private fun faults() = log.entries().filter { it.category == DebugLog.Category.ERROR }
        .map { it.text }

    private fun failure(future: com.google.common.util.concurrent.ListenableFuture<*>): Throwable {
        try {
            future.get(5, TimeUnit.SECONDS)
        } catch (error: ExecutionException) {
            return error.cause ?: error
        }
        fail("The request did not fail")
        throw AssertionError()
    }

    // Fixes: Crash when a car or headset picks a song and its list cannot be read
    @Test fun aPickThatFailsIsAnsweredAsFailedAndWrittenAndTheAppStaysOpen() {
        val broken = IllegalStateException("The list cannot be read")
        val future = requests.later<String>("song picked by the car") { throw broken }
        assertEquals(broken, failure(future))
        assertTrue("The app stays open: $uncaught", uncaught.isEmpty())
        val line = faults().single()
        assertTrue(
            line,
            line.startsWith("${Fault.CAR_BROWSE_FAILED.text}: song picked by the car: ")
        )
        assertTrue(line, line.contains("The list cannot be read"))
    }

    // Fixes: Crash when a car or headset picks a song and its list cannot be read
    @Test fun aReadThatFailsAtOnceIsAnsweredAsFailedAndWritten() {
        val broken = java.io.IOException("The disk is full")
        val future = requests.now<String>("item") { throw broken }
        assertEquals(broken, failure(future))
        val line = faults().single()
        assertTrue(line, line.startsWith("${Fault.CAR_BROWSE_FAILED.text}: item: "))
    }

    @Test fun aRequestThatSucceedsIsAnsweredWithItsResultAndWritesNothing() {
        assertEquals("result", requests.later("list") { "result" }.get(5, TimeUnit.SECONDS))
        assertEquals("now", requests.now("item") { "now" }.get(5, TimeUnit.SECONDS))
        assertTrue(faults().isEmpty())
        assertTrue(uncaught.isEmpty())
    }

    @Test fun aRequestThatTheControllerGivesUpIsCancelledAndWritesNothing() {
        val started = CompletableDeferred<Unit>()
        var cancelled = false
        val future = requests.later<String>("list") {
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        assertTrue(started.isCompleted)
        future.cancel(false)
        assertTrue("The work of the request ends with it", cancelled)
        assertTrue(faults().isEmpty())
        assertTrue(uncaught.isEmpty())
    }

    // Fixes: Song of a TIDAL account put into the queue by a car during the sign-out
    @Test fun aSignOutEndsTheRequestsThatWaitAndTakesNewOnes() {
        val answer = CompletableDeferred<String>()
        val waiting = List(3) { requests.later("song $it") { answer.await() } }
        val ended = requests.end()
        answer.complete("song of the account")
        assertTrue("The work has stopped", ended.isCompleted)
        assertEquals(List(3) { true }, waiting.map { it.isCancelled })
        assertEquals("next", requests.later("list") { "next" }.get(5, TimeUnit.SECONDS))
        assertTrue(faults().isEmpty())
        assertTrue(uncaught.isEmpty())
    }

    @Test fun aRequestThatTheServiceEndsIsCancelledAndWritesNothing() {
        val future = requests.later<String>("list") { awaitCancellation() }
        scope.cancel()
        assertTrue("The controller is told that the request ended", future.isCancelled)
        assertTrue(faults().isEmpty())
        assertTrue(uncaught.isEmpty())
    }
}
