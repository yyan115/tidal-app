package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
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
    private val policy = SongLoadPolicy()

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
}
