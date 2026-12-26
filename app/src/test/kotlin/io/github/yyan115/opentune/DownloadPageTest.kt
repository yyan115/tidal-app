package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A network that asks for a login answers one request of a download with its page. The download
 * takes the page for no part of the song, tries again and saves the whole song.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadPageTest {
    private fun problems(segments: Boolean, names: List<String>): List<String> =
        DownloadStage(segments, picked = false, renames = true).use { stage ->
            names.flatMap { name ->
                stage.clear()
                stage.queue()
                stage.pages.add(name)
                stage.run()
                assertTrue("$name: ${stage.log()}", stage.saved)
                stage.wrong().map { "$name: $it" }
            }
        }

    // Fixes: Login page of a network saved as a song
    @Test fun aPageInPlaceOfAnyPartOfASongIsNotSavedWithIt() {
        assertEquals(
            emptyList<String>(),
            problems(segments = true, listOf("init.mp4", "seg1.m4s", "seg2.m4s")) +
                problems(segments = false, listOf("song.m4a"))
        )
    }
}
