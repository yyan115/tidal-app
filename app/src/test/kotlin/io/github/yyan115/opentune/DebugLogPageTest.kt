package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.ui.DebugLogContent
import io.github.yyan115.opentune.ui.DebugLogState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp-xhdpi")
class DebugLogPageTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    // Fixes: Empty line in the debug log at which TalkBack stopped
    @Test fun theLineBetweenTheTwoPartsOfAShortLogIsSeenAndNotRead() {
        val entry = DebugLog.Entry(DebugLog.Category.PLAYER, 1_000, "started")
        val state = DebugLogState().also {
            it.header = listOf("Outputs: phone speaker")
            it.entries = listOf(entry)
        }
        compose.setContent { DebugLogContent(state) }
        val withoutWords = SemanticsMatcher("a text without words") { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.all { it.isBlank() } == true
        }
        compose.onAllNodes(withoutWords).assertCountEquals(0)
        val above = compose.onNodeWithText("Outputs: phone speaker").getUnclippedBoundsInRoot()
        val below = compose.onNodeWithText("started", substring = true).getUnclippedBoundsInRoot()
        assertTrue("$above and $below", below.top - above.bottom > 10.dp)
    }

    // Fixes: Newest lines of the debug log moving off the screen when song names are included
    @Test fun theNewestLineStaysOnTheScreenWhenTheSongNamesComeIn() {
        val state = DebugLogState().also { it.entries = songs(200) }
        compose.setContent { DebugLogContent(state) }
        line("song #200").assertIsDisplayed()
        includeSongNames()
        line("song #200 \"Title 200 ").assertIsDisplayed()
    }

    // Fixes the kind (table): Newest lines of the debug log moving off the screen when song names are included
    @Test fun aPageAtItsEndStaysThereWhateverItsLinesGainOrLose() {
        val shown = mutableStateOf(DebugLogState())
        compose.setContent { key(shown.value) { DebugLogContent(shown.value) } }
        // Fewer lines than the screen holds, about as many, and many more. The newest line is a
        // song, a line about no song after songs, or the same after the names of local files.
        for (count in listOf(1, 4, 8, 12, 20, 200)) {
            val cases = mapOf(
                "song #$count" to songs(count),
                "app in background" to songs(count) + entry(count, "app in background"),
                "last line" to songs(count, named = false) + entry(count, "last line")
            )
            for ((newest, entries) in cases) {
                val state = DebugLogState().also { it.entries = entries }
                shown.value = state
                line(newest).assertIsDisplayed()
                repeat(3) {
                    includeSongNames()
                    line(newest).assertIsDisplayed()
                }
            }
        }
    }

    // Fixes the kind (table): Newest lines of the debug log moving off the screen when song names are included
    @Test fun aLayoutBetweenTheSwitchAndTheNewLinesDoesNotLoseTheEnd() {
        // A phone can lay the page out after the touch and before the lines with the names are
        // there, as it does at each step of a touch.
        val state = DebugLogState().also { it.entries = songs(200) }
        compose.setContent { DebugLogContent(state) }
        val root: RootForTest = checkNotNull(compose.onRoot().fetchSemanticsNode().root)
        for (names in listOf(true, false, true)) {
            compose.mainClock.autoAdvance = false
            includeSongNames()
            compose.runOnUiThread { root.measureAndLayoutForTest() }
            compose.mainClock.autoAdvance = true
            assertEquals(names, state.names)
            line("song #200").assertIsDisplayed()
        }
    }

    @Test fun aListenerWhoReadsOlderLinesKeepsTheirPlace() {
        val state = DebugLogState().also { it.entries = songs(200) }
        compose.setContent { DebugLogContent(state) }
        compose.onNodeWithTag("debug-log-text").performScrollToIndex(101)
        // Below the empty line of the header and the date, this line is at the top of the list.
        val top = line("song #100").getUnclippedBoundsInRoot().top
        includeSongNames()
        assertEquals(top, line("song #100 ").getUnclippedBoundsInRoot().top)
    }

    private fun songs(count: Int, named: Boolean = true) = (1..count).map {
        val name = "\"Title $it of a song that needs a second line\" by an artist"
        entry(it, "now playing: chosen", DebugLog.Song("$it", if (named) name else ""))
    }

    private fun entry(at: Int, text: String, song: DebugLog.Song? = null) =
        DebugLog.Entry(DebugLog.Category.PLAYER, at * 1_000L, text, song)

    private fun line(words: String) = compose.onNodeWithText(words, substring = true)

    private fun includeSongNames() {
        compose.onNodeWithText(compose.activity.getString(R.string.debug_log_names)).performClick()
    }
}
