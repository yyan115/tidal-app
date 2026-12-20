package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.data.EarlierDownloads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The jobs of version 0.8.4 carry their song and their place in the queue as tags. The words of the tags are the ones that version wrote. */
@UnstableApi
class EarlierDownloadsTest {
    private val tags =
        setOf(
            "audio-download",
            "track:77640617",
            "order:0000001797000000123",
            "io.github.yyan115.opentune.data.DownloadWorker"
        )

    @Test fun theSongAndThePlaceAreReadFromTheTags() {
        assertEquals("77640617", EarlierDownloads.trackIdOf(tags))
        assertEquals(1_797_000_000_123L, EarlierDownloads.orderOf(tags))
    }

    @Test fun aJobOfAVersionWithoutAnOrderHasNone() {
        assertNull(EarlierDownloads.orderOf(setOf("audio-download", "track:1")))
        assertNull(EarlierDownloads.trackIdOf(setOf("audio-download")))
    }
}
