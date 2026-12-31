package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.QueueSheet
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A song that is held at an end of a long queue takes the list with it. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class QueueDragTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val models = ViewModelStore()

    @Before fun start() {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
    }

    @After fun close() = models.clear()

    // Fixes the kind (table): Songs in a long play queue that cannot be dragged far
    @Test fun aSongHeldAtAnEndOfTheQueueReachesThatEnd() {
        val model = ViewModelProvider(models, ViewModelProvider.AndroidViewModelFactory(app))[
            MainViewModel::class.java
        ]
        val songs = (1..80).map { Track("local:$it", "Song $it", "Artist") }
        val state = AppState().let {
            it.copy(playback = it.playback.copy(queue = songs, index = 0))
        }
        compose.setContent { OpenTuneTheme("dark") { QueueSheet(state, model) {} } }
        listOf(1f to "Song 80", -1f to "Song 1").forEach { (down, end) ->
            compose.onNodeWithTag("queue-list").performScrollToNode(hasText("Song 40"))
            compose.waitForIdle()
            val handle = compose.onNodeWithContentDescription(
                "Reorder Song 40",
                useUnmergedTree = true
            )
            val list = compose.onNodeWithTag("queue-list").fetchSemanticsNode().boundsInRoot
            val edge = if (down > 0) list.bottom - 4 else list.top + 4
            val way = edge - handle.fetchSemanticsNode().boundsInRoot.center.y
            // The finger goes to the edge and rests there.
            handle.performTouchInput {
                down(center)
                repeat(10) { moveBy(Offset(0f, way / 10)) }
            }
            compose.mainClock.advanceTimeBy(15_000)
            compose.waitForIdle()
            check(compose.onNodeWithText(end).isDisplayed()) { "The list did not reach $end" }
            handle.performTouchInput { up() }
            compose.waitForIdle()
        }
    }
}
