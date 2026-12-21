package io.github.yyan115.opentune

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every page with a list of songs and a cover has the Download button in the row of Play and
 * Shuffle: an album, and a mix or a radio, which TIDAL sends as a mix.
 */
class PageDownloadRulesTest {
    private val source = File(
        "src/main/kotlin/io/github/yyan115/opentune/ui/PageScreens.kt"
    ).readText()

    private fun body(function: String): String {
        val start = source.indexOf("private fun $function(")
        assertTrue("$function is not found", start >= 0)
        val next = Regex("""\n(private )?fun """).find(source, start + 10)?.range?.first
        return source.substring(start, next ?: source.length)
    }

    @Test fun anAlbumPageHasTheDownloadButton() {
        assertTrue("DownloadAllButton(" in body("AlbumHeaderRow"))
    }

    @Test fun aMixOrRadioPageHasTheDownloadButtonOfTheAlbumPage() {
        val mix = body("MixHeaderRow")
        assertTrue("The button is in the row of actions", "DownloadAllButton(" in mix)
        assertTrue("It downloads the songs of the page", "onDownload = ctx.vm::downloadAll" in mix)
        assertTrue("It takes them from the list of the page", "firstTracks(page)" in mix)
    }
}
