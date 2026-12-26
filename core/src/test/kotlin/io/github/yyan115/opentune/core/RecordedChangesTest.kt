package io.github.yyan115.opentune.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The requests of the client that change the account, against answers that the real service
 * sent (see RecordedAnswers.kt). The answers were taken on things that the recording made itself:
 * a playlist, a folder and four favourites, each taken back at once. Each test sends the request
 * through the client and holds it to the recorded one, with the same method, address, form and
 * ETag, and then checks what the client reads of the answer and which list it says it changed.
 */
class RecordedChangesTest {
    private val playlist = Recorded.read("playlist-create").answer().getString("uuid")
    private val folder = Recorded.read(
        "folder-create"
    ).answer().getJSONObject("data").getString("id")
    private val changed = mutableListOf<LibraryList>()

    private fun replay(vararg answers: Recorded) = Replay(*answers).also { replay ->
        replay.client.onLibraryWritten = { changed += it }
    }

    private fun send(
        recorded: Recorded,
        vararg values: Pair<String, String>,
        call: suspend (TidalClient) -> Unit
    ) {
        val replay = replay(recorded)
        runBlocking { call(replay.client) }
        replay.assertSent(recorded, *values)
    }

    // --- playlists

    @Test fun aNewPlaylistIsMadeWithATitleAndAnEmptyDescriptionAndIsAnswered201() {
        val recorded = Recorded.read("playlist-create")
        val replay = replay(recorded)
        val release = runBlocking { replay.client.createPlaylist(recorded.field("title")) }
        replay.assertSent(recorded)
        assertEquals(201, recorded.status)
        assertEquals(playlist, release.id)
        assertEquals(ReleaseType.PLAYLIST, release.type)
        assertEquals(RECORDED_USER, release.ownerId)
        assertTrue(release.title.startsWith("Example title"))
        assertEquals(listOf(LibraryList.Playlists), changed)
    }

    @Test fun aTrackIsAddedAtTheEndWithTheETagOfTheReadBefore() {
        val info = Recorded.read("playlist-own-info")
        val add = Recorded.read("playlist-add-track")
        val replay = replay(info, add)
        runBlocking { replay.client.addToPlaylist(playlist, add.field("trackIds")) }
        replay.assertSent(info, "playlist" to playlist)
        replay.assertSent(add, "playlist" to playlist)
        assertEquals(info.etag, replay.sent[1].matched)
        assertEquals("112706878", add.field("trackIds"))
        assertEquals("0", add.field("toIndex"))
        assertEquals(listOf(LibraryList.Playlists), changed)
    }

    @Test fun aTrackIsMovedAfterTheTrackAtItsPlaceWasChecked() {
        val info = Recorded.read("playlist-own-info")
        val item = Recorded.read("playlist-own-items").first(1)
        val move = Recorded.read("playlist-move-track")
        val replay = replay(info, item, move)
        runBlocking {
            replay.client.moveInPlaylist(playlist, 0, move.field("toIndex").toInt(), "112706878")
        }
        replay.assertSent(info, "playlist" to playlist)
        assertEquals(
            "v1/playlists/$playlist/items?countryCode=$RECORDED_COUNTRY&limit=1&offset=0",
            replay.sent[1].target
        )
        replay.skip()
        replay.assertSent(move, "playlist" to playlist)
        assertEquals(info.etag, replay.sent[2].matched)
    }

    @Test fun aTrackIsRemovedAfterTheTrackAtItsPlaceWasCheckedAndWithTheETag() {
        val info = Recorded.read("playlist-own-info")
        val item = Recorded.read("playlist-own-items").first(1)
        val remove = Recorded.read("playlist-remove-track")
        val replay = replay(info, item, remove)
        runBlocking { replay.client.removeFromPlaylist(playlist, 1, "112706878") }
        replay.assertSent(info, "playlist" to playlist)
        assertEquals(
            "v1/playlists/$playlist/items?countryCode=$RECORDED_COUNTRY&limit=1&offset=1",
            replay.sent[1].target
        )
        replay.skip()
        replay.assertSent(remove, "playlist" to playlist)
        assertEquals(info.etag, replay.sent[2].matched)
    }

    @Test fun aPlaylistIsRenamedByAFormWithTheNewTitle() {
        val recorded = Recorded.read("playlist-rename")
        send(recorded, "playlist" to playlist) {
            it.renamePlaylist(playlist, recorded.field("title"))
        }
        assertEquals(listOf(LibraryList.Playlists), changed)
    }

    @Test fun aPlaylistIsDeletedAndTheAnswerHasNoBody() {
        val recorded = Recorded.read("playlist-delete")
        send(recorded, "playlist" to playlist) { it.deletePlaylist(playlist) }
        assertEquals(204, recorded.status)
        assertNull(recorded.body)
        assertEquals(listOf(LibraryList.Playlists), changed)
    }

    // --- favourites

    @Test fun aTrackIsSavedAndUnsaved() {
        val add = Recorded.read("favorite-track-add")
        val id = add.field("trackIds")
        send(add) { it.setFavorite(id, true) }
        send(Recorded.read("favorite-track-remove")) { it.setFavorite(id, false) }
        assertEquals(listOf(LibraryList.Favorites, LibraryList.Favorites), changed)
    }

    @Test fun anAlbumIsSavedAndUnsaved() {
        val add = Recorded.read("favorite-album-add")
        val id = add.field("albumIds")
        send(add) { it.setAlbumFavorite(id, true) }
        send(Recorded.read("favorite-album-remove")) { it.setAlbumFavorite(id, false) }
        assertEquals(listOf(LibraryList.Albums, LibraryList.Albums), changed)
    }

    @Test fun anArtistIsFollowedAndUnfollowed() {
        val add = Recorded.read("favorite-artist-add")
        val id = add.field("artistIds")
        send(add) { it.setArtistFollowed(id, true) }
        send(Recorded.read("favorite-artist-remove")) { it.setArtistFollowed(id, false) }
        assertEquals(listOf(LibraryList.Artists, LibraryList.Artists), changed)
    }

    @Test fun aPlaylistOfSomeoneElseIsSavedByItsUuidAndRemoved() {
        val add = Recorded.read("favorite-playlist-add")
        val id = add.field("uuids")
        send(add) { it.setPlaylistFavorite(id, true) }
        send(Recorded.read("favorite-playlist-remove")) { it.setPlaylistFavorite(id, false) }
        assertEquals(listOf(LibraryList.Playlists, LibraryList.Playlists), changed)
    }

    // --- folders

    @Test fun aFolderIsMadeAtTheTopLevelAndTheAnswerNamesItsIdentifier() {
        val recorded = Recorded.read("folder-create")
        val replay = replay(recorded)
        val release = runBlocking { replay.client.createFolder(recorded.parameter("name")) }
        replay.assertSent(recorded)
        assertEquals(folder, release.id)
        assertEquals(ReleaseType.FOLDER, release.type)
        assertTrue(release.title.startsWith("Example name"))
        assertEquals("0", release.subtitle)
        assertEquals("root", recorded.parameter("folderId"))
        assertTrue("A folder is no list of the library", changed.isEmpty())
    }

    @Test fun aPlaylistIsMovedIntoAFolderAndBackToTheTopLevel() {
        val into = Recorded.read("folder-move-in")
        val back = Recorded.read("folder-move-out")
        send(into, "folder" to folder, "playlist" to playlist) { it.moveToFolder(playlist, folder) }
        send(back, "playlist" to playlist) { it.moveToFolder(playlist, TidalClient.ROOT_FOLDER) }
        assertEquals(204, into.status)
        assertEquals(204, back.status)
    }

    @Test fun aFolderIsRenamedAndRemovedByItsResourceName() {
        val rename = Recorded.read("folder-rename")
        send(rename, "folder" to folder) { it.renameFolder(folder, rename.parameter("name")) }
        send(Recorded.read("folder-remove"), "folder" to folder) { it.removeFolder(folder) }
    }
}
