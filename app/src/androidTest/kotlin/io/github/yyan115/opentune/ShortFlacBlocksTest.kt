package io.github.yyan115.opentune

import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.OutputPolicy
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A 24-bit FLAC file whose blocks are shorter than 2 ms plays on the decoder of the phone. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class ShortFlacBlocksTest {
    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val outputs = AndroidOutputs()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val file get() = File(app.filesDir, "short-blocks.flac")

    @Before fun prepare() {
        compose.runOnIdle {
            model.clearQueue()
            model.settings {
                it.copy(
                    offline = false,
                    welcomeDone = true,
                    visualizer = false,
                    bitPerfect = false,
                    normalization = "off",
                    equalizer = false
                )
            }
        }
        OutputPolicy.state.clear()
        compose.awaitThePlayer(model)
    }

    @After fun clean() {
        compose.runOnIdle { model.stopPlayback() }
        OutputPolicy.state.clear()
        file.delete()
    }

    // Fixes: FLAC files with very short blocks never starting
    @Test fun aSongOfShortBlocksIsHeard() {
        // 191 samples at 96 kHz are just under 2 ms, and the file is eight seconds long.
        file.writeBytes(
            SongFiles.flac(24, 96_000, 96_000 * 8, 6, { ((it % 200) - 100) shl 12 }, block = 191)
        )
        val song = Track(
            "local:short-blocks",
            "Short blocks",
            "Artist",
            "Local audio checks",
            durationMs = 8_000,
            localUri = Uri.fromFile(file).toString(),
            quality = "test"
        ).also(app.library::save)
        compose.runOnIdle { model.play(listOf(song), 0, "", shuffle = false) }
        // The FLAC decoder of Android 11 returns about 225 blocks a second, however short they
        // are, so there such a file plays with gaps. The test asks that the song is not stopped.
        compose.waitUntil(40_000) { outputs.playedMs() > 500 || app.outputStopped.value != null }
        assertNull(app.outputStopped.value)
        assertNull(model.state.value.playback.error)
        assertNull("The check of the decoder passed", OutputPolicy.state.blockedReason)
    }
}
