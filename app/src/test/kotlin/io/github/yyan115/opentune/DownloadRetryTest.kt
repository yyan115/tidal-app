package io.github.yyan115.opentune

import android.database.sqlite.SQLiteFullException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import io.github.yyan115.opentune.core.ProtectedStreamException
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.data.DownloadFolderUnavailableException
import io.github.yyan115.opentune.data.DownloadRetry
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

    @Test fun anErrorThatStaysIsNotTriedAgain() {
        listOf(
            DownloadFolderUnavailableException(),
            FileNotFoundException("gone"),
            Cache.CacheException("The cache cannot be written."),
            IOException("write failed: ENOSPC (No space left on device)"),
            IOException("The write failed.", IOException("ENOSPC")),
            ProtectedStreamException(),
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
