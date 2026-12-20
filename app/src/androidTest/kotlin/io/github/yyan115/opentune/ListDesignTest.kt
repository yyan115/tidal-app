package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.LibraryScreen
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.NextInQueue
import io.github.yyan115.opentune.ui.NowPlayingScreen
import io.github.yyan115.opentune.ui.OnDeviceScreen
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PlaybackState
import io.github.yyan115.opentune.ui.PlayerSheet
import io.github.yyan115.opentune.ui.TaggedTitle
import io.github.yyan115.opentune.ui.TrackRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Where the small controls of a list stand. The sort button, the actions on the title of a list and the menu buttons of its rows form one column.
 * The AI tag stands after the title, in a row and in the full player, and nothing else of a marked song moves.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class ListDesignTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private fun songs(count: Int, onDevice: Boolean = false) = (1..count).map {
        Track(
            "design$it",
            "Design song $it",
            "Design artist",
            "Album",
            "album",
            localUri = if (onDevice) "content://design/$it" else null
        )
    }
    private fun show(content: @Composable (MainViewModel) -> Unit) {
        val vm = model
        compose.setContent { OpenTuneTheme("light") { content(vm) } }
    }
    private fun centreX(node: SemanticsNode) = node.boundsInRoot.center.x
    private fun bounds(tag: String) =
        compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    @Test fun theSortButtonTheActionsOfTheTitleAndTheMenuButtonsOfTheSavedTracksFormOneColumn() {
        show { vm ->
            LibraryScreen(
                AppState(
                    signedIn = true,
                    settings = Settings(welcomeDone = true),
                    favorites = songs(6)
                ),
                vm,
                {
                },
                {},
                {},
                0,
                {}
            )
        }
        val sort =
            centreX(
                compose.onNode(
                    hasContentDescription("Sort by", substring = true)
                ).fetchSemanticsNode()
            )
        val download = bounds("download-all").center.x
        val menu =
            centreX(
                compose.onNodeWithContentDescription(
                    "Options for Design song 1"
                ).fetchSemanticsNode()
            )
        assertEquals("The sort button stands above the Download icon", download, sort, 1f)
        assertEquals("The Download icon stands above the menu button of a row", menu, download, 1f)
        val shuffle = bounds("shuffle-all")
        val title = bounds("track-count")
        assertEquals(
            "Shuffle and Download stand at one height",
            bounds("download-all").center.y,
            shuffle.center.y,
            1f
        )
        assertEquals(
            "The icons stand on the line of the title",
            title.center.y,
            shuffle.center.y,
            2f
        )
        assertTrue(
            "Shuffle stands before Download",
            shuffle.right <= bounds("download-all").left + 1f
        )
    }

    @Test fun theSortButtonTheShuffleIconAndTheMenuButtonsOfTheDeviceFormOneColumn() {
        show { vm ->
            OnDeviceScreen(
                AppState(
                    settings = Settings(welcomeDone = true),
                    local = songs(6, onDevice = true)
                ),
                vm,
                {
                },
                {},
                {},
                {},
                {},
                {}
            )
        }
        compose.onNodeWithTag("device-list").performScrollToNode(hasText("Design song 1"))
        val sort =
            centreX(
                compose.onNode(
                    hasContentDescription("Sort by", substring = true)
                ).fetchSemanticsNode()
            )
        val shuffle = bounds("shuffle-all").center.x
        val menu =
            centreX(
                compose.onNodeWithContentDescription(
                    "Options for Design song 1"
                ).fetchSemanticsNode()
            )
        assertEquals("The sort button stands above the Shuffle icon", shuffle, sort, 1f)
        assertEquals("The Shuffle icon stands above the menu button of a row", menu, shuffle, 1f)
        compose.onAllNodesWithTag("download-all").assertCountEquals(0)
    }

    @Test fun theActionsOfTheTitleAreThereBeforeTheListAndDimmedWhileTheyHaveNothingToDo() {
        show { vm ->
            LibraryScreen(AppState(signedIn = true, settings = Settings(welcomeDone = true)), vm, {
            }, {}, {}, 0, {})
        }
        compose.onNodeWithTag("shuffle-all").assertExists().assertIsNotEnabled()
        compose.onNodeWithTag("download-all").assertExists().assertIsNotEnabled()
    }

    /** The layout of the text of [node]. */
    private fun layoutOf(node: SemanticsNode): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        return layouts.first()
    }

    /** The middle of the first line of the text of [node], from the top of the screen. */
    private fun firstLineCentre(node: SemanticsNode): Float = layoutOf(node).let {
        node.boundsInRoot.top +
            (it.getLineTop(0) + it.getLineBottom(0)) / 2f
    }

    private fun words(text: String) =
        compose.onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode()
    private fun tag(name: String = "ai-tag") = compose.onNodeWithTag(
        name,
        useUnmergedTree = true
    ).assertIsDisplayed().fetchSemanticsNode().boundsInRoot

    /** Where the first character of [title] starts on the screen. */
    private fun firstCharacter(title: SemanticsNode) =
        layoutOf(title).getBoundingBox(0).translate(title.boundsInRoot.topLeft)

    /** The tag [name] stands on the first line of the title [text], directly before its first word. */
    private fun assertTheTagStandsBefore(text: String, name: String = "ai-tag") {
        val title = words(text)
        val tag = tag(name)
        assertEquals(
            "The middle of the tag is the middle of the first line of the title",
            firstLineCentre(title),
            tag.center.y,
            2f
        )
        val gap = firstCharacter(title).left - tag.right
        assertTrue(
            "The tag stands before the first word with a small gap, not $gap",
            gap in 0f..with(compose.density) { 8.dp.toPx() }
        )
    }

    private fun player(track: Track): @Composable (MainViewModel) -> Unit = { vm ->
        val scope = rememberCoroutineScope()
        val state =
            AppState(
                settings = Settings(welcomeDone = true),
                playback = PlaybackState(
                    queue = listOf(track),
                    index = 0,
                    playing = true,
                    duration = 200_000,
                    quality = "FLAC · 16-bit · 44.1 kHz"
                )
            )
        NowPlayingScreen(state, vm, remember { PlayerSheet(true, scope) }, {}, {}, {}, {})
    }

    private fun artistNode() =
        compose.onNode(hasTestTag("player-artist"), useUnmergedTree = true).fetchSemanticsNode()

    private val longTitle =
        "A marked song with a title that goes on and on, far past the end of any line of a " +
            "phone, and then a good deal further still"

    @Test fun theAiTagOfTheFullPlayerStandsBeforeTheTitle() {
        show(player(Track("ai1", "Marked song", "Marked artist", "Album", "album", ai = true)))
        compose.waitForIdle()
        assertTheTagStandsBefore("Marked song")
        assertTrue(
            "The tag is above the line of the artist",
            tag().bottom <= artistNode().boundsInRoot.top
        )
    }

    @Test fun theNextSongOfTheFullPlayerHasItsTag() {
        show {
            Column {
                NextInQueue(
                    Track("next", "The next song", "Artist", "Album", "album", explicit = true)
                )
            }
        }
        compose.waitForIdle()
        assertTheTagStandsBefore("The next song", "explicit-tag")
    }

    @Test fun aTitleOfTheFullPlayerThatIsCutHasItsTagsOnTheFirstLine() {
        show(
            player(
                Track(
                    "ai2",
                    longTitle,
                    "Marked artist",
                    "Album",
                    "album",
                    explicit = true,
                    ai = true
                )
            )
        )
        compose.waitForIdle()
        assertEquals(2, layoutOf(words(longTitle)).lineCount)
        assertTheTagStandsBefore(longTitle)
        assertTrue("E stands before AI", tag("explicit-tag").right <= tag().left)
        assertTrue(
            "The second line starts under the tags",
            layoutOf(
                words(longTitle)
            ).getBoundingBox(layoutOf(words(longTitle)).getLineStart(1)).left <
                firstCharacter(words(longTitle)).left - words(longTitle).boundsInRoot.left
        )
    }

    @Test fun aRowWhoseTitleIsCutKeepsItsTagsAndStopsBeforeTheMenuButton() {
        show {
            TrackRow(
                Track(
                    "ai3",
                    longTitle,
                    "Marked artist",
                    explicit = true,
                    ai = true
                ),
                onPlay = {
                },
                onMenu = {}
            )
        }
        compose.waitForIdle()
        assertEquals(1, layoutOf(words(longTitle)).lineCount)
        assertTheTagStandsBefore(longTitle)
        assertTrue(
            "The title stops before the menu button",
            words(longTitle).boundsInRoot.right <=
                compose.onNodeWithContentDescription(
                    "Options for $longTitle"
                ).fetchSemanticsNode().boundsInRoot.left +
                1f
        )
    }

    @Test fun aFirstWordThatHasNoRoomBesideTheTagsStartsUnderThem() {
        val word = "Honorificabilitudinitatibus"
        show {
            Box(Modifier.width(190.dp)) {
                TaggedTitle(
                    word,
                    explicit = true,
                    ai = true,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2
                )
            }
        }
        compose.waitForIdle()
        assertEquals("The word is not broken", 1, layoutOf(words(word)).lineCount)
        assertTrue(
            "The tags stand on a line above it",
            tag().bottom <= words(word).boundsInRoot.top
        )
    }

    @Test fun theExplicitTagOfARowStandsBeforeTheTitleAndNotByTheArtist() {
        show {
            TrackRow(Track("e1", "A frank song", "An artist", explicit = true), onPlay = {
            }, onMenu = {})
        }
        compose.waitForIdle()
        assertTheTagStandsBefore("A frank song", "explicit-tag")
        compose.onNodeWithContentDescription("Explicit", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun aRowOfAMarkedSongHasTheHeightOfAnyOtherRow() {
        show {
            Column {
                listOf(false, true).forEach { marked ->
                    Box(Modifier.testTag("row-$marked")) {
                        TrackRow(
                            Track(
                                "row$marked",
                                "A song $marked",
                                "An artist",
                                ai = marked
                            ),
                            onPlay = {
                            },
                            onMenu = {}
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(bounds("row-false").height, bounds("row-true").height, 0.5f)
        val artists = compose.onAllNodesWithText(
            "An artist",
            useUnmergedTree = true
        ).fetchSemanticsNodes()
        assertEquals(
            "The artist of the marked song starts where the other one does",
            artists[0].boundsInRoot.left,
            artists[1].boundsInRoot.left,
            0.5f
        )
    }

    @Test fun theTagStandsRightOfATitleThatIsReadFromTheRight() {
        val title = "\u05E9\u05D9\u05E8 \u05DC\u05D3\u05D5\u05D2\u05DE\u05D4"
        show {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                TrackRow(Track("rtl", title, "Artist", ai = true), onPlay = {}, onMenu = {})
            }
        }
        compose.waitForIdle()
        val gap = tag().left - words(title).boundsInRoot.right
        assertTrue(
            "The tag stands right of the words with a small gap, not $gap",
            gap in 0f..with(compose.density) { 8.dp.toPx() }
        )
    }

    @Test fun aTitleOfTwoLinesInALayoutFromTheRightKeepsItsTagsClearOfItsWords() {
        val titles =
            listOf("Album number 1", "A longer album title that needs a second line to be read")
        show {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                Column {
                    titles.forEachIndexed { index, title ->
                        Box(Modifier.width(150.dp).testTag("card$index")) {
                            TaggedTitle(
                                title,
                                explicit = false,
                                ai = true,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val tags = compose.onAllNodesWithTag(
            "ai-tag",
            useUnmergedTree = true
        ).fetchSemanticsNodes().map {
            it.boundsInRoot
        }
        titles.forEachIndexed { index, title ->
            val words = words(title).boundsInRoot
            assertTrue(
                "The tag of '$title' at ${tags[index]} stands right of its words $words",
                tags[index].left >= words.right
            )
            assertTrue(
                "The tag stays in the card",
                tags[index].right <= bounds("card$index").right + 1f
            )
        }
    }

    @Test fun aLongListOfMarkedSongsWithOneTitleScrollsToTheEndAndBack() {
        show {
            LazyColumn(Modifier.testTag("marked-list")) {
                items(80) {
                    TrackRow(Track("same$it", "The same title", "Artist $it", ai = true), onPlay = {
                    }, onMenu = {})
                }
            }
        }
        compose.onNodeWithTag("marked-list").performScrollToIndex(79)
        compose.onNodeWithText("Artist 79").assertIsDisplayed()
        compose.onNodeWithTag("marked-list").performScrollToIndex(0)
        compose.onNodeWithText("Artist 0").assertIsDisplayed()
    }

    @Test fun theArtistOfAMarkedSongStandsWhereTheArtistOfAnyOtherSongStands() {
        val marked = androidx.compose.runtime.mutableStateOf(false)
        val vm = model
        compose.setContent {
            OpenTuneTheme("light") {
                androidx.compose.runtime.key(marked.value) {
                    player(
                        Track("t", "A song", "An artist", "Album", "album", ai = marked.value)
                    )(vm)
                }
            }
        }
        compose.waitForIdle()
        val plain = firstLineCentre(artistNode())
        compose.runOnIdle { marked.value = true }
        compose.waitForIdle()
        assertEquals(
            "The line of the artist does not move up or down when the tag is there",
            plain,
            firstLineCentre(artistNode()),
            1f
        )
    }
}
