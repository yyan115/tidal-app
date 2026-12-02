package io.github.yyan115.opentune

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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Where the small controls of a list stand. The sort button, the actions on the title of a list and the menu buttons of its rows form one column.
 * The AI tag of the full player stands on the first line of the artist, and the artist stands where it stands for every other track.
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

    /** The middle of the first line of the text of [node], from the top of the screen. */
    private fun firstLineCentre(node: SemanticsNode): Float {
        val layouts = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        val layout = layouts.first()
        return node.boundsInRoot.top + (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f
    }

    private fun player(track: Track): @Composable (MainViewModel) -> Unit = { vm ->
        val scope = rememberCoroutineScope()
        val state = AppState(settings = Settings(welcomeDone = true), playback = PlaybackState(queue = listOf(track), index = 0, playing = true, duration = 200_000, quality = "FLAC · 16-bit · 44.1 kHz"))
        NowPlayingScreen(state, vm, remember { PlayerSheet(true, scope) }, {}, {}, {}, {})
    }

    private fun artistNode() = compose.onNode(hasTestTag("player-artist"), useUnmergedTree = true).fetchSemanticsNode()

    @Test fun theAiTagOfTheFullPlayerStandsOnTheLineOfTheArtist() {
        show(player(Track("ai1", "Marked song", "Marked artist", "Album", "album", ai = true)))
        compose.waitForIdle()
        val tag = compose.onNodeWithTag("ai-tag", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals("The middle of the tag is the middle of the line of the artist", firstLineCentre(artistNode()), tag.center.y, 2f)
        assertTrue("The tag stands before the artist", tag.right <= artistNode().boundsInRoot.left)
    }

    @Test fun theAiTagStaysOnTheFirstLineOfALongListOfArtists() {
        show(player(Track("ai2", "Marked song", "Marked artist one, Marked artist two, Marked artist three, Marked artist four, Marked artist five", "Album", "album", ai = true)))
        compose.waitForIdle()
        val tag = compose.onNodeWithTag("ai-tag", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(firstLineCentre(artistNode()), tag.center.y, 2f)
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
