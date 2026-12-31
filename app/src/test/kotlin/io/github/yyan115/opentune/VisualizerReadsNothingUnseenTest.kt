package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Spectrum
import io.github.yyan115.opentune.playback.AudioSpectrum
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The player of the app with the visualizer on and no screen that shows its bars. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class VisualizerReadsNothingUnseenTest {
    @get:Rule val stage = ServiceStage()

    /** Whether samples are read while two more seconds of the song are heard. */
    private fun read(): Boolean {
        idleEveryThread()
        AudioSpectrum.clear()
        stage.pass(2_000)
        idleEveryThread()
        return AudioSpectrum.latest(FloatArray(Spectrum.SIZE))
    }

    // Fixes the kind (table): Battery used by the visualizer while its bars are not on the screen
    @Test fun noSampleIsReadWhileNoBarsAreOnTheScreen() {
        stage.app.settings.update { it.copy(visualizer = true) }
        stage.play(stage.songs(2))
        val states = listOf<Pair<String, () -> Unit>>(
            "no bars yet" to {},
            "after the bars left the screen" to {
                AudioSpectrum.show()
                AudioSpectrum.hide()
            },
            "after a change of a setting" to {
                stage.app.settings.update { it.copy(normalization = it.normalization) }
                stage.app.settings.update { it.copy(visualizer = false) }
                stage.app.settings.update { it.copy(visualizer = true) }
            }
        )
        for ((what, arrive) in states) {
            arrive()
            assertEquals(what, false, read())
        }
        AudioSpectrum.show()
        stage.until("samples are read with bars on the screen") {
            AudioSpectrum.latest(FloatArray(Spectrum.SIZE))
        }
        AudioSpectrum.hide()
    }
}
