package io.github.yyan115.opentune.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * One entry of a list that lacks its number, or that comes twice, costs that entry alone. The
 * screens key their lists by the number, so a repeat would stop the app.
 */
class TidalBrokenEntriesTest {
    private val server: MockWebServer = promptServer()
    private lateinit var client: TidalClient
    private var answer: (path: String) -> JSONObject = { JSONObject() }

    @Before fun start() {
        server.start()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                MockResponse().setBody(answer(request.requestUrl!!.encodedPath).toString())
        }
        val sessions = object : SessionStore {
            private var session: Session? =
                Session("access", "refresh", System.currentTimeMillis() + 3_600_000, "1", "US")
            override fun read() = session
            override fun write(session: Session) {
                this.session = session
            }
            override fun clear() {
                session = null
            }
        }
        client = TidalClient(
            { ClientIdentity("test-client", "test-secret") },
            sessions,
            apiBase = server.url("/v1/").toString(),
            authBase = server.url("/oauth/").toString(),
            apiBaseV2 = server.url("/v2/").toString()
        )
    }

    @After fun stop() = server.shutdown()

    private fun entry(id: Int?) = JSONObject().put("title", "Entry $id").apply {
        id?.let { put("id", it) }
    }

    private fun list(vararg entries: JSONObject) =
        JSONObject().put("items", JSONArray(entries.toList()))

    /** Three entries of which the middle one has no number. */
    private fun broken() = list(entry(1), entry(null), entry(3))

    // Fixes: Whole list lost when TIDAL sends one song without a number
    // Fixes the kind (table): Whole list lost when TIDAL sends one song without a number
    @Test fun everyListOfSongsKeepsTheSongsThatHaveANumber() = runBlocking {
        answer = { broken() }
        val album = Release("1", "Album", "Artist", null, type = ReleaseType.ALBUM)
        val lists: Map<String, suspend () -> List<Track>> = mapOf(
            "saved songs" to { client.allFavorites() },
            "songs of a release" to { client.allTracks(album) },
            "track radio" to { client.trackRadio("1") },
            "artist radio" to { client.artistRadio("1") },
            "mix" to { client.mixTracks("1") },
            "top songs" to { client.artistTopTracks("1") }
        )
        for ((name, load) in lists) assertEquals(name, listOf("1", "3"), load().map { it.id })
    }

    // Fixes: Whole list lost when TIDAL sends one song without a number
    @Test fun aSearchKeepsWhatHasANumber() = runBlocking {
        answer = {
            JSONObject().put("tracks", broken()).put("albums", broken()).put("artists", broken())
        }
        val found = client.search("song")
        assertEquals(listOf("1", "3"), found.tracks.map { it.id })
        assertEquals(listOf("1", "3"), found.albums.map { it.id })
        assertEquals(listOf("1", "3"), found.artists.map { it.id })
    }

    /** A page that leaves an entry out is still a full page, and the list goes on after it. */
    // Fixes: Whole list lost when TIDAL sends one song without a number
    @Test fun aListWithoutACountGoesOnAfterAnEntryThatIsLeftOut() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val offset = request.requestUrl!!.queryParameter("offset")!!.toInt()
                val ids = if (offset ==
                    0
                ) {
                    (1..PAGE).map { it.takeIf { n -> n != 7 } }
                } else {
                    listOf(101)
                }
                return MockResponse()
                    .setBody(list(*ids.map(::entry).toTypedArray()).toString())
            }
        }
        assertEquals(PAGE, client.allFavorites().size)
    }

    // Fixes: App closing when TIDAL sends an entry twice in a search or the credits
    // Fixes the kind (table): App closing when TIDAL sends an entry twice in a search or the credits
    @Test fun whatTheScreensListByNameOrNumberComesOnce() = runBlocking {
        answer = { path ->
            if (path.endsWith("credits")) {
                fun credit(name: String) = JSONObject().put("type", "Producer")
                    .put("contributors", JSONArray().put(JSONObject().put("name", name)))
                list(credit("One"), credit("Two"), credit("One"))
            } else {
                val twice = list(entry(1), entry(1), entry(2))
                JSONObject().put("albums", twice).put("artists", twice).put("playlists", twice)
                    .put("videos", twice)
            }
        }
        val found = client.search("song")
        val lists = listOf(found.albums, found.artists, found.playlists, found.videos)
        for (releases in lists) assertEquals(listOf("1", "2"), releases.map { it.id })
        val credits = client.credits("track", "1")
        assertEquals(listOf("Producer"), credits.map { it.role })
        assertEquals(listOf("One", "Two"), credits.single().people.map { it.name })
    }

    private companion object {
        const val PAGE = 100
    }
}
