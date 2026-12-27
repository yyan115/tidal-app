package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * A video ends when the listener leaves it, however that happens. A player that stays plays on
 * behind the app, and nothing on the screen can stop it.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VideoEndsTest {
    private val screen = createAndroidComposeRule<ComponentActivity>()
    private val stage = VideoStage(screen)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(screen).around(stage)

    private fun assertItEndsWith(leave: () -> Unit) {
        stage.open()
        stage.untilItPlays()
        assertEquals("The players before", 1, stage.sounds)
        leave()
        stage.until("the end of the video") { stage.sounds == 0 }
    }

    @Test fun aVideoEndsWhenItIsClosed() = assertItEndsWith { stage.close() }

    /** The file of the next one is held back, so that only the player of the first one counts. */
    @Test fun aVideoEndsWhenAnotherOneOpensAtOnce() {
        assertItEndsWith {
            stage.fileGate = CountDownLatch(1)
            stage.open()
        }
        stage.fileGate.countDown()
        stage.untilItPlays()
        assertEquals("The players", 1, stage.sounds)
    }

    @Test fun aVideoEndsWhenItIsClosedWhileAndroidBuildsTheScreenAgain() =
        assertItEndsWith { stage.rebuild(meanwhile = stage::close) }

    @Test fun aVideoEndsWithTheActivity() = assertItEndsWith { stage.end() }

    /** The answer for the address comes when nobody waits for it any more. */
    @Test fun aVideoThatIsClosedWhileItLoadsAsksForNoFile() {
        for (close in listOf(stage::close, { stage.rebuild(meanwhile = stage::close) })) {
            stage.gate = CountDownLatch(1)
            val requests = stage.asked.size
            stage.open()
            stage.until("the request") { stage.asked.size > requests }
            close()
            // The screen applies the close on its next frame. An answer that comes before that
            // frame still finds the video open.
            screen.waitForIdle()
            stage.gate.countDown()
            stage.pass(milliseconds = 2_000)
            assertEquals("The files that were asked for", 0, stage.filesAsked)
        }
    }
}
