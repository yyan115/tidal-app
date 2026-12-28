package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.OpenVideo
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * A video goes on where it was when Android builds the screen again, and it makes no sound while
 * nobody can see it.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VideoKeptTest {
    private val screen = createAndroidComposeRule<ComponentActivity>()
    private val stage = VideoStage(screen)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(screen).around(stage)
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val position get() = checkNotNull(stage.state).position

    private fun pause() {
        screen.onNodeWithContentDescription("Pause video").performClick()
        stage.until("the pause") { stage.state?.playing == false }
    }

    /** Moves the slider under the video, once the page knows how long the video is. */
    private fun moveTo(milliseconds: Float) {
        val slider = SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
        stage.until("the length of the video") {
            screen.onNode(slider).fetchSemanticsNode()
                .config[SemanticsProperties.ProgressBarRangeInfo].range.endInclusive > milliseconds
        }
        screen.onNode(slider).performSemanticsAction(SemanticsActions.SetProgress) {
            val _ = it(milliseconds)
        }
    }

    // Fixes: Music video starting over after a change to dark mode or of the text size
    @Test fun aVideoGoesOnWhereItWasWhenAndroidBuildsTheScreenAgain() {
        stage.open()
        stage.until("the first five seconds") { position > 5_000 }
        stage.rebuild()
        assertTrue("The place after it: $position", position > 5_000)
        stage.untilItPlays()
        stage.until("the next second") { position > 6_000 }
        assertEquals("Requests for the address", 1, stage.asked.size)
    }

    // Fixes the kind (table): Music video starting over after a change to dark mode or of the text size
    @Test fun whateverTheVideoDidStaysWhenAndroidBuildsTheScreenAgain() {
        val moments = mapOf<String, () -> Unit>(
            "paused" to {
                stage.until("two seconds") { position > 2_000 }
                pause()
            },
            "paused at another place" to {
                pause()
                moveTo(30_000f)
                stage.until("the place") { position == 30_000L }
            },
            "playing at another place" to {
                moveTo(30_000f)
                stage.until("the place") { position >= 30_000L }
                stage.untilItPlays()
            }
        )
        for ((moment, act) in moments) {
            stage.asked.clear()
            stage.open()
            stage.untilItPlays()
            act()
            // The page reads the place twice a second.
            if (stage.state?.playing == false) stage.pass(milliseconds = 600)
            val before = checkNotNull(stage.state)
            repeat(2) { stage.rebuild() }
            if (before.playing) stage.untilItPlays()
            stage.until("$moment: the place") { position >= before.position }
            val after = checkNotNull(stage.state)
            assertEquals(moment, before.playing, after.playing)
            if (!before.playing) assertEquals(moment, before.position, after.position)
            assertEquals("$moment: requests for the address", 1, stage.asked.size)
            stage.close()
        }
    }

    @Test fun aVideoThatStillLoadsWhileAndroidBuildsTheScreenAgainPlaysThen() {
        stage.gate = CountDownLatch(1)
        stage.open()
        stage.until("the request") { stage.asked.isNotEmpty() }
        stage.rebuild()
        stage.gate.countDown()
        stage.untilItPlays()
        assertEquals("Requests for the address", 1, stage.asked.size)
    }

    /**
     * The screen that shows a video says when it is visible (S), when Android builds it again (R)
     * and when the listener leaves it (L), and the address arrives (A) at any time between. Every
     * order of these, up to two ways out, with and without a way back.
     */
    private fun orders(): List<List<Char>> {
        var longest = listOf(listOf('S'))
        var visits = longest
        repeat(2) {
            longest = longest.flatMap { visit -> "RL".map { out -> visit + out + 'S' } }
            visits = visits + longest
        }
        visits = visits + visits.flatMap { visit -> "RL".map { out -> visit + out } }
        return visits.flatMap { visit ->
            (0..visit.size).map { place -> visit.toMutableList().apply { add(place, 'A') } }
        }
    }

    /**
     * A video plays while the screen shows it, unless the listener left it and its address had
     * arrived by the time that they came back.
     */
    private fun plays(order: List<Char>): Boolean {
        if (order.last { it != 'A' } != 'S') return false
        val left = order.lastIndexOf('L')
        if (left < 0) return true
        val back = order.withIndex().first { it.index > left && it.value == 'S' }.index
        return order.indexOf('A') > back
    }

    @Test fun aVideoPlaysForItsListenerWheneverItsAddressArrives() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val orders = orders()
        assertTrue("The orders: ${orders.size}", orders.size > 50)
        for ((number, order) in orders.withIndex()) {
            stage.gate = CountDownLatch(1)
            val video = Release("${1_000 + number}", "Video", "", type = ReleaseType.VIDEO)
            val open = screen.runOnIdle { OpenVideo(app, video, offline = false, scope) }
            stage.until("the request") { stage.asked.size > number }
            for (event in order) {
                when (event) {
                    'S' -> screen.runOnIdle { open.shown() }

                    'R' -> screen.runOnIdle { open.hidden(forAMoment = true) }

                    'L' -> screen.runOnIdle { open.hidden(forAMoment = false) }

                    else -> {
                        stage.gate.countDown()
                        stage.until("the address") { open.player.mediaItemCount > 0 }
                    }
                }
            }
            val moment = order.joinToString("")
            assertEquals(moment, plays(order), screen.runOnIdle { open.player.playWhenReady })
            screen.runOnIdle { open.release() }
        }
        scope.cancel()
    }

    // Fixes: Music video stopping on its way into the picture-in-picture window on Android 17
    @Test fun aVideoPlaysOnWhenAndroidStopsTheAppOnTheWayIntoTheSmallWindow() {
        stage.open()
        stage.until("two seconds") { position > 2_000 }
        stage.shrink(stops = true)
        stage.untilItPlays()
        stage.until("the next second") { position > 3_000 }
        assertEquals("Requests for the address", 1, stage.asked.size)
    }

    // Fixes the kind (table): Music video stopping on its way into the picture-in-picture window on Android 17
    @Test fun theWayIntoTheSmallWindowChangesNothingAboutAVideo() {
        for (stops in listOf(false, true)) {
            val way = if (stops) "with a stop" else "without a stop"

            stage.open()
            stage.untilItPlays()
            stage.shrink(stops)
            stage.untilItPlays()
            stage.turn(on = false)
            stage.pass(milliseconds = 1_000)
            assertEquals("$way, it plays in the dark", false, app.videoPlays)
            stage.turn(on = true)
            stage.pass(milliseconds = 1_000)
            assertEquals("$way, then dark for a while", false, stage.state?.playing)
            stage.close()
            stage.rebuild()

            stage.open()
            stage.untilItPlays()
            pause()
            stage.shrink(stops)
            stage.pass(milliseconds = 1_000)
            assertEquals("$way, paused before", false, stage.state?.playing)
            stage.close()
            stage.rebuild()

            stage.gate = CountDownLatch(1)
            stage.asked.clear()
            stage.open()
            stage.until("the request") { stage.asked.isNotEmpty() }
            stage.shrink(stops)
            stage.gate.countDown()
            stage.untilItPlays()
            stage.close()
            stage.rebuild()
        }
    }

    /** The moments at which the screen of the phone can turn off. */
    private val moments = mapOf<String, () -> Unit>(
        "while the address is on its way" to {
            stage.gate = CountDownLatch(1)
            stage.open()
            stage.until("the request") { stage.asked.isNotEmpty() }
        },
        "while it plays" to {
            stage.open()
            stage.untilItPlays()
        }
    )

    // Fixes: Music video starting to play with the screen off
    // Fixes the kind (table): Music video starting to play with the screen off
    @Test fun noVideoPlaysWhileTheScreenIsOff() {
        for ((moment, start) in moments) {
            stage.asked.clear()
            start()
            stage.turn(on = false)
            stage.gate.countDown()
            stage.until("$moment: the file") { stage.filesAsked > 0 }
            stage.pass(milliseconds = 3_000)
            assertEquals("$moment: it plays in the dark", false, app.videoPlays)
            stage.turn(on = true)
            stage.pass(milliseconds = 1_000)
            assertEquals("$moment: it waits for the listener", false, stage.state?.playing)
            screen.onNodeWithContentDescription("Play video").performClick()
            stage.untilItPlays()
            stage.close()
        }
    }
}
