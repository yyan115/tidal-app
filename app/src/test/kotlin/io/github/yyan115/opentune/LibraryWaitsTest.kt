package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.LocalPlaylist
import io.github.yyan115.opentune.core.PageData
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.PageUi
import io.github.yyan115.opentune.ui.awaits
import org.junit.Assert.assertEquals
import org.junit.Test

/** When a tab of the library shows the loading sign, and when it shows its rows or a message. */
class LibraryWaitsTest {
    private val release = Release("2", "Album", "Artist", null)
    private val loading = AppState(signedIn = true, syncing = true)

    private val top = TidalClient.ROOT_FOLDER

    /** The tabs that wait, by their numbers. */
    private fun AppState.waiting(mixes: PageUi? = null) = (0..4).filter { awaits(it, mixes) }

    @Test fun eachTabWaitsForItsOwnRowsWhileTheLibraryLoads() {
        val page = PageUi(page = PageData("mixes", "Mixes", emptyList()))
        assertEquals(listOf(0, 1, 2, 3), loading.waiting(page))
        val songs = loading.copy(favorites = listOf(Track("1", "Song", "Artist", "Album")))
        assertEquals("The songs are there", listOf(1, 2, 3), songs.waiting(page))
        val albums = songs.copy(albums = listOf(release))
        assertEquals("The albums are there", listOf(2, 3), albums.waiting(page))
        val playlists = albums.copy(playlists = listOf(release))
        assertEquals("The playlists are there", listOf(2), playlists.waiting(page))
        val artists = playlists.copy(artists = listOf(release))
        assertEquals("The artists are there", emptyList<Int>(), artists.waiting(page))
    }

    // Fixes: Message that nothing is there while a search or a folder loads
    // Fixes the kind (table): Message that nothing is there while a search or a folder loads
    @Test fun aListOfPlaylistsWaitsUntilItsRowsOrTheAnswerOfTidalAreThere() {
        val own = LocalPlaylist("local:1", "On the device", emptyList())
        val offline = Settings(offline = true)
        val cases = listOf(
            Triple("the first load", loading to top, true),
            Triple(
                "a playlist of the device",
                loading.copy(localPlaylists = listOf(own)) to top,
                false
            ),
            Triple(
                "an empty account",
                loading.copy(folders = mapOf(top to emptyList())) to top,
                false
            ),
            Triple("nothing loads", loading.copy(syncing = false) to top, false),
            Triple("a folder that opens", loading to "folder", true),
            Triple("a folder without a sync", loading.copy(syncing = false) to "folder", true),
            Triple("a folder in offline mode", loading.copy(settings = offline) to "folder", false),
            Triple("a folder after sign-out", AppState() to "folder", false),
            Triple(
                "a folder that is empty",
                loading.copy(folders = mapOf("folder" to emptyList())) to "folder",
                false
            )
        )
        for ((name, case, waits) in cases) {
            val (state, folder) = case
            assertEquals(name, waits, state.awaits(3, null, folder))
        }
    }

    @Test fun aTabWithoutRowsDoesNotWaitWhenNothingLoads() {
        val failed = PageUi(error = "TIDAL could not be reached")
        assertEquals(emptyList<Int>(), AppState(signedIn = true).waiting(failed))
        assertEquals("Signed out", emptyList<Int>(), AppState().waiting())
    }

    @Test fun theMixesWaitUntilTheirPageOrItsErrorIsThere() {
        val online = AppState(signedIn = true)
        assertEquals("Before the first request", listOf(4), online.waiting())
        assertEquals(listOf(4), online.waiting(PageUi(loading = true)))
        val offline = online.copy(settings = Settings(offline = true))
        assertEquals("Offline mode has no page to wait for", emptyList<Int>(), offline.waiting())
    }
}
