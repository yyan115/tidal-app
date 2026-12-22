package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.NowPlayingScreen
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PlaybackState
import io.github.yyan115.opentune.ui.PlayerSheet
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The player shows the message about a refused song under the song, in one place. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class RefusedSongPlayerTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show(message: String) {
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        compose.setContent {
            val scope = rememberCoroutineScope()
            val sheet = androidx.compose.runtime.remember { PlayerSheet(true, scope) }
            OpenTuneTheme("dark") {
                NowPlayingScreen(
                    AppState(
                        settings = Settings(welcomeDone = true),
                        playback = PlaybackState(queue = Fixtures.tracks(3), error = message)
                    ),
                    model,
                    sheet,
                    {},
                    {},
                    {},
                    {}
                )
            }
        }
        compose.waitForIdle()
    }

    @Test fun theMessageOfARefusedSongShows() {
        val text = "TIDAL refused the request. Your subscription may have ended."
        show(text)
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    @Test fun theMessageOfAPreviewShows() {
        val text = "TIDAL sent only a 30-second preview. Your subscription may have ended."
        show(text)
        compose.onNodeWithText(text).assertIsDisplayed()
    }
}
