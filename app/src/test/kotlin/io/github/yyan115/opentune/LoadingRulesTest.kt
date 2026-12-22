package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.SearchResult
import io.github.yyan115.opentune.core.SourceText
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.shows
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A page that waits for its content shows the round spinner in the middle of its empty area, and a
 * thin line shows only how far a download or a song is.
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

    /**
     * The functions that draw a spinner themselves, each with what the spinner stands for there. A
     * page that waits is none of them. It shows LoadingArea, or loadingItem in a list, so that its
     * spinner has the size and the place of the others.
     */
    private val drawsASpinner = mapOf(
        "LoadingArea" to "the middle of the area of every page that waits",
        "SigningIn" to "the cover of the whole screen while the sign-in finishes, with its caption",
        "LoadMore" to "the text of the button that loads more of a list",
        "MiniPlayer" to "the icon of its play button while the song loads",
        "PlayControl" to "the icon of the play button while the song loads",
        "PlayerAction" to "the icon of an action of the player that runs",
        "ScrobbleDialog" to "the text of the button that checks the token"
    )

    /** What a rule finds in one source: the place, and the name of the function around it. */
    private class Place(val function: String, val text: String) {
        override fun toString() = "$function, $text"
    }

    private fun code(file: File) = SourceText.code(file.readText())

    private fun placesOf(name: String, code: String): List<Place> =
        Regex("(?<![A-Za-z0-9_])$name\\(").findAll(code).filterNot {
            code.substring(0, it.range.first).endsWith("fun ")
        }.map { call ->
            val function = Regex("""(?m)^(?:@?\w+ )*fun (?:\w+\.)?(\w+)\(""")
                .findAll(code.substring(0, call.range.first)).lastOrNull()?.groupValues?.get(1)
            Place(function.orEmpty(), "line ${SourceText.lineAt(code, call.range.first)}")
        }.toList()

    /** The calls whose blocks are open at [index] of [code], from the inside to the outside. */
    private fun blocksAround(code: String, index: Int): List<String> {
        val blocks = mutableListOf<String>()
        var depth = 0
        for (i in index - 1 downTo 0) {
            if (code[i] == '}') depth++
            if (code[i] == '{' && --depth < 0) {
                depth = 0
                blocks += callBefore(code, i)
            }
        }
        return blocks
    }

    /** The call that the block at [open] belongs to, with its arguments. */
    private fun callBefore(code: String, open: Int): String {
        val end = code.substring(0, open).trimEnd().length
        var start = end
        var depth = 0
        while (start > 0) {
            val sign = code[start - 1]
            if (sign == ')') depth++
            if (sign == '(') depth--
            val inTheName = sign.isLetterOrDigit() || sign in "_()"
            if (depth < 0 || (depth == 0 && !inTheName)) break
            start--
        }
        return code.substring(start, end)
    }

    /**
     * The calls of LoadingArea in [code] that do not have the whole empty area of their page: in an
     * item of a list or in a column that scrolls, which have no height to fill, or with a distance
     * or a size of their own.
     */
    private fun areasOutOfPlace(code: String): List<String> {
        val row = Regex("""^(item|items|itemsIndexed|stickyHeader)\b""")
        val ownPlace = Regex("""\b(padding|offset|size|height|heightIn|align|wrapContent\w+)\(""")
        return Regex("(?<![A-Za-z0-9_])LoadingArea\\(").findAll(code).filter { call ->
            val arguments = SourceText.find(code.substring(call.range.first), "LoadingArea").first()
            ownPlace.containsMatchIn(arguments.text) ||
                blocksAround(code, call.range.first).any { block ->
                    row.containsMatchIn(block) || "verticalScroll(" in block
                }
        }.map { "line ${SourceText.lineAt(code, it.range.first)}" }.toList()
    }

    // Fixes: Loading indicator at the top of a page that is still empty
    // Fixes the kind (rule): Loading indicator at the top of a page that is still empty
    @Test fun aPageThatWaitsNeverDrawsASpinnerOfItsOwn() {
        val own = sources.associate { file ->
            file.name to placesOf("Spinner", code(file)).filter { it.function !in drawsASpinner }
        }.filterValues { it.isNotEmpty() }
        assertTrue(
            "A page that waits shows LoadingArea, or loadingItem in a list. A new button that " +
                "shows a spinner while it works goes into the list of this test: $own",
            own.isEmpty()
        )
    }

    @Test fun everyFunctionOfTheListDrawsASpinner() {
        val found = sources.flatMap { placesOf("Spinner", code(it)) }.map { it.function }.toSet()
        assertEquals("These draw none any more", emptySet<String>(), drawsASpinner.keys - found)
    }

    @Test fun theAreaThatWaitsIsTheWholeEmptyAreaOfThePage() {
        val area = sources.first { it.name == "LoadingArea.kt" }
        val waiting = sources.filter { it != area }.associate {
            it.name to areasOutOfPlace(code(it))
        }
        assertTrue(
            "In a list the page shows loadingItem, and elsewhere LoadingArea fills the space " +
                "that the page has left: $waiting",
            waiting.values.all { it.isEmpty() }
        )
        assertTrue(
            "A list shows the same area as the other pages",
            SourceText.holds(
                code(area).substringAfter("fun LazyListScope.loadingItem"),
                "LoadingArea("
            )
        )
    }

    @Test fun theRulesFindASpinnerThatIsNotInTheMiddle() {
        fun page(body: String) = "@Composable\nfun SomePage(text: String?) {\n    $body\n}\n"
        val spinner = placesOf("Spinner", page("Box(Modifier.padding(64.dp)) { Spinner() }"))
        assertEquals("SomePage", spinner.single().function)
        for (body in listOf(
            "LazyColumn { item { LoadingArea() } }",
            "LazyColumn { item(\"state\") { if (text == null) { LoadingArea() } } }",
            "Column(Modifier.verticalScroll(rememberScrollState())) { LoadingArea() }",
            "LoadingArea(Modifier.padding(64.dp))",
            "LoadingArea(Modifier.fillMaxWidth().height(120.dp))"
        )) {
            assertEquals(body, listOf("line 3"), areasOutOfPlace(page(body)))
        }
        for (body in listOf(
            "if (text == null) { LoadingArea() } else { Column { Text(text) } }",
            "Column { item { Text(text) }; LoadingArea(Modifier.weight(1f)) }",
            "LoadingArea(color = Color.White)"
        )) {
            assertEquals(body, emptyList<String>(), areasOutOfPlace(page(body)))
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
