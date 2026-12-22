package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.DetailScreen
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PageRoute
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A playlist whose songs did not come says why until they do, whatever the app does meanwhile. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaylistNotLoadedTest {
    @get:Rule(order = -2)
    val tidal = FakeTidal()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val playlist = Release("list-1", "Night drives", "", null, type = ReleaseType.PLAYLIST)

    @Before fun startWithoutACopy() {
        app.library.clearCache(tidal.userId)
        app.settings.update { it.copy(offline = false, welcomeDone = true, setupPending = false) }
    }

    @After fun clean() {
        app.settings.update { it.copy(offline = false) }
        app.library.clearCache(tidal.userId)
    }

    private fun text(id: Int) = compose.activity.getString(id)
    private fun count(id: Int) = compose.onAllNodes(hasText(text(id))).fetchSemanticsNodes().size

    /** Opens the playlist once the library of the account is loaded. */
    private fun open() {
        compose.setContent {
            val state by model.state.collectAsStateWithLifecycle()
            OpenTuneTheme("dark") { DetailScreen(state, model, onMenu = { _, _ -> }) }
        }
        settled()
        compose.runOnIdle { model.open(playlist) }
        settled()
    }

    private fun settled() {
        compose.waitUntil(30_000) {
            tidal.log.any { "playlistsAndFavoritePlaylists" in it } &&
                !model.state.value.syncing && !model.state.value.detailLoading
        }
        compose.waitForIdle()
    }

    private fun assertThatItSaysWhy(moment: String) {
        assertEquals(moment, 0, count(R.string.detail_no_tracks))
        assertEquals(moment, 1, count(R.string.action_retry))
    }

    // Fixes: Playlist shown as empty after a failed load or in offline mode
    @Test fun aPlaylistThatDidNotLoadSaysWhyAfterTheLibraryLoadedAndAPageWasOpen() {
        tidal.refuse = "playlists/list-1" to 404
        open()
        assertThatItSaysWhy("After the load")
        compose.runOnIdle { model.sync() }
        settled()
        assertThatItSaysWhy("After the library loaded again")
        compose.runOnIdle { model.openPage(PageRoute.album("1")) }
        compose.runOnIdle { model.closeDetail() }
        compose.waitForIdle()
        assertThatItSaysWhy("After a page over it closed")
        tidal.refuse = null
        compose.onNodeWithText(text(R.string.action_retry)).performClick()
        settled()
        compose.onNodeWithText(text(R.string.detail_no_tracks)).assertIsDisplayed()
        assertEquals(0, count(R.string.action_retry))
    }

    // Fixes: Playlist shown as empty after a failed load or in offline mode
    @Test fun aPlaylistWithoutASongOnTheDeviceIsNotEmptyInOfflineMode() {
        tidal.playlistItems.getOrPut(playlist.id) { java.util.concurrent.CopyOnWriteArrayList() }
            .addAll(listOf(11, 12))
        open()
        compose.runOnIdle { model.settings { it.copy(offline = true) } }
        compose.waitUntil(10_000) { model.state.value.settings.offline }
        for (opened in listOf(playlist, playlist.copy(id = "never-opened"))) {
            compose.runOnIdle { model.open(opened) }
            settled()
            assertEquals(0, count(R.string.detail_no_tracks))
            compose.onNodeWithText(text(R.string.page_error_offline)).assertIsDisplayed()
        }
    }
}
