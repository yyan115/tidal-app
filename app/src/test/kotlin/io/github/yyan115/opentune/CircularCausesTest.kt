package io.github.yyan115.opentune

import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DownloadRetry
import io.github.yyan115.opentune.playback.PlaybackFailures
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Two errors can name each other as their cause. What reads the causes of an error comes to its
 * answer for such a pair as well.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class CircularCausesTest {
    private val error: IOException = IOException("the outer one").apply {
        initCause(IllegalStateException("the inner one", this))
    }

    private fun playback() = PlaybackException(
        "The song stopped.",
        error,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED
    )

    @Test(timeout = 20_000)
    fun theDebugLogDescribesFourErrors() {
        val text = DebugLog.describe(error)
        assertEquals(2, Regex("the outer one").findAll(text).count())
        assertEquals(2, Regex("the inner one").findAll(text).count())
    }

    @Test(timeout = 20_000)
    fun aDownloadKnowsThatItsStorageIsFine() = assertFalse(DownloadRetry.storageFailed(error))

    @Test(timeout = 20_000)
    fun aDownloadKnowsThatItsStorageIsNotFull() = assertFalse(DownloadRetry.storageFull(error))

    @Test(timeout = 20_000)
    fun aDownloadIsTriedAgain() = assertTrue(DownloadRetry.passes(error))

    @Test(timeout = 20_000)
    fun aPlayerErrorIsNoLostConnection() = assertFalse(PlaybackFailures.isNoConnection(playback()))
}
