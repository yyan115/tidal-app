package io.github.yyan115.opentune

import android.content.ComponentName
import android.net.Uri
import android.view.ViewConfiguration
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** The queue on the screen while something else than the finger changes what it shows. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class QueueFromElsewhereTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val file by lazy { File(app.filesDir, "queue-elsewhere.flac") }
    private val display = DisplaySettings()

    private val songs by lazy {
        // Few enough that every row is on the smallest screen, clear of its bottom edge.
        (1..6).map {
            Track(
                "local:elsewhere-$it",
                "Held song $it",
                "Artist",
                durationMs = 30_000,
                localUri = Uri.fromFile(file).toString(),
                addedAt = it.toLong()
            )
        }
    }

    private val start = object : ExternalResource() {
        override fun before() {
            instrumentation.context.assets.open("night-walk.flac").use { input ->
                file.outputStream().use(input::copyTo)
            }
            songs.forEach(app.library::save)
            app.settings.update {
                it.copy(welcomeDone = true, setupPending = false, visualizer = false)
            }
        }

        override fun after() {
            val _ = file.delete()
        }
    }
    private val screen = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(EmptyPlayer())
        .around(LibraryCleanup()).around(start).around(screen)

    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]
    private val playback get() = model.state.value.playback

    private fun queue() = playback.queue.map { it.id }

    private fun openQueue() {
        screen.waitUntil(20_000) { playback.known }
        screen.runOnIdle { model.play(songs, 0, "Test list") }
        screen.waitUntil(20_000) { queue().size == songs.size && playback.playing }
        screen.waitUntil(20_000) {
            screen.onAllNodesWithTag("mini-player").fetchSemanticsNodes().isNotEmpty()
        }
        screen.onNodeWithTag("mini-player").performClick()
        val title = app.getString(R.string.queue_title)
        val button = hasText("$title · ${songs.size}") and hasClickAction()
        screen.waitUntil(20_000) { screen.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
        screen.onNode(button).performClick()
        screen.waitUntil(20_000) {
            screen.onAllNodesWithTag("queue-list").fetchSemanticsNodes().isNotEmpty()
        }
        screen.waitForIdle()
    }

    private fun handle(song: Int) = screen.onNodeWithContentDescription(
        app.getString(R.string.queue_reorder, "Held song $song"),
        useUnmergedTree = true
    )

    /** The songs of the rows on the screen from the top, each with where it stands. */
    private fun rows() = (1..6).mapNotNull { song ->
        val name = app.getString(R.string.queue_reorder, "Held song $song")
        screen.onAllNodes(hasContentDescription(name), useUnmergedTree = true)
            .fetchSemanticsNodes().firstOrNull()?.let { song to it.boundsInRoot.top }
    }.sortedBy { it.second }

    // Fixes: Wrong song moved in the queue when a car or watch changed it during a drag
    @Test fun aSongDroppedAfterAnotherDeviceRemovedOneAboveStandsWhereItWasDropped() {
        openQueue()
        screen.onNodeWithTag("queue-list").performScrollToNode(hasText("Held song 6"))
        screen.waitForIdle()
        val held = handle(5)
        val from = held.fetchSemanticsNode().boundsInRoot.center.y
        val way = handle(3).fetchSemanticsNode().boundsInRoot.center.y - from
        val before = rows()
        held.performTouchInput { down(center) }
        repeat(10) {
            held.performTouchInput { moveBy(Offset(0f, way / 10)) }
            screen.waitForIdle()
        }
        assertEquals("Before: $before, way $way", listOf(1, 2, 5, 3, 4, 6), rows().map { it.first })
        // A car or a watch is a controller of its own, which takes a song above the held one away.
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val other = MediaController.Builder(app, token).buildAsync().get(20, TimeUnit.SECONDS)
        try {
            instrumentation.runOnMainSync { other.removeMediaItem(1) }
            screen.waitUntil(20_000) { queue().size == songs.size - 1 }
            held.performTouchInput { up() }
            val wanted = listOf(1, 5, 3, 4, 6).map { "local:elsewhere-$it" }
            screen.waitUntil(20_000) { queue() != songs.map { it.id } - "local:elsewhere-2" }
            screen.waitForIdle()
            assertEquals(wanted, queue())
        } finally {
            instrumentation.runOnMainSync { other.release() }
        }
    }

    // The system watches the screen for the back gesture with a monitor of the input of this name
    // on Android 10 to 17, and it has none while the phone is used with buttons. The window with
    // the arrow of the gesture has another name on Android 17.
    private fun backGestureIsThere() = "edge-swipe" in ScreenOverride.shell("dumpsys input")

    @Test fun aSwipeFromTheLeftEdgeOfTheScreenClosesTheQueueAndChangesNothing() {
        // Such as the emulator of the parts of a pull request. Android 16 tells the app of an inset
        // for the gesture also there, and the property of the emulator is kept from the shell.
        assumeTrue(
            "A phone with keys of its own has no back gesture",
            !ViewConfiguration.get(app).hasPermanentMenuKey()
        )
        display.show(DisplaySettings.Edge.GESTURES)
        openQueue()
        screen.waitUntil(20_000) { backGestureIsThere() }
        val row = handle(3).fetchSemanticsNode()
        val y = (row.positionOnScreen.y + row.size.height / 2).toInt()
        val across = app.resources.displayMetrics.widthPixels * 3 / 4
        val before = queue()
        val _ = ScreenOverride.shell("input swipe 1 $y $across $y 200")
        screen.waitUntil(20_000) {
            screen.onAllNodesWithTag("queue-list").fetchSemanticsNodes().isEmpty()
        }
        screen.waitForIdle()
        assertEquals(before, queue())
        assertTrue("The song plays on", playback.playing)
    }
}
