package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.robolectric.Shadows.shadowOf

/**
 * A TIDAL that answers without a network with one album or mix page of [total] songs, of which the
 * page itself holds the first [sent]. The answers are copies of a recorded album page. The same
 * songs are the ones of each playlist.
 */
@UnstableApi
class PageStage(total: Int, private val sent: Int = total) {
    /** How many songs the list has, which a test can change before a page is opened. */
    @Volatile var total = total

    val app: OpenTuneApp = ApplicationProvider.getApplicationContext()

    /** Whether the request for the songs behind the first [sent] fails. */
    @Volatile var restFails = false

    /** Holds the answer of the request for the songs behind the first [sent]. */
    @Volatile var restHeld: CountDownLatch? = null

    /** The requests for the songs behind the first [sent] that have arrived. */
    @Volatile var restAsked = 0
        private set

    /** How many requests for the songs behind the first [sent] fail before one is answered. */
    @Volatile var restFailures = 0

    /** How many songs the account has saved, the first ones of the list. */
    @Volatile var hearts = 0

    /** Runs before each answer with the path of its request. A test holds an answer with it. */
    @Volatile var gate: (String) -> Unit = {}

    /** The requests for a page that have arrived. */
    @Volatile var pagesAsked = 0
        private set

    private val recorded = JSONObject(
        checkNotNull(javaClass.classLoader?.getResourceAsStream("fixtures/live/album.json"))
            .bufferedReader().use { it.readText() }
    )

    /** The songs of the page, as the app reads them. */
    fun songs(): List<Track> = (1..total).map {
        Track("${FIRST + it}", "Song $it", "Artist $it", "Album")
    }

    /** [player] is whether the test runs the playback service itself. */
    fun connect(player: Boolean = false) {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        // Without the playback service, the app takes it as a player that is not reachable.
        if (!player) {
            listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
                .forEach { shadowOf(app).declareActionUnbindable(it) }
        }
        val account = object : SessionStore {
            private var session: Session? =
                Session("access", "refresh", System.currentTimeMillis() + 86_400_000, "9", "US")

            override fun read() = session

            override fun write(session: Session) {
                this.session = session
            }

            override fun clear() {
                session = null
            }
        }
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                account,
                answeringClient(::answer),
                apiBase = "https://api.example.test/v1/"
            )
        )
    }

    private fun answer(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val path = request.url.encodedPath.removePrefix("/v1/")
        val offset = request.url.queryParameter("offset")?.toIntOrNull() ?: 0
        val limit = request.url.queryParameter("limit")?.toIntOrNull() ?: total
        val made = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("")
        gate(path)
        val body = when {
            // A playlist of the account that the app makes and fills.
            path == "users/9/playlists" && request.method == "POST" -> playlist()

            path == "playlists/made" -> {
                made.header("ETag", "1")
                playlist()
            }

            path == "playlists/made/items" && request.method == "POST" -> JSONObject()

            path.endsWith("/lyrics") -> JSONObject().put("lyrics", "La la")

            path == "pages/album" -> {
                pagesAsked++
                page("ALBUM")
            }

            path == "pages/mix" -> page("MIX")

            path == "pages/data/rest" -> {
                restAsked++
                restHeld?.await(30, TimeUnit.SECONDS)
                if (restFails || restFailures-- > 0) {
                    return made.code(503).body("".toResponseBody()).build()
                }
                songsFrom(offset, limit)
            }

            path.startsWith("playlists/") && path.endsWith("/tracks") ->
                songsFrom(offset, total - offset)

            path.startsWith("playlists/") && path.endsWith("/items") ->
                songsFrom(offset, total - offset)

            path == "users/9/favorites/tracks" -> saved()

            // The radios, the top tracks, a mix, an album, a search and one song.
            path.endsWith("/radio") || path.endsWith("/toptracks") -> songsFrom(0, total)

            path.startsWith("mixes/") || path.startsWith("albums/") -> songsFrom(0, total)

            path == "search" -> JSONObject().put("tracks", songsFrom(0, total))

            path.startsWith("tracks/") -> songsFrom(0, 1).getJSONArray("items").getJSONObject(0)
                .getJSONObject("item")

            else -> JSONObject().put("items", JSONArray()).put("totalNumberOfItems", 0)
        }
        return made.code(200).body(body.toString().toResponseBody()).build()
    }

    /** The saved songs of the account, each with the day of its heart. */
    private fun saved(): JSONObject {
        val list = songsFrom(0, hearts)
        val items = list.getJSONArray("items")
        for (number in 0 until items.length()) {
            items.getJSONObject(number).put("created", "2025-01-15T12:00:00.000+0000")
        }
        return list.put("totalNumberOfItems", hearts)
    }

    private fun playlist() =
        JSONObject().put("uuid", "made").put("title", "Night drives").put("numberOfTracks", 0)

    private fun module(row: Int) = JSONObject(
        recorded.getJSONArray("rows").getJSONObject(row).getJSONArray("modules")
            .getJSONObject(0).toString()
    )

    private fun page(kind: String): JSONObject {
        val header = if (kind == "ALBUM") {
            module(0)
        } else {
            JSONObject().put("id", "header").put("type", "MIX_HEADER").put("title", "")
                .put(
                    "mix",
                    JSONObject().put("id", "1").put("title", "Night drives").put("subTitle", "")
                )
        }
        val list = module(1)
        if (kind == "MIX") list.put("type", "TRACK_LIST")
        list.getJSONObject("pagedList").put("items", songsFrom(0, sent).getJSONArray("items"))
            .put("totalNumberOfItems", total).put("dataApiPath", "pages/data/rest")
        val rows = listOf(header, list).map {
            JSONObject().put("modules", JSONArray().put(it))
        }
        return JSONObject().put("title", "Page").put("rows", JSONArray(rows))
    }

    private fun songsFrom(offset: Int, count: Int): JSONObject {
        val sample = module(1).getJSONObject("pagedList").getJSONArray("items").getJSONObject(0)
        val items = JSONArray()
        for (number in offset + 1..minOf(offset + count, total)) {
            val entry = JSONObject(sample.toString())
            val artists = JSONArray().put(JSONObject().put("id", 1).put("name", "Artist $number"))
            entry.getJSONObject("item").put("id", FIRST + number).put("title", "Song $number")
                .put("artists", artists)
            items.put(entry)
        }
        return JSONObject().put("items", items).put("totalNumberOfItems", total)
            .put("offset", offset).put("limit", count)
    }

    private companion object {
        const val FIRST = 9_100_000
    }
}
