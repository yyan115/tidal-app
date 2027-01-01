package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.QueueSheet
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Rows of the queue that hold the same song are moved as the rows that were dragged. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class QueueTwiceDragTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule(order = 2)
    val stage = ServiceStage()

    private fun handles(title: String) =
        compose.onAllNodesWithContentDescription("Reorder $title", useUnmergedTree = true)

    private fun top(title: String, which: Int = 0) =
        handles(title)[which].fetchSemanticsNode().boundsInRoot.center.y

    /** Drags the handle of the row [which] of [title] to the height [to], and waits for [queue]. */
    private fun drag(title: String, which: Int, to: Float, queue: List<String>) {
        val way = to - top(title, which)
        val handle = handles(title)[which]
        handle.performTouchInput { down(center) }
        repeat(STEPS) {
            handle.performTouchInput { moveBy(Offset(0f, way / STEPS)) }
            compose.waitForIdle()
        }
        handle.performTouchInput { up() }
        stage.until("the queue is $queue") {
            compose.waitForIdle()
            stage.queue == queue
        }
        stage.pass(500)
        compose.waitForIdle()
    }

    @Test fun aSecondDragMovesTheCopyOfASongThatWasDragged() {
        val (a, x, y, z) = stage.songs(4).zip(listOf("A", "X", "Y", "Z")) { song, name ->
            Track("local:$name", name, "Artist", durationMs = 60_000, localUri = song.localUri)
        }
        stage.model.play(listOf(x, a, y, a, z))
        stage.until("the queue plays") { stage.player.mediaItemCount == 5 }
        compose.setContent {
            val state by stage.model.state.collectAsStateWithLifecycle()
            OpenTuneTheme("dark") { QueueSheet(state, stage.model) {} }
        }
        compose.waitForIdle()
        val (ax, ay) = "local:A" to "local:Y"
        // The second A goes to the top, and then from there to the end.
        drag("A", 1, top("X") - 10, listOf(ax, "local:X", ax, ay, "local:Z"))
        drag("A", 0, top("Z") + 10, listOf("local:X", ax, ay, "local:Z", ax))
    }

    private companion object {
        const val STEPS = 12
    }
}
