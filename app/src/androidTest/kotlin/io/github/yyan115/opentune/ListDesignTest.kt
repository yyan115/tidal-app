package io.github.yyan115.opentune

import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyColumn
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

    private fun songs(count: Int, onDevice: Boolean = false) = (1..count).map { Track("design$it", "Design song $it", "Design artist", "Album", "album", localUri = if (onDevice) "content://design/$it" else null) }
    private fun show(content: @Composable (MainViewModel) -> Unit) { val vm = model; compose.setContent { OpenTuneTheme("light") { content(vm) } } }
    private fun centreX(node: SemanticsNode) = node.boundsInRoot.center.x
    private fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    @Test fun theSortButtonTheActionsOfTheTitleAndTheMenuButtonsOfTheSavedTracksFormOneColumn() {
        show { vm -> LibraryScreen(AppState(signedIn = true, settings = Settings(welcomeDone = true), favorites = songs(6)), vm, {}, {}, {}, 0, {}) }
        val sort = centreX(compose.onNode(hasContentDescription("Sort by", substring = true)).fetchSemanticsNode())
        val download = bounds("download-all").center.x
        val menu = centreX(compose.onNodeWithContentDescription("Options for Design song 1").fetchSemanticsNode())
        assertEquals("The sort button stands above the Download icon", download, sort, 1f)
        assertEquals("The Download icon stands above the menu button of a row", menu, download, 1f)
        val shuffle = bounds("shuffle-all"); val title = bounds("track-count")
        assertEquals("Shuffle and Download stand at one height", bounds("download-all").center.y, shuffle.center.y, 1f)
        assertEquals("The icons stand on the line of the title", title.center.y, shuffle.center.y, 2f)
        assertTrue("Shuffle stands before Download", shuffle.right <= bounds("download-all").left + 1f)
    }

    @Test fun theSortButtonTheShuffleIconAndTheMenuButtonsOfTheDeviceFormOneColumn() {
        show { vm -> OnDeviceScreen(AppState(settings = Settings(welcomeDone = true), local = songs(6, onDevice = true)), vm, {}, {}, {}, {}, {}, {}) }
        compose.onNodeWithTag("device-list").performScrollToNode(hasText("Design song 1"))
        val sort = centreX(compose.onNode(hasContentDescription("Sort by", substring = true)).fetchSemanticsNode())
        val shuffle = bounds("shuffle-all").center.x
        val menu = centreX(compose.onNodeWithContentDescription("Options for Design song 1").fetchSemanticsNode())
        assertEquals("The sort button stands above the Shuffle icon", shuffle, sort, 1f)
        assertEquals("The Shuffle icon stands above the menu button of a row", menu, shuffle, 1f)
        compose.onAllNodesWithTag("download-all").assertCountEquals(0)
    }

    @Test fun theActionsOfTheTitleAreThereBeforeTheListAndDimmedWhileTheyHaveNothingToDo() {
        show { vm -> LibraryScreen(AppState(signedIn = true, settings = Settings(welcomeDone = true)), vm, {}, {}, {}, 0, {}) }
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
    private fun firstLineCentre(node: SemanticsNode): Float = layoutOf(node).let { node.boundsInRoot.top + (it.getLineTop(0) + it.getLineBottom(0)) / 2f }

    private fun words(text: String) = compose.onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode()
    private fun tag() = compose.onNodeWithTag("ai-tag", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot

    /** The tag stands on the last line of the title [text], directly after its words. */
    private fun assertTheTagStandsAfter(text: String) {
        val title = words(text); val layout = layoutOf(title); val last = layout.lineCount - 1
        val tag = tag()
        assertEquals("The middle of the tag is the middle of the last line of the title", title.boundsInRoot.top + (layout.getLineTop(last) + layout.getLineBottom(last)) / 2f, tag.center.y, 2f)
        // Some versions of Android give a line that is cut a right edge beyond the text box, which the box does not draw.
        val gap = tag.left - (title.boundsInRoot.left + minOf(layout.getLineRight(last), title.size.width.toFloat()))
        assertTrue("The tag follows the last word with a small gap, not $gap", gap in 0f..with(compose.density) { 8.dp.toPx() })
    }

    private fun player(track: Track): @Composable (MainViewModel) -> Unit = { vm ->
        val scope = rememberCoroutineScope()
        val state = AppState(settings = Settings(welcomeDone = true), playback = PlaybackState(queue = listOf(track), index = 0, playing = true, duration = 200_000, quality = "FLAC · 16-bit · 44.1 kHz"))
        NowPlayingScreen(state, vm, remember { PlayerSheet(true, scope) }, {}, {}, {}, {})
    }

    private fun artistNode() = compose.onNode(hasTestTag("player-artist"), useUnmergedTree = true).fetchSemanticsNode()

    private val longTitle = "A marked song with a title that goes on and on, far past the end of any line of a phone, and then a good deal further still"

    @Test fun theAiTagOfTheFullPlayerStandsAfterTheTitle() {
        show(player(Track("ai1", "Marked song", "Marked artist", "Album", "album", ai = true)))
        compose.waitForIdle()
        assertTheTagStandsAfter("Marked song")
        assertTrue("The tag is above the line of the artist", tag().bottom <= artistNode().boundsInRoot.top)
    }

    @Test fun aTitleOfTheFullPlayerThatIsCutKeepsItsTag() {
        show(player(Track("ai2", longTitle, "Marked artist", "Album", "album", ai = true)))
        compose.waitForIdle()
        assertEquals(2, layoutOf(words(longTitle)).lineCount)
        assertTheTagStandsAfter(longTitle)
        assertTrue("The tag is on the screen", tag().right <= compose.activity.resources.displayMetrics.widthPixels)
    }

    @Test fun aRowWhoseTitleIsCutKeepsItsTagBeforeTheMenuButton() {
        show { TrackRow(Track("ai3", longTitle, "Marked artist", ai = true), onPlay = {}, onMenu = {}) }
        compose.waitForIdle()
        assertEquals(1, layoutOf(words(longTitle)).lineCount)
        assertTheTagStandsAfter(longTitle)
        assertTrue("The tag stops before the menu button", tag().right <= compose.onNodeWithContentDescription("Options for $longTitle").fetchSemanticsNode().boundsInRoot.left + 1f)
    }

    @Test fun aRowOfAMarkedSongHasTheHeightOfAnyOtherRow() {
        show { Column { listOf(false, true).forEach { marked -> Box(Modifier.testTag("row-$marked")) { TrackRow(Track("row$marked", "A song $marked", "An artist", ai = marked), onPlay = {}, onMenu = {}) } } } }
        compose.waitForIdle()
        assertEquals(bounds("row-false").height, bounds("row-true").height, 0.5f)
        val artists = compose.onAllNodesWithText("An artist", useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("The artist of the marked song starts where the other one does", artists[0].boundsInRoot.left, artists[1].boundsInRoot.left, 0.5f)
    }

    @Test fun theTagFollowsATitleThatIsReadFromTheRightOnItsLeft() {
        val title = "\u05E9\u05D9\u05E8 \u05DC\u05D3\u05D5\u05D2\u05DE\u05D4"
        show { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { TrackRow(Track("rtl", title, "Artist", ai = true), onPlay = {}, onMenu = {}) } }
        compose.waitForIdle()
        // The box of a short title is as wide as its words.
        val gap = words(title).boundsInRoot.left - tag().right
        assertTrue("The tag stands left of the words with a small gap, not $gap", gap in 0f..with(compose.density) { 8.dp.toPx() })
    }

    @Test fun aLongListOfMarkedSongsWithOneTitleScrollsToTheEndAndBack() {
        show { LazyColumn(Modifier.testTag("marked-list")) { items(80) { TrackRow(Track("same$it", "The same title", "Artist $it", ai = true), onPlay = {}, onMenu = {}) } } }
        compose.onNodeWithTag("marked-list").performScrollToIndex(79)
        compose.onNodeWithText("Artist 79").assertIsDisplayed()
        compose.onNodeWithTag("marked-list").performScrollToIndex(0)
        compose.onNodeWithText("Artist 0").assertIsDisplayed()
    }

    @Test fun theArtistOfAMarkedSongStandsWhereTheArtistOfAnyOtherSongStands() {
        val marked = androidx.compose.runtime.mutableStateOf(false)
        val vm = model
        compose.setContent { OpenTuneTheme("light") { androidx.compose.runtime.key(marked.value) { player(Track("t", "A song", "An artist", "Album", "album", ai = marked.value))(vm) } } }
        compose.waitForIdle()
        val plain = firstLineCentre(artistNode())
        compose.runOnIdle { marked.value = true }
        compose.waitForIdle()
        assertEquals("The line of the artist does not move up or down when the tag is there", plain, firstLineCentre(artistNode()), 1f)
    }
}
