package io.github.yyan115.opentune

import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.StreamInfo
import io.github.yyan115.opentune.core.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The format and the gains of a stream are kept by the id of its song while the song can be read
 * again, and a day of play names thousands of songs.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SongsTheAppKnowsTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    // Fixes: Memory growing with every song that played in a queue
    @Test fun theFormatsAndTheGainsOfTheSongsUsedLastStay() {
        val stream = StreamInfo(
            dashManifest = "<MPD/>",
            mimeType = MimeTypes.APPLICATION_MPD,
            codec = "flac",
            quality = "HI_RES_LOSSLESS"
        )
        repeat(QUEUE) { val _ = app.sources.item(Track("$it", "Song", "Artist"), stream) }
        val formats = (0 until QUEUE).count { app.sources.quality("$it") != null }
        val gains = (0 until QUEUE).count { app.sources.gains("$it") != null }
        assertEquals(LAST to LAST, formats to gains)
        assertNotNull(app.sources.gains("${QUEUE - 1}"))
    }

    // The song that plays is read again and again, so it is not the one that goes first.
    @Test fun aSongThatIsReadStaysWhenTheOldestOfTheOthersGo() {
        val stream = StreamInfo(
            dashManifest = "<MPD/>",
            mimeType = MimeTypes.APPLICATION_MPD,
            codec = "flac",
            quality = "HI_RES_LOSSLESS"
        )
        fun name(id: String) {
            val _ = app.sources.item(Track(id, "Song", "Artist"), stream)
        }
        name("read")
        repeat(LAST - 1) { name("$it") }
        assertNotNull(app.sources.gains("read"))
        assertNotNull(app.sources.quality("read"))
        name("one more")
        assertNotNull("The gains of the song that was read", app.sources.gains("read"))
        assertNotNull("The format of the song that was read", app.sources.quality("read"))
        assertNull("The oldest song", app.sources.gains("0"))
    }

    private companion object {
        /** The songs whose format and gains the app knows, and a long queue of songs. */
        const val LAST = 100
        const val QUEUE = 10_000
    }
}
