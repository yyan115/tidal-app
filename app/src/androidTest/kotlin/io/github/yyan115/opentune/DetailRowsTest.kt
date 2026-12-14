package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.DetailScreen
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The rows of an album number its tracks in their order on the album. The songs of a playlist or a mix come from many albums, so each row shows
 * the cover of its song, as in TIDAL.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DetailRowsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val songs = (1..4).map { Track("tidal-$it", "Song $it", "Artist $it", "Album $it", artwork = "https://resources.tidal.com/images/$it/320x320.jpg") }

    private fun show(type: ReleaseType) {
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        val state = mutableStateOf(AppState(detail = Release("list-1", "Jungle Classics", "TIDAL", null, type = type), detailTracks = songs))
        compose.setContent { OpenTuneTheme("dark") { DetailScreen(state.value, model, onMenu = { _, _ -> }) } }
        compose.waitForIdle()
    }

    private fun numbers() = (1..4).sumOf { compose.onAllNodes(hasText("%02d".format(it)), useUnmergedTree = true).fetchSemanticsNodes().size }
    private fun covers() = compose.onAllNodes(androidx.compose.ui.test.hasTestTag("track-artwork"), useUnmergedTree = true).fetchSemanticsNodes().size

    /** The rows that the list draws: a small screen draws only the first rows of the page. */
    private fun rows() = compose.onAllNodes(hasText("Song ", substring = true), useUnmergedTree = true).fetchSemanticsNodes().size

    @Test fun aPlaylistShowsTheCoverOfEachSongAndNoNumbers() {
        show(ReleaseType.PLAYLIST)
        assertTrue("The page draws rows", rows() >= 1)
        assertEquals(0, numbers())
        assertEquals("Every row that is drawn has its cover", rows(), covers())
    }

    @Test fun aMixShowsTheCoverOfEachSongAndNoNumbers() {
        show(ReleaseType.MIX)
        assertTrue("The page draws rows", rows() >= 1)
        assertEquals(0, numbers())
        assertEquals("Every row that is drawn has its cover", rows(), covers())
    }

    @Test fun anAlbumNumbersItsTracks() {
        show(ReleaseType.ALBUM)
        assertTrue("The page draws rows", rows() >= 1)
        assertEquals("Every row that is drawn has its number", rows(), numbers())
        assertEquals(0, covers())
    }
}
