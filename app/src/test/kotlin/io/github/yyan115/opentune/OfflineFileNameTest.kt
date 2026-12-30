package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.wellFormed
import io.github.yyan115.opentune.data.OfflineExporter
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The name of the file that a download becomes: up to 160 signs, then the extension. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class OfflineFileNameTest {
    private val exporter = OfflineExporter(ApplicationProvider.getApplicationContext<OpenTuneApp>())
    private val emoji = String(Character.toChars(0x1F600))

    private fun name(artist: String, title: String) =
        exporter.fileName(Track("1", title, artist), "flac")

    // Fixes: Name of a downloaded file cut inside an emoji
    @Test fun aNameThatIsCutNeverEndsInHalfASign() {
        // The name is "A - " and the title, so the emoji starts at the 160th char of the name.
        val cut = name("A", "x".repeat(155) + emoji).removeSuffix(".flac")
        assertEquals("A - " + "x".repeat(155), cut)
    }

    @Test fun aSignThatEndsAtTheLimitStaysInTheName() {
        val title = "x".repeat(154) + emoji
        assertEquals("A - $title.flac", name("A", title))
    }

    @Test fun aNameOfUpTo160CharsIsNotCut() {
        for (length in listOf(4, 5, 159, 160)) {
            val title = "t".repeat(length - 4)
            // A space at the end of the name is trimmed.
            assertEquals("$length chars", "A - $title".trim() + ".flac", name("A", title))
        }
        assertEquals(160 + ".flac".length, name("A", "t".repeat(1_000)).length)
    }

    // Fixes the kind (table): Name of a downloaded file cut inside an emoji
    @Test fun everyCutOfAnEmojiTitleEndsAfterAWholeSign() {
        for (before in 150..170) {
            val cut = name("A", "x".repeat(before) + emoji.repeat(3)).removeSuffix(".flac")
            assertEquals("$before", cut.wellFormed(), cut)
            check(cut.length in 159..160) { "$before: ${cut.length} chars" }
        }
    }

    // Fixes: Downloads by artists such as .38 Special hidden in a chosen folder
    @Test fun aNameOfAFileNeverStartsWithADot() {
        assertEquals("_38 Special - Title.flac", name(".38 Special", "Title"))
        assertEquals("__Artist - Title.flac", name("..Artist", "Title"))
    }

    // Fixes the kind (table): Downloads by artists such as .38 Special hidden in a chosen folder
    @Test fun noArtistOrTitleHidesAFile() {
        val starts = listOf(".", "..", "...", " .", ". .", "\t.")
        for (start in starts) {
            val name = name("${start}Artist", "Title")
            assertEquals("$start: $name", false, name.startsWith("."))
            assertEquals("The rest stays", true, name.endsWith("Artist - Title.flac"))
        }
    }

    @Test fun aHalfOfASignThatTheServiceSentIsNotWrittenToTheName() {
        val unreadable = Char(0xFFFD)
        assertEquals(
            "A - ends in half $unreadable.flac",
            name("A", "ends in half " + emoji.first())
        )
    }
}
