package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.promptServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What a car and a voice request on the phone offer in offline mode: only songs that are on the
 * device, and the downloaded songs of a playlist and an album of TIDAL.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class CarInOfflineModeTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private val tidal = promptServer()
    private val account = "9"

    /** A song of TIDAL on the device, and one that is not. */
    private val downloaded by lazy {
        stage.songs(1).single().copy(id = "101", title = "Song downloaded", albumId = "7")
    }
    private val streamed = Track("102", "Song streamed", "Artist", "Album", albumId = "7")

    @Before fun keepTheLists() {
        stage.app.replaceTidal(
            TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                object : SessionStore {
                    override fun read() = Session("a", "r", Long.MAX_VALUE, account, "IN")
                    override fun write(session: Session) = Unit
                    override fun clear() = Unit
                },
                stage.app.http,
                apiBase = tidal.url("/v1/").toString()
            )
        )
        val library = stage.app.library
        val songs = listOf(downloaded, streamed)
        songs.forEach {
            library.save(it)
            library.setFavorite(it, true)
            library.played(it)
        }
        val playlist = library.createPlaylist("Evening").id
        songs.forEach { library.addToPlaylist(playlist, it) }
        listOf("release:${ReleaseType.PLAYLIST}:p1", "release:${ReleaseType.ALBUM}:7").forEach {
            library.cache(account, it, JsonCodec.encodeTracks(songs))
        }
        local = playlist
        stage.app.settings.update { it.copy(offline = true) }
    }

    private lateinit var local: String

    @After fun goOnline() {
        stage.app.settings.update { it.copy(offline = false) }
        stage.app.replaceTidal(null)
        tidal.shutdown()
    }

    private fun MediaBrowser.titles(list: String): List<String> {
        val answer = getChildren(list, 0, 100, null)
        stage.until("the list $list") { answer.isDone }
        return checkNotNull(answer.get().value).map { it.mediaMetadata.title.toString() }
    }

    private val lists get() = listOf("favorites", "recent", "lp:$local", "playlist:p1", "album:7")

    // Fixes: Songs that are not downloaded offered to a car and a voice search in offline mode
    @Test fun aCarListsOnlyTheSongsOnTheDevice() {
        val car = stage.browser()
        assertEquals(listOf(downloaded.title), car.titles("favorites"))
    }

    // Fixes: Downloaded playlists shown as empty in a car in offline mode
    @Test fun aDownloadedPlaylistOfTidalIsListed() {
        assertEquals(listOf(downloaded.title), stage.browser().titles("playlist:p1"))
    }

    // Fixes the kind (table): Songs that are not downloaded offered to a car and a voice search in offline mode
    // Fixes the kind (table): Downloaded playlists shown as empty in a car in offline mode
    @Test fun everyListAndSearchHoldsOnlyTheSongsOnTheDevice() {
        val car = stage.browser()
        for (list in lists) {
            assertEquals(list, listOf(downloaded.title), car.titles(list))
        }
        val searched = car.search("Song", null)
        stage.until("the search") { searched.isDone }
        val found = car.getSearchResult("Song", 0, 100, null)
        stage.until("its results") { found.isDone }
        assertEquals(
            "the search of the car",
            listOf(downloaded.title),
            checkNotNull(found.get().value).map { it.mediaMetadata.title.toString() }
        )
        stage.model.playFromSearch("Song")
        stage.until("the voice request on the phone") { stage.player.mediaItemCount > 0 }
        assertEquals("the voice request", listOf(downloaded.id), stage.queue)
    }

    @Test fun withoutOfflineModeTheCarListsEverySong() {
        stage.app.settings.update { it.copy(offline = false) }
        val car = stage.browser()
        for (list in listOf("favorites", "recent", "lp:$local")) {
            assertEquals(list, 2, car.titles(list).size)
        }
    }
}
