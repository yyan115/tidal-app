package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.SearchResult
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.shows
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A page that waits for its content shows the round spinner, and a thin line shows only how far a
 * download or a song is.
 */
class LoadingRulesTest {
    private val sources = File("src/main/kotlin/io/github/yyan115/opentune/ui").listFiles { f ->
        f.extension == "kt"
    }.orEmpty()

    private val track = Track("1", "Song", "Artist", "Album")
    private val release = Release("2", "Album", "Artist", null)

    @Test fun theSourcesAreFound() {
        assertTrue("Found ${sources.size} files", sources.size > 20)
    }

    @Test fun everyThinLineShowsHowFarSomethingIs() {
        val lines = sources.flatMap { file ->
            val text = file.readText()
            Regex("""LinearProgressIndicator\(""").findAll(text).map {
                file.name to text.substring(it.range.last + 1).take(60)
            }
        }
        assertTrue("The thin lines are not found", lines.isNotEmpty())
        val waiting = lines.filterNot { it.second.trimStart().startsWith("progress") }
        assertTrue(
            "A line without progress waits for content, and the page shows the spinner: $waiting",
            waiting.isEmpty()
        )
    }

    @Test fun theSpinnerOfAWaitingPageHasTheSizeAndTheColourOfTheOthers() {
        val places = mapOf(
            "Components.kt" to "fun LazyListScope.loadingItem",
            "DebugLogPage.kt" to "fun DebugLogContent"
        )
        for ((name, start) in places) {
            val text = sources.first { it.name == name }.readText()
            val body = text.substring(text.indexOf(start))
            assertTrue("The page in $name calls Spinner() with its defaults", "Spinner()" in body)
        }
    }

    @Test fun theTopTabShowsAnyRowOfTheResult() {
        assertFalse(SearchResult().shows(0, emptyList()))
        assertTrue(SearchResult(topTrack = track).shows(0, emptyList()))
        assertTrue(SearchResult(topRelease = release).shows(0, emptyList()))
        assertTrue(SearchResult().shows(0, listOf(track)))
        assertTrue(SearchResult(videos = listOf(release)).shows(0, emptyList()))
    }

    @Test fun eachOtherTabShowsOnlyItsOwnRows() {
        val result = SearchResult(albums = listOf(release), playlists = listOf(release))
        assertFalse("tracks", result.shows(1, emptyList()))
        assertTrue("albums", result.shows(2, emptyList()))
        assertFalse("artists", result.shows(3, emptyList()))
        assertTrue("playlists", result.shows(4, emptyList()))
        assertFalse("videos", result.shows(5, emptyList()))
        assertTrue("tracks of the device", SearchResult().shows(1, listOf(track)))
    }
}
