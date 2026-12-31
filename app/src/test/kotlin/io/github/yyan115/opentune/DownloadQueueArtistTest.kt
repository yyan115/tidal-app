package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.DownloadQueuePage
import io.github.yyan115.opentune.ui.DownloadQueueState
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** A row of the download queue names the artist, which tells two songs of one title apart. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DownloadQueueArtistTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun everyRowOfTheQueueNamesItsArtist() {
        val stage = PageStage(total = 1).also { it.connect() }
        val model = MainViewModel(stage.app)
        val artists = listOf("First Artist", "Second Artist", "Third Artist")
        val rows = artists.mapIndexed { index, artist ->
            Download(Track("$index", "Intro", artist), failed = index == 2)
        }
        compose.setContent {
            OpenTuneTheme("dark") {
                DownloadQueuePage(AppState(downloads = DownloadQueueState(rows)), model)
            }
        }
        artists.forEach { compose.onNodeWithText(it).assertIsDisplayed() }
    }
}
