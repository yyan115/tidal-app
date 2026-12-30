package io.github.yyan115.opentune.core

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test

class ListenUploadTest {
    /** A queue of listens that hands out batches of two, like the store of the app. */
    private class Queue(count: Int) {
        val waiting = (1..count).map { it.toLong() to """{"n":$it}""" }.toMutableList()
        var submitted = 0
        fun next(limit: Int) = waiting.take(minOf(limit, 2))
        fun sent(ids: List<Long>) {
            waiting.removeAll { it.first in ids }
        }
    }

    /**
     * The failures that the upload reported, as the status or kind with the number of listens that
     * each removed.
     */
    private val failures = mutableListOf<Pair<String, Int>>()

    private fun flush(queue: Queue, answer: (Int) -> Exception?) = ListenUpload.flush(queue::next, {
        queue.submitted++
        answer(queue.submitted)?.let { throw it }
    }, queue::sent) { error, dropped ->
        failures +=
            ((error as? ServiceException)?.status?.toString() ?: error.javaClass.simpleName) to
            dropped
    }

    @Test fun everyBatchIsSentUntilNothingWaits() {
        val queue = Queue(5)
        flush(queue) { null }
        assertEquals(3, queue.submitted)
        assertEquals(0, queue.waiting.size)
        assertEquals(emptyList<Pair<String, Int>>(), failures)
    }

    @Test fun aBatchHoldsFiftyListensAtMost() {
        for (listens in listOf(49, 50, 51, 100, 101)) {
            val waiting = (1..listens).map { it.toLong() to "{}" }.toMutableList()
            val sizes = mutableListOf<Int>()
            ListenUpload.flush(
                { limit -> waiting.take(limit) },
                { sizes += it.size },
                { ids -> waiting.removeAll { it.first in ids } }
            ) { error, _ -> throw error }
            val rest = listOf(listens % 50).filter { it > 0 }
            assertEquals("$listens listens", List(listens / 50) { 50 } + rest, sizes)
        }
    }

    @Test fun oneUploadSendsFiveHundredBatchesAtMost() {
        for (listens in listOf(998, 999, 1_000, 1_001, 1_002, 2_000)) {
            val queue = Queue(listens)
            flush(queue) { null }
            assertEquals("$listens listens", minOf((listens + 1) / 2, 500), queue.submitted)
            assertEquals("$listens listens", maxOf(listens - 1_000, 0), queue.waiting.size)
        }
        assertEquals(emptyList<Pair<String, Int>>(), failures)
    }

    @Test fun anUploadWhoseListensStayInTheQueueEnds() {
        var submitted = 0
        ListenUpload.flush(
            next = { listOf(1L to "{}") },
            submit = { submitted++ },
            sent = {},
            failed = { error, _ -> throw error }
        )
        assertEquals(500, submitted)
    }

    @Test fun aRateLimitKeepsEveryListenForLater() {
        val queue = Queue(4)
        flush(queue) { ServiceException(429, "Too many requests.") }
        assertEquals("The upload stops at the rate limit", 1, queue.submitted)
        assertEquals(4, queue.waiting.size)
        assertEquals("The failure is reported with nothing removed", listOf("429" to 0), failures)
    }

    @Test fun aTokenThatIsNotAcceptedKeepsEveryListenForLater() {
        val queue = Queue(4)
        flush(queue) { ServiceException(401, "The server rejected the token.") }
        assertEquals(4, queue.waiting.size)
    }

    @Test fun aServerThatCannotBeReachedKeepsEveryListenForLater() {
        val queue = Queue(4)
        flush(queue) { IOException("The server answered with HTTP 503.") }
        assertEquals(4, queue.waiting.size)
        assertEquals(listOf("IOException" to 0), failures)
    }

    private fun refusal(status: Int) = ServiceException(
        status,
        "The server rejected the listen.",
        Problem.SCROBBLE_LISTEN_REJECTED
    )

    @Test fun theListensOfARefusedBatchGoOneAtATimeAndOnlyTheRefusedOneIsRemoved() {
        val queue = Queue(4)
        // The batch is refused, and after it the first listen alone.
        flush(queue) { attempt -> refusal(400).takeIf { attempt <= 2 } }
        assertEquals("A batch, two alone and a batch", 4, queue.submitted)
        assertEquals(0, queue.waiting.size)
        assertEquals("The removed listens are counted", listOf("400" to 1), failures)
    }

    @Test fun aRefusalThatIsNotAboutTheListensKeepsThem() {
        for (error in listOf(
            ServiceException(400, "Bad address.", Problem.SCROBBLE_ADDRESS_INVALID),
            ServiceException(404, "Not found."),
            ServiceException(429, "Slow down.", Problem.SCROBBLE_LISTEN_REJECTED)
        )) {
            failures.clear()
            val queue = Queue(4)
            flush(queue) { error }
            assertEquals(error.message, 4, queue.waiting.size)
            assertEquals(error.message, 1, queue.submitted)
            assertEquals(error.message, listOf("${error.status}" to 0), failures)
        }
    }
}
