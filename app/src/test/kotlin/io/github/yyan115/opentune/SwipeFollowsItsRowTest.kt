package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.SwipeToQueueBox
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A row that is given another song acts on that song, whatever is done with it. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class SwipeFollowsItsRowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    // Fixes the kind (table): Long swipe on the top search result queuing the song of an earlier search
    @Test fun everyActionOfARowIsAboutTheSongThatItShows() {
        var song by mutableIntStateOf(1)
        val acted = mutableListOf<Int>()
        compose.setContent {
            val shown = song
            OpenTuneTheme("dark") {
                SwipeToQueueBox(
                    onPlayNext = { acted += shown },
                    onAddToQueue = { acted += shown },
                    modifier = Modifier.testTag("row")
                ) { _ -> Text("Song $shown", Modifier.fillMaxWidth().height(64.dp)) }
            }
        }
        compose.waitForIdle()
        song = 2
        compose.waitForIdle()
        compose.onNodeWithTag("row").performTouchInput { swipeRight(left + 1f, right - 1f, 300) }
        compose.waitForIdle()
        val actions = compose.onNodeWithTag("row").fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
        actions.forEach { compose.runOnIdle { val _ = it.action() } }
        assertEquals(listOf(2, 2, 2), acted)
    }
}
