package io.github.yyan115.opentune

import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** What a finger and a screen reader do on a screen is what the screen shows. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class GesturesOnScreensTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val file by lazy { File(app.filesDir, "gestures.flac") }
    private val tidal = FakeTidal()

    /** The song that TIDAL names as the top result of the next search. */
    @Volatile private var top = 1

    private val songs by lazy {
        (1..40).map {
            Track(
                "local:gesture-$it",
                "Queue song $it",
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
            tidal.more = { if (it == "search") answer(top) else null }
            app.settings.update {
                it.copy(
                    offline = false,
                    welcomeDone = true,
                    setupPending = false,
                    visualizer = false,
                    theme = "dark"
                )
            }
        }

        override fun after() {
            val _ = file.delete()
        }
    }
    private val screen = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(EmptyPlayer())
        .around(LibraryCleanup()).around(tidal).around(start).around(screen)
        .around(ClosedKeyboard())

    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]
    private val playback get() = model.state.value.playback
    private fun text(id: Int, vararg values: Any) = app.getString(id, *values)

    private fun answer(id: Int): String {
        val song =
            """{"id":$id,"title":"Result $id","duration":30,"artists":[{"id":1,"name":"Artist"}]}"""
        return """{"tracks":{"items":[$song]},"topHit":{"type":"TRACKS","value":$song}}"""
    }

    private fun waitForNode(tag: String) = screen.waitUntil(20_000) {
        screen.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    private fun play(count: Int, at: Int = 0) {
        screen.waitUntil(20_000) { playback.known }
        screen.runOnIdle { model.play(songs.take(count), at, "Test list") }
        screen.waitUntil(20_000) { playback.queue.size == count && playback.playing }
        waitForNode("mini-player")
    }

    // Fixes: Long swipe on the top search result queuing the song of an earlier search
    @Test fun aLongSwipeOnTheTopResultPlaysTheSongThatIsShown() {
        screen.onNode(hasText(text(R.string.nav_search)) and hasClickAction()).performClick()
        screen.onNode(hasSetTextAction()).performTextInput("res")
        fun shown(title: String) = screen.waitUntil(20_000) {
            screen.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty()
        }
        shown("Result 1")
        top = 2
        screen.onNode(hasSetTextAction()).performTextInput("ult")
        shown("Result 2")
        screen.waitForIdle()
        screen.onAllNodes(hasText("Result 2") and hasClickAction()).onFirst()
            .performTouchInput { swipeRight(left + 1f, right - 1f, 300) }
        screen.waitUntil(20_000) { playback.track != null }
        assertEquals("2", playback.track?.id)
    }

    // Fixes: Songs in a long play queue that cannot be dragged far
    @Test fun aSongHeldAtTheTopOfTheQueueReachesTheFront() {
        play(40)
        screen.onNodeWithTag("mini-player").performClick()
        val queue = hasText("${text(R.string.queue_title)} · 40") and hasClickAction()
        screen.waitUntil(20_000) { screen.onAllNodes(queue).fetchSemanticsNodes().isNotEmpty() }
        screen.onNode(queue).performClick()
        waitForNode("queue-list")
        screen.onNodeWithTag("queue-list").performScrollToNode(hasText("Queue song 34"))
        screen.waitForIdle()
        val handle = screen.onNodeWithContentDescription(
            text(R.string.queue_reorder, "Queue song 34"),
            useUnmergedTree = true
        )
        val list = screen.onNodeWithTag("queue-list").fetchSemanticsNode().boundsInRoot
        val from = handle.fetchSemanticsNode().boundsInRoot.center.y
        val way = list.top + 4f - from
        // The finger goes to the top of the list and rests there.
        handle.performTouchInput { down(center) }
        // A finger moves over several frames, and the rows follow it.
        repeat(10) {
            handle.performTouchInput { moveBy(Offset(0f, way / 10)) }
            screen.waitForIdle()
        }
        screen.mainClock.advanceTimeBy(8_000)
        handle.performTouchInput { up() }
        screen.waitUntil(20_000) {
            playback.queue.indexOfFirst { it.id == "local:gesture-34" } != 33
        }
        screen.waitForIdle()
        val place = playback.queue.indexOfFirst { it.id == "local:gesture-34" }
        assertTrue("The song stands at place ${place + 1}", place <= 1)
    }

    private fun playSecondSongPastItsStart() {
        play(3, at = 1)
        screen.runOnIdle { model.seek(10_000) }
        screen.waitUntil(20_000) { model.position.value >= 4_000 }
    }

    // Fixes: Swipe to the previous song starting the current song again
    @Test fun aSwipeOnTheSmallPlayerGoesToTheSongBefore() {
        playSecondSongPastItsStart()
        screen.onNodeWithTag("mini-player").performTouchInput { swipeRight() }
        screen.waitUntil(10_000) { playback.track?.id == "local:gesture-1" }
    }

    // Fixes: Swipe to the previous song starting the current song again
    @Test fun aSwipeOnTheCoverGoesToTheSongBefore() {
        playSecondSongPastItsStart()
        screen.onNodeWithTag("mini-player").performClick()
        val cover = text(R.string.player_artwork, songs[1].album)
        screen.waitUntil(20_000) {
            screen.onAllNodesWithContentDescription(cover).fetchSemanticsNodes().isNotEmpty()
        }
        screen.waitForIdle()
        screen.onNodeWithContentDescription(cover).performTouchInput { swipeRight() }
        screen.waitUntil(10_000) { playback.track?.id == "local:gesture-1" }
    }

    // Fixes: Queue emptied without a question by a screen reader on the small player
    @Test fun stopPlaybackOfAScreenReaderAsksFirst() {
        play(3)
        val actions = screen.onNodeWithTag("mini-player").fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
        val stop = actions.first { it.label == text(R.string.player_stop) }
        screen.runOnIdle { val _ = stop.action() }
        // Either the question comes or the queue goes, which takes a moment.
        val question = hasText(text(R.string.player_stop_title))
        screen.waitUntil(20_000) {
            playback.queue.isEmpty() ||
                screen.onAllNodes(question).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(3, playback.queue.size)
        screen.onNodeWithText(text(R.string.player_stop_title)).assertExists()
        screen.onNode(hasText(text(R.string.action_cancel)) and hasClickAction()).performClick()
        // A queue that was stopped by the tap all the same shows once the question is gone.
        screen.waitUntil(20_000) { screen.onAllNodes(question).fetchSemanticsNodes().isEmpty() }
        screen.waitForIdle()
        assertEquals(3, playback.queue.size)
    }
}
