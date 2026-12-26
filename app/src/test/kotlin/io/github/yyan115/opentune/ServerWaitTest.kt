package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.SourceText
import io.github.yyan115.opentune.data.DownloadRetry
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
    /** The answer of a server that sends the parts of a song, as the player reports it. */
    private fun answered(vararg headers: Pair<String, String>) =
        HttpDataSource.InvalidResponseCodeException(
            503,
            "Service Unavailable",
            null,
            headers.associate { (name, value) -> name to listOf(value) },
            DataSpec(Uri.parse("https://audio.example/1.mp4")),
            ByteArray(0)
        )

    private fun stopped(cause: Throwable) = PlaybackException(
        "The song stopped.",
        cause,
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
    )

    @Test fun theWaitIsReadFromEveryKindOfAnswer() {
        val date = "Wed, 21 Oct 2026 07:28:00 GMT"
        val later = "Wed, 21 Oct 2026 07:28:20 GMT"
        val rows = listOf(
            answered("retry-after" to "7") to 7_000L,
            answered("Retry-After" to "7") to 7_000L,
            answered("Retry-After" to later, "Date" to date) to 20_000L,
            answered("Content-Type" to "text/html") to null,
            IOException("song", answered("Retry-After" to "7")) to 7_000L,
            ServiceException(429, "busy", askedWaitMs = 9_000) to 9_000L,
            IOException("song", ServiceException(429, "busy")) to null,
            IOException("The connection broke.") to null
        )
        for ((error, wait) in rows) {
            assertEquals("$error", wait, serverWait(error))
            assertEquals("$error in the player", wait, serverWait(stopped(error)))
        }
    }

    @Test fun aDownloadWaitsAsLongAsTheServerAsked() {
        val rows = listOf(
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
                "backoff\\.next|DownloadRetry\\.waitForAnother|RetryBackoff\\.wait"
            )
                .map { "${file.name}: ${it.squeezed}" }
        }.toSet()
        assertEquals(
            setOf(
                "DownloadRetry.kt: RetryBackoff.wait(it*WAIT_SECONDS*1_000,asked,random)",
                "DownloadWorker.kt: DownloadRetry.waitForAnother(track.id,serverWait(error))",
                "DownloadWorker.kt: RetryBackoff.wait(0,asked)",
                "PlaybackRecovery.kt: backoff.next(serverWait(error))",
                "SongLoadPolicy.kt: RetryBackoff.wait(wait,asked,random)"
            ),
            calls
        )
    }
}
