package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.PageData
import io.github.yyan115.opentune.core.Release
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

    /** The tabs that wait, by their numbers. */
    private fun AppState.waiting(mixes: PageUi? = null) = (0..4).filter { awaits(it, mixes) }

    @Test fun eachTabWaitsForItsOwnRowsWhileTheLibraryLoads() {
        val page = PageUi(page = PageData("mixes", "Mixes", emptyList()))
        assertEquals(listOf(0, 1, 2), loading.waiting(page))
        val songs = loading.copy(favorites = listOf(Track("1", "Song", "Artist", "Album")))
        assertEquals("The songs are there", listOf(1, 2), songs.waiting(page))
        val albums = songs.copy(albums = listOf(release))
        assertEquals("The albums are there", listOf(2), albums.waiting(page))
        val artists = albums.copy(artists = listOf(release))
        assertEquals("The artists are there", emptyList<Int>(), artists.waiting(page))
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
