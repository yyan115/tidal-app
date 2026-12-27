package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.SourceText
import io.github.yyan115.opentune.data.Fault
import java.io.File
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** A video stays in view as long as it plays, and a phone that is not needed may go dark. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VideoScreenOnTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val screen = createAndroidComposeRule<ComponentActivity>()
    private val stage = VideoStage(screen)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(screen).around(stage)

    // Fixes: Screen turning off in the middle of a music video
    @Test fun theScreenStaysOnWhileAVideoPlaysAndNotWhileItIsPaused() {
        stage.gate = CountDownLatch(1)
        assertEquals("Before a video", false, stage.keepsTheScreenOn())
        stage.open()
        stage.until("the request") { stage.asked.isNotEmpty() }
        assertEquals("While it loads", true, stage.keepsTheScreenOn())
        stage.gate.countDown()
        stage.untilItPlays()
        assertEquals("While it plays", true, stage.keepsTheScreenOn())
        screen.onNodeWithContentDescription("Pause video").performClick()
        stage.until("the pause") { stage.state?.playing == false }
        assertEquals("While it is paused", false, stage.keepsTheScreenOn())
        screen.onNodeWithContentDescription("Play video").performClick()
        stage.untilItPlays()
        assertEquals("While it plays again", true, stage.keepsTheScreenOn())
        stage.close()
        assertEquals("After the video was closed", false, stage.keepsTheScreenOn())
    }

    @Test fun theScreenStaysOnWhileAVideoWaitsForMoreOfItsFile() {
        stage.seconds = 20
        stage.breaks = true
        stage.fileGate = CountDownLatch(1)
        stage.open()
        stage.untilItPlays()
        stage.until("the end of what came") {
            stage.state?.let { !it.playing && it.position > 5_000 } == true
        }
        assertEquals("While it waits", true, stage.keepsTheScreenOn())
        stage.fileGate.countDown()
        stage.untilItPlays()
        assertEquals("When it goes on", true, stage.keepsTheScreenOn())
    }

    /** What a video that does not play shows, and how it comes to that. */
    private val stops = mapOf<String, () -> Unit>(
        "in offline mode" to { stage.open(offline = true) },
        "without an address" to {
            stage.refusal = 404
            stage.open()
            stage.until("the refusal") {
                app.debugLog.entries().any { it.text.startsWith(Fault.LOAD_FAILED.text) }
            }
        },
        "without its file" to {
            stage.refusal = null
            stage.fileRefusal = 404
            stage.open()
            stage.until("the reason") {
                val reason = screen.activity.getString(R.string.video_error_play)
                screen.onAllNodes(hasText(reason)).fetchSemanticsNodes().isNotEmpty()
            }
        },
        "at its end" to {
            stage.fileRefusal = null
            stage.seconds = 3
            stage.open()
            stage.untilItPlays()
            stage.until("the end") { stage.state?.playing == false }
        }
    )

    @Test fun aVideoThatDoesNotPlayLetsTheScreenTurnOff() {
        for ((moment, stop) in stops) {
            stop()
            assertEquals(moment, false, stage.keepsTheScreenOn())
            stage.close()
        }
    }

    // Fixes the kind (rule): Screen turning off in the middle of a music video
    @Test fun everyPageThatDrawsAVideoKeepsTheScreenOn() {
        val pages = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }
            .associate { it.name to SourceText.code(it.readText()) }
            .filterValues { Regex("""\b(?:ContentFrame|PlayerSurface|PlayerView)\(""") in it }
        assertEquals(listOf("VideoPlayer.kt"), pages.keys.toList())
        val dark = pages.filterValues { "keepScreenOn()" !in it }.keys
        assertEquals("Pages that let the screen turn off", emptySet<String>(), dark)
    }
}
