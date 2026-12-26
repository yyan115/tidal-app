package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.data.DownloadRetry
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a download does with each error that a fault of the network makes. A lost connection, a
 * timeout, a busy service and an answer that cannot be read never fail a download at its first
 * try: the song keeps its place and runs again.
 */
@UnstableApi
class DownloadErrorsTest {
    private val errors = mapOf(
        "connection refused" to ConnectException("Connection refused"),
        "cut before the answer" to IOException("unexpected end of stream"),
        "cut in the middle of the body" to java.net.ProtocolException("unexpected end of stream"),
        "no answer" to SocketTimeoutException("timeout"),
        "status 500" to ServiceException(500, "unavailable"),
        "status 429" to ServiceException(429, "limit"),
        "an answer that is no JSON" to
            ServiceException(502, "unreadable", Problem.UNREADABLE_RESPONSE)
    )

    @Test fun everyFaultOfTheNetworkIsTriedAgain() {
        for ((fault, error) in errors) {
            assertTrue("$fault is tried again", DownloadRetry.passes(error))
            assertFalse("$fault is no fault of the storage", DownloadRetry.storageFailed(error))
        }
    }

    @Test fun aLostConnectionIsToldAsAnInterruptedDownload() {
        for ((fault, error) in errors.filterValues { it is IOException }) {
            assertEquals(fault, "interrupted", downloadErrorCode(error))
        }
    }

    @Test fun aStatusOfTidalIsToldWithItsProblem() {
        assertEquals("problem:HTTP_SERVER:500", downloadErrorCode(errors.getValue("status 500")))
        assertEquals(
            "problem:HTTP_RATE_LIMIT:429",
            downloadErrorCode(errors.getValue("status 429"))
        )
        assertEquals(
            "problem:UNREADABLE_RESPONSE:502",
            downloadErrorCode(errors.getValue("an answer that is no JSON"))
        )
    }

    @Test fun aRefusalThatTheNextTryCannotChangeIsNotTriedAgain() {
        assertFalse(DownloadRetry.passes(ServiceException(404, "gone")))
        assertFalse(DownloadRetry.passes(ServiceException(403, "refused")))
    }
}
