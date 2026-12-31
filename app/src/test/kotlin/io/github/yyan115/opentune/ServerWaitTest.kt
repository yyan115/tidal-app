package io.github.yyan115.opentune

import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.SourceText
import io.github.yyan115.opentune.data.DownloadRetry
import io.github.yyan115.opentune.data.ServerWaits
import io.github.yyan115.opentune.data.serverWait
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The wait that a server names reaches the next try of a song and of a download. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ServerWaitTest {
    private fun stopped(cause: Throwable) = PlaybackException(
        "The song stopped.",
        cause,
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
    )

    @Test fun theWaitIsReadFromEveryKindOfAnswer() {
        val date = "Wed, 21 Oct 2026 07:28:00 GMT"
        val later = "Wed, 21 Oct 2026 07:28:20 GMT"
        val rows = listOf(
            busyAnswer("retry-after" to "7") to 7_000L,
            busyAnswer("Retry-After" to "7") to 7_000L,
            busyAnswer("Retry-After" to later, "Date" to date) to 20_000L,
            busyAnswer("Content-Type" to "text/html") to null,
            IOException("song", busyAnswer("Retry-After" to "7")) to 7_000L,
            ServiceException(429, "busy", askedWaitMs = 9_000) to 9_000L,
            IOException("song", ServiceException(429, "busy")) to null,
            IOException("The connection broke.") to null
        )
        for ((error, wait) in rows) {
            assertEquals("$error", wait, serverWait(error))
            assertEquals("$error in the player", wait, serverWait(stopped(error)))
        }
    }

    @Test fun aWaitIsOverAfterItsTimeAndAfterTwoMinutesAtMost() {
        for ((seconds, end) in mapOf(7 to 7_000L, 120 to 120_000L, 121 to 120_000L)) {
            var now = 5_000L
            val waits = ServerWaits { now }
            val answer = busyAnswer("Retry-After" to "$seconds")
            waits.heard(answer)
            // The player wraps the failure and reports it later, which starts no second wait.
            now += 2_000
            waits.heard(IOException("song", answer))
            assertEquals("$seconds s", end - 2_000, waits.left(stopped(answer)))
            now += end - 2_001
            assertEquals("$seconds s", 1L, waits.left(stopped(answer)))
            now++
            assertNull("$seconds s", waits.left(stopped(answer)))
        }
        assertNull(ServerWaits { 0 }.left(IOException("The connection broke.")))
    }

    @Test fun aDownloadWaitsAsLongAsTheServerAsked() {
        val rows = mapOf(
            null to 10_000L,
            7_000L to 10_000L,
            60_000L to 62_500L,
            120_000L to 122_500L,
            3_600_000L to 122_500L
        )
        for ((asked, wait) in rows) {
            assertEquals("$asked", wait, DownloadRetry.waitForAnother("asked", asked, HalfRandom))
            DownloadRetry.forget("asked")
        }
        repeat(DownloadRetry.TRIES - 1) { val _ = DownloadRetry.waitForAnother("asked", 7_000L) }
        assertNull("The tries end", DownloadRetry.waitForAnother("asked", 7_000L))
        DownloadRetry.forget("asked")
    }

    /** A try that comes by itself knows what the server asked for. */
    @Test fun everyWaitForATryIsAskedWithTheWaitOfTheServer() {
        val calls = File("src/main").walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            val code = SourceText.code(file.readText())
            SourceText.find(
                code,
                "backoff\\.next|DownloadRetry\\.waitForAnother|RetryBackoff\\.wait|" +
                    "(?<!class )ServerWaits"
            )
                .map { "${file.name}: ${it.squeezed}" }
        }.toSet()
        assertEquals(
            setOf(
                "AudioSources.kt: ServerWaits()",
                "DownloadRetry.kt: RetryBackoff.wait(it*WAIT_SECONDS*1_000,asked,random)",
                "DownloadWorker.kt: DownloadRetry.waitForAnother(track.id,serverWait(error))",
                "DownloadWorker.kt: RetryBackoff.wait(0,asked)",
                "PagesViewModel.kt: RetryBackoff.wait(wait,asked)",
                "PlaybackRecovery.kt: backoff.next(asked.left(error))",
                "SongLoadPolicy.kt: RetryBackoff.wait(wait,asked,random)"
            ),
            calls
        )
    }
}
