package io.github.yyan115.opentune

import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.AppHttp
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * A fake TIDAL on the device, with a library that the test can change. The app talks to it through
 * the real client, so the view model of the app runs its real code: the first load, the look for
 * changes, the hearts and the way back from a failure. The tests of a library with a real account
 * cannot run in the CI, and this is the part of the app that they were the only ones to run.
 *
 * It keeps saved tracks, albums, followed artists and playlists as lists of numbers, newest first,
 * and it answers the lists page by page as TIDAL does.
 */
class FakeTidal(private val signedIn: Boolean = true) : TestRule {
    private val server = promptServer()
    val tracks = CopyOnWriteArrayList<Int>()
    val albums = CopyOnWriteArrayList<Int>()
    val artists = CopyOnWriteArrayList<Int>()
    val playlists = CopyOnWriteArrayList<String>()

    /**
     * Every request that arrived, as `METHOD path?query`. [logs] says which ones a test of many
     * requests keeps.
     */
    val log = CopyOnWriteArrayList<String>()

    @Volatile var logs: (path: String) -> Boolean = { true }

    /**
     * The bodies of the requests that carry a form, in the order of arrival, as `path` to form
     * text.
     */
    val forms = CopyOnWriteArrayList<Pair<String, String>>()

    // The answers for radio, mixes and top tracks, and the tracks among them that TIDAL marks as
    // AI-generated.

    /** The songs of every album. */
    val albumTracks = CopyOnWriteArrayList<Int>()
    val radio = CopyOnWriteArrayList<Int>()

    /** The songs that a search finds, whatever its text. */
    val found = CopyOnWriteArrayList<Int>()
    val marked = CopyOnWriteArrayList<Int>()

    /**
     * Playlist folders: the folder ids with their names, and the folder that holds each playlist. A
     * playlist without an entry is at the top level.
     */
    val folders = java.util.concurrent.ConcurrentHashMap<String, String>()
    val folderOf = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * What the next token request answers: null for a good answer, or the OAuth error code such as
     * invalid_grant.
     */
    @Volatile var tokenError: String? = null

    /**
     * A status for the next requests of a path, such as 503. A path that holds the text is refused.
     */
    @Volatile var refuse: Pair<String, Int>? = null

    /** How long a request of a path that holds the text waits for its answer, in milliseconds. */
    @Volatile var slow: Pair<String, Long>? = null

    /**
     * The requests of a path that holds the text wait until this is null, so that a test decides
     * the moment and not a time. None waits longer than a minute, and the app gives up after the 45
     * seconds that it waits for TIDAL.
     */
    @Volatile var hold: String? = null

    /** The app reads an answer of the fake with the limits that it reads one of TIDAL with. */
    val http: OkHttpClient = AppHttp.builder().build()

    // The test has ended, and no request waits any longer.
    @Volatile private var ended = false

    /** The titles of the playlists that the app made. */
    private val titles = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** The requests that wait for their answer now. */
    val waiting = java.util.concurrent.atomic.AtomicInteger()

    /**
     * The DASH manifest that answers the request for the stream of a track, and the files of the
     * stream, which are served under [audioAddress].
     */
    @Volatile var manifest: String? = null

    /**
     * The manifest for a track by its id, for tests whose songs have streams of their own. It
     * answers when [manifest] is null. The files of such a stream are served from a folder named
     * by the id, with the content of the file of the same name in [audio].
     */
    @Volatile var manifestFor: ((String) -> String?)? = null

    private fun manifestOf(path: String) =
        manifest ?: manifestFor?.invoke(path.substringAfter("tracks/").substringBefore('/'))

    /** The address of the stream of every music video. */
    @Volatile var video: String? = null

    /** What the answer for a stream says: FULL, or PREVIEW for a clip of 30 seconds. */
    @Volatile var presentation = "FULL"
    val audio = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()

    /**
     * The files of the stream whose answers break off in the middle, with the number of answers
     * that break off.
     */
    val breaks = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /**
     * The folder of everything that this fake serves for a stream. The app keeps the files of a
     * stream under their address, also when the test is over, and Android can give a later fake the
     * same port. With one name for all of them it would play the song of an earlier test.
     */
    private val streams = "/${UUID.randomUUID()}"
    val audioAddress get() = server.url("$streams/audio/").toString()

    /**
     * The answers for pages, such as pages/for_you, and for the rows of pages, by path and offset.
     * A path without an answer is not found.
     */
    @Volatile var pages: (path: String, offset: Int) -> String? = { _, _ -> null }

    /** The account whose lists the fake holds. A test of two accounts changes it with the lists. */
    @Volatile var userId = "9"

    /**
     * Answers of a test for requests that the fake does not know, such as a search, by path. They
     * come before the answers of the fake, and null leaves the request to it.
     */
    @Volatile var more: (path: String) -> String? = { null }

    /** Changes the text of every answer that is no file of a stream, such as all covers in it. */
    @Volatile var rewrite: ((String) -> String)? = null

    /** The playlists that belong to the account, which the listener may change. */
    val owned = CopyOnWriteArrayList<String>()

    // Every item is a copy of an item of a real answer of the service, with its own id and title.
    // So the app reads the fields that TIDAL really sends, and a field that the app needs but the
    // fake lacks cannot hide. The real answers are in the fixtures of the core module, and
    // LiveContractTest keeps them true.
    private object Real {
        private fun asset(name: String) = JSONObject(
            InstrumentationRegistry.getInstrumentation().context.assets.open(
                "live/$name"
            ).bufferedReader().use { it.readText() }
        )
        val track: JSONObject by lazy {
            asset("favorites.json").getJSONArray("items").getJSONObject(0).getJSONObject("item")
        }
        val album: JSONObject by lazy {
            asset("search.json").getJSONObject("albums").getJSONArray("items").getJSONObject(0)
        }
        val artist: JSONObject by lazy {
            asset("search.json").getJSONObject("artists").getJSONArray("items").getJSONObject(0)
        }
        val playlist: JSONObject by lazy {
            asset("search.json").getJSONObject("playlists").getJSONArray("items").getJSONObject(0)
        }
        fun copy(value: JSONObject) = JSONObject(value.toString())
    }

    private fun videoStream(address: String): String {
        val manifest = JSONObject().put("urls", JSONArray().put(address)).toString()
        return JSONObject().put("assetPresentation", "FULL").put(
            "manifest",
            java.util.Base64.getEncoder().encodeToString(manifest.toByteArray())
        ).toString()
    }

    private fun track(id: Int) = Real.copy(Real.track).put("id", id).put("title", "Song $id").put(
        "ai",
        id in marked
    )
    private fun album(id: Int) = Real.copy(Real.album).put("id", id).put("title", "Album $id")
    private fun artist(id: Int) = Real.copy(Real.artist).put("id", id).put("name", "Artist $id")
    private fun playlistBody(id: String) = Real.copy(Real.playlist).put(
        "uuid",
        id
    ).put(
        "title",
        titles[id] ?: "Playlist $id"
    ).put("lastUpdated", "2026-01-01T00:00:00.000+0000").apply {
        if (id in owned) put("creator", JSONObject().put("id", userId))
    }
    private fun playlist(id: String) =
        JSONObject().put("type", "USER").put("playlist", playlistBody(id))

    /** The track ids that a playlist holds, in the order that they were added. */
    val playlistItems = java.util.concurrent.ConcurrentHashMap<String, CopyOnWriteArrayList<Int>>()
    private fun itemsOf(id: String) = playlistItems.getOrPut(id) { CopyOnWriteArrayList() }

    private fun folderEntry(id: String) =
        JSONObject().put("itemType", "FOLDER").put("name", folders[id]).put("trn", "trn:folder:$id")
            .put(
                "data",
                JSONObject().put("id", id).put(
                    "totalNumberOfItems",
                    playlists.count { folderOf[it] == id }
                )
            )

    private fun page(
        request: RecordedRequest,
        total: Int,
        item: (Int) -> JSONObject
    ): MockResponse {
        val url = request.requestUrl!!
        val limit = url.queryParameter("limit")?.toInt() ?: 50
        val offset = url.queryParameter("offset")?.toInt() ?: 0
        val items = JSONArray()
        for (position in offset until minOf(total, offset + limit)) items.put(item(position))
        return MockResponse().setBody(
            JSONObject().put("items", items).put("totalNumberOfItems", total).toString()
        )
    }

    /**
     * The bytes of the answers for each song, by its id: its stream and the files of the stream.
     * The answers of every other request are under an empty id.
     */
    val served = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val songOfPath = Regex("/(?:tracks|audio)/([^/]+)/")

    private val dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse =
            answer(request).also { response ->
                val song = songOfPath.find(request.requestUrl!!.encodedPath)?.groupValues?.get(1)
                served.merge(song.orEmpty(), response.getBody()?.size ?: 0, Long::plus)
            }

        private fun answer(request: RecordedRequest): MockResponse {
            val url = request.requestUrl!!
            val place = url.encodedPath.removePrefix(streams)
            val path = place.removePrefix("/v1/").removePrefix("/v2/")
            // The server keeps every request until somebody takes it. A test of thousands of songs
            // would fill the memory of the app with them.
            server.takeRequest(0, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (logs(path)) log += "${request.method} $path" + (url.query?.let { "?$it" } ?: "")
            holdBack(path)
            refuse?.let { (part, status) ->
                if (path.contains(part)) return MockResponse().setResponseCode(status)
            }
            val base = "users/$userId/"
            if (request.method != "GET") forms += path to request.body.peek().readUtf8()
            if (place.startsWith("/audio/")) return audioFile(place.removePrefix("/audio/"))
            if (request.method == "GET" && path.startsWith("pages/")) {
                pages(path, url.queryParameter("offset")?.toIntOrNull() ?: 0)?.let {
                    return MockResponse().setBody(it)
                }
            }
            if (path.matches(Regex("videos/[^/]+/playbackinfopostpaywall"))) {
                video?.let { return MockResponse().setBody(videoStream(it)) }
            }
            if (request.method == "GET") more(path)?.let { return MockResponse().setBody(it) }
            return when {
                request.method == "GET" &&
                    path.matches(Regex("tracks/[^/]+/playbackinfopostpaywall")) &&
                    manifestOf(path) != null -> MockResponse().setBody(
                    JSONObject()
                        .put("assetPresentation", presentation).put(
                            "audioQuality",
                            "LOSSLESS"
                        ).put("bitDepth", 24).put("sampleRate", 96_000)
                        .put("manifestMimeType", "application/dash+xml").put(
                            "manifest",
                            java.util.Base64.getEncoder()
                                .encodeToString(manifestOf(path)!!.toByteArray())
                        ).toString()
                )

                request.method == "POST" && url.encodedPath == "/oauth/token" ->
                    tokenError?.let { code ->
                        MockResponse().setResponseCode(400)
                            .setBody(JSONObject().put("error", code).toString())
                    } ?: MockResponse().setBody(
                        JSONObject().put("access_token", "fresh-access")
                            .put("refresh_token", "fresh-refresh")
                            .put("expires_in", 86_400).toString()
                    )

                request.method == "GET" && path.matches(
                    Regex("tracks/[0-9]+")
                ) -> MockResponse().setBody(track(path.substringAfter('/').toInt()).toString())

                request.method == "GET" && path.matches(
                    Regex("albums/[0-9]+/tracks")
                ) -> page(request, albumTracks.size) { track(albumTracks[it]) }

                request.method == "GET" && path.matches(
                    Regex("albums/[0-9]+")
                ) -> MockResponse().setBody(album(path.substringAfter('/').toInt()).toString())

                request.method == "GET" && path.matches(
                    Regex("artists/[0-9]+")
                ) -> MockResponse().setBody(artist(path.substringAfter('/').toInt()).toString())

                request.method == "GET" && path == "sessions" -> MockResponse().setBody(
                    JSONObject().put("userId", userId.toInt()).put("countryCode", "US").toString()
                )

                request.method == "GET" && (
                    path.matches(Regex("(tracks|artists)/[^/]+/radio")) ||
                        path.matches(Regex("mixes/[^/]+/items")) ||
                        path.matches(Regex("artists/[^/]+/toptracks"))
                    ) ->
                    page(request, radio.size) { JSONObject().put("item", track(radio[it])) }

                request.method == "GET" && path == "search" -> MockResponse().setBody(
                    JSONObject().put(
                        "tracks",
                        JSONObject().put("items", JSONArray(found.map(::track)))
                    ).toString()
                )

                request.method == "GET" && path.matches(Regex("playlists/[^/]+")) ->
                    MockResponse().addHeader("ETag", "\"1\"").setBody(
                        JSONObject().put(
                            "uuid",
                            path.substringAfter('/')
                        ).put("numberOfTracks", itemsOf(path.substringAfter('/')).size).toString()
                    )

                request.method == "GET" && path.matches(
                    Regex("playlists/[^/]+/items")
                ) -> itemsOf(path.substringAfter("playlists/").substringBefore('/')).let { songs ->
                    page(request, songs.size) {
                        JSONObject().put("item", track(songs[it])).put("type", "track")
                    }
                }

                request.method == "POST" && path.matches(Regex("playlists/[^/]+/items")) -> {
                    val body = request.body.peek().readUtf8()
                    val ids = body.substringAfter("trackIds=").substringBefore("&").let {
                        java.net.URLDecoder.decode(it, "UTF-8")
                    }.split(',').map(String::toInt)
                    itemsOf(path.substringAfter("playlists/").substringBefore('/')).addAll(ids)
                    MockResponse().addHeader("ETag", "\"2\"").setBody("{}")
                }

                request.method == "PUT" &&
                    path == "my-collection/playlists/folders/create-folder" -> {
                    val id = "f${folders.size + 1}"
                    folders[id] = url.queryParameter("name").orEmpty()
                    MockResponse().setBody(folderEntry(id).toString())
                }

                request.method == "PUT" && path == "my-collection/playlists/folders/rename" -> {
                    folders[url.queryParameter("trn")!!.substringAfterLast(':')] =
                        url.queryParameter("name").orEmpty()
                    MockResponse().setBody("{}")
                }

                request.method == "PUT" && path == "my-collection/playlists/folders/move" -> {
                    folderOf[url.queryParameter("trns")!!.substringAfterLast(':')] =
                        url.queryParameter("folderId").orEmpty()
                    MockResponse().setBody("{}")
                }

                request.method == "PUT" && path == "my-collection/playlists/folders/remove" -> {
                    folders.remove(url.queryParameter("trns")!!.substringAfterLast(':'))
                    MockResponse().setBody("{}")
                }

                request.method == "GET" && path == base + "favorites/tracks" -> page(
                    request,
                    tracks.size
                ) {
                    JSONObject().put(
                        "created",
                        "2026-01-01T00:00:00"
                    ).put("item", track(tracks[it]))
                }

                request.method == "POST" && path == base + "favorites/tracks" -> {
                    val id = request.body.readUtf8().substringAfter(
                        "trackIds="
                    ).substringBefore("&").toInt()
                    if (id !in tracks) tracks.add(0, id)
                    MockResponse().setBody("{}")
                }

                request.method == "DELETE" && path.startsWith(base + "favorites/tracks/") -> {
                    tracks.remove(path.substringAfterLast('/').toInt())
                    MockResponse().setBody("{}")
                }

                request.method == "POST" && path == base + "favorites/albums" -> {
                    add(albums, request.body.readUtf8(), "albumIds")
                    MockResponse().setBody("{}")
                }

                request.method == "DELETE" && path.startsWith(base + "favorites/albums/") -> {
                    albums.remove(path.substringAfterLast('/').toInt())
                    MockResponse().setBody("{}")
                }

                request.method == "POST" && path == base + "favorites/artists" -> {
                    add(artists, request.body.readUtf8(), "artistIds")
                    MockResponse().setBody("{}")
                }

                request.method == "DELETE" && path.startsWith(base + "favorites/artists/") -> {
                    artists.remove(path.substringAfterLast('/').toInt())
                    MockResponse().setBody("{}")
                }

                request.method == "POST" && path == base + "favorites/playlists" -> {
                    val id = java.net.URLDecoder.decode(
                        request.body.readUtf8().substringAfter("uuids=").substringBefore("&"),
                        "UTF-8"
                    )
                    if (id !in playlists) playlists.add(0, id)
                    MockResponse().setBody("{}")
                }

                request.method == "DELETE" && path.startsWith(base + "favorites/playlists/") -> {
                    playlists.remove(path.substringAfterLast('/'))
                    MockResponse().setBody("{}")
                }

                request.method == "POST" && path == base + "playlists" -> {
                    val id = "made-${playlists.size + 1}"
                    val form = request.body.readUtf8()
                    val title = java.net.URLDecoder.decode(
                        form.substringAfter("title=").substringBefore("&"),
                        "UTF-8"
                    )
                    titles[id] = title
                    playlists.add(0, id)
                    MockResponse().setBody(
                        JSONObject().put("uuid", id).put("title", title).toString()
                    )
                }

                // The song in the given place leaves the playlist.
                request.method == "DELETE" &&
                    path.matches(Regex("playlists/[^/]+/items/\\d+")) -> {
                    val playlist = path.substringAfter("playlists/").substringBefore('/')
                    itemsOf(playlist).removeAt(path.substringAfterLast('/').toInt())
                    MockResponse().addHeader("ETag", "\"2\"").setBody("{}")
                }

                request.method == "DELETE" && path.startsWith("playlists/") -> {
                    playlists.remove(path.substringAfter("playlists/").substringBefore('/'))
                    MockResponse().setBody("{}")
                }

                request.method == "GET" && path == base + "favorites/albums" -> page(
                    request,
                    albums.size
                ) { JSONObject().put("item", album(albums[it])) }

                request.method == "GET" && path == base + "favorites/artists" -> page(
                    request,
                    artists.size
                ) { JSONObject().put("item", artist(artists[it])) }

                request.method == "GET" && path == base + "playlistsAndFavoritePlaylists" -> page(
                    request,
                    playlists.size
                ) { playlist(playlists[it]) }

                request.method == "GET" && path == "my-collection/playlists/folders" -> {
                    val parent = url.queryParameter("folderId") ?: "root"
                    val entries = JSONArray()
                    if (parent == "root") {
                        folders.keys.sorted().forEach { entries.put(folderEntry(it)) }
                    }
                    playlists.filter { (folderOf[it] ?: "root") == parent }.forEach {
                        entries.put(
                            JSONObject().put(
                                "itemType",
                                "PLAYLIST"
                            ).put("data", playlist(it).getJSONObject("playlist"))
                        )
                    }
                    MockResponse().setBody(JSONObject().put("items", entries).toString())
                }

                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    /** The answers of [dispatcher], with the change of [rewrite]. */
    private val changing = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val answer = dispatcher.dispatch(request)
            val change = rewrite ?: return answer
            if (request.path.orEmpty().startsWith("$streams/audio/")) return answer
            val text = answer.getBody()?.readUtf8() ?: return answer
            return answer.setBody(change(text))
        }
    }

    // The request waits as [slow] and [hold] say, and a slow one no longer than the test runs.
    private fun holdBack(path: String) {
        slow?.let { (part, wait) -> if (path.contains(part)) waitWhile(wait) { !ended } }
        hold?.let { part -> if (path.contains(part)) waitWhile(60_000) { hold == part } }
    }

    private fun waitWhile(millis: Long, holds: () -> Boolean) {
        waiting.incrementAndGet()
        val end = System.currentTimeMillis() + millis
        while (holds() && System.currentTimeMillis() < end) Thread.sleep(10)
        waiting.decrementAndGet()
    }

    private fun audioFile(name: String): MockResponse {
        val bytes = audio[name] ?: audio[name.substringAfterLast('/')]
            ?: return MockResponse().setResponseCode(404)
        val response = MockResponse().setBody(okio.Buffer().write(bytes))
        val left = breaks[name] ?: 0
        if (left > 0) {
            breaks[name] = left - 1
            response.setSocketPolicy(
                okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY
            )
        }
        return response
    }

    private fun add(list: MutableList<Int>, form: String, field: String) {
        val id = form.substringAfter("$field=").substringBefore("&").toInt()
        if (id !in list) list.add(0, id)
    }

    /**
     * The requests that the library asked for since [mark] of the log, without the answers of one
     * item that look for changes.
     */
    fun since(mark: Int) = log.drop(mark)

    private val probe = Regex("[?&]limit=1(&|$)")

    /**
     * The requests among [requests] that load a list of the library page by page. A look for
     * changes asks for one item and is not one of them.
     */
    fun fullLoads(requests: List<String>) = requests.filter {
        it.startsWith("GET users/$userId/") && !probe.containsMatchIn(it) &&
            it.contains("/favorites/")
    }

    /**
     * Puts the fake in place for the app while the test runs and puts the client of the app back
     * after it.
     */
    override fun apply(base: Statement, description: Description) = object : Statement() {
        override fun evaluate() {
            val app = InstrumentationRegistry.getInstrumentation()
                .targetContext.applicationContext as OpenTuneApp
            server.dispatcher = changing
            server.start()
            val store = object : SessionStore {
                @Volatile var session: Session? = if (signedIn) {
                    Session(
                        "access",
                        "refresh",
                        System.currentTimeMillis() + 24 * 3_600_000,
                        userId,
                        "US"
                    )
                } else {
                    null
                }
                override fun read() = session
                override fun write(session: Session) {
                    this.session = session
                }
                override fun clear() {
                    session = null
                }
            }
            val client = TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                store,
                http,
                apiBase = server.url("/v1/").toString(),
                authBase = server.url("/oauth/").toString(),
                apiBaseV2 = server.url("/v2/").toString()
            )
            app.replaceTidal(client)
            try {
                base.evaluate()
            } finally {
                app.replaceTidal(null)
                // The server does not stop while a request waits, and that failure would stand in
                // the place of the failure of the test.
                ended = true
                hold = null
                server.shutdown()
            }
        }
    }
}
