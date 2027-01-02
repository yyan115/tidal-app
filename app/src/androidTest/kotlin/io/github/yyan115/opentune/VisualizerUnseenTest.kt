package io.github.yyan115.opentune

import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Spectrum
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.AudioSpectrum
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.VISUALIZER_API
import java.io.File
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The audio is read for the visualizer only while its bars are on the screen. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class VisualizerUnseenTest {
    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val outputs = AndroidOutputs()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val file get() = File(app.filesDir, "unseen.wav")
    private val samples = FloatArray(Spectrum.SIZE)

    @Before fun prepare() {
        assumeTrue(Build.VERSION.SDK_INT >= VISUALIZER_API)
        compose.runOnIdle {
            model.clearQueue()
            model.settings { it.copy(welcomeDone = true, visualizer = true, bitPerfect = false) }
        }
        compose.awaitThePlayer(model)
    }

    @After fun clean() {
        compose.mainClock.autoAdvance = true
        // Not after the screen is at rest, which bars on the screen never are.
        compose.runOnUiThread {
            model.settings { it.copy(visualizer = false) }
            model.stopPlayback()
        }
        file.delete()
    }

    /**
     * Draws frames until [done]. The bars draw a new frame all the time while a song plays, so the
     * screen never comes to rest, and the test moves its clock by hand.
     */
    private fun draw(what: String, done: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 20_000
        while (!done()) {
            assertTrue("Waited for $what: $AudioSpectrum", SystemClock.elapsedRealtime() < end)
            compose.mainClock.advanceTimeByFrame()
            Thread.sleep(10)
        }
    }

    /** Lets [ms] of the song be heard. */
    private fun hear(ms: Long) {
        val from = outputs.playedMs()
        draw("$ms ms of the song") { outputs.playedMs() > from + ms }
    }

    private fun waitForSamples() = draw("the samples") { AudioSpectrum.latest(samples) }

    /** Lets a second of the song be heard with the setting on, and no sample is read. */
    private fun assertNothingIsRead(where: String) {
        // The bars that left the screen are gone once the output went on by a moment.
        hear(500)
        AudioSpectrum.clear()
        hear(1_000)
        assertFalse("Samples are read $where: $AudioSpectrum", AudioSpectrum.latest(samples))
    }

    // Fixes: Battery used by the visualizer while its bars are not on the screen
    @Test fun noSampleIsReadWhileTheBarsAreNotOnTheScreen() {
        file.writeBytes(SongFiles.wav(16, 44_100, 44_100 * 60) { (it % 100 - 50) * 300 })
        val song = Track(
            "local:unseen",
            "Unseen",
            "Artist",
            "Local audio checks",
            durationMs = 60_000,
            localUri = Uri.fromFile(file).toString()
        ).also(app.library::save)
        compose.runOnIdle { model.play(listOf(song), 0, "", shuffle = false) }
        compose.waitUntil(20_000) { outputs.playedMs() > 500 }
        compose.mainClock.autoAdvance = false
        assertNothingIsRead("on the home page")
        compose.onNodeWithTag("mini-player").performClick()
        waitForSamples()
        assertTrue("The bars get the music", samples.any { abs(it) > 0.001f })
        // Out of sight, as with the screen off.
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertNothingIsRead("behind the screen")
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitForSamples()
        compose.onNodeWithContentDescription("Close player").performClick()
        // The player slides out before its bars are gone.
        compose.mainClock.advanceTimeBy(2_000)
        assertNothingIsRead("after the player closed")
    }
}
