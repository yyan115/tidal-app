package io.github.yyan115.opentune

import android.database.sqlite.SQLiteFullException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.ProtectedStreamException
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.data.DownloadFolderUnavailableException
import io.github.yyan115.opentune.data.DownloadRetry
import io.github.yyan115.opentune.data.UnusableSegmentsException
import io.github.yyan115.opentune.downloadErrorCode
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which downloads that broke off run again, and how often. */
@UnstableApi
class DownloadRetryTest {
    @Test fun aLostConnectionPasses() {
        listOf(
            SocketException("Software caused connection abort"),
            SocketTimeoutException(),
            UnknownHostException("audio.example"),
            ProtocolException("unexpected end of stream"),
            IOException("The download was interrupted.")
        )
            .forEach { assertTrue("$it", DownloadRetry.passes(it)) }
    }

    @Test fun aBusyOrFailingServicePasses() {
        listOf(408, 429, 500, 502, 503).forEach {
            assertTrue("HTTP $it", DownloadRetry.passes(ServiceException(it, "busy")))
        }
        listOf(401, 403, 404, 406).forEach {
            assertFalse("HTTP $it", DownloadRetry.passes(ServiceException(it, "refused")))
        }
    }

    /** What a failure with a problem says: about the song, about every song, or nothing yet. */
    private enum class Says { THE_SONG, ANY_SONG, WAIT, SIGN_IN }

    @Test fun everyProblemOfAStreamIsSortedAndANewOneHasToBe() {
        val sorted = mapOf(
            Problem.SIGN_IN_REQUIRED to Says.SIGN_IN,
            Problem.SESSION_EXPIRED to Says.ANY_SONG,
            Problem.SESSION_NOT_RENEWED to Says.ANY_SONG,
            Problem.HTTP_FORBIDDEN to Says.ANY_SONG,
            Problem.LOSSY_AUDIO to Says.ANY_SONG,
            Problem.PREVIEW_ONLY to Says.ANY_SONG,
            Problem.HTTP_SERVER to Says.WAIT,
            Problem.HTTP_RATE_LIMIT to Says.WAIT,
            Problem.UNREADABLE_RESPONSE to Says.WAIT,
            Problem.HTTP_NOT_FOUND to Says.THE_SONG,
            Problem.HTTP_CONFLICT to Says.THE_SONG,
            Problem.HTTP_OTHER to Says.THE_SONG,
            Problem.TRACK_UNAVAILABLE to Says.THE_SONG,
            Problem.TRACK_MISSING to Says.THE_SONG,
            Problem.STREAM_INVALID to Says.THE_SONG,
            Problem.STREAM_UNSUPPORTED to Says.THE_SONG,
            Problem.PROTECTED_STREAM to Says.THE_SONG
        )
        val statuses = mapOf(
            Problem.HTTP_SERVER to 503,
            Problem.HTTP_RATE_LIMIT to 429,
            Problem.UNREADABLE_RESPONSE to 502,
            // The statuses with which StreamManifest refuses an answer.
            Problem.STREAM_INVALID to 502,
            Problem.STREAM_UNSUPPORTED to 502
        )
        for ((problem, says) in sorted) {
            val error = ServiceException(statuses[problem] ?: 400, "test", problem)
            val found = when {
                DownloadRetry.needsSignIn(error) -> Says.SIGN_IN
                DownloadRetry.passes(error) -> Says.WAIT
                DownloadRetry.refused(error) -> Says.ANY_SONG
                else -> Says.THE_SONG
            }
            assertEquals("$problem", says, found)
        }
        // These belong to other requests: a sign-in, a playlist, a scrobbling server, a backup.
        val elsewhere = Regex("SIGN_IN_.*|SCROBBLE_.*|BACKUP_.*|.*PLAYLIST.*|NOT_AVAILABLE_OFFLINE")
        assertEquals(
            "Problems that no row of this test sorts",
            emptyList<Problem>(),
            Problem.entries.filter { it !in sorted && !elsewhere.matches(it.name) }
        )
    }

    @Test fun anErrorThatStaysIsNotTriedAgain() {
        listOf(
            DownloadFolderUnavailableException(),
            FileNotFoundException("gone"),
            Cache.CacheException("The cache cannot be written."),
            IOException("write failed: ENOSPC (No space left on device)"),
            IOException("The write failed.", IOException("ENOSPC")),
            ProtectedStreamException(),
            UnusableSegmentsException(IOException("Invalid MP4 box size")),
            IllegalStateException("The file exceeds the limit.")
        )
            .forEach { assertFalse("$it", DownloadRetry.passes(it)) }
    }

    // Fixes: Every waiting download failing when the storage is full
    @Test fun onlyAStorageWithoutRoomIsFull() {
        listOf(
            IOException("write failed: ENOSPC (No space left on device)"),
            IOException("The write failed.", IOException("EDQUOT (Disk quota exceeded)")),
            SQLiteFullException("database or disk is full (code 13 SQLITE_FULL)")
        )
            .forEach { assertTrue("$it", DownloadRetry.storageFull(it)) }
        listOf(
            IOException("write failed: EROFS (Read-only file system)"),
            FileNotFoundException("gone"),
            Cache.CacheException("The cache cannot be written."),
            DownloadFolderUnavailableException(),
            IOException("The download was interrupted.")
        )
            .forEach { assertFalse("$it", DownloadRetry.storageFull(it)) }
    }

    @Test fun aStorageThatIsFullOrReadOnlyTakesNoSongAtAll() {
        val refusing = listOf(
            IOException("write failed: ENOSPC (No space left on device)"),
            IOException("The write failed.", IOException("EDQUOT (Disk quota exceeded)")),
            IOException("The write failed.", IOException("open failed: EROFS")),
            SQLiteFullException("database or disk is full (code 13 SQLITE_FULL)")
        )
        for (error in refusing) assertTrue("$error", DownloadRetry.storageRefuses(error))
        val others = listOf(
            FileNotFoundException("gone"),
            Cache.CacheException("The cache cannot be written."),
            DownloadFolderUnavailableException(),
            IOException("The download was interrupted.")
        )
        for (error in others) assertFalse("$error", DownloadRetry.storageRefuses(error))
    }

    @Test fun aStorageThatCannotBeWrittenIsNotCalledALostConnection() {
        listOf(
            FileNotFoundException("gone"),
            Cache.CacheException("The cache cannot be written."),
            IOException("write failed: ENOSPC (No space left on device)"),
            IOException(
                "The write failed.",
                IOException("write failed: EROFS (Read-only file system)")
            ),
            IOException("write failed: EDQUOT (Quota exceeded)")
        )
            .forEach { assertEquals("$it", "save", downloadErrorCode(it)) }
        listOf(
            SocketException("Software caused connection abort"),
            IOException("The download was interrupted."),
            UnknownHostException("audio.example")
        )
            .forEach { assertEquals("$it", "interrupted", downloadErrorCode(it)) }
    }

    @Test fun aDownloadHasFiveTriesAndGetsThemBackWhenItIsForgotten() {
        assertEquals(
            "Each wait is ten seconds longer, and the fifth try is the last",
            listOf(10_000L, 20_000L, 30_000L, 40_000L, null),
            List(DownloadRetry.TRIES) { DownloadRetry.waitForAnother("song", random = HalfRandom) }
        )
        DownloadRetry.forget("song")
        assertEquals(10_000L, DownloadRetry.waitForAnother("song", random = HalfRandom))
        assertEquals(
            "Each song has its own tries",
            10_000L,
            DownloadRetry.waitForAnother("another song", random = HalfRandom)
        )
        DownloadRetry.forget("song")
        DownloadRetry.forget("another song")
    }
}
