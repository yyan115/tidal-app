package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.LibraryList
import io.github.yyan115.opentune.core.LocalPlaylist
import io.github.yyan115.opentune.core.PageData
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.FoundSongs
import io.github.yyan115.opentune.ui.LibraryState
import io.github.yyan115.opentune.ui.ListStatus
import io.github.yyan115.opentune.ui.ListStatus.Failed
import io.github.yyan115.opentune.ui.ListStatus.Known
import io.github.yyan115.opentune.ui.ListStatus.Loading
import io.github.yyan115.opentune.ui.ListStatus.Offline
import io.github.yyan115.opentune.ui.PageUi
import io.github.yyan115.opentune.ui.PlaylistChange
import io.github.yyan115.opentune.ui.deviceRelease
import io.github.yyan115.opentune.ui.failureAboveRows
import io.github.yyan115.opentune.ui.knows
import io.github.yyan115.opentune.ui.statusOf
import io.github.yyan115.opentune.ui.statusOfDetail
import io.github.yyan115.opentune.ui.statusOfPlaylists
import io.github.yyan115.opentune.ui.statusOfSongsToAdd
import io.github.yyan115.opentune.ui.tracksIn
import io.github.yyan115.opentune.ui.whileLibraryLoads
import io.github.yyan115.opentune.ui.withCopies
import io.github.yyan115.opentune.ui.withFolder
import io.github.yyan115.opentune.ui.withPlaylistInFolders
import io.github.yyan115.opentune.ui.withoutFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What each tab of the library knows of its list, from the start of the app to a failed load. */
class LibraryStatusTest {
    private val top = TidalClient.ROOT_FOLDER
    private val why = "TIDAL could not be reached"
    private val release = Release("2", "Album", "Artist", null)
    private val song = Track("1", "Song", "Artist", "Album")

    private val started = AppState(signedIn = true)
    private val read = started.copy(library = LibraryState(read = true))
    private val loading = read.whileLibraryLoads()
    private val failed = read.copy(library = LibraryState(read = true, error = why))
    private val offline = read.copy(settings = Settings(offline = true))
    private val empty = read.withFolder(top, emptyList()).copy(
        library = LibraryState(read = true, known = LibraryList.entries.toSet())
    )

    @Test fun aPlaylistTakesItsPlaceInTheFolders() {
        fun playlist(id: String, title: String) =
            Release(id, title, "", type = ReleaseType.PLAYLIST)
        val folders = mapOf(
            top to listOf(playlist("1", "alpha"), playlist("2", "Delta")),
            "f" to listOf(playlist("3", "Mike"))
        )
        val state = empty.copy(folders = folders)
        fun titles(changed: AppState) = changed.folders.mapValues { (_, rows) ->
            rows.joinToString(" ") { it.title }
        }
        fun new(id: String, title: String) = PlaylistChange(playlist(id, title), added = true)
        fun named(id: String, title: String) = PlaylistChange(playlist(id, title))
        fun gone(id: String, title: String) = PlaylistChange(playlist(id, title), there = false)
        val rows = listOf(
            new("9", "Bravo") to "alpha Bravo Delta | Mike",
            new("9", "Zulu") to "alpha Delta Zulu | Mike",
            new("9", "A") to "A alpha Delta | Mike",
            named("3", "Echo") to "alpha Delta | Echo",
            named("2", "Echo") to "alpha Echo | Mike",
            named("1", "Zulu") to "Delta Zulu | Mike",
            // A playlist of a folder that did not load keeps its place there.
            named("9", "Zulu") to "alpha Delta | Mike",
            gone("3", "Mike") to "alpha Delta | ",
            gone("9", "Zulu") to "alpha Delta | Mike"
        )
        for ((change, expected) in rows) {
            val changed = state.withPlaylistInFolders(change)
            assertEquals(expected, titles(changed).values.joinToString(" | "))
        }
        val unknown = state.copy(folders = emptyMap()).withPlaylistInFolders(new("9", "Zulu"))
        assertEquals("A list that did not load", emptyMap<String, List<Release>>(), unknown.folders)
    }

    /** The tabs that have a list of the account: tracks, albums, artists and playlists. */
    private fun AppState.tabs() = (0..3).map { statusOf(it, null) }

    private fun all(status: ListStatus) = List(4) { status }

    // Fixes: Library and playlist folders shown as empty when they could not load
    // Fixes the kind (table): Library and playlist folders shown as empty when they could not load
    @Test fun aListWithoutRowsIsEmptyOnlyWhenTheAppHasIt() {
        val cases = listOf(
            Triple("the app starts", started, all(Loading)),
            Triple("the library was read, before the load", loading, all(Loading)),
            Triple("the load failed", failed, all(Failed(why))),
            Triple("the load failed without a reason", read, all(Failed(null))),
            Triple("offline mode without a copy", offline, all(Offline)),
            Triple("an account with nothing in it", empty, all(Known)),
            Triple("the account loads again", empty.whileLibraryLoads(), all(Known)),
            Triple("signed out, the app starts", AppState(), all(Loading)),
            Triple("signed out", read.copy(signedIn = false), all(Known))
        )
        for ((name, state, statuses) in cases) assertEquals(name, statuses, state.tabs())
    }

    @Test fun eachListIsKnownAsSoonAsItComes() {
        val order = listOf(LibraryList.Favorites, LibraryList.Albums, LibraryList.Artists)
        var state = loading
        order.forEachIndexed { index, list ->
            state = state.knows(list)
            val known = List(index + 1) { Known }
            assertEquals("After $list", known, state.tabs().take(index + 1))
            assertEquals("After $list", Loading, state.tabs()[index + 1])
        }
        val stopped = state.copy(syncing = false, library = state.library.copy(error = why))
        assertEquals(listOf(Known, Known, Known, Failed(why)), stopped.tabs())
    }

    @Test fun rowsThatAreThereAreKnownWhateverHappens() {
        val rows = AppState(
            signedIn = true,
            favorites = listOf(song.copy(localUri = "content://1")),
            albums = listOf(release),
            artists = listOf(release),
            playlists = listOf(release)
        )
        for (state in listOf(started, loading, failed, offline)) {
            val withRows = rows.copy(
                syncing = state.syncing,
                library = state.library,
                settings = state.settings
            )
            assertEquals(all(Known), withRows.tabs())
        }
    }

    @Test fun aFailureStandsOnceAboveTheRowsOrInTheirPlace() {
        val rows = failed.copy(playlists = listOf(release))
        assertNull("In the place of the rows", failed.failureAboveRows(3, Failed(why)))
        assertEquals("Above the rows", why, rows.failureAboveRows(3, Known))
        assertNull(rows.copy(settings = Settings(offline = true)).failureAboveRows(3, Known))
        val folders = read.copy(playlists = listOf(release)).withoutFolder(top, Failed(why))
        assertEquals("The folders did not come", why, folders.failureAboveRows(3, Known))
        assertNull("The albums have no folders", folders.failureAboveRows(1, Known))
    }

    @Test fun savedTracksThatAreNotOnTheDeviceAreNotCountedAsNoneInOfflineMode() {
        val saved = offline.copy(favorites = listOf(song)).knows(LibraryList.Favorites)
        assertEquals(Offline, saved.statusOf(0, null))
        val onDevice = saved.copy(favorites = listOf(song, song.copy(localUri = "content://1")))
        assertEquals(Known, onDevice.statusOf(0, null))
        assertEquals("Online", Known, saved.copy(settings = Settings()).statusOf(0, null))
    }

    @Test fun thePlaylistsAreKnownWithTheirFoldersOrWithAnyRow() {
        val own = LocalPlaylist("local:1", "On the device", emptyList())
        val playlists = loading.knows(LibraryList.Playlists)
        val noFolders = playlists.copy(syncing = false).withoutFolder(top, Failed(why))
        val cases = listOf(
            Triple("the folders are on their way", playlists, Loading),
            Triple("the folders did not come", noFolders, Failed(why)),
            Triple("the folders load again", noFolders.whileLibraryLoads(), Loading),
            Triple("the folders are there", playlists.withFolder(top, emptyList()), Known),
            Triple("a playlist of the account", loading.copy(playlists = listOf(release)), Known),
            Triple("a playlist of the device", failed.copy(localPlaylists = listOf(own)), Known),
            Triple("a later list failed", failed.knows(LibraryList.Playlists), Failed(why))
        )
        for ((name, state, status) in cases) assertEquals(name, status, state.statusOfPlaylists())
    }

    // Fixes: Message that nothing is there while a search or a folder loads
    // Fixes the kind (table): Message that nothing is there while a search or a folder loads
    @Test fun aFolderIsKnownOnceItsListIsThere() {
        val missing = read.withoutFolder("folder", Failed(why))
        val cases = listOf(
            Triple("the folder opens", read, Loading),
            Triple("the folder opens while the library loads", loading, Loading),
            Triple("its list did not come", missing, Failed(why)),
            Triple("it is asked for again", missing.withoutFolder("folder", null), Loading),
            Triple("the library loads again", missing.whileLibraryLoads(), Failed(why)),
            Triple("offline without a copy", read.withoutFolder("folder", Offline), Offline),
            Triple("its list came", missing.withFolder("folder", emptyList()), Known),
            Triple("signed out", AppState(), Known)
        )
        for ((name, state, status) in cases) {
            assertEquals(name, status, state.statusOf(3, null, "folder"))
        }
        val kept = read.withFolder("folder", listOf(release)).withoutFolder("folder", Failed(why))
        assertEquals("A list from before stays", listOf(release), kept.folders["folder"])
        assertEquals(Known, kept.statusOf(3, null, "folder"))
    }

    // Fixes: Playlist shown as empty after a failed load or in offline mode
    // Fixes the kind (table): Playlist shown as empty after a failed load or in offline mode
    @Test fun aPlaylistIsEmptyOnlyWhenItsSongsCame() {
        val open = read.copy(opened = Fixtures.opened(release))
        val loading = read.copy(opened = Fixtures.opened(release, loading = true))
        val without = read.copy(opened = Fixtures.opened(release, error = why))
        val cases = listOf(
            Triple("the songs load", loading, Loading),
            Triple("the songs did not come", without, Failed(why)),
            Triple("the library loads again after that", without.whileLibraryLoads(), Failed(why)),
            Triple("the load of the library failed", open.copy(library = failed.library), Known),
            Triple("there are no songs", open, Known)
        )
        for ((name, state, status) in cases) assertEquals(name, status, state.statusOfDetail())
    }

    @Test fun theNumberOfSongsOfAPlaylistIsTheOneOfTheLibraryUntilTheSongsCame() {
        val own = LocalPlaylist("local:1", "On the device", listOf("1", "2"))
        val release = deviceRelease(own)
        val open = read.copy(opened = Fixtures.opened(release, loading = true))
        val there = open.copy(localPlaylists = listOf(own))
        assertNull("The library was not read", open.tracksIn(deviceRelease(own)))
        assertEquals(2, there.tracksIn(deviceRelease(own)))
        val failed = there.copy(opened = Fixtures.opened(release, error = why))
        assertEquals(2, failed.tracksIn(release))
        val loaded = there.copy(opened = Fixtures.opened(release, listOf(song)))
        assertEquals("The songs that came", 1, loaded.tracksIn(deviceRelease(own)))
    }

    @Test fun theSongsToAddAreKnownOnceTheDeviceAndTidalAnswered() {
        val found = FoundSongs("night", listOf(song))
        val refused = FoundSongs("night", error = why)
        val saved = failed.knows(LibraryList.Favorites)
        val cases = listOf(
            Triple("no text, the saved tracks load", loading.statusOfSongsToAdd("", null), Loading),
            Triple("no text, they failed", failed.statusOfSongsToAdd("", null), Failed(why)),
            Triple("no text, none is saved", saved.statusOfSongsToAdd("", null), Known),
            Triple("the app starts", started.statusOfSongsToAdd("night", found), Loading),
            Triple("TIDAL searches", read.statusOfSongsToAdd("night", null), Loading),
            Triple("TIDAL answered", read.statusOfSongsToAdd("night", found), Known),
            Triple("TIDAL refused", read.statusOfSongsToAdd("night", refused), Failed(why)),
            Triple("offline mode", offline.statusOfSongsToAdd("night", null), Known)
        )
        for ((name, status, expected) in cases) assertEquals(name, expected, status)
    }

    @Test fun pagesOfTidalThatHomeShowsTogetherAreKnownWhenAllOfThemCame() {
        val page = PageUi(page = PageData("home", "Home", emptyList()))
        val refused = PageUi(error = why)
        val cases = listOf(
            Triple("before the first request", listOf(null, null), Loading),
            Triple("one is there", listOf(page, PageUi(loading = true)), Loading),
            Triple("one did not come", listOf(page, refused), Failed(why)),
            Triple("one is there and loads again", listOf(page.copy(loading = true), page), Known),
            Triple("both are there", listOf(page, page), Known)
        )
        for ((name, pages, status) in cases) assertEquals(name, status, statusOf(pages))
    }

    @Test fun theMixesAreKnownWithTheirPage() {
        val page = PageUi(page = PageData("mixes", "Mixes", emptyList()))
        val cases = listOf(
            Triple("before the first request", read to null, Loading),
            Triple("the page loads", read to PageUi(loading = true), Loading),
            Triple("the page did not come", read to PageUi(error = why), Failed(why)),
            Triple("the page is there", read to page, Known),
            Triple("the page loads again", read to page.copy(loading = true), Known),
            Triple("offline mode", offline to null, Offline),
            Triple("signed out", AppState() to null, Known)
        )
        for ((name, case, status) in cases) {
            assertEquals(name, status, case.first.statusOf(4, case.second))
        }
    }

    @Test fun aListIsKnownFromItsCopyAndNotWithoutOne() {
        val copies = mapOf(
            LibraryList.Albums to emptyList(),
            LibraryList.Artists to null,
            LibraryList.Playlists to listOf(release)
        )
        val state = read.withCopies(tracks = false, copies, top = null)
        assertEquals(setOf(LibraryList.Albums, LibraryList.Playlists), state.library.known)
        assertNull("The top level has no copy", state.folders[top])
        val tracks = read.withCopies(tracks = true, copies, top = listOf(release))
        assertEquals(LibraryList.Artists, (LibraryList.entries - tracks.library.known).single())
        assertEquals(listOf(release), tracks.folders[top])
        val newer = read.withFolder(top, emptyList()).withCopies(true, copies, listOf(release))
        assertEquals("What TIDAL sent stays", emptyList<Release>(), newer.folders[top])
    }
}
