package io.github.yyan115.opentune

import android.media.audiofx.Equalizer
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.EqualizerSheet
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The sheet of the equalizer while another app holds the equalizer of all sound. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class HeldEqualizerTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    // Fixes: Equalizer unavailable while another app uses it for all sound
    @Test fun theSheetShowsThePresetsWhileAnotherHoldsTheSharedEqualizer() {
        val other = runCatching { Equalizer(HIGH, 0) }.getOrNull()
        assumeTrue("This device has no equalizer", other != null)
        try {
            compose.setContent { EqualizerSheet(Settings(equalizer = true), {}, {}) }
            compose.waitForIdle()
            val unavailable = context.getString(R.string.eq_unavailable)
            assertEquals(0, compose.onAllNodesWithText(unavailable).fetchSemanticsNodes().size)
            compose.onNodeWithText(context.getString(R.string.eq_preset)).assertExists()
        } finally {
            other?.release()
        }
    }

    private companion object {
        const val HIGH = 1000
    }
}
