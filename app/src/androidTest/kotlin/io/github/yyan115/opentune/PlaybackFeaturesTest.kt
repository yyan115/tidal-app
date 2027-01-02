package io.github.yyan115.opentune

import android.content.ComponentName
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.EqualizerInfo
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/**
 * Sleep timer, volume normalization, equalizer and output information, using an original test
 * recording.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaybackFeaturesTest {
    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val outputs = AndroidOutputs()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = 0)
    val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var app: OpenTuneApp
    private lateinit var model: MainViewModel
    private lateinit var track: Track

    /** The song is in the library before the screen starts, so its first reading has it. */
    @get:Rule(order = -1)
    val song = object : ExternalResource() {
        override fun before() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val app = instrumentation.targetContext.applicationContext as OpenTuneApp
            val file = File(app.filesDir, "features-test.flac")
            instrumentation.context.assets.open("night-walk.flac").use { input ->
                file.outputStream().use(input::copyTo)
            }
            track = Track(
                "local:features-test",
                "Night Walk",
                "Playback test",
                "Local audio checks",
                durationMs = 30_000,
                localUri = Uri.fromFile(file).toString(),
                quality = "FLAC · 24-bit · 96 kHz",
                replayGain = -6.0
            )
            app.library.save(track)
        }
    }

    @Before fun seedAudio() {
        app = compose.activity.application as OpenTuneApp
        model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        compose.runOnIdle {
            model.clearQueue()
            model.settings { it.copy(offline = true, normalization = "off", equalizer = false) }
        }
        compose.waitUntil(10_000) { model.state.value.local.any { it.id == track.id } }
        compose.awaitThePlayer(model)
    }

    private fun startPlaying() {
        compose.runOnIdle { model.play(listOf(track)) }
        compose.waitUntil(25_000) {
            model.state.value.playback.playing || model.state.value.playback.error != null
        }
        assertNull(model.state.value.playback.error)
    }

    /** Android plays half a second more of the song. */
    private fun soundGoesOn() {
        val played = outputs.playedMs()
        compose.waitUntil(10_000) { outputs.playedMs() > played + 500 }
        assertTrue(model.state.value.playback.playing)
    }

    private fun volume(player: MediaController): Float = compose.runOnUiThread { player.volume }

    private fun controller(): MediaController {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val future = MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, PlaybackService::class.java))
        ).buildAsync()
        var result: MediaController? = null
        future.addListener({ result = future.get() }, ContextCompat.getMainExecutor(context))
        compose.waitUntil(10_000) { result != null }
        return requireNotNull(result)
    }

    @Test fun sleepTimerPausesAtTheEndOfTheTrackAndCanBeCancelled() {
        startPlaying()
        compose.runOnIdle { model.setSleepTimer(15) }
        compose.waitUntil(10_000) {
            model.state.value.sleepEndsAt > SystemClock.elapsedRealtime() + 14 * 60_000
        }
        compose.runOnIdle { model.setSleepTimer(0) }
        compose.waitUntil(10_000) {
            model.state.value.sleepEndsAt == 0L && !model.state.value.sleepAtTrackEnd
        }
        compose.runOnIdle { model.setSleepTimer(0, endOfTrack = true) }
        compose.waitUntil(10_000) { model.state.value.sleepAtTrackEnd }
        compose.waitUntil(15_000) { model.state.value.playback.duration > 29_000 }
        compose.seekFromElsewhere(model, model.state.value.playback.duration - 1_500)
        compose.waitUntil(30_000) { !model.state.value.playback.playing }
        compose.waitUntil(10_000) { !model.state.value.sleepAtTrackEnd }
        assertEquals(0L, model.state.value.sleepEndsAt)
    }

    @Test fun normalizationTurnsALoudTrackDownAndOffRestoresIt() {
        startPlaying()
        val player = controller()
        try {
            compose.waitUntil(10_000) { volume(player) == 1f }
            compose.runOnIdle { model.settings { it.copy(normalization = "track") } }
            compose.waitUntil(10_000) { kotlin.math.abs(volume(player) - 0.5012f) < 0.01f }
            compose.runOnIdle { model.settings { it.copy(normalization = "off") } }
            compose.waitUntil(10_000) { volume(player) == 1f }
        } finally {
            compose.runOnUiThread { player.release() }
        }
    }

    @Test fun equalizerCanBeSwitchedOnWhilePlaying() {
        val info = EqualizerInfo.read(InstrumentationRegistry.getInstrumentation().targetContext) {
            throw AssertionError("The equalizer of the emulator could not be read", it)
        }
        assertNotNull("The emulator should provide the built-in equalizer", info)
        assertTrue(info!!.bands > 0 && info.maxLevel > info.minLevel)
        startPlaying()
        compose.runOnIdle {
            model.settings {
                it.copy(
                    equalizer = true,
                    equalizerLevels = List(info.bands) {
                        if (it == 0) {
                            info.maxLevel
                        } else {
                            0
                        }
                    }
                )
            }
        }
        compose.waitUntilWhileThePhoneRuns { model.state.value.settings.equalizer }
        soundGoesOn()
        // Another app that asks for the effect of the same output finds the app in control of it.
        val session = app.debugLog.entries().last { it.text.startsWith("audio session ") }
        val other = Equalizer(-1, session.text.removePrefix("audio session ").toInt())
        try {
            compose.waitUntilWhileThePhoneRuns { other.enabled }
            assertEquals(info.maxLevel, other.getBandLevel(0).toInt())
            assertFalse("The app holds the equalizer", other.hasControl())
            compose.runOnIdle { model.settings { it.copy(equalizer = false) } }
            compose.waitUntilWhileThePhoneRuns { !model.state.value.settings.equalizer }
            compose.waitUntilWhileThePhoneRuns { other.hasControl() }
            soundGoesOn()
        } finally {
            other.release()
        }
    }
}
