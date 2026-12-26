package io.github.yyan115.opentune.core

import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The library of the account and the sign-in against answers that the real service sent (see
 * RecordedAnswers.kt). The answers of the account are made up in everything that belongs to it:
 * the user, the country, the playlists, the folders, what it saved, how much it saved and every
 * date. The dates keep their order, and each list has a total of its own.
 */
class RecordedLibraryTest {
    private fun <T> read(name: String, call: suspend (TidalClient) -> T): T {
        val recorded = Recorded.read(name)
        val replay = Replay(recorded)
        val result = runBlocking { call(replay.client) }
        replay.assertSent(recorded)
        return result
    }

    @Test fun theRefreshOfTheSignInGivesATokenThatLivesForTheTimeThatTheAnswerNames() {
        val token = Recorded.read("token-refresh")
        val call = Recorded.read("album-info")
        val old = Session("old", "refresh", 0, RECORDED_USER, RECORDED_COUNTRY)
        val replay = Replay(token, call, session = old)
        val before = System.currentTimeMillis()
        runBlocking { replay.client.release(ReleaseType.ALBUM, "112706876") }
        replay.assertSent(
            token,
            "client_id" to "id",
            "client_secret" to "secret",
            "refresh_token" to "refresh"
        )
        replay.assertSent(call)
        assertEquals("Bearer example-access-token", replay.sent[1].authorization)
        assertEquals("example-access-token", replay.session.accessToken)
        assertEquals(
            "The answer has no new refresh token, so the old one stays",
            "refresh",
            replay.session.refreshToken
        )
        val lifetime = replay.session.expiresAt - before
        assertTrue(lifetime in 14_400_000L..14_410_000L)
    }

    @Test fun theSignInKeepsTheUserAndTheCountryThatTheSessionAnswerNames() {
        val token = Recorded.read("token-refresh")
        val profile = Recorded.read("session")
        val replay = Replay(token, profile, session = Session("", "", 0))
        val login = replay.client.beginPkce()
        val redirect = "tidal://login/auth?code=abc&state=" + login.state
        runBlocking { replay.client.completePkce(login, redirect) }
        assertEquals("POST", replay.sent[0].method)
        assertEquals("v1/oauth2/token", replay.sent[0].target)
        replay.skip()
        replay.assertSent(profile)
        assertEquals("Bearer example-access-token", replay.sent[1].authorization)
        assertEquals(RECORDED_USER, replay.session.userId)
        assertEquals(RECORDED_COUNTRY, replay.session.country)
        assertEquals("example-access-token", replay.session.accessToken)
        assertEquals(RECORDED_USER, replay.client.accountId)
    }

    @Test fun theSavedTracksComeNewestFirstWithThePlaceInTheListAndTheTimeTheyWereSaved() {
        val tracks = read("saved-tracks") { it.favorites() }
        assertEquals(2, tracks.size)
        assertEquals("112706877", tracks[0].id)
        assertTrue(tracks.all { it.title.isNotBlank() && it.durationMs > 0 })
        assertEquals(Instant.parse("2020-01-03T00:00:00Z").toEpochMilli(), tracks[0].addedAt)
        assertEquals(Instant.parse("2020-01-01T00:00:00Z").toEpochMilli(), tracks[1].addedAt)
    }

    @Test fun theSavedAlbumsAreAlbumsWithTheirCovers() {
        val albums = read("saved-albums") { it.favoriteAlbums() }
        assertEquals(2, albums.size)
        assertEquals("112706876", albums[0].id)
        assertTrue(albums.all { it.type == ReleaseType.ALBUM && it.artwork != null })
    }

    @Test fun theFollowedArtistsAreArtistsWithTheirPictures() {
        val artists = read("followed-artists") { it.followedArtists() }
        assertEquals(2, artists.size)
        assertTrue(artists.all { it.type == ReleaseType.ARTIST && it.id.isNotBlank() })
        assertTrue(artists.all { it.title.startsWith("Example name") && it.artwork != null })
    }

    @Test fun thePlaylistsOfTheAccountNameTheirOwnerSoThatTheAppKnowsWhichOnesAreEditable() {
        val playlists = read("playlists-of-account") { it.playlists() }
        assertEquals(2, playlists.size)
        assertTrue(playlists.all { it.type == ReleaseType.PLAYLIST && it.id.isNotBlank() })
        assertTrue(playlists.all { it.ownerId == RECORDED_USER })
        assertTrue(playlists.all { it.id.startsWith("00000000-0000-4000-9000-") })
    }

    @Test fun theLookForChangesReadsTheTotalAndTheFirstItemOfEachList() {
        val answers = listOf(
            Recorded.read("saved-tracks-probe"),
            Recorded.read("saved-albums-probe"),
            Recorded.read("followed-artists-probe"),
            Recorded.read("playlists-of-account-probe")
        )
        val replay = Replay(*answers.toTypedArray())
        val probes = runBlocking { replay.client.probeLibrary() }
        answers.forEach { replay.assertSent(it) }
        assertEquals(
            setOf(
                LibraryList.Favorites,
                LibraryList.Albums,
                LibraryList.Artists,
                LibraryList.Playlists
            ),
            probes.keys
        )
        assertEquals(ListProbe(21, "112706877"), probes[LibraryList.Favorites])
        assertEquals(22, probes[LibraryList.Albums]!!.total)
        assertTrue(probes[LibraryList.Albums]!!.first.isNotBlank())
        assertEquals(23, probes[LibraryList.Artists]!!.total)
        val playlist = probes[LibraryList.Playlists]!!
        assertEquals(24, playlist.total)
        assertTrue("A playlist carries the time of its last change", playlist.first.contains("@20"))
    }

    @Test fun theTopLevelOfTheFoldersHoldsFoldersAndPlaylistsInTheOrderOfTheService() {
        val entries = read("folders-root") { it.playlistFolder() }
        assertEquals(listOf(ReleaseType.FOLDER, ReleaseType.PLAYLIST), entries.map { it.type })
        assertTrue(entries.all { it.id.startsWith("00000000-0000-4000-9000-") })
        assertEquals("3", entries[0].subtitle)
        assertTrue(entries[0].title.startsWith("Example name"))
        assertTrue(entries[1].title.startsWith("Example title"))
        assertEquals(RECORDED_USER, entries[1].ownerId)
    }

    @Test fun aFolderHoldsThePlaylistsThatWereMovedIntoIt() {
        val folder = Recorded.read("folder-create").answer().getJSONObject("data").getString("id")
        val recorded = Recorded.read("folders-inside")
        val replay = Replay(recorded)
        val entries = runBlocking { replay.client.playlistFolder(folder) }
        replay.assertSent(recorded, "folder" to folder)
        assertEquals(listOf(ReleaseType.PLAYLIST), entries.map { it.type })
        assertEquals(RECORDED_USER, entries[0].ownerId)
    }

    @Test fun aPlaylistOfTheAccountIsReadWithItsOwnerAndItsETag() {
        val recorded = Recorded.read("playlist-own-info")
        val replay = Replay(recorded)
        val uuid = recorded.answer().getString("uuid")
        val release = runBlocking { replay.client.release(ReleaseType.PLAYLIST, uuid) }
        replay.assertSent(recorded, "playlist" to uuid)
        assertEquals(uuid, release.id)
        assertEquals(RECORDED_USER, release.ownerId)
        assertTrue(recorded.etag!!.isNotBlank())
        assertEquals(ReleaseType.PLAYLIST, release.type)
    }

    @Test fun theTracksOfAPlaylistOfTheAccountAreCompleteTracks() {
        val recorded = Recorded.read("playlist-own-items")
        val uuid = Recorded.read("playlist-own-info").answer().getString("uuid")
        val replay = Replay(recorded)
        val release = Release(uuid, "Playlist", "", type = ReleaseType.PLAYLIST)
        val tracks = runBlocking { replay.client.tracks(release) }
        replay.assertSent(recorded, "playlist" to uuid)
        assertEquals(listOf("112706878", "112706881"), tracks.map { it.id })
        assertTrue(tracks.all { it.durationMs > 0 && it.artistId.isNotBlank() })
        assertNull(tracks.firstOrNull { it.title.isBlank() })
    }
}
