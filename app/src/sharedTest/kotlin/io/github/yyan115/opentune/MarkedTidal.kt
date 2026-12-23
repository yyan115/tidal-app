package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import java.io.IOException
import java.net.URLDecoder
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject

/**
 * A TIDAL with the accounts [accounts], which answers inside the HTTP client. Every answer is a
 * real answer of the service, which [fixture] reads by its name, with the marks of the account
 * that asks. An item of another account is not found. It keeps every request that arrives.
 */
class MarkedTidal(
    private val accounts: List<MarkedAccount>,
    sessions: SessionStore,
    private val fixture: (String) -> String
) : Interceptor {
    /** A request with everything that the app sent: its address, its headers and its body. */
    class Sent(val path: String, val text: String)

    val sent = CopyOnWriteArrayList<Sent>()

    /** Called before the answer to a request for a path. It can wait, or fail as a network does. */
    @Volatile var before: (path: String) -> Unit = {}

    /** The address of the audio of an account. */
    @Volatile var audio: (MarkedAccount) -> String = { "https://audio.invalid/${it.word}.flac" }

    private val running = AtomicInteger()
    private val tokens = AtomicInteger()

    /** Whether no request waits for its answer. */
    val quiet get() = running.get() == 0

    private var sessions = sessions

    /** The client of the app, which keeps its session in the store of the app. */
    var client = clientOf(sessions)
        private set

    private fun clientOf(sessions: SessionStore) = TidalClient(
        { ClientIdentity("test-client", "test-secret") },
        sessions,
        OkHttpClient.Builder().addInterceptor(this).build(),
        apiBase = "https://tidal.invalid/v1/",
        authBase = "https://tidal.invalid/oauth/",
        apiBaseV2 = "https://tidal.invalid/v2/"
    )

    /** Gives the app that starts again a client of its own, on the [sessions] that it kept. */
    fun startAgain(sessions: SessionStore) {
        this.sessions = sessions
        client = clientOf(sessions)
    }

    /** Signs in with [account], the way the browser hands the answer to the app. */
    suspend fun signIn(account: MarkedAccount) {
        val login = client.beginPkce()
        client.completePkce(login, "tidal://login/auth?code=${account.word}&state=${login.state}")
    }

    /** Loses the session without a sign-out, as a phone does whose keystore lost the key. */
    fun loseSession() = sessions.clear()

    /** Makes the token run out, so that the next request renews it. */
    fun expire() {
        sessions.read()?.let { sessions.write(it.copy(expiresAt = 0)) }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val path = request.url.encodedPath.replace(Regex("^/(v1|v2)/"), "")
        val body = keep(request, path)
        running.incrementAndGet()
        try {
            before(path)
            if (chain.call().isCanceled()) throw IOException("Canceled")
            val token = request.header("Authorization") ?: body
            val account = accounts.firstOrNull { it.word in token }
            val answer = if (path.startsWith("/oauth/")) {
                token(checkNotNull(account) { "No account asks for a token" })
            } else {
                account?.let { answer(it, request, path) }
            }
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (answer == null) NOT_FOUND else OK).message("Answer")
                .header("ETag", "\"1\"").body(answer.toString().toResponseBody(null)).build()
        } finally {
            running.decrementAndGet()
        }
    }

    private var looked = 0

    /** The requests of one account that name something of another one, among the new ones. */
    fun mixed(): List<String> = sent.drop(looked).also { looked += it.size }.mapNotNull { request ->
        val names = accounts.mapNotNull { account -> account.find(request.text) }
        if (names.size > 1) "In one request to ${request.path}: ${names.joinToString()}" else null
    }

    /** Keeps what [request] sends, also for a request to another service, and gives its body. */
    fun keep(request: Request, path: String = request.url.host): String {
        val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
        val address = URLDecoder.decode(request.url.toString(), "UTF-8")
        sent += Sent(path, "${request.method} $address $body ${request.headers}")
        return body
    }

    private fun token(account: MarkedAccount): JSONObject {
        val number = tokens.incrementAndGet()
        return JSONObject().put("access_token", "access-${account.word}-$number")
            .put("refresh_token", "refresh-${account.word}-$number").put("expires_in", HOUR)
    }

    private fun real(name: String) = JSONObject(fixture(name))

    private val realSong by lazy {
        real("live/favorites.json").getJSONArray("items").getJSONObject(0).getJSONObject("item")
    }

    // The recorded answers hold no music video.
    private val realVideo = JSONObject().put("id", FIRST_VIDEO).put("title", "Video")
        .put("imageId", "00000000-0000-4000-8000-000000000001").put("duration", HOUR)

    private fun found(kind: String) =
        real("live/search.json").getJSONObject(kind).getJSONArray("items").getJSONObject(0)

    fun track(account: MarkedAccount, number: Int): Track = account.track(number, realSong)

    fun release(account: MarkedAccount, type: ReleaseType): Release = when (type) {
        ReleaseType.ALBUM -> account.release(type, found("albums"))

        ReleaseType.ARTIST -> account.release(type, found("artists"))

        ReleaseType.PLAYLIST -> account.release(type, playlist(account))

        ReleaseType.VIDEO -> account.release(type, realVideo)

        ReleaseType.MIX -> account.release(
            type,
            JSONObject().put("id", "0".repeat(MIX_SIGNS)).put("title", "Mix")
        )

        ReleaseType.FOLDER -> Release("folder-${account.word}", "Folder", "", type = type)
    }

    /** A playlist that the account made itself, so that the app offers to change it. */
    private fun playlist(account: MarkedAccount) = found("playlists")
        .put("creator", JSONObject().put("userId", account.number.takeLast(PLACES).toLong()))

    private fun list(items: List<Any?>) = JSONObject().put("items", JSONArray(items))
        .put("totalNumberOfItems", items.size)

    private fun entries(items: List<Any?>) = list(
        items.map { JSONObject().put("item", it).put("type", "track").put("created", DAY) }
    )

    /** The answer to [request] of [account] for [path], or null when TIDAL has none. */
    private fun answer(account: MarkedAccount, request: Request, path: String): JSONObject? {
        val foreign = accounts.any { it !== account && it.find(request.url.toString()) != null }
        val own = path.removePrefix("users/${account.number}/")
        return when {
            foreign -> null

            path == "sessions" -> JSONObject().put("userId", account.number.toLong())
                .put("countryCode", "US")

            request.method != "GET" -> changed(account, path)

            path.startsWith("pages/") -> page(account, path)

            own != path -> library(account, own)

            path == "search" -> account.mark(
                real("live/search.json").put("videos", list(listOf(realVideo)))
            ) as JSONObject

            path == "my-collection/playlists/folders" -> folders(account)

            path.endsWith("/playbackinfopostpaywall") -> stream(account)

            path.endsWith("/lyrics") -> account.mark(
                JSONObject().put("subtitles", "[00:01.00] One line\n[00:02.00] Another line")
                    .put("lyrics", "One line\nAnother line").put("lyricsProvider", "Provider")
            ) as JSONObject

            path.endsWith("/credits") -> account.mark(
                list(
                    listOf(
                        JSONObject().put("type", "Producer").put(
                            "contributors",
                            JSONArray().put(JSONObject().put("name", "Person"))
                        )
                    )
                )
            ) as JSONObject

            songs.matches(path) -> entries(songs(account))

            else -> single(account, path)
        }
    }

    private fun songs(account: MarkedAccount) = (1..SONGS).map { account.song(it, realSong) }

    /** One song, album, artist, playlist or video, with the number that was asked for. */
    private fun single(account: MarkedAccount, path: String): JSONObject? {
        val id = path.substringAfter('/')
        val item = when (path.substringBefore('/')) {
            "tracks" -> realSong
            "albums" -> found("albums")
            "artists" -> found("artists")
            "playlists" -> playlist(account)
            "videos" -> realVideo
            else -> null
        }
        return item?.takeIf { '/' !in id }?.let { account.mark(it) as JSONObject }
            ?.put(if (path.startsWith("playlists/")) "uuid" else "id", id)
    }

    private fun library(account: MarkedAccount, list: String): JSONObject? = when (list) {
        "favorites/tracks" -> entries(songs(account))

        "favorites/albums" -> entries(listOf(account.mark(found("albums"))))

        "favorites/artists" -> entries(listOf(account.mark(found("artists"))))

        "playlistsAndFavoritePlaylists" -> list(
            listOf(JSONObject().put("playlist", account.mark(playlist(account))))
        )

        else -> null
    }

    private fun folder(account: MarkedAccount) = JSONObject().put("itemType", "FOLDER")
        .put("name", "Folder ${account.word}").put("trn", "trn:folder:folder-${account.word}")
        .put("data", JSONObject().put("id", "folder-${account.word}").put("totalNumberOfItems", 1))

    private fun folders(account: MarkedAccount) = list(
        listOf(
            folder(account),
            JSONObject().put("itemType", "PLAYLIST").put("data", account.mark(playlist(account)))
        )
    )

    /** What TIDAL answers to a change. */
    private fun changed(account: MarkedAccount, path: String): JSONObject = when {
        path.endsWith("/create-folder") -> folder(account)

        path.endsWith("${account.number}/playlists") ->
            account.mark(playlist(account)) as JSONObject

        else -> JSONObject()
    }

    private fun page(account: MarkedAccount, path: String): JSONObject = when {
        path.startsWith("pages/data/") -> entries(songs(account))
        path == "pages/album" -> account.mark(real("live/album.json")) as JSONObject
        path == "pages/artist" -> account.mark(real("live/artist.json")) as JSONObject
        path == "pages/mix" -> account.mark(real("mix.json")) as JSONObject
        path == "pages/explore" -> account.mark(real("explore.json")) as JSONObject
        else -> account.mark(real("live/home.json")) as JSONObject
    }

    private fun stream(account: MarkedAccount): JSONObject {
        val manifest = JSONObject().put("mimeType", "audio/flac").put("codecs", "flac")
            .put("urls", JSONArray().put(audio(account)))
        return JSONObject().put("assetPresentation", "FULL").put("audioQuality", "LOSSLESS")
            .put("manifestMimeType", "application/vnd.tidal.bts").put(
                "manifest",
                Base64.getEncoder().encodeToString(manifest.toString().toByteArray())
            )
    }

    private companion object {
        const val OK = 200
        const val NOT_FOUND = 404
        const val HOUR = 3_600
        const val MIX_SIGNS = 30
        const val PLACES = 5
        const val SONGS = 4
        const val FIRST_VIDEO = 30_001
        const val DAY = "2026-01-01T00:00:00.000+0000"
        val songs = Regex(
            "(albums/[^/]+/tracks|playlists/[^/]+/items|mixes/[^/]+/items|" +
                "artists/[^/]+/(toptracks|radio)|tracks/[^/]+/radio)"
        )
    }
}
