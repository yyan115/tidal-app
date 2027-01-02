package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.ChangeTrack
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.QueueSheet
import io.github.yyan115.opentune.ui.SwipeToChangeTrack
import io.github.yyan115.opentune.ui.SwipeToQueueBox
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The back gesture of Android starts at an edge of the screen. A row under the finger follows it
 * until the system takes the gesture over, and then the app gets a cancel in place of a lift.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class CancelledSwipeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val models = ViewModelStore()

    @Before fun start() {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
    }

    @After fun close() = models.clear()

    /** A finger that comes from an edge and is far across the row when the gesture ends. */
    private fun TouchInjectionScope.swipeFromAnEdge(left: Boolean, y: Float, cancelled: Boolean) {
        val from = if (left) 1f else width - 1f
        val across = if (left) width * .75f else width * .25f
        down(Offset(from, y))
        repeat(5) { moveTo(Offset(from + (across - from) * (it + 1) / 5, y)) }
        if (cancelled) cancel() else up()
    }

    /** Every kind of row that a swipe moves. */
    private enum class Row(val tag: String) { Queue("queue-list"), Tracks("row"), Player("track") }

    private var shown by mutableStateOf<Pair<Row, Int>?>(null)
    private val done = mutableListOf<String>()

    private val model by lazy {
        ViewModelProvider(models, ViewModelProvider.AndroidViewModelFactory(app))[
            MainViewModel::class.java
        ]
    }

    @Composable
    private fun Content(row: Row) = when (row) {
        Row.Queue -> {
            val songs = (1..4).map { Track("local:$it", "Song $it", "Artist") }
            val state = AppState().let {
                it.copy(playback = it.playback.copy(queue = songs, index = 0))
            }
            QueueSheet(state, model) {}
        }

        Row.Tracks -> SwipeToQueueBox(
            onPlayNext = { done += "play next" },
            onAddToQueue = { done += "add to queue" },
            modifier = Modifier.testTag(row.tag)
        ) { _ -> Text("A song", Modifier.fillMaxWidth().height(64.dp)) }

        Row.Player -> SwipeToChangeTrack(
            "track",
            ChangeTrack(true, true, { done += "next" }, { done += "previous" }),
            Modifier.testTag(row.tag)
        ) { Text("A song", Modifier.fillMaxWidth().height(64.dp)) }
    }

    private fun queueRows(): Int {
        var rows = 0
        while (compose.onAllNodes(hasText("Song ${rows + 1}")).fetchSemanticsNodes().isNotEmpty()) {
            rows++
        }
        return rows
    }

    /** Swipes a new [row] of its kind and says what the app did. */
    private fun swipe(row: Row, left: Boolean = true, cancelled: Boolean = true): List<String> {
        if (shown == null) {
            compose.setContent {
                OpenTuneTheme("dark") {
                    shown?.let { key(it) { Content(it.first) } }
                }
            }
        }
        done.clear()
        shown = row to (shown?.second ?: 0) + 1
        compose.waitForIdle()
        val touched = compose.onNodeWithTag(row.tag)
        val y = if (row == Row.Queue) {
            compose.onAllNodes(hasText("Song 3")).fetchSemanticsNodes().single()
                .boundsInRoot.center.y - touched.fetchSemanticsNode().boundsInRoot.top
        } else {
            null
        }
        touched.performTouchInput { swipeFromAnEdge(left, y ?: centerY, cancelled) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        if (row == Row.Queue && queueRows() < 4) done += "removed"
        if (compose.onAllNodes(hasText("Play next")).fetchSemanticsNodes().isNotEmpty()) {
            done += "open"
        }
        return done.toList()
    }

    // Fixes: Song removed from the queue, or track changed, by the back gesture
    @Test fun aSwipeThatAndroidTakesOverRemovesNoSongFromTheQueue() {
        assertEquals(emptyList<String>(), swipe(Row.Queue))
    }

    @Test fun theSameSwipeThatEndsWithTheFingerLiftedRemovesTheSong() {
        assertEquals(listOf("removed"), swipe(Row.Queue, cancelled = false))
    }

    // Fixes: Song removed from the queue, or track changed, by the back gesture
    @Test fun aSwipeThatAndroidTakesOverQueuesNoTrackAndOpensNoRow() {
        assertEquals(emptyList<String>(), swipe(Row.Tracks))
    }

    @Test fun theSameSwipeThatEndsWithTheFingerLiftedPlaysTheTrackNext() {
        assertEquals(listOf("play next"), swipe(Row.Tracks, cancelled = false))
    }

    // Fixes: Song removed from the queue, or track changed, by the back gesture
    @Test fun aSwipeThatAndroidTakesOverChangesNoTrack() {
        assertEquals(emptyList<String>(), swipe(Row.Player))
    }

    @Test fun theSameSwipeThatEndsWithTheFingerLiftedPlaysTheTrackBefore() {
        assertEquals(listOf("previous"), swipe(Row.Player, cancelled = false))
    }

    // Fixes the kind (table): Song removed from the queue, or track changed, by the back gesture
    @Test fun noRowActsOnASwipeFromEitherEdgeThatAndroidTakesOver() {
        for (row in Row.entries) {
            for (left in listOf(true, false)) {
                assertEquals("$row, from the left: $left", emptyList<String>(), swipe(row, left))
            }
        }
    }
}
