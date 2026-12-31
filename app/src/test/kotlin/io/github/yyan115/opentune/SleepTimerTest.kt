package io.github.yyan115.opentune

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.SleepTimerSheet
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowSystemClock

/**
 * The sleep timer on a phone that falls asleep. A phone that plays no music sleeps soon, and the
 * time of the timer goes on all the same.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SleepTimerTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule(order = 2)
    val stage = ServiceStage()

    private val timerIsOn get() = stage.model.state.value.sleepEndsAt > 0

    /** Sets a timer of [minutes], pauses the music and lets the phone sleep for [asleep]. */
    private fun sleepOverATimer(minutes: Int, asleep: Duration) =
        sleepOverATimer(minutes) { asleep }

    /** The same, with the length of the sleep chosen at its start. */
    private fun sleepOverATimer(minutes: Int, asleep: () -> Duration) {
        stage.play(stage.songs(1))
        stage.model.setSleepTimer(minutes)
        stage.until("the timer is set") { timerIsOn }
        stage.model.togglePlay()
        stage.until("the music pauses") { !stage.player.isPlaying }
        ShadowSystemClock.simulateDeepSleep(asleep())
    }

    private fun playAgain() {
        stage.model.togglePlay()
        stage.until("the player is told to play") { stage.player.playWhenReady }
    }

    // Fixes: Sleep timer showing 0 minutes and stopping the music much later after the phone had slept
    @Test fun aTimerThatRanOutWhileThePhoneSleptIsOver() {
        sleepOverATimer(minutes = 30, asleep = Duration.ofMinutes(40))
        playAgain()
        stage.pass(2_000)
        assertEquals("The timer still waits", false, timerIsOn)
        assertTrue("The new start was stopped", stage.player.isPlaying)
    }

    // Fixes the kind (table): Sleep timer showing 0 minutes and stopping the music much later after the phone had slept
    @Test fun theTimerCountsTheTimeThatThePhoneSleeps() {
        // What the phone slept, whether the listener plays at once, and what is left after a
        // few seconds.
        val rows = listOf(
            Triple(Duration.ofMinutes(40), false, false),
            Triple(Duration.ofMinutes(40), true, false),
            Triple(Duration.ofSeconds(30 * 60 - 3), true, false),
            Triple(Duration.ofMinutes(20), true, true)
        )
        for ((asleep, play, waits) in rows) {
            val row = "asleep for $asleep, play pressed: $play"
            sleepOverATimer(minutes = 30, asleep = asleep)
            if (play) playAgain()
            stage.pass(5_000)
            assertEquals("$row: the timer", waits, timerIsOn)
            // The timer that ran out during the sleep stops no later start of the music, and one
            // with a few seconds left stops this one.
            val ranOutAwake = asleep < Duration.ofMinutes(30) && !waits
            assertEquals("$row: music", play && !ranOutAwake, stage.player.isPlaying)
            stage.model.setSleepTimer(0)
            stage.model.stopPlayback()
            stage.until("$row: cleared") { stage.player.mediaItemCount == 0 && !timerIsOn }
        }
    }

    /** The timer reads its clock once a second, so the edges are around one second. */
    @Test fun theTimerEndsHoweverLittleIsLeft() {
        for (left in listOf(0L, 1L, 999L, 1_000L, 1_001L)) {
            sleepOverATimer(minutes = 30) {
                val endsAt = stage.model.state.value.sleepEndsAt
                Duration.ofMillis(endsAt - SystemClock.elapsedRealtime() - left)
            }
            // Straight to the player, so that no time passes between the sleep and the press.
            stage.player.play()
            stage.pass(left + 1_500)
            assertEquals("$left ms left: the timer", false, timerIsOn)
            // A timer that had run out stops nothing, and one with time left still stops.
            assertEquals("$left ms left: music", left == 0L, stage.player.isPlaying)
            stage.model.stopPlayback()
            stage.until("$left ms left: cleared") { stage.player.mediaItemCount == 0 }
        }
    }

    @Test fun theSheetShowsTheMinutesThatAreLeftAfterASleep() {
        sleepOverATimer(minutes = 30, asleep = Duration.ofMinutes(10))
        compose.setContent {
            val state by stage.model.state.collectAsStateWithLifecycle()
            OpenTuneTheme("dark") { SleepTimerSheet(state, stage.model) {} }
        }
        compose.waitForIdle()
        val left = stage.app.getString(R.string.sleep_status_timed, 20)
        assertTrue(left, compose.onAllNodes(hasText(left)).fetchSemanticsNodes().isNotEmpty())
    }
}
