package io.github.yyan115.opentune

import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.DetailScreen
import io.github.yyan115.opentune.ui.ListDownloadQuestion
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PageScreen
import io.github.yyan115.opentune.ui.PagesViewModel
import io.github.yyan115.opentune.ui.SearchScreen
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/**
 * A page of TIDAL knows which of its songs are on the device. Its Download button counts only the
 * other ones, and its rows carry the sign of a song that is on the device.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageDownloadCountTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val pagesOfSongs = listOf("album", "mix", "playlist")

    private fun onDevice(stage: PageStage, count: Int) {
        // A test before this one may have left its songs in the library.
        val _ = stage.app.library.writableDatabase.delete("tracks", null, null)
        stage.songs().take(count).forEach {
            // A file that is there, because a song whose file is gone is not on the device.
            val file = File(stage.app.filesDir, "stored-${it.id}").apply {
                writeBytes(ByteArray(1))
            }
            stage.app.library.save(it.copy(localUri = Uri.fromFile(file).toString()))
        }
    }

    private var kind by mutableStateOf<String?>(null)

    private lateinit var model: MainViewModel

    /** Puts the page of a kind on the screen, which a later call can change. */
    private fun start(stage: PageStage) {
        model = MainViewModel(stage.app)
        val pages = PagesViewModel(stage.app)
        compose.setContent {
            val state by model.state.collectAsState()
            OpenTuneTheme("dark") {
                key(kind) {
                    when (kind) {
                        "album" -> PageScreen(PageRoute.album("1"), state, model, pages) {}
                        "mix" -> PageScreen(PageRoute.mix("1"), state, model, pages) {}
                        "playlist" -> DetailScreen(state, model, { _, _ -> })
                    }
                }
                ListDownloadQuestion(state, model)
            }
        }
    }

    /** Shows the page [page] of the stage and waits for its songs and for the library. */
    private fun show(stage: PageStage, page: String, stored: Int) {
        val first = stage.songs().first()
        val playlist = Release("list", "Night drives", "", null, type = ReleaseType.PLAYLIST)
        if (page == "playlist") compose.runOnUiThread { model.open(playlist) }
        compose.runOnIdle { kind = page }
        await {
            model.state.value.local.size == stored &&
                compose.onAllNodesWithTag("download-all").fetchSemanticsNodes().isNotEmpty() &&
                (page != "playlist" || model.state.value.detailTracks.any { it.id == first.id })
        }
    }

    /** Waits for [done], and lets the time of the app go on, in which it reads its library. */
    private fun await(done: () -> Boolean) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            done()
        }
    }

    private fun shown(text: String) =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    // Fixes: Download button counting songs that are already on the device
    // Fixes the kind (table): Download button counting songs that are already on the device
    @Test fun theQuestionOfEveryPageCountsTheSongsThatAreNotOnTheDevice() {
        val stage = PageStage(total = 14).also { it.connect() }
        onDevice(stage, 2)
        start(stage)
        val counted = pagesOfSongs.map { page ->
            show(stage, page, 2)
            compose.onNodeWithTag("download-all").performClick()
            await { shown("Download 12 songs?") || shown("Download 14 songs?") }
            val number = if (shown("Download 12 songs?")) 12 else 14
            compose.onNodeWithText("Cancel").performClick()
            compose.waitForIdle()
            page to number
        }
        assertEquals(pagesOfSongs.map { it to 12 }, counted)
    }

    @Test fun anAlbumWhoseSongsAreAllOnTheDeviceOffersNoDownload() {
        val stage = PageStage(total = 14).also { it.connect() }
        onDevice(stage, 14)
        start(stage)
        show(stage, "album", 14)
        compose.onNodeWithTag("download-all").assertIsNotEnabled()
    }

    /** The songs of a library, which counts how often they are read from the first one on. */
    private class CountedSongs(private val songs: List<Track>) : AbstractList<Track>() {
        var reads = 0
        override val size get() = songs.size

        override fun get(index: Int): Track {
            if (index == 0) reads++
            return songs[index]
        }
    }

    @Test fun theSearchScreenReadsALargeLibraryOnlyWhenItsListChanges() {
        val stage = PageStage(total = 3).also { it.connect() }
        model = MainViewModel(stage.app)
        val library = CountedSongs(stage.songs())
        var state by mutableStateOf(AppState(local = library))
        compose.setContent {
            OpenTuneTheme("dark") { SearchScreen(state, model, {}, {}) }
        }

        fun redraws() = repeat(3) {
            compose.runOnIdle { state = state.copy(sleepEndsAt = state.sleepEndsAt + 1) }
            compose.waitForIdle()
        }
        redraws()
        val empty = library.reads
        compose.runOnIdle { state = state.copy(searchQuery = "Song") }
        compose.waitForIdle()
        val searched = library.reads
        redraws()
        assertEquals(
            "reads for an empty search, and at redraws of one search",
            0 to 0,
            empty to library.reads - searched
        )
    }

    @Test fun theRowsOfAnAlbumShowTheSongsThatAreOnTheDevice() {
        val stage = PageStage(total = 2).also { it.connect() }
        onDevice(stage, 2)
        start(stage)
        show(stage, "album", 2)
        compose.onNodeWithTag("page-list").performScrollToNode(hasText("Song 1"))
        compose.waitForIdle()
        val signs =
            hasContentDescription(compose.activity.getString(R.string.track_available_offline))
        assertEquals(
            2,
            compose.onAllNodes(signs, useUnmergedTree = true).fetchSemanticsNodes().size
        )
    }
}
