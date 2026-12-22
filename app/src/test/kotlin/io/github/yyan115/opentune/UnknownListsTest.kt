package io.github.yyan115.opentune

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.AddSongsSheet
import io.github.yyan115.opentune.ui.AddToPlaylistSheet
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.DetailScreen
import io.github.yyan115.opentune.ui.DownloadQueuePage
import io.github.yyan115.opentune.ui.LibraryScreen
import io.github.yyan115.opentune.ui.ListenScreen
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OnDeviceScreen
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.SearchScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/**
 * A page of which the app knows nothing yet does not say that nothing is there, and it counts
 * nothing. The states are the ones that the app starts with and that it has while it loads.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UnknownListsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private class Page(
        val name: String,
        val states: List<AppState>,
        @param:StringRes val nothing: Int,
        val content: @Composable (AppState, MainViewModel) -> Unit
    )

    /** The app has just started, and it loads the library for the first time. */
    private val unknown =
        listOf(AppState(signedIn = true), AppState(signedIn = true, syncing = true))

    /**
     * What the pages say or count wrongly, each page in each of its states. [open] opens what the
     * page shows only after a tap.
     */
    private fun claims(pages: List<Page>, open: () -> Unit = {}): List<String> {
        // The playback service does not run here, and the app takes that as a player that is not
        // reachable.
        val application = ApplicationProvider.getApplicationContext<Application>()
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(application).declareActionUnbindable(it) }
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        val shown = mutableStateOf<Pair<Page, AppState>?>(null)
        compose.setContent {
            shown.value?.let { (page, state) ->
                key(page, state) { OpenTuneTheme("dark") { page.content(state, model) } }
            }
        }
        val resources = compose.activity.resources
        return pages.flatMap { page ->
            val texts = listOf(
                resources.getString(page.nothing),
                resources.getQuantityString(R.plurals.track_count, 0, 0)
            )
            page.states.flatMapIndexed { index, state ->
                compose.runOnIdle { shown.value = page to state }
                compose.waitForIdle()
                open()
                compose.waitForIdle()
                texts.filter {
                    compose.onAllNodes(hasText(it), useUnmergedTree = true)
                        .fetchSemanticsNodes().isNotEmpty()
                }.map { "${page.name}, state ${index + 1}: $it" }
            }
        }
    }

    /** The tabs of the library that have a list of the account, in the state [state]. */
    private fun tabs(state: AppState) = listOf(
        R.string.library_no_saved,
        R.string.library_no_albums,
        R.string.library_no_artists,
        R.string.playlist_none
    ).mapIndexed { tab, text ->
        Page("tab $tab", listOf(state), text) { shown, model ->
            LibraryScreen(shown, model, {}, {}, {}, tab, {})
        }
    }

    // Fixes: Library showing 0 tracks while it loads
    // Fixes the kind (table): Library showing 0 tracks while it loads
    @Test fun noTabOfTheLibraryCountsNothingWhileItLoads() {
        assertEquals(emptyList<String>(), claims(tabs(unknown.last())))
    }

    // Fixes: Library and playlist folders shown as empty when they could not load
    @Test fun noTabOfTheLibraryIsEmptyWhenNothingLoadsAndItsListIsNotThere() {
        assertEquals(emptyList<String>(), claims(tabs(unknown.first())))
    }

    // Fixes: Playlist on the device showing 0 tracks while it loads
    // Fixes the kind (table): Playlist on the device showing 0 tracks while it loads
    @Test fun noOpenPlaylistCountsItsSongsBeforeTheyWereRead() {
        val pages = listOf("local:p1", "p1").map { id ->
            val playlist = Release(id, "Night drives", "", null, type = ReleaseType.PLAYLIST)
            val loading = AppState(detail = playlist, detailLoading = true)
            Page("playlist $id", listOf(loading), R.string.detail_no_tracks) { state, model ->
                DetailScreen(state, model, { _, _ -> })
            }
        }
        assertEquals(emptyList<String>(), claims(pages))
    }

    // Fixes: Add songs shown as empty while it loads or after a failed search
    // Fixes the kind (table): Add songs shown as empty while it loads or after a failed search
    @Test fun noSheetSaysThatNothingIsThereBeforeItsListCame() {
        val playlist = Release("p1", "Night drives", "", null, type = ReleaseType.PLAYLIST)
        val pages = listOf(
            Page("songs", unknown, R.string.playlist_add_empty) { state, model ->
                AddSongsSheet(playlist, state, model) {}
            },
            Page("playlists", unknown, R.string.playlist_none) { state, model ->
                AddToPlaylistSheet(Track("1", "Song", "Artist"), state, model, {}, {})
            }
        )
        assertEquals(emptyList<String>(), claims(pages))
    }

    // Fixes: No folders yet shown while the playlist folders load
    // Fixes the kind (table): No folders yet shown while the playlist folders load
    @Test fun noQuestionForAFolderSaysThatThereIsNoneBeforeTheFoldersCame() {
        val playlist = Release("p1", "Night drives", "", null, type = ReleaseType.PLAYLIST)
        val pages = unknown.map { state ->
            val listed = state.copy(playlists = listOf(playlist))
            Page("folders", listOf(listed), R.string.folder_none_hint) { shown, model ->
                LibraryScreen(shown, model, {}, {}, {}, 3, {})
            }
        }
        val move = compose.activity.getString(R.string.playlist_move_description, playlist.title)
        val found = claims(pages) {
            compose.onNodeWithContentDescription(move).performClick()
            compose.onNodeWithText(
                compose.activity.getString(R.string.move_title, playlist.title)
            ).assertExists()
        }
        assertEquals(emptyList<String>(), found)
    }

    // Fixes: On device page and download queue shown as empty when the app starts
    // Fixes the kind (table): On device page and download queue shown as empty when the app starts
    @Test fun noPageSaysThatNothingIsThereBeforeTheLibraryWasRead() {
        val offline = AppState(signedIn = true, settings = Settings(offline = true))
        val search = AppState(searchQuery = "night")
        val pages = listOf(
            Page("On device", listOf(AppState()), R.string.device_empty_title) { state, model ->
                OnDeviceScreen(state, model, {}, {}, {}, {}, {}, {})
            },
            Page("Queue", listOf(AppState()), R.string.downloads_queue_empty) { state, model ->
                DownloadQueuePage(state, model)
            },
            Page("Home", listOf(offline), R.string.home_empty_title) { state, model ->
                ListenScreen(state, model, {}, {}, {}, {}, {}, {})
            },
            Page("Search", listOf(search), R.string.search_none) { state, model ->
                SearchScreen(state, model, {}, {})
            }
        )
        assertEquals(emptyList<String>(), claims(pages))
    }
}
