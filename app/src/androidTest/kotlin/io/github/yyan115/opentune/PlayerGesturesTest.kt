package io.github.yyan115.opentune

import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.advanceEventTime
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.center
import androidx.compose.ui.test.down
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.moveBy
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.up
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/**
 * The full player follows a finger that drags the small player up or itself down, and a swipe on
 * the cover changes the track.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlayerGesturesTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = 0)
    val compose = createAndroidComposeRule<MainActivity>()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private lateinit var tracks: List<Track>

    /** The songs are in the library before the screen starts, so its first reading has them. */
    @get:Rule(order = -1)
    val songs = object : ExternalResource() {
        override fun before() {
            val file = File(app.filesDir, "gestures-test.flac")
            InstrumentationRegistry.getInstrumentation().context.assets.open(
                "night-walk.flac"
            ).use { input -> file.outputStream().use(input::copyTo) }
            tracks = listOf("First", "Second", "Third").mapIndexed { index, title ->
                Track(
                    "local:gesture-$index",
                    "$title Song",
                    "Gesture test",
                    "Local audio checks",
                    durationMs = 30_000,
                    localUri = Uri.fromFile(file).toString(),
                    quality = "FLAC"
                )
            }
            tracks.forEach(app.library::save)
        }
    }

    @Before fun playThreeTracks() {
        compose.runOnIdle {
            model.settings {
                it.copy(theme = "dark", welcomeDone = true, offline = false, visualizer = false)
            }
        }
        compose.awaitThePlayer(model)
        compose.runOnIdle { model.play(tracks) }
        compose.waitUntil(15_000) {
            model.state.value.playback.queue.size == 3 && model.state.value.playback.playing
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("mini-player").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @After fun clean() {
        compose.runOnIdle { model.stopPlayback() }
        tracks.forEach { app.library.removeLocal(it.id) }
    }

    private fun playerIsOpen() =
        compose.onAllNodesWithContentDescription("Close player").fetchSemanticsNodes().isNotEmpty()

    /**
     * A drag of the finger from the middle of the node of [tag] by [distance] pixels, which is
     * negative upward. With [rests], the finger stays where it is for a moment before it lifts, as
     * it does when a listener lets go slowly. The speed of a drag is then none at the lift,
     * whatever the timing of the injected events was. A slow emulator that stalls delivers the last
     * events of a slow drag in a burst, which is a fast flick.
     */
    private fun dragVertically(tag: String, distance: Float, millis: Long, rests: Boolean = false) {
        compose.onNodeWithTag(tag).performTouchInput {
            if (!rests) {
                swipe(Offset(center.x, center.y), Offset(center.x, center.y + distance), millis)
            } else {
                val steps = 24
                down(Offset(center.x, center.y))
                repeat(steps) { moveBy(Offset(0f, distance / steps), millis / steps) }
                advanceEventTime(150)
                up()
            }
        }
        compose.waitForIdle()
    }

    private fun screenHeight() =
        compose.onAllNodes(isRoot()).fetchSemanticsNodes().first().boundsInRoot.height

    @Test fun draggingTheSmallPlayerUpOpensTheFullPlayerAndDraggingItDownClosesIt() {
        dragVertically("mini-player", -screenHeight() * .6f, 250)
        compose.waitUntilWhileThePhoneRuns { playerIsOpen() }
        compose.onNodeWithTag("player-title").assertIsDisplayed()
        dragVertically("player-cover", screenHeight() * .5f, 250)
        compose.waitUntilWhileThePhoneRuns { !playerIsOpen() }
        compose.onNodeWithTag("mini-player").assertIsDisplayed()
    }

    @Test fun aShortSlowDragLetsTheFullPlayerFallBackToWhereItWas() {
        dragVertically("mini-player", -screenHeight() * .15f, 900, rests = true)
        compose.waitUntilWhileThePhoneRuns { !playerIsOpen() }
        compose.onNodeWithTag("mini-player").assertIsDisplayed()
        compose.onNodeWithTag("mini-player").performClick()
        compose.waitUntilWhileThePhoneRuns { playerIsOpen() }
        dragVertically("player-cover", screenHeight() * .15f, 900, rests = true)
        compose.waitUntilWhileThePhoneRuns { playerIsOpen() }
        compose.onNodeWithTag("player-title").assertIsDisplayed()
    }

    @Test fun aFastFlickOpensThePlayerFromAShortDrag() {
        dragVertically("mini-player", -screenHeight() * .2f, 60)
        compose.waitUntilWhileThePhoneRuns { playerIsOpen() }
    }

    @Test fun aSwipeOnTheCoverChangesTheTrackInBothDirectionsAndResistsAtTheEnds() {
        compose.onNodeWithTag("mini-player").performClick()
        compose.waitUntilWhileThePhoneRuns { playerIsOpen() }
        compose.onNodeWithTag("player-cover").performTouchInput { swipeLeft() }
        compose.waitUntilWhileThePhoneRuns { model.state.value.playback.index == 1 }
        compose.onNode(hasTestTag("player-title") and hasText("Second Song")).assertIsDisplayed()
        compose.onNodeWithTag("player-cover").performTouchInput { swipeRight() }
        compose.waitUntilWhileThePhoneRuns { model.state.value.playback.index == 0 }
        compose.onNodeWithTag("player-cover").performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals("There is no track before the first one", 0, model.state.value.playback.index)
        assertEquals(3, model.state.value.playback.queue.size)
        compose.onNode(hasTestTag("player-title") and hasText("First Song")).assertIsDisplayed()
        assertResists(1f)
        compose.runOnIdle { model.jumpTo(2) }
        compose.waitUntilWhileThePhoneRuns { model.state.value.playback.index == 2 }
        compose.waitForIdle()
        assertResists(-1f)
    }

    /**
     * A drag of the cover toward [direction], where no track is, moves the cover by less than the
     * finger, and the cover comes back to its place.
     */
    private fun assertResists(direction: Float) {
        val cover = compose.onNodeWithTag("player-cover")
        val words = compose.activity.getString(R.string.player_artwork, tracks[0].album)
        val picture = compose.onNode(
            hasContentDescription(words) and hasAnyAncestor(hasTestTag("player-cover")),
            useUnmergedTree = true
        )
        fun left() = picture.fetchSemanticsNode().positionInRoot.x
        val start = left()
        val finger = cover.fetchSemanticsNode().size.width * .5f
        // The clock stands, so the cover stays where the drag put it.
        compose.mainClock.autoAdvance = false
        cover.performTouchInput {
            down(center)
            moveBy(Offset(direction * finger, 0f))
        }
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        val moved = (left() - start) * direction
        assertTrue("The cover moved $moved, the finger $finger", moved > 0 && moved < finger / 2)
        cover.performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("The cover is back in its place", start, left(), 1f)
    }

    @Test fun theMenuOfTheFullPlayerCanStopPlayback() {
        val stop = hasText("Stop playback") and hasClickAction()
        compose.onNodeWithTag("mini-player").performClick()
        compose.waitUntilWhileThePhoneRuns { playerIsOpen() }
        compose.onNodeWithContentDescription("Track options").performClick()
        compose.onNode(stop).performScrollTo().performClick()
        // Stopping clears the queue, so the app asks first, as it does for Clear.
        compose.waitUntilDisplayed(hasText("Stop playback?"))
        compose.onNodeWithText("The queue will be cleared").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onAllNodesWithText("Stop playback?").assertCountEquals(0)
        assertEquals("Cancel keeps the queue", 3, model.state.value.playback.queue.size)
        compose.onNodeWithContentDescription("Track options").performClick()
        compose.onNode(stop).performScrollTo().performClick()
        compose.onNode(hasText("Stop") and hasClickAction()).performClick()
        compose.waitUntilWhileThePhoneRuns { model.state.value.playback.queue.isEmpty() }
        compose.waitUntilWhileThePhoneRuns { !playerIsOpen() }
        compose.onAllNodesWithTag("mini-player").assertCountEquals(0)
    }

    @Test fun theMenuOfATrackInAListHasNoStopAction() {
        compose.waitUntil(10_000) {
            model.state.value.local.count { it.id.startsWith("local:gesture-") } == 3
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("device-list").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("device-list").performScrollToNode(hasText("Second Song"))
        compose.onAllNodesWithContentDescription("Options for Second Song").onFirst().performClick()
        compose.onNode(hasText("Add to queue") and hasClickAction()).assertIsDisplayed()
        compose.onAllNodesWithText("Stop playback").assertCountEquals(0)
    }

    @Test fun theSmallPlayerHasNoNextButtonBecauseASwipeChangesTheTrack() {
        compose.onAllNodesWithContentDescription("Next track").assertCountEquals(0)
        compose.onNodeWithTag("mini-player").performTouchInput { swipeLeft() }
        compose.waitUntilWhileThePhoneRuns { model.state.value.playback.index == 1 }
    }

    @Test fun aSwipeOnTheSmallPlayerBeforeTheFirstTrackAndAfterTheLastOneSaysSo() {
        compose.onNodeWithTag("mini-player").performTouchInput { swipeRight() }
        compose.waitUntilWhileThePhoneRuns {
            compose.onAllNodesWithText("Start of queue").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("The track stays", 0, model.state.value.playback.index)
        compose.onNodeWithTag("mini-player").performTouchInput { swipeLeft() }
        compose.waitUntilWhileThePhoneRuns { model.state.value.playback.index == 1 }
        compose.onNodeWithTag("mini-player").performTouchInput { swipeLeft() }
        compose.waitUntilWhileThePhoneRuns { model.state.value.playback.index == 2 }
        compose.onNodeWithTag("mini-player").performTouchInput { swipeLeft() }
        compose.waitUntilWhileThePhoneRuns {
            compose.onAllNodesWithText("End of queue").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("The track stays", 2, model.state.value.playback.index)
    }

    @Test fun aSwipeOnTheCoverOfTheFullPlayerSaysSoInsideTheFullPlayer() {
        compose.onNodeWithTag("mini-player").performClick()
        compose.waitUntilWhileThePhoneRuns { playerIsOpen() }
        compose.onNodeWithTag("player-cover").performTouchInput { swipeRight() }
        compose.waitUntilWhileThePhoneRuns {
            compose.onAllNodesWithText("Start of queue").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Start of queue").assertIsDisplayed()
        assertEquals(0, model.state.value.playback.index)
        compose.runOnIdle { model.play(tracks, 2) }
        compose.waitUntil(10_000) { model.state.value.playback.index == 2 }
        compose.onNodeWithTag("player-cover").performTouchInput { swipeLeft() }
        compose.waitUntilWhileThePhoneRuns {
            compose.onAllNodesWithText("End of queue").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("End of queue").assertIsDisplayed()
    }

    @Test fun theStopActionIsTheLastRowOfTheMenuOfTheFullPlayer() {
        compose.onNodeWithTag("mini-player").performClick()
        compose.waitUntilWhileThePhoneRuns { playerIsOpen() }
        compose.onNodeWithContentDescription("Track options").performClick()
        compose.waitUntilWhileThePhoneRuns {
            compose.onAllNodesWithText("Stop playback").fetchSemanticsNodes().isNotEmpty()
        }
        val text = androidx.compose.ui.semantics.SemanticsProperties.Text
        fun rows(
            node: androidx.compose.ui.semantics.SemanticsNode
        ): List<androidx.compose.ui.semantics.SemanticsNode> = (
            if (node.config.contains(androidx.compose.ui.semantics.SemanticsActions.OnClick) &&
                node.config.contains(text)
            ) {
                listOf(node)
            } else {
                emptyList()
            }
            ) + node.children.flatMap(::rows)
        // The menu is a window of its own, over the full player.
        val menu = compose.onAllNodes(isRoot()).fetchSemanticsNodes().first { root ->
            rows(root).any {
                it.config[text].joinToString { t -> t.text } == "Stop playback"
            } && rows(root).none { it.config[text].joinToString { t -> t.text } == "Lyrics" }
        }
        val rows = rows(menu)
        val lowest = rows.maxByOrNull { it.positionInRoot.y }!!
        assertEquals(
            "Stop playback",
            lowest.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString {
                it.text
            }
        )
    }

    @Test fun theSmallPlayerIsNotShownOnTheSettingsPages() {
        compose.onNodeWithTag("mini-player").assertIsDisplayed()
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("settings-list").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithTag("mini-player").assertCountEquals(0)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("mini-player").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun theQueueHasOneWayInAndOneIconInTheFullPlayer() {
        compose.onNodeWithTag("mini-player").performClick()
        compose.waitUntilWhileThePhoneRuns { playerIsOpen() }
        // The bottom button has the count and is the only way in. The card shows the next song and
        // is only a preview.
        compose.onNode(hasText("Queue · 3") and hasClickAction()).assertExists()
        // A small screen leaves the card out, and where it shows it only says what plays next.
        compose.onNode(hasText("NEXT IN QUEUE") and hasClickAction()).assertDoesNotExist()
        compose.onAllNodesWithContentDescription("Open queue").assertCountEquals(0)
        // Of all that can be pressed in the player, the button with the count alone names it.
        val named = hasText("queue", substring = true, ignoreCase = true) or
            hasContentDescription("queue", substring = true, ignoreCase = true)
        val inThePlayer = hasAnyAncestor(hasTestTag("player-container"))
        compose.onAllNodes(inThePlayer and hasClickAction() and named)
            .assertCountEquals(1)
            .onFirst().assert(hasText("Queue · 3"))
    }
}
