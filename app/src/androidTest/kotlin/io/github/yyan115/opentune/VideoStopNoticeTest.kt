package io.github.yyan115.opentune

import android.os.Build
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.VideoStateKey
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/**
 * What the screen says when a music video does not play, from the request for its stream to the
 * message. The USB DAC of the test takes 48 kHz and no 44.1 kHz.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class VideoStopNoticeTest {
    /** The service reads what Android offers when it starts, so the device is there before. */
    @get:Rule(order = -2)
    val device = object : ExternalResource() {
        private val app
            get() = InstrumentationRegistry.getInstrumentation()
                .targetContext.applicationContext as OpenTuneApp
        override fun before() {
            app.mixerPort = MadeUpDac(48_000 to 16)
        }
        override fun after() {
            app.mixerPort = null
        }
    }

    @get:Rule(order = -6)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -5)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -4)
    val tidal = FakeTidal()

    @get:Rule(order = -3)
    val server = VideoServer()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val outputs = CopyOnWriteArrayList<RecordedOutput>()

    private fun open(bitPerfect: Boolean) = compose.runOnIdle {
        app.audioOutputs = { output -> RecordedOutput(output).also { outputs += it } }
        model.settings {
            it.copy(
                offline = false,
                welcomeDone = true,
                setupPending = false,
                equalizer = false,
                normalization = "off",
                bitPerfect = bitPerfect
            )
        }
        model.open(Release("55", "A video", "Artist", type = ReleaseType.VIDEO))
    }

    @After fun close() {
        compose.runOnIdle {
            app.outputStopped.value = null
            model.closeVideo()
            model.settings { it.copy(bitPerfect = false) }
        }
        // The screen lets go of the player here, on the main thread. What is left when the rule
        // ends runs on the thread of the test, which the player refuses.
        compose.waitForIdle()
        app.audioOutputs = { it }
    }

    private fun shown(text: String) =
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun video() = compose.onAllNodes(hasTestTag("video-player")).fetchSemanticsNodes()

    // Fixes: Music videos not sent through Bit-perfect USB output
    @Test fun aVideoThatTheDeviceHasNoFormatForStopsWithTheNotice() {
        assumeTrue("Bit-perfect output needs Android 14", Build.VERSION.SDK_INT >= 34)
        val since = System.currentTimeMillis()
        tidal.video = server.serve(SongFiles.wav(16, 44_100, 44_100 * 4) { it })
        open(bitPerfect = true)
        compose.waitUntil(40_000) {
            shown("Bit-perfect output unavailable") ||
                video().any { (it.config.getOrNull(VideoStateKey)?.position ?: 0) > 500 }
        }
        val log = app.debugLog.entries().filter { it.at >= since }.map { it.text }
        assertTrue(
            "The notice names the format: $log",
            shown("Android offers no bit-perfect format for 16-bit 44.1 kHz on this USB DAC.")
        )
        assertTrue("The place of the video says it too", shown("The video could not be played"))
        assertEquals("Outputs that opened", 0, outputs.size)
        assertEquals(
            "One line says why: $log",
            1,
            log.count {
                it == "${Fault.BIT_PERFECT_UNAVAILABLE.text}: " +
                    "no 16-bit 44.1 kHz format on Made up DAC"
            }
        )
        // The log opens in front of the listener, and not behind the video.
        compose.onNodeWithText("View debug log").performClick()
        compose.waitUntil(10_000) { video().isEmpty() }
    }

    @Test fun aVideoWhoseStreamIsGoneSaysSoWithoutTheNotice() {
        tidal.video = "https://127.0.0.1:1/video.wav"
        open(bitPerfect = false)
        compose.waitUntil(40_000) { shown("The video could not be played") }
        assertEquals(null, app.outputStopped.value)
    }
}
