package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.AppHttp
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/** The fake TIDAL answers as a test tells it to, and as before when a test tells it nothing. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class FakeTidalTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val tidal = FakeTidal()

    /** The answer of the fake to a request for [path], as the app would send it. */
    private fun ask(path: String): ByteArray {
        val address = tidal.audioAddress.removeSuffix("audio/") + path
        val request = Request.Builder().url(address).build()
        return OkHttpClient().newCall(request).execute().use { it.body.bytes() }
    }

    private fun json(path: String) = JSONObject(ask(path).decodeToString())

    private fun send(path: String, request: Request.Builder.() -> Request.Builder) {
        val address = tidal.audioAddress.removeSuffix("audio/") + path
        OkHttpClient().newCall(Request.Builder().url(address).request().build()).execute().close()
    }

    @Test fun theAppWaitsForTheFakeAsLongAsForTidal() {
        assertEquals(AppHttp.READ_TIMEOUT_SECONDS * 1_000, tidal.http.readTimeoutMillis.toLong())
    }

    @Test fun aPlaylistThatTheAppMadeKeepsItsName() {
        send("v1/users/${tidal.userId}/playlists") {
            post(FormBody.Builder().add("title", "Morning drive").build())
        }
        val items = json("v1/users/${tidal.userId}/playlistsAndFavoritePlaylists")
            .getJSONArray("items")
        val title = items.getJSONObject(0).getJSONObject("playlist").getString("title")
        assertEquals("Morning drive", title)
    }

    @Test fun aSongThatIsRemovedFromAPlaylistLeavesItAndTheOthersStay() {
        tidal.playlists += "list-1"
        tidal.playlistItems["list-1"] = CopyOnWriteArrayList(listOf(1, 2, 3))
        send("v1/playlists/list-1/items/1") { delete() }
        val songs = json("v1/playlists/list-1/items").getJSONArray("items")
        val ids =
            List(songs.length()) { songs.getJSONObject(it).getJSONObject("item").getInt("id") }
        assertEquals(listOf(1, 3), ids)
        assertEquals(listOf("list-1"), tidal.playlists.toList())
    }

    @Test fun eachSongHasAStreamOfItsOwnAndItsBytesAreCounted() {
        tidal.audio["seg1.m4s"] = ByteArray(1_000)
        tidal.manifestFor = { id -> if (id == "7") "The stream of song 7" else null }
        val answer = ask("v1/tracks/7/playbackinfopostpaywall")
        val manifest = JSONObject(answer.decodeToString()).getString("manifest")
        assertEquals("The stream of song 7", Base64.getDecoder().decode(manifest).decodeToString())
        assertEquals(1_000, ask("audio/7/seg1.m4s").size)
        assertEquals(1_000, ask("audio/8/seg1.m4s").size)
        assertEquals("", ask("v1/tracks/8/playbackinfopostpaywall").decodeToString())
        assertEquals(answer.size + 1_000L, tidal.served["7"])
        tidal.manifest = "One stream for every song"
        val shared = json("v1/tracks/8/playbackinfopostpaywall").getString("manifest")
        assertEquals(
            "One stream for every song",
            Base64.getDecoder().decode(shared).decodeToString()
        )
    }

    /**
     * The app keeps the files of a stream under their address after the test is over, and Android
     * can give the port of an earlier fake to a later one.
     */
    @Test fun theStreamsOfEachFakeHaveAPlaceOfTheirOwn() {
        val later = FakeTidal()
        var place: String? = null
        val look = object : Statement() {
            override fun evaluate() {
                place = Uri.parse(later.audioAddress).path
            }
        }
        val here = Uri.parse(tidal.audioAddress).path
        later.apply(look, Description.EMPTY).evaluate()
        assertNotEquals("The place of the streams without the port", here, place)
    }

    @Test fun anAnswerOfTheTestComesFirstAndEveryTextIsChangedButNoSound() {
        tidal.found += 5
        val before = json("v1/search")
        assertTrue("$before", before.has("tracks"))
        tidal.more = { path -> if (path == "search") "{\"title\":\"Mine\"}" else null }
        assertEquals("Mine", json("v1/search").getString("title"))
        tidal.audio["cover.jpg"] = "Mine".encodeToByteArray()
        tidal.rewrite = { it.replace("Mine", "Changed").replace("\"US\"", "\"NO\"") }
        assertEquals("Changed", json("v1/search").getString("title"))
        assertEquals("NO", json("v1/sessions").getString("countryCode"))
        assertEquals("Mine", ask("audio/cover.jpg").decodeToString())
    }

    @Test fun onlyAPlaylistOfTheAccountNamesTheListenerAsItsCreator() {
        tidal.playlists += listOf("mine", "other")
        tidal.owned += "mine"
        val items = json("v1/users/${tidal.userId}/playlistsAndFavoritePlaylists")
            .getJSONArray("items")
        val creators = List(items.length()) {
            val playlist = items.getJSONObject(it).getJSONObject("playlist")
            playlist.getString("uuid") to playlist.optJSONObject("creator")?.optString("id")
        }.toMap()
        assertEquals(tidal.userId, creators["mine"])
        assertTrue("$creators", creators.getValue("other") != tidal.userId)
    }
}
