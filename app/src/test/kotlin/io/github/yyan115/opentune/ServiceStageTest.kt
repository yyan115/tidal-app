package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The songs that the stage of the service tests writes. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ServiceStageTest {
    private fun length(song: Track) = File(checkNotNull(Uri.parse(song.localUri).path)).length()

    @Test fun songsOfAnotherLengthLeaveTheSongsFromBefore() {
        val stage = ServiceStage()
        val short = stage.songs(1, seconds = 1).single()
        val before = length(short)
        val long = stage.songs(1, seconds = 2).single()
        assertEquals("the song of one second", before, length(short))
        assertEquals("the song of two seconds", 2 * before - WAV_HEADER, length(long))
    }

    private companion object {
        const val WAV_HEADER = 44
    }
}
