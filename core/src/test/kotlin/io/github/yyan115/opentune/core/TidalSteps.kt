package io.github.yyan115.opentune.core

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient

/** A session in memory, as the app keeps one in its secure store. */
class MemorySession(var value: Session?) : SessionStore {
    override fun read() = value
    override fun write(session: Session) {
        value = session
    }
    override fun clear() {
        value = null
    }
}

/**
 * The table of faults for the client of TIDAL: a row for each request that the client sends. A
 * row is made by `step`, whose first text is the request of the client in the notation of
 * [FaultRoute], and a script test (test_fault_table.py) fails when the client sends a request that
 * no row holds.
 */
object TidalSteps {
    val SESSION = Session("access", "refresh", System.currentTimeMillis() + 3_600_000, "123", "IN")
    private val EXPIRED =
        Session("old", "refresh-old", System.currentTimeMillis() - 1_000, "123", "IN")
    private const val TRACK =
        """{"id":42,"title":"Song","duration":200,"artist":{"id":7,"name":"Artist"},"album":{"id":9,"title":"Album"}}"""
    private const val WRITTEN = """{"status":"ok"}"""
    private const val TOKEN =
        """{"access_token":"fresh-access","refresh_token":"fresh-refresh","expires_in":3600}"""
    private const val ACCOUNT = """{"userId":456,"countryCode":"IN"}"""
    private const val PLAYLIST = """{"uuid":"p-1","title":"Mine","numberOfTracks":1}"""
    private const val ITEM = """{"item":$TRACK,"type":"track"}"""
    private const val FOLDER =
        """{"itemType":"FOLDER","name":"Jazz","trn":"trn:folder:f1","data":{"id":"f1","name":"Jazz","totalNumberOfItems":3,"itemType":"FOLDER"}}"""
    private val album = Release("9", "Album", "Artist")
    private val playlist = Release("p-1", "Mine", "Me", type = ReleaseType.PLAYLIST)

    private fun list(item: String) =
        """{"limit":100,"offset":0,"totalNumberOfItems":1,"items":[$item]}"""

    private fun encoded(text: String) =
        java.util.Base64.getEncoder().encodeToString(text.toByteArray())

    private fun fixture(name: String) =
        TidalSteps::class.java.getResource("/fixtures/$name")!!.readText()

    private val streamAnswer = """{"assetPresentation":"FULL","audioQuality":"LOSSLESS","manifestMimeType":"application/vnd.tidal.bts","manifest":"${
        encoded(
            """{"mimeType":"audio/flac","codecs":"flac","encryptionType":"NONE","urls":["https://audio.example/42.flac"]}"""
        )
    }"}"""
    private val videoAnswer = """{"assetPresentation":"FULL","manifest":"${
        encoded("""{"urls":["https://video.example/master.m3u8"]}""")
    }"}"""

    /** A playlist that the client reads before it changes it, with its version tag. */
    private val versioned = mapOf(
        "GET v1 playlists/{}" to Reply(PLAYLIST, "\"1\""),
        "GET v1 playlists/{}/items" to Reply(list(ITEM))
    )

    /**
     * What a row has beyond the request that names it. [needsBody] is for a change whose answer the
     * client reads. The status of any other change says all, also when its body breaks off.
     */
    private class Variant(
        val request: String? = null,
        val others: Map<String, Reply> = emptyMap(),
        val session: Session? = SESSION,
        val label: String? = null,
        val expect: Map<NetworkFault, Expect> = emptyMap(),
        val covers: Set<NetworkFault> = NetworkFault.entries.toSet(),
        val needsBody: Boolean = false
    )

    private val CUT_MAKES_NO_DIFFERENCE = mapOf(NetworkFault.CUT_IN_BODY to Expect.Unchanged)

    /** Whether the row changes the library. A sign-in and a renewal change the session alone. */
    private fun changesLibrary(aim: String) = !aim.startsWith("GET ") && " auth " !in aim

    /** How often the app is told under [fault] that a change may have been made or not. */
    private fun unconfirmed(fault: NetworkFault?, aim: String, needsBody: Boolean): Int {
        val open = when (fault) {
            NetworkFault.CUT_BEFORE_ANSWER, NetworkFault.NO_ANSWER, NetworkFault.SERVER_ERROR,
            NetworkFault.NOT_JSON -> true

            NetworkFault.CUT_IN_BODY -> needsBody

            else -> false
        }
        return if (open && changesLibrary(aim)) 1 else 0
    }

    private fun step(
        key: String,
        body: String,
        variant: Variant = Variant(),
        call: suspend TidalClient.() -> Any?
    ): FaultRow {
        val aim = variant.request ?: key
        val statusIsEnough = changesLibrary(aim) && !variant.needsBody
        return FaultRow(
            variant.label ?: key,
            aim,
            NetworkFaults.reply(body),
            variant.others,
            if (statusIsEnough) CUT_MAKES_NO_DIFFERENCE else variant.expect,
            NetworkFaults::jsonApi,
            variant.covers
        ) { wire ->
            val store = MemorySession(variant.session)
            val written = CopyOnWriteArrayList<LibraryList>()
            val unsure = AtomicInteger()
            val client = client(wire.server, store, wire.http)
            client.onLibraryWritten = { written += it }
            client.onChangeUnconfirmed = { unsure.incrementAndGet() }
            val outcome = NetworkFaults.attempt { runBlocking { client.call() } }
            val told = unsure.get()
            val due = unconfirmed(wire.fault, aim, variant.needsBody)
            Done(
                outcome,
                left(outcome, store, variant.session, written, wire.fault)
                    ?: "told $told times of a change left open, wanted $due".takeIf { told != due }
            )
        }
    }

    /**
     * What a failed call must not leave: another session, or a change of the library. A page with
     * the status 200 is the answer to a write, so that the write counts, and the page is only not
     * read.
     */
    private fun left(
        outcome: Outcome,
        store: MemorySession,
        before: Session?,
        written: List<LibraryList>,
        fault: NetworkFault?
    ): String? = when {
        outcome !is Outcome.Failed -> null

        store.value != before -> "the failure changed the session"

        written.isNotEmpty() && fault != NetworkFault.NOT_JSON ->
            "the failure was reported as a change of ${written.first()}"

        else -> null
    }

    private val reads = listOf(
        step("GET v1 search", fixture("live/search.json")) { search("abbey road") },
        step(
            "GET v1 users/{}/favorites/tracks",
            list("""{"created":"2026-11-25T10:00:00","item":$TRACK}""")
        ) { allFavorites() },
        step("GET v1 users/{}/favorites/albums", list("""{"item":{"id":77,"title":"Album"}}""")) {
            allFavoriteAlbums()
        },
        step("GET v1 users/{}/favorites/artists", list("""{"item":{"id":31,"name":"Artist"}}""")) {
            followedArtists()
        },
        step(
            "GET v1 users/{}/playlistsAndFavoritePlaylists",
            list("""{"type":"USER","playlist":$PLAYLIST}""")
        ) { allPlaylists() },
        step("GET v1 albums/{}/tracks", list(TRACK)) { tracks(album) },
        step("GET v1 playlists/{}/items", list(ITEM)) { tracks(playlist) },
        step("GET v1 artists/{}/toptracks", list(TRACK)) { artistTopTracks("7") },
        step("GET v1 mixes/{}/items", list(ITEM)) { mixTracks("m-1") },
        step("GET v1 artists/{}/albums", list("""{"id":9,"title":"Album"}""")) {
            artistAlbums("7")
        },
        step("GET v1 artists/{}/radio", list(TRACK)) { artistRadio("7") },
        step("GET v1 tracks/{}/radio", list(TRACK)) { trackRadio("42") },
        step("GET v1 tracks/{}", TRACK) { track("42") },
        step("GET v1 albums/{}", """{"id":9,"title":"Album","artist":{"id":7,"name":"Artist"}}""") {
            release(ReleaseType.ALBUM, "9")
        },
        step("GET v1 artists/{}", """{"id":7,"name":"Artist"}""") {
            release(ReleaseType.ARTIST, "7")
        },
        step("GET v1 playlists/{}", PLAYLIST) { release(ReleaseType.PLAYLIST, "p-1") },
        step("GET v1 videos/{}", """{"id":5,"title":"Clip","artist":{"name":"Artist"}}""") {
            release(ReleaseType.VIDEO, "5")
        },
        step(
            "GET v1 tracks/{}/credits",
            """[{"type":"Producer","contributors":[{"name":"Name"}]}]"""
        ) { credits("track", "42") },
        step(
            "GET v1 albums/{}/credits",
            """[{"type":"Producer","contributors":[{"name":"Name"}]}]"""
        ) { credits("album", "9") },
        step(
            "GET v1 tracks/{}/lyrics",
            """{"lyrics":"One","subtitles":"[00:01.00] One","lyricsProvider":"MUSIXMATCH","isRightToLeft":false}"""
        ) { lyrics("42") },
        step("GET v1 tracks/{}/playbackinfopostpaywall", streamAnswer) {
            stream("42", AudioQuality.LOSSLESS)
        },
        step("GET v1 videos/{}/playbackinfopostpaywall", videoAnswer) { videoUrl("5") },
        step("GET v2 my-collection/playlists/folders", """{"items":[$FOLDER]}""") {
            playlistFolder()
        },
        step("DYNAMIC pageJson", fixture("home.json"), Variant(request = "GET v1 pages/home")) {
            pageJson("pages/home")
        },
        step("DYNAMIC moduleItems", list(TRACK), Variant(request = "GET v1 pages/data/{}")) {
            moduleItems("pages/data/abc", 0)
        }
    )

    private val writes = listOf(
        step("POST v1 users/{}/favorites/tracks", WRITTEN) { setFavorite("42", true) },
        step("DELETE v1 users/{}/favorites/tracks/{}", WRITTEN) { setFavorite("42", false) },
        step("POST v1 users/{}/favorites/albums", WRITTEN) { setAlbumFavorite("9", true) },
        step("DELETE v1 users/{}/favorites/albums/{}", WRITTEN) { setAlbumFavorite("9", false) },
        step("POST v1 users/{}/favorites/artists", WRITTEN) { setArtistFollowed("7", true) },
        step("DELETE v1 users/{}/favorites/artists/{}", WRITTEN) { setArtistFollowed("7", false) },
        step("POST v1 users/{}/favorites/playlists", WRITTEN) { setPlaylistFavorite("p-1", true) },
        step("DELETE v1 users/{}/favorites/playlists/{}", WRITTEN) {
            setPlaylistFavorite("p-1", false)
        },
        step("POST v1 users/{}/playlists", PLAYLIST, Variant(needsBody = true)) {
            createPlaylist("Mine")
        },
        step("POST v1 playlists/{}", WRITTEN) { renamePlaylist("p-1", "Yours") },
        step("DELETE v1 playlists/{}", WRITTEN) { deletePlaylist("p-1") },
        step("POST v1 playlists/{}/items", WRITTEN, Variant(others = versioned)) {
            addToPlaylist("p-1", "42")
        },
        step("DELETE v1 playlists/{}/items/{}", WRITTEN, Variant(others = versioned)) {
            removeFromPlaylist("p-1", 0, "42")
        },
        step("POST v1 playlists/{}/items/{}", WRITTEN, Variant(others = versioned)) {
            moveInPlaylist("p-1", 0, 1, "42")
        },
        step(
            "PUT v2 my-collection/playlists/folders/create-folder",
            FOLDER,
            Variant(needsBody = true)
        ) {
            createFolder("Jazz")
        },
        step("PUT v2 my-collection/playlists/folders/rename", WRITTEN) {
            renameFolder("f1", "Soul")
        },
        step("PUT v2 my-collection/playlists/folders/remove", WRITTEN) { removeFolder("f1") },
        step("PUT v2 my-collection/playlists/folders/move", WRITTEN) { moveToFolder("p-1", "f1") }
    )

    /** The sign-in with the code of the browser, and the renewal of a session that ran out. */
    private val sessions = listOf(
        step(
            "GET v1 sessions",
            ACCOUNT,
            Variant(
                others = mapOf("POST auth token" to Reply(TOKEN)),
                session = null
            )
        ) { signIn() },
        // A code of the browser is used up by the first try, so every failure of the exchange says
        // that a new sign-in is needed.
        step(
            "POST auth token",
            TOKEN,
            Variant(
                others = mapOf("GET v1 sessions" to Reply(ACCOUNT)),
                session = null,
                label = "POST auth token, sign-in",
                expect = mapOf(
                    NetworkFault.SERVER_ERROR to Expect.Refusal(Problem.SIGN_IN_FAILED),
                    NetworkFault.RATE_LIMIT to Expect.Refusal(Problem.SIGN_IN_FAILED),
                    NetworkFault.NOT_JSON to Expect.Refusal(Problem.SIGN_IN_FAILED)
                )
            )
        ) { signIn() },
        step(
            "POST auth token",
            TOKEN,
            Variant(
                others = mapOf("GET v1 tracks/{}" to Reply(TRACK)),
                session = EXPIRED,
                label = "POST auth token, renewal"
            )
        ) { track("42") }
    )

    val all = reads + writes + sessions

    private suspend fun TidalClient.signIn() {
        val login = beginPkce()
        completePkce(login, "${TidalClient.PKCE_REDIRECT}?code=one-time-code&state=${login.state}")
    }

    private fun client(server: FaultServer, store: SessionStore, http: OkHttpClient) = TidalClient(
        { ClientIdentity("test-client", "test-secret") },
        store,
        http,
        apiBase = server.url("/v1/"),
        authBase = server.url("/oauth/"),
        apiBaseV2 = server.url("/v2/")
    )
}
