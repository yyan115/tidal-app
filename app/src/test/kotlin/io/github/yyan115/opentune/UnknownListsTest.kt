package io.github.yyan115.opentune

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.LibraryScreen
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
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

    /** What the pages say or count wrongly, each page in each of its states. */
    private fun claims(pages: List<Page>): List<String> {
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
}
