package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import io.github.yyan115.opentune.playback.SongLoadPolicy
import java.io.EOFException
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** How often the player library loads a part of a song again before the song fails. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SongLoadPolicyTest {
    private val policy = SongLoadPolicy(HalfRandom)

    /** The waits after each of the first nine failures in a row, or null for no further load. */
    private fun waits(address: String, error: IOException): List<Long?> = (1..9).map { count ->
        val load = LoadEventInfo.Builder(1, DataSpec(Uri.parse(address)), 0).build()
        policy.getRetryDelayMsFor(
            LoadErrorInfo(load, MediaLoadData(C.DATA_TYPE_MEDIA), error, count)
        ).takeIf { it != C.TIME_UNSET }
    }

    // Fixes: Playback stopping at a song file that cannot be read
    @Test fun onlyAFailureThatCanPassLoadsAgainAndEightTimesAtMost() {
        val again = listOf<Long?>(0, 1_000, 2_000, 3_000, 4_000, 5_000, 5_000, 5_000, 5_000)
        val never = List<Long?>(9) { null }
        val stream = "https://example.com/song.flac"
        assertEquals("A stream that is cut off", again, waits(stream, EOFException()))
        for (file in listOf("file:///music/song.m4a", "content://media/song")) {
            assertEquals("$file ends too early", never, waits(file, EOFException()))
            assertEquals("$file, a failed read", again, waits(file, IOException("I/O error")))
        }
        assertEquals(8, policy.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA))
    }

    @Test fun aStreamLoadsAgainAfterTheWaitOfTheServerUpToHalfAMinute() {
        val rows = mapOf(1 to 1_000L, 7 to 7_000L, 29 to 29_000L, 30 to 30_000L, 31 to null)
        for ((seconds, wait) in rows) {
            val busy = HttpDataSource.InvalidResponseCodeException(
                503,
                null,
                null,
                mapOf("Retry-After" to listOf("$seconds")),
                DataSpec(Uri.parse("https://example.com/song.flac")),
                ByteArray(0)
            )
            val waits = waits("https://example.com/song.flac", busy)
            assertEquals("$seconds s, first load", wait, waits.first())
            assertEquals("$seconds s, every load", wait == null, waits.all { it == null })
        }
    }
}
