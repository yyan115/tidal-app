package io.github.yyan115.opentune

import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** A playlist stays where the listener left it, and shows the songs that it holds. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaylistPageTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val file by lazy { File(app.filesDir, "playlist-page.flac") }
    private val tidal = FakeTidal()

    private val start = object : ExternalResource() {
        override fun before() {
            tidal.playlists.add("list-1")
            tidal.owned.add("list-1")
            tidal.playlistItems["list-1"] = CopyOnWriteArrayList((1..40).toList())
            tidal.found.add(1)
            tidal.found.add(41)
            app.settings.update {
                it.copy(offline = false, welcomeDone = true, setupPending = false, theme = "dark")
            }
        }

        override fun after() {
            val _ = file.delete()
            app.library.clearCache(tidal.userId)
        }
    }
    private val screen = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(EmptyPlayer())
        .around(LibraryCleanup()).around(tidal).around(start).around(screen)
        .around(ClosedKeyboard())

    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]
    private fun text(id: Int, vararg values: Any) = app.getString(id, *values)

    private fun count(text: String) = screen.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    private fun tap(label: String) {
        val button = hasText(label) and hasClickAction()
        screen.waitUntil(30_000) { screen.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
        // The menu of a song is longer than a low screen. A tab of a page does not scroll.
        val _ = runCatching { screen.onAllNodes(button).onFirst().performScrollTo() }
        screen.onAllNodes(button).onFirst().performClick()
    }

    private fun openPlaylistsTab() {
        tap(text(R.string.nav_library))
        screen.waitUntil(30_000) { !model.state.value.syncing }
        tap(text(R.string.label_playlists))
    }

    private fun openThePlaylist() {
        openPlaylistsTab()
        screen.waitUntil(30_000) { model.state.value.playlists.isNotEmpty() }
        val title = model.state.value.playlists.first().title
        tap(title)
        scrollTo("Song 1")
    }

    /** Waits until the page has the row [title] and scrolls it into view. */
    private fun scrollTo(title: String) = screen.waitUntil(30_000) {
        runCatching {
            screen.onNodeWithTag("detail-list").performScrollToNode(hasText(title))
        }.isSuccess
    }

    /** Waits until the songs were read again after [change] and the screen shows them. */
    private fun awaitTheReload(change: String) {
        screen.waitUntil(30_000) {
            val sent = tidal.log.indexOfFirst { it.startsWith(change) }
            sent >= 0 && tidal.log.drop(sent + 1)
                .any { it.startsWith("GET playlists/list-1/items?") && "offset=0" in it }
        }
        screen.waitForIdle()
    }

    // Fixes: Playlist jumping back to the top after a song was moved, removed or added
    @Test fun thePlaceInAPlaylistStaysAfterASongLeaves() {
        openThePlaylist()
        scrollTo("Song 30")
        screen.onNodeWithContentDescription(text(R.string.track_options, "Song 30"))
            .performClick()
        tap(text(R.string.track_remove_from_playlist))
        awaitTheReload("DELETE playlists/list-1/items")
        screen.waitUntil(30_000) { model.state.value.opened.release?.loading == false }
        assertEquals(39, model.state.value.detailTracks.size)
        screen.onNodeWithText("Song 30").assertDoesNotExist()
        // The song above the one that left still stands where it was.
        screen.onNodeWithText("Song 29").assertIsDisplayed()
    }

    // Fixes: Playlist jumping back to the top after a song was moved, removed or added
    @Test fun theSongsInAddSongsKeepTheirMarksWhileThePlaylistLoadsAgain() {
        openThePlaylist()
        scrollTo(text(R.string.playlist_add_songs))
        tap(text(R.string.playlist_add_songs))
        screen.onNode(hasSetTextAction()).performTextInput("song")
        val added = hasContentDescription(text(R.string.playlist_add_song, "Song 41"))
        screen.waitUntil(30_000) { screen.onAllNodes(added).fetchSemanticsNodes().isNotEmpty() }
        val mark = tidal.log.size
        tidal.slow = "playlists/list-1/items" to 4_000L
        screen.onNode(added).performClick()
        screen.waitUntil(30_000) {
            tidal.log.drop(mark).any { it.startsWith("GET playlists/list-1/items") }
        }
        // Song 1 was in the playlist before, so the sheet does not offer it while the page loads.
        assertBothAreMarked()
        tidal.slow = null
        awaitTheReload("POST playlists/list-1/items")
        screen.waitUntil(30_000) { model.state.value.opened.release?.loading == false }
        assertBothAreMarked()
    }

    /** Song 1 and Song 41 stand as songs of the playlist, and neither can be added. */
    private fun assertBothAreMarked() {
        listOf("Song 1", "Song 41").forEach {
            val add = hasContentDescription(text(R.string.playlist_add_song, it))
            assertEquals(0, screen.onAllNodes(add).fetchSemanticsNodes().size)
            val mark = hasContentDescription(text(R.string.playlist_song_added, it))
            assertEquals(1, screen.onAllNodes(mark).fetchSemanticsNodes().size)
        }
    }

    // Fixes: Playlist opened in offline mode staying short after offline mode is off
    @Test fun aPlaylistOpenedOfflineShowsEverySongOnceOfflineModeIsOff() {
        instrumentation.context.assets.open("night-walk.flac").use { input ->
            file.outputStream().use(input::copyTo)
        }
        openThePlaylist()
        screen.onNodeWithContentDescription(text(R.string.action_back)).performClick()
        app.library.save(
            Track("3", "Song 3", "Artist", localUri = Uri.fromFile(file).toString(), addedAt = 1)
        )
        screen.runOnIdle { model.settings { it.copy(offline = true) } }
        screen.waitUntil(30_000) { model.state.value.settings.offline }
        val title = model.state.value.playlists.first().title
        tap(title)
        scrollTo("Song 3")
        assertEquals(0, count("Song 2"))
        screen.runOnIdle { model.settings { it.copy(offline = false) } }
        scrollTo("Song 2")
    }

    @Test fun aNewPlaylistStandsInTheList() {
        openPlaylistsTab()
        tap(text(R.string.playlist_new))
        screen.onNode(hasSetTextAction()).performTextInput("Morning drive")
        tap(text(R.string.action_create))
        screen.waitUntil(30_000) { tidal.playlists.size == 2 }
        screen.waitForIdle()
        screen.waitUntil(30_000) {
            screen.onAllNodes(hasText("Morning drive")).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
