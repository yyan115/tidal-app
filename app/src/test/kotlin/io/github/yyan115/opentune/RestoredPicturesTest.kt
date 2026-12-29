package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import coil3.SingletonImageLoader
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.BackupManager
import io.github.yyan115.opentune.playback.BrowseTree
import io.github.yyan115.opentune.playback.trackMetadata
import io.github.yyan115.opentune.playback.widgetPicture
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A backup can name any address for a cover. No such server is asked. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class RestoredPicturesTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    /** A login, without which the app keeps no list of TIDAL for a car. */
    private val sessions = object : SessionStore {
        override fun read() = Session("token", "r", Long.MAX_VALUE, "42", "US")
        override fun write(session: Session) = Unit
        override fun clear() = Unit
    }
    private val refused = "A picture of another server"

    /** The servers that anything of the app asked the way to, other than the phone itself. */
    private val asked = CopyOnWriteArrayList<String>()

    @get:Rule val phone = OnlyThisPhone { host, _ -> asked += host }

    private val foreign = listOf(
        "https://pictures.example.invalid/cover.jpg",
        "https://resources.tidal.com.example.invalid/cover.jpg",
        "https://resources.tidal.com@example.invalid/cover.jpg",
        "http://pictures.example.invalid/cover.jpg"
    )

    @Before fun signIn() {
        app.replaceTidal(TidalClient({ ClientIdentity("", "") }, sessions, app.http))
    }

    @After fun signOut() {
        app.replaceTidal(null)
    }

    /** The song of a backup that names [cover], restored into a library that does not have it. */
    private fun restored(cover: String): Track {
        app.library.playlists().forEach { app.library.deletePlaylist(it.id) }
        app.library.writableDatabase.delete("tracks", null, null)
        val song = JSONObject().put("id", "7").put("title", "Title").put("artist", "Artist")
            .put("artwork", cover)
        val text = JSONObject().put("format", "opentune-backup").put("version", 1).put(
            "playlists",
            JSONArray().put(JSONObject().put("title", "Mix").put("tracks", JSONArray().put(song)))
        ).toString()
        val _ = BackupManager(app).restore { text.byteInputStream() }
        return app.library.get("7")!!.also { assertEquals(cover, it.artwork) }
    }

    private fun loading(address: String?) = runBlocking {
        SingletonImageLoader.get(app).execute(ImageRequest.Builder(app).data(address).build())
    }

    // Fixes: Covers loaded from other servers after restoring a backup
    @Test fun theCoverOfARestoredSongIsNotAskedForAtAnotherServer() {
        val result = loading(restored(foreign.first()).artwork)
        assertEquals(refused, (result as ErrorResult).throwable.message)
    }

    /**
     * The pictures of the albums as a car gets them, for a list that names [picture]. The list is
     * the one that the app keeps of TIDAL, the only folders of a car that have a picture.
     */
    private fun picturesInTheCar(picture: String) = runBlocking {
        val albums = listOf(Release("7", "Album", "Artist", picture))
        app.library.cache(app.tidal.accountId, "albums", JsonCodec.encodeReleases(albums))
        BrowseTree(app).children(BrowseTree.ALBUMS).map { it.mediaMetadata.artworkUri }
    }

    // Fixes the kind (table): Covers loaded from other servers after restoring a backup
    @Test fun noWayToACoverAsksAnotherServer() {
        assertTrue("The app asks the test for its ways", phone.holds(app.http.proxySelector))
        for (address in foreign) {
            val song = restored(address)
            val failure = (loading(song.artwork) as ErrorResult).throwable
            assertEquals("The screens: $address", refused, failure.message)
            val item = trackMetadata(song).build()
            assertNull("The controllers: $address", item.mediaMetadata.artworkUri)
            val cover = runBlocking { app.exporter.cover(song) }
            assertNull("The export of a song: $address", cover)
            assertNull("The widget: $address", app.widgetPicture(address))
            assertEquals("The folders of a car: $address", listOf(null), picturesInTheCar(address))
        }
        val ofTidal = "https://resources.tidal.com/images/aaaa/640x640.jpg"
        assertEquals(listOf(Uri.parse(ofTidal)), picturesInTheCar(ofTidal))
        assertEquals("No other server is asked", emptyList<String>(), asked.toList())
    }
}
