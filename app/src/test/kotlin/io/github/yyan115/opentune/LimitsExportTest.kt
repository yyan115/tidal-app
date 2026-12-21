package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.OfflineExporter
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The name of a file that a download becomes: up to 160 signs, then the extension. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class LimitsExportTest {
    private val exporter get() = OfflineExporter(
        ApplicationProvider.getApplicationContext<OpenTuneApp>()
    )

    private fun name(artist: String, title: String) = exporter.fileName(
        Track("1", title, artist),
        "flac"
    )

    @Test fun aFileNameHasUpToOneHundredSixtySigns() {
        // The name is the artist, a hyphen with a space on each side, and the title.
        for (length in listOf(4, 5, 159, 160, 161, 1_000)) {
            val title = "t".repeat(length - 4)
            val expected = ("A - " + title).trim().take(160) + ".flac"
            assertEquals("$length signs", expected, name("A", title))
        }
    }
}
