package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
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
 * thin line shows only how far a download or a song is. A page says that nothing is there, or
 * counts something, only when it knows it.
 */
@UnstableApi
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

    /** The name of the function that holds the character at [index] of [code]. */
    private fun functionAround(code: String, index: Int): String =
        Regex("""(?m)^(?:@?\w+ )*fun (?:\w+\.)?(\w+)\(""")
            .findAll(code.substring(0, index)).lastOrNull()?.groupValues?.get(1).orEmpty()

    private fun placesOf(name: String, code: String): List<Place> =
        Regex("(?<![A-Za-z0-9_])$name\\(").findAll(code).filterNot {
            code.substring(0, it.range.first).endsWith("fun ")
        }.map { call ->
            Place(
                functionAround(code, call.range.first),
                "line ${SourceText.lineAt(code, call.range.first)}"
            )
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

    /**
     * What the functions say outside of insteadOfRows, each with how they know that nothing is
     * there. A list without rows takes the text from insteadOfRows, which shows it only for a list
     * that the app has.
     */
    private val knownToBeEmpty = mapOf(
        "AvoidRepeatsContent says repeats_none" to "the list is null while it loads",
        "CreditsSheet says credits_none" to "the credits neither load nor failed",
        "DownloadQueuePage says downloads_queue_empty" to "the queue was read",
        "EqualizerSheet says eq_unavailable" to "Android answers before the sheet is drawn",
        "LibraryContent says mixes_none" to "without an account there are no mixes",
        "ListenContent says home_empty_title" to "the library was read",
        "LyricsPanel says lyrics_none" to "the lyrics have a status for each case",
        "MoveToFolderDialog says folder_none_hint" to "the status of the folders picks the text",
        "OnDeviceScreen says device_empty_title" to "the library and the queue were read",
        "OnDeviceScreen says device_filter_empty" to "the filter leaves none of the rows",
        "PageScreenContent says page_empty_title" to "the page of TIDAL is there",
        "QueueSheet says queue_empty_title" to "the sheet opens from the song that plays",
        "SearchScreen says search_no_results" to "TIDAL answered for this text",
        "SearchScreen says search_no_tracks" to "the device and TIDAL answered for this text",
        "SearchScreen says search_none" to "the device and TIDAL answered for this text",
        "StatisticsContent says stats_empty" to "the numbers are null while they load"
    )

    /** Texts that sound the same and say nothing of what a page or a list holds. */
    private val aboutSomethingElse = setOf(
        "error_no_connection",
        "library_no_matches",
        "notify_artist_empty",
        "notify_mix_empty",
        "notify_no_radio_artist",
        "notify_no_radio_track",
        "notify_nothing_found",
        "repeats_error_empty",
        "settings_privacy_text",
        "widget_nothing_playing"
    )

    /** The texts that say that a page, a list or a sheet has nothing, by their names. */
    private fun nothingThere(): Set<String> {
        val words = Regex("""^(No|Nothing)\b|\bis empty\b|\bbe empty\b|\byet$|\bhas no\b""")
        return Regex("""<string name="(\w+)"[^>]*>([^<]*)</string>""")
            .findAll(File("src/main/res/values/strings.xml").readText())
            .filter { words.containsMatchIn(it.groupValues[2]) }
            .map { it.groupValues[1] }.toSet() - aboutSomethingElse
    }

    private fun id(name: String) = R.string::class.java.getField(name).getInt(null)

    /** Where [code] says one of [texts] outside of insteadOfRows. */
    private fun claims(code: String, texts: Set<String>): List<String> =
        Regex("""R\.string\.(\w+)""").findAll(code).filter { text ->
            text.groupValues[1] in texts &&
                blocksAround(code, text.range.first).none { it.startsWith("insteadOfRows(") }
        }.map { "${functionAround(code, it.range.first)} says ${it.groupValues[1]}" }.toList()

    // Fixes the kind (rule): Library and playlist folders shown as empty when they could not load
    @Test fun aPageSaysThatNothingIsThereOnlyWhenItKnowsThat() {
        val texts = nothingThere()
        assertTrue("The texts are not found, only $texts", texts.size > 15)
        assertEquals(
            "A list without rows shows insteadOfRows, which asks whether the app has the list. " +
                "Another place goes into the list of this test with how it knows",
            knownToBeEmpty.keys.sorted(),
            sources.flatMap { claims(code(it), texts) }.distinct().sorted()
        )
    }

    @Test fun theScreenTestsLookForEveryTextThatSaysThatNothingIsThere() {
        val missing = nothingThere().filter { id(it) !in NothingThere.texts }
        assertEquals("Add these to NothingThere, or name them here", emptyList<String>(), missing)
    }

    /** The functions that count something, each with how the number is known when it shows. */
    private val counts = mapOf(
        "AlbumHeaderRow" to "it comes with the page, and a zero is left out",
        "DetailScreen" to "it is null until the library or the songs give it",
        "DownloadAllButton" to "it counts the songs that the question is about",
        "DownloadCard" to "a zero is left out",
        "FolderRow" to "TIDAL sends it with the folder",
        "OnDeviceScreen" to "the library keeps it with the folder, and a scan that runs says so",
        "OpenTuneRoot" to "the question shows only with downloads to cancel",
        "PlaylistListRow" to "the library keeps it with the playlist",
        "SleepTimerSheet" to "it is a choice and counts no content",
        "StatisticsContent" to "it is a choice and counts no content",
        "StatisticsLists" to "the numbers were read",
        "TrackListTitle" to "it is null while the app does not know the list",
        "repeatWindowText" to "it is a setting and counts no content"
    )

    @Test fun everyNumberOnAPageIsKnownWhenItShows() {
        val found = sources.flatMap { placesOf("pluralStringResource", code(it)) }
            .map { it.function }.toSet()
        assertEquals(
            "A number is not shown before it is known, and a zero says that nothing is there. " +
                "List a new one with how it is known",
            counts.keys.sorted(),
            found.sorted()
        )
    }

    /** The parts that wait and are no screen of the catalog, each with the test that shows them. */
    private val drawnElsewhere = mapOf(
        "LyricsPanel" to "LoadingIndicatorTest shows it alone, as a part of the player",
        "VideoPlayerOverlay" to "VideoLifecycleTest plays a video, which a still screen cannot"
    )

    @Test fun theCatalogShowsEveryScreenThatWaitsWithoutItsContent() {
        val waiting = sources.filterNot { it.name in setOf("LoadingArea.kt", "ListStatus.kt") }
            .flatMap { file ->
                listOf("LoadingArea", "loadingItem", "insteadOfRows").flatMap {
                    placesOf(it, code(file))
                }
            }.map { it.function }.toSet() - drawnElsewhere.keys
        assertTrue("The screens that wait are not found: $waiting", waiting.size > 10)
        val unknown = ScreenCatalog.cases().filterNot { it.known }.map { it.screen }.toSet()
        // A screen that reads its content hands it to a function with the same name for the rest.
        val missing = waiting.filter { function ->
            unknown.none { it.startsWith(function.removeSuffix("Content")) }
        }
        assertTrue("Add their states while they load to the catalog: $missing", missing.isEmpty())
    }

    @Test fun theRulesFindATextThatClaimsTooMuch() {
        fun page(body: String) = "@Composable\nfun SomePage(rows: List<String>) {\n    $body\n}\n"
        val texts = setOf("folder_empty")
        val text = "Text(stringResource(R.string.folder_empty))"
        val wrong = "LazyColumn { if (rows.isEmpty()) { item { $text } } }"
        assertEquals(listOf("SomePage says folder_empty"), claims(page(wrong), texts))
        val right = "LazyColumn { insteadOfRows(status, { load() }) { $text } }"
        assertEquals(emptyList<String>(), claims(page(right), texts))
        assertEquals(emptyList<String>(), claims(page(wrong), setOf("other")))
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
